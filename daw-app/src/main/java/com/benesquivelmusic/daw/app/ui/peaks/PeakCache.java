package com.benesquivelmusic.daw.app.ui.peaks;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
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
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The window's one store of {@link PeakPyramid}s, keyed on the identity of
 * the audio buffer they summarise (342-R21).
 *
 * <p>A buffer is never written after it is published (see
 * {@code AudioClip.setAudioData}): split halves, duplicates, comps and glued
 * clips share one array and so one pyramid, and every edit that changes the
 * audio installs a new array, which gets its own. Keys are weak, so an entry
 * lives as long as something (a clip, the undo history) holds its buffer.
 * Callers look a clip up by its current {@code getAudioData()}, read once
 * per paint, never by clip id.</p>
 *
 * <p>Threading: the map and its pending and failed markers are touched on
 * the FX thread only. Each buffer is summarised once, on a compute thread;
 * a summary that throws marks the buffer failed and is never retried.
 * Results go into a queue and are installed by one drain on the FX thread,
 * posted under one key, so no result is lost to the dispatcher's
 * latest-wins coalescing; after a drain that installed anything, every
 * drain listener runs once.</p>
 */
public final class PeakCache {

    private static final Logger LOG = Logger.getLogger(PeakCache.class.getName());

    private sealed interface Entry permits Marker, Ready {
    }

    private enum Marker implements Entry {
        PENDING,
        FAILED
    }

    private record Ready(PeakPyramid pyramid) implements Entry {
    }

    /** A finished summary; {@code pyramid} is {@code null} when it failed. */
    private record Completion(WeakReference<float[][]> buffer, PeakPyramid pyramid) {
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
     * The pyramid of {@code audio}, starting its one summary on the first
     * lookup. FX thread.
     *
     * @param audio the buffer, may be {@code null}
     * @return the pyramid, or empty while it is pending, after it failed, or
     *         for no buffer
     */
    public Optional<PeakPyramid> lookup(float[][] audio) {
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
        return entry instanceof Ready(PeakPyramid pyramid) ? Optional.of(pyramid) : Optional.empty();
    }

    /**
     * Registers {@code listener} to run on the FX thread after each drain
     * that installed a pyramid, so its view repaints. FX thread.
     *
     * @param listener the repaint
     * @return removes the listener
     */
    public Runnable addDrainListener(Runnable listener) {
        Objects.requireNonNull(listener, "listener must not be null");
        drainListeners.add(listener);
        return () -> drainListeners.remove(listener);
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
        completions.add(new Completion(buffer, pyramid));
        try {
            drainPoster.accept(drainTask);
        } catch (IllegalStateException toolkitGone) {
            LOG.log(Level.FINE, "Waveform peaks finished after the FX toolkit exited", toolkitGone);
        }
    }

    /** FX thread: installs every queued result, then repaints once. */
    private void drain() {
        boolean installed = false;
        Completion completion;
        while ((completion = completions.poll()) != null) {
            float[][] audio = completion.buffer().get();
            if (audio == null) {
                continue;
            }
            PeakPyramid pyramid = completion.pyramid();
            entries.put(audio, pyramid == null ? Marker.FAILED : new Ready(pyramid));
            installed = true;
        }
        if (installed) {
            for (Runnable listener : List.copyOf(drainListeners)) {
                listener.run();
            }
        }
    }
}
