package com.benesquivelmusic.daw.core.audio.classpath;

import com.benesquivelmusic.daw.core.audio.EffectsChain;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The program {@code InsertChainEditRealtimeTest} runs in a JVM of its own,
 * under {@code -Xint}: it measures the bytes a render thread allocates while
 * it renders a channel's prepared effects chain and another thread adds,
 * moves, bypasses, re-enables and removes an insert of that channel. In the
 * test's own JVM the measuring thread is also the one whose call counts trip
 * the JIT's compile requests, and HotSpot allocates on the requesting thread
 * (it loads the classes a method's signature names and resolves its string
 * constants), so the figure there depends on when the compiler queue gets to
 * a method. An interpreted JVM makes no compile request, and no escape
 * analysis can hide an allocation either.
 *
 * <p>Before its measured window the render thread executes every branch the
 * edits can expose: a two- and a three-insert chain, and the dry copy of an
 * insert bypassed while the chain it renders still holds it, which only a
 * block that reads the chain between a bypass and the rebuild after it runs.
 * It then renders through the window's own code once, with the edits
 * running, so the measured window executes nothing for the first time. Every
 * block is checked: it must come out whole, at one gain of a complete chain.</p>
 *
 * <p>It prints {@code supported\tfalse} and ends when the JVM cannot measure
 * a thread's allocation. Otherwise it prints {@code supported\ttrue}, then
 * {@code chain\t<allocated bytes>\t<blocks rendered>\t<edit cycles completed>}
 * for the window, and last the same line for a channel whose first insert is
 * an {@link AllocatingHalfGainProcessor}, with {@code fixture} in place of
 * {@code chain}. The blocks and the edit cycles are the ones inside the
 * window. It exits 0; anything thrown, a wrong block included, ends it with
 * its stack trace and a non-zero exit.</p>
 *
 * <p>Its package is one daw.core does not have, so the child's class path can
 * hold it: a package of the named module would hide it.</p>
 */
public final class InsertChainEditAllocationMain {

    /**
     * The blocks the render thread renders in the measured window, at least:
     * about 13 seconds of audio at 48 kHz in blocks of 32 frames.
     */
    public static final long MIN_WINDOW_BLOCKS = 20_000;
    /**
     * The edit cycles (add, move, bypass, re-enable, remove) the editing
     * thread completes inside the measured window, at least: 2,500 chain
     * rebuilds published while the render thread reads them.
     */
    public static final long MIN_WINDOW_EDIT_CYCLES = 500;

    private static final int FRAMES = 32;
    private static final int WARM_UP_BLOCKS = 200;
    private static final int WARM_UP_EDIT_CYCLES = 50;
    private static final int WARM_UP_BLOCKS_PER_EDIT = 10;
    private static final long REHEARSAL_BLOCKS = 2_000;
    private static final long REHEARSAL_EDIT_CYCLES = 50;
    private static final long WINDOW_LIMIT_NANOS = Duration.ofSeconds(20).toNanos();
    private static final Duration RENDER_LIMIT = Duration.ofSeconds(60);
    private static final Duration EDIT_STOP_LIMIT = Duration.ofSeconds(10);
    private static final long WARM_UP_LIMIT_SECONDS = 60;

    private InsertChainEditAllocationMain() {
    }

