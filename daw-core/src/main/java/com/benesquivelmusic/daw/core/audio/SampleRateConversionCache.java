package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.annotation.RealTimeSafe;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The conversions of clip audio to the playback rate, one per native buffer.
 *
 * <p>An entry is keyed by the native {@code float[][]} itself (an array
 * hashes and compares by identity), so every clip that shares one buffer —
 * split halves, duplicates, pastes, glue and comp output — is served by one
 * conversion, and a clip whose audio is replaced by another array can never
 * be served the old array's conversion. The entry records the native rate,
 * the target rate and the quality tier it was made at; a lookup that asks
 * for anything else misses.</p>
 *
 * <p>Nothing here converts. {@link PlaybackConversionPreparer} converts off
 * the audio thread and calls {@link #store}; the render thread and a bounce
 * only call {@link #find}, which is one {@link ConcurrentHashMap#get}: no
 * allocation, no lock.</p>
 *
 * <p>{@link #invalidateAll()} drops every entry and moves the
 * {@linkplain #generation() generation}. A conversion begun before the move
 * is refused by {@link #store}, so a rate change, a quality-tier change or a
 * project release can never be followed by a late entry from the old
 * state.</p>
 */
public final class SampleRateConversionCache {

    private record Entry(int nativeRateHz, int targetRateHz, QualityTier tier, float[][] converted) { }

    private final ConcurrentMap<float[][], Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();

    /**
     * Returns the buffer at {@code targetRateHz} without converting: the
     * {@code nativeBuffer} itself when {@code metadata} is {@code null} or
     * needs no conversion to {@code targetRateHz}, the stored conversion of
     * that very array when one matches the native rate, the target rate and
     * the tier, else {@code null}.
     *
     * @param nativeBuffer the clip's native buffer ({@code [channel][sample]})
     * @param metadata     the clip's rate record, or {@code null}
     * @param targetRateHz the rate to play at, in Hz (positive)
     * @param tier         the quality tier
     * @return the buffer at {@code targetRateHz}, or {@code null} when its
     *         conversion is not stored
     */
    @RealTimeSafe
    public float[][] find(float[][] nativeBuffer, SourceRateMetadata metadata,
                          int targetRateHz, QualityTier tier) {
        if (metadata == null || !metadata.requiresConversion(targetRateHz)) {
            return nativeBuffer;
        }
        if (nativeBuffer == null) {
            return null;
        }
        Entry entry = entries.get(nativeBuffer);
        if (entry == null || entry.nativeRateHz() != metadata.nativeRateHz()
                || entry.targetRateHz() != targetRateHz || entry.tier() != tier) {
            return null;
        }
        return entry.converted();
    }

    /**
     * Returns the generation, which {@link #invalidateAll()} moves. A
     * conversion captures it before it starts and hands it to
     * {@link #store}.
     *
     * @return the current generation
     */
    public long generation() {
        return generation.get();
    }

    /**
     * Stores the conversion of {@code nativeBuffer}, replacing any entry for
     * that array, unless the generation has moved since {@code generation}
     * was read.
     *
     * @param nativeBuffer the native buffer that was converted
     * @param nativeRateHz the rate of {@code nativeBuffer}, in Hz
     * @param targetRateHz the rate of {@code converted}, in Hz
     * @param tier         the quality tier the conversion was made at
     * @param converted    the conversion
     * @param generation   the {@linkplain #generation() generation} read
     *                     before the conversion started
     * @return {@code true} if the conversion was stored and is served
     */
    public boolean store(float[][] nativeBuffer, int nativeRateHz, int targetRateHz,
                         QualityTier tier, float[][] converted, long generation) {
        Objects.requireNonNull(nativeBuffer, "nativeBuffer must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        Objects.requireNonNull(converted, "converted must not be null");
        if (this.generation.get() != generation) {
            return false;
        }
        Entry entry = new Entry(nativeRateHz, targetRateHz, tier, converted);
        entries.put(nativeBuffer, entry);
        // An invalidateAll between the check above and the put has already
        // cleared the map; take back the entry it could not see.
        if (this.generation.get() != generation) {
            entries.remove(nativeBuffer, entry);
            return false;
        }
        return true;
    }

    /**
     * Drops every stored conversion and moves the generation — on a change of
     * the playback rate or the quality tier, and when a project is released.
     */
    public void invalidateAll() {
        generation.incrementAndGet();
        entries.clear();
    }

    /** Returns the current number of stored conversions (for diagnostics). */
    public int size() {
        return entries.size();
    }
}
