package com.benesquivelmusic.daw.app.ui.peaks;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The window's one store of peaks, keyed on the identity of the audio
 * buffer they summarise (342-R21): a buffer's {@link PeakPyramid}, and the
 * {@link BucketDetail}s of the base buckets a clip's window edge cuts, from
 * which {@link #window} serves a {@link PeakWindow}.
 *
 * <p>A buffer is never written after it is published (see
 * {@code AudioClip.setAudioData}): split halves, duplicates, comps and glued
 * clips share one array and so one pyramid, and every edit that changes the
 * audio installs a new array, which gets its own. Keys are weak, so an entry
 * and its details live as long as something (a clip, the undo history) holds
 * its buffer; no value holds the buffer. Callers look a clip up by its
 * current {@code getAudioData()}, read once per paint, never by clip id.</p>
 *
 * <p>Threading: the map, its pending and failed markers and the details are
 * touched on the FX thread only, which never reads a sample. Each buffer is
 * summarised once, and each edge bucket once, on a compute thread; a summary
 * that throws is marked failed and never retried. Results go into a queue
 * and are installed by one drain on the FX thread, posted under one key, so
 * no result is lost to the dispatcher's latest-wins coalescing; after a
 * drain that installed something a view draws, every drain listener runs
 * once.</p>
 */
public final class PeakCache {

    private static final Logger LOG = Logger.getLogger(PeakCache.class.getName());

    /** Details a buffer holds before ready ones unused for {@link #DETAIL_IDLE_NANOS} are dropped. */
    private static final int DETAIL_SWEEP_SIZE = 256;
    private static final long DETAIL_IDLE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private sealed interface Entry permits Marker, Ready {
    }

    private enum Marker implements Entry, DetailEntry {
        PENDING,
        FAILED
    }

    private static final class Ready implements Entry {
        private final PeakPyramid pyramid;
        private final Map<Integer, DetailEntry> details = new HashMap<>();
        private int sweepAt = DETAIL_SWEEP_SIZE;

        private Ready(PeakPyramid pyramid) {
            this.pyramid = pyramid;
        }
    }

    private sealed interface DetailEntry permits Marker, ReadyDetail {
    }

    private static final class ReadyDetail implements DetailEntry {
        private final BucketDetail detail;
        private long lastRequested;

        private ReadyDetail(BucketDetail detail, long lastRequested) {
            this.detail = detail;
            this.lastRequested = lastRequested;
        }
    }

    private sealed interface Completion permits PyramidDone, DetailDone {
    }

    /** A finished summary; {@code pyramid} is {@code null} when it failed. */
    private record PyramidDone(WeakReference<float[][]> buffer, PeakPyramid pyramid) implements Completion {
    }

    /** A finished edge bucket; {@code detail} is {@code null} when it failed. */
    private record DetailDone(WeakReference<float[][]> buffer, int bucket, BucketDetail detail)
            implements Completion {
    }

    private final Map<float[][], Entry> entries = new WeakHashMap<>();
    private final Queue<Completion> completions = new ConcurrentLinkedQueue<>();
    private final List<Runnable> drainListeners = new ArrayList<>();
    private final Executor computes;
    private final Consumer<Runnable> drainPoster;
    private final Function<float[][], PeakPyramid> summarise;
    private final Runnable drainTask = this::drain;

    /**
     * Creates the cache a window uses.
     *
     * @param computes   runs each summary; {@link #boundedVirtualThreads()} in production
     * @param dispatcher posts the drain to the FX thread under the cache's key;
     *                   {@code null} posts through the app-scoped default
     */
    public PeakCache(Executor computes, FxDispatcher dispatcher) {
        Object drainKey = new Object();
        this(computes, drain -> {
            if (dispatcher != null) {
                dispatcher.onFx(drainKey, drain);
            } else {
                FxDispatcher.runOnFx(null, drain);
            }
        });
    }

    /**
     * Creates a cache whose drain is posted by {@code drainPoster}: the seam a
     * test uses to run summaries synchronously ({@code Runnable::run}) and to
     * choose when the drain runs.
     *
     * @param computes    runs each summary
     * @param drainPoster posts the drain, which must then run on the FX thread
     */
    public PeakCache(Executor computes, Consumer<Runnable> drainPoster) {
        this(computes, drainPoster, PeakPyramid::of);
    }

    PeakCache(Executor computes, Consumer<Runnable> drainPoster, Function<float[][], PeakPyramid> summarise) {
        this.computes = Objects.requireNonNull(computes, "computes must not be null");
        this.drainPoster = Objects.requireNonNull(drainPoster, "drainPoster must not be null");
        this.summarise = Objects.requireNonNull(summarise, "summarise must not be null");
    }

    /**
     * Creates the cache a window uses: summaries on {@link #boundedVirtualThreads()}.
     *
     * @param dispatcher the window's dispatcher, or {@code null} for the app-scoped default
     * @return a new cache
     */
    public static PeakCache onVirtualThreads(FxDispatcher dispatcher) {
        return new PeakCache(boundedVirtualThreads(), dispatcher);
    }

    /**
     * An executor that runs each task on its own named virtual thread, at
     * most as many at once as the clip rehydrator decodes
     * ({@code ClipRehydrator.defaultPermits()}), so opening a project of long
     * clips leaves the audio callback its CPU (342-R21).
     *
     * @return a new bounded executor
     */
    public static Executor boundedVirtualThreads() {
        Semaphore permits = new Semaphore(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 2)));
        ThreadFactory threads = Thread.ofVirtual().name("daw-peak-cache-", 0).factory();
        return task -> threads.newThread(() -> {
            permits.acquireUninterruptibly();
            try {
                task.run();
            } finally {
                permits.release();
            }
        }).start();
    }

    /**
     * The peaks of the source window {@code [firstFrame, endFrame)} of
     * {@code audio}, starting the buffer's one summary on its first use and
     * one summary of each base bucket a window edge cuts. FX thread.
     *
     * @param audio      the buffer, may be {@code null}
     * @param firstFrame the source frame at the window's start
     * @param endFrame   the source frame after the window
     * @return the window, or empty while the buffer's pyramid is pending,
     *         after it failed, or for no buffer
     */
    public Optional<PeakWindow> window(float[][] audio, double firstFrame, double endFrame) {
        Optional<PeakPyramid> pyramid = lookup(audio);
        if (pyramid.isEmpty() || !(entries.get(audio) instanceof Ready ready)) {
            return Optional.empty();
        }
        return Optional.of(PeakWindow.of(pyramid.get(), firstFrame, endFrame,
                bucket -> detail(audio, ready, bucket)));
    }

    /**
     * The pyramid of {@code audio}, starting its one summary on the first
     * lookup. FX thread.
     *
     * @param audio the buffer, may be {@code null}
     * @return the pyramid, or empty while it is pending, after it failed, or
     *         for no buffer
     */
    Optional<PeakPyramid> lookup(float[][] audio) {
        if (audio == null) {
            return Optional.empty();
        }
        Entry entry = entries.get(audio);
        if (entry == null) {
            entries.put(audio, Marker.PENDING);
            start(audio);
            // A synchronous executor has installed the result already.
            entry = entries.get(audio);
        }
        return entry instanceof Ready ready ? Optional.of(ready.pyramid) : Optional.empty();
    }

    /**
     * Registers {@code listener} to run on the FX thread after each drain
     * that installed a pyramid or an edge detail, so its view repaints. FX
     * thread.
     *
     * @param listener the repaint
     * @return removes the listener
     */
    public Runnable addDrainListener(Runnable listener) {
        Objects.requireNonNull(listener, "listener must not be null");
        drainListeners.add(listener);
        return () -> drainListeners.remove(listener);
    }

    /** FX thread: the ready detail of {@code bucket}, else {@code null}, starting its one summary. */
    private BucketDetail detail(float[][] audio, Ready ready, int bucket) {
        DetailEntry entry = ready.details.get(bucket);
        if (entry == null) {
            sweepIdleDetails(ready);
            ready.details.put(bucket, Marker.PENDING);
            startDetail(audio, ready, bucket);
            // A synchronous executor and poster have installed the result already.
            entry = ready.details.get(bucket);
        }
        if (entry instanceof ReadyDetail readyDetail) {
            readyDetail.lastRequested = System.nanoTime();
            return readyDetail.detail;
        }
        return null;
    }

    /**
     * Drops the ready details no paint asked for lately once a buffer holds
     * many; pending and failed slots stay, so nothing is computed twice. A
     * sweep that frees too little raises the bar instead: a cache that evicts
     * what a paint still uses would recompute and repaint in a loop.
     */
    private static void sweepIdleDetails(Ready ready) {
        if (ready.details.size() < ready.sweepAt) {
            return;
        }
        long now = System.nanoTime();
        ready.details.values().removeIf(entry -> entry instanceof ReadyDetail readyDetail
                && now - readyDetail.lastRequested > DETAIL_IDLE_NANOS);
        if (ready.details.size() >= ready.sweepAt) {
            ready.sweepAt = ready.details.size() * 2;
        }
    }

    private void start(float[][] audio) {
        WeakReference<float[][]> buffer = new WeakReference<>(audio);
        try {
            computes.execute(() -> compute(buffer));
        } catch (RejectedExecutionException rejected) {
            LOG.log(Level.WARNING, "Waveform peaks could not be scheduled", rejected);
            entries.put(audio, Marker.FAILED);
        }
    }

    private void startDetail(float[][] audio, Ready ready, int bucket) {
        WeakReference<float[][]> buffer = new WeakReference<>(audio);
        try {
            computes.execute(() -> computeDetail(buffer, bucket));
        } catch (RejectedExecutionException rejected) {
            LOG.log(Level.WARNING, "Waveform edge peaks could not be scheduled", rejected);
            ready.details.put(bucket, Marker.FAILED);
        }
    }

    /** Compute thread. A buffer released while the task waited is not summarised. */
    private void compute(WeakReference<float[][]> buffer) {
        float[][] audio = buffer.get();
        if (audio == null) {
            return;
        }
        PeakPyramid pyramid;
        try {
            pyramid = summarise.apply(audio);
        } catch (RuntimeException | OutOfMemoryError failure) {
            // Marked failed, never retried: a retry per paint would be a compute storm.
            LOG.log(Level.WARNING, "Waveform peaks could not be computed", failure);
            pyramid = null;
        }
        complete(new PyramidDone(buffer, pyramid));
    }

    /** Compute thread: the one place an edge bucket's samples are read. */
    private void computeDetail(WeakReference<float[][]> buffer, int bucket) {
        float[][] audio = buffer.get();
        if (audio == null) {
            return;
        }
        BucketDetail detail;
        try {
            detail = BucketDetail.of(audio, bucket);
        } catch (RuntimeException | OutOfMemoryError failure) {
            // Marked failed, never retried (342-R43).
            LOG.log(Level.WARNING, "Waveform edge peaks could not be computed", failure);
            detail = null;
        }
        complete(new DetailDone(buffer, bucket, detail));
    }

    private void complete(Completion completion) {
        completions.add(completion);
        try {
            drainPoster.accept(drainTask);
        } catch (IllegalStateException toolkitGone) {
            LOG.log(Level.FINE, "Waveform peaks finished after the FX toolkit exited", toolkitGone);
        }
    }

    /** FX thread: installs every queued result, then repaints once. */
    private void drain() {
        boolean repaint = false;
        Completion completion;
        while ((completion = completions.poll()) != null) {
            switch (completion) {
                case PyramidDone(WeakReference<float[][]> buffer, PeakPyramid pyramid) -> {
                    float[][] audio = buffer.get();
                    if (audio != null) {
                        entries.put(audio, pyramid == null ? Marker.FAILED : new Ready(pyramid));
                        repaint = true;
                    }
                }
                case DetailDone(WeakReference<float[][]> buffer, int bucket, BucketDetail detail) ->
                        repaint |= installDetail(buffer.get(), bucket, detail);
            }
        }
        if (repaint) {
            for (Runnable listener : List.copyOf(drainListeners)) {
                listener.run();
            }
        }
    }

    /** Whether a view has something new to draw: a failed detail is only marked. */
    private boolean installDetail(float[][] audio, int bucket, BucketDetail detail) {
        if (audio == null || !(entries.get(audio) instanceof Ready ready)) {
            return false;
        }
        if (ready.details.get(bucket) != Marker.PENDING) {
            return false;
        }
        if (detail == null) {
            ready.details.put(bucket, Marker.FAILED);
            return false;
        }
        ready.details.put(bucket, new ReadyDetail(detail, System.nanoTime()));
        return true;
    }
}
