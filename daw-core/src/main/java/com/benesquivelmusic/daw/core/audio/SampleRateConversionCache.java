package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.annotation.RealTimeSafe;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The conversions of clip audio to the playback rate, one per native buffer.
 *
 * <p>A conversion is found by the identity of the native {@code float[][]}
 * itself, so every clip that shares one buffer — split halves, duplicates,
 * pastes, glue and comp output — is served by one conversion, and a clip
 * whose audio is replaced by another array can never be served the old
 * array's conversion. Each conversion records the native rate, the target
 * rate and the quality tier it was made at; a lookup that asks for anything
 * else misses.</p>
 *
 * <p>A conversion is kept while its native buffer is reachable from the
 * session — a clip on a track or a take lane, the undo history, the
 * clipboard, a running export or conversion job — because Undo, Redo and
 * Paste of such a clip must sound at once. The cache holds the native buffer
 * only weakly, never through its conversion, so it pins nothing: once that
 * audio has been collected, {@link #releaseCollected()} or the next
 * {@link #store} drops its conversion.</p>
 *
 * <p>Nothing here converts. {@link PlaybackConversionPreparer} converts off
 * the audio thread and calls {@link #store}; the render thread and a bounce
 * only call {@link #find}, which reads one published table and probes it by
 * identity: no allocation, no lock. Every writer builds a new table under one
 * private lock and publishes it; a published table is never written.</p>
 *
 * <p>{@link #invalidateAll()} drops every conversion and moves the
 * {@linkplain #generation() generation}. A conversion begun before the move
 * is refused by {@link #store}, so a rate change, a quality-tier change or a
 * project release can never be followed by a late entry from the old
 * state.</p>
 */
public final class SampleRateConversionCache {

    /**
     * One conversion. {@code hash} is the identity hash the source was placed
     * by, kept so a rebuild never has to strengthen the referent to rehash it.
     */
    private record Slot(WeakReference<float[][]> source, int hash, int nativeRateHz, int targetRateHz,
                        QualityTier tier, float[][] converted) { }

    private static final int MINIMUM_LENGTH = 2;

    // Guards every writer of table and every move of generation; held only
    // for a rebuild, which calls nothing outward and takes no other lock.
    private final Object lock = new Object();
    private final AtomicLong generation = new AtomicLong();
    // Open addressing by identity hash, length a power of two, at most half
    // full so a probe always reaches a null slot.
    private volatile Slot[] table = new Slot[MINIMUM_LENGTH];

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
        Slot[] slots = table;
        int mask = slots.length - 1;
        int index = System.identityHashCode(nativeBuffer) & mask;
        while (true) {
            Slot slot = slots[index];
            if (slot == null) {
                return null;
            }
            // A slot whose source was collected is not a terminator: the
            // buffer asked for may have been placed past it.
            if (slot.source().refersTo(nativeBuffer)) {
                if (slot.nativeRateHz() != metadata.nativeRateHz()
                        || slot.targetRateHz() != targetRateHz || slot.tier() != tier) {
                    return null;
                }
                return slot.converted();
            }
            index = (index + 1) & mask;
        }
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
     * was read. Conversions whose source has been collected are dropped on
     * the way.
     *
     * @param nativeBuffer the native buffer that was converted
     * @param nativeRateHz the rate of {@code nativeBuffer}, in Hz
     * @param targetRateHz the rate of {@code converted}, in Hz
     * @param tier         the quality tier the conversion was made at
     * @param converted    the conversion; it must not be {@code nativeBuffer}
     *                     itself, which it would keep reachable
     * @param generation   the {@linkplain #generation() generation} read
     *                     before the conversion started
     * @return {@code true} if the conversion was stored and is served
     */
    public boolean store(float[][] nativeBuffer, int nativeRateHz, int targetRateHz,
                         QualityTier tier, float[][] converted, long generation) {
        Objects.requireNonNull(nativeBuffer, "nativeBuffer must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        Objects.requireNonNull(converted, "converted must not be null");
        Slot added = new Slot(new WeakReference<>(nativeBuffer), System.identityHashCode(nativeBuffer),
                nativeRateHz, targetRateHz, tier, converted);
        synchronized (lock) {
            if (this.generation.get() != generation) {
                return false;
            }
            table = rebuilt(table, nativeBuffer, added);
            return true;
        }
    }

    /**
     * Drops every stored conversion and moves the generation — on a change of
     * the playback rate or the quality tier, and when a project is released.
     */
    public void invalidateAll() {
        synchronized (lock) {
            generation.incrementAndGet();
            table = new Slot[MINIMUM_LENGTH];
        }
    }

    /**
     * Drops the conversions whose native buffer has been collected. Takes the
     * lock and builds a new table only when there is one to drop.
     */
    public void releaseCollected() {
        if (!holdsCollected(table)) {
            return;
        }
        synchronized (lock) {
            Slot[] current = table;
            if (holdsCollected(current)) {
                table = rebuilt(current, null, null);
            }
        }
    }

    /**
     * Returns the number of conversions the published table holds, counting
     * those whose source was collected but not yet released (a diagnostic).
     */
    public int size() {
        int count = 0;
        for (Slot slot : table) {
            if (slot != null) {
                count++;
            }
        }
        return count;
    }

    private static boolean holdsCollected(Slot[] slots) {
        for (Slot slot : slots) {
            if (slot != null && slot.source().refersTo(null)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A new table with every slot of {@code current} whose source is neither
     * collected nor {@code replaced}, plus {@code added} when not {@code null}.
     * A source collected between the two passes is only left out, so the
     * count stays an upper bound and the table at most half full.
     */
    private static Slot[] rebuilt(Slot[] current, float[][] replaced, Slot added) {
        int needed = added == null ? 0 : 1;
        for (Slot slot : current) {
            if (keeps(slot, replaced)) {
                needed++;
            }
        }
        int length = MINIMUM_LENGTH;
        while (length < 2 * needed) {
            length <<= 1;
        }
        Slot[] next = new Slot[length];
        for (Slot slot : current) {
            if (keeps(slot, replaced)) {
                place(next, slot);
            }
        }
        if (added != null) {
            place(next, added);
        }
        return next;
    }

    private static boolean keeps(Slot slot, float[][] replaced) {
        return slot != null && !slot.source().refersTo(null)
                && (replaced == null || !slot.source().refersTo(replaced));
    }

    private static void place(Slot[] into, Slot slot) {
        int mask = into.length - 1;
        int index = slot.hash() & mask;
        while (into[index] != null) {
            index = (index + 1) & mask;
        }
        into[index] = slot;
    }
}
