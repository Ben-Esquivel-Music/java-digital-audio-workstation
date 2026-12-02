package com.benesquivelmusic.daw.app.ui.peaks;

import com.benesquivelmusic.daw.core.audio.AudioClip;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PeakCacheTest {

    @Test
    void aBufferIsSummarisedOnceHoweverOftenItIsLookedUp() {
        List<Runnable> queuedComputes = new ArrayList<>();
        AtomicInteger summaries = new AtomicInteger();
        PeakCache cache = new PeakCache(queuedComputes::add, Runnable::run, audio -> {
            summaries.incrementAndGet();
            return PeakPyramid.of(audio);
        });
        float[][] audio = loud(4_096);

        for (int paint = 0; paint < 5; paint++) {
            assertThat(cache.lookup(audio)).as("pending: nothing to draw yet").isEmpty();
        }
        assertThat(queuedComputes).as("one compute for the buffer, not one per paint").hasSize(1);

        queuedComputes.getFirst().run();
        for (int paint = 0; paint < 5; paint++) {
            assertThat(cache.lookup(audio)).isPresent();
        }
        assertThat(summaries).hasValue(1);
        assertThat(queuedComputes).hasSize(1);
    }

    @Test
    void splitHalvesShareOnePyramidAndAReplacedBufferGetsItsOwn() {
        AtomicInteger summaries = new AtomicInteger();
        PeakCache cache = new PeakCache(Runnable::run, Runnable::run, audio -> {
            summaries.incrementAndGet();
            return PeakPyramid.of(audio);
        });
        AudioClip clip = new AudioClip("Loop", 0.0, 8.0, null);
        clip.setAudioData(loud(4_096));
        AudioClip secondHalf = clip.splitAt(4.0);

        PeakPyramid first = cache.lookup(clip.getAudioData()).orElseThrow();
        PeakPyramid second = cache.lookup(secondHalf.getAudioData()).orElseThrow();
        assertThat(second).as("the halves read one buffer").isSameAs(first);
        assertThat(summaries).hasValue(1);

        secondHalf.setAudioData(loud(4_096));
        PeakPyramid replaced = cache.lookup(secondHalf.getAudioData()).orElseThrow();
        assertThat(replaced).as("an equal but new buffer is its own audio").isNotSameAs(first);
        assertThat(summaries).hasValue(2);
    }

    @Test
    void aSummaryThatThrowsIsMarkedFailedAndNeverRetried() {
        AtomicInteger attempts = new AtomicInteger();
        PeakCache cache = new PeakCache(Runnable::run, Runnable::run, _ -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("jagged buffer");
        });
        float[][] audio = loud(1_024);

        for (int paint = 0; paint < 10; paint++) {
            assertThat(cache.lookup(audio)).as("a failed buffer draws the plain body").isEmpty();
        }
        assertThat(attempts).as("no compute storm: one attempt, never retried").hasValue(1);
    }

    @Test
    void everyResultFinishedInOnePulseIsInstalledThoughTheDrainPostCoalesces() {
        AtomicReference<Runnable> coalescedDrain = new AtomicReference<>();
        PeakCache cache = new PeakCache(Runnable::run, coalescedDrain::set);
        float[][] verse = loud(1_024);
        float[][] chorus = loud(2_048);
        float[][] bridge = loud(3_072);

        cache.lookup(verse);
        cache.lookup(chorus);
        cache.lookup(bridge);
        coalescedDrain.get().run();

        assertThat(cache.lookup(verse)).isPresent();
        assertThat(cache.lookup(chorus)).isPresent();
        assertThat(cache.lookup(bridge)).isPresent();
    }

    private static float[][] loud(int frames) {
        float[] channel = new float[frames];
        for (int frame = 0; frame < frames; frame++) {
            channel[frame] = frame % 2 == 0 ? 0.9f : -0.9f;
        }
        return new float[][]{channel};
    }
}
