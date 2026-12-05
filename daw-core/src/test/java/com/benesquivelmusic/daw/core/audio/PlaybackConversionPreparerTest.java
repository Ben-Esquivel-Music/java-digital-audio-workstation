package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class PlaybackConversionPreparerTest {

    private static final SourceRateMetadata AT_44K = new SourceRateMetadata(44_100, 1, 441);

    private static AudioClip clip(String name, float[][] audio) {
        AudioClip clip = new AudioClip(name, 0.0, 1.0, null);
        clip.setSourceRateMetadata(AT_44K);
        clip.setAudioData(audio);
        return clip;
    }

    private static Track track(AudioClip... clips) {
        Track track = new Track("T", TrackType.AUDIO);
        for (AudioClip clip : clips) {
            track.addClip(clip);
        }
        return track;
    }

    /** A listener that counts down when nothing is pending, and records a failure. */
    private static final class Recorder implements PlaybackConversionPreparer.Listener {
        private final AtomicReference<PlaybackConversionPreparer> preparer = new AtomicReference<>();
        private final CountDownLatch settled = new CountDownLatch(1);
        private final AtomicInteger failures = new AtomicInteger();
        private final AtomicReference<String> failure = new AtomicReference<>();

        @Override
        public void stateChanged() {
            PlaybackConversionPreparer current = preparer.get();
            if (current != null && current.state().pendingSources() == 0) {
                settled.countDown();
            }
        }

        @Override
        public void conversionFailed(String firstClipName, int otherClipsSharing, int targetRateHz, String reason) {
            failures.incrementAndGet();
            failure.set(firstClipName + "|" + otherClipsSharing + "|" + targetRateHz + "|" + reason);
        }

        void await() throws InterruptedException {
            assertThat(settled.await(30, TimeUnit.SECONDS)).as("the preparation settled").isTrue();
        }
    }

    private static PlaybackConversionPreparer preparer(SampleRateConversionCache cache,
                                                       PlaybackConversionPreparer.Conversion conversion,
                                                       Recorder recorder) {
        PlaybackConversionPreparer preparer = new PlaybackConversionPreparer(cache, conversion);
        recorder.preparer.set(preparer);
        preparer.setListener(recorder);
        return preparer;
    }

    @Test
    void aClipNeedingConversionIsConvertedOffTheCallingThreadAndThenFound() throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        AtomicReference<Thread> convertingThread = new AtomicReference<>();
        Recorder recorder = new Recorder();
        PlaybackConversionPreparer preparer = preparer(cache, (audio, nativeRateHz, targetRateHz, tier) -> {
            convertingThread.set(Thread.currentThread());
            return new float[1][480];
        }, recorder);
        AudioClip clip = clip("Vocal", new float[1][441]);

        preparer.prepare(List.of(track(clip)), 48_000, QualityTier.MEDIUM);
        recorder.await();

        assertThat(convertingThread.get()).isNotNull().isNotSameAs(Thread.currentThread());
        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .hasNumberOfRows(1);
        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM)[0])
                .hasSize(480);
        assertThat(preparer.state().failedSources()).isZero();
    }

    @Test
    void twoClipsSharingABufferMakeOneConversion() throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        AtomicInteger conversions = new AtomicInteger();
        Recorder recorder = new Recorder();
        PlaybackConversionPreparer preparer = preparer(cache, (audio, nativeRateHz, targetRateHz, tier) -> {
            conversions.incrementAndGet();
            return new float[1][480];
        }, recorder);
        float[][] shared = new float[1][441];
        AudioClip left = clip("Left half", shared);
        AudioClip right = clip("Right half", shared);

        preparer.prepare(List.of(track(left), track(right)), 48_000, QualityTier.MEDIUM);
        recorder.await();

        assertThat(conversions.get()).isEqualTo(1);
        assertThat(cache.find(right.getAudioData(), right.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .isNotNull();
    }

    @Test
    void aFailedConversionIsReportedOnceAndNotQueuedAgain() throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        AtomicInteger attempts = new AtomicInteger();
        Recorder recorder = new Recorder();
        PlaybackConversionPreparer preparer = preparer(cache, (audio, nativeRateHz, targetRateHz, tier) -> {
            attempts.incrementAndGet();
            throw new OutOfMemoryError("Java heap space");
        }, recorder);
        float[][] shared = new float[1][441];
        List<Track> tracks = List.of(track(clip("Drums", shared), clip("Drums.1", shared), clip("Drums.2", shared)));

        preparer.prepare(tracks, 48_000, QualityTier.MEDIUM);
        recorder.await();
        preparer.prepare(tracks, 48_000, QualityTier.MEDIUM);

        assertThat(recorder.failures.get()).isEqualTo(1);
        assertThat(recorder.failure.get()).isEqualTo("Drums|2|48000|not enough memory");
        assertThat(attempts.get()).as("the next sweep queues no retry").isEqualTo(1);
        assertThat(preparer.state().pendingSources()).isZero();
        assertThat(preparer.state().failedSources()).isEqualTo(1);
        Reference.reachabilityFence(tracks);
    }

    @Test
    void aRelinkedClipKeepsOnlyItsNewAudiosConversionOnceTheOldAudioIsCollected() throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        Recorder firstSweep = new Recorder();
        PlaybackConversionPreparer preparer = preparer(cache,
                (audio, nativeRateHz, targetRateHz, tier) -> new float[1][480], firstSweep);
        AudioClip clip = new AudioClip("Vocal", 0.0, 1.0, null);
        clip.setSourceRateMetadata(AT_44K);
        List<Track> tracks = List.of(track(clip));
        ReferenceQueue<float[][]> queue = new ReferenceQueue<>();
        WeakReference<float[][]> oldAudio = giveAudioAndConvert(clip, tracks, preparer, firstSweep, cache, queue);

        float[][] newAudio = new float[1][441];
        clip.setAudioData(newAudio);
        assertThat(awaitCollected(oldAudio, queue)).as("the old audio was collected").isTrue();
        Recorder secondSweep = new Recorder();
        secondSweep.preparer.set(preparer);
        preparer.setListener(secondSweep);
        preparer.prepare(tracks, 48_000, QualityTier.MEDIUM);
        secondSweep.await();

        assertThat(cache.size()).as("only the new audio's conversion is kept").isEqualTo(1);
        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .isNotNull();
        Reference.reachabilityFence(newAudio);
    }

    /**
     * Gives {@code clip} audio of its own, converts it through a sweep, and
     * returns a weak reference to that audio and nothing else of it.
     */
    private static WeakReference<float[][]> giveAudioAndConvert(AudioClip clip, List<Track> tracks,
                                                                PlaybackConversionPreparer preparer,
                                                                Recorder recorder, SampleRateConversionCache cache,
                                                                ReferenceQueue<float[][]> queue)
            throws InterruptedException {
        float[][] audio = new float[1][441];
        clip.setAudioData(audio);
        preparer.prepare(tracks, 48_000, QualityTier.MEDIUM);
        recorder.await();
        assertThat(cache.find(audio, AT_44K, 48_000, QualityTier.MEDIUM)).isNotNull();
        return new WeakReference<>(audio, queue);
    }

    /** Collects until {@code reference} is cleared or 30 s pass; whether it was cleared. */
    private static boolean awaitCollected(Reference<float[][]> reference, ReferenceQueue<float[][]> queue)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!reference.refersTo(null) && System.nanoTime() < deadline) {
            System.gc();
            queue.remove(100);
        }
        return reference.refersTo(null);
    }

    @Test
    void aSweepPlannedBeforeTheGenerationMovedQueuesNothingAndTheNextConvertsAtTheNewRate()
            throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        List<Integer> targets = new CopyOnWriteArrayList<>();
        Recorder recorder = new Recorder();
        PlaybackConversionPreparer preparer = preparer(cache, (audio, nativeRateHz, targetRateHz, tier) -> {
            targets.add(targetRateHz);
            return new float[1][960];
        }, recorder);
        AudioClip clip = clip("Keys", new float[1][441]);
        List<Track> tracks = List.of(track(clip));
        long plannedAtTheOldRate = cache.generation();
        cache.invalidateAll();   // the rate change lands after the sweep read the old rate

        preparer.prepare(tracks, 48_000, QualityTier.MEDIUM, plannedAtTheOldRate);
        assertThat(preparer.state().pendingSources()).as("the stale sweep queued nothing").isZero();
        preparer.prepare(tracks, 96_000, QualityTier.MEDIUM, cache.generation());
        recorder.await();

        assertThat(targets).as("only the new rate was converted").containsExactly(96_000);
        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 96_000, QualityTier.MEDIUM))
                .isNotNull();
    }

    @Test
    void theFirstSweepAfterTheGenerationMovesTellsTheListenerEvenWhenItQueuesNothing() {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        PlaybackConversionPreparer preparer = new PlaybackConversionPreparer(cache,
                (audio, nativeRateHz, targetRateHz, tier) -> new float[1][480]);
        List<PlaybackConversionPreparer.State> seen = new CopyOnWriteArrayList<>();
        preparer.setListener(new PlaybackConversionPreparer.Listener() {
            @Override
            public void stateChanged() {
                seen.add(preparer.state());
            }

            @Override
            public void conversionFailed(String firstClipName, int otherClipsSharing, int targetRateHz,
                                         String reason) {
            }
        });

        cache.invalidateAll();
        preparer.prepare(List.of(), 48_000, QualityTier.MEDIUM, cache.generation());

        assertThat(seen).as("the listener was told").isNotEmpty();
        PlaybackConversionPreparer.State last = seen.getLast();
        assertThat(last.generation()).isEqualTo(cache.generation());
        assertThat(last.pendingSources()).isZero();
    }

    @Test
    void aJobQueuedBeforeInvalidateAllStoresNothing() throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean returned = new AtomicBoolean();
        CountDownLatch finished = new CountDownLatch(1);
        PlaybackConversionPreparer preparer = new PlaybackConversionPreparer(cache,
                (audio, nativeRateHz, targetRateHz, tier) -> {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    returned.set(true);
                    return new float[1][480];
                });
        preparer.setListener(new PlaybackConversionPreparer.Listener() {
            @Override
            public void stateChanged() {
                if (returned.get()) {
                    finished.countDown();
                }
            }

            @Override
            public void conversionFailed(String firstClipName, int otherClipsSharing, int targetRateHz,
                                         String reason) {
            }
        });
        AudioClip clip = clip("Bass", new float[1][441]);

        try {
            preparer.prepare(List.of(track(clip)), 48_000, QualityTier.MEDIUM);
            assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
            cache.invalidateAll();
        } finally {
            release.countDown();
        }
        assertThat(finished.await(30, TimeUnit.SECONDS)).as("the job ended").isTrue();

        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .isNull();
        assertThat(cache.size()).isZero();
        assertThat(preparer.state().pendingSources()).as("no buffer is left pending").isZero();
    }

    @Test
    void jobsStillWaitingWhenTheGenerationMovesNeverConvertAndTheNextSweepConvertsEverySource()
            throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger oldStateConversions = new AtomicInteger();
        Recorder oldState = new Recorder();
        PlaybackConversionPreparer preparer = preparer(cache, (audio, nativeRateHz, targetRateHz, tier) -> {
            if (targetRateHz == 48_000) {
                oldStateConversions.incrementAndGet();
            }
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return new float[1][targetRateHz / 100];
        }, oldState);
        List<AudioClip> clips = List.of(clip("A", new float[1][441]), clip("B", new float[1][441]),
                clip("C", new float[1][441]), clip("D", new float[1][441]), clip("E", new float[1][441]),
                clip("F", new float[1][441]));
        List<Track> tracks = List.of(track(clips.toArray(AudioClip[]::new)));

        try {
            preparer.prepare(tracks, 48_000, QualityTier.MEDIUM);
            assertThat(entered.await(30, TimeUnit.SECONDS)).as("a conversion started").isTrue();
            cache.invalidateAll();
            assertThat(preparer.state().pendingSources()).isZero();
        } finally {
            release.countDown();
        }
        Recorder newState = new Recorder();
        preparer.setListener(newState);
        preparer.prepare(tracks, 96_000, QualityTier.MEDIUM);
        // Set only now: an old job ending before this sweep queued would otherwise read zero pending.
        newState.preparer.set(preparer);
        newState.stateChanged();
        newState.await();

        assertThat(oldStateConversions.get()).as("the jobs still waiting never converted").isLessThan(clips.size());
        for (AudioClip clip : clips) {
            assertThat(cache.find(clip.getAudioData(), AT_44K, 48_000, QualityTier.MEDIUM)).isNull();
            assertThat(cache.find(clip.getAudioData(), AT_44K, 96_000, QualityTier.MEDIUM)).isNotNull();
        }
        assertThat(preparer.state().pendingSources()).isZero();
        assertThat(preparer.state().failedSources()).isZero();
        assertThat(oldState.failures.get() + newState.failures.get()).as("no failure reported").isZero();
    }

    /** A pool queue whose removal of waiting jobs runs out of memory. */
    private static final class QueueThatCannotPurge extends LinkedBlockingQueue<Runnable> {
        @Override
        public boolean removeIf(Predicate<? super Runnable> filter) {
            throw new OutOfMemoryError();
        }
    }

    @Test
    void whenDroppingTheWaitingJobsRunsOutOfMemoryNoSourceStaysPendingAndTheNextSweepConvertsEverySource()
            throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger oldStateConversions = new AtomicInteger();
        Recorder oldState = new Recorder();
        PlaybackConversionPreparer preparer = new PlaybackConversionPreparer(cache,
                (audio, nativeRateHz, targetRateHz, tier) -> {
                    if (targetRateHz == 48_000) {
                        oldStateConversions.incrementAndGet();
                        entered.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return new float[1][targetRateHz / 100];
                }, new QueueThatCannotPurge());
        oldState.preparer.set(preparer);
        preparer.setListener(oldState);
        List<AudioClip> clips = List.of(clip("A", new float[1][441]), clip("B", new float[1][441]),
                clip("C", new float[1][441]), clip("D", new float[1][441]), clip("E", new float[1][441]),
                clip("F", new float[1][441]));
        List<Track> tracks = List.of(track(clips.toArray(AudioClip[]::new)));

        try {
            preparer.prepare(tracks, 48_000, QualityTier.MEDIUM);
            assertThat(entered.await(30, TimeUnit.SECONDS)).as("a conversion started").isTrue();
            cache.invalidateAll();
            assertThat(preparer.state().pendingSources()).as("no old source is left counted").isZero();
        } finally {
            release.countDown();
        }
        Recorder newState = new Recorder();
        preparer.setListener(newState);
        preparer.prepare(tracks, 96_000, QualityTier.MEDIUM);
        // Set only now: an old job ending before this sweep queued would otherwise read zero pending.
        newState.preparer.set(preparer);
        newState.stateChanged();
        newState.await();

        assertThat(oldStateConversions.get()).as("the stale jobs left queued never converted")
                .isLessThan(clips.size());
        for (AudioClip clip : clips) {
            assertThat(cache.find(clip.getAudioData(), AT_44K, 48_000, QualityTier.MEDIUM)).isNull();
            assertThat(cache.find(clip.getAudioData(), AT_44K, 96_000, QualityTier.MEDIUM)).isNotNull();
        }
        assertThat(preparer.state().pendingSources()).isZero();
        assertThat(preparer.state().failedSources()).isZero();
        assertThat(oldState.failures.get() + newState.failures.get()).as("no failure reported").isZero();
    }
}