    /**
     * Runs the program.
     *
     * @param args none
     * @throws InterruptedException when the main thread is interrupted
     */
    public static void main(String[] args) throws InterruptedException {
        com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) {
            System.out.println("supported\tfalse");
            System.out.flush();
            System.exit(0);
        }
        bean.setThreadAllocatedMemoryEnabled(true);
        System.out.println("supported\ttrue");
        print("chain", measure(bean, "chain", new HalfGainProcessor()));
        print("fixture", measure(bean, "fixture", new AllocatingHalfGainProcessor()));
        System.out.flush();
        System.exit(0);
    }

    private static void print(String kind, Window window) {
        System.out.println(kind + "\t" + window.allocatedBytes() + "\t" + window.blocks() + "\t"
                + window.editCycles());
    }

    private static Window measure(com.sun.management.ThreadMXBean bean, String kind, AudioProcessor firstProcessor)
            throws InterruptedException {
        MixerChannel channel = new MixerChannel(kind);
        channel.prepareEffectsChain(1, FRAMES);
        channel.addInsert(new InsertSlot("First", firstProcessor));
        channel.addInsert(new InsertSlot("Second", new HalfGainProcessor()));
        InsertSlot third = new InsertSlot("Third", new HalfGainProcessor());
        Editor editor = new Editor(channel, third);
        Renderer renderer = new Renderer(bean, channel, third, editor);
        // Daemon threads: a failure the main thread throws ends the JVM even while one of them still runs.
        Thread renderThread = Thread.ofPlatform().daemon(true).name(kind + " render").start(renderer);
        Thread editThread = null;
        try {
            if (!renderer.warmedUp.await(WARM_UP_LIMIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException(kind + ": the render thread's warm-up did not end in "
                        + WARM_UP_LIMIT_SECONDS + " s");
            }
            renderer.rethrowFailure(kind);
            editThread = Thread.ofPlatform().daemon(true).name(kind + " edits").start(editor);
            renderer.openWindows();
            if (!renderThread.join(RENDER_LIMIT)) {
                throw new IllegalStateException(kind + ": the render thread did not end in " + RENDER_LIMIT);
            }
        } finally {
            renderer.release();
            editor.stop();
            if (editThread != null) {
                editThread.join(EDIT_STOP_LIMIT);
            }
        }
        if (editThread.isAlive()) {
            throw new IllegalStateException(kind + ": the editing thread did not stop in " + EDIT_STOP_LIMIT);
        }
        renderer.rethrowFailure(kind);
        editor.rethrowFailure(kind);
        return renderer.window;
    }

    private record Window(long allocatedBytes, long blocks, long editCycles) {
    }

    /** The editing thread: the five edits of one cycle, again and again until stopped. */
    private static final class Editor implements Runnable {

        private final MixerChannel channel;
        private final InsertSlot third;
        private final AtomicLong completedCycles = new AtomicLong();
        private volatile boolean stopped;
        private volatile Throwable failure;

        Editor(MixerChannel channel, InsertSlot third) {
            this.channel = channel;
            this.third = third;
        }

        @Override
        public void run() {
            try {
                while (!stopped) {
                    channel.addInsert(third);
                    channel.moveInsert(2, 0);
                    channel.setInsertBypassed(0, true);
                    channel.setInsertBypassed(0, false);
                    channel.removeInsert(third);
                    completedCycles.incrementAndGet();
                }
            } catch (Throwable thrown) {
                failure = thrown;
            }
        }

        long completedCycles() {
            return completedCycles.get();
        }

        void stop() {
            stopped = true;
        }

        void rethrowFailure(String kind) {
            Throwable thrown = failure;
            if (thrown != null) {
                throw new IllegalStateException(kind + ": the editing thread failed", thrown);
            }
        }
    }

    /** The render thread: the warm-up, then a rehearsal of the window, then the measured window. */
    private static final class Renderer implements Runnable {

        private final com.sun.management.ThreadMXBean bean;
        private final MixerChannel channel;
        private final InsertSlot third;
        private final Editor editor;
        private final float[][] input = new float[1][FRAMES];
        private final float[][] output = new float[1][FRAMES];
        private final CountDownLatch warmedUp = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private volatile boolean windowsOpened;
        private volatile Throwable failure;
        private volatile Window window;

        Renderer(com.sun.management.ThreadMXBean bean, MixerChannel channel, InsertSlot third, Editor editor) {
            this.bean = bean;
            this.channel = channel;
            this.third = third;
            this.editor = editor;
            Arrays.fill(input[0], 1f);
        }

        @Override
        public void run() {
            try {
                warmUp();
                warmedUp.countDown();
                released.await();
                if (windowsOpened) {
                    renderWindow(REHEARSAL_BLOCKS, REHEARSAL_EDIT_CYCLES);
                    window = renderWindow(MIN_WINDOW_BLOCKS, MIN_WINDOW_EDIT_CYCLES);
                }
            } catch (Throwable thrown) {
                failure = thrown;
                warmedUp.countDown();
            }
        }

        void openWindows() {
            windowsOpened = true;
            released.countDown();
        }

        void release() {
            released.countDown();
        }

        void rethrowFailure(String kind) {
            Throwable thrown = failure;
            if (thrown != null) {
                throw new IllegalStateException(kind + ": the render thread failed", thrown);
            }
        }

        private void warmUp() {
            renderAndVerify(WARM_UP_BLOCKS);
            for (int cycle = 0; cycle < WARM_UP_EDIT_CYCLES; cycle++) {
                channel.addInsert(third);
                renderAndVerify(WARM_UP_BLOCKS_PER_EDIT);
                channel.moveInsert(2, 0);
                renderAndVerify(WARM_UP_BLOCKS_PER_EDIT);
                // The state a block meets between setInsertBypassed's bypass and its rebuild, without the race.
                third.setBypassed(true);
                renderAndVerify(WARM_UP_BLOCKS_PER_EDIT);
                third.setBypassed(false);
                channel.setInsertBypassed(0, true);
                renderAndVerify(WARM_UP_BLOCKS_PER_EDIT);
                channel.setInsertBypassed(0, false);
                renderAndVerify(WARM_UP_BLOCKS_PER_EDIT);
                channel.removeInsert(third);
                renderAndVerify(WARM_UP_BLOCKS_PER_EDIT);
            }
        }

        /**
         * Renders until both minimums are met, or the window's time limit
         * passes, between two readings of this thread's allocation; the
         * window it returns is built after the second reading.
         */
        private Window renderWindow(long minBlocks, long minEditCycles) {
            long thread = Thread.currentThread().threadId();
            long before = bean.getThreadAllocatedBytes(thread);
            long cyclesAtOpen = editor.completedCycles();
            long deadline = System.nanoTime() + WINDOW_LIMIT_NANOS;
            long blocks = 0;
            while ((blocks < minBlocks || editor.completedCycles() - cyclesAtOpen < minEditCycles)
                    && System.nanoTime() - deadline < 0) {
                renderAndVerifyBlock();
                blocks++;
            }
            long editCycles = editor.completedCycles() - cyclesAtOpen;
            long allocated = bean.getThreadAllocatedBytes(thread) - before;
            return new Window(allocated, blocks, editCycles);
        }

        private void renderAndVerify(int blocks) {
            for (int block = 0; block < blocks; block++) {
                renderAndVerifyBlock();
            }
        }

        private void renderAndVerifyBlock() {
            EffectsChain chain = channel.getEffectsChain();
            chain.process(input, output, FRAMES);
            float value = output[0][0];
            if (value != 0.125f && value != 0.25f && value != 0.5f) {
                throw new AssertionError("Incomplete insert publication: a block came out at " + value);
            }
            for (float sample : output[0]) {
                if (sample != value) {
                    throw new AssertionError("Partial block processing: a block holds " + value + " and " + sample);
                }
            }
        }
    }
}
