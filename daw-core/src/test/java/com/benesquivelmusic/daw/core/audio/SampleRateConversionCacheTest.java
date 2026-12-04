package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;
import org.junit.jupiter.api.Test;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SampleRateConversionCacheTest {

    private static final SourceRateMetadata AT_44K = SourceRateMetadata.of(44_100, 1);

    /** How long the collection may take at most: generous, as a full collection under load can be slow. */
    private static final Duration COLLECTION_LIMIT = Duration.ofSeconds(30);

    @Test
    void aStoredConversionIsFoundForItsBufferRateAndTier() {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] raw = new float[1][441];
        float[][] converted = new float[1][480];

        assertThat(cache.store(raw, 44_100, 48_000, QualityTier.MEDIUM, converted, cache.generation())).isTrue();

        assertThat(cache.find(raw, AT_44K, 48_000, QualityTier.MEDIUM)).as("a hit").isSameAs(converted);
        assertThat(cache.find(raw, AT_44K, 48_000, QualityTier.HIGH)).as("another tier misses").isNull();
        assertThat(cache.find(raw, AT_44K, 96_000, QualityTier.MEDIUM)).as("another rate misses").isNull();
        assertThat(cache.find(new float[1][441], AT_44K, 48_000, QualityTier.MEDIUM))
                .as("another array misses").isNull();
    }

    @Test
    void aBufferThatNeedsNoConversionIsItsOwnResult() {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] raw = new float[1][100];

        assertThat(cache.find(raw, null, 48_000, QualityTier.MEDIUM)).isSameAs(raw);
        assertThat(cache.find(raw, SourceRateMetadata.of(48_000, 1), 48_000, QualityTier.MEDIUM)).isSameAs(raw);
        assertThat(cache.size()).isZero();
    }

    @Test
    void twoClipsSharingOneBufferAreServedByOneEntry() {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] shared = new float[1][441];
        AudioClip left = new AudioClip("left", 0.0, 1.0, null);
        AudioClip right = new AudioClip("right", 1.0, 1.0, null);
        left.setSourceRateMetadata(AT_44K);
        left.setAudioData(shared);
        right.setSourceRateMetadata(AT_44K);
        right.setAudioData(shared);
        float[][] converted = new float[1][480];

        cache.store(shared, 44_100, 48_000, QualityTier.MEDIUM, converted, cache.generation());

        assertThat(cache.find(left.getAudioData(), left.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .isSameAs(converted);
        assertThat(cache.find(right.getAudioData(), right.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .isSameAs(converted);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void aStoreWhoseGenerationHasMovedIsNotServed() {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] raw = new float[1][441];
        long before = cache.generation();
        cache.store(raw, 44_100, 48_000, QualityTier.MEDIUM, new float[1][480], before);

        cache.invalidateAll();

        assertThat(cache.find(raw, AT_44K, 48_000, QualityTier.MEDIUM)).as("invalidated").isNull();
        assertThat(cache.store(raw, 44_100, 48_000, QualityTier.MEDIUM, new float[1][480], before))
                .as("a conversion begun before the invalidation").isFalse();
        assertThat(cache.find(raw, AT_44K, 48_000, QualityTier.MEDIUM)).isNull();
        assertThat(cache.size()).isZero();
    }

    @Test
    void manyBuffersFindTheirOwnConversionsAndACollectedBufferReleasesItsConversion()
            throws InterruptedException {
        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] held = new float[1][441];
        float[][] heldConversion = new float[1][480];
        cache.store(held, 44_100, 48_000, QualityTier.MEDIUM, heldConversion, cache.generation());
        ReferenceQueue<float[][]> queue = new ReferenceQueue<>();

        List<WeakReference<float[][]>> dropped = storeConversionsOfBuffersNothingHolds(cache, 80, queue);

        assertThat(awaitCollected(dropped, queue)).as("the dropped buffers were collected").isTrue();
        cache.releaseCollected();
        assertThat(cache.find(held, AT_44K, 48_000, QualityTier.MEDIUM)).isSameAs(heldConversion);
        assertThat(cache.size()).isEqualTo(1);
    }

    /**
     * Stores a conversion for each of {@code count} new buffers, checks that
     * each finds its own, and returns weak references to the buffers and
     * nothing else of them.
     */
    private static List<WeakReference<float[][]>> storeConversionsOfBuffersNothingHolds(
            SampleRateConversionCache cache, int count, ReferenceQueue<float[][]> queue) {
        List<float[][]> buffers = new ArrayList<>();
        List<float[][]> conversions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            float[][] buffer = new float[1][441];
            float[][] converted = new float[1][480];
            buffers.add(buffer);
            conversions.add(converted);
            assertThat(cache.store(buffer, 44_100, 48_000, QualityTier.MEDIUM, converted, cache.generation()))
                    .isTrue();
        }
        for (int i = 0; i < count; i++) {
            assertThat(cache.find(buffers.get(i), AT_44K, 48_000, QualityTier.MEDIUM))
                    .as("buffer %d", i).isSameAs(conversions.get(i));
        }
        List<WeakReference<float[][]>> references = new ArrayList<>();
        for (float[][] buffer : buffers) {
            references.add(new WeakReference<>(buffer, queue));
        }
        return references;
    }

    /** Collects until every reference is cleared or 30 s pass; whether all were cleared. */
    private static boolean awaitCollected(List<WeakReference<float[][]>> references, ReferenceQueue<float[][]> queue)
            throws InterruptedException {
        long deadline = System.nanoTime() + COLLECTION_LIMIT.toNanos();
        while (!allCleared(references) && System.nanoTime() < deadline) {
            System.gc();
            queue.remove(100);
        }
        return allCleared(references);
    }

    private static boolean allCleared(List<WeakReference<float[][]>> references) {
        for (WeakReference<float[][]> reference : references) {
            if (!reference.refersTo(null)) {
                return false;
            }
        }
        return true;
    }
}
