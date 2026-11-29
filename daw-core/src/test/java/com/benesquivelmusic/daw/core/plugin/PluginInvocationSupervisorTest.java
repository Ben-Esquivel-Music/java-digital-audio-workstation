package com.benesquivelmusic.daw.core.plugin;

import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;

class PluginInvocationSupervisorTest {

    @TempDir
    Path tempDir;

    private PluginInvocationSupervisor supervisor;
    private Path faultLog;

    @BeforeEach
    void setUp() {
        faultLog = tempDir.resolve("plugin-faults.log");
        supervisor = new PluginInvocationSupervisor(faultLog);
    }

    @AfterEach
    void tearDown() {
        supervisor.close();
    }

    @Test
    void shouldSwallowThrowableZeroOutputAndBypassSlot() throws Exception {
        CollectingSubscriber subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);

        InsertSlot slot = new InsertSlot("BuggyEffect", new ThrowingProcessor(
                new IllegalStateException("kaboom")));
        AudioProcessor supervised = supervisor.supervise(slot, slot.getProcessor());

        float[][] in = new float[][]{{0.5f, -0.5f}, {0.25f, -0.25f}};
        float[][] out = new float[][]{{9f, 9f}, {9f, 9f}};

        supervised.process(in, out, 2);

        assertThat(out[0]).containsExactly(0f, 0f);
        assertThat(out[1]).containsExactly(0f, 0f);
        assertThat(slot.isBypassed()).isTrue();

        assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
        PluginFault fault = subscriber.faults.getFirst();
        assertThat(fault.pluginId()).isEqualTo("BuggyEffect");
        assertThat(fault.exceptionClass()).isEqualTo(IllegalStateException.class.getName());
        assertThat(fault.message()).isEqualTo("kaboom");
        assertThat(fault.stackTrace()).contains("IllegalStateException");
    }

    @Test
    void shouldZeroDoubleOutputOnProcessDoubleFault() throws Exception {
        CollectingSubscriber subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);

        InsertSlot slot = new InsertSlot("BadDoubler", new ThrowingProcessor(new ArithmeticException("/0")));
        AudioProcessor supervised = supervisor.supervise(slot, slot.getProcessor());

        double[][] in = new double[][]{{0.5, -0.5}, {0.25, -0.25}};
        double[][] out = new double[][]{{9.0, 9.0}, {9.0, 9.0}};

        supervised.processDouble(in, out, 2);

        assertThat(out[0]).containsExactly(0.0, 0.0);
        assertThat(out[1]).containsExactly(0.0, 0.0);
        assertThat(slot.isBypassed()).isTrue();
        assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldAppendFaultsToLogFile() throws Exception {
        CollectingSubscriber subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);

        InsertSlot slot = new InsertSlot("Logger", new ThrowingProcessor(new NullPointerException("npe")));
        AudioProcessor supervised = supervisor.supervise(slot, slot.getProcessor());

        supervised.process(new float[][]{{0f}}, new float[][]{{0f}}, 1);

        // Drain thread writes the log file BEFORE publishing to subscribers,
        // so the latch firing is a sufficient happens-before for the file.
        assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(faultLog).exists();
        String contents = Files.readString(faultLog);
        assertThat(contents).contains("\"pluginId\":\"Logger\"");
        assertThat(contents).contains("NullPointerException");
    }

    @Test
    void reenableShouldClearBypass() {
        InsertSlot slot = new InsertSlot("X", new ThrowingProcessor(new RuntimeException()));
        slot.setBypassed(true);

        supervisor.reenable(slot);

        assertThat(slot.isBypassed()).isFalse();
    }

    @Test
    void publishedFaultAlreadyEvictedItsExactSlotAndReenableRepublishesIt() throws Exception {
        var subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);
        var channel = new MixerChannel("Fault track");
        channel.setPluginSupervisor(supervisor);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        AudioProcessor processor = new AudioProcessor() {
            @Override public void process(float[][] input, float[][] output, int frames) {
                calls.incrementAndGet();
                throw new IllegalStateException("expected fault");
            }
            @Override public void reset() { }
            @Override public int getInputChannelCount() { return 1; }
            @Override public int getOutputChannelCount() { return 1; }
        };
        var slot = new InsertSlot("Exact slot", processor);
        channel.addInsert(slot);
        var chain = channel.getEffectsChain();
        chain.process(new float[][]{{1}}, new float[1][1], 1);
        assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(subscriber.faults.getFirst().slot()).isSameAs(slot);
        assertThat(chain.isEmpty()).as("fault publication follows snapshot eviction").isTrue();
        for (int i = 0; i < 8; i++) { chain.process(new float[1][1], new float[1][1], 1); }
        assertThat(calls.get()).isEqualTo(1);
        supervisor.reenable(slot);
        assertThat(chain.size()).isEqualTo(1);
        chain.process(new float[1][1], new float[1][1], 1);
        assertThat(calls.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFaultingParameterSetterIsBypassedWithoutAbortingOtherChannelRendering(boolean alreadyBypassed) throws Exception {
        var subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);
        var channel = new MixerChannel("Parameter fault");
        channel.setPluginSupervisor(supervisor);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var bad = new DawPlugin() {
            @Override public com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor getDescriptor() {
                return new com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor("bad-setter", "Bad Setter", "1", "Test",
                        com.benesquivelmusic.daw.sdk.plugin.PluginType.EFFECT);
            }
            @Override public void initialize(com.benesquivelmusic.daw.sdk.plugin.PluginContext context) { }
            @Override public void activate() { }
            @Override public void deactivate() { }
            @Override public void dispose() { }
            @Override public List<com.benesquivelmusic.daw.sdk.plugin.PluginParameter> getParameters() {
                return List.of(new com.benesquivelmusic.daw.sdk.plugin.PluginParameter(0, "Gain", 0, 1, 1));
            }
            @Override public void setAutomatableParameter(int id, double value) {
                calls.incrementAndGet();
                throw new IllegalStateException("bad setter");
            }
        };
        var slot = new InsertSlot("Bad Setter", new ThrowingErrorProcessor(new AssertionError("bypassed delegate ran")), null, bad);
        channel.addInsert(slot);
        channel.setInsertBypassed(0, alreadyBypassed);
        slot.getParameterStore().writeFromUiById(0, 0.5);
        channel.drainInsertParameters();
        assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(subscriber.faults.getFirst().slot()).isSameAs(slot);
        var output = new float[1][2];
        channel.getEffectsChain().process(new float[][]{{0.25f, -0.5f}}, output, 2);
        assertThat(output[0]).containsExactly(0.25f, -0.5f);
        for (int block = 0; block < 4; block++) { channel.drainInsertParameters(); }
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void shouldCatchErrorAndStillBypassSlot() throws Exception {
        CollectingSubscriber subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);

        InsertSlot slot = new InsertSlot("BadError",
                new ThrowingErrorProcessor(new StackOverflowError("deep")));
        AudioProcessor supervised = supervisor.supervise(slot, slot.getProcessor());

        float[][] out = new float[][]{{9f}};
        supervised.process(new float[][]{{0f}}, out, 1);

        assertThat(out[0]).containsExactly(0f);
        assertThat(slot.isBypassed()).isTrue();
        assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
        PluginFault fault = subscriber.faults.getFirst();
        assertThat(fault.exceptionClass()).isEqualTo(StackOverflowError.class.getName());
    }

    /**
     * Story 337, ruling E26: the SEVERE for a JVM-level {@link Error} is
     * written by the {@code plugin-fault-drain} thread, never by the thread
     * that rendered the plugin — the message is unchanged.
     */
    @Test
    void anErrorIsLoggedAtSevereOnTheDrainThreadNotTheCallingThread() throws Exception {
        CollectingSubscriber subscriber = new CollectingSubscriber(1);
        supervisor.publisher().subscribe(subscriber);
        Logger log = Logger.getLogger(PluginInvocationSupervisor.class.getName());
        List<String> severeThreads = new CopyOnWriteArrayList<>();
        List<String> severeMessages = new CopyOnWriteArrayList<>();
        CountDownLatch severeLogged = new CountDownLatch(1);
        Handler handler = new Handler() {
            @Override public void publish(LogRecord entry) {
                if (entry.getLevel() == Level.SEVERE) {
                    severeThreads.add(Thread.currentThread().getName());
                    severeMessages.add(entry.getMessage());
                    severeLogged.countDown();
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(handler);
        try {
            InsertSlot slot = new InsertSlot("BadError",
                    new ThrowingErrorProcessor(new StackOverflowError("deep")));
            AudioProcessor supervised = supervisor.supervise(slot, slot.getProcessor());

            supervised.process(new float[][]{{0f}}, new float[][]{{9f}}, 1);

            assertThat(severeLogged.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(subscriber.latch.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            log.removeHandler(handler);
        }

        assertThat(severeThreads).containsExactly("plugin-fault-drain");
        assertThat(severeMessages).singleElement().asString()
                .isEqualTo("JVM-level error in plugin BadError (java.lang.StackOverflowError)"
                        + " — session continued but the JVM may be unstable");
    }

    /**
     * Story 340: an audio fault whose throwable cannot give its message or
     * print its stack trace is still logged and shown, and the fault after it
     * is too.
     */
    @Test
    void aFaultWhoseThrowableCannotDescribeItselfIsKeptAndTheNextFaultStillArrives() throws Exception {
        CollectingSubscriber subscriber = new CollectingSubscriber(2);
        supervisor.publisher().subscribe(subscriber);
        MixerChannel channel = new MixerChannel("Fault track");
        channel.setPluginSupervisor(supervisor);
        InsertSlot unreadable = new InsertSlot("Unreadable", new ThrowingProcessor(new IllegalStateException()));
        InsertSlot ordinary = new InsertSlot("Ordinary", new ThrowingProcessor(new IllegalStateException()));
        channel.addInsert(unreadable);
        channel.addInsert(ordinary);

        supervisor.reportAudioFault(unreadable, new UndescribableException());
        supervisor.reportAudioFault(ordinary, new IllegalStateException("ordinary fault"));

        assertThat(subscriber.latch.await(5, TimeUnit.SECONDS)).as("both faults were published").isTrue();
        assertThat(subscriber.faults).extracting(PluginFault::slot).containsExactly(unreadable, ordinary);
        PluginFault first = subscriber.faults.getFirst();
        assertThat(first.exceptionClass()).isEqualTo(UndescribableException.class.getName());
        assertThat(first.source()).isEqualTo(PluginFault.Source.AUDIO);
        assertThat(subscriber.faults.get(1).message()).isEqualTo("ordinary fault");
        List<String> lines = Files.readAllLines(faultLog);
        assertThat(lines).as("one log line per fault").hasSize(2);
        assertThat(lines.getFirst()).startsWith("{").endsWith("}")
                .contains("\"slot\":\"Unreadable\"")
                .contains("\"exceptionClass\":\"" + UndescribableException.class.getName() + "\"");
        assertThat(lines.get(1)).startsWith("{").endsWith("}")
                .contains("\"slot\":\"Ordinary\"")
                .contains("\"message\":\"ordinary fault\"");
    }

    // --- helpers ---

    /** A plugin's throwable whose own describing code throws. */
    private static final class UndescribableException extends RuntimeException {
        @Override public String getMessage() { throw new IllegalStateException("no message"); }
        @Override public String getLocalizedMessage() { throw new IllegalStateException("no message"); }
        @Override public String toString() { throw new IllegalStateException("no text"); }
        @Override public void printStackTrace(java.io.PrintWriter writer) {
            throw new IllegalStateException("no stack trace");
        }
        @Override public void printStackTrace(java.io.PrintStream stream) {
            throw new IllegalStateException("no stack trace");
        }
    }

    private static final class ThrowingProcessor implements AudioProcessor {
        private final RuntimeException error;

        ThrowingProcessor(RuntimeException error) {
            this.error = error;
        }

        @Override
        public void process(float[][] inputBuffer, float[][] outputBuffer, int numFrames) {
            throw error;
        }

        @Override
        public void processDouble(double[][] inputBuffer, double[][] outputBuffer, int numFrames) {
            throw error;
        }

        @Override
        public boolean supportsDouble() {
            return true;
        }

        @Override
        public void reset() {
        }

        @Override
        public int getInputChannelCount() {
            return 2;
        }

        @Override
        public int getOutputChannelCount() {
            return 2;
        }
    }

    private static final class ThrowingErrorProcessor implements AudioProcessor {
        private final Error error;

        ThrowingErrorProcessor(Error error) {
            this.error = error;
        }

        @Override
        public void process(float[][] inputBuffer, float[][] outputBuffer, int numFrames) {
            throw error;
        }

        @Override
        public void reset() {
        }

        @Override
        public int getInputChannelCount() {
            return 2;
        }

        @Override
        public int getOutputChannelCount() {
            return 2;
        }
    }

    private static final class CollectingSubscriber implements Flow.Subscriber<PluginFault> {
        final List<PluginFault> faults = new CopyOnWriteArrayList<>();
        final CountDownLatch latch;
        private Flow.Subscription subscription;

        CollectingSubscriber(int expected) {
            this.latch = new CountDownLatch(expected);
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(PluginFault item) {
            faults.add(item);
            latch.countDown();
        }

        @Override
        public void onError(Throwable throwable) {
            throwable.printStackTrace();
        }

        @Override
        public void onComplete() {
        }
    }
}
