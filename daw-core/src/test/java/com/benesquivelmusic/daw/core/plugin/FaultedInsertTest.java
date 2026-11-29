package com.benesquivelmusic.daw.core.plugin;

import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.automation.AutomationPoint;
import com.benesquivelmusic.daw.core.automation.PluginParameterTarget;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.Mixer;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.sdk.annotation.ProcessorParam;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;
import com.benesquivelmusic.daw.sdk.plugin.PluginContext;
import com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor;
import com.benesquivelmusic.daw.sdk.plugin.PluginParameter;
import com.benesquivelmusic.daw.sdk.plugin.PluginType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * A plugin that throws on the audio thread, rendered the way the engine
 * renders a block (the parameter drain, then the mix): its slot is bypassed
 * and taken out of the chain, the fault is published once, and its plugin's
 * code runs no more until it is re-enabled — which resets it first, and
 * leaves it bypassed if the reset throws.
 */
class FaultedInsertTest {

    private static final int FRAMES = 16;
    private static final long WAIT_SECONDS = 5;

    @TempDir
    Path directory;

    private PluginInvocationSupervisor supervisor;
    private final Collecting<PluginFault> faults = new Collecting<>();
    private final Collecting<PluginReenabled> reenabled = new Collecting<>();
    private Mixer mixer;
    private MixerChannel channel;
    private ProbePlugin plugin;
    private InsertSlot slot;

    @BeforeEach
    void buildTheChannel() {
        supervisor = new PluginInvocationSupervisor(directory.resolve("plugin-faults.log"));
        supervisor.publisher().subscribe(faults);
        supervisor.reenabled().subscribe(reenabled);
        mixer = new Mixer();
        channel = new MixerChannel("Lead Vox");
        mixer.addChannel(channel);
        mixer.setPluginSupervisor(supervisor);
        plugin = new ProbePlugin();
        slot = new InsertSlot("Probe", plugin, null, plugin);
        channel.addInsert(slot);
        mixer.prepareForPlayback(1, FRAMES);
    }

    @AfterEach
    void closeTheSupervisor() {
        supervisor.close();
    }

