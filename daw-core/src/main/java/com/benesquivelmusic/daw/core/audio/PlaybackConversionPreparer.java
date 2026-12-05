package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Converts the audio of the clips on the tracks to the playback rate ahead of
 * playback, off the audio thread, and stores each conversion in the engine's
 * {@link SampleRateConversionCache}, which the render pipeline only reads.
 *
 * <p>{@link #prepare} is the sweep: callable from any thread, cheap, and never
 * blocking on a conversion. It walks each track's own clips in track order
 * (take lanes are not played, so they are not converted) and queues one job
 * per native buffer that needs a conversion the cache does not hold, however
 * many clips share that buffer. Jobs start in the order they were queued and
 * run a few at a time on virtual threads, which end soon after the work
 * does.</p>
 *
 * <p>A failed conversion is reported once and is not queued again until the
 * cache's {@linkplain SampleRateConversionCache#generation() generation}
 * moves — a rate or quality-tier change, or a project release. The pending
 * and failed sets are tied to that generation: whenever a sweep, a job's end
 * or a {@linkplain #state() read of the state} sees it moved, both are cleared first, so an
 * {@link SampleRateConversionCache#invalidateAll()} from anywhere never
 * leaves a buffer stuck as pending or failed. The failed set holds its
 * buffers weakly: a failed source the session no longer holds leaves it once
 * collected, without a notification.</p>
 *
 * <p>A job planned under a generation that has since moved never converts:
 * the waiting ones leave the queue when the preparer sees the move, and one
 * that starts anyway skips its conversion. A conversion already running when
 * the generation moves runs to its end, and the cache refuses its result.</p>
 *
 * <p>Every sweep and every job first lets the cache
 * {@linkplain SampleRateConversionCache#releaseCollected() release} the
 * conversions whose source has been collected, outside this preparer's
 * lock.</p>
 */
public final class PlaybackConversionPreparer {

    private static final Logger LOG = Logger.getLogger(PlaybackConversionPreparer.class.getName());

    /** Told of the preparation's state; called on the sweeping thread or a conversion thread. */
    public interface Listener {

        /**
         * The count of sources pending or failed changed, or the first sweep
         * of a new cache generation ran: read
         * {@link PlaybackConversionPreparer#state()} now.
         */
        void stateChanged();

        /**
         * One source could not be converted; its clips stay silent until the
         * playback rate or the quality tier changes or the project is
         * reopened. Called once per failure.
         *
         * @param firstClipName     the first clip, in track order, that plays the source
         * @param otherClipsSharing how many other clips play the same source
         * @param targetRateHz      the playback rate the conversion was for
         * @param reason            why it failed
         */
        void conversionFailed(String firstClipName, int otherClipsSharing, int targetRateHz, String reason);
    }

    /** The conversion of one buffer; the seam a test fails a conversion through. */
    @FunctionalInterface
    interface Conversion {
        float[][] convert(float[][] audio, int nativeRateHz, int targetRateHz, QualityTier tier);
    }

    private record Job(float[][] audio, int nativeRateHz, int targetRateHz, QualityTier tier,
                       String firstClipName, int otherClipsSharing) { }

    /** A buffer the walk found, with the clips that play it. */
    private static final class Candidate {
        private final float[][] audio;
        private final SourceRateMetadata metadata;
        private final String firstClipName;
        private int otherClipsSharing;

        private Candidate(float[][] audio, SourceRateMetadata metadata, String firstClipName) {
            this.audio = audio;
            this.metadata = metadata;
            this.firstClipName = firstClipName;
        }
    }

    /** A job in the pool's queue, with the generation its sweep planned it under. */
    private final class QueuedJob implements Runnable {
        private final Job job;
        private final long generation;

        private QueuedJob(Job job, long generation) {
            this.job = job;
            this.generation = generation;
        }

        @Override
        public void run() {
            PlaybackConversionPreparer.this.run(job, generation);
        }
    }

    private final SampleRateConversionCache cache;
    private final Conversion conversion;
    private final BlockingQueue<Runnable> waitingJobs;
    private final Executor jobs;

    private final Object lock = new Object();
    // Guarded by lock, as are bookkeepingGeneration and sweptGeneration; keyed by buffer identity
    // (an array's equals and hashCode are its identity). Failed is weak: a
    // failed source the session no longer holds must not stay in memory.
    private final Set<float[][]> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<float[][]> failed = Collections.newSetFromMap(new WeakHashMap<>());
    private long bookkeepingGeneration;
    private long sweptGeneration;

    private volatile int targetRateHz;
    private volatile Listener listener;

    /**
     * Creates a preparer that stores into {@code cache}.
     *
     * @param cache the cache the render pipeline reads
     */
    public PlaybackConversionPreparer(SampleRateConversionCache cache) {
        this(cache, (audio, nativeRateHz, targetRateHz, tier)
                -> SampleRateConverter.of(tier).process(audio, nativeRateHz, targetRateHz));
    }

    PlaybackConversionPreparer(SampleRateConversionCache cache, Conversion conversion) {
        this(cache, conversion, new LinkedBlockingQueue<>());
    }

    /** Queues the jobs on {@code waitingJobs}; the seam a test fails the purge of waiting jobs through. */
    PlaybackConversionPreparer(SampleRateConversionCache cache, Conversion conversion,
                               BlockingQueue<Runnable> waitingJobs) {
        this.cache = Objects.requireNonNull(cache, "cache must not be null");
        this.conversion = Objects.requireNonNull(conversion, "conversion must not be null");
        this.waitingJobs = Objects.requireNonNull(waitingJobs, "waitingJobs must not be null");
        this.jobs = boundedVirtualThreads(waitingJobs);
        this.bookkeepingGeneration = cache.generation();
        this.sweptGeneration = bookkeepingGeneration;
    }

    /** Runs jobs in the order they were queued, a few at a time; idle threads end after a second. */
    private static Executor boundedVirtualThreads(BlockingQueue<Runnable> queue) {
        int bound = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 2));
        ThreadFactory threads = Thread.ofVirtual().name("daw-playback-conversion-", 0).factory();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(bound, bound, 1L, TimeUnit.SECONDS, queue, threads);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /**
     * Sets the one listener, or removes it with {@code null}.
     *
     * @param listener the listener, or {@code null}
     */
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /**
     * Queues a conversion of every buffer the tracks' clips play that needs
     * one to {@code targetRateHz} at {@code tier} and is neither stored,
     * pending nor failed, planned under the cache's generation as it is now.
     * Any thread; returns at once.
     *
     * @param tracks       the tracks, in track order; {@code null} is no track
     * @param targetRateHz the playback rate, in Hz (positive)
     * @param tier         the quality tier
     */
    public void prepare(List<Track> tracks, int targetRateHz, QualityTier tier) {
        prepare(tracks, targetRateHz, tier, cache.generation());
    }

    /**
     * As {@link #prepare(List, int, QualityTier)}, for a sweep whose tracks,
     * rate and tier were read after the cache's generation: when that
     * generation has moved since, the values may be the ones it left, so the
     * whole sweep queues nothing. The change that moved it sweeps again.
     *
     * @param tracks            the tracks, in track order; {@code null} is no track
     * @param targetRateHz      the playback rate, in Hz (positive)
     * @param tier              the quality tier
     * @param plannedGeneration the {@linkplain SampleRateConversionCache#generation() generation} read before
     *                          the other arguments
     */
    public void prepare(List<Track> tracks, int targetRateHz, QualityTier tier, long plannedGeneration) {
        cache.releaseCollected();
        Objects.requireNonNull(tier, "tier must not be null");
        if (targetRateHz <= 0) {
            throw new IllegalArgumentException("targetRateHz must be positive: " + targetRateHz);
        }
        List<Candidate> candidates = tracks == null ? List.of() : candidates(tracks, targetRateHz);
        List<Job> queued = new ArrayList<>();
        long generation;
        boolean changed;
        synchronized (lock) {
            changed = followGenerationLocked();
            generation = bookkeepingGeneration;
            if (generation != plannedGeneration) {
                candidates = List.of();
            } else {
                this.targetRateHz = targetRateHz;
                if (sweptGeneration != generation) {
                    sweptGeneration = generation;
                    // With both sets empty nothing else tells the listener that the generation moved.
                    changed = true;
                }
            }
            for (Candidate candidate : candidates) {
                float[][] audio = candidate.audio;
                if (pending.contains(audio) || failed.contains(audio)) {
                    continue;
                }
                if (cache.find(audio, candidate.metadata, targetRateHz, tier) != null) {
                    continue;
                }
                pending.add(audio);
                queued.add(new Job(audio, candidate.metadata.nativeRateHz(), targetRateHz, tier,
                        candidate.firstClipName, candidate.otherClipsSharing));
            }
            changed |= !queued.isEmpty();
        }
        if (changed) {
            notifyStateChanged();
        }
        for (Job job : queued) {
            try {
                jobs.execute(new QueuedJob(job, generation));
            } catch (RuntimeException | Error refused) {
                finish(job, generation, refused);
            }
        }
    }

    /** The buffers the tracks' own clips play that need a conversion, first clip first. */
    private static List<Candidate> candidates(List<Track> tracks, int targetRateHz) {
        Map<float[][], Candidate> byBuffer = new IdentityHashMap<>();
        List<Candidate> inOrder = new ArrayList<>();
        for (int t = 0; t < tracks.size(); t++) {
            Track track = tracks.get(t);
            if (track == null) {
                continue;
            }
            List<AudioClip> clips = track.getClips();
            try {
                for (int c = 0; c < clips.size(); c++) {
                    AudioClip clip = clips.get(c);
                    if (clip == null) {
                        continue;
                    }
                    // The array first: its volatile write published the record set before it.
                    float[][] audio = clip.getAudioData();
                    SourceRateMetadata metadata = clip.getSourceRateMetadata();
                    if (audio == null || audio.length == 0 || metadata == null
                            || !metadata.requiresConversion(targetRateHz)) {
                        continue;
                    }
                    Candidate known = byBuffer.get(audio);
                    if (known != null) {
                        known.otherClipsSharing++;
                    } else {
                        Candidate found = new Candidate(audio, metadata, clip.getName());
                        byBuffer.put(audio, found);
                        inOrder.add(found);
                    }
                }
            } catch (IndexOutOfBoundsException | ConcurrentModificationException editedMeanwhile) {
                // The owner thread changed this track's clips during the walk; the
                // sweep that edit triggers catches up.
            }
        }
        return inOrder;
    }

    private void run(Job job, long generation) {
        Throwable failure = null;
        try {
            // Inside the try: a release that runs out of memory must still reach finish, or the source stays pending.
            cache.releaseCollected();
            // Planned under an older generation: the cache would refuse the result, so the audio is not converted.
            if (generation == cache.generation()) {
                float[][] converted = conversion.convert(job.audio(), job.nativeRateHz(), job.targetRateHz(),
                        job.tier());
                cache.store(job.audio(), job.nativeRateHz(), job.targetRateHz(), job.tier(), converted, generation);
            }
        } catch (RuntimeException | Error conversionFailure) {
            failure = conversionFailure;
        }
        finish(job, generation, failure);
    }

    private void finish(Job job, long generation, Throwable failure) {
        boolean reportFailure = false;
        synchronized (lock) {
            followGenerationLocked();
            // A job of an older generation leaves the sets alone: its buffer
            // may already be pending again under the new one.
            if (generation == bookkeepingGeneration) {
                pending.remove(job.audio());
                if (failure != null) {
                    failed.add(job.audio());
                    reportFailure = true;
                }
            }
        }
        if (reportFailure) {
            LOG.log(Level.WARNING, "Audio could not be prepared for playback at " + job.targetRateHz() + " Hz",
                    failure);
            Listener current = listener;
            if (current != null) {
                try {
                    current.conversionFailed(job.firstClipName(), job.otherClipsSharing(), job.targetRateHz(),
                            reason(failure));
                } catch (RuntimeException listenerFailure) {
                    LOG.log(Level.WARNING, "The playback preparation listener failed", listenerFailure);
                }
            }
        }
        notifyStateChanged();
    }

    private static String reason(Throwable failure) {
        if (failure instanceof OutOfMemoryError) {
            return "not enough memory";
        }
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    /**
     * Clears both sets and drops the waiting jobs of an older generation when
     * the cache's generation has moved; returns whether a count changed.
     */
    private boolean followGenerationLocked() {
        long current = cache.generation();
        if (current == bookkeepingGeneration) {
            return false;
        }
        bookkeepingGeneration = current;
        boolean hadAny = !pending.isEmpty() || !failed.isEmpty();
        pending.clear();
        failed.clear();
        // A dropped job gets no finish: the sets it would touch were cleared above.
        try {
            waitingJobs.removeIf(task -> task instanceof QueuedJob queued && queued.generation != current);
        } catch (OutOfMemoryError purgeFailed) {
            // The purge allocates; clearing the sets must not depend on it, and a stale task it
            // could not remove is skipped by the generation check in run.
        }
        return hadAny;
    }

    private void notifyStateChanged() {
        Listener current = listener;
        if (current == null) {
            return;
        }
        try {
            current.stateChanged();
        } catch (RuntimeException listenerFailure) {
            LOG.log(Level.WARNING, "The playback preparation listener failed", listenerFailure);
        }
    }

    /**
     * The preparation's state as one read.
     *
     * @param generation     the cache {@linkplain SampleRateConversionCache#generation() generation} the counts
     *                       belong to
     * @param pendingSources how many sources are queued or being converted
     * @param failedSources  how many sources failed to convert under this generation and have not been
     *                       collected since
     * @param targetRateHz   the playback rate of the last sweep, in Hz, or {@code 0} before the first
     */
    public record State(long generation, int pendingSources, int failedSources, int targetRateHz) { }

    /**
     * Returns the preparation's state; any thread. The four values belong to
     * one cache generation. The rate is the last sweep's, and is the current
     * generation's once a sweep of that generation has run.
     *
     * @return the state
     */
    public State state() {
        synchronized (lock) {
            followGenerationLocked();
            return new State(bookkeepingGeneration, pending.size(), failed.size(), targetRateHz);
        }
    }
}
