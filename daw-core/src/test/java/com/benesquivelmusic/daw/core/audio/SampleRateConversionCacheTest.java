package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SampleRateConversionCacheTest {

    private static final SourceRateMetadata AT_44K = SourceRateMetadata.of(44_100, 1);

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
}