    enum Throw { CHECKED_EXCEPTION_FROM_A_SETTER, BARE_THROWABLE_FROM_A_SETTER, BARE_THROWABLE_FROM_PROCESS }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Throw.class)
    void anyThrowableFaultsTheSlotOnceAndTheBlockStillRenders(Throw kind) throws Exception {
        switch (kind) {
            case CHECKED_EXCEPTION_FROM_A_SETTER -> plugin.setterFailure = new IOException("checked, undeclared");
            case BARE_THROWABLE_FROM_A_SETTER -> plugin.setterFailure = new Throwable("bare from a setter");
            case BARE_THROWABLE_FROM_PROCESS -> plugin.processFailure = new Throwable("bare from process");
        }
        slot.getParameterStore().writeFromUiById(0, 0.5);

        assertThatCode(this::renderBlock).as("the render call returns").doesNotThrowAnyException();

        PluginFault fault = faults.next();
        assertThat(fault.slot()).isSameAs(slot);
        assertThat(fault.source()).isEqualTo(PluginFault.Source.AUDIO);
        assertThat(slot.isBypassed()).isTrue();
        assertThat(slot.isFaulted()).isTrue();
        assertThat(channel.getEffectsChain().isEmpty()).as("the slot was evicted before the fault was published")
                .isTrue();
        for (int block = 0; block < 4; block++) {
            assertThatCode(this::renderBlock).doesNotThrowAnyException();
        }
        assertThat(faults.nextAfterAMarker()).as("one fault, published once").isEmpty();
    }

    @Test
    void aFaultedPluginGetsNoCallsUntilItIsReenabledAndThenGetsTheValueWrittenMeanwhile() throws Exception {
        plugin.processFailure = new IllegalStateException("fault in process");
        renderBlock();
        faults.next();
        plugin.processFailure = null;
        int processCalls = plugin.processCalls.get();

        slot.getParameterStore().writeFromUiById(0, 0.25);
        for (int block = 0; block < 4; block++) {
            renderBlock();
        }

        assertThat(plugin.processCalls).as("no process call while faulted").hasValue(processCalls);
        assertThat(plugin.setterValues).as("no parameter setter call while faulted").isEmpty();

        assertThat(supervisor.reenable(slot)).isTrue();
        renderBlock();

        assertThat(plugin.setterValues).as("the value written meanwhile reaches the plugin").containsExactly(0.25);
        assertThat(plugin.processCalls).hasValue(processCalls + 1);
    }

    @Test
    void aFaultedPluginsAutomatedParameterIsNotSetThroughTheRenderPathUntilItIsReenabled() throws Exception {
        AudioEngine engine = new AudioEngine(new AudioFormat(48_000, 1, 24, FRAMES));
        Track track = new Track("Lead Vox", TrackType.AUDIO);
        Transport transport = new Transport();
        engine.setGraph(transport, mixer, List.of(track));
        PluginParameterTarget drive = mixer.getReflectiveParameterBinder()
                .getAutomatablePluginParameters(channel).getFirst();
        track.getAutomationData().getOrCreatePluginLane(drive).addPoint(new AutomationPoint(0, 0.75));
        engine.start();
        transport.play();
        try {
            plugin.processFailure = new IllegalStateException("fault in process");
            engine.processBlock(null, new float[1][FRAMES], FRAMES);
            faults.next();
            plugin.processFailure = null;
            int automatedCalls = plugin.automatedDrive.size();

            for (int block = 0; block < 4; block++) {
                engine.processBlock(null, new float[1][FRAMES], FRAMES);
            }
            assertThat(plugin.automatedDrive).as("no automation setter call while faulted").hasSize(automatedCalls);

            assertThat(supervisor.reenable(slot)).isTrue();
            engine.processBlock(null, new float[1][FRAMES], FRAMES);

            assertThat(plugin.automatedDrive).as("the lane sets it again once it is re-enabled")
                    .hasSizeGreaterThan(automatedCalls).last().isEqualTo(0.75);
        } finally {
            engine.stop();
            mixer.getDelayCompensation().close();
        }
    }

    enum Route { FAULT_LOG_REENABLE, RACK_UNBYPASS }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Route.class)
    void aReenableResetsThePluginBeforeItsFirstBlockBackAndThenPublishesTheReenable(Route route) throws Exception {
        plugin.processFailure = new IllegalStateException("fault in process");
        renderBlock();
        faults.next();
        plugin.processFailure = null;

        switch (route) {
            case FAULT_LOG_REENABLE -> assertThat(supervisor.reenable(slot)).isTrue();
            case RACK_UNBYPASS -> channel.setInsertBypassed(0, false);
        }
        renderBlock();

        assertThat(plugin.calls).as("the reset ran before the first block back")
                .containsExactly("process", "reset", "process");
        PluginReenabled event = reenabled.next();
        assertThat(event.slot()).isSameAs(slot);
        assertThat(reenabled.chainSizeAtDelivery).as("published after the swap put the slot back").hasValue(1);
        assertThat(slot.isBypassed()).isFalse();
        assertThat(slot.isFaulted()).isFalse();
    }

    @Test
    void aResetThatThrowsLeavesTheSlotBypassedAndPublishesARestartFaultAndNoReenable() throws Exception {
        ProbePlugin markerPlugin = new ProbePlugin();
        InsertSlot marker = new InsertSlot("Marker", markerPlugin, null, markerPlugin);
        channel.addInsert(marker);
        plugin.processFailure = new IllegalStateException("fault in process");
        renderBlock();
        faults.next();
        plugin.processFailure = null;
        plugin.resetFailure = new IllegalStateException("fault in reset");

        assertThat(supervisor.reenable(slot)).isFalse();

        assertThat(slot.isBypassed()).isTrue();
        assertThat(slot.isFaulted()).isTrue();
        assertThat(channel.getEffectsChain().size()).as("only the marker insert is in the chain").isEqualTo(1);
        PluginFault restart = faults.next();
        assertThat(restart.source()).isEqualTo(PluginFault.Source.RESTART);
        assertThat(restart.slot()).isSameAs(slot);
        assertThat(restart.faultCountThisSession()).as("it counts").isEqualTo(2);

        // A re-enable that works, on another insert, is delivered after any the failed one published.
        markerPlugin.processFailure = new IllegalStateException("marker fault");
        renderBlock();
        faults.next();
        markerPlugin.processFailure = null;
        assertThat(supervisor.reenable(marker)).isTrue();
        assertThat(reenabled.next().slot()).as("the failed re-enable published nothing").isSameAs(marker);
    }

    /** One engine block: the parameter drain, then the mix, as the render pipeline runs them. */
    private void renderBlock() {
        float[][][] buffers = new float[1][1][FRAMES];
        java.util.Arrays.fill(buffers[0][0], 0.5f);
        mixer.drainInsertParameters();
        mixer.mixDown(buffers, new float[1][FRAMES], FRAMES);
    }

    private final class Collecting<T> implements Flow.Subscriber<T> {
        final BlockingQueue<T> queue = new LinkedBlockingQueue<>();
        final AtomicInteger chainSizeAtDelivery = new AtomicInteger(-1);

        @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }

        @Override public void onNext(T item) {
            chainSizeAtDelivery.set(channel == null ? -1 : channel.getEffectsChain().size());
            queue.add(item);
        }

        @Override public void onError(Throwable throwable) { }

        @Override public void onComplete() { }

        T next() throws InterruptedException {
            T item = queue.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(item).as("published within %d s", WAIT_SECONDS).isNotNull();
            return item;
        }

        /**
         * The faults published before an editor-fault marker the supervisor
         * drains after them, in its one queue: the marker arrives last.
         */
        List<T> nextAfterAMarker() throws InterruptedException {
            supervisor.reportUiFault("marker", null, new IllegalStateException("marker"));
            List<T> before = new java.util.ArrayList<>();
            for (;;) {
                T item = next();
                if (item instanceof PluginFault fault && fault.source() == PluginFault.Source.EDITOR) {
                    return before;
                }
                before.add(item);
            }
        }
    }

    /**
     * A plugin that records its calls and can throw anything from process, its
     * setter or its reset; its automatable Drive is public for the automation
     * binder's public lookup.
     */
    public static final class ProbePlugin implements DawPlugin, AudioProcessor {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final List<Double> setterValues = new CopyOnWriteArrayList<>();
        final List<Double> automatedDrive = new CopyOnWriteArrayList<>();
        final AtomicInteger processCalls = new AtomicInteger();
        volatile Throwable processFailure;
        volatile Throwable setterFailure;
        volatile Throwable resetFailure;

        @Override public void process(float[][] input, float[][] output, int frames) {
            processCalls.incrementAndGet();
            calls.add("process");
            throwIfSet(processFailure);
            for (int lane = 0; lane < output.length; lane++) {
                System.arraycopy(input[lane], 0, output[lane], 0, frames);
            }
        }

        @Override public void setAutomatableParameter(int parameterId, double value) {
            calls.add("setter");
            throwIfSet(setterFailure);
            setterValues.add(value);
        }

        @ProcessorParam(id = 1, name = "Drive", min = 0, max = 1, defaultValue = 0.5)
        public double getDrive() { return 0.5; }

        public void setDrive(double value) {
            automatedDrive.add(value);
        }

        @Override public void reset() {
            calls.add("reset");
            throwIfSet(resetFailure);
        }

        @Override public int getInputChannelCount() { return 1; }
        @Override public int getOutputChannelCount() { return 1; }

        @Override public PluginDescriptor getDescriptor() {
            return new PluginDescriptor("test.probe", "Probe", "1", "Test", PluginType.EFFECT);
        }
        @Override public void initialize(PluginContext context) { }
        @Override public void activate() { }
        @Override public void deactivate() { }
        @Override public void dispose() { }
        @Override public List<PluginParameter> getParameters() {
            return List.of(new PluginParameter(0, "Gain", 0, 1, 1));
        }

        private static void throwIfSet(Throwable failure) {
            if (failure != null) {
                FaultedInsertTest.<RuntimeException>sneakyThrow(failure);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneakyThrow(Throwable failure) throws T {
        throw (T) failure;
    }
}
