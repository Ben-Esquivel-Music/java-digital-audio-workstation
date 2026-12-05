package com.benesquivelmusic.daw.app.ui;

import javafx.application.Platform;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The decode worker of an {@link AudioImportController} under test: one
 * thread runs the batches in order, each held until {@link #release()}, and
 * records whether it ran on the FX thread.
 * {@link #close()} releases and stops it; call it in a {@code finally}.
 */
final class HeldImportWorker implements Executor, AutoCloseable {

    /** The bound of every wait on the worker and on the FX thread. */
    static final Duration GUARD = Duration.ofSeconds(10);

    private final ExecutorService thread = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon(true).name("held-audio-import").factory());
    private final CountDownLatch release = new CountDownLatch(1);
    /** Whether each batch that started ran on the FX thread. */
    final List<Boolean> ranOnFx = new CopyOnWriteArrayList<>();

    /** A worker that runs each batch at once. */
    static HeldImportWorker released() {
        HeldImportWorker worker = new HeldImportWorker();
        worker.release();
        return worker;
    }

    @Override
    public void execute(Runnable task) {
        thread.execute(() -> {
            try {
                release.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            ranOnFx.add(Platform.isFxApplicationThread());
            task.run();
        });
    }

    /** Lets every held batch run, and every later one at once. */
    void release() {
        release.countDown();
    }

    /**
     * Waits until every batch handed over so far has decoded, then for two FX
     * turns: one for the landings the batches posted, one for the strip
     * updates those landings posted in turn.
     */
    void awaitLanded() throws Exception {
        thread.submit(() -> { }).get(GUARD.toMillis(), TimeUnit.MILLISECONDS);
        runOnFx(() -> { });
        runOnFx(() -> { });
    }

    @Override
    public void close() throws InterruptedException {
        release();
        thread.shutdown();
        assertThat(thread.awaitTermination(GUARD.toMillis(), TimeUnit.MILLISECONDS))
                .as("the import worker stopped within %s", GUARD).isTrue();
    }

    /** Runs {@code action} on the FX thread and rethrows what it threw; bounded at {@link #GUARD}. */
    static void runOnFx(Runnable action) throws Exception {
        onFx(() -> {
            action.run();
            return null;
        });
    }

    /** Returns what {@code action} returns on the FX thread; bounded at {@link #GUARD}. */
    static <T> T onFx(java.util.concurrent.Callable<T> action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                result.set(action.call());
            } catch (Throwable t) {
                thrown.set(t);
            } finally {
                done.countDown();
            }
        });
        assertThat(done.await(GUARD.toMillis(), TimeUnit.MILLISECONDS))
                .as("the FX action returned within %s", GUARD).isTrue();
        if (thrown.get() instanceof Error error) {
            throw error;
        }
        if (thrown.get() instanceof Exception exception) {
            throw exception;
        }
        return result.get();
    }
}
