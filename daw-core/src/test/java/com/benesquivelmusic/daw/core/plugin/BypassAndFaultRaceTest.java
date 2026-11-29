package com.benesquivelmusic.daw.core.plugin;

import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;
import com.benesquivelmusic.daw.sdk.plugin.PluginContext;
import com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor;
import com.benesquivelmusic.daw.sdk.plugin.PluginParameter;
import com.benesquivelmusic.daw.sdk.plugin.PluginType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A bypass edit and a parameter fault on the audio thread in the same
 * instant, tried many times with the two threads released together at
 * varying offsets: a bypass never erases the fault, and an un-bypass that
 * meets the fault either leaves the insert faulted or resets its plugin
 * before the insert plays again.
 */
@Tag("slow")
class BypassAndFaultRaceTest {

    private static final int TRIES = 3_000;
    private static final int SUPERVISED_TRIES = 250;
    private static final int OFFSET_SPAN = 256;
    private static final int OFFSET_STRIDE = 97;
    private static final long WAIT_SECONDS = 10;

    @TempDir
    Path directory;

    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private PluginInvocationSupervisor supervisor;

    @AfterEach
    void stop() throws InterruptedException {
        try {
            threads.shutdown();
            assertThat(threads.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)).as("the race threads ended")
                    .isTrue();
            if (supervisor != null) {
                awaitEveryFaultHandled();
            }
        } finally {
            if (supervisor != null) {
                supervisor.close();
            }
        }
    }

    @Test
    void aBypassInTheInstantOfAFaultLeavesTheInsertFaulted() throws Exception {
        MixerChannel channel = new MixerChannel("Lead Vox");
        SetterFaultPlugin plugin = new SetterFaultPlugin();
        InsertSlot slot = new InsertSlot("Probe", plugin, null, plugin);
        channel.addInsert(slot);

        for (int attempt = 0; attempt < TRIES; attempt++) {
            channel.setInsertBypassed(0, false);
            slot.getParameterStore().writeFromUiById(0, 0.5);

            race(channel::drainInsertParameters, () -> channel.setInsertBypassed(0, true), offset(attempt));

            assertThat(slot.isFaulted()).as("attempt %d: the fault survives the bypass", attempt).isTrue();
        }
    }

    @Test
    void anUnbypassOfTheChannelsInsertInTheInstantOfAFaultResetsThePluginOrLeavesTheInsertFaulted()
            throws Exception {
        MixerChannel channel = supervisedChannel();
        SetterFaultPlugin plugin = new SetterFaultPlugin();
        InsertSlot slot = new InsertSlot("Probe", plugin, null, plugin);
        channel.addInsert(slot);

        raceUnbypassesWithFaults(channel, slot, plugin, () -> channel.setInsertBypassed(0, false));
    }

    @Test
    void aReenableInTheInstantOfAFaultResetsThePluginOrLeavesTheInsertFaulted() throws Exception {
        MixerChannel channel = supervisedChannel();
        SetterFaultPlugin plugin = new SetterFaultPlugin();
        InsertSlot slot = new InsertSlot("Probe", plugin, null, plugin);
        channel.addInsert(slot);

        raceUnbypassesWithFaults(channel, slot, plugin, () -> supervisor.reenable(slot));
    }

    private MixerChannel supervisedChannel() {
        supervisor = new PluginInvocationSupervisor(directory.resolve("plugin-faults.log"));
        MixerChannel channel = new MixerChannel("Lead Vox");
        channel.setPluginSupervisor(supervisor);
        return channel;
    }

    /** Each try: a bypassed insert with a pending parameter write, drained while {@code unbypass} runs. */
    private void raceUnbypassesWithFaults(MixerChannel channel, InsertSlot slot, SetterFaultPlugin plugin,
                                          Runnable unbypass) throws Exception {
        for (int attempt = 0; attempt < SUPERVISED_TRIES; attempt++) {
            if (slot.isFaulted()) {
                assertThat(supervisor.reenable(slot)).as("attempt %d: fixture re-enable", attempt).isTrue();
            }
            channel.setInsertBypassed(0, true);
            slot.getParameterStore().writeFromUiById(0, 0.5);
            int resetsBefore = plugin.resets.get();

            race(channel::drainInsertParameters, unbypass, offset(attempt));

            assertThat(slot.isFaulted() || plugin.resets.get() > resetsBefore)
                    .as("attempt %d: the insert is faulted, or its plugin was reset before it went back", attempt)
                    .isTrue();
        }
    }

    /**
     * The supervisor drains its one queue in order and writes each fault to
     * its log: once an editor-fault marker reported now is published, no
     * write into the temporary directory is left running.
     */
    private void awaitEveryFaultHandled() throws InterruptedException {
        CountDownLatch marker = new CountDownLatch(1);
        supervisor.publisher().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override public void onNext(PluginFault fault) {
                if (fault.source() == PluginFault.Source.EDITOR) {
                    marker.countDown();
                }
            }

            @Override public void onError(Throwable throwable) { }

            @Override public void onComplete() { }
        });
        supervisor.reportUiFault("marker", null, new IllegalStateException("marker"));
        assertThat(marker.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("every fault handled").isTrue();
    }

    /** Spreads the two threads' start over a range of offsets, either thread first, the whole range early on. */
    private static int offset(int attempt) {
        return attempt * OFFSET_STRIDE % (2 * OFFSET_SPAN + 1) - OFFSET_SPAN;
    }

    /**
     * Runs {@code first} and {@code second} on two threads released at once,
     * {@code second} delayed by {@code offset} spins ({@code first} when it is
     * negative), and waits for both.
     */
    private void race(Runnable first, Runnable second, int offset) throws Exception {
        AtomicInteger ready = new AtomicInteger();
        AtomicBoolean go = new AtomicBoolean();
        Future<?> one = threads.submit(() -> runOnceReleased(ready, go, Math.max(0, -offset), first));
        Future<?> two = threads.submit(() -> runOnceReleased(ready, go, Math.max(0, offset), second));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (ready.get() < 2) {
                assertThat(System.nanoTime() - deadline < 0).as("both threads ready within %d s", WAIT_SECONDS)
                        .isTrue();
                Thread.onSpinWait();
            }
        } finally {
            go.set(true);
        }
        one.get(WAIT_SECONDS, TimeUnit.SECONDS);
        two.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static void runOnceReleased(AtomicInteger ready, AtomicBoolean go, int spins, Runnable work) {
        ready.incrementAndGet();
        while (!go.get()) {
            Thread.onSpinWait();
        }
        for (int spin = 0; spin < spins; spin++) {
            Thread.onSpinWait();
        }
        work.run();
    }

    /** A plugin whose parameter setter always throws one prepared failure, and which counts its resets. */
    static final class SetterFaultPlugin implements DawPlugin, AudioProcessor {
        private static final IllegalStateException SETTER_FAILURE = new IllegalStateException("setter");
        final AtomicInteger resets = new AtomicInteger();

        @Override public void setAutomatableParameter(int parameterId, double value) {
            throw SETTER_FAILURE;
        }

        @Override public void process(float[][] input, float[][] output, int frames) {
            for (int lane = 0; lane < output.length; lane++) {
                System.arraycopy(input[lane], 0, output[lane], 0, frames);
            }
        }

        @Override public void reset() {
            resets.incrementAndGet();
        }

        @Override public int getInputChannelCount() { return 1; }
        @Override public int getOutputChannelCount() { return 1; }

        @Override public PluginDescriptor getDescriptor() {
            return new PluginDescriptor("test.setter-fault", "Probe", "1", "Test", PluginType.EFFECT);
        }
        @Override public void initialize(PluginContext context) { }
        @Override public void activate() { }
        @Override public void deactivate() { }
        @Override public void dispose() { }
        @Override public List<PluginParameter> getParameters() {
            return List.of(new PluginParameter(0, "Gain", 0, 1, 1));
        }
    }
}
