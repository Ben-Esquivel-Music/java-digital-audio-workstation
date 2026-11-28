package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.AudioEngineSettings;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.audio.BackendStreamRung;
import com.benesquivelmusic.daw.core.audio.CallbackBackendAdapter;
import com.benesquivelmusic.daw.core.audio.CaptureInputSnapshot;
import com.benesquivelmusic.daw.core.audio.InputStallKind;
import com.benesquivelmusic.daw.core.audio.StreamOpenRefusedException;
import com.benesquivelmusic.daw.core.audio.StreamingProvision;
import com.benesquivelmusic.daw.core.audio.performance.XrunDetector;
import com.benesquivelmusic.daw.core.audio.portaudio.PortAudioBackend;
import com.benesquivelmusic.daw.core.mixer.Mixer;
import com.benesquivelmusic.daw.core.performance.PerformanceMonitor;
import com.benesquivelmusic.daw.sdk.audio.AudioBackend;
import com.benesquivelmusic.daw.sdk.audio.AudioBackendSelector;
import com.benesquivelmusic.daw.sdk.audio.AudioDeviceEvent;
import com.benesquivelmusic.daw.sdk.audio.AudioDeviceInfo;
import com.benesquivelmusic.daw.sdk.audio.BufferSizeRange;
import com.benesquivelmusic.daw.sdk.audio.ClockLockEvent;
import com.benesquivelmusic.daw.sdk.audio.ClockSource;
import com.benesquivelmusic.daw.sdk.audio.DeviceId;
import com.benesquivelmusic.daw.sdk.audio.FormatChangeReason;
import com.benesquivelmusic.daw.sdk.audio.JavaxSoundBackend;
import com.benesquivelmusic.daw.sdk.audio.MixPrecision;
import com.benesquivelmusic.daw.sdk.audio.WasapiBackend;
import com.benesquivelmusic.daw.sdk.audio.XrunEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Default {@link AudioEngineController} that drives a real {@link AudioEngine}.
 *
 * <p>Owns the engine's {@link StreamingProvision} — the requested SDK
 * {@link AudioBackend} plus its explicit fallback ladder (story 316) — and
 * coordinates reconfiguration: stop the current stream, mutate the engine's
 * format, rebuild the provision when the requested backend or device
 * changed, then restart the stream through the engine's one open seam.
 * Each engine re-configuration reuses the same {@code AudioEngine} instance
 * so that all sub-controllers (transport, mixer, editors) keep their
 * existing engine references intact. The controller owns every provision
 * backend instance's lifecycle; the engine only opens and closes streams on
 * them.</p>
 *
 * <p>Capture state is the recording pipeline's, driven from the FX thread —
 * with one deliberate exception (story 327, PR #982 review): on a device
 * loss, the thread that declares it ({@link #declareDeviceLost}) ends
 * capture through {@link AudioEngine#haltRecordingCapture()} (lock-free: the
 * engine's capture-halt generation is advanced atomically, then every
 * installed recording callback closes its ring's producer gate and both
 * callback slots are emptied, with volatile stores) before it publishes
 * DEVICE_LOST. For a removal or a stall that is also before it closes the
 * lost stream, so that no stream reopened before the loss's FX turn can
 * publish into the take being rescued; for a reset whose reopen failed, the
 * reset had already closed the stream (ruling E113). The seal, the transport
 * stop, the flags and the UI transitions stay on FX (Recording Reliability
 * book §5.5, §6.1).</p>
 */
final class DefaultAudioEngineController implements AudioEngineController {

    private static final Logger LOG = Logger.getLogger(DefaultAudioEngineController.class.getName());

    /**
     * What the person is told when settings that name no backend get Java
     * Sound because PortAudio could not be built (story 348, studio-engineer
     * ruling R1).
     */
    static final String PORTAUDIO_UNAVAILABLE_NOTICE = "PortAudio is unavailable — audio will play and"
            + " record through Java Sound. See System Capabilities in Help.";

    private final AudioEngine audioEngine;
    private final TestTonePlayer tonePlayer;
    private final Runnable postReconfigureCallback;
    private final NotificationManager notifications;
    /**
     * Maps a UI-facing backend name (e.g. {@code "ASIO"}, {@code "WASAPI"},
     * {@code "CoreAudio"}, {@code "JACK"}, {@code "Mock"}) to a fresh SDK
     * {@link AudioBackend} instance. Story 130: the selector is the single
     * place that knows the {@link AudioBackend} sealed permits, so this
     * controller no longer hand-rolls a {@code switch} that fell through
     * to {@code null} for every platform backend.
     */
    private final AudioBackendSelector backendSelector;
    private final SubmissionPublisher<EngineStateChange> engineStatePublisher = new SubmissionPublisher<>();
    private final SubmissionPublisher<AudioDeviceEvent> deviceEventPublisher =
            new SubmissionPublisher<>();
    /**
     * The one publisher {@link #xrunEvents()} hands out for the controller's
     * life (story 338): every {@link XrunDetector} this
     * controller builds borrows it, so a subscriber outlives each detector
     * rebuild. Closed by {@link #shutdown()} after the health monitor stopped.
     */
    private final SubmissionPublisher<XrunEvent> xrunPublisher = new SubmissionPublisher<>();
    /**
     * The one publisher {@link #clockLockEvents()} hands out (story 338):
     * it re-emits the clock-lock events of the backend the
     * device-event watch is bound to, re-bound with that watch. Closed by
     * {@link #shutdown()}.
     */
    private final SubmissionPublisher<ClockLockEvent> clockLockPublisher = new SubmissionPublisher<>();
    /** Lifecycle-owned subscriber for the currently bound backend's clock-lock events. */
    private final AtomicReference<ClockLockSubscriber> clockLockSubscriber = new AtomicReference<>();
    /** Run after every completed stream open; see {@link #setStreamOpenedCallback(Runnable)}. */
    private volatile Runnable streamOpenedCallback;
    /** Run after every clock-source selection; see {@link #setClockSourceSelectedCallback(Runnable)}. */
    private volatile Runnable clockSourceSelectedCallback;
    /** True from the first step of {@link #declareDeviceLost} until DEVICE_LOST is published. */
    private volatile boolean deviceLossBeingDeclared;
    /**
     * Whether {@link #PORTAUDIO_UNAVAILABLE_NOTICE} was shown; once per
     * session, because the library search path is fixed when the JVM starts.
     * Guarded by this controller's monitor.
     */
    private boolean portAudioUnavailableNoticeShown;
    private volatile XrunDetector xrunDetector;
    /**
     * The xrun log the health monitor's feed writes and the status strip
     * reads (story 338, rulings E17, E19 and E22).
     */
    private final XrunJournal xrunJournal = new XrunJournal();
    /** Ticked by the health monitor right after the heartbeat watchdog. */
    private final XrunFeed xrunFeed;
    private volatile EngineState engineState = EngineState.STOPPED;
    /**
     * Set by {@link #onDeviceArrived(DeviceId)} around the reopen it drives
     * for the lost device's return (story 327 fix round, PR #982 CI): while
     * it is set, the stream-open seam {@link #onStreamOpened} — which that
     * reopen fires re-entrantly, on the same thread, inside
     * {@code startAudioOutput()} — binds the watch but publishes no state,
     * so the return's {@link EngineState#STOPPED} is published by
     * {@code onDeviceArrived} itself, after {@code pauseAudioOutput()} has
     * parked the stream. Guarded by this controller's monitor: every read
     * and write is in a {@code synchronized} method, and the only thread
     * that can observe it set is the one that set it, because
     * {@code onDeviceArrived} holds the monitor for the whole reopen.
     */
    private boolean returnReopenInProgress;
    /**
     * Whether a reopen of the lost device — the person's Reconnect or the
     * device's own return — is under way, from before its open until after
     * the state it ends with is published. Volatile: the device-event thread
     * reads it without the monitor, to keep a driver request the reopened
     * stream may send.
     */
    private volatile boolean lostDeviceReopenUnderWay;
    /**
     * How the device the latest DEVICE_LOST names was lost, as published
     * with it; {@link EngineStateChange.LossCause#REMOVED} before the first
     * loss. Guarded by this controller's monitor.
     */
    private EngineStateChange.LossCause lostCause = EngineStateChange.LossCause.REMOVED;
    /** Backend whose deviceEvents() we are currently subscribed to. */
    private final AtomicReference<AudioBackend> boundBackend = new AtomicReference<>();
    /**
     * The endpoint whose hot-plug events this controller is SUBSCRIBED to —
     * the provisioned first rung while the engine is stopped, then the rung
     * that actually won once an open completes, because the engine's
     * stream-open seam re-points it on every open.
     *
     * <p>It is an identity used to answer "is this incoming
     * {@link AudioDeviceEvent} about my endpoint?", and deliberately NOT a
     * claim that a stream is open: nothing clears it on close, so after an
     * ordinary Stop it still names the last endpoint watched.
     * {@link AudioEngine#isStreamOpen()} is the only authority for whether a
     * stream is open, so a handler whose behaviour presumes one —
     * {@link #onDeviceRemoved(DeviceId)} — asks the engine in addition to
     * matching on this value (story 316 review).</p>
     */
    private final AtomicReference<DeviceId> watchedDevice = new AtomicReference<>();
    /** Lifecycle-owned subscriber for the currently bound backend generation. */
    private final AtomicReference<DeviceEventSubscriber> deviceEventSubscriber =
            new AtomicReference<>();
    private final AtomicBoolean controllerClosed = new AtomicBoolean();

    /**
     * The requested endpoint (backend + device names) the currently
     * installed {@link StreamingProvision} was built from, or {@code null}
     * when no provision has been applied through
     * {@link #applyConfiguration(Request)} yet. Repeated reconfigures that
     * only change buffer size / sample rate leave the provision (and its
     * backend instances) untouched so they neither re-create backends nor
     * re-emit fallback notifications; any endpoint change rebuilds it so
     * the requested rung's {@link DeviceId} always names the configured
     * device (story 316 — the device is honoured on every open).
     */
    private ProvisionEndpoint appliedProvisionEndpoint;

    /** The (backend, input device, output device) triple a provision serves. */
    private record ProvisionEndpoint(
            String backendName, String inputDeviceName, String outputDeviceName) {
    }

    /**
     * Per-device calibration overrides (in sample frames) accepted by
     * the user via {@code LatencyCalibrationDialog} — story 217. Keyed
     * by the device-key encoding used by {@link AudioSettingsStore.Settings#deviceKey(DeviceId)}.
     * The override for the currently {@linkplain #watchedDevice watched}
     * device — calibration is accepted while the transport is STOPPED, so
     * it cannot be keyed on an open stream — is folded into
     * {@link #reportedLatency()} so the recording pipeline shifts
     * captured clips by the calibrated value rather than by the
     * driver's (mistrusted) report. Persisted to
     * {@code ~/.daw/audio-settings.json} through
     * {@link com.benesquivelmusic.daw.sdk.audio.AudioSettingsStore}'s
     * {@code latencyOverrideFramesByDeviceKey} map.
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Integer>
            latencyOverridesByDeviceKey = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Single-thread worker that runs the
     * {@link AudioDeviceEvent.FormatChangeRequested} reopen flow off the
     * device-event thread (story 218). Coalescing of rapid-fire reset
     * requests (the user spinning a buffer-size dropdown produces many
     * events) is implemented by scheduling onto this executor with a
     * 250&nbsp;ms debounce delay; if a fresh request arrives before the
     * scheduled task runs, the previous task is cancelled and replaced.
     *
     * <p>This is <b>not</b> the audio callback thread — it is a
     * dedicated daemon worker named {@code "daw-format-change-worker"}.
     * Format-change reopens involve closing and reopening the audio
     * backend, which is far too heavy for the RT thread.</p>
     */
    private final ScheduledExecutorService formatChangeWorker =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "daw-format-change-worker");
                t.setDaemon(true);
                return t;
            });

    /**
     * The production drain seam for the {@link PerformanceMonitor}'s
     * deferred RT events (story 314 review follow-up). The RT audio
     * callback records underruns and warning-threshold transitions as
     * lock-free pending state; logging and warning-listener delivery are
     * forbidden on the audio callback, so this dedicated single-thread
     * daemon worker ({@code "daw-monitor-event-drain"}) calls
     * {@link PerformanceMonitor#publishPendingEvents()} every
     * {@value #MONITOR_EVENT_DRAIN_MILLIS}&nbsp;ms for the controller's
     * whole lifetime. That keeps underrun log lines and warning listeners
     * delivering even when every dialog is closed — the drain must never
     * depend on a UI poll such as {@link #getCpuLoadPercent()}.
     *
     * <p>Each tick looks the monitor up via
     * {@link AudioEngine#getPerformanceMonitor()} — never caches it —
     * because {@code EngineBinder.refreshPerformanceMonitor()} replaces
     * the instance after format changes. Shut down in {@link #shutdown()}.</p>
     */
    private final ScheduledExecutorService monitorEventDrain =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "daw-monitor-event-drain");
                t.setDaemon(true);
                return t;
            });

    /** Fixed delay between {@link #monitorEventDrain} ticks. */
    private static final long MONITOR_EVENT_DRAIN_MILLIS = 250L;

    /** Fixed delay between engine-health monitor ticks (story 338). */
    static final long ENGINE_HEALTH_TICK_MILLIS = 100L;

    /** The label of the action that reopens a lost device (story 338, ruling E6). */
    static final String RECONNECT_ACTION = "Reconnect";

    /** A Reconnect that could not start: nothing was tried on the device, so it is not named (ruling E139). */
    static final String RECONNECT_NOT_STARTED_MESSAGE =
            "Reconnect could not start. Choose Reconnect again, or choose another device in Audio Settings.";

    /** The Reconnect queued or running, if any; see {@link #reconnectLostDevice}. */
    private final AtomicReference<Thread> reconnectInFlight = new AtomicReference<>();
    /** Makes each Reconnect's thread; a test replaces it before the first Reconnect. */
    private volatile ThreadFactory reconnectThreads =
            Thread.ofVirtual().name("daw-audio-device-reconnect").factory();

    /**
     * The engine-health monitor (story 338): one single-thread
     * daemon scheduler, "daw-engine-health-monitor", that ticks the
     * {@link #heartbeatWatchdog} and then the xrun feed every
     * {@value #ENGINE_HEALTH_TICK_MILLIS}&nbsp;ms. Created only by
     * {@link #startEngineHealthMonitor()} — no constructor starts it, so a
     * controller built by a test is never watched unless the test asks — and
     * shut down, never {@code shutdownNow()}-ed, by
     * {@link #stopEngineHealthMonitor()}: a tick may be inside a device-loss
     * reaction whose pump join an interrupt would cut short.
     */
    private final AtomicReference<ScheduledExecutorService> engineHealthMonitor = new AtomicReference<>();
    /** Set once by {@link #stopEngineHealthMonitor()}; read by every tick and by the stall entry's re-check. */
    private volatile boolean engineHealthMonitorStopped;
    /** The monitor's clock; a test replaces it before the first tick. */
    private volatile LongSupplier engineHealthClock = System::nanoTime;
    /** Serializes ticks: the monitor's and a test's. Never taken while the controller monitor is held. */
    private final Object engineHealthTickLock = new Object();
    private final EngineHeartbeatWatchdog heartbeatWatchdog;
    /**
     * The render-drive epoch the latest device loss read as it was declared
     * (story 338, amendment A14; {@link #lostDriveEpoch()}); {@code -1}
     * before the first loss.
     */
    private volatile long lostDriveEpoch = -1L;
    /** Whether a take's capture was installed when the latest loss halted capture. */
    private volatile boolean captureActiveAtLoss;
    /**
     * Read on the FX thread when the person chooses Reconnect, and on the
     * device-event thread when the lost device returns, before its reopen:
     * whether the loss rescued a take, so a reconnect or a return that
     * succeeds leaves the words to the record coordinator (amendment A13).
     * Until the window installs the record state's answer it is whether a
     * take's capture was installed at the loss.
     */
    private volatile BooleanSupplier takeRescuedQuery = () -> captureActiveAtLoss;

    /**
     * Coalescing window: when another
     * {@link AudioDeviceEvent.FormatChangeRequested} arrives within this
     * delay, the previous pending reopen is cancelled and rescheduled
     * (story 218: "the user spinning a buffer-size dropdown produces
     * multiple events").
     */
    private static final long FORMAT_CHANGE_COALESCE_MILLIS = 250L;

    /**
     * Why a format change is refused while the render pump's exit cannot be
     * confirmed — shared by BOTH paths that mutate the engine format
     * ({@link #applyConfiguration(Request)} and the device-event reopen), so
     * the two wordings cannot drift apart (story 316 re-review).
     *
     * <p>This replaced the fixed {@code FORMAT_CHANGE_DRAIN_MILLIS = 200L}
     * sleep the reopen path used to take between its stop and its reopen. A
     * fixed sleep is not quiescence: it proved nothing about whether the
     * render pump had left {@code processBlock}, and it paid its full cost
     * even when the pump had already gone. {@link #stopAndConfirmPumpQuiesced()}
     * asks the engine instead, and answers as soon as the pump is really
     * out.</p>
     */
    private static final String PUMP_STILL_RENDERING =
            "it did not exit in time and may still be inside processBlock, so the engine"
                    + " format must not be changed under it; retry once the pump unblocks";

    /** Holds the currently-pending coalesced reopen task, if any. */
    private final AtomicReference<ScheduledFuture<?>> pendingFormatChange =
            new AtomicReference<>();

    /**
     * Latest pending format-change request — replaced when a new one
     * arrives during the coalescing window so the eventual reopen uses
     * the freshest proposed format / reason.
     */
    private final AtomicReference<AudioDeviceEvent.FormatChangeRequested> latestFormatChange =
            new AtomicReference<>();

    /**
     * A reopen a driver asked for: the request it answers, the device that
     * request named, and the stream it found at the request — whether one
     * was open, and whether it was paused.
     */
    private record ResetReopen(DeviceId watched, AudioDeviceEvent.FormatChangeRequested request,
                               boolean wasOpen, boolean wasPaused) {

        /** This reopen answering {@code later}, a request that came while it waited; the latest wins whole. */
        ResetReopen joinedBy(DeviceId laterWatched, AudioDeviceEvent.FormatChangeRequested later) {
            return new ResetReopen(laterWatched, later, wasOpen, wasPaused);
        }
    }

    /**
     * The reopen a driver asked for that waits for a driver's control panel
     * to close, or {@code null} (ruling E278): set, before any call into the
     * driver, while a panel is open, and kept while a later request is in its
     * 250&nbsp;ms window; ended by its reopen once the panel has closed, by any
     * apply that reaches {@link #endTheWaitForTheSettings()} (rulings E288 and E304),
     * by a declared loss, or by {@link #shutdown()}. Written only under this controller's
     * monitor, and never set once the controller is closed; volatile for the
     * reads that take no monitor.
     */
    private volatile ResetReopen reopenAwaitingPanel;

    /**
     * Serializes native driver control-panel launches against EACH OTHER,
     * without serializing them against the rest of the controller (story 316
     * re-review).
     *
     * <p>This replaced a {@code synchronized (DefaultAudioEngineController.this)}
     * block wrapped around the panel action. That monitor supplied two
     * properties, only one of which is worth its cost:</p>
     *
     * <ul>
     *   <li><strong>Serialization of the panel action against itself</strong>
     *       &mdash; two concurrent {@code ASIOControlPanel()} downcalls into
     *       one driver is undefined native behaviour. Kept, here.</li>
     *   <li><strong>Serialization of the panel against every other controller
     *       operation</strong> &mdash; dropped. The action blocks for as long
     *       as the user leaves a MODAL driver dialog open, which is unbounded
     *       by construction: the SDK exempts precisely this one downcall from
     *       {@code AsioControlThread}'s fifteen-second budget because "a user
     *       reading a driver dialog is not a wedged driver". Held across the
     *       controller monitor, that unbounded wait froze every
     *       {@code synchronized} method behind the user's attention span
     *       &mdash; device-arrival and device-removal handling, the settings
     *       dialog's enumeration queries, {@link #applyConfiguration(Request)},
     *       {@link #shutdown()}, and {@link #openControlPanel()} itself, which
     *       {@code SettingsDialog.updateAudioUtilityDisabledState()} calls on
     *       the JavaFX application thread. An open driver panel therefore
     *       froze the entire UI until the user closed it.</li>
     * </ul>
     *
     * <p>A {@link ReentrantLock} rather than a second monitor &mdash; and
     * CARRIER PINNING is not the reason, though an earlier revision of this
     * javadoc said it was. This reactor targets JDK&nbsp;26
     * ({@code java.version} 26 in the root POM), and JEP&nbsp;491 removed
     * monitor pinning in JDK&nbsp;24, so a virtual thread blocking on a
     * monitor no longer pins its carrier. The reasons that survive are (a)
     * this is a DIFFERENT lock from the controller monitor the FX thread
     * contends for, which is the entire point of the split, and (b)
     * try/finally makes the critical section's extent explicit at the one
     * call site that takes it, so the lock order below can be read straight
     * off {@link #runControlPanel(AudioBackend, Runnable)}.</p>
     *
     * <h2>Lock order</h2>
     * <p>THREE locks are in play on the panel path since the engine gained
     * its own half of the control-panel guard, and
     * {@link #runControlPanel(AudioBackend, Runnable)} takes the other two
     * as SIBLINGS under this one rather than nesting them:</p>
     * <pre>
     * controlPanelLock &rarr; controller monitor          (brief: field stores and a clock read)
     * controlPanelLock &rarr; AudioEngine.lifecycleLock   (possibly LONG)
     * </pre>
     * <p>{@link #registerOpenControlPanel(AudioBackend)} and
     * {@link #releaseOpenControlPanel(AudioBackend)} are still
     * {@code synchronized}, but they do nothing beyond storing
     * {@link #controlPanelBackend} and, at the release, asking the heartbeat
     * watchdog for its start-up allowance (ruling E228), which reads the
     * engine-health clock, stores two fields and takes no lock, and handing a
     * reopen that waited for the panel to the format-change worker (ruling
     * E278), whose queue lock is a leaf; the engine calls
     * {@link AudioEngine#beginControlPanelSession(AudioBackend)} /
     * {@link AudioEngine#endControlPanelSession(AudioBackend)} are made by
     * {@code runControlPanel} itself, with the monitor already released. The
     * nesting [controller monitor &rarr; lifecycleLock] is GONE from this
     * path, and its removal is the point rather than a tidy-up:
     * {@code endControlPanelSession} does not merely clear a field, it
     * DRAINS the close its registration deferred &mdash; the engine's
     * bounded pump join followed by {@code close()} on the retained handle,
     * a seam that engine's own blocking budget prices as UNBOUNDED for
     * PortAudio and as minutes for a slow ASIO driver. Made from inside the
     * monitor it would queue every {@code synchronized} method behind a
     * native teardown, which is this same stall merely moved from "while the
     * user reads the dialog" to "while the driver tears the stream down".
     * The chain is acyclic because no thread ever walks any part of it
     * backwards:</p>
     * <ul>
     *   <li>This lock is the OUTERMOST link. It is acquired only by
     *       {@code runControlPanel}, from a thread that holds neither the
     *       controller monitor nor the engine's lifecycle lock &mdash;
     *       {@link #openControlPanel()} resolves the backend and its action
     *       under the monitor and RETURNS, so the action runs with the
     *       monitor released. Nothing that holds the monitor, and nothing
     *       inside the engine, ever waits for this lock.</li>
     *   <li>Both edges out of it end at a LEAF, so neither can close a
     *       cycle: the monitor is held here only across a field store and,
     *       at the release, the watchdog's allowance request, which takes no
     *       lock, and the hand-off of a reopen that waited for the panel to the
     *       format-change worker, whose queue lock no thread holds while it
     *       waits for this monitor, and the lifecycle lock is taken here with no
     *       other lock of ours
     *       held. [controller monitor &rarr; lifecycleLock] still exists
     *       ELSEWHERE &mdash; {@link #applyConfiguration(Request)},
     *       {@link #installDefaultProvision()} and {@link #shutdown()} take
     *       it on every engine lifecycle call they make &mdash; and this
     *       path simply no longer contributes to it.</li>
     *   <li>The reverse edges do not exist. The engine never calls the
     *       application while holding {@code lifecycleLock} &mdash; its
     *       stream-open listener, its fallback events and its RT-clock
     *       releases are all deferred past the unlock through the engine's
     *       {@code PendingAnnouncements} &mdash; so no thread ever holds the
     *       lifecycle lock and then waits for this controller's monitor or
     *       for this lock. Nor does anything holding the monitor wait for
     *       this lock: the only acquisition is in {@code runControlPanel},
     *       reached from the action {@link #openControlPanel()} handed back
     *       after releasing the monitor.</li>
     * </ul>
     * <p>{@link #setEngineState} is {@code synchronized} too (story 327 fix
     * round) and takes one more lock under the monitor — the
     * {@link java.util.concurrent.SubmissionPublisher}'s own, inside its
     * non-blocking {@code offer} — which is a leaf: delivery to subscribers
     * runs on the publisher's executor, never on a thread that holds the
     * publisher's lock while waiting for this monitor, so the edge
     * [controller monitor &rarr; publisher lock] closes no cycle.</p>
     */
    private final ReentrantLock controlPanelLock = new ReentrantLock();

    /**
     * The backend instance whose native control panel is open right now, or
     * {@code null}. Guarded by this controller's monitor; read by
     * {@link #closeProvisionBackends(StreamingProvision, StreamingProvision)},
     * which always runs under that monitor. The SAME instance is published to
     * the engine as the other half of the guard, by
     * {@link #runControlPanel(AudioBackend, Runnable)}, which establishes
     * BOTH registrations before it runs the panel action and withdraws both
     * after it returns. They are two separate stores rather than one atomic
     * act, which is all either guard needs: they protect two INDEPENDENT
     * operations (this controller's INSTANCE closes and the engine's HANDLE
     * closes), and {@link #controlPanelLock} brackets the whole register →
     * action → release sequence, so no second panel session can interleave
     * with either store.
     *
     * <p>This is the ONE property the monitor-wrapped panel action genuinely
     * provided and that had to survive its removal, and it now covers BOTH
     * kinds of close that can reach a backend whose dialog is up:</p>
     * <ul>
     *   <li><strong>This controller's own INSTANCE closes.</strong>
     *       {@link #closeProvisionBackends(StreamingProvision,
     *       StreamingProvision)} — the best-effort close of the backend
     *       instances this controller owns, on a provision swap and on
     *       shutdown alike — skips an instance registered here, because that
     *       close frees exactly the native state the dialog is running on.
     *       Registration happens under the monitor, and every path that
     *       reaches that method enters through a {@code synchronized} one
     *       ({@link #applyConfiguration(Request)},
     *       {@link #installDefaultProvision()}, {@link #shutdown()}) and
     *       holds the monitor for its whole duration, so a close either
     *       observes the registration and skips the instance, or completes
     *       strictly before the panel begins.</li>
     *   <li><strong>The ENGINE's own HANDLE closes.</strong> These run inside
     *       {@link AudioEngine}, which is now told about the registration:
     *       {@link #runControlPanel(AudioBackend, Runnable)} calls
     *       {@link AudioEngine#beginControlPanelSession(AudioBackend)} ahead
     *       of the panel action and
     *       {@link AudioEngine#endControlPanelSession(AudioBackend)} in its
     *       {@code finally}. That class calls {@code AudioBackend.close()}
     *       from SIX places; FIVE of them consult the registration and
     *       refuse or defer rather than free the handle:
     *       {@link AudioEngine#stopAudioOutput()} retains the handle (and
     *       still reports quiescence — the pump really did stop, only the
     *       close was deferred),
     *       {@link AudioEngine#setStreamingProvision(StreamingProvision)}
     *       refuses the swap, the retained-handle release ahead of a fresh
     *       open refuses the open, a failed pump start's unwind skips its
     *       close, and a failed ladder hop's unwind reports the handle
     *       unreleased — which abandons the walk rather than opening a
     *       fallback rung beside a device that rung may still hold. The
     *       SIXTH is the engine's own drain inside
     *       {@code endControlPanelSession}, and it deliberately does NOT
     *       consult the registration: it runs only after that same method
     *       has cleared it, so a check there would already answer "no panel"
     *       — dead code rather than a refusal.</li>
     * </ul>
     *
     * <p>The first FOUR of those five refusals are delays rather than leaks:
     * each leaves the engine tracking the handle in
     * {@code RELEASE_PENDING}, and {@code endControlPanelSession} DRAINS
     * exactly that — it retries the close as soon as the dialog returns. The
     * fifth is different in kind. A
     * failed ladder hop happens during an open, before any handle is tracked,
     * so what it skips is that rung's own partial acquisition; the engine
     * reports it unreleased (which is what stops the walk) and then has
     * nothing left to retry. That instance is a provision backend this
     * controller owns, so it is closed by
     * {@link #closeProvisionBackends(StreamingProvision, StreamingProvision)}
     * on the next swap or shutdown — once the dialog has returned and the
     * registration above no longer skips it.</p>
     *
     * <p>So the promise is no longer scoped to a single method: for the
     * dialog's lifetime, no close from either layer frees the native state it
     * is running on. Both reconfigure orders are covered. A swap calls
     * {@link AudioEngine#setStreamingProvision(StreamingProvision)} FIRST
     * (see {@link #installProvision(StreamingProvision)}), and its
     * {@code abandonStreamOnOutgoingBackend} now refuses the swap outright
     * when the outgoing backend's panel is open, leaving the handle tracked
     * instead of closing it; shutdown calls
     * {@link AudioEngine#stopAudioOutput()} first, which retains the tracked
     * stream's handle, and its {@code closeProvisionBackends} then skips the
     * instance.</p>
     *
     * <p>ONE window remains, and it is a PRE-registration window: a close
     * that lands strictly BEFORE this field is set still reaches a backend
     * whose panel is about to open. {@link #openControlPanel()} resolves the
     * instance from {@link AudioEngine#getBackend()} — which IS the tracked
     * open backend whenever a stream is open — under the monitor and then
     * RETURNS an action; {@link #runControlPanel(AudioBackend, Runnable)}
     * registers that instance only when the action is actually invoked,
     * which may be much later and on another thread. A swap or a shutdown
     * that completes in between closes an instance the dialog is then opened
     * on. That is not a new exposure — the monitor-wrapped version also
     * resolved its backend before waiting for the monitor — and narrowing it
     * would mean holding a lock across the launch, which is the UI freeze
     * the {@link #controlPanelLock} split exists to prevent.</p>
     *
     * <p>What DID change is the window's tail. The two halves are now
     * established by two separate acts — this field under the monitor, then
     * the engine's under its lifecycle lock, and no lock a CLOSER takes
     * spans both ({@link #controlPanelLock} does, but only the panel path
     * ever acquires it) — so between them there is an interval in which THIS
     * controller would already skip the instance while the ENGINE would
     * still close the handle. It is narrow (a monitor enter/exit and one uncontended lock
     * acquisition, no I/O) and it is not a new KIND of exposure: an
     * engine-owned close never took this controller's monitor, so it could
     * always land between the two stores. Both are written down rather than
     * papered over.</p>
     */
    private AudioBackend controlPanelBackend;

    /**
     * Creates the controller with the production backend selector. There is
     * no constructor that defaults the notification sink: every message
     * this controller sends — a lost device, a failed reopen, a backend
     * fallback — rides {@code notifications}, and a silent default is what
     * Recording Reliability book §6.3 forbids (story 327). {@code MainController}
     * passes the window's {@code NotificationBarSink}, which shows each notice
     * on the notification bar at the level this controller gives it; a test
     * passes a recording sink, or {@link NotificationManager#noop()} where
     * the notices are not what it checks.
     *
     * @param audioEngine             the engine this controller configures
     * @param postReconfigureCallback run after every applied configuration;
     *                                may be {@code null}
     * @param notifications           where this controller's messages go
     */
    DefaultAudioEngineController(AudioEngine audioEngine,
                                 Runnable postReconfigureCallback,
                                 NotificationManager notifications) {
        this(audioEngine, postReconfigureCallback, notifications, new AudioBackendSelector());
    }

    /**
     * Test-friendly constructor that injects an {@link AudioBackendSelector}
     * — typically one whose factory map maps {@code "Mock"} (or any other
     * permitted backend name) to {@link com.benesquivelmusic.daw.sdk.audio.MockAudioBackend}.
     */
    DefaultAudioEngineController(AudioEngine audioEngine,
                                 Runnable postReconfigureCallback,
                                 NotificationManager notifications,
                                 AudioBackendSelector backendSelector) {
        this.audioEngine = Objects.requireNonNull(audioEngine, "audioEngine must not be null");
        this.tonePlayer = new TestTonePlayer();
        this.postReconfigureCallback = postReconfigureCallback;
        this.notifications = Objects.requireNonNull(notifications, "notifications must not be null");
        this.backendSelector = Objects.requireNonNull(
                backendSelector, "backendSelector must not be null");
        this.xrunDetector = createDetectorFor(audioEngine.getFormat());
        audioEngine.setXrunDetector(xrunDetector);
        this.xrunFeed = new XrunFeed(audioEngine, () -> xrunDetector, xrunJournal);
        this.heartbeatWatchdog = new EngineHeartbeatWatchdog(new EngineHealthProbe(), new WatchdogReactions(),
                () -> engineHealthClock.getAsLong(), TimeUnit.MILLISECONDS.toNanos(ENGINE_HEALTH_TICK_MILLIS));
        // Story 316 review: follow the OPEN stream, not the requested rung.
        // A plain Play calls AudioEngine.startAudioOutput() directly from
        // TransportController — this controller is not in that loop at all —
        // so binding device events only where WE drive the open left the
        // subscription (and watchedDevice with it) pointed at a backend/device
        // the engine had already fallen back from: hot-unplug handling, channel
        // queries and latency overrides then all targeted the wrong endpoint.
        // The engine's stream-open seam fires on EVERY completed open with
        // the winning rung, which is the only place the winner is known.
        // An explicit lambda, not a method reference: bindBackendDeviceEvents
        // is overloaded (2-arg and 3-arg) and a method ref would silently
        // re-target if either overload's shape changed.
        audioEngine.setStreamOpenListener(
                (backend, device) -> onStreamOpened(backend, device));
        monitorEventDrain.scheduleWithFixedDelay(this::drainMonitorEvents,
                MONITOR_EVENT_DRAIN_MILLIS, MONITOR_EVENT_DRAIN_MILLIS,
                TimeUnit.MILLISECONDS);
    }

    /**
     * One {@link #monitorEventDrain} tick — see the field javadoc. The
     * monitor is looked up fresh per tick because
     * {@code EngineBinder.refreshPerformanceMonitor()} swaps the instance
     * after format changes; caching would leave this drain pumping a
     * dead monitor.
     */
    private void drainMonitorEvents() {
        try {
            PerformanceMonitor monitor = audioEngine.getPerformanceMonitor();
            if (monitor != null) {
                monitor.publishPendingEvents();
            }
        } catch (RuntimeException e) {
            // An escaping exception would silently cancel the fixed-delay
            // schedule and kill the drain for the rest of the session —
            // log and keep ticking.
            LOG.log(Level.WARNING, "Performance-monitor event drain tick failed", e);
        }
    }

    /**
     * Starts the engine-health monitor (story 338). Idempotent;
     * a no-op once {@link #stopEngineHealthMonitor()} or {@link #shutdown()}
     * ran. Lock-free; any thread. {@code MainController} calls it once the
     * engine-state bridge has subscribed.
     */
    void startEngineHealthMonitor() {
        if (engineHealthMonitorStopped || controllerClosed.get()) {
            return;
        }
        ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "daw-engine-health-monitor");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY);
            return thread;
        });
        if (!engineHealthMonitor.compareAndSet(null, monitor)) {
            monitor.shutdown();
            return;
        }
        if (engineHealthMonitorStopped || controllerClosed.get()) {
            monitor.shutdown();
            return;
        }
        try {
            monitor.scheduleWithFixedDelay(this::tickEngineHealthMonitor, ENGINE_HEALTH_TICK_MILLIS,
                    ENGINE_HEALTH_TICK_MILLIS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException stoppedMeanwhile) {
            LOG.log(Level.FINE, "The engine-health monitor was stopped while it started", stoppedMeanwhile);
        }
    }

    /**
     * Stops the engine-health monitor for good: a volatile flag every tick
     * and the stall entry read, then {@code shutdown()} — never
     * {@code shutdownNow()}, whose interrupt would cut short a device-loss
     * reaction inside a render-pump join. Lock-free and non-blocking; any
     * thread; idempotent. A tick already running finishes.
     */
    void stopEngineHealthMonitor() {
        engineHealthMonitorStopped = true;
        ScheduledExecutorService monitor = engineHealthMonitor.get();
        if (monitor != null) {
            monitor.shutdown();
        }
    }

    /**
     * One engine-health tick on the calling thread: the heartbeat watchdog,
     * then the xrun feed. The monitor runs it every
     * {@value #ENGINE_HEALTH_TICK_MILLIS}&nbsp;ms; a test calls it directly,
     * with the monitor never started. A failure is logged and abandons this
     * tick only, so the schedule survives it. Does nothing once the monitor
     * was stopped or the controller shut down.
     */
    void tickEngineHealthMonitor() {
        synchronized (engineHealthTickLock) {
            if (engineHealthMonitorStopped || controllerClosed.get()) {
                return;
            }
            try {
                heartbeatWatchdog.tick();
                feedXrunJournal();
            } catch (RuntimeException | VirtualMachineError failure) {
                LOG.log(Level.SEVERE, "An engine-health tick failed; the next one runs as usual", failure);
            }
        }
    }

    /**
     * Replaces the engine-health monitor's monotonic nanosecond clock. For
     * tests, before the first tick.
     *
     * @param clock the clock
     */
    void setEngineHealthClock(LongSupplier clock) {
        engineHealthClock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * The xrun feed's place in each engine-health tick: the feed writes the
     * journal and reports the gaps to the detector, which then offers its
     * pending events on {@link #xrunEvents()}.
     */
    private void feedXrunJournal() {
        xrunFeed.tick();
        xrunDetector.publishPending();
    }

    /**
     * The xrun log the engine-health monitor writes (story 338, rulings
     * E17, E19, E22 and E148): its entries, the count since its last restart
     * (a Settings apply, Restart Audio Engine, a reopen the driver asked for,
     * or Clear: {@link XrunJournal}), and the late blocks. The status strip
     * drains it on the FX thread.
     *
     * @return the journal; the same instance for the controller's life
     */
    XrunJournal xrunJournal() {
        return xrunJournal;
    }

    /**
     * The render-drive epoch the latest device loss read as it was declared
     * ({@link #declareDeviceLost}): for a removal or a heartbeat stall, the
     * epoch of the stream it closed, read before the close; for a reopen the
     * driver asked for that failed, read after the reset had already closed
     * the stream (ruling E113). The window's health drain gets it at the
     * loss's delivery: its device-side sustained runs start over, readings
     * of that drive or an older one escalate nothing device-side, and an
     * engine fault latched for such a drive clears when every category it
     * latched is device-side (amendment A14); {@code -1} before the first
     * loss. Lock-free.
     */
    long lostDriveEpoch() {
        return lostDriveEpoch;
    }

    /**
     * Installs the query that answers, when the person chooses Reconnect or
     * the lost device returns, whether the loss rescued a take (amendment
     * A13).
     *
     * @param query read on the FX thread for a Reconnect and on the
     *              device-event thread for a return; must not block
     */
    void setTakeRescuedQuery(BooleanSupplier query) {
        takeRescuedQuery = Objects.requireNonNull(query, "query must not be null");
    }

    /**
     * Installs what runs after every completed stream open, on the thread
     * that completed it, once the device-event and clock-lock watch has moved
     * to the stream — the clock indicator starts a new stream there and reads
     * its source (rulings E82 and E119). It must not block; a failure is
     * logged.
     *
     * @param callback the callback, or {@code null} for none
     */
    void setStreamOpenedCallback(Runnable callback) {
        streamOpenedCallback = callback;
    }

    /**
     * Replaces what makes each Reconnect's thread, so a test can make one
     * that cannot start.
     *
     * @param threads the factory
     */
    void setReconnectThreadFactory(ThreadFactory threads) {
        reconnectThreads = Objects.requireNonNull(threads, "threads must not be null");
    }

    /**
     * Installs what runs after every {@link #selectClockSource} — also when
     * the backend refused the source — on the selecting thread, outside the
     * controller's monitor: the clock indicator reads its source again there,
     * since a source chosen in Settings applies at once, with no
     * reconfigure. It must not block; a failure is logged.
     *
     * @param callback the callback, or {@code null} for none
     */
    void setClockSourceSelectedCallback(Runnable callback) {
        clockSourceSelectedCallback = callback;
    }

    /** What the heartbeat watchdog reads: the engine, lock-free. */
    private final class EngineHealthProbe implements EngineHeartbeatWatchdog.Probe {
        @Override
        public long renderDriveEpoch() {
            return audioEngine.audioHealth().renderDriveEpoch();
        }

        @Override
        public boolean isRenderDriveAlive() {
            return audioEngine.isRenderDriveAlive();
        }

        @Override
        public long renderDriveBeats() {
            return audioEngine.audioHealth().renderDriveBeats();
        }

        @Override
        public OptionalLong deviceCallbackPeriods() {
            return audioEngine.audioHealth().deviceCallbackPeriods();
        }

        @Override
        public long bufferPeriodNanos() {
            AudioFormat format = audioEngine.getFormat();
            return Math.max(1L, Math.round(format.bufferSize() * 1_000_000_000.0 / format.sampleRate()));
        }

        @Override
        public List<CaptureInputSnapshot> captureInputs() {
            return audioEngine.captureInputs();
        }

        @Override
        public boolean isRecordingCaptureActive() {
            return audioEngine.isRecordingCaptureActive();
        }
    }

    /** Where the heartbeat watchdog's verdicts go. */
    private final class WatchdogReactions implements EngineHeartbeatWatchdog.Reactions {
        @Override
        public boolean streamStalled(EngineHeartbeatWatchdog.StreamStall stall) {
            return onHeartbeatStalled(stall);
        }

        @Override
        public void inputStalled(CaptureInputSnapshot input, InputStallKind kind) {
            if (engineHealthMonitorStopped || controllerClosed.get()) {
                return;
            }
            try {
                if (audioEngine.declareInputStalled(input.handle(), kind)) {
                    LOG.warning("audio.watchdog: the input from " + input.sourceName()
                            + (kind == InputStallKind.STOPPED ? " stopped delivering audio" : " delivered no audio")
                            + "; it was ended");
                }
            } catch (IllegalArgumentException notThisEngines) {
                LOG.log(Level.WARNING, "audio.watchdog: a stalled input could not be ended", notThisEngines);
            }
        }
    }

    @Override
    public String getActiveBackendName() {
        // Not synchronized: the Settings dialog reads it on the FX thread
        // twice a second, and a device loss or a Reconnect holds the monitor
        // across a driver call. The engine's read below takes no lock.
        // Story 316 review — honest reporting (book §3.2 / §5.2): "active"
        // is the backend whose stream is OPEN, full stop. Open means
        // RUNNING or PAUSED: a paused stream renders nothing but still owns
        // the device handle, so it is named — "None" would claim the device
        // is free while the engine still holds it. This used to fall back to
        // the installed provision's first rung when no stream was open at
        // all, so the Settings utility panel kept naming a backend as active
        // after Stop and after an open failure — exactly the
        // requested-vs-active lie the story exists to remove. The "which
        // backend should be queried or configured" question that fallback
        // answered is a different fact and lives in
        // getProvisionedBackendName().
        return audioEngine.openStreamBackendName().orElse(BACKEND_NONE);
    }

    @Override
    public synchronized String getProvisionedBackendName() {
        // Story 316 review — the configured / effective backend: the OPEN
        // stream's backend when one is open; otherwise the installed
        // provision's FIRST RUNG — the backend the next open will actually
        // try, which can differ from requestedBackendName() when the
        // requested backend failed the availability/streaming gate;
        // otherwise "None". Startup configuration, device enumeration and
        // the Settings dialog's live-endpoint resolution read this one:
        // they need a backend to query while the transport is stopped,
        // when getActiveBackendName() honestly answers "None".
        Optional<String> open = audioEngine.openStreamBackendName();
        if (open.isPresent()) {
            return open.get();
        }
        StreamingProvision provision = audioEngine.getStreamingProvision();
        return provision != null ? provision.firstRung().backend().name() : BACKEND_NONE;
    }

    @Override
    public synchronized List<String> getAvailableBackendNames() {
        // Union of the adapted legacy PortAudio backend (story 316: it now
        // streams behind the SDK interface via CallbackBackendAdapter), the
        // selector's available-and-streamable SDK names. The selector's
        // availability/supportsStreaming() gates keep backends
        // whose streaming path is not available in this build — sink()
        // discards (WASAPI / CoreAudio / JACK today), or an ASIO whose
        // native streaming shim is missing or incomplete (story 316 review)
        // — out of the offered list. Story 130: the dialog must be able to *select*
        // every backend the controller can *provision*.
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        // Story 316 review: the adapter here is an enumeration-only probe and
        // must not outlive this query. AudioBackend is AutoCloseable, and this
        // call site used to drop the instance unclosed, leaking a native
        // PortAudio handle every time the backend list was refreshed. The one
        // production caller is DeviceEnumerationTask, which both the Settings
        // dialog and the FirstRunWizard run off the FX thread on every device
        // refresh — so the leak recurred per refresh, not once per session.
        // try-with-resources releases it on BOTH branches, matching
        // tryCreatePortAudioAdapter()'s closeQuietly and withSdkBackend()'s
        // try (probe).
        try (AudioBackend probe = new CallbackBackendAdapter(new PortAudioBackend(), "", PortAudioBackend::new)) {
            if (probe.isAvailable()) {
                names.add("PortAudio");
            }
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "PortAudio unavailable", e);
        }
        names.addAll(backendSelector.availableBackendNames());
        return List.copyOf(names);
    }

    @Override
    public synchronized List<AudioDeviceInfo> listDevices() {
        // Open-aware: AudioEngine.getBackend() answers with the OPEN
        // stream's backend when one is open, else the provision's FIRST
        // RUNG — which is not necessarily the requested one, since a
        // gate-rejected request starts the ladder on a fallback. That is
        // exactly getProvisionedBackendName()'s rule, so the device list
        // always matches THAT reported backend — never the ACTIVE one,
        // which is "None" whenever no stream is open.
        AudioBackend backend = audioEngine.getBackend();
        if (backend == null) {
            return List.of();
        }
        try {
            return backend.listDevices();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to list audio devices", e);
            return List.of();
        }
    }

    @Override
    public synchronized List<AudioDeviceInfo> listDevices(String backendName) {
        if (backendName == null || backendName.isBlank() || BACKEND_NONE.equals(backendName)) {
            return List.of();
        }
        AudioBackend provisioned = audioEngine.getBackend();
        if (provisioned != null && backendName.equals(provisioned.name())) {
            return listDevices();
        }
        // Fresh throwaway probe, enumerated and closed. Story 316: every
        // name — including the adapted "PortAudio" and the SDK "Java
        // Sound" — resolves to an SDK AudioBackend instance now.
        try (AudioBackend probe = createStreamingBackendByName(backendName, "")) {
            if (probe == null) {
                return List.of();
            }
            return probe.listDevices();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to enumerate " + backendName + " devices", e);
            return List.of();
        }
    }

    @Override
    public double getCpuLoadPercent() {
        PerformanceMonitor monitor = audioEngine.getPerformanceMonitor();
        if (monitor == null) {
            return -1.0;
        }
        // Deliberately side-effect-free: the monitor's deferred RT events
        // (underrun log lines, warning transitions, warning listeners) are
        // drained by the always-active monitorEventDrain worker, not by
        // this read. A dialog poll must never be load-bearing for event
        // delivery.
        return monitor.getCpuLoadPercent();
    }

    @Override
    public synchronized BufferSizeRange bufferSizeRange(
            String backendName, String outputDeviceName) {
        return withSdkBackend(backendName, backend -> backend.bufferSizeRange(
                deviceId(backendName, outputDeviceName)), BufferSizeRange.DEFAULT_RANGE);
    }

    @Override
    public synchronized Set<Integer> supportedSampleRates(
            String backendName, String outputDeviceName) {
        return withSdkBackend(backendName, backend -> backend.supportedSampleRates(
                deviceId(backendName, outputDeviceName)),
                Set.of(44_100, 48_000, 88_200, 96_000, 176_400, 192_000));
    }

    @Override
    public synchronized List<ClockSource> clockSources(
            String backendName, String outputDeviceName) {
        return withSdkBackend(backendName, backend -> backend.clockSources(
                deviceId(backendName, outputDeviceName)), List.of());
    }

    /**
     * {@inheritDoc}
     *
     * <p>A switch on the open stream's device first re-arms the heartbeat
     * watchdog's start-up allowance (ruling E107): the driver may pause its
     * callbacks while it locks to the new source. Afterwards — also when the
     * backend refused — the {@linkplain #setClockSourceSelectedCallback
     * clock-source-selected callback} runs, outside the monitor.</p>
     */
    @Override
    public void selectClockSource(String backendName, String outputDeviceName, int sourceId) {
        try {
            synchronized (this) {
                DeviceId device = deviceId(backendName, outputDeviceName);
                if (switchesTheOpenStreamsClock(device)) {
                    heartbeatWatchdog.allowForAClockSourceSwitch();
                }
                withSdkBackend(backendName, backend -> {
                    backend.selectClockSource(device, sourceId);
                    return null;
                }, null);
            }
        } finally {
            Runnable selected = clockSourceSelectedCallback;
            if (selected != null) {
                try {
                    selected.run();
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "The clock-source-selected callback failed", e);
                }
            }
        }
    }

    /** Whether {@code device}, on its backend, carries the open stream. */
    private boolean switchesTheOpenStreamsClock(DeviceId device) {
        Optional<DeviceId> open = audioEngine.openStreamDevice();
        return open.isPresent() && audioEngine.openStreamBackendName().filter(device.backend()::equals).isPresent()
                && sameDevice(open.get(), device);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Not {@code synchronized}: the monitor is held across driver calls
     * during a loss, and the JavaFX thread reads this every frame.</p>
     */
    @Override
    public Optional<com.benesquivelmusic.daw.sdk.audio.ClockLockStatus> clockLockStatus() {
        return audioEngine.openStreamClockLockStatus();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Two volatile reads; never the controller's monitor.</p>
     */
    @Override
    public boolean isDeviceLost() {
        return deviceLossBeingDeclared || engineState == EngineState.DEVICE_LOST;
    }

    @Override
    public int getActiveThreadCount() {
        return audioEngine.getActiveThreadCount();
    }

    @Override
    public int getWorkerPoolSize() {
        return audioEngine.getWorkerPoolSize();
    }

    private volatile java.util.function.Supplier<java.util.concurrent.CompletionStage<Runnable>> recordConfigurationGuard =
            () -> java.util.concurrent.CompletableFuture.completedStage(() -> { });
    private final java.util.concurrent.atomic.AtomicBoolean configurationInProgress = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile Runnable configurationActivityCallback;
    private final java.util.concurrent.locks.ReentrantLock configurationLock = new java.util.concurrent.locks.ReentrantLock();
    private final com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher threadVerifier = new com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher();
    boolean isConfigurationChangeInProgress() { return configurationInProgress.get(); }
    void setConfigurationActivityCallback(Runnable callback) { configurationActivityCallback = Objects.requireNonNull(callback); }
    private void announceConfigurationActivity() {
        if (configurationActivityCallback == null) return;
        com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher.runOnFx(
                com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher.getDefault(), configurationActivityCallback);
    }
    private final ThreadLocal<Integer> configurationLeaseDepth = ThreadLocal.withInitial(() -> 0);

    void setRecordConfigurationGuard(java.util.function.Supplier<java.util.concurrent.CompletionStage<Runnable>> guard) {
        recordConfigurationGuard = Objects.requireNonNull(guard);
    }

    @Override
    public ConfigurationLease beginConfigurationChange() {
        int depth = configurationLeaseDepth.get();
        if (depth > 0) {
            configurationLeaseDepth.set(depth + 1);
            return () -> configurationLeaseDepth.set(configurationLeaseDepth.get() - 1);
        }
        var dispatcher = com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher.getDefault();
        if (threadVerifier.isFxThread()) {
            throw new IllegalStateException("Audio configuration must be applied on a background thread");
        }
        configurationLock.lock();
        configurationInProgress.set(true);
        final Runnable release;
        try {
            announceConfigurationActivity();
            release = recordConfigurationGuard.get().toCompletableFuture().join();
        } catch (RuntimeException failure) {
            configurationInProgress.set(false);
            try { announceConfigurationActivity(); }
            finally { configurationLock.unlock(); }
            if (failure instanceof java.util.concurrent.CompletionException completion
                    && completion.getCause() instanceof RuntimeException rejected) throw rejected;
            throw failure;
        }
        configurationLeaseDepth.set(1);
        return () -> {
            configurationLeaseDepth.remove();
            try { release.run(); }
            finally {
                configurationInProgress.set(false);
                try { announceConfigurationActivity(); }
                finally { configurationLock.unlock(); }
            }
        };
    }

    @Override
    public void applyConfiguration(Request request) {
        Objects.requireNonNull(request, "request must not be null");
        try (ConfigurationLease ignored = beginConfigurationChange()) {
            applyConfigurationWithPermit(request);
        }
    }

    private synchronized void applyConfigurationWithPermit(Request request) {
        Objects.requireNonNull(request, "request must not be null");
        LOG.info("Applying audio configuration: " + request);

        try {
            ResetReopen awaiting = endTheWaitForTheSettings();
            boolean openNow = audioEngine.isStreamOpen();
            // Ruling E288: a stream a driver's reset stopped while a driver's control panel stayed open is
            // restored by this apply, as that reset found it, instead of by the reopen that waited.
            boolean wasOpen = openNow || (awaiting != null && awaiting.wasOpen());
            // Story 316 review — isStreamOpen() is true for RUNNING *or*
            // PAUSED, so "was open" alone does not describe the lifecycle
            // state this reconfigure is about to destroy. The pause fact has
            // to be read HERE, before stopAndConfirmPumpQuiesced() clears
            // it: a user who paused transport and then changed buffer size,
            // device or backend used to get the stream back RUNNING, which
            // restarts the render pump AND the RT clock underneath a
            // transport they deliberately left paused.
            boolean wasPaused = openNow ? audioEngine.isStreamPaused() : (awaiting != null && awaiting.wasPaused());
            // Every apply that the record guard let
            // through is a reconfigure the engine cell shows, published before
            // the stream stops; a declined guard never reaches this method.
            setEngineState(EngineState.RECONFIGURING);
            // Story 316 re-review — this verdict is LOAD-BEARING and used to
            // be discarded. The predicate itself lives in
            // stopAndConfirmPumpQuiesced() because BOTH paths that mutate the
            // engine format have to consult it: this one and
            // performFormatChangeReopen(), which mutates the same field on
            // the same engine from the format-change worker. Guarding one
            // caller of a shared predicate and leaving the sibling open would
            // have left the hazard fully reachable.
            //
            // Refusing WHOLE is the honest outcome here: the rest of this
            // method — worker-pool size, xrun detector, provision rebuild,
            // restart — all presumes a stopped, quiesced engine. The throw
            // lands in the catch below, so the user is notified, the
            // controller ends in STOPPED, and the finally still runs
            // postReconfigureCallback: the settings dialog re-enables and the
            // reconfigure is retryable once the pump unblocks.
            if (!stopAndConfirmPumpQuiesced()) {
                throw new IllegalStateException(
                        "Cannot apply audio configuration while the render pump is still"
                                + " active: " + PUMP_STILL_RENDERING);
            }

            AudioFormat previous = audioEngine.getFormat();
            AudioFormat updated = new AudioFormat(
                    request.sampleRate().getHz(),
                    previous.channels(),
                    request.bitDepth(),
                    request.bufferFrames());
            audioEngine.setFormat(updated);

            // Story 125: apply the new worker-pool size to the engine. The
            // pool is locked at start() so the swap must happen between
            // stop() above and the start{,AudioOutput}() calls below.
            AudioEngineSettings previousSettings = audioEngine.getEngineSettings();
            if (previousSettings.workerPoolSize() != request.workerPoolSize()) {
                audioEngine.setEngineSettings(
                        previousSettings.withWorkerPoolSize(request.workerPoolSize()));
            }

            // Buffer size or sample rate may have changed — rebuild the
            // xrun detector so its deadline matches the new format, and
            // reset the counter per the issue's reset-on-reconfigure rule.
            replaceXrunDetector(updated);

            // Story 316: the engine streams through ONE provision slot. Rebuild
            // the provision only when the requested endpoint (backend + device
            // names) actually changed, so repeated buffer-size / sample-rate
            // reconfigures neither re-create backend instances nor re-emit
            // fallback notifications. Any endpoint change rebuilds it — the
            // requested rung's DeviceId is how the configured device is
            // honoured on EVERY subsequent open (book §3.2, never index 0).
            ProvisionEndpoint endpoint = new ProvisionEndpoint(
                    request.backendName(), request.inputDeviceName(), request.outputDeviceName());
            StreamingProvision provision = audioEngine.getStreamingProvision();
            if (provision == null || !endpoint.equals(appliedProvisionEndpoint)) {
                provision = buildStreamingProvision(request);
                installProvision(provision);
                if (!endpoint.equals(appliedProvisionEndpoint)) {
                    // Another driver or device: say nothing about underruns until it answers (ruling E116).
                    xrunJournal.forgetUnderrunReporting();
                }
                appliedProvisionEndpoint = endpoint;
            }

            // Device hot-plug watch follows the requested (first) rung —
            // the backend the user chose is the one whose device events
            // matter. Binding it HERE, before any open, is what lets the
            // configured endpoint's hot-plug be noticed at all while the
            // transport is stopped; the alternative is a controller deaf to
            // its own device until the first Play. Any open that follows
            // re-points the watch itself via the engine's stream-open seam
            // (story 316 review), including a bare Play straight from
            // TransportController.
            //
            // WATCHING is explicitly not a claim that the device is ACTIVE:
            // no stream is open here, so a removal now no longer forces
            // DEVICE_LOST — onDeviceRemoved() gates on
            // AudioEngine.isStreamOpen(), the only authority for that fact.
            bindBackendDeviceEvents(
                    provision.firstRung().backend(), provision.firstRung().device());

            if (wasOpen) {
                // Story 316 review — the restart is guarded because it can now
                // genuinely fail: Java Sound stopped degrading to a silent
                // no-output stream, so an exhausted fallback ladder propagates
                // (openLadder rethrows the FIRST rung's failure), and
                // requireQuiescedPump() throws when a previous render pump has
                // not exited. Deliberately NOT rethrown: the configuration
                // itself WAS applied (format, worker pool, provision, device
                // watch) — only the restart failed, so the user keeps the new
                // settings and simply re-arms transport. Mirrors
                // runFormatChangeReopen(): notify, then always end up in
                // STOPPED so the user can re-arm transport even after a
                // failed reopen.
                try {
                    audioEngine.startAudioOutput();
                    // No re-point needed here any more (story 316 review):
                    // startAudioOutput() fired the engine's stream-open seam
                    // synchronously, and this controller's listener already
                    // rebound the whole device-event subscription — not just
                    // the watched DeviceId, which is all the line that used
                    // to sit here ever did — to the rung that actually WON. That
                    // rebind now happens for EVERY open, including a bare
                    // Play issued straight from TransportController, which
                    // never reaches this method at all.
                    //
                    // Story 316 review — restore the PAUSED lifecycle state
                    // the reconfigure destroyed. startAudioOutput() always
                    // comes back RUNNING, so without this a stream the user
                    // had paused resumes rendering behind a paused
                    // transport. It runs BEFORE the terminal
                    // setEngineState(...) below so that observers gating on
                    // that state already see the restored pause (side
                    // effects precede the terminal state).
                    //
                    // The reported EngineState deliberately does NOT change:
                    // a transport pause never moved it off RUNNING in the
                    // first place, so RUNNING plus a re-paused stream is
                    // exactly the pre-reconfigure pair. STOPPED means
                    // "intentionally closed", which a PAUSED stream is not —
                    // onDeviceArrived's STOPPED is a different convention,
                    // for a device that just came back and needs manual
                    // re-arming.
                    if (wasPaused) {
                        try {
                            audioEngine.pauseAudioOutput();
                        } catch (RuntimeException pauseFailure) {
                            // Falls through on purpose: a failed re-pause
                            // leaves the stream genuinely open and
                            // rendering, which is exactly what the RUNNING
                            // state below then honestly reports.
                            LOG.log(Level.WARNING,
                                    "Audio output could not be re-paused after reconfigure;"
                                            + " the stream is open and rendering",
                                    pauseFailure);
                        }
                    }
                    setEngineState(EngineState.RUNNING);
                } catch (RuntimeException openFailure) {
                    LOG.log(Level.SEVERE,
                            "Audio output could not be restarted after reconfigure",
                            openFailure);
                    setEngineState(EngineState.STOPPED);
                    notifyWithAudioSettingsQuietly(NotificationLevel.ERROR, "Audio output could not be started: "
                            + openFailure.getMessage());
                }
            } else {
                audioEngine.start();
                setEngineState(EngineState.STOPPED);
            }
        } catch (RuntimeException e) {
            // Story 316 review: anything else escaping this method used to
            // strand the flow — neither the terminal state nor the
            // post-reconfigure callback ran, so the settings dialog stayed
            // disabled forever. Land in STOPPED, tell the user, then rethrow
            // so callers still see the failure.
            setEngineState(EngineState.STOPPED);
            LOG.log(Level.SEVERE, "Audio configuration could not be applied", e);
            notifyWithAudioSettingsQuietly(NotificationLevel.ERROR, "Audio configuration could not be applied: "
                    + e.getMessage());
            throw e;
        } finally {
            // In the finally block so the dialog re-enables on EVERY path,
            // including the rethrown failure above.
            runPostReconfigureCallback();
        }
    }

    /**
     * Ends, for each {@link #applyConfiguration(Request)} call that
     * {@link #beginConfigurationChange()} lets through, whoever makes it (the
     * start-up apply of the saved settings, a Settings apply, the rollback
     * after a failed one, a Restart Audio Engine), a reopen's wait for a
     * driver's control panel and any request still in its 250&nbsp;ms window,
     * whether or not a reopen waits: the person's settings stand, and nothing
     * reopens for the driver's request (rulings E288 and E304).
     * Caller holds the monitor.
     *
     * @return the reopen that waited, or {@code null}
     */
    private ResetReopen endTheWaitForTheSettings() {
        ResetReopen awaiting = reopenAwaitingPanel;
        AudioDeviceEvent.FormatChangeRequested inItsWindow = latestFormatChange.getAndSet(null);
        if (awaiting != null) {
            reopenAwaitingPanel = null;
            LOG.info("Audio settings applied while the reopen " + awaiting.watched()
                    + " asked for waited for the driver's control panel; the settings stand");
        } else if (inItsWindow != null) {
            LOG.info("Audio settings applied while a format change " + inItsWindow.device()
                    + " asked for was in its window; the settings stand");
        }
        return awaiting;
    }

    @Override
    public synchronized void playTestTone(String outputDeviceName) {
        tonePlayer.play(outputDeviceName == null ? "" : outputDeviceName);
    }

    @Override
    public synchronized void applyMixPrecision(MixPrecision precision) {
        Objects.requireNonNull(precision, "precision must not be null");
        Mixer mixer = audioEngine.getMixer();
        if (mixer != null) {
            mixer.setMixPrecision(precision);
            LOG.info("Mix precision set to " + precision);
        }
    }

    @Override
    public synchronized void applySrcQuality(
            com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier tier) {
        Objects.requireNonNull(tier, "tier must not be null");
        var previous = audioEngine.getSrcQualityTier();
        audioEngine.setSrcQualityTier(tier);
        // Invalidate cached conversions when the tier changes — they
        // were rendered with the previous filter kernel and would
        // otherwise leak across a quality change.
        if (previous != tier) {
            audioEngine.getSampleRateConversionCache().invalidateAll();
        }
        LOG.info("SRC quality set to " + tier);
    }

    /**
     * One publisher for the controller's life (story 338):
     * every detector this controller builds offers into it, so a subscription
     * survives a reconfigure, a restart and a driver format change. Its
     * events are offered off the audio thread by the engine-health monitor
     * and at each detector swap; it completes at {@link #shutdown()}.
     */
    @Override
    public Flow.Publisher<XrunEvent> xrunEvents() {
        return xrunPublisher;
    }

    /**
     * One publisher for the controller's life (story 338): it
     * re-emits the clock-lock events of the backend the device-event watch is
     * bound to — the open stream's once one opens — and follows that watch
     * whenever it is re-bound. Completes at {@link #shutdown()}.
     */
    @Override
    public Flow.Publisher<ClockLockEvent> clockLockEvents() {
        return clockLockPublisher;
    }

    @Override
    public Flow.Publisher<AudioDeviceEvent> deviceEvents() {
        return deviceEventPublisher;
    }

    @Override
    public EngineState engineState() {
        return engineState;
    }

    @Override
    public Flow.Publisher<EngineStateChange> engineStateEvents() {
        return engineStatePublisher;
    }

    @Override
    public com.benesquivelmusic.daw.sdk.audio.RoundTripLatency reportedLatency() {
        com.benesquivelmusic.daw.sdk.audio.RoundTripLatency driver = driverReportedLatency();
        Integer override = activeDeviceOverride();
        if (override == null) {
            return driver;
        }
        // Fold override into a single-component RoundTripLatency so the
        // total equals the calibrated value while keeping the record
        // shape recording pipelines already understand.
        return new com.benesquivelmusic.daw.sdk.audio.RoundTripLatency(override, 0, 0);
    }

    @Override
    public com.benesquivelmusic.daw.sdk.audio.RoundTripLatency driverReportedLatency() {
        // Open-aware (story 316): the OPEN stream's backend when one is
        // open, else the provision's requested rung. Backends without a
        // native latency query — ASIO until its query story lands — report
        // RoundTripLatency.UNKNOWN honestly instead of a number from a
        // stream that is not actually playing.
        AudioBackend backend = audioEngine.getBackend();
        if (backend == null) {
            return com.benesquivelmusic.daw.sdk.audio.RoundTripLatency.UNKNOWN;
        }
        return backend.reportedLatency();
    }

    @Override
    public Optional<Integer> latencyOverrideFrames() {
        return Optional.ofNullable(activeDeviceOverride());
    }

    @Override
    public Optional<LatencyCalibration> recordingLatencyCalibration() {
        DeviceId device = watchedDevice.get();
        if (device == null) return Optional.empty();
        Integer frames = latencyOverridesByDeviceKey.get(
                com.benesquivelmusic.daw.sdk.audio.AudioSettingsStore.Settings.deviceKey(device));
        return frames == null ? Optional.empty()
                : Optional.of(new LatencyCalibration(device,
                        new com.benesquivelmusic.daw.sdk.audio.RoundTripLatency(frames, 0, 0)));
    }

    @Override
    public void setLatencyOverrideFrames(Optional<Integer> frames) {
        Objects.requireNonNull(frames, "frames must not be null");
        if (frames.isPresent() && frames.get() < 0) {
            throw new IllegalArgumentException(
                    "override frames must be >= 0: " + frames.get());
        }
        DeviceId device = watchedDevice.get();
        if (device == null) {
            // Nothing watched yet — no endpoint to key the override by;
            // ignore silently.
            return;
        }
        String key = com.benesquivelmusic.daw.sdk.audio.AudioSettingsStore
                .Settings.deviceKey(device);
        if (frames.isPresent()) {
            latencyOverridesByDeviceKey.put(key, frames.get());
        } else {
            latencyOverridesByDeviceKey.remove(key);
        }
        // The recording pipeline is owned by the transport controller and
        // queries reportedLatency() at recording-start, so the next
        // recording will pick up the new value automatically. No live
        // mutation is required from this controller.
    }

    /**
     * Returns the calibration override for the {@link #watchedDevice}, or
     * {@code null} if no override is set for that endpoint.
     *
     * <p>Keyed by the WATCHED endpoint on purpose, not by an open stream's
     * device: latency calibration is something the user performs and accepts
     * while the transport is STOPPED (story 217's
     * {@code LatencyCalibrationDialog}), and the value is consumed later, at
     * recording start, through {@link #reportedLatency()}. Keying it on a
     * fact that is only true while a stream is open would make every
     * calibration made from a stopped transport unaddressable.</p>
     */
    private Integer activeDeviceOverride() {
        DeviceId device = watchedDevice.get();
        if (device == null) {
            return null;
        }
        String key = com.benesquivelmusic.daw.sdk.audio.AudioSettingsStore
                .Settings.deviceKey(device);
        return latencyOverridesByDeviceKey.get(key);
    }

    /**
     * Subscribes to {@code backend.deviceEvents()} and records
     * {@code watchedDevice} as the endpoint those events are matched
     * against, so the controller can transition to
     * {@link EngineState#DEVICE_LOST} when the device of an OPEN stream
     * disappears, persist the in-flight recording take, notify the user, and
     * automatically reopen the stream when the matching device returns.
     *
     * <p>Binding is a WATCH, not a claim that {@code watchedDevice} is
     * active: this runs pre-open from {@link #applyConfiguration(Request)}
     * while the engine is stopped, so {@link #onDeviceRemoved(DeviceId)}
     * additionally consults {@link AudioEngine#isStreamOpen()} before
     * declaring the device lost (story 316 review).</p>
     *
     * <p>Calling this method again replaces any previously bound
     * backend; the previous subscription is cancelled.</p>
     */
    @Override
    public synchronized void bindBackendDeviceEvents(
            AudioBackend backend, DeviceId watchedDevice) {
        Objects.requireNonNull(backend, "backend must not be null");
        Objects.requireNonNull(watchedDevice, "watchedDevice must not be null");
        bindBackendDeviceEvents(backend, watchedDevice, backend.deviceEvents());
    }

    synchronized void bindBackendDeviceEvents(
            AudioBackend backend,
            DeviceId watchedDevice,
            Flow.Publisher<AudioDeviceEvent> events) {
        Objects.requireNonNull(backend, "backend must not be null");
        Objects.requireNonNull(watchedDevice, "watchedDevice must not be null");
        Objects.requireNonNull(events, "events must not be null");
        DeviceEventSubscriber next = new DeviceEventSubscriber();
        DeviceEventSubscriber previous = deviceEventSubscriber.getAndSet(next);
        if (previous != null) {
            previous.close();
        }
        boundBackend.set(backend);
        this.watchedDevice.set(watchedDevice);
        if (controllerClosed.get()) {
            clearBoundBackendDeviceEvents();
            return;
        }
        events.subscribe(next);
        bindClockLockEvents(backend);
    }

    /**
     * Re-binds {@link #clockLockPublisher}'s source to {@code backend}'s
     * clock-lock events. The last step of every
     * bind, and guarded: a backend whose publisher throws must not keep the
     * stream-open seam from ending a DEVICE_LOST. Caller holds the monitor.
     */
    private void bindClockLockEvents(AudioBackend backend) {
        ClockLockSubscriber next = new ClockLockSubscriber();
        ClockLockSubscriber previous = clockLockSubscriber.getAndSet(next);
        if (previous != null) {
            previous.close();
        }
        try {
            backend.clockLockEvents().subscribe(next);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "The clock-lock events of " + backend.name() + " could not be followed", e);
        }
    }

    /**
     * The engine's stream-open seam ({@link AudioEngine.StreamOpenListener}):
     * every completed open re-binds the device-event watch to the rung that
     * won ({@link #bindBackendDeviceEvents(AudioBackend, DeviceId)}), and —
     * story 327 — ends {@link EngineState#DEVICE_LOST}: a stream is open
     * again, so the loss is over whichever device carries it. Without this
     * the state stuck at DEVICE_LOST across every open this controller did
     * not drive (a bare Play or Record straight from the transport), so a
     * second loss on the new stream deduplicated in {@link #setEngineState}
     * and was never published — no rescue of the second take — and
     * {@link #onDeviceArrived}'s DEVICE_LOST gate stayed open over a watch
     * re-pointed to another device. The state becomes STOPPED, the
     * convention for an open this controller did not drive (a bare Play
     * never reports RUNNING either). The bind precedes the publication, so
     * the {@link EngineStateChange} carries the device the stream is bound
     * to. {@link #onDeviceArrived}'s own reopen fires this seam
     * re-entrantly inside its {@code startAudioOutput()}, with
     * {@link #returnReopenInProgress} set: the watch is bound here as for
     * any open, but the STOPPED is NOT published from here — it would reach
     * observers while the stream is still RUNNING, before the pause that
     * parks it (story 327 fix round, PR #982 CI) — and is published by
     * {@code onDeviceArrived} after the park. Runs on the thread that
     * completed the open, outside the engine's lifecycle lock. Story 338:
     * the bind also moves the clock-lock watch, and the
     * {@linkplain #setStreamOpenedCallback stream-opened callback} runs right
     * after it, on every open.
     */
    private synchronized void onStreamOpened(AudioBackend backend, DeviceId device) {
        bindBackendDeviceEvents(backend, device);
        Runnable opened = streamOpenedCallback;
        if (opened != null) {
            try {
                opened.run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "The stream-opened callback failed", e);
            }
        }
        if (engineState != EngineState.DEVICE_LOST) {
            return;
        }
        if (returnReopenInProgress) {
            LOG.info("The lost device's return reopened on " + device
                    + "; STOPPED is published once the stream is parked");
            return;
        }
        LOG.info("A stream opened on " + device + " while the engine was DEVICE_LOST; the loss is over");
        setEngineState(EngineState.STOPPED);
    }

    private void clearBoundBackendDeviceEvents() {
        DeviceEventSubscriber previous = deviceEventSubscriber.getAndSet(null);
        if (previous != null) {
            previous.close();
        }
        ClockLockSubscriber previousClock = clockLockSubscriber.getAndSet(null);
        if (previousClock != null) {
            previousClock.close();
        }
        boundBackend.set(null);
        watchedDevice.set(null);
    }

    /**
     * Routes a sample-rate change to the SDK backend identified by
     * {@code backendName} (story 220). Resolves the backend through
     * the {@link AudioBackendSelector} — the same lookup used by
     * {@link #listDevices(String)} — so the call reaches the
     * {@link com.benesquivelmusic.daw.sdk.audio.AsioBackend}'s
     * {@code ASIOSetSampleRate} bridge. Backends that do not support
     * sample-rate selection (legacy {@code "PortAudio"} /
     * {@code "Java Sound"}, or any backend whose default
     * {@link AudioBackend#setSampleRate(DeviceId, double)} throws
     * {@link UnsupportedOperationException}) are treated as a no-op so
     * the dialog flow still falls through to the model-only update.
     *
     * <p>{@link com.benesquivelmusic.daw.sdk.audio.AudioBackendException}
     * is rethrown so the dialog can suppress the model update and
     * surface a notification, matching the issue's contract.</p>
     */
    @Override
    public synchronized void setSampleRate(
            String backendName, String outputDeviceName, double rate) {
        if (backendName == null || backendName.isBlank() || BACKEND_NONE.equals(backendName)) {
            return;
        }
        // Skip the legacy backend names — those backends negotiate the
        // rate at stream open and have no separate setter; the dialog's
        // reconfigure step will reopen them.
        if ("PortAudio".equals(backendName) || "Java Sound".equals(backendName)) {
            return;
        }
        try (AudioBackend sdk = createSdkBackendByName(backendName)) {
            if (sdk == null) {
                return;
            }
            // Story 316 review: route through deviceId() like every sibling
            // method. A blank outputDeviceName means "the backend's default
            // device" — not an error — and hand-rolling
            // new DeviceId(backendName, "") tripped DeviceId's compact
            // constructor ("name must not be blank"), whose
            // IllegalArgumentException is not caught below and aborted the
            // whole sample-rate flow. deviceId() also normalizes the
            // "WASAPI (Exclusive)" display name to the backend's real name.
            DeviceId deviceId = deviceId(backendName, outputDeviceName);
            sdk.setSampleRate(deviceId, rate);
        } catch (UnsupportedOperationException ignored) {
            // Backend does not support live sample-rate selection;
            // fall through and let the dialog persist the new rate.
        }
    }

    /**
     * Returns the device this controller is currently watching, or empty when
     * none is bound. It does NOT imply a stream is open on that device — the
     * watch is bound pre-open and never cleared on close, so this still names
     * the last watched endpoint after an ordinary Stop. Ask
     * {@link AudioEngine#isStreamOpen()} for the open fact; use this answer
     * for "which endpoint do I query channels / capabilities on", which must
     * keep working while the transport is stopped.
     */
    Optional<DeviceId> getWatchedDevice() {
        return Optional.ofNullable(watchedDevice.get());
    }

    /**
     * Records {@code newState} and publishes it as an
     * {@link EngineStateChange} with the device watched at this instant,
     * unless it is the state already held. {@code synchronized} (story 327
     * fix round): every caller but {@link #failFormatChangeReopen} already
     * holds the monitor, and that method runs on the format-change worker
     * against handlers on the device-event thread, so without the
     * monitor its read-compare-write of {@link #engineState} could
     * interleave with theirs. Reentrant for the callers that hold it; see
     * the lock-order note on {@link #controlPanelLock} for why the
     * publisher's lock under the monitor adds no edge.
     *
     * <p>The device is read from {@link #watchedDevice} HERE, under the
     * monitor and in program order after any rebind the same transition
     * did ({@link #onStreamOpened} binds before it publishes), and travels
     * with the state (PR #982 review): a subscriber that looked the watch
     * up at delivery could name, for a queued DEVICE_LOST, the device a
     * fast reopen had rebound the watch to meanwhile.</p>
     */
    private synchronized void setEngineState(EngineState newState) {
        setEngineState(newState, EngineStateChange.defaultCause(newState));
    }

    /**
     * {@link #setEngineState(EngineState)} with the loss cause the published
     * change carries (story 338, ruling E5).
     */
    private synchronized void setEngineState(EngineState newState, EngineStateChange.LossCause cause) {
        EngineState previous = this.engineState;
        if (previous == newState) {
            return;
        }
        this.engineState = newState;
        EngineStateChange change = new EngineStateChange(newState, Optional.ofNullable(watchedDevice.get()), cause);
        // Use offer() instead of submit() to avoid blocking under
        // backpressure — a slow UI subscriber must not stall the
        // device-event thread.
        if (!engineStatePublisher.isClosed()) {
            engineStatePublisher.offer(change, (subscriber, dropped) -> false);
        }
        LOG.info("Engine state " + previous + " -> " + newState
                + change.device().map(device -> " (watching " + device + ")").orElse(""));
    }

    /**
     * Handles a hot-unplug. Declares {@link EngineState#DEVICE_LOST} only for
     * the device of an OPEN stream: BOTH the endpoint identity
     * ({@link #watchedDevice}) and {@link AudioEngine#isStreamOpen()} must
     * hold. A stream a driver's reset stopped counts as open while its
     * reopen waits for a driver's control panel ({@link #isAStreamAwaitingItsReopen()},
     * ruling E278): that reopen will restore it, so a removal of its device
     * is the loss of an open stream, and the loss ends the wait.
     *
     * <p>Story 316 review — the open check is not redundant with the identity
     * check. The watch is bound pre-open by
     * {@link #applyConfiguration(Request)} and no seam clears it on close, so
     * the watched endpoint is also the merely-configured device while the
     * transport is stopped and the last-used device after an ordinary Stop.
     * Without this gate, unplugging an idle interface drove a stopped engine
     * into {@code DEVICE_LOST} and flushed an incomplete take that no stream
     * had recorded — and because {@link #onDeviceArrived(DeviceId)} is gated
     * on {@code DEVICE_LOST}, re-plugging it then OPENED a stream the user
     * never asked for.</p>
     *
     * <p>Story 327 (PR #982 review): for the device of an open stream, the
     * first step that acts on the engine — before
     * {@link AudioEngine#stopAudioOutput()} closes the stream — is
     * {@link AudioEngine#haltRecordingCapture()}: the engine's
     * capture-halt generation is advanced (an atomic update: the
     * device-loss fence of a capture start still under way), then each
     * installed recording callback closes its ring's producer gate and both
     * callback slots are emptied (volatile stores), all lock-free, on this
     * thread. This
     * is the one place the device-event thread touches capture state
     * (Recording Reliability book §6.1): the engine's {@code stop()} leaves
     * the recording callback installed, the pipeline's own stop — which
     * seals the take — runs on the FX thread when the DEVICE_LOST published
     * below is delivered, and a reopen can only follow a closed stream, so
     * halting here is what keeps a stream reopened before that FX turn —
     * {@link #onDeviceArrived(DeviceId)}'s reopen of the returned device,
     * or an open this controller did not drive — from publishing into the
     * take being rescued. The pipeline's stop then repeats the gate close
     * and the callback removal harmlessly; the seal, the transport stop,
     * the flags and every UI transition stay on FX.</p>
     */
    private synchronized void onDeviceRemoved(DeviceId removed) {
        if (!audioEngine.isStreamOpen() && !isAStreamAwaitingItsReopen()) {
            // Routine hot-unplug of an endpoint we merely watch — no stream
            // is holding it, so nothing was interrupted and there is nothing
            // to recover. FINE, not WARNING: this is the ordinary case for a
            // user unplugging an idle interface.
            LOG.log(Level.FINE,
                    () -> "Audio device removed while no stream is open: " + removed);
            return;
        }
        DeviceId watched = watchedDevice.get();
        if (watched == null || !sameDevice(watched, removed)) {
            // Some other device went away — nothing to do.
            return;
        }
        LOG.warning("Active audio device removed: " + removed);
        declareDeviceLost(EngineStateChange.LossCause.REMOVED,
                () -> notifyWithAudioSettingsQuietly(NotificationLevel.ERROR,
                        "Audio device disconnected — playback stopped"));
    }

    /**
     * The steps every device loss takes, in this order, on the calling
     * thread, which holds the monitor (story 338, rulings E4 and E6): the
     * render-drive epoch is read for the health drain
     * ({@link #lostDriveEpoch()}), capture is halted, output and then the
     * engine are stopped, {@link EngineState#DEVICE_LOST} is published with
     * {@code cause}, and the notice is shown. Shared by the host's removal
     * ({@link #onDeviceRemoved}, on the device-event thread), the heartbeat
     * watchdog's stall verdict ({@link #onHeartbeatStalled}, on the
     * engine-health monitor's thread) and a reopen the driver asked for that
     * could not reopen the stream that was open
     * ({@code reopenAtTheRequestedFormat}, on the format-change worker, ruling
     * E113). A reopen a driver asked for that waits for a driver's control
     * panel is ended first (ruling E278). For a removal or a stall these steps close the lost stream, so
     * the epoch is read and capture is halted before the close; for the
     * failed reopen, the reset's own step 1
     * ({@link #stopAndConfirmPumpQuiesced()}) had already closed the stream,
     * so both come after that close, and the loss's own
     * {@link AudioEngine#stopAudioOutput()} closes only what the engine still
     * holds by then: a handle whose close failed or was deferred
     * ({@code RELEASE_PENDING}), whose close it retries, or defers again
     * while the driver's control panel is open; or a stream another caller
     * opened since (a Play opens without this controller's monitor).
     * {@link #isDeviceLost()} is true from the first step, so a surface never
     * reads the closing stream as a Stop.
     *
     * @param cause  how the device was lost
     * @param notice shows the loss's notice; runs last
     */
    private void declareDeviceLost(EngineStateChange.LossCause cause, Runnable notice) {
        deviceLossBeingDeclared = true;
        // Nothing reopens for a driver's request once a panel it waited for closes (ruling E278).
        reopenAwaitingPanel = null;
        try {
            closeTheLostStream(cause);
        } finally {
            deviceLossBeingDeclared = false;
        }
        notice.run();
    }

    /** {@link #declareDeviceLost}'s steps up to the publication of DEVICE_LOST. */
    private void closeTheLostStream(EngineStateChange.LossCause cause) {
        lostDriveEpoch = audioEngine.audioHealth().renderDriveEpoch();
        lostCause = cause;
        captureActiveAtLoss = audioEngine.isRecordingCaptureActive();
        // Story 327 (PR #982 review): end capture into the take FIRST, on
        // this thread, before DEVICE_LOST is published. For a removal or a
        // stall that is also before the stream is closed below — a reopen
        // needs a closed stream, so this precedes every reopen: the lost
        // device's return, and an open this controller does not drive. For
        // a reset whose reopen failed, the reset had already closed the
        // stream (ruling E113). The engine's stop() leaves the recording
        // callback installed and the pipeline's own stop runs later, on the
        // FX thread; a pump started in between would have published the
        // reopened stream into the rescued take.
        // Lock-free: an atomic advance of the capture-halt generation (the
        // device-loss fence of a capture start still under way), then
        // volatile stores (each callback closes its ring's gate, then both
        // callback slots are emptied); while nothing records, only the
        // advance and the stores of the two empty slots.
        try {
            audioEngine.haltRecordingCapture();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to halt recording capture during disconnect", e);
        }
        // Halt the render thread cleanly. Best-effort; never let an
        // exception escape the thread that declares the loss and crash the
        // engine — the issue requires "no exceptions on the audio thread".
        try {
            audioEngine.stopAudioOutput();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to stop audio output during disconnect", e);
        }
        try {
            audioEngine.stop();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to stop engine during disconnect", e);
        }
        // Story 327: an in-flight take is not SEALED here — only its capture
        // was ended above. DEVICE_LOST reaches RecordCoordinator through
        // engineStateEvents() on the FX thread, and the coordinator seals
        // the take on disk through the pipeline's ordinary stop (Recording
        // Reliability book §2.9, §5.5); there is no second in-RAM copy of
        // the audio to flush. The notice is the playback case; when
        // a take was recording, the coordinator's rescue message says what
        // became of it.
        setEngineState(EngineState.DEVICE_LOST, cause);
    }

    /**
     * The heartbeat watchdog's stall verdict (story 338, rulings E4 and E6). It is
     * acted on only if, re-checked here under the monitor, nothing explains
     * the still heartbeat but the device: the controller is not shut down
     * and the monitor not stopped; no configuration change is in progress;
     * no driver control panel is open (a driver may stop calling back while
     * its dialog is up); no start-up allowance asked for at a panel's close
     * or a clock-source switch is still waiting for a watchdog tick to take
     * it up (ruling E228); no driver format change is pending (a driver may
     * stop streaming until it is reset); the render drive is alive and is
     * the drive the verdict was decided on; and its heartbeat still reads
     * the count that stood still. Otherwise the verdict is refused and the
     * watchdog measures afresh.
     *
     * <p>An accepted verdict is logged with the slug {@code audio.watchdog}
     * and takes the same steps as the host's removal
     * ({@link #declareDeviceLost}), with the stall's own notice (ruling E4),
     * whose action is Reconnect (ruling E6). With no device watched, the open
     * stream's device names the notice and the log line only.</p>
     *
     * @return whether the verdict was acted on
     */
    private synchronized boolean onHeartbeatStalled(EngineHeartbeatWatchdog.StreamStall stall) {
        if (controllerClosed.get() || engineHealthMonitorStopped || configurationInProgress.get()
                || controlPanelBackend != null || heartbeatWatchdog.isAllowanceRequestPending()
                || latestFormatChange.get() != null || isFormatChangeReopenScheduled()
                || !audioEngine.isRenderDriveAlive()
                || audioEngine.audioHealth().renderDriveEpoch() != stall.epoch()
                || !heartbeatStillReads(stall)) {
            LOG.fine(() -> "audio.watchdog: a stall verdict was refused on re-check: " + stall);
            return false;
        }
        Optional<DeviceId> device = Optional.ofNullable(watchedDevice.get()).or(audioEngine::openStreamDevice);
        String heartbeat = stall.kind() == EngineHeartbeatWatchdog.HeartbeatKind.DEVICE_PERIODS
                ? "device callback" : "render drive";
        LOG.warning("audio.watchdog: " + device.map(DeviceId::toString).orElse("the audio device")
                + " stopped responding: its " + heartbeat + " heartbeat stood still at " + stall.count()
                + " for " + TimeUnit.NANOSECONDS.toMillis(stall.silentNanos()) + " ms in render drive "
                + stall.epoch() + "; the device is declared lost");
        String message = DeviceNames.atSentenceStart(device.orElse(null))
                + " stopped responding — audio stopped. Check that it is connected and powered,"
                + " then choose Reconnect.";
        declareDeviceLost(EngineStateChange.LossCause.STALLED,
                () -> notifyWithReconnect(message));
        // One log entry for the stall, never its symptoms as xruns (ruling E19).
        xrunJournal.append(XrunJournal.Detail.DEVICE_STOPPED_RESPONDING,
                List.of(DeviceNames.shown(device).orElse("")), 1L);
        return true;
    }

    /**
     * Whether a driver format change's reopen is scheduled and has not run:
     * {@link #pendingFormatChange} keeps the last task after it ran, so a
     * non-null task alone does not mean a change is pending.
     */
    private boolean isFormatChangeReopenScheduled() {
        ScheduledFuture<?> pending = pendingFormatChange.get();
        return pending != null && !pending.isDone();
    }

    /**
     * The request a reopen waiting for a driver's control panel will answer,
     * or empty (ruling E278). One volatile read; for tests.
     */
    Optional<AudioDeviceEvent.FormatChangeRequested> formatChangeAwaitingTheControlPanel() {
        ResetReopen awaiting = reopenAwaitingPanel;
        return awaiting == null ? Optional.empty() : Optional.of(awaiting.request());
    }

    /** The driver's request still in its 250&nbsp;ms window, or empty. One atomic read; for tests. */
    Optional<AudioDeviceEvent.FormatChangeRequested> formatChangeInItsWindow() {
        return Optional.ofNullable(latestFormatChange.get());
    }

    /**
     * Whether a stream a driver's reset stopped waits for its reopen until a
     * driver's control panel closes (ruling E278): it counts as open for a
     * removal of its device and for Restart Audio Engine (ruling E288). One
     * volatile read; any thread.
     */
    boolean isAStreamAwaitingItsReopen() {
        ResetReopen awaiting = reopenAwaitingPanel;
        return awaiting != null && awaiting.wasOpen();
    }

    /** Whether the stalled heartbeat still reads the count that stood still, of the same kind. */
    private boolean heartbeatStillReads(EngineHeartbeatWatchdog.StreamStall stall) {
        if (stall.kind() == EngineHeartbeatWatchdog.HeartbeatKind.DEVICE_PERIODS) {
            OptionalLong periods = audioEngine.audioHealth().deviceCallbackPeriods();
            return periods.isPresent() && periods.getAsLong() == stall.count();
        }
        return audioEngine.audioHealth().deviceCallbackPeriods().isEmpty()
                && audioEngine.audioHealth().renderDriveBeats() == stall.count();
    }

    /**
     * Shows {@code message} as an error with the Reconnect action: every
     * notice that offers it leaves the person with no audio. The action reads
     * on the FX thread whether the loss rescued a take and reconnects off it.
     */
    private void notifyWithReconnect(String message) {
        try {
            notifications.notify(NotificationLevel.ERROR, message, RECONNECT_ACTION,
                    () -> reconnectLostDevice(takeRescuedQuery.getAsBoolean()));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "NotificationManager rejected message", e);
        }
    }

    /**
     * Reopens the stream when the lost device comes back, whatever the cause
     * of its loss ({@link #declareDeviceLost}).
     *
     * <p>Story 316 review — this matches on {@link #watchedDevice} and
     * deliberately NOT on a fact cleared when the stream closes. The review
     * that added the open-gate above also proposed clearing an active-device
     * field (and its subscription) at close; that is unimplementable here in
     * the direction that matters, because {@code onDeviceRemoved} closes the
     * stream on its way into {@code DEVICE_LOST}. A close-cleared fact would
     * therefore be gone at exactly the moment this handler needs it, and the
     * auto-reopen could never fire. The SUBSCRIPTION and the watched identity
     * must outlive the close by design — what was removed instead is the
     * STORED "active" claim: whether a stream is open is now derived from
     * {@link AudioEngine#isStreamOpen()}, the authority, rather than
     * mirrored into a field nothing clears. The subscription outlives the
     * close only because {@code AudioBackendSupport.close()} completes just
     * the stream's input publisher (story 327); the device-event publisher
     * lives with the backend — before that change the close completed it,
     * and the subscriber's {@code onComplete} closed the subscription.</p>
     *
     * <p>Story 327: the DEVICE_LOST gate below also closes when any other
     * stream opens ({@link #onStreamOpened}), so the remediation never names
     * a watch re-pointed to another device. The reopen here
     * ({@link #reopenLostStream}) opens and parks the stream in one section
     * of the engine's lifecycle lock and fires that seam re-entrantly after
     * it; under {@link #returnReopenInProgress} the seam only binds the
     * watch, and the return's STOPPED is published here, after the park.
     * Observers gating on that STOPPED — the record coordinator's return, a
     * Play on the FX thread — find the stream open-but-parked, barring a
     * pause the engine deferred (a render pump that did not join in time:
     * logged SEVERE, the stream left RUNNING, the STOPPED still published
     * because a stream is open). A stream another caller opened, whose
     * announcement is still waiting on this monitor, is left as it is: that
     * announcement ends the loss. Invariant on every exit:
     * {@code EngineState.DEVICE_LOST} ends whenever a stream is open, so the
     * catch path publishes STOPPED iff {@link AudioEngine#isStreamOpen()}
     * says one is — an invariant guard, not a path the current engine
     * reaches (see the catch).</p>
     *
     * <p>Another device's arrival repeats the lost device's state in the
     * words of its cause (ruling E126); a failed reopen of the lost device's
     * return says so with one of E112's reasons and offers Reconnect, and the
     * engine's own message goes to the log only (ruling E129). A return that
     * reopens on the lost device says that the device reconnected and that
     * Play continues; one whose reopen landed on another device says which
     * device the audio is on and offers the audio settings (ruling R16a).
     * When the loss rescued a take it says nothing, and the record
     * coordinator tells the person that Record continues the take.</p>
     */
    private synchronized void onDeviceArrived(DeviceId arrived) {
        if (engineState != EngineState.DEVICE_LOST) {
            return;
        }
        DeviceId watched = watchedDevice.get();
        if (watched == null || !sameDevice(watched, arrived)) {
            // Story 327 (book §5.2 "Device returned", guard failure): the
            // remediation repeats once per arrival that is not the lost
            // device, so a user who plugged in the wrong interface is told
            // which one is still missing. Nothing is reopened.
            LOG.info("Audio device arrived while " + watched + " is lost, but it is not that device: " + arrived);
            notifyWithAudioSettingsQuietly(NotificationLevel.WARNING,
                    anotherDeviceArrivedMessage(watched, lostCause, arrived));
            return;
        }
        LOG.info("Lost audio device returned: " + arrived);
        // Read before the reopen: the reopen's STOPPED is what moves a rescued take's record state on.
        boolean takeRescued = takeRescuedAtTheReturn();
        Reopen reopen = reopenLostStream(null, null,
                e -> notifyWithReconnect(returnNotReopenedMessage(watched, reconnectFailureReason(e))));
        if (!reopen.reopened() || takeRescued) {
            // A rescued take's return is the record coordinator's to announce: Record, not Play, continues it.
            return;
        }
        // The ladder accepts any rung here: the lost device's own open can fail and a fallback rung open instead.
        Optional<DeviceId> current = audioEngine.openStreamDevice();
        if (current.isPresent() && !sameDevice(watched, current.get())) {
            notifyWithAudioSettingsQuietly(NotificationLevel.WARNING,
                    returnReopenedOnAnotherDeviceMessage(current.get(), watched));
            return;
        }
        notifyQuietly(NotificationLevel.SUCCESS,
                DeviceNames.atSentenceStart(watched) + " reconnected. Press Play to continue.");
    }

    /**
     * The notice of the lost device's return whose reopen landed on another
     * device (ruling R16a): the lost device's own open failed and a fallback
     * rung opened. A device with no name to show is "another audio device"
     * when it carries the audio and "the lost device" when it is the lost one.
     */
    static String returnReopenedOnAnotherDeviceMessage(DeviceId current, DeviceId lost) {
        return "Audio is now on " + DeviceNames.shown(current).orElse("another audio device") + "; "
                + DeviceNames.shown(lost).orElse("the lost device")
                + " could not be reopened. Press Play to continue, or choose the device in Audio Settings.";
    }

    /**
     * Whether the loss rescued a take, read at the lost device's return. A
     * query that throws is logged and read as yes: the reopen still runs, and
     * no return notice can contradict the record coordinator's.
     */
    private boolean takeRescuedAtTheReturn() {
        try {
            return takeRescuedQuery.getAsBoolean();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Whether the loss rescued a take could not be read at the device's return", e);
            return true;
        }
    }

    /**
     * The notice of another device's arrival while {@code lost} is lost
     * (ruling E126): what became of the lost device, in the words of its
     * cause — {@code NONE} reads as removed — then the arrived device.
     */
    static String anotherDeviceArrivedMessage(DeviceId lost, EngineStateChange.LossCause cause, DeviceId arrived) {
        String state = switch (cause) {
            case STALLED -> " stopped responding and has not been reopened";
            case REOPEN_AFTER_RESET_FAILED -> " asked to be reset and has not been reopened";
            case REMOVED, NONE -> " is still disconnected";
        };
        return DeviceNames.atSentenceStart(lost) + state + " — " + DeviceNames.shown(arrived).orElse("another audio device")
                + " arrived, but it is not the lost device; playback stays stopped";
    }

    /** The notice of the lost device's return whose reopen failed (ruling E129), with one of E112's reasons. */
    static String returnNotReopenedMessage(DeviceId device, String reason) {
        return DeviceNames.atSentenceStart(device) + " was reconnected but could not be reopened: " + reason
                + ". Choose Reconnect, or choose another device in Audio Settings.";
    }

    /**
     * What {@link #reopenLostStream} did: reopened and parked a stream,
     * failed with {@code failure} (the lost stream that would not close again
     * among them), opened another device than the one required and closed it
     * again, or found a stream another caller opened — a Play whose open was
     * in flight or had completed — so the stream that is open now is not this
     * reopen's.
     */
    private record Reopen(RuntimeException failure, boolean anotherDevice, boolean openedByAnother) {
        static final Reopen REOPENED = new Reopen(null, false, false);
        static final Reopen ANOTHER_DEVICE = new Reopen(null, true, false);
        static final Reopen OPENED_BY_ANOTHER = new Reopen(null, false, true);

        Reopen(RuntimeException failure) {
            this(failure, false, false);
        }

        boolean reopened() {
            return failure == null && !anotherDevice && !openedByAnother;
        }
    }

    /**
     * The lost device's reopen, shared by its return ({@link #onDeviceArrived})
     * and the person's Reconnect ({@link #reconnectLostDevice}); the caller
     * holds the monitor and has checked that the state is DEVICE_LOST. It
     * publishes {@link EngineState#STOPPED} once the reopened stream is
     * parked, and sends no notice: the callers word their outcomes.
     *
     * @param onlyDevice  when not {@code null}, the stream must open on this
     *                    device: an open the provision ladder lands on
     *                    another rung is closed again, the watch is restored
     *                    to {@code onlyBackend} and {@code onlyDevice}, and the
     *                    state stays DEVICE_LOST (ruling E57)
     * @param onlyBackend the backend the lost device's watch was bound to
     * @param onFailure   told of a failed open before the invariant guard
     *                    below publishes anything
     */
    private Reopen reopenLostStream(DeviceId onlyDevice, AudioBackend onlyBackend,
                                    Consumer<RuntimeException> onFailure) {
        // Story 316 — reopen through the ENGINE's one open/close seam, never
        // by calling backend.open(...) directly: the engine walks the
        // provision ladder (honouring the configured DeviceId) and parks the
        // stream open-but-not-rendering, which is the historical post-arrival
        // state — device proven usable, user re-arms transport manually. A
        // later Play resumes on the same open stream. With no provision
        // installed there is nothing to reopen.
        //
        // The engine delivers the stream-open announcement on THIS thread
        // after its lifecycle lock is released, so onStreamOpened runs
        // re-entrantly here, under the monitor, after the park. With
        // returnReopenInProgress set it binds the watch and publishes
        // nothing; the STOPPED below is offered only after the park — the
        // state observers gate on (the record coordinator's return reads
        // isStreamOpen(); a Play reads isStreamOpen() && !isStreamPaused()).
        lostDeviceReopenUnderWay = true;
        try {
            if (audioEngine.isStreamOpen()) {
                Optional<Reopen> ended = closeTheLostStreamAgain(onFailure);
                if (ended.isPresent()) {
                    return ended.get();
                }
            }
            if (audioEngine.getStreamingProvision() != null && !audioEngine.isStreamOpen()) {
                Optional<Reopen> notParked = openAndPark(onlyDevice, onlyBackend, onFailure);
                if (notParked.isPresent()) {
                    return notParked.get();
                }
            }
            // Resume in STOPPED state — the user re-arms transport manually,
            // so the recovered take can be reviewed first.
            setEngineState(EngineState.STOPPED);
            return Reopen.REOPENED;
        } finally {
            lostDeviceReopenUnderWay = false;
        }
    }

    /**
     * A stream is open when the lost device's reopen runs. When it is not the
     * lost stream — its render drive is newer than the lost one
     * ({@link #lostDriveEpoch()}), because every open and every resume starts
     * a new drive — another caller opened it and that open's announcement,
     * still waiting for the monitor, ends the loss: nothing is parked, closed
     * or published here. When it is the lost stream itself, whose close at
     * the loss was deferred, the close is retried; a stream that still does
     * not close is the previous stream that has not shut down (ruling E112),
     * and the state stays DEVICE_LOST.
     *
     * @return the outcome when the reopen ends here; empty when the lost
     *         stream is closed now and the reopen goes on
     */
    private Optional<Reopen> closeTheLostStreamAgain(Consumer<RuntimeException> onFailure) {
        if (audioEngine.audioHealth().renderDriveEpoch() != lostDriveEpoch) {
            LOG.info("A stream another caller opened is open; its own announcement ends the loss");
            return Optional.of(Reopen.OPENED_BY_ANOTHER);
        }
        LOG.warning("The lost stream is still open: its close at the loss was deferred; the close is retried");
        try {
            audioEngine.stopAudioOutput();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to close the lost stream again", e);
        }
        if (!audioEngine.isStreamOpen()) {
            return Optional.empty();
        }
        StreamOpenRefusedException stillOpen = new StreamOpenRefusedException(
                StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                "The lost stream's render pump has not exited, so the stream could not be closed and reopened");
        LOG.log(Level.WARNING, "Failed to reopen audio stream after reconnect", stillOpen);
        onFailure.accept(stillOpen);
        return Optional.of(new Reopen(stillOpen));
    }

    /**
     * The open, the check that it landed on {@code onlyDevice} and the park —
     * or, on another device, the close — as one section of the engine's
     * lifecycle lock ({@link AudioEngine#reopenAndPark(DeviceId)}): a Play
     * that waited behind it finds the stream parked, which it resumes, or
     * none, which it opens itself; it is never accepted over a stream this
     * reopen then parks or closes.
     *
     * @return the outcome when nothing was parked; empty when this call
     *         opened and parked the stream
     */
    private Optional<Reopen> openAndPark(DeviceId onlyDevice, AudioBackend onlyBackend,
                                         Consumer<RuntimeException> onFailure) {
        returnReopenInProgress = true;
        try {
            return switch (audioEngine.reopenAndPark(onlyDevice)) {
                case OPENED_BY_ANOTHER -> {
                    LOG.info("Another open won the stream before this reopen of the lost device; it is left as"
                            + " it is");
                    yield Optional.of(Reopen.OPENED_BY_ANOTHER);
                }
                case CLOSED_ON_ANOTHER_DEVICE -> {
                    restoreTheLostDevicesWatch(onlyDevice, onlyBackend);
                    yield Optional.of(Reopen.ANOTHER_DEVICE);
                }
                // A pause the pump did not join in time leaves the stream
                // RUNNING: open either way, so STOPPED is still owed.
                case PARKED -> Optional.empty();
            };
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to reopen audio stream after reconnect", e);
            onFailure.accept(e);
            if (audioEngine.isStreamOpen()) {
                // A stream is open although the reopen threw, so
                // DEVICE_LOST is over. This is the invariant guard, not a
                // path the current engine reaches: the open throws only from
                // inside it — the unwind of a failed pump START, before the
                // announcements, leaves no open stream — and its announcement
                // delivery lets no RuntimeException escape
                // (AudioEngine.notifyStreamOpened catches and logs the
                // listener's; PendingAnnouncements.deliver catches the clock
                // release's and the fallback events'), while the park logs a
                // deferred join and returns. Under the mark the seam does not
                // publish this STOPPED, so it is published here.
                setEngineState(EngineState.STOPPED);
            }
            // Otherwise no stream is open: stay DEVICE_LOST, as before.
            return Optional.of(new Reopen(e));
        } finally {
            returnReopenInProgress = false;
        }
    }

    /**
     * A Reconnect whose ladder landed on another device than the lost one
     * (ruling E57): the engine closed that stream again in the same section,
     * and the watch goes back to the lost device — the open's seam moved it
     * only when the close was deferred — so the state stays DEVICE_LOST and
     * the lost device's return is still noticed. Caller holds the monitor.
     */
    private void restoreTheLostDevicesWatch(DeviceId lost, AudioBackend lostBackend) {
        LOG.warning("Reconnect opened another device than the lost device " + lost + "; it was closed again");
        if (lostBackend != null && !lost.equals(watchedDevice.get())) {
            bindBackendDeviceEvents(lostBackend, lost);
        }
    }

    /**
     * The person's Reconnect after a device loss (story 338, rulings E6, E7,
     * E56 and E57): reopens the lost device, off the FX
     * thread, on a virtual thread named {@code daw-audio-device-reconnect},
     * because the reopen waits on the controller monitor and on the device.
     * A no-op unless the state is still DEVICE_LOST when it runs, so a second
     * click after the loss ended does nothing. One Reconnect at a time: a
     * request while one is queued or running is dropped and gets that one's
     * thread, because the cell fires on every key repeat and every click. A
     * thread that cannot be made or started, for any cause, leaves the slot
     * free and raises one notice with the Reconnect action; the cause goes to
     * the log only and nothing is thrown (ruling E139).
     *
     * @param takeRescued whether the loss rescued a take, read on the FX
     *                    thread from the record state when the person chose
     *                    Reconnect: a reconnect that succeeds then says
     *                    nothing, because the record coordinator speaks on
     *                    the STOPPED it publishes
     * @return the thread running the reconnect, or {@code null} when no
     *         thread could be made
     */
    Thread reconnectLostDevice(boolean takeRescued) {
        while (true) {
            Thread running = reconnectInFlight.get();
            if (running != null) {
                LOG.fine("A Reconnect is already under way; this request is dropped");
                return running;
            }
            Thread attempt;
            try {
                attempt = reconnectThreads.newThread(() -> {
                    try {
                        reconnectNow(takeRescued);
                    } finally {
                        reconnectInFlight.compareAndSet(Thread.currentThread(), null);
                    }
                });
            } catch (RuntimeException | Error notMade) {
                reconnectNotStarted(notMade);
                return null;
            }
            if (attempt == null) {
                reconnectNotStarted(new IllegalStateException("The thread factory made no Reconnect thread"));
                return null;
            }
            if (reconnectInFlight.compareAndSet(null, attempt)) {
                try {
                    attempt.start();
                } catch (RuntimeException | Error notStarted) {
                    // A thread that never ran never releases the slot itself; a later Reconnect must run.
                    reconnectInFlight.compareAndSet(attempt, null);
                    reconnectNotStarted(notStarted);
                }
                return attempt;
            }
        }
    }

    /** Ruling E139: the same notice for every cause, a VirtualMachineError included; the cause is logged only. */
    private void reconnectNotStarted(Throwable cause) {
        LOG.log(Level.WARNING, "The Reconnect could not be started", cause);
        notifyWithReconnect(RECONNECT_NOT_STARTED_MESSAGE);
    }

    private synchronized void reconnectNow(boolean takeRescued) {
        if (engineState != EngineState.DEVICE_LOST || controllerClosed.get()) {
            return;
        }
        DeviceId lost = watchedDevice.get();
        AudioBackend lostBackend = boundBackend.get();
        String name = DeviceNames.atSentenceStart(lost);
        LOG.info("Reconnect requested for the lost device " + lost);
        Reopen reopen = reopenLostStream(lost, lostBackend, e -> { });
        if (reopen.openedByAnother()) {
            return;
        }
        if (reopen.reopened()) {
            if (!takeRescued) {
                notifyQuietly(NotificationLevel.SUCCESS, name + " is responding again. Press Play to continue.");
            }
            return;
        }
        String reason = reopen.anotherDevice() ? "it is not available" : reconnectFailureReason(reopen.failure());
        notifyWithReconnect(name + " could not be reopened: " + reason + ". Check that it is connected and"
                + " powered, then choose Reconnect again, or choose another device in Audio Settings.");
    }

    /**
     * The words a failed Reconnect gives for its cause (rulings E56 and
     * E112): one of four fixed reasons, told apart by the engine's typed
     * refusal ({@link StreamOpenRefusedException}), never by its prose. The
     * engine's own message goes to the log only.
     */
    static String reconnectFailureReason(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StreamOpenRefusedException refused) {
                return switch (refused.reason()) {
                    case PREVIOUS_STREAM_NOT_RELEASED -> "the previous audio stream has not shut down yet";
                    case UNUSABLE_FORMAT -> "it opened with an audio format that cannot be used";
                    case NOT_AVAILABLE -> "it is not available";
                };
            }
        }
        return "the audio driver refused to open it";
    }

    /**
     * Handles a driver-initiated {@link AudioDeviceEvent.FormatChangeRequested}
     * by scheduling a coalesced reopen on the
     * {@link #formatChangeWorker} (story 218). Runs on the device-event
     * thread; off-loads the heavy work — stop transport, drain, close,
     * re-query capabilities, reopen — to the worker so the publisher
     * thread is never blocked.
     *
     * <p>If another {@code FormatChangeRequested} arrives within
     * {@value #FORMAT_CHANGE_COALESCE_MILLIS}&nbsp;ms, the pending task
     * is cancelled and rescheduled — the typical case where the user
     * is spinning a buffer-size dropdown in the driver panel. The
     * eventual reopen always uses the freshest proposed format /
     * reason. A request that reaches the worker while a reopen waits for a
     * driver's control panel joins that reopen (ruling E278).</p>
     *
     * @param requested the request to handle; must not be null
     */
    private void onFormatChangeRequested(AudioDeviceEvent.FormatChangeRequested requested) {
        // Endpoint identity only — no open-stream gate. A driver may
        // renegotiate the format of a device we merely watch (the user
        // spinning buffer size in the control panel with the transport
        // stopped), and that new format must still reach the engine.
        // performFormatChangeReopen() re-opens only what
        // AudioEngine.isStreamOpen() said was open (its wasOpen).
        DeviceId watched = watchedDevice.get();
        if (watched == null || !sameDevice(watched, requested.device())) {
            // Some other device — nothing to do.
            return;
        }
        LOG.info("FormatChangeRequested received for " + requested.device()
                + " reason=" + requested.reason()
                + " proposedFormat=" + requested.proposedFormat());
        // A request from the stream a reopen of the lost device opens — while
        // that reopen is under way, or once its stream is open — is queued:
        // the worker waits for the monitor and handles it after the loss has
        // ended, or drops it there if the reopen failed.
        if (isDeviceLost() && !lostDeviceReopenUnderWay && !audioEngine.isStreamOpen()) {
            LOG.info("The format change is dropped: " + requested.device() + " is lost; Reconnect reopens it");
            return;
        }
        // Replace the latest pending request so the worker uses the
        // freshest payload when it eventually runs.
        latestFormatChange.set(requested);
        // Coalesce: cancel any in-flight scheduled reopen, then schedule
        // a fresh one 250 ms out. Deliberately not interruptIfRunning —
        // a reopen that has already begun should be allowed to finish.
        ScheduledFuture<?> previous = pendingFormatChange.getAndSet(null);
        if (previous != null) {
            previous.cancel(false);
        }
        ScheduledFuture<?> task;
        try {
            task = formatChangeWorker.schedule(this::runFormatChangeReopen,
                    FORMAT_CHANGE_COALESCE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RuntimeException e) {
            // Executor was shut down (controller closed) — nothing to do.
            LOG.log(Level.FINE, "Format-change worker rejected task", e);
            return;
        }
        pendingFormatChange.set(task);
    }

    /**
     * Runs the coalesced reopen flow on
     * {@link #formatChangeWorker}. Never invoked on the audio callback
     * thread or the device-event thread.
     */
    private void runFormatChangeReopen() {
        try {
            performFormatChangeReopen();
        } catch (RuntimeException e) {
            failFormatChangeReopen(e);
        }
    }

    /**
     * The format-change worker's turn after a driver's control panel closed
     * while a reopen a driver asked for waited for it (ruling E278).
     */
    private void runReopenAwaitingPanel() {
        try {
            resumeReopenAwaitingPanel();
        } catch (RuntimeException e) {
            failFormatChangeReopen(e);
        }
    }

    /** A reopen that threw: the person is told, and the controller comes to rest in STOPPED. */
    private void failFormatChangeReopen(RuntimeException failure) {
        // Never let the worker thread die because of one bad reopen —
        // the next event must still be handleable.
        LOG.log(Level.WARNING, "Format-change reopen failed", failure);
        try {
            notifications.notifyWithAudioSettings(NotificationLevel.ERROR,
                    "Audio engine reconfiguration failed: " + failure.getMessage());
        } catch (RuntimeException ignored) { /* best-effort */ }
        // Always end up in STOPPED so the user can re-arm transport
        // even after a failed reopen.
        setEngineState(EngineState.STOPPED);
    }

    /**
     * Takes the latest request up under this monitor, so every apply that
     * reaches {@link #endTheWaitForTheSettings()} ends a request still in its
     * 250&nbsp;ms window (rulings E288 and E304), and a request taken up after
     * {@link #shutdown()} does nothing.
     */
    private synchronized void performFormatChangeReopen() {
        AudioDeviceEvent.FormatChangeRequested requested = latestFormatChange.getAndSet(null);
        if (requested == null || controllerClosed.get()) {
            // Coalesced into a later task that already ran, or the controller is closed — nothing to do.
            return;
        }
        DeviceId watched = watchedDevice.get();
        if (watched == null || !sameDevice(watched, requested.device())) {
            // A reopen waiting for a driver's control panel may have stayed waiting for this request.
            resumeReopenAwaitingPanel();
            return;
        }
        if (isDeviceLost()) {
            // The request reached the worker before the loss; reopening now
            // would end DEVICE_LOST with no stream and leave Reconnect dead.
            LOG.info("A driver format change for " + watched + " is dropped: the device is lost");
            return;
        }
        ResetReopen awaiting = reopenAwaitingPanel;
        if (awaiting != null) {
            answerTheReopenAwaitingPanel(awaiting.joinedBy(watched, requested));
            return;
        }
        // Log only, no notice (story 339, ruling R2).
        LOG.info("Reconfiguring the audio engine for " + watched + " at the driver's request");
        setEngineState(EngineState.RECONFIGURING);
        reopenAsFound(new ResetReopen(watched, requested, false, false));
    }

    /**
     * Keeps {@code latest} waiting while a driver's control panel is open, or
     * while a later request is still in its 250&nbsp;ms window, whose own
     * reopen then joins it; otherwise runs it (ruling E278). Caller holds the
     * monitor, on the format-change worker.
     */
    private void answerTheReopenAwaitingPanel(ResetReopen latest) {
        if (controlPanelBackend != null || latestFormatChange.get() != null) {
            reopenAwaitingPanel = latest;
            return;
        }
        reopenAwaitingPanel = null;
        reopenAsFound(latest);
    }

    /** {@link #answerTheReopenAwaitingPanel} for the reopen still waiting, if one is. */
    private synchronized void resumeReopenAwaitingPanel() {
        ResetReopen awaiting = reopenAwaitingPanel;
        if (awaiting != null) {
            answerTheReopenAwaitingPanel(awaiting);
        }
    }

    /**
     * Steps 1 to 9 of a reopen a driver asked for; its log line and
     * RECONFIGURING are already out. A stream open now is
     * restored as it is now, which after a wait is a stream a Play opened
     * once the panel closed (ruling E289); otherwise the stream is restored
     * as {@code reopen} found it at the request.
     *
     * <p>While a driver's control panel is registered, the reopen waits
     * after step 1 instead, before any call into the driver (ruling E278). A
     * panel is opened only on the backend the engine streams through or
     * would open next ({@link #openControlPanel()}), and ASIO runs it on that
     * driver's control thread, where a capability query or an open would
     * wait out the thread's budget under this monitor. A panel is registered
     * here, under this monitor, before the engine hears of it, and withdrawn
     * after ({@link #runControlPanel}), so a reopen that finds none here
     * meets none in the engine either, and its open is never refused for a
     * panel. Caller holds the monitor, on the format-change worker.</p>
     */
    private void reopenAsFound(ResetReopen reopen) {
        // Whether a stream was open before this reopen — mirrors
        // applyConfiguration: only a previously-open stream is restored
        // after the format change (story 316, engine-seam routing).
        // ...and WHICH open state it was in, snapshotted here for the same
        // reason and in the same place as applyConfiguration's (story 316
        // review): isStreamOpen() covers RUNNING *and* PAUSED, and the stop
        // at step 1 erases the distinction, so a driver-initiated format
        // change silently promoted a paused stream back to rendering.
        boolean openNow = audioEngine.isStreamOpen();
        ResetReopen found = openNow
                ? new ResetReopen(reopen.watched(), reopen.request(), true, audioEngine.isStreamPaused())
                : reopen;

        // 1. Stop the transport AND confirm the render pump left
        //    processBlock. Story 316 re-review: the format change at step 5
        //    needs that verdict, as applyConfiguration's does. setFormat
        //    refuses on its own while a pump whose exit a stop could not
        //    confirm is alive, but it guards the format alone; the verdict
        //    refuses the whole reopen before any step of it changes anything.
        //    The shared predicate is stopAndConfirmPumpQuiesced(); it also
        //    subsumes the fixed FORMAT_CHANGE_DRAIN_MILLIS sleep that used
        //    to stand in for a drain here (see PUMP_STILL_RENDERING).
        //
        //    A stop that THROWS counts as NOT quiesced: this path logs
        //    rather than throws, and an exception says nothing about whether
        //    the pump exited — the safe reading of "unknown" is the one that
        //    changes no format (same rule as stopAudioOutputForShutdown()).
        boolean quiesced;
        try {
            quiesced = stopAndConfirmPumpQuiesced();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to stop the engine during format-change reopen", e);
            quiesced = false;
        }
        if (!quiesced) {
            refuseFormatChangeReopen();
            return;
        }

        if (controlPanelBackend != null) {
            reopenAwaitingPanel = found;
            LOG.info("The reopen " + found.watched() + " asked for waits for the driver's control panel to close");
            return;
        }
        reopenAtTheRequestedFormat(found);
    }

    /**
     * Steps 3 to 9 of a reopen a driver asked for, for the stream
     * {@code reopen} found, once step 1 has stopped it and no driver's
     * control panel is open. Caller holds the monitor, on the format-change
     * worker.
     */
    private void reopenAtTheRequestedFormat(ResetReopen reopen) {
        DeviceId watched = reopen.watched();
        AudioDeviceEvent.FormatChangeRequested requested = reopen.request();
        AudioBackend backend = boundBackend.get();
        AudioFormat currentFormat = audioEngine.getFormat();

        // Sample-rate change is treated specially — story 126's SRC is
        // inserted at the device boundary so the project session rate
        // does not change.
        Optional<com.benesquivelmusic.daw.sdk.audio.AudioFormat> proposed = requested.proposedFormat();
        boolean isSampleRateChange = requested.reason() instanceof FormatChangeReason.SampleRateChange;
        boolean rateActuallyDiffers = proposed.isPresent()
                && Double.compare(proposed.get().sampleRate(), currentFormat.sampleRate()) != 0;

        // 3. (Story 327) Nothing is flushed for an in-flight take here any
        //    more: the take streams to disk continuously and the record
        //    coordinator owns what becomes of it; this controller never
        //    held a copy of its audio.

        // 4. Re-query capabilities so the new open call uses values the
        //    backend actually allows. The SDK contract for these methods
        //    permits returning defaults when the native shim is absent;
        //    we deliberately call them anyway so the production wiring
        //    exercises the same path the FFM-bound version will.
        if (backend != null) {
            try {
                BufferSizeRange range = backend.bufferSizeRange(watched);
                Set<Integer> rates = backend.supportedSampleRates(watched);
                LOG.fine("Re-queried capabilities for " + watched
                        + ": bufferSizeRange=" + range + " sampleRates=" + rates);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Failed to re-query backend capabilities", e);
            }
        }

        // 5. Compute the reopen format. If proposedFormat is present we
        //    apply it (clamped where we know better), otherwise reopen
        //    with the existing settings.
        AudioFormat reopenFormat;
        if (proposed.isPresent() && !isSampleRateChange) {
            com.benesquivelmusic.daw.sdk.audio.AudioFormat sdkFmt = proposed.get();
            reopenFormat = new AudioFormat(
                    sdkFmt.sampleRate(),
                    currentFormat.channels(),
                    sdkFmt.bitDepth() > 0 ? sdkFmt.bitDepth() : currentFormat.bitDepth(),
                    deriveBufferFrames(requested.reason(), currentFormat, backend, watched));
        } else if (proposed.isPresent() /* sample-rate change — keep project rate */) {
            reopenFormat = currentFormat;
        } else {
            reopenFormat = currentFormat;
        }

        try {
            audioEngine.setFormat(reopenFormat);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to set new format on audio engine", e);
        }

        // Rebuild the xrun detector so its deadline matches the new
        // format — mirrors applyConfiguration() behaviour.
        replaceXrunDetector(reopenFormat);

        // 6. Reopen through the ENGINE's one open/close seam (story 316) —
        //    never by calling backend.open(...) directly. Step 1 already
        //    closed the stream via stopAudioOutput(); startAudioOutput()
        //    re-walks the provision ladder at the new format, honouring the
        //    configured DeviceId. Only a stream that was open before the
        //    change is restored, mirroring applyConfiguration — and a stream
        //    that was PAUSED before the change is restored PAUSED.
        //
        //    Story 316 review: startAudioOutput() always returns a RUNNING
        //    stream, so reopening a previously paused one without the
        //    re-pause below restarts the render pump AND the RT clock under
        //    a transport the user deliberately left paused. The re-pause is
        //    part of the restore, so it lands here — well before step 9's
        //    terminal state (side effects precede the terminal state
        //    observers gate on).
        boolean streamRestored = false;
        if (reopen.wasOpen()) {
            try {
                audioEngine.startAudioOutput();
                streamRestored = true;
                if (reopen.wasPaused()) {
                    try {
                        audioEngine.pauseAudioOutput();
                    } catch (RuntimeException pauseFailure) {
                        // Deliberately does NOT clear streamRestored: the
                        // stream really WAS reopened, so step 9's RUNNING
                        // stays the correct terminal state — it now reports
                        // a stream that is open and rendering, which is the
                        // truth after a failed re-pause.
                        LOG.log(Level.WARNING,
                                "Failed to re-pause the reopened audio stream after a"
                                        + " format change; it is open and rendering",
                                pauseFailure);
                    }
                }
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Failed to reopen audio stream after format change", e);
            }
        }
        if (reopen.wasOpen() && !streamRestored) {
            // Ruling E113: a driver that asked to be reset and whose stream
            // will not reopen is lost — often an unplug the driver reports
            // as a reset. Closed, the stream is never watched again, so only
            // a loss gives the person Reconnect and seals a take honestly.
            // A reopen never meets a driver's open control panel here: it
            // waited for the panel to close first (ruling E278).
            runPostReconfigureCallback();
            String message = DeviceNames.atSentenceStart(watched) + " asked to be reset and could not be"
                    + " reopened — audio stopped. Check that it is connected and powered, then choose Reconnect.";
            declareDeviceLost(EngineStateChange.LossCause.REOPEN_AFTER_RESET_FAILED,
                    () -> notifyWithReconnect(message));
            return;
        }

        // 7. Surface the SRC fallback notification when the driver moved
        //    to a rate that differs from the project's session rate.
        //    Story 126 — the engine-owned RenderPipeline consults the
        //    SampleRateConversionCache at each clip read AND at the
        //    device boundary so the project keeps its authored rate even
        //    when the driver moves to a different rate. Invalidate the
        //    cache here because a session-rate change makes every cached
        //    conversion stale (they all targeted the previous rate).
        //
        //    This must happen BEFORE the STOPPED transition (step 8):
        //    observers waiting on STOPPED rely on a happens-before
        //    guarantee that the user-facing notification AND the cache
        //    invalidation are already in effect once STOPPED is seen.
        if (isSampleRateChange && rateActuallyDiffers) {
            int newRateKhz = (int) Math.round(proposed.get().sampleRate() / 1000.0);
            audioEngine.getSampleRateConversionCache().invalidateAll();
            notifyWithAudioSettingsQuietly(NotificationLevel.WARNING, "Driver moved to " + newRateKhz
                    + "kHz — SRC inserted at device boundary. "
                    + "Pick the matching project rate from the driver "
                    + "panel to avoid SRC.");
        } else {
            notifyQuietly(NotificationLevel.INFO, "Audio engine reconfigured");
        }

        // 8. Run the post-reconfigure callback — the same hook
        //    applyConfiguration() fires. MainController wires it to
        //    reinstall the per-track CPU budget enforcer AND to
        //    EngineBinder.refreshPerformanceMonitor(); the
        //    PerformanceMonitor's per-block budget is fixed at
        //    construction, so a driver-originated buffer/format change
        //    that skipped this hook would leave the monitor reporting
        //    stale CPU load and false underruns. Runs on this
        //    best-effort path regardless of whether the backend reopen
        //    in step 6 logged a failure — setFormat already happened
        //    either way. Must precede the STOPPED transition (step 9)
        //    so observers gating on STOPPED see the refreshed monitor.
        runPostReconfigureCallback();

        // 9. Terminal state. A stream that was open before the change and
        //    was successfully restored in step 6 reports RUNNING (mirroring
        //    applyConfiguration's wasOpen branch); otherwise the engine
        //    resumes in STOPPED — transport does NOT auto-start, the user
        //    re-arms manually, identical to the onDeviceArrived convention.
        //    This is the final step so that any observer waiting on the
        //    terminal state has a reliable happens-before guarantee that
        //    steps 7-8 (notification + cache invalidation + post-
        //    reconfigure callback) completed.
        //
        //    RUNNING here means "the stream was RESTORED", not "the stream
        //    is rendering" (story 316 review). A stream restored to PAUSED
        //    holds its device and renders nothing — exactly as it did before
        //    the change — and still reports RUNNING, because a transport
        //    pause never moved this controller's EngineState in the first
        //    place. STOPPED stays reserved for "no stream was restored".
        setEngineState(streamRestored ? EngineState.RUNNING : EngineState.STOPPED);
    }

    /**
     * Stops any open stream and the engine, and reports whether the engine
     * CONFIRMED that the render pump left {@code processBlock} (story 316
     * re-review). This is the ONE predicate every path that mutates the
     * engine format must consult before calling
     * {@link AudioEngine#setFormat(AudioFormat)}, and it is shared rather
     * than inlined precisely because there are two such paths —
     * {@link #applyConfiguration(Request)} on the settings thread and
     * {@link #reopenAsFound} on the format-change worker.
     *
     * <p>{@code false} means a render pump may STILL be inside
     * {@link AudioEngine#processBlock}, rendering through the
     * {@code RenderPipeline} that a {@code setFormat} is about to
     * invalidate. {@code setFormat} itself refuses while the engine is
     * running and while a pump whose exit a stop could not confirm is still
     * alive after its retried join, but it guards the format alone. Before a
     * format-only reconfigure stores its format it installs no provision and
     * opens no stream, so neither {@code setStreamingProvision}'s refusal of
     * a SWAP nor {@code requireQuiescedPump}'s refusal of a REOPEN runs
     * before its {@code setFormat}. After it come the worker-pool size (a
     * Settings apply's), the xrun detector and, for a stream that was open,
     * the restart, whose {@code startAudioOutput} reaches
     * {@code requireQuiescedPump} only with the new format already stored;
     * all of them presume a quiesced engine as well. This predicate refuses
     * the whole reconfigure before it changes any of them.</p>
     *
     * <p>Bounded retry, then the verdict. The retry is nearly free and often
     * decisive: {@code stop()} re-joins a still-RUNNING stream's pump on its
     * own, and the second {@code stopAudioOutput()} costs at most one more
     * bounded join ({@code EngineStreamPump.STOP_JOIN_MILLIS}) — exactly
     * what a pump that was merely mid-block when the first stop landed needs
     * in order to exit. Only a genuinely wedged pump answers {@code false}.</p>
     *
     * <p>A stop that THROWS is deliberately not caught here: the two callers
     * wrap it differently on purpose. {@code applyConfiguration} lets it
     * propagate to its own catch (notify, STOPPED, rethrow to the caller
     * that asked for the change); the device-event reopen has no caller to
     * throw at and logs instead, counting the throw as NOT quiesced.</p>
     *
     * @return {@code true} when the render pump is confirmed gone
     */
    private boolean stopAndConfirmPumpQuiesced() {
        boolean quiesced = audioEngine.stopAudioOutput();
        audioEngine.stop();
        return quiesced || audioEngine.stopAudioOutput();
    }

    /**
     * The device-event reopen's refusal path (story 316 re-review): the
     * render pump could not be confirmed out of {@code processBlock}, so
     * nothing here may touch the engine format.
     *
     * <p>How the refusal SURFACES is a decision, not an accident. This
     * method runs on {@code formatChangeWorker} with no caller to throw at,
     * and this path's contract is to log rather than throw — but a refusal
     * that only logged would be invisible to the user whose driver just
     * renegotiated. So it does exactly what every other terminal path of
     * {@link #reopenAsFound} does, in the same order: the
     * user-facing notification and the post-reconfigure callback FIRST, then
     * the terminal state that observers gate on (side effects precede the
     * terminal state). The callback runs for the same reason it runs on
     * {@code applyConfiguration}'s refusal path — a surface that disabled
     * itself for the reconfigure must re-enable on EVERY path, including
     * this one.</p>
     *
     * <p>STOPPED is the honest terminal state: {@code stop()} has cleared
     * the engine's running flag, so transport really is stopped and the user
     * can re-arm and retry once the pump unblocks. RUNNING would claim a
     * transport that is not running, and leaving the controller in
     * RECONFIGURING would strand every surface in a transition that has
     * ended. Nothing here claims the reconfigure happened: the engine keeps
     * the format, the buffer size and the stream it already had.</p>
     */
    private void refuseFormatChangeReopen() {
        LOG.severe("Format-change reopen refused: " + PUMP_STILL_RENDERING);
        notifyWithAudioSettingsQuietly(NotificationLevel.ERROR, "Audio device reconfiguration was refused because"
                + " the render pump is still active: " + PUMP_STILL_RENDERING);
        runPostReconfigureCallback();
        setEngineState(EngineState.STOPPED);
    }

    /**
     * Runs {@link #postReconfigureCallback} when one is installed, never
     * letting its failure break the reconfigure flow. Shared by every
     * reconfigure path so the "the callback runs on EVERY path" rule cannot
     * be honoured by some of them and forgotten by others.
     */
    private void runPostReconfigureCallback() {
        if (postReconfigureCallback == null) {
            return;
        }
        try {
            postReconfigureCallback.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Post-reconfigure callback failed", e);
        }
    }

    /**
     * Tells the user, never letting a rejected message break the flow.
     *
     * @param level   the notice's severity
     * @param message the user-facing message
     */
    private void notifyQuietly(NotificationLevel level, String message) {
        try {
            notifications.notify(level, message);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "NotificationManager rejected message", e);
        }
    }

    /**
     * Tells the user and offers the audio settings, never letting a rejected
     * message break the flow.
     *
     * @param level   the notice's severity
     * @param message the user-facing message
     */
    private void notifyWithAudioSettingsQuietly(NotificationLevel level, String message) {
        try {
            notifications.notifyWithAudioSettings(level, message);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "NotificationManager rejected message", e);
        }
    }

    /**
     * Picks the buffer-frame count to use when reopening after a
     * {@link AudioDeviceEvent.FormatChangeRequested}.
     *
     * <p>The SDK {@code AudioFormat} payload does not carry buffer frames,
     * so a request whose reason is {@link FormatChangeReason.BufferSizeChange}
     * reads the new frame count from
     * {@link FormatChangeReason.BufferSizeChange#newBufferFrames()} when
     * known, or falls back to the backend's
     * {@link BufferSizeRange#preferred()} value. For all other reasons the
     * current engine buffer size is retained to avoid changing multiple
     * variables at once.</p>
     */
    private static int deriveBufferFrames(
            FormatChangeReason reason,
            AudioFormat current,
            AudioBackend backend,
            DeviceId device) {
        if (reason instanceof FormatChangeReason.BufferSizeChange bsc) {
            if (bsc.newBufferFrames() > 0) {
                return bsc.newBufferFrames();
            }
            // Driver signal didn't carry a concrete frame count — fall
            // back to the backend's preferred buffer size.
            if (backend != null) {
                try {
                    return backend.bufferSizeRange(device).preferred();
                } catch (RuntimeException e) {
                    LOG.log(Level.FINE, "Failed to query bufferSizeRange for fallback", e);
                }
            }
        }
        return current.bufferSize();
    }

    /**
     * Whether {@code other} names the same endpoint as {@code watched}: the
     * one device-identity predicate of the app layer, shared by
     * {@link #onDeviceRemoved}, {@link #onDeviceArrived}, the format-change
     * paths and {@code RecordCoordinator.onLostDeviceReturned} (story 327
     * fix round), so a return the controller would not accept as the lost
     * device's is not read as one by the record state machine either. Equal
     * ids match; otherwise the friendly name decides — a documented
     * limitation (story 352 owns the stable hardware identity). Any thread;
     * pure.
     */
    static boolean sameDevice(DeviceId watched, DeviceId other) {
        if (watched.equals(other)) {
            return true;
        }
        // Fall back to friendly-name match across backends — vendor +
        // product + serial cross-checks would happen in a more advanced
        // identity-matching layer, but the issue allows friendly-name
        // fallback when serial information is unavailable.
        return watched.name().equals(other.name());
    }

    private final class DeviceEventSubscriber
            implements Flow.Subscriber<AudioDeviceEvent>, AutoCloseable {
        private final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
        private final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public void onSubscribe(Flow.Subscription newSubscription) {
            Objects.requireNonNull(newSubscription, "subscription must not be null");
            if (closed.get() || controllerClosed.get()
                    || deviceEventSubscriber.get() != this
                    || !subscription.compareAndSet(null, newSubscription)) {
                newSubscription.cancel();
                return;
            }
            if ((closed.get() || controllerClosed.get()
                    || deviceEventSubscriber.get() != this)
                    && subscription.compareAndSet(newSubscription, null)) {
                newSubscription.cancel();
                return;
            }
            newSubscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(AudioDeviceEvent event) {
            if (closed.get() || controllerClosed.get()
                    || deviceEventSubscriber.get() != this) {
                return;
            }
            if (!deviceEventPublisher.isClosed()) {
                deviceEventPublisher.offer(event, (subscriber, dropped) -> false);
            }
            // Switch on sealed AudioDeviceEvent — exhaustive over the four
            // permitted records. JEP 441 (final, JDK 21).
            switch (event) {
                case AudioDeviceEvent.DeviceRemoved removed -> onDeviceRemoved(removed.device());
                case AudioDeviceEvent.DeviceArrived arrived -> onDeviceArrived(arrived.device());
                case AudioDeviceEvent.DeviceFormatChanged changed ->
                        LOG.info("Device format changed for " + changed.device() + ": " + changed.newFormat());
                case AudioDeviceEvent.FormatChangeRequested requested ->
                        onFormatChangeRequested(requested);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            if (!closed.get()) {
                LOG.log(Level.WARNING, "Device-event publisher error", throwable);
            }
        }

        @Override
        public void onComplete() {
            close();
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            Flow.Subscription current = subscription.getAndSet(null);
            if (current != null) {
                try {
                    current.cancel();
                } catch (RuntimeException ignored) {
                    // best-effort cancellation
                }
            }
        }
    }

    /**
     * Forwards one bound backend's clock-lock events to
     * {@link #clockLockPublisher} while it is the current generation; the
     * lifecycle of {@link DeviceEventSubscriber}.
     */
    private final class ClockLockSubscriber implements Flow.Subscriber<ClockLockEvent>, AutoCloseable {
        private final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
        private final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public void onSubscribe(Flow.Subscription newSubscription) {
            Objects.requireNonNull(newSubscription, "subscription must not be null");
            if (closed.get() || controllerClosed.get()
                    || clockLockSubscriber.get() != this
                    || !subscription.compareAndSet(null, newSubscription)) {
                newSubscription.cancel();
                return;
            }
            if ((closed.get() || controllerClosed.get()
                    || clockLockSubscriber.get() != this)
                    && subscription.compareAndSet(newSubscription, null)) {
                newSubscription.cancel();
                return;
            }
            newSubscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(ClockLockEvent event) {
            if (closed.get() || controllerClosed.get() || clockLockSubscriber.get() != this) {
                return;
            }
            if (!clockLockPublisher.isClosed()) {
                clockLockPublisher.offer(event, (subscriber, dropped) -> false);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            if (!closed.get()) {
                LOG.log(Level.WARNING, "Clock-lock publisher error", throwable);
            }
        }

        @Override
        public void onComplete() {
            close();
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            Flow.Subscription current = subscription.getAndSet(null);
            if (current != null) {
                try {
                    current.cancel();
                } catch (RuntimeException ignored) {
                    // best-effort cancellation
                }
            }
        }
    }

    /**
     * Returns the PROVISIONED SDK backend's serialized native control-panel
     * action (story 316 review). {@link AudioEngine#getBackend()} answers
     * with the OPEN stream's backend while one is open and the provision's
     * head rung otherwise — {@link #getProvisionedBackendName()}'s rule, not
     * {@link #getActiveBackendName()}'s — so the driver panel stays
     * reachable with the transport stopped, which is when a user goes
     * looking for it.
     *
     * <p>Resolving the backend and asking it for its action is all this
     * method does under the controller monitor. The returned action itself
     * runs OUTSIDE it (story 316 re-review) &mdash; see
     * {@link #controlPanelLock} for why holding a monitor across a modal
     * native dialog froze the UI, and {@link #runControlPanel} for what
     * still protects the backend while the dialog is up: a registration this
     * controller consults before closing an instance it owns, AND publishes
     * to the engine, so an engine-owned close of that backend's stream handle
     * is refused or deferred too.</p>
     */
    @Override
    public synchronized Optional<Runnable> openControlPanel() {
        AudioBackend backend = audioEngine.getBackend();
        if (backend == null) {
            return Optional.empty();
        }
        return backend.openControlPanel()
                .map(action -> () -> runControlPanel(backend, action));
    }

    /**
     * Runs a resolved control-panel action serialized against other panel
     * launches and registered against concurrent backend closes, with this
     * controller's monitor held across NEITHER the modal dialog NOR the
     * engine calls that bracket it.
     *
     * <p>Everything the monitor was needed for at launch has already
     * happened: {@link #openControlPanel()} resolved the backend instance
     * and its action under the monitor, and both are captured. What remains
     * is the modal, user-paced native call and the two registrations that
     * bracket it — all three on one of the settings dialog's virtual
     * threads, and none of the three may hold the controller MONITOR, which
     * is what the FX thread contends for.</p>
     *
     * <p>Both engine calls are made HERE, as siblings of the two
     * {@code synchronized} helpers rather than from inside them, and that
     * placement is the correction story 316's re-review is about.
     * {@link AudioEngine#endControlPanelSession(AudioBackend)} does not just
     * clear a field: it DRAINS the close its registration deferred, which is
     * the engine's bounded pump join followed by {@code close()} on the
     * retained handle — priced UNBOUNDED for PortAudio and in minutes for a
     * slow ASIO driver by the engine's own blocking budget. Reached from
     * inside the monitor it would re-create the exact stall this split
     * removed, with {@code SettingsDialog.updateAudioUtilityDisabledState()}
     * calling {@link #openControlPanel()} on the FX thread and queueing
     * behind a native teardown. As siblings, the monitor is held only for
     * the two field stores and, at the release, the heartbeat watchdog's
     * allowance request, which takes no lock, and the hand-off of a reopen
     * that waited for the panel to the format-change worker (ruling E278),
     * whose queue lock is a leaf, and the resulting order is
     * [{@link #controlPanelLock} &rarr; monitor] and
     * [{@code controlPanelLock} &rarr; {@code lifecycleLock}], never
     * [monitor &rarr; {@code lifecycleLock}]; see {@link #controlPanelLock}
     * for why both are acyclic.</p>
     *
     * <p>The ORDER inside the {@code finally} is deliberate.
     * {@code endControlPanelSession} runs BEFORE the controller-side clear,
     * so {@link #controlPanelBackend} is still standing while the drain is
     * inside {@code close()} — otherwise a concurrent
     * {@link #closeProvisionBackends(StreamingProvision, StreamingProvision)}
     * on another thread (nothing holds the monitor out here) could free that
     * INSTANCE underneath a drain that is using it. The cover is exact in
     * the case that matters, the retained handle belonging to
     * {@code panelBackend} itself; when the engine's retained handle belongs
     * to a DIFFERENT rung — possible while stopped, see that drain's own
     * javadoc — this registration never covered that instance anyway, and
     * the ordering costs nothing there.
     * Both clears are nonetheless reached whatever that call does: it
     * swallows {@link RuntimeException} itself and deliberately lets an
     * {@link Error} propagate, so the nested {@code finally} is what keeps
     * an {@code Error} from stranding this controller's half of the guard —
     * which would make the instance permanently un-closeable — and from
     * stranding the lock, which would wedge every later panel launch.</p>
     *
     * <p>The two registrations do not have to be established atomically.
     * They guard two INDEPENDENT operations — this controller's INSTANCE
     * closes and the engine's HANDLE closes — and both are standing before
     * {@code action.run()} and withdrawn after it, which is all either guard
     * needs; see {@link #controlPanelBackend} for the residual window
     * between the two stores.</p>
     *
     * @param panelBackend the instance whose panel is being opened;
     *                     registered for the call's duration with BOTH this
     *                     controller and the engine, so neither a concurrent
     *                     provision swap or shutdown closing the INSTANCE in
     *                     {@link #closeProvisionBackends(StreamingProvision,
     *                     StreamingProvision)}, nor an engine-owned close of
     *                     that backend's stream HANDLE, reaches it while the
     *                     dialog is up — see {@link #controlPanelBackend}
     * @param action       the backend's own panel action
     */
    private void runControlPanel(AudioBackend panelBackend, Runnable action) {
        controlPanelLock.lock();
        try {
            registerOpenControlPanel(panelBackend);
            audioEngine.beginControlPanelSession(panelBackend);
            action.run();
        } finally {
            try {
                audioEngine.endControlPanelSession(panelBackend);
            } finally {
                try {
                    releaseOpenControlPanel(panelBackend);
                } finally {
                    // The lock is released even if the watchdog's allowance request throws.
                    controlPanelLock.unlock();
                }
            }
        }
    }

    /**
     * Publishes {@code panelBackend} as un-closeable to THIS controller,
     * whose
     * {@link #closeProvisionBackends(StreamingProvision, StreamingProvision)}
     * owns the INSTANCE closes.
     *
     * <p>A field store under the monitor and nothing else: it cannot block,
     * cannot throw, and can never be the reason another thread waits. The
     * engine's half of the same registration —
     * {@link AudioEngine#beginControlPanelSession(AudioBackend)}, which owns
     * the stream HANDLE closes — is published by the caller,
     * {@link #runControlPanel(AudioBackend, Runnable)}, immediately after
     * this returns, and deliberately NOT from in here: keeping the monitor
     * out of the engine calls is what stops the panel path from nesting
     * [monitor &rarr; {@code lifecycleLock}], and the release side of that
     * pair can block for a native teardown. See {@link #controlPanelLock}.</p>
     */
    private synchronized void registerOpenControlPanel(AudioBackend panelBackend) {
        controlPanelBackend = panelBackend;
    }

    /**
     * Withdraws THIS controller's half of the registration, by identity so a
     * late release can never clear a newer one, and asks the heartbeat
     * watchdog for its start-up allowance (ruling E228): a driver may stop
     * calling back while it applies a change made in its panel, as after a
     * clock-source switch.
     *
     * <p>The engine's half is withdrawn by
     * {@link #runControlPanel(AudioBackend, Runnable)} just BEFORE this
     * runs, and that order is load-bearing: withdrawing the engine's half is
     * what DRAINS the close it deferred, and this field, still standing
     * while that drain runs, is what keeps a concurrent
     * {@link #closeProvisionBackends(StreamingProvision, StreamingProvision)}
     * from freeing {@code panelBackend}'s INSTANCE underneath a drain that
     * is inside {@code close()} on it.</p>
     *
     * <p>No stall verdict is accepted between the panel's close and the
     * allowance. {@link #onHeartbeatStalled} is synchronized on this same
     * monitor, so it runs either before this method, while
     * {@link #controlPanelBackend} still refuses it, or after it, when it
     * refuses while {@link EngineHeartbeatWatchdog#isAllowanceRequestPending()}
     * says no watchdog tick has taken the allowance up yet. The field clears
     * in a {@code finally}, so the registration is withdrawn even if the
     * allowance request throws (the watchdog's clock is a test seam that
     * can).</p>
     *
     * <p>A reopen a driver asked for that waits for this panel (ruling E278)
     * is handed to the format-change worker here, after the engine's drain:
     * never run on this thread, so every step of a reopen stays on that one
     * worker, serialized with the requests' own reopens.</p>
     */
    private synchronized void releaseOpenControlPanel(AudioBackend panelBackend) {
        if (controlPanelBackend == panelBackend) {
            try {
                heartbeatWatchdog.allowForAClockSourceSwitch();
            } finally {
                controlPanelBackend = null;
                if (reopenAwaitingPanel != null) {
                    // shutdown() ends the wait under this monitor, and a closed controller never waits.
                    formatChangeWorker.execute(this::runReopenAwaitingPanel);
                }
            }
        }
    }

    /**
     * Exposes the detector for tests and for engine-internal wiring
     * that records per-buffer timing.
     */
    XrunDetector getXrunDetector() {
        return xrunDetector;
    }

    /**
     * Closes background resources owned by this controller.
     *
     * <p>The provision's backend instances are closed here — the controller
     * owns every backend's lifecycle (story 316) — but only after the engine
     * CONFIRMS the render pump quiesced (story 316 review). A
     * {@link AudioEngine#stopAudioOutput()} whose bounded join timed out
     * deliberately leaves the backend open precisely because the pump may
     * still be inside {@code sink} / {@code awaitSinkCapacity}; closing every
     * provision backend anyway would release native state under that live
     * thread. The stop is retried once — it joins for up to a second and is
     * documented as retryable — and the close is otherwise skipped: see
     * {@link #closeProvisionBackendsOnceQuiesced()}.</p>
     */
    synchronized void shutdown() {
        controllerClosed.set(true);
        stopEngineHealthMonitor();
        tonePlayer.close();
        clearBoundBackendDeviceEvents();
        // Nothing may call back into a shut-down controller, so the engine's
        // stream-open seam is cleared alongside the device-event
        // subscription it drives (story 316 review). bindBackendDeviceEvents
        // already no-ops on controllerClosed, but leaving a dead listener
        // installed on a live engine is not the honest lifecycle.
        audioEngine.setStreamOpenListener(null);
        engineStatePublisher.close();
        deviceEventPublisher.close();
        clockLockPublisher.close();
        ScheduledFuture<?> pending = pendingFormatChange.getAndSet(null);
        if (pending != null) {
            pending.cancel(false);
        }
        reopenAwaitingPanel = null;
        formatChangeWorker.shutdownNow();
        monitorEventDrain.shutdownNow();
        XrunDetector detector = this.xrunDetector;
        if (detector != null) {
            detector.publishPending();
            detector.close();
        }
        xrunPublisher.close();
        closeProvisionBackendsOnceQuiesced();
    }

    /**
     * Stops any open stream and then closes every provision backend instance
     * to release native resources on exit — but only once the engine reports
     * the render pump CONFIRMED quiesced (story 316 review).
     *
     * <p>{@link AudioEngine#stopAudioOutput()} returns {@code false} for
     * exactly one condition: its bounded join timed out, so a thread may
     * still be inside {@code processBlock} and therefore inside the
     * backend's {@code sink} / {@code awaitSinkCapacity}. That stop
     * intentionally leaves the backend open; closing the provision's
     * instances anyway would free native state under the live
     * {@code engine-render-pump} thread — {@code AsioBackend}'s
     * {@code AsioBufferSwitchShim}, whose shared {@link java.lang.foreign.Arena}
     * backs the {@code bufferSwitch} upcall stub the driver calls into; a
     * Java Sound {@code SourceDataLine}; a PortAudio {@code Pa_} stream
     * handle. The stop is retried ONCE (it joins for up to a second and
     * documents itself as retryable, so this is a real second chance and not
     * an unbounded shutdown hang); if quiescence still cannot be confirmed
     * the instances are deliberately left open and the OS reclaims them at
     * process exit, which is strictly safer than a native use-after-free.</p>
     *
     * <p>A thrown stop counts as NOT quiesced: an exception says nothing
     * about whether the pump exited, and the safe reading of "unknown" here
     * is the one that does not free anything.</p>
     */
    private void closeProvisionBackendsOnceQuiesced() {
        boolean quiesced = stopAudioOutputForShutdown();
        if (!quiesced) {
            quiesced = stopAudioOutputForShutdown();
        }
        if (!quiesced) {
            LOG.severe("Audio shutdown: the render pump did not join in time, so the"
                    + " provision's backend instances are deliberately NOT closed — a"
                    + " close would release native state (an ASIO bufferSwitch upcall"
                    + " arena, a Java Sound SourceDataLine, a PortAudio stream handle)"
                    + " underneath a still-live engine-render-pump thread. The OS"
                    + " reclaims them at process exit, which is strictly safer than a"
                    + " native use-after-free.");
            return;
        }
        // No incoming provision on the shutdown path: every instance goes.
        closeProvisionBackends(audioEngine.getStreamingProvision(), null);
    }

    /**
     * One bounded stop attempt for {@link #closeProvisionBackendsOnceQuiesced()}.
     *
     * @return the engine's own quiescence verdict, or {@code false} when the
     *         stop threw — a failure that leaves pump quiescence unknown
     */
    private boolean stopAudioOutputForShutdown() {
        try {
            return audioEngine.stopAudioOutput();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to stop audio output during shutdown", e);
            return false;
        }
    }

    private XrunDetector createDetectorFor(AudioFormat format) {
        return new XrunDetector(format.sampleRate(), format.bufferSize(), xrunPublisher);
    }

    /**
     * Swaps in a detector for {@code format} while no render pump runs: the
     * outgoing detector first offers what it counted, then the engine is
     * handed the new one, so the next stream's pump ticks it. Both share
     * {@link #xrunPublisher}, so {@link #xrunEvents()} subscribers see no
     * seam.
     */
    private void replaceXrunDetector(AudioFormat format) {
        XrunDetector previous = this.xrunDetector;
        if (previous != null) {
            previous.publishPending();
        }
        XrunDetector next = createDetectorFor(format);
        this.xrunDetector = next;
        audioEngine.setXrunDetector(next);
        if (previous != null) {
            previous.close();
        }
    }

    /**
     * Installs the blank-name default {@link StreamingProvision} —
     * PortAudio (adapted behind the SDK interface) when available, else
     * Java Sound — exactly the default the retired legacy backend factory
     * produced, now expressed as an explicit ladder on the engine's one
     * streaming slot (story 316).
     * Called by {@code MainController} at startup, before the persisted
     * audio settings refine the provision via
     * {@link #applyConfiguration(Request)}.
     *
     * <p>It tells the person nothing when PortAudio is missing: the saved
     * settings are not applied yet, and a person whose saved backend is ASIO
     * would be told that audio goes through Java Sound (story 348,
     * studio-engineer ruling R1).</p>
     */
    synchronized void installDefaultProvision() {
        installProvision(buildDefaultProvision(tryCreatePortAudioAdapter(""), "", ""));
    }

    /**
     * Builds the {@link StreamingProvision} for the given request (story
     * 316) — the requested backend as the first rung plus the explicit
     * emergency ladder the engine walks when that backend cannot open:
     *
     * <ul>
     *   <li>Requested rung: resolved by name — {@code "PortAudio"} becomes
     *       a {@link CallbackBackendAdapter} over {@link PortAudioBackend};
     *       {@code "Java Sound"} is the SDK {@link JavaxSoundBackend}, given
     *       the configured input device as its session input (story 326);
     *       every other name routes through the
     *       {@link AudioBackendSelector}. Its {@link DeviceId} is the
     *       configured output device (blank &rarr; the backend's default),
     *       honoured on every open.</li>
     *   <li>Fallback rungs: the PortAudio adapter when available (and not
     *       itself the requested backend), then Java Sound — each on its
     *       own DEFAULT device: falling back is an emergency, the default
     *       device is the honest choice, and the engine's
     *       {@code BackendFallbackEvent} names it.</li>
     * </ul>
     *
     * <p>If the requested backend is unavailable or its streaming path is
     * not available in this build ({@link AudioBackend#supportsStreaming()}
     * {@code == false} — unimplemented as for WASAPI / CoreAudio / JACK
     * today, or an ASIO whose native streaming shim is missing or
     * incomplete), the probe is closed, a
     * single {@link NotificationManager} warning of the form
     * {@code "ASIO not available — falling back to <head rung>"} — naming
     * the fallback ladder's ACTUAL head (PortAudio when available, else
     * Java Sound) — is emitted so the user is never silently routed
     * elsewhere, and the ladder starts at that head. The provision's
     * {@code requestedBackendName} <em>and</em> {@code requestedDevice} both
     * stay the user's request — passed explicitly on that path rather than
     * defaulted from the (fallback) first rung — so the engine's
     * {@code BackendFallbackEvent}s name the true requested endpoint and
     * never pair the requested backend with a device the user never chose.
     * The rejection is additionally carried as a single
     * {@link StreamingProvision#pendingFailedHopCauses() pending failed hop}
     * (story 316 review) naming WHY the gate rejected it — unavailable on
     * this host versus available with an unavailable streaming path — so
     * the engine publishes a {@code BackendFallbackEvent} for it too once
     * the winning rung is known; without that, a fallback head opening on
     * the first try published nothing at all and the substitution was
     * visible only as a transient notification.
     * A blank / {@link #BACKEND_NONE} name yields the default ladder
     * (PortAudio when available, else Java Sound) with no pending cause; when
     * PortAudio could not be built, so Java Sound is the head, the person is
     * told once per session (story 348, studio-engineer ruling R1; see
     * {@link #tellOnceThatPortAudioIsUnavailable(PortAudioAttempt)}). An
     * unknown or unconstructible name (story 316
     * review) is treated exactly like an unavailable backend: the request is
     * preserved, the user is notified, and the rejection rides into the
     * ladder as a pending failed hop — previously it was silently replaced
     * by the default ladder, losing the requested backend/device and
     * publishing nothing.</p>
     *
     * <p>Pure builder: does not install the provision and does not touch
     * the engine — {@link #applyConfiguration(Request)} pairs it with
     * {@link #installProvision(StreamingProvision)}.</p>
     */
    synchronized StreamingProvision buildStreamingProvision(Request request) {
        Objects.requireNonNull(request, "request must not be null");
        String name = request.backendName();
        if (name == null || name.isBlank() || BACKEND_NONE.equals(name)) {
            PortAudioAttempt portAudio = attemptPortAudioAdapter(request.inputDeviceName());
            if (portAudio.adapter() == null) {
                tellOnceThatPortAudioIsUnavailable(portAudio);
            }
            return buildDefaultProvision(
                    portAudio.adapter(), request.inputDeviceName(), request.outputDeviceName());
        }
        AudioBackend requested = createStreamingBackendByName(name, request.inputDeviceName());
        if (requested == null) {
            // Story 316 review: an unknown or unconstructible name used to
            // be quietly replaced by the default provision, which lost both
            // the requested backend/device and any failed-hop cause — a
            // requested != active substitution with neither the fallback
            // event nor the warning the unavailable path promises. It now
            // takes exactly that path. createStreamingBackendByName returns
            // null for two distinct reasons, and the cause names each
            // honestly: "PortAudio" whose adapter construction threw (the
            // host cannot load it), versus a name this build has no backend
            // for at all (a stale persisted setting, a plugin-era name).
            String cause = "PortAudio".equals(name)
                    ? name + " is not available on this host, so it was never offered to"
                            + " the open ladder"
                    : name + " is not a backend this build knows, so it was never offered"
                            + " to the open ladder";
            return rejectedProvision(name, request, cause);
        }
        boolean requestedIsAvailable = requested.isAvailable();
        if (!requestedIsAvailable || !requested.supportsStreaming()) {
            closeQuietly(requested);
            // The cause distinguishes the two genuinely different
            // user-facing facts: a backend the host does not have at all,
            // versus one it has whose streaming path is not available in
            // this build — either unimplemented (WASAPI / CoreAudio / JACK
            // today) or, since the story 316 review, an ASIO whose native
            // asioshim is missing the story-311 streaming symbols, so
            // supportsStreaming() is a live probe rather than a constant.
            String gateCause = requestedIsAvailable
                    ? name + " is available on this host but its streaming path is not"
                            + " available in this build (unimplemented, or its native"
                            + " streaming shim is missing or incomplete), so it was never"
                            + " offered to the open ladder"
                    : name + " is not available on this host, so it was never offered to"
                            + " the open ladder";
            return rejectedProvision(name, request, gateCause);
        }
        List<BackendStreamRung> ladder = new ArrayList<>();
        ladder.add(new BackendStreamRung(requested, deviceId(name, request.outputDeviceName())));
        appendFallbackRungs(ladder, name);
        return new StreamingProvision(name, ladder);
    }

    /**
     * The single rejection path of {@link #buildStreamingProvision(Request)}
     * (story 316 review — extracted so the unavailable, non-streamable,
     * unconstructible and unknown cases cannot drift apart): builds the
     * emergency ladder WITHOUT the requested backend, notifies the user of
     * the switch, and returns a provision that preserves the user's request
     * and carries {@code cause} as a pending failed hop.
     *
     * <p>{@code requestedBackendName} stays the USER'S request even though
     * it cannot stream: the engine stamps it into every published
     * {@code BackendFallbackEvent}, and those must name the true request —
     * {@link #getProvisionedBackendName()} reports the first rung (the
     * backend the user will actually hear) separately. The requested DEVICE
     * is passed explicitly for exactly the same reason: this ladder starts on
     * a FALLBACK rung, so the two-arg convenience constructor would default
     * {@code requestedDevice} to that fallback's device and the engine would
     * stamp a {@code BackendFallbackEvent} pairing the user's requested
     * backend name with a device they never chose.</p>
     *
     * <p>The rejection is ALSO carried forward as a pending failed hop. This
     * path removes the requested backend from the ladder entirely, so the
     * engine's ladder walk records no failed hop for it and — when the
     * fallback head opens first try — published NOTHING on the EventBus
     * seam, making requested != active a silent substitution there. The
     * {@link NotificationManager} message is a different surface, not a
     * substitute.</p>
     */
    private StreamingProvision rejectedProvision(String name, Request request, String cause) {
        List<BackendStreamRung> ladder = new ArrayList<>();
        appendFallbackRungs(ladder, name);
        if (ladder.isEmpty()) {
            ladder.add(new BackendStreamRung(
                    new JavaxSoundBackend(), DeviceId.defaultFor("Java Sound")));
        }
        // Fallback notification: the user explicitly asked for a backend
        // the host can't stream through — surface the switch, naming the
        // ladder's ACTUAL head (PortAudio when available, else Java Sound),
        // instead of silently routing them elsewhere.
        try {
            notifications.notifyWithAudioSettings(NotificationLevel.WARNING,
                    name + " not available — falling back to " + ladder.get(0).backend().name());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "NotificationManager rejected fallback message", e);
        }
        return new StreamingProvision(
                name, deviceId(name, request.outputDeviceName()), ladder, List.of(cause));
    }

    /**
     * The blank-name default ladder: PortAudio (adapted) when available —
     * with the configured output device on its rung and the configured input
     * device as its session input — else Java Sound, which is then the
     * provisioned head and takes both configured names the same way. The Java
     * Sound rung behind a PortAudio head is a fallback and stays on the
     * default output and the default input, as in
     * {@link #appendFallbackRungs(List, String)}.
     *
     * @param portAudio the PortAudio adapter built with
     *                  {@code inputDeviceName}, or {@code null} when PortAudio
     *                  could not be built
     */
    private StreamingProvision buildDefaultProvision(
            AudioBackend portAudio, String inputDeviceName, String outputDeviceName) {
        if (portAudio != null) {
            return new StreamingProvision("PortAudio", List.of(
                    new BackendStreamRung(portAudio, deviceId("PortAudio", outputDeviceName)),
                    new BackendStreamRung(
                            new JavaxSoundBackend(), DeviceId.defaultFor("Java Sound"))));
        }
        return new StreamingProvision("Java Sound", List.of(
                new BackendStreamRung(
                        new JavaxSoundBackend(inputDeviceName),
                        deviceId("Java Sound", outputDeviceName))));
    }

    /**
     * Appends the emergency fallback rungs — PortAudio when available, then
     * Java Sound — skipping whichever of them is the requested backend
     * itself. Fallback rungs open their backend's DEFAULT device: the
     * default OUTPUT, and — story 316 review — deliberately the default
     * INPUT too, which is why the PortAudio adapter below is constructed
     * with a BLANK input-device name instead of the one the user configured,
     * and the Java Sound rung with the no-argument
     * {@link JavaxSoundBackend#JavaxSoundBackend()} constructor, whose
     * session input is the Java Sound default capture line (story 326).
     *
     * <p>There is no configured input name that could legitimately reach a
     * rung built here. The requested backend's input-device name belongs to
     * THAT backend's namespace, and this method only ever appends a
     * PortAudio rung when PortAudio is NOT the requested backend — so the
     * name it would have carried is always foreign, and BOTH ways it can
     * land are wrong for an emergency rung. It may MISS PortAudio's own
     * enumeration entirely. It may also HIT, which is not the remote case it
     * sounds like on Windows: {@link PortAudioBackend}'s class javadoc lists
     * ASIO among the host APIs it reaches there, {@code PortAudioBindings}'
     * host-API lookup reads {@code "ASIO"} back as a driver-supplied label,
     * and {@code AsioBackend.listDevices()} stamps every driver it
     * enumerates with that same {@code "ASIO"} host API — so the two
     * backends can produce the IDENTICAL
     * {@link AudioDeviceInfo#qualifiedName()} for one driver, and a hit
     * would pair a SPECIFIC foreign input device with the DEFAULT output
     * this rung opens ({@link DeviceId#defaultFor(String)}), which is not a
     * pairing the user chose either. That is why the parameter was removed
     * outright rather than left unused: no caller has one to pass.</p>
     *
     * <p>The mismatch was not cosmetic, and the SILENT TAKE it once produced
     * is why the blank name was chosen.
     * {@code CallbackBackendAdapter.resolveInputDevice} matches the
     * configured name against the adapted backend's OWN device snapshot, and
     * a miss used to mean exactly one thing: a logged warning, a
     * {@code null} input device, and a stream that still opened perfectly
     * well for PLAYBACK with capture silently disabled. A session that fell
     * back from ASIO to PortAudio therefore recorded a silent take, and it
     * bit hardest through
     * {@link #rejectedProvision(String, Request, String)}, where this
     * PortAudio rung is appended to an EMPTY ladder and is therefore the
     * ladder HEAD: the backend the user actually hears and records
     * through.</p>
     *
     * <p>What a miss MEANS is now conditional on the caller's
     * {@link com.benesquivelmusic.daw.sdk.audio.CaptureRequirement}, and the
     * silent take above is history rather than the current failure mode on
     * the record path (story 316 review):</p>
     * <ul>
     *   <li>PLAYBACK — {@link AudioEngine#startAudioOutput()} asks for
     *       {@link com.benesquivelmusic.daw.sdk.audio.CaptureRequirement#OPTIONAL}
     *       — is unchanged: a foreign input name still resolves to a miss
     *       that warns and DISABLES CAPTURE for that stream while the rung
     *       opens perfectly well for playback. That is correct — playback
     *       must not die of an input problem — and it is still a stream that
     *       could never record.</li>
     *   <li>RECORDING — {@link AudioEngine#startAudioInputOutput()} asks for
     *       {@link com.benesquivelmusic.daw.sdk.audio.CaptureRequirement#REQUIRED}
     *       — turns that same miss into a REFUSAL: the adapter throws
     *       instead of returning {@code null}, and the engine additionally
     *       refuses any rung whose
     *       {@link AudioBackend#openedInputChannels()} is zero after a
     *       REQUIRED open. A capture-less rung can no longer succeed into a
     *       stream the recording pipeline cannot tell from a duplex
     *       one.</li>
     * </ul>
     *
     * <p>A refusal here does not fail the recording by itself — it is an
     * ORDINARY failed ladder hop. The throw happens inside the adapter's
     * {@code open()} before the delegate stream is opened, so its
     * {@code close()} skips the stream teardown it gates on its own
     * {@code open} flag, still releases the initialized delegate, and
     * reports no deferred release; the engine reads that as a clean
     * handle-back and its ladder walk advances to the NEXT rung — the Java
     * Sound rung this same method appends immediately below, unless Java
     * Sound is itself the requested backend and was therefore skipped.
     * Recording fails outright only when EVERY rung fails, and it then fails
     * LOUDLY — the ladder rethrows its first hop's failure, which for a
     * refusal like this one is the adapter's own
     * {@code AudioBackendException} naming the unresolvable input device —
     * rather than by handing back a stream that can never record.</p>
     *
     * <p>The blank name is what gives this rung a real chance to BE that
     * next successful hop: it takes {@code resolveInputDevice}'s
     * {@code inputDeviceName.isBlank()} branch, which resolves PortAudio's
     * own default input device — the only input selection that belongs to
     * this rung. (A host with no default input device at all still refuses
     * the rung under {@code REQUIRED}, which is the honest answer: there is
     * nothing to record from.)</p>
     *
     * <p>{@link #buildDefaultProvision(AudioBackend, String, String)} is the deliberate
     * counter-example: there PortAudio IS the provisioned head for a request
     * that named no backend at all, so the configured input name genuinely
     * belongs to it and is passed through. Java Sound receives the configured
     * input name under the same rule, only where it is the provisioned head:
     * on that method's branch for a host without PortAudio, and when the
     * request names {@code "Java Sound"}
     * ({@link #createStreamingBackendByName(String, String)}).</p>
     */
    private void appendFallbackRungs(List<BackendStreamRung> ladder, String requestedName) {
        if (!"PortAudio".equals(requestedName)) {
            // Blank on purpose (story 316 review) — see the javadoc above.
            // A foreign backend's input-device name is resolved against
            // PortAudio's OWN snapshot: a miss disables capture on this rung
            // under OPTIONAL (playback), and REFUSES the rung under REQUIRED
            // (recording), costing the ladder the hop. Blank resolves this
            // backend's own default input, the only one that belongs here.
            AudioBackend portAudio = tryCreatePortAudioAdapter("");
            if (portAudio != null) {
                ladder.add(new BackendStreamRung(
                        portAudio, DeviceId.defaultFor("PortAudio")));
            }
        }
        if (!"Java Sound".equals(requestedName)) {
            ladder.add(new BackendStreamRung(
                    new JavaxSoundBackend(), DeviceId.defaultFor("Java Sound")));
        }
    }

    /**
     * Returns an available {@link CallbackBackendAdapter} over a fresh
     * {@link PortAudioBackend}, or {@code null} when PortAudio is not
     * usable on this host.
     */
    private static AudioBackend tryCreatePortAudioAdapter(String inputDeviceName) {
        return attemptPortAudioAdapter(inputDeviceName).adapter();
    }

    /**
     * One attempt to build the PortAudio adapter.
     *
     * @param adapter the available adapter, or {@code null} when there is none
     * @param reason  why there is none: the loader's message, which names the
     *                file names it tried and {@code java.library.path}, or the
     *                exception the construction threw; {@code null} with an
     *                adapter
     * @param failure that exception, or {@code null}
     */
    private record PortAudioAttempt(AudioBackend adapter, String reason, RuntimeException failure) { }

    private static PortAudioAttempt attemptPortAudioAdapter(String inputDeviceName) {
        try {
            PortAudioBackend portAudio = new PortAudioBackend();
            CallbackBackendAdapter adapter =
                    new CallbackBackendAdapter(portAudio, inputDeviceName, PortAudioBackend::new);
            if (adapter.isAvailable()) {
                return new PortAudioAttempt(adapter, null, null);
            }
            closeQuietly(adapter);
            return new PortAudioAttempt(null,
                    portAudio.unavailableReason().orElse("PortAudio reported itself unavailable"), null);
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "PortAudio adapter unavailable", e);
            return new PortAudioAttempt(null, e.toString(), e);
        }
    }

    /**
     * Tells the person, once per application session, that a configuration
     * naming no backend gets Java Sound because PortAudio could not be built
     * (story 348, studio-engineer ruling R1). The first occasion logs the
     * attempt's full reason at WARNING; that reason never goes on screen,
     * because on Windows {@code java.library.path} is the whole PATH. Later
     * occasions log at FINE.
     *
     * @param failed the attempt that built no adapter
     */
    private void tellOnceThatPortAudioIsUnavailable(PortAudioAttempt failed) {
        if (portAudioUnavailableNoticeShown) {
            LOG.log(Level.FINE, "PortAudio is still unavailable; Java Sound plays and records for"
                    + " settings that name no backend: " + failed.reason(), failed.failure());
            return;
        }
        portAudioUnavailableNoticeShown = true;
        LOG.log(Level.WARNING, "PortAudio could not be built, so Java Sound plays and records for"
                + " settings that name no backend: " + failed.reason(), failed.failure());
        notifyQuietly(NotificationLevel.WARNING, PORTAUDIO_UNAVAILABLE_NOTICE);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Java Sound heads the provision of settings that name no backend only
     * when PortAudio could not be built for it; a fresh attempt then supplies
     * the reason the log names.</p>
     */
    @Override
    public synchronized void onSettingsAppliedWithoutABackend() {
        if (!"Java Sound".equals(getProvisionedBackendName())) {
            return;
        }
        PortAudioAttempt portAudio = attemptPortAudioAdapter("");
        if (portAudio.adapter() != null) {
            closeQuietly(portAudio.adapter());
            return;
        }
        tellOnceThatPortAudioIsUnavailable(portAudio);
    }

    /**
     * Swaps the engine's streaming provision: <b>installs first</b>, then
     * closes the outgoing backend instances (story 316 review — the order was
     * previously the other way round).
     *
     * <p>{@link AudioEngine#setStreamingProvision(StreamingProvision)} is the
     * only call that quiesces the render pump: when the engine still tracks a
     * stream on an outgoing backend the incoming ladder no longer carries, it
     * joins that pump — {@code abandonStreamOnOutgoingBackend} calls
     * {@code stopPump()} first of all — before it goes anywhere near the
     * handle. What follows that join is no longer unconditionally an
     * abandonment: the handle is given back only when it CAN be, and a close
     * that fails, or one deferred because that backend's native control panel
     * is open, REFUSES the swap instead (see below).
     * Closing the outgoing instances first therefore freed native state —
     * {@code AsioBackend}'s nulled {@code bufferSwitchShim}, a closed
     * {@code SourceDataLine}, a released {@code Pa_} handle — underneath a
     * live {@code engine-render-pump} thread that was still calling
     * {@code sink()} / {@code awaitSinkCapacity()} on it, whenever the engine
     * still tracked a stream (a {@code stopAudioOutput()} whose pump join
     * timed out, or a retained {@code RELEASE_PENDING} handle).</p>
     *
     * <p>The controller still owns every backend instance's lifecycle, so the
     * outgoing instances are closed here — but only the ones the incoming
     * ladder does not reuse: a shared instance is still live on the new
     * provision and must not be closed.</p>
     *
     * <p>That same ownership is why a REFUSED swap closes the INCOMING
     * instances (story 316 review). {@code setStreamingProvision} throws
     * {@link com.benesquivelmusic.daw.sdk.audio.AudioBackendException} on
     * THREE counts — the outgoing stream's pump cannot be confirmed
     * quiesced, the outgoing backend has its native control panel open, or
     * the outgoing handle's close itself failed — and aborts the swap whole
     * in each case; by then {@code buildStreamingProvision} has already
     * CONSTRUCTED the incoming backend instances, and an exception that
     * simply propagated left them neither installed nor closed — a leak of
     * exactly the native handles this ordering exists to protect (a
     * PortAudio {@code Pa_} handle per {@code CallbackBackendAdapter}, a
     * Java Sound {@code SourceDataLine}). They are closed best-effort here,
     * skipping any instance the OUTGOING provision also carries: the engine
     * still points at that provision, so a shared instance is live.</p>
     */
    private void installProvision(StreamingProvision provision) {
        StreamingProvision outgoing = audioEngine.getStreamingProvision();
        try {
            audioEngine.setStreamingProvision(provision);
        } catch (RuntimeException swapRefused) {
            // Roles reversed on purpose: the provision that never got
            // installed is the one whose instances are now orphaned.
            closeProvisionBackends(provision, outgoing);
            throw swapRefused;
        }
        closeProvisionBackends(outgoing, provision);
    }

    /**
     * Best-effort close of every backend instance in {@code outgoing} that
     * {@code incoming} does not also carry. Reuse is decided by instance
     * identity, mirroring {@code AudioEngine.ladderContains} — an instance
     * the incoming ladder still holds is live and closing it would break the
     * next open.
     *
     * <p>An instance whose native driver control panel is OPEN is skipped
     * too (story 316 re-review). That guard is what replaced holding the
     * controller monitor across the modal dialog: closing a backend frees
     * exactly the native state the dialog is running on, so the close is
     * refused and logged rather than performed. This is the same trade
     * {@link #closeProvisionBackendsOnceQuiesced()} already makes for a
     * render pump that would not confirm quiescence &mdash; the OS reclaims
     * the handle at process exit, which is strictly safer than a native
     * use-after-free. This method always runs under the controller monitor,
     * which is what makes the {@link #controlPanelBackend} read sound — but
     * NOT because its own callers are {@code synchronized}: none of the three
     * is. Two of them are in {@link #installProvision(StreamingProvision)}
     * and the third in {@link #closeProvisionBackendsOnceQuiesced()}, both
     * plain private methods. The monitor is held TRANSITIVELY, by the only
     * entry points that reach them — {@link #applyConfiguration(Request)} and
     * {@link #installDefaultProvision()} into the first, {@link #shutdown()}
     * into the second — each of which is {@code synchronized} for its whole
     * duration. That is the property to re-establish if a FOURTH call site is
     * added: it is sound only when EVERY path into it also enters through a
     * {@code synchronized} method of this controller. Being reached from
     * something that merely looks internal proves nothing, and no compiler
     * check enforces it.</p>
     *
     * <p>The guard is no longer scoped to THIS close. The engine consults
     * its own half of the same registration before five of the six handle
     * closes it owns — every one that can run WHILE the dialog is up; the
     * sixth is its own drain, which runs only after the registration has
     * been withdrawn and must not consult it. So an
     * {@link AudioEngine#stopAudioOutput()} or an
     * {@link AudioEngine#setStreamingProvision(StreamingProvision)} that runs
     * ahead of this method RETAINS the tracked stream's handle instead of
     * freeing it under the dialog, and releases it once the panel returns —
     * see {@link #controlPanelBackend}'s javadoc for the full boundary, and
     * for the one window that is still open.</p>
     *
     * @param outgoing the provision being replaced, or {@code null}
     * @param incoming the provision taking its place, or {@code null} when
     *                 the engine is being left with nothing to stream
     */
    private void closeProvisionBackends(
            StreamingProvision outgoing, StreamingProvision incoming) {
        if (outgoing == null) {
            return;
        }
        for (BackendStreamRung rung : outgoing.ladder()) {
            if (carries(incoming, rung.backend())) {
                continue;
            }
            if (rung.backend() == controlPanelBackend) {
                LOG.severe("Backend " + rung.backend().name() + " is deliberately"
                        + " NOT closed: its native driver control panel is open, and"
                        + " the close would free the native state that modal dialog"
                        + " is running on. The OS reclaims the handle at process"
                        + " exit, which is strictly safer than a use-after-free"
                        + " underneath a live driver dialog.");
                continue;
            }
            closeQuietly(rung.backend());
        }
    }

    /**
     * Returns whether {@code provision}'s ladder carries this exact backend
     * <em>instance</em> — identity, not equality, matching
     * {@code AudioEngine.ladderContains}.
     */
    private static boolean carries(StreamingProvision provision, AudioBackend backend) {
        if (provision == null) {
            return false;
        }
        for (BackendStreamRung rung : provision.ladder()) {
            if (rung.backend() == backend) {
                return true;
            }
        }
        return false;
    }

    private static void closeQuietly(AudioBackend backend) {
        try {
            backend.close();
        } catch (RuntimeException ignored) {
            // best-effort cleanup
        }
    }

    /**
     * Resolves a UI-facing backend name to a fresh SDK {@link AudioBackend}
     * instance (story 316: every backend — including the adapted
     * {@code "PortAudio"} — lives behind the SDK interface now). Returns
     * {@code null} for unknown names; the caller owns the instance's
     * lifecycle.
     *
     * <p>Package-private only as a narrow test seam: it pins that the
     * requested Java Sound backend is built with the configured input name
     * (story 326) on any host. The provisioning path cannot pin it where Java
     * Sound reports itself unavailable (a CI runner without sound), because
     * there the requested rung is rejected before it can head the ladder.</p>
     */
    AudioBackend createStreamingBackendByName(String name, String inputDeviceName) {
        return switch (name) {
            case "PortAudio" -> {
                try {
                    yield new CallbackBackendAdapter(new PortAudioBackend(), inputDeviceName, PortAudioBackend::new);
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "PortAudio requested but unavailable", e);
                    yield null;
                }
            }
            // The requested backend owns the configured input name (story 326).
            case "Java Sound" -> new JavaxSoundBackend(inputDeviceName);
            default -> createSdkBackendByName(name);
        };
    }

    private AudioBackend createSdkBackendByName(String name) {
        if (WasapiBackend.NAME.concat(" (Exclusive)").equals(name)) {
            return new WasapiBackend(true);
        }
        return backendSelector.selectByName(name);
    }

    private <T> T withSdkBackend(
            String backendName, Function<AudioBackend, T> operation, T fallback) {
        if (backendName == null || backendName.isBlank()
                || "PortAudio".equals(backendName) || "Java Sound".equals(backendName)) {
            return fallback;
        }
        AudioBackend provisioned = audioEngine.getBackend();
        if (provisioned != null && backendName.equals(provisioned.name())) {
            return operation.apply(provisioned);
        }
        AudioBackend probe = createSdkBackendByName(backendName);
        if (probe == null) {
            return fallback;
        }
        try (probe) {
            return operation.apply(probe);
        }
    }

    private static DeviceId deviceId(String backendName, String deviceName) {
        String normalizedBackend = WasapiBackend.NAME.concat(" (Exclusive)").equals(backendName)
                ? WasapiBackend.NAME : backendName;
        if (deviceName == null || deviceName.isBlank()) {
            return DeviceId.defaultFor(normalizedBackend);
        }
        return new DeviceId(normalizedBackend, deviceName);
    }
}
