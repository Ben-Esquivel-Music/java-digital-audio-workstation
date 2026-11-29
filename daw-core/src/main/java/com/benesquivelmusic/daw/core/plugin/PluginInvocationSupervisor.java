package com.benesquivelmusic.daw.core.plugin;

import com.benesquivelmusic.daw.core.mixer.InsertLocation;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;
import com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Wraps each plugin invocation in a try/catch so that a misbehaving plugin
 * cannot take down the audio session.
 *
 * <p>The supervisor returns an {@link AudioProcessor} wrapper for each
 * {@link InsertSlot}. On any {@link Throwable} thrown by the delegate, the
 * wrapper zeroes the slot's output buffer, {@linkplain InsertSlot#markFaulted()
 * faults} the slot — which bypasses it: the audio thread calls neither its
 * processing, nor its parameter drain, nor an automation lane's setter of its
 * plugin again until it is re-enabled — and enqueues a
 * lightweight fault marker for a dedicated daemon thread. That thread rebuilds
 * the owning chain without the slot, then persists and publishes the fault,
 * keeping the real-time path allocation-free while nothing throws.</p>
 *
 * <p>A faulted slot stays bypassed until it is {@linkplain #reenable(InsertSlot)
 * re-enabled}: its plugin is reset first, and the re-enable is published on
 * {@link #reenabled()}. The fault count per plugin id is kept for the session
 * and never reset; nothing refuses a re-enable at any count.</p>
 *
 * <p><strong>Limitations:</strong> JVM-level failures such as
 * {@link OutOfMemoryError} (on large allocations) or
 * {@link StackOverflowError} on the audio thread leave the JVM in an
 * undefined state and cannot be reliably recovered by a try/catch. Native
 * segmentation faults from FFM downcalls into third-party native code take
 * down the whole JVM process and are unreachable from Java-level exception
 * handling entirely. True isolation against these failure modes requires
 * hosting third-party plugin code in a separate process — tracked as a
 * future story.</p>
 */
public final class PluginInvocationSupervisor {

    private static final Logger LOG = Logger.getLogger(PluginInvocationSupervisor.class.getName());

    /** Sentinel pushed into the work queue to signal shutdown to the drain thread. */
    private static final PendingFault SHUTDOWN = new PendingFault(null, null, null, null, null);

    private final SubmissionPublisher<PluginFault> publisher = new SubmissionPublisher<>();
    private final SubmissionPublisher<PluginReenabled> reenabledPublisher = new SubmissionPublisher<>();
    private final Map<String, AtomicInteger> faultCounts = new ConcurrentHashMap<>();

    // Unbounded queue so the RT catch block never blocks or allocates beyond
    // a single LinkedBlockingQueue Node per event; drain thread does all I/O.
    private final LinkedBlockingQueue<PendingFault> faultQueue = new LinkedBlockingQueue<>();

    private final Path faultLogPath;
    private final Thread drainThread;
    private volatile boolean running = true;

    /** Creates a supervisor that persists faults to {@code ~/.daw/plugin-faults.log}. */
    public PluginInvocationSupervisor() {
        this(defaultFaultLogPath());
    }

    /**
     * Creates a supervisor that persists faults to the given path. Test code
     * should inject a {@code @TempDir} path.
     *
     * @param faultLogPath destination log file (parent directory is created if missing)
     */
    public PluginInvocationSupervisor(Path faultLogPath) {
        this.faultLogPath = Objects.requireNonNull(faultLogPath, "faultLogPath must not be null");
        this.drainThread = new Thread(this::drainLoop, "plugin-fault-drain");
        this.drainThread.setDaemon(true);
        this.drainThread.start();
    }

    private static Path defaultFaultLogPath() {
        return Path.of(System.getProperty("user.home"), ".daw", "plugin-faults.log");
    }

    /**
     * Returns the {@link Flow.Publisher} that emits one {@link PluginFault}
     * event per recorded fault. Subscribers marshal to their preferred thread.
     */
    public Flow.Publisher<PluginFault> publisher() {
        return publisher;
    }

    /**
     * Returns the {@link Flow.Publisher} that emits one {@link PluginReenabled}
     * event per faulted slot whose plugin was reset and put back in its chain.
     * Subscribers marshal to their preferred thread.
     */
    public Flow.Publisher<PluginReenabled> reenabled() {
        return reenabledPublisher;
    }

    /**
     * Wraps {@code delegate} so that anything it throws faults the slot. The
     * returned processor is safe to insert into the channel's
     * {@link com.benesquivelmusic.daw.core.audio.EffectsChain EffectsChain}.
     */
    public AudioProcessor supervise(InsertSlot slot, AudioProcessor delegate) {
        Objects.requireNonNull(slot, "slot must not be null");
        Objects.requireNonNull(delegate, "delegate must not be null");
        return new SupervisedProcessor(slot, delegate);
    }

    /**
     * Reports a fault raised by a plugin's <em>editor</em> (FX-thread UI code)
     * rather than its supervised audio processor — story 301's editor fault
     * harness (Plugin View Design Book §2.7, §6.6). The fault is formatted,
     * appended to the fault log and published to {@link #publisher()} like an
     * audio-side fault, but it does <strong>not</strong> increment the
     * plugin's session fault count and never bypasses the slot: only the
     * editor is disabled, the audio processor keeps running (§6.6).
     *
     * <p>Safe to call from any thread; the heavy formatting and I/O run on the
     * supervisor's drain thread. A no-op after {@link #close()}.</p>
     *
     * @param editorName the name the editor's title shows; must not be {@code null}
     * @param slot       the insert the editor edits, or {@code null} when it has none
     * @param throwable  the throwable the editor raised; must not be {@code null}
     */
    public void reportUiFault(String editorName, InsertSlot slot, Throwable throwable) {
        Objects.requireNonNull(editorName, "editorName must not be null");
        Objects.requireNonNull(throwable, "throwable must not be null");
        if (!running) {
            return; // closed — the drain thread is gone, nothing would consume it
        }
        faultQueue.offer(new PendingFault(PluginFault.Source.EDITOR, slot, throwable, Instant.now(), editorName));
    }

    /** Returns the fault count recorded for {@code pluginId} in this session. */
    public int getFaultCount(String pluginId) {
        AtomicInteger counter = faultCounts.get(pluginId);
        return counter == null ? 0 : counter.get();
    }

    /**
     * Re-enables {@code slot} and republishes its owning channel's chain.
     *
     * <p>The slot is un-bypassed in one atomic step unless a fault bypassed
     * it, so a slot no fault bypassed is un-bypassed with no reset and no
     * event. A slot a fault bypassed, before this call or in the instant of
     * that step, is reset first, through its own processor, while it is
     * still faulted: the audio thread then calls none of its plugin's
     * processing, parameter drain or automation setters, so no render is
     * inside the plugin (story 340, rulings R4a and R14). If the reset
     * throws, the slot stays bypassed and faulted, a
     * {@linkplain PluginFault.Source#RESTART restart} fault is reported, and
     * nothing is re-enabled. Otherwise its fault is cleared in one atomic
     * step, its chain rebuilt, and then a {@link PluginReenabled} is
     * published; when another re-enable cleared the fault first, the chain is
     * rebuilt and nothing is published. A fault the audio thread stores after
     * either step is a new fault, and the slot keeps it.</p>
     *
     * @param slot the slot to re-enable
     * @return {@code false} when its plugin's reset threw and it stays bypassed
     */
    public boolean reenable(InsertSlot slot) {
        Objects.requireNonNull(slot, "slot must not be null");
        if (slot.unbypassUnlessFaulted()) {
            slot.rebuildOwningChain();
            return true;
        }
        try {
            slot.getProcessor().reset();
        } catch (Throwable failure) {
            if (running) {
                faultQueue.offer(new PendingFault(PluginFault.Source.RESTART, slot, failure, Instant.now(), null));
            }
            return false;
        }
        boolean cleared = slot.clearFaultAfterReset();
        slot.rebuildOwningChain();
        if (cleared && !reenabledPublisher.isClosed()) {
            reenabledPublisher.offer(new PluginReenabled(slot, slot.location()), (subscriber, dropped) -> false);
        }
        return true;
    }

    /**
     * Faults {@code slot} for a throw from its plugin's code on the audio
     * thread — its processing or a parameter callback — and hands the fault
     * to the drain thread, once per fault. Calls no plugin code.
     *
     * @param slot    the slot whose plugin threw
     * @param failure what it threw
     */
    public void reportAudioFault(InsertSlot slot, Throwable failure) {
        if (slot.markFaulted()) {
            // LinkedBlockingQueue.offer allocates one Node; the Instant and the
            // PendingFault are the other allocations, all on the fault path only.
            faultQueue.offer(new PendingFault(PluginFault.Source.AUDIO, slot, failure, Instant.now(), null));
        }
    }

    /**
     * Shuts down the drain thread and the event publishers. Intended for
     * tests and graceful application shutdown. Remaining queued faults are
     * drained/persisted before the thread exits.
     */
    public void close() {
        if (!running) {
            return;
        }
        running = false;
        faultQueue.offer(SHUTDOWN);
        try {
            drainThread.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        publisher.close();
        reenabledPublisher.close();
    }

    // ── Drain thread: off-RT formatting + publishing + I/O ──────────────────

    private void drainLoop() {
        for (;;) {
            try {
                PendingFault pending = faultQueue.take();
                if (pending == SHUTDOWN) {
                    return;
                }
                // Defensive: SHUTDOWN is the only legitimate null-throwable
                // sentinel; guard against future queue abuse by a bug elsewhere.
                if (pending.throwable() == null) {
                    continue;
                }
                String pluginId = pluginIdOf(pending);
                // Story 337, ruling E26: a JVM-level Error from a supervised
                // processor is logged HERE, on the drain thread, never on the
                // render thread that caught it — the message is unchanged.
                if (pending.source() != PluginFault.Source.EDITOR && pending.throwable() instanceof Error err) {
                    logJvmError(pluginId, err);
                }
                // A restart fault's slot never went back into the chain, and an
                // editor fault bypasses nothing: only an audio fault is evicted.
                if (pending.source() == PluginFault.Source.AUDIO) {
                    pending.slot().rebuildOwningChain();
                }
                PluginFault fault = materialize(pending, pluginId);
                // Persist before publishing so a subscriber that latches on
                // onNext can assert the log file exists (deterministic tests).
                appendToLog(fault);
                // Never block the drain thread on a slow subscriber; if a
                // subscriber is backpressured, drop this publication rather
                // than stalling faultQueue draining.
                publisher.offer(fault, (subscriber, dropped) -> false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable failure) {
                // Fail-soft: the drain thread must never die. The body runs the
                // plugin's own throwable (its message, its stack trace), which
                // can throw anything; a logging or publisher glitch is caught too.
                logDrainFailure(failure);
            }
        }
    }

    private static void logDrainFailure(Throwable failure) {
        try {
            LOG.log(Level.WARNING, "plugin fault drain loop error", failure);
        } catch (Throwable _) {
            // A plugin's throwable can throw again as it is logged; the next fault is drained regardless.
        }
    }

    /**
     * The plugin id a fault is counted and logged under: the slot's plugin's
     * descriptor id, else the slot's name, else the editor's name. Reads the
     * plugin's descriptor here, on the drain thread, never on the audio thread
     * that caught the fault; a descriptor that cannot be read names the slot.
     */
    private static String pluginIdOf(PendingFault pending) {
        InsertSlot slot = pending.slot();
        if (slot == null) {
            return pending.editorName();
        }
        DawPlugin plugin = slot.getPlugin();
        if (plugin != null) {
            try {
                PluginDescriptor descriptor = plugin.getDescriptor();
                if (descriptor != null) {
                    return descriptor.id();
                }
            } catch (Throwable _) {
                // The plugin's own code: whatever it throws, the fault is still named by its slot.
            }
        }
        return slot.getName();
    }

    /**
     * Logs a JVM-level {@link Error} a supervised processor threw, at
     * {@link Level#SEVERE}. Runs on the {@code plugin-fault-drain} thread only
     * (story 337, ruling E26): the render thread that caught the error only
     * zeroes its output and hands the fault over.
     */
    private static void logJvmError(String pluginId, Error err) {
        String message = "JVM-level error in plugin " + pluginId
                + " (" + err.getClass().getName()
                + ") — session continued but the JVM may be unstable";
        LOG.log(Level.SEVERE, message, err);
    }

    private PluginFault materialize(PendingFault pending, String pluginId) {
        String stack = stackTraceOf(pending.throwable());

        AtomicInteger counter = faultCounts.computeIfAbsent(pluginId, _ -> new AtomicInteger());
        InsertLocation location;
        int count;
        if (pending.source() == PluginFault.Source.EDITOR) {
            // Editor-side fault (§6.6): report the current audio count
            // read-only and never increment it. Only the editor is disabled;
            // the audio processor keeps running.
            count = counter.get();
            location = pending.slot() == null
                    ? InsertLocation.unplaced(pending.editorName())
                    : pending.slot().location().named(pending.editorName());
        } else {
            count = counter.incrementAndGet();
            location = pending.slot().location();
        }

        return new PluginFault(
                pluginId,
                pending.throwable().getClass().getName(),
                messageOf(pending.throwable()),
                stack,
                pending.clock(),
                count,
                pending.slot(),
                location,
                pending.source(),
                PluginResolution.FailedToLoad.isFatal(pending.throwable())
        );
    }

    private static String stackTraceOf(Throwable thrown) {
        StringWriter sw = new StringWriter();
        try {
            thrown.printStackTrace(new PrintWriter(sw));
        } catch (Throwable _) {
            // The plugin's throwable runs its own code here: a trace it cannot
            // print is kept as far as it got, and the fault is still logged and shown.
        }
        return sw.toString();
    }

    private static String messageOf(Throwable thrown) {
        try {
            return thrown.getMessage();
        } catch (Throwable _) {
            return null;
        }
    }

    private void appendToLog(PluginFault fault) {
        try {
            Path parent = faultLogPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String json = toJson(fault);
            try (BufferedWriter writer = Files.newBufferedWriter(
                    faultLogPath, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(json);
                writer.newLine();
            }
        } catch (IOException e) {
            // Never let log failure propagate — the session must continue.
            LOG.log(Level.WARNING, "failed to append plugin fault to " + faultLogPath, e);
        }
    }

    private static String toJson(PluginFault fault) {
        InsertLocation location = fault.location();
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        appendJsonField(sb, "pluginId", fault.pluginId());
        sb.append(',');
        appendJsonField(sb, "slot", location.slotName());
        sb.append(',');
        appendJsonField(sb, "channel", location.channelName());
        sb.append(',');
        sb.append("\"insert\":").append(location.hasPosition() ? String.valueOf(location.insertNumber()) : "null");
        sb.append(',');
        appendJsonField(sb, "source", fault.source().name());
        sb.append(',');
        appendJsonField(sb, "exceptionClass", fault.exceptionClass());
        sb.append(',');
        appendJsonField(sb, "message", fault.message());
        sb.append(',');
        appendJsonField(sb, "clock", fault.clock() == null ? null : fault.clock().toString());
        sb.append(',');
        sb.append("\"faultCountThisSession\":").append(fault.faultCountThisSession());
        sb.append(',');
        appendJsonField(sb, "stackTrace", fault.stackTrace());
        sb.append('}');
        return sb.toString();
    }

    private static void appendJsonField(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\":");
        if (value == null) {
            sb.append("null");
        } else {
            sb.append('"').append(escapeJson(value)).append('"');
        }
    }

    private static String escapeJson(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    // Minimal-allocation record of the raw fault, captured on the audio thread
    // (AUDIO), on the thread that re-enabled the slot (RESTART) or handed over
    // by the editor's fault harness (EDITOR, with the editor's name);
    // materialized off-thread into the public PluginFault.
    private record PendingFault(PluginFault.Source source, InsertSlot slot, Throwable throwable,
                                Instant clock, String editorName) {
    }

    // ── Supervised wrapper ──────────────────────────────────────────────────

    private final class SupervisedProcessor implements com.benesquivelmusic.daw.sdk.audio.SidechainAwareProcessor {

        private final InsertSlot slot;
        private final AudioProcessor delegate;

        SupervisedProcessor(InsertSlot slot, AudioProcessor delegate) {
            this.slot = slot;
            this.delegate = delegate;
        }

        @Override
        public void process(float[][] inputBuffer, float[][] outputBuffer, int numFrames) {
            if (slot.isBypassed()) {
                for (int ch = 0; ch < Math.min(inputBuffer.length, outputBuffer.length); ch++) {
                    System.arraycopy(inputBuffer[ch], 0, outputBuffer[ch], 0, numFrames);
                }
                return;
            }
            // One arm for every Throwable: a plugin can throw a checked
            // exception it does not declare, or a bare Throwable. A JVM-level
            // Error is logged at SEVERE by the drain thread (story 337, ruling E26).
            try {
                delegate.process(inputBuffer, outputBuffer, numFrames);
            } catch (Throwable failure) {
                zero(outputBuffer, numFrames);
                handleFault(failure);
            }
        }

        @Override
        public void processDouble(double[][] inputBuffer, double[][] outputBuffer, int numFrames) {
            if (slot.isBypassed()) {
                for (int ch = 0; ch < Math.min(inputBuffer.length, outputBuffer.length); ch++) {
                    System.arraycopy(inputBuffer[ch], 0, outputBuffer[ch], 0, numFrames);
                }
                return;
            }
            try {
                delegate.processDouble(inputBuffer, outputBuffer, numFrames);
            } catch (Throwable failure) {
                zeroDouble(outputBuffer, numFrames);
                handleFault(failure);
            }
        }

        @Override
        public void processSidechain(float[][] input, float[][] sidechain, float[][] output, int frames) {
            if (slot.isBypassed() || !(delegate instanceof com.benesquivelmusic.daw.sdk.audio.SidechainAwareProcessor processor)) {
                process(input, output, frames);
                return;
            }
            try {
                processor.processSidechain(input, sidechain, output, frames);
            } catch (Throwable failure) {
                zero(output, frames);
                handleFault(failure);
            }
        }

        @Override
        public boolean supportsDouble() {
            return delegate.supportsDouble();
        }

        @Override
        public void reset() {
            try {
                delegate.reset();
            } catch (Throwable failure) {
                handleFault(failure);
            }
        }

        @Override
        public int getInputChannelCount() {
            return delegate.getInputChannelCount();
        }

        @Override
        public int getOutputChannelCount() {
            return delegate.getOutputChannelCount();
        }

        @Override
        public int getLatencySamples() {
            return delegate.getLatencySamples();
        }

        private void handleFault(Throwable failure) {
            reportAudioFault(slot, failure);
        }

        private static void zero(float[][] buffer, int numFrames) {
            for (int ch = 0; ch < buffer.length; ch++) {
                Arrays.fill(buffer[ch], 0, numFrames, 0.0f);
            }
        }

        private static void zeroDouble(double[][] buffer, int numFrames) {
            for (int ch = 0; ch < buffer.length; ch++) {
                Arrays.fill(buffer[ch], 0, numFrames, 0.0);
            }
        }
    }
}
