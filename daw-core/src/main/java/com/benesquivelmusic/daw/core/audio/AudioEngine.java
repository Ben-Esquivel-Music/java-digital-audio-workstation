package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.analysis.InputLevelMonitor;
import com.benesquivelmusic.daw.core.analysis.InputLevelMonitorRegistry;
import com.benesquivelmusic.daw.core.analysis.InputSourceAvailability;
import com.benesquivelmusic.daw.core.audio.health.AudioHealthRecord;
import com.benesquivelmusic.daw.core.audio.performance.TrackCpuBudgetEnforcer;
import com.benesquivelmusic.daw.core.audio.performance.XrunDetector;
import com.benesquivelmusic.daw.core.event.EventBusPublisher;
import com.benesquivelmusic.daw.core.mastering.MasteringChain;
import com.benesquivelmusic.daw.core.metering.MeteringTapBus;
import com.benesquivelmusic.daw.core.metering.TapSnapshot;
import com.benesquivelmusic.daw.core.mixer.CueBusManager;
import com.benesquivelmusic.daw.core.mixer.Mixer;
import com.benesquivelmusic.daw.core.performance.PerformanceMonitor;
import com.benesquivelmusic.daw.core.recording.Metronome;
import com.benesquivelmusic.daw.core.recording.MetronomeSideOutputRouter;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.core.transport.TransportState;
import com.benesquivelmusic.daw.sdk.annotation.RealTimeSafe;
import com.benesquivelmusic.daw.sdk.audio.*;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Central audio engine responsible for managing the audio processing pipeline.
 *
 * <p>The engine coordinates audio I/O, drives the mixer, and dispatches
 * audio buffers to tracks and plugins.</p>
 *
 * <p>Audio processing is performed in fixed-size blocks via
 * {@link #processBlock(float[][], float[][], int)}. All processing buffers
 * are pre-allocated during {@link #start()} so that the audio callback
 * performs zero heap allocations — making it real-time-safe.</p>
 *
 * <p>When a {@link Transport}, {@link Mixer}, and track list are configured,
 * the engine reads audio data from each track's {@link AudioClip}s at the
 * current transport position, mixes them through the mixer channel strips
 * into the master bus, and advances the transport. Loop playback is supported
 * when the transport's loop mode is enabled. That transport/mixer/tracks
 * configuration is published atomically via
 * {@link #setGraph(Transport, Mixer, List)} as one immutable snapshot record
 * behind a single volatile field, so the audio thread always sees either the
 * entire old graph or the entire new one — never a half-swapped hybrid
 * (story 314 review).</p>
 *
 * <p>Audio I/O streams through ONE slot typed by the SDK
 * {@link AudioBackend} interface (story 316 — the backend consolidation this
 * class's former dual-slot javadoc awaited). The application installs a
 * {@link StreamingProvision} — the requested backend plus an explicit
 * fallback ladder — via {@link #setStreamingProvision(StreamingProvision)};
 * {@link #startAudioOutput()} walks the ladder, opens the first rung that
 * accepts its device and negotiated format, and starts an engine-owned
 * {@link EngineStreamPump} that calls {@link #processBlock} once per buffer
 * period, paced by the backend's device-clock backpressure signal. The
 * reported active backend ({@link #openStreamBackendName()} /
 * {@link #openStreamDevice()}) is by construction the open stream's.</p>
 */
public final class AudioEngine {

    private static final Logger LOG = Logger.getLogger(AudioEngine.class.getName());

    /** Maximum number of tracks supported for pre-allocated buffers. */
    static final int MAX_TRACKS = 64;

    /**
     * The session format the render pipeline, the buffer pool and every
     * ladder open are shaped from.
     *
     * <p>{@code volatile} since the story-316 re-review. It is written by
     * {@link #setFormat(AudioFormat)} on the settings-apply / device-event
     * threads and read inside {@link #lifecycleLock} by {@link #startLocked()},
     * {@link #openLadder}, the {@link EngineStreamPump} constructor and
     * {@link #handOffMixer}. The lock now serializes the write with those
     * readers; the volatile is what makes the write VISIBLE to a reader that
     * takes the lock afterwards on another thread, and — more to the point —
     * keeps a torn/absent publication impossible for the one reader that
     * takes a DIFFERENT lock ({@code handOffMixer}, under {@link #graphLock}).
     * </p>
     */
    private volatile AudioFormat format;
    /**
     * Story 338, ruling E204 — {@link #format}'s block time by the CPU budget
     * enforcer's formula
     * ({@link TrackCpuBudgetEnforcer#blockBudgetNanos(double, int)}),
     * stored with every write of the format and computed before
     * {@link #lifecycleLock} is taken, so the drive build that compares it
     * under the lock makes no call into the enforcer's class, which nothing
     * under that lock may call. A block {@link #processBlock} renders
     * compares the installed enforcer's block time with it. The format
     * changes only while the engine is not running and keeps no render pump
     * whose exit a stop could not confirm ({@link #setFormat(AudioFormat)}),
     * so no render drive's thread is alive across a change and every block a
     * render drive renders reads its own stream's block time here.
     */
    private volatile long formatBlockNanos;
    private final AtomicBoolean running = new AtomicBoolean(false);
    /** Terminal lifecycle state, guarded by lifecycleLock. */
    private boolean shutdown;

    private final MasteringChain masteringChain;
    private AudioBufferPool bufferPool;

    /**
     * The engine's ONE streaming slot (story 316): the requested backend
     * plus its explicit fallback ladder.
     */
    private volatile StreamingProvision streamingProvision;

    /**
     * Backend of the stream the engine currently tracks — the winning
     * ladder rung after a successful open. Non-null while
     * {@link StreamState#RUNNING} or {@link StreamState#PAUSED}, and while
     * {@link StreamState#RELEASE_PENDING} (where it names the backend still
     * holding the unreleasable handle). {@link #processBlock} snapshots this
     * once per block for metronome {@code writeToChannel} routing, so the
     * click side output finally targets an OPEN stream (stories 135/136).
     */
    private volatile AudioBackend openBackend;

    private volatile CaptureRoutingPlan captureRoutingPlan;
    private volatile List<CaptureRoutingPlan.Route> captureRouteRequests = List.of();
    private volatile Object streamGeneration;
    private Object pendingStreamGeneration;
    private final List<AudioBackend> additionalInputs = new ArrayList<>();
    private final List<AdditionalInputSubscriber> additionalSubscribers = new ArrayList<>();
    private volatile RecordingCallback[] additionalRecordingCallbacks = new RecordingCallback[0];
    private record CaptureMeterSources(CaptureRoutingPlan plan, List<InputSourceAvailability> availability) { }
    /** Current source bindings, prepared and read under graphLock. */
    private volatile CaptureMeterSources captureMeterSources;
    private record ValidatedInput(CaptureRoutingPlan.Route route, DeviceId device, AudioBackend backend) { }
    private final Map<String, ValidatedInput> validatedInputRoutes = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The ONE ladder rung explicit input routes resolve against, shared by arm validation and record
     * start so both agree; {@link #openLadder} then opens exactly this rung for an explicit plan (it
     * refuses every other rung). The base is the active rung {@link #getBackend()} names, the one
     * device pickers enumerate: the open stream's rung (possibly a fallback), else the ladder head.
     * A frozen identity may move the choice only UP the ladder — to its owner's rung when that rung
     * ranks at or above the active one (the head after a fallback, which record start retries).
     * An identity owned by a LOWER rung never demotes a working head or active stream onto a
     * fallback: it resolves against the active rung, where it is refused naming both backends.
     * Only the FIRST identity in track order is consulted: when its owner ranks above the active rung
     * it decides the rung for every route, so a refusal raised on that rung may name another co-armed
     * track.
     * A legacy index hint is not a device claim: a hint-only route carries no identity, so it never
     * reaches this path on its own and records from the session default input exactly like a route
     * with no device of its own (the default ladder walk applies).
     */
    private BackendStreamRung explicitCaptureRung(StreamingProvision provision, List<CaptureRoutingPlan.Route> routes) {
        List<BackendStreamRung> ladder = provision.ladder();
        AudioBackend current = getBackend();
        int activeRank = 0;
        for (int rank = 0; rank < ladder.size(); rank++) if (ladder.get(rank).backend() == current) { activeRank = rank; break; }
        Optional<String> owner = routes.stream().filter(route -> !route.routing().isNone())
                .flatMap(route -> route.device().stream()).map(DeviceId::backend).findFirst();
        if (owner.isPresent()) for (int rank = 0; rank < activeRank; rank++)
            if (ladder.get(rank).backend().name().equals(owner.get())) return ladder.get(rank);
        return ladder.get(activeRank);
    }
    /** Validate on a control worker before accepting an arm gesture. */
    private CaptureRoutingPlan resolveCapturePlan(StreamingProvision provision, List<CaptureRoutingPlan.Route> routes, boolean checkWidths) {
        if (routes.stream().anyMatch(route -> route.hasExplicitDevice() && !route.routing().isNone())) {
            BackendStreamRung rung = explicitCaptureRung(provision, routes);
            return CaptureRoutingPlan.resolveSnapshots(rung, routes, rung.backend().listDevices(), checkWidths);
        }
        RuntimeException first = null;
        for (BackendStreamRung rung : provision.ladder()) {
            try { return CaptureRoutingPlan.resolveSnapshots(rung, routes, rung.backend().listDevices(), checkWidths); }
            catch (RuntimeException failure) { if (first == null) first = failure; }
        }
        throw first == null ? new AudioBackendException("No configured input device can satisfy the armed routes") : first;
    }
    private CaptureRoutingPlan resolveCapturePlanForStart(StreamingProvision provision, List<CaptureRoutingPlan.Route> routes) {
        RuntimeException first = null;
        boolean explicit = routes.stream().anyMatch(route -> route.hasExplicitDevice() && !route.routing().isNone());
        List<BackendStreamRung> candidates = explicit ? List.of(explicitCaptureRung(provision, routes)) : provision.ladder();
        for (BackendStreamRung rung : candidates) {
            try {
                List<AudioDeviceInfo> devices = rung.backend().listDevices();
                CaptureRoutingPlan candidate = CaptureRoutingPlan.resolveSnapshots(rung, routes, devices, false);
                for (CaptureRoutingPlan.Route route : routes) if (!route.routing().isNone()) {
                    DeviceId input = candidate.sources().get(candidate.trackSources().get(route.id())).device();
                    ValidatedInput proof = validatedInputRoutes.get(route.id());
                    if (proof == null || !proof.route().equals(route) || proof.backend() != rung.backend() || !proof.device().equals(input))
                        CaptureRoutingPlan.resolveSnapshots(rung, List.of(route), devices, true);
                }
                return candidate;
            } catch (RuntimeException failure) { if (explicit) throw failure; if (first == null) first = failure; }
        }
        throw first == null ? new AudioBackendException("No configured input device can satisfy the armed routes") : first;
    }
    public void validateInputRouting(List<Track> tracks) {
        validateInputRoutingSnapshots(CaptureRoutingPlan.snapshot(tracks), streamingProvision, true);
    }
    public void validateInputRoutingSnapshots(List<CaptureRoutingPlan.Route> routes, StreamingProvision expectedProvision, boolean checkWidths) {
        if (streamingProvision != expectedProvision) throw new AudioBackendException("Audio configuration changed during arm validation");
        if (expectedProvision == null || expectedProvision.ladder().isEmpty() || routes.stream().allMatch(route -> route.routing().isNone())) return;
        CaptureRoutingPlan plan = resolveCapturePlan(expectedProvision, routes, checkWidths);
        if (streamingProvision != expectedProvision) throw new AudioBackendException("Audio configuration changed during arm validation");
        if (checkWidths) for (CaptureRoutingPlan.Route route : routes) if (plan.widthValidatedTracks().contains(route.id())) {
            int source = plan.trackSources().get(route.id());
            validatedInputRoutes.put(route.id(), new ValidatedInput(route, plan.sources().get(source).device(), plan.backend()));
        }
    }
    public Object getStreamGeneration() { return streamGeneration; }
    public void stopOwnedAudioStream(Object generation) {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            if (generation == null || streamGeneration != generation) return;
            stopAudioOutputLocked(announcements);
            if (streamState != StreamState.CLOSED || !additionalInputs.isEmpty())
                throw new AudioBackendException("The recording input stream is still held; retry Stop to release it");
            stopLocked(announcements);
        } finally { lifecycleLock.unlock(); announcements.deliver(); }
    }
    public void requireCaptureRoutingUnchanged(List<Track> tracks, List<CaptureRoutingPlan.Route> routes) {
        for (int i=0; i<tracks.size(); i++) if (!routes.get(i).matches(tracks.get(i)) || !tracks.get(i).isArmed())
            throw new AudioBackendException("Track '" + routes.get(i).name() + "' arm or input routing changed during record preparation");
    }
    public void validateInputDeviceUnion(List<Track> tracks) {
        validateInputRoutingSnapshots(CaptureRoutingPlan.snapshot(tracks), streamingProvision, false);
    }
    public CaptureRoutingPlan getCaptureRoutingPlan() { return captureRoutingPlan; }
    public int captureInputChannels(int source) {
        if (source == 0) return openBackend == null ? 0 : openBackend.openedInputChannels();
        return additionalInputs.get(source - 1).openedInputChannels();
    }
    public RoundTripLatency captureInputLatency(int source) {
        return source == 0 ? openBackend == null ? RoundTripLatency.UNKNOWN : openBackend.reportedLatency()
                : additionalInputs.get(source - 1).reportedLatency();
    }
    public void setAdditionalRecordingCallbacks(RecordingCallback[] callbacks) {
        additionalRecordingCallbacks = callbacks.clone();
    }

    private static final float[][] EMPTY_CAPTURE_INPUT = new float[0][];
    /**
     * Who delivers each sibling source's blocks, as ONE per-source word of one plan: the source's own
     * publisher ({@code SOURCE_LIVE}; {@code SOURCE_DELIVERING} while its {@code onNext} holds the claim;
     * {@code SOURCE_HANDOFF_REQUESTED} once a terminal signal arrived during that claim, or the close's
     * bounded wait passed during it) or the output callback, which delivers a zero-width block per period
     * iff it reads {@code SOURCE_CLOCKED_SILENT}.
     * Live-to-silent is a single CAS ({@code LIVE -> CLOCKED_SILENT}), or the claim's release completes it
     * ({@code HANDOFF_REQUESTED -> CLOCKED_SILENT}), so until the stream closes exactly one path owns the
     * source and the two never run its callback at once; owning is not supplying (a live publisher may
     * deliver nothing, e.g. before its terminal signal arrives). {@code SOURCE_CLOSED} is terminal and owned
     * by neither: the close sets it once no claim is held ({@link #close}), or, when its bounded wait passed
     * with a claim held, under {@link AudioEngine#graphLock}, in the one step that also tells whether that
     * claim is still held ({@link #closeAfterTheWait}). Index 0 (the primary) is unused.
     * {@link #closeAdditionalInputs} and a later start publish a different record, so the output callback
     * never reads a stale record again; a stale subscriber is refused by its word once the close has closed
     * it, or once the close's wait has passed with a claim held (the word then
     * {@code SOURCE_HANDOFF_REQUESTED}); until then a block that arrives after a release can still claim,
     * and the close waits for that claim too; once the plan is reset or replaced, its plan guard refuses it
     * as well.
     */
    private record InputSourceModes(CaptureRoutingPlan plan, java.util.concurrent.atomic.AtomicIntegerArray states) {
        private static final long CLOSE_SPIN_NANOS = 50_000L;
        private static final long CLOSE_PARK_NANOS = 100_000L;
        InputSourceModes { Objects.requireNonNull(states, "states"); }
        /** Publisher thread: {@code LIVE -> DELIVERING}; false means the block is not this source's to deliver. */
        boolean claim(int source) { return states.compareAndSet(source, SOURCE_LIVE, SOURCE_DELIVERING); }
        /** Publisher thread, after a successful claim: back to live, or complete a handoff requested meanwhile; closed stays closed. */
        void release(int source) {
            if (!states.compareAndSet(source, SOURCE_DELIVERING, SOURCE_LIVE))
                states.compareAndSet(source, SOURCE_HANDOFF_REQUESTED, SOURCE_CLOCKED_SILENT);
        }
        /** Terminal signal: true if this call moved the source off its publisher (now, or at the claim's release). */
        boolean handOff(int source) {
            for (;;) {
                int state = states.get(source);
                if (state == SOURCE_LIVE && states.compareAndSet(source, SOURCE_LIVE, SOURCE_CLOCKED_SILENT)) return true;
                if (state == SOURCE_DELIVERING && states.compareAndSet(source, SOURCE_DELIVERING, SOURCE_HANDOFF_REQUESTED)) return true;
                if (state != SOURCE_LIVE && state != SOURCE_DELIVERING) return false;
            }
        }
        /**
         * Lifecycle thread: waits until no claim is held (the word is neither {@code DELIVERING} nor
         * {@code HANDOFF_REQUESTED}), so a block being delivered has left its tap and its callback, then
         * closes the word by CAS, so no later claim succeeds, and returns true. Past {@code deadline}
         * ({@link System#nanoTime()}) with a claim still held it closes nothing and returns false, the word
         * then {@code HANDOFF_REQUESTED}: no later claim succeeds, the held claim's release turns it into
         * {@code CLOCKED_SILENT}, and {@link #closeAfterTheWait} closes it. It spins for
         * {@link #CLOSE_SPIN_NANOS}, then parks in steps of at most {@link #CLOSE_PARK_NANOS} until the
         * deadline, so a hung delivery does not keep a core busy for the whole wait (a park returns at once
         * on an interrupted thread, which therefore spins to the deadline).
         */
        boolean close(int source, long deadline) {
            long spinUntil = System.nanoTime() + CLOSE_SPIN_NANOS;
            for (;;) {
                int state = states.get(source);
                if (state == SOURCE_CLOSED) return true;
                if (state != SOURCE_DELIVERING && state != SOURCE_HANDOFF_REQUESTED) {
                    if (states.compareAndSet(source, state, SOURCE_CLOSED)) return true;
                } else if (System.nanoTime() - deadline >= 0) {
                    // A failed CAS means the claim's release or a terminal signal moved the word: read it again.
                    if (state == SOURCE_HANDOFF_REQUESTED
                            || states.compareAndSet(source, SOURCE_DELIVERING, SOURCE_HANDOFF_REQUESTED)) {
                        return false;
                    }
                } else if (System.nanoTime() - spinUntil < 0) {
                    Thread.onSpinWait();
                } else {
                    java.util.concurrent.locks.LockSupport.parkNanos(
                            Math.min(CLOSE_PARK_NANOS, deadline - System.nanoTime()));
                }
            }
        }
        /**
         * Lifecycle thread, under {@link AudioEngine#graphLock}, after {@link #close} returned false: closes
         * the word and tells, in that one atomic step, whether the claim held when the wait passed is still
         * held; once it has been released the word reads {@code CLOCKED_SILENT}, which no one else changes.
         *
         * @return whether the claim is still held
         */
        boolean closeAfterTheWait(int source) {
            return states.getAndSet(source, SOURCE_CLOSED) == SOURCE_HANDOFF_REQUESTED;
        }
    }
    private static final int SOURCE_LIVE = 0, SOURCE_DELIVERING = 1, SOURCE_HANDOFF_REQUESTED = 2,
            SOURCE_CLOCKED_SILENT = 3, SOURCE_CLOSED = 4;
    private static final InputSourceModes NO_INPUT_SOURCE_MODES =
            new InputSourceModes(null, new java.util.concurrent.atomic.AtomicIntegerArray(0));
    /** Written by record start and {@link #closeAdditionalInputs} only; {@link #processBlock} only reads it. */
    private volatile InputSourceModes inputSourceModes = NO_INPUT_SOURCE_MODES;
    /**
     * Record start, for a proven sibling opened at zero width: hands a source of {@code generation} to the
     * output clock in the current record only if that record is {@code generation}'s. A null plan would match
     * the reset sentinel's null plan, whose state array is empty, so it is refused up front. (A subscriber's
     * terminal signal hands off in its own record, {@code AdditionalInputSubscriber.modes}, not through here.)
     */
    private boolean clockInputSourceSilently(CaptureRoutingPlan generation, int source) {
        InputSourceModes current = inputSourceModes;
        return current.plan() == Objects.requireNonNull(generation, "generation") && current.handOff(source);
    }

    private boolean inputSourcePreviouslyValidated(CaptureRoutingPlan plan, int source) {
        boolean found = false;
        DeviceId device = plan.sources().get(source).device();
        for (CaptureRoutingPlan.Route route : captureRouteRequests) {
            if (route.routing().isNone() || plan.trackSources().get(route.id()) != source) continue;
            ValidatedInput proof = validatedInputRoutes.get(route.id());
            if (proof == null || !proof.route().equals(route) || proof.backend() != plan.backend()
                    || !proof.device().equals(device)) return false;
            found = true;
        }
        return found;
    }

    /** Opens the exact device union requested by the armed tracks. */
    public Object startAudioInputOutput(List<Track> tracks) {
        return startAudioInputOutput(tracks, CaptureRoutingPlan.snapshot(tracks), streamingProvision);
    }
    public Object startAudioInputOutput(List<Track> tracks, List<CaptureRoutingPlan.Route> routes, StreamingProvision expectedProvision) {
        return startAudioInputOutput(tracks, routes, expectedProvision, new Object());
    }
    public Object startAudioInputOutput(List<Track> tracks, List<CaptureRoutingPlan.Route> routes, StreamingProvision expectedProvision, Object attemptGeneration) {
        beginStreamStartInvocation();
        try {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            StreamingProvision provision = streamingProvision;
            if (provision != expectedProvision) throw new AudioBackendException("Audio configuration changed during record preparation");
            if (provision == null || provision.ladder().isEmpty()) {
                throw new AudioBackendException("Cannot record physical inputs: no audio backend is configured");
            }
            CaptureRoutingPlan plan = resolveCapturePlanForStart(provision, routes);
            AudioBackend plannedBackend = plan.backend();
            BackendStreamRung rung = provision.ladder().stream().filter(candidate -> candidate.backend() == plannedBackend).findFirst().orElseThrow();
            List<com.benesquivelmusic.daw.sdk.audio.AudioDeviceInfo> devices = rung.backend().listDevices();
            Set<String> provenBeforeOpen = new HashSet<>();
            for (int i = 0; i < routes.size(); i++) {
                CaptureRoutingPlan.Route route = routes.get(i);
                if (!route.matches(tracks.get(i))) throw new AudioBackendException("Track '" + route.name() + "' routing changed during validation");
                if (route.routing().isNone()) continue;
                ValidatedInput proof = validatedInputRoutes.get(route.id());
                DeviceId device = plan.sources().get(plan.trackSources().get(route.id())).device();
                if (proof != null && proof.route().equals(route) && proof.backend() == rung.backend() && proof.device().equals(device)) provenBeforeOpen.add(route.id());
                else {
                    // The default-alias clause only fires across a device-list race: the plan resolves
                    // the alias to the sole listed device from its OWN listDevices() call, so an alias
                    // still unresolved here means that enumeration listed several devices, none or several
                    // of them capture-capable, and this second enumeration (above) now lists exactly one.
                    // The label is read as the plan reads an input label: a same-named playback sibling
                    // of the capturing device does not make the head look input-less.
                    List<AudioDeviceInfo> head = device.isDefault() && devices.size() == 1 ? devices : CaptureRoutingPlan.inputsLabelled(devices, device.name());
                    boolean headHasNoInput = !route.hasExplicitDevice() && head.stream().anyMatch(info -> info.hasKnownInputChannelCount() && info.maxInputChannels() == 0);
                    if (!headHasNoInput) CaptureRoutingPlan.resolveSnapshots(rung, List.of(route), devices, true);
                }
            }
            stopAudioOutputLocked(announcements);
            if (streamState != StreamState.CLOSED) throw new AudioBackendException("Previous input stream is still held");
            streamGeneration = Objects.requireNonNull(attemptGeneration);
            pendingStreamGeneration = attemptGeneration;
            captureRoutingPlan = plan;
            captureRouteRequests = List.copyOf(routes);
            try {
                startAudioOutputLocked(announcements, CaptureRequirement.REQUIRED);
                plan = captureRoutingPlan;
                CaptureMeterSources meterSources = prepareCaptureMeters(plan);
                // Bound before any subscribe: a sibling terminating during this loop hands off in it.
                InputSourceModes modes = new InputSourceModes(meterSources.plan(),
                        new java.util.concurrent.atomic.AtomicIntegerArray(plan.sources().size()));
                inputSourceModes = modes;
                for (int i = 1; i < plan.sources().size(); i++) {
                    AudioBackend sibling = plan.backend().createInputBackend();
                    additionalInputs.add(sibling); // ownership precedes open, including partial failures
                    CaptureRoutingPlan.Source source = plan.sources().get(i);
                    boolean proven = inputSourcePreviouslyValidated(plan, i);
                    // Read as the plan reads the label, so a same-named playback sibling cannot mark a
                    // proven capture source unavailable and skip its open.
                    boolean knownUnavailable = CaptureRoutingPlan.inputsLabelled(devices, source.device().name()).stream()
                            .anyMatch(info -> info.hasKnownInputChannelCount() && info.maxInputChannels() == 0);
                    if (!(proven && knownUnavailable)) {
                        sibling.openInput(source.device(), openSdkFormat, format.bufferSize(), source.requestedChannels());
                        // Story 337, ruling E86: the device's own-thread failures count as input
                        // failures until it closes; closeAdditionalInputs folds them.
                        audioHealth.attachInputCounters(sibling, source.device()::name, sibling::threadCounters);
                        capturedInputLoss.attachInput(sibling);
                    }
                    if (sibling.openedInputChannels() == 0) {
                        if (!proven) throw new AudioBackendException("No capture from '" + source.device().name() + "'");
                        clockInputSourceSilently(meterSources.plan(), i);
                        meterSources.availability().get(i).markUnavailable();
                        continue;
                    }
                    double captureRate = sibling.openedInputSampleRate();
                    if (Double.isFinite(captureRate) && Double.compare(captureRate, openSdkFormat.sampleRate()) != 0)
                        throw new AudioBackendException("Input device '" + source.device().name() + "' opened at " + captureRate + " Hz; the take requires " + openSdkFormat.sampleRate() + " Hz");
                    AdditionalInputSubscriber subscriber = new AdditionalInputSubscriber(i, sibling.openedInputChannels(),
                            meterSources, modes, source.device().name());
                    additionalSubscribers.add(subscriber);
                    sibling.inputBlocks().subscribe(subscriber);
                    liveInputSubscribers = additionalSubscribers.toArray(new AdditionalInputSubscriber[0]);
                }
            } catch (RuntimeException | Error failure) {
                try { stopAudioOutputLocked(announcements); } catch (RuntimeException close) { failure.addSuppressed(close); }
                throw failure;
            }
            for (CaptureRoutingPlan.Route route : routes) if (!route.routing().isNone()) {
                int source = captureRoutingPlan.trackSources().get(route.id());
                DeviceId input = captureRoutingPlan.sources().get(source).device();
                int available = captureInputChannels(source);
                if ((long) route.routing().firstChannel() + route.routing().channelCount() > available
                        && !(provenBeforeOpen.contains(route.id()) && captureRoutingPlan.backend() == rung.backend())) {
                    try { stopAudioOutputLocked(announcements); } catch (RuntimeException close) { LOG.log(Level.WARNING, "Failed to release refused recording inputs", close); }
                    throw new AudioBackendException("Track '" + route.name() + "', device '" + input.name() + "': " + route.routing().displayName() + " exceeds " + available + " opened input channels");
                }
                if ((long) route.routing().firstChannel() + route.routing().channelCount() <= available)
                    validatedInputRoutes.put(route.id(), new ValidatedInput(route, input, captureRoutingPlan.backend()));
            }
            updateInputMeterDescriptions();
            return streamGeneration;
        } catch (RuntimeException | Error failure) {
            bindFailedStreamStart(failure);
            throw failure;
        } finally {
            pendingStreamGeneration = null;
            lifecycleLock.unlock();
            announcements.deliver();
        }
            } finally {
            finishStreamStartInvocation();
        }
    }

    /**
     * How long {@link #closeAdditionalInputs()} waits, in all, for the blocks the input devices beside
     * the stream are delivering: one deadline for every device one call closes, of the order of the
     * render pump's stop join. It is spent under {@link #lifecycleLock} because a delivery takes no
     * engine lock (its {@code onNext} taps the meters and runs the capture callback, both lock-free), so
     * it cannot be waiting for the closing thread; the bound covers a delivery thread that hangs. When it
     * passes with a delivery still inside its claim, the close decides under {@link #graphLock} whether
     * that delivery is left behind, and one that ends while the close waits for that lock counts as one
     * that ended within the wait: it is not left behind and draws no warning, and it is measured as the
     * closed stream's last block, except what it writes after the same close left an earlier device's
     * delivery behind, from which the meters refuse every input device beside the stream.
     */
    static final long INPUT_DELIVERY_WAIT_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
    private volatile long inputDeliveryWaitNanos = INPUT_DELIVERY_WAIT_NANOS;

    /** Package-private for testing: replaces {@link #INPUT_DELIVERY_WAIT_NANOS} for this engine. */
    void setInputDeliveryWaitNanos(long nanos) {
        if (nanos < 0) throw new IllegalArgumentException("nanos must not be negative: " + nanos);
        inputDeliveryWaitNanos = nanos;
    }

    private void closeAdditionalInputs() {
        inputSourceModes = NO_INPUT_SOURCE_MODES;
        additionalRecordingCallbacks = new RecordingCallback[0];
        liveInputSubscribers = new AdditionalInputSubscriber[0];
        long deliveryDeadline = System.nanoTime() + inputDeliveryWaitNanos;
        List<String> leftBehind = new ArrayList<>();
        try {
            for (AdditionalInputSubscriber subscriber : additionalSubscribers) {
                if (subscriber.deactivate(deliveryDeadline)) {
                    // Ruling E205: the give-up is the word's close in this hold of the graph lock, and the
                    // meters refuse a delivery it leaves behind from that close, nothing called out between.
                    synchronized (graphLock) {
                        boolean deliveryLeftBehind = subscriber.closeTheWordAfterTheWait();
                        if (deliveryLeftBehind) {
                            if (leftBehind.isEmpty()) refuseTheDevicesBesideTheStreamOnTheInputMeters();
                            leftBehind.add(subscriber.name);
                        }
                    }
                }
                subscriber.cancelSubscription();
            }
            additionalSubscribers.clear();
        } finally {
            for (String name : leftBehind) {
                LOG.warning("Input device '" + name + "' was still delivering a block when its close stopped"
                        + " waiting for it; the input meters show nothing more from it");
            }
        }
        RuntimeException failure = null;
        for (int i = additionalInputs.size() - 1; i >= 0; i--) {
            AudioBackend backend = additionalInputs.get(i);
            try {
                backend.close();
                if (backend.isReleasePending()) throw new AudioBackendException("Input handle is still held by " + backend.name());
                audioHealth.detachInputCounters(backend); // story 337, ruling E86: the close-time fold
                capturedInputLoss.detach(backend);
                additionalInputs.remove(i);
            } catch (RuntimeException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
        }
        if (failure != null) throw failure;
        captureRoutingPlan = null;
        synchronized (graphLock) {
            captureMeterSources = null;
            updateInputMeterDescriptions(inputLevelMonitorRegistry, graph.tracks());
        }
    }

    private final class AdditionalInputSubscriber
            implements java.util.concurrent.Flow.Subscriber<com.benesquivelmusic.daw.sdk.audio.AudioBlock>,
            InputBlockLossListener {
        private final int source;
        private final float[][] planes;
        private final float[][][] views;
        private final CaptureRoutingPlan generation;
        private final InputSourceAvailability availability;
        /** This subscriber's own plan's record, bound at construction, never the engine's current one. */
        private final InputSourceModes modes;
        /** The input device's name, as the plan names it. */
        private final String name;
        /** Blocks the device handed this subscriber, counted on arrival: the input's heartbeat (story 338). */
        private final AtomicLong deliveredBlocks = new AtomicLong();
        /**
         * The render drive built for this subscriber's stream, which the input meters compare with their
         * state's (ruling E201). A subscriber is constructed in the lock section of a record start, right
         * after that section's one drive build, so the epoch read here is that build's.
         */
        private final long drive;
        private volatile java.util.concurrent.Flow.Subscription subscription;
        AdditionalInputSubscriber(int source, int width, CaptureMeterSources meterSources, InputSourceModes modes,
                                  String name) {
            this.source = source;
            this.name = name;
            this.generation = meterSources.plan();
            this.availability = meterSources.availability().get(source);
            this.modes = modes;
            this.drive = audioHealth.renderDriveEpoch();
            planes = new float[width][format.bufferSize()];
            views = new float[width + 1][][];
            for (int i = 0; i <= width; i++) views[i] = java.util.Arrays.copyOf(planes, i);
        }
        /**
         * Closes this source's word once the block its device is delivering, if any, has left the tap and
         * the callback ({@link InputSourceModes#close}), with no call to the backend or the log. When
         * {@code deadline} passes with a delivery still inside its claim it closes nothing and returns true:
         * no later claim of this source succeeds, and {@link #closeTheWordAfterTheWait()} decides, under
         * the graph lock, whether that delivery is left behind.
         *
         * @return whether the wait passed with a claim held
         */
        boolean deactivate(long deadline) {
            return !modes.close(source, deadline);
        }
        /**
         * After a wait that passed with a claim held ({@link #deactivate(long)}), under the graph lock:
         * closes this source's word and tells, in that one atomic step, whether the delivery is still inside
         * its claim ({@link InputSourceModes#closeAfterTheWait}). If it is, it is left behind: the close
         * makes the input meters refuse the input devices beside the stream in the same hold of the lock,
         * before anything else, then cancels the subscription ({@link #cancelSubscription()}) and warns, so
         * nothing more of that delivery shows on the stopped stream's meters or, through the clip latch and
         * routing flag a newer build takes over, on a newer stream's (ruling E205). If it is not, the
         * delivery ended while the close waited for the lock: it is not left behind and draws no warning,
         * and it was measured as the closed stream's last block, except what it wrote after the same close
         * left an earlier device's delivery behind, which the meters refused, as they refuse every input
         * device beside the stream from then on.
         *
         * @return whether the delivery is left behind
         */
        boolean closeTheWordAfterTheWait() {
            return modes.closeAfterTheWait(source);
        }
        /** Cancels the subscription, once this source's word is closed. */
        void cancelSubscription() {
            java.util.concurrent.Flow.Subscription current = subscription;
            if (current != null) current.cancel();
        }
        @Override public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
            this.subscription = subscription;
            if (modes.states().get(source) == SOURCE_CLOSED) subscription.cancel(); else subscription.request(Long.MAX_VALUE);
        }
        /**
         * Delivers only under the {@code LIVE -> DELIVERING} claim: a block that arrives while the word is not
         * {@code SOURCE_LIVE} (clocked silent, closed, or another claim in flight) is dropped, and a terminal
         * signal that lands during the claim is completed by the {@code finally} release, so the output
         * callback clocks this source only after the block has left its callback.
         */
        AudioEngine owner() {
            return AudioEngine.this;
        }
        /** Whether this subscriber's plan is current and its publisher still owns its source. */
        boolean isLive() {
            int state = modes.states().get(source);
            return captureRoutingPlan == generation && (state == SOURCE_LIVE || state == SOURCE_DELIVERING);
        }
        @Override public void onNext(com.benesquivelmusic.daw.sdk.audio.AudioBlock block) {
            deliveredBlocks.incrementAndGet();
            if (captureRoutingPlan != generation || !modes.claim(source)) return;
            try {
                int frames = Math.min(block.frames(), planes[0].length);
                for (int ch = 0; ch < planes.length; ch++) {
                    for (int f = 0; f < frames; f++) planes[ch][f] = ch < block.channels() ? block.samples()[f * block.channels() + ch] : 0f;
                }
                float[][] delivered = views[Math.min(block.channels(), planes.length)];
                if (captureRoutingPlan != generation) return;
                tapInputSource(source, drive, delivered, frames);
                RecordingCallback[] callbacks = additionalRecordingCallbacks;
                if (captureRoutingPlan == generation && source - 1 < callbacks.length)
                    callbacks[source - 1].onAudioCaptured(delivered, block.frames());
            } finally {
                modes.release(source);
            }
        }
        /**
         * A dead sibling's tracks continue on the output clock: its callback moves onto it as
         * zero-width blocks, which the flush flags and warns once per track. The move is one CAS on
         * {@code modes} ({@link InputSourceModes#handOff}), or, while a block is being delivered, a request
         * that {@link #onNext}'s release completes; {@code handOff} refuses a word whose handoff is already requested or done, or that is closed, so
         * only the first terminal signal of this plan's live source counts.
         */
        private boolean terminateInputSource() {
            if (captureRoutingPlan != generation || !modes.handOff(source)) return false;
            availability.markUnavailable();
            return true;
        }
        @Override public void onError(Throwable error) {
            if (terminateInputSource()) LOG.log(Level.WARNING, "Input stream failed", error);
        }
        @Override public void onComplete() { terminateInputSource(); }
        /** A block the publisher dropped for this subscriber, counted while it is live (story 338, ruling E208). */
        @Override public void inputBlockDropped(com.benesquivelmusic.daw.sdk.audio.AudioBlock block) {
            if (isLive()) noteCapturedInputBlockLost();
        }
    }

    /** Device identity of the tracked stream (the winning rung's device). */
    private volatile DeviceId openDevice;

    /**
     * The stream this engine last opened, or {@code null} before the first
     * open. Written only inside {@link #lifecycleLock}, before the stream
     * reads as open, and replaced only by a later open's: it stays after the
     * stream closes or fails to start.
     */
    private volatile OpenedStream lastOpenedStream;

    /** The serial of {@link #lastOpenedStream}'s latest open; guarded by {@link #lifecycleLock}. */
    private long openedStreamSerial;

    /** Negotiated SDK format the tracked stream was actually opened with. */
    private volatile com.benesquivelmusic.daw.sdk.audio.AudioFormat openSdkFormat;

    /** Render pump of the open stream; non-null only while RUNNING. */
    private volatile EngineStreamPump pump;

    /**
     * The subscribers of the inputs opened beside the stream, for
     * {@link #captureInputs()}: replaced, never mutated, in the subscribe
     * loop of a record start and emptied when the inputs close, so a reader
     * on any thread never iterates the engine's own lists.
     */
    private volatile AdditionalInputSubscriber[] liveInputSubscribers = new AdditionalInputSubscriber[0];

    /**
     * Render thread only: the block {@link #processBlock} is rendering has
     * no captured input block behind it while the stream's input is live
     * (story 338, amendment A6). The pump sets it before {@code processBlock}
     * and clears it after; the take's capture callback reads it inside, on
     * the same thread. A plain field: it never crosses a thread.
     */
    private boolean capturedInputStarved;

    /** The engine's own input-halt counter source (story 338, rulings E11 and E15). */
    private final InputStallLedger inputStallLedger = new InputStallLedger();

    /** Captured input blocks lost before the capture ring, for the engine's life. */
    private final CapturedInputLoss capturedInputLoss = new CapturedInputLoss();

    /**
     * Notified whenever an open COMPLETES, with the rung that actually won
     * (story 316 review). See {@link StreamOpenListener}; {@code null} when
     * nothing is listening.
     */
    private volatile StreamOpenListener streamOpenListener;

    /**
     * Exact failed stream-start invocations paired with the endpoint and
     * START/RESUME operation captured under {@link #lifecycleLock}. This is
     * lifecycle/reporting state only, never read by the real-time path.
     *
     * <p>The context is scoped to the lifecycle caller's thread and matched by
     * throwable identity: the engine rethrows the backend/publisher's original
     * failure object unchanged, and the app hands that same object back through
     * {@link #takeFailedStreamStart(Throwable)}. Thread confinement prevents
     * concurrent lifecycle callers from overwriting one another; active-frame
     * stacking preserves an outer failure across same-thread announcement
     * re-entry, and consume-on-read plus clearing at each new top-level start
     * prevents a backend that reuses one exception instance from reviving stale
     * attribution.</p>
     */
    private static final int MAX_COMPLETED_STREAM_START_CONTEXTS = 16;

    private final ThreadLocal<FailedStreamStartContexts> failedStreamStartContexts =
            ThreadLocal.withInitial(FailedStreamStartContexts::new);

    /**
     * Lifecycle state of the backend audio stream (story 315 review). One
     * volatile field replaces the former {@code streamOpen}/{@code streamPaused}
     * pair so a stopped-but-unreleasable stream can be told apart from a
     * paused one.
     *
     * <p>Transitions, and what each does to the transport's RT-clock claim
     * ({@link Transport#setRealTimeClockActive(boolean)}):</p>
     * <ul>
     *   <li>{@code CLOSED → RUNNING}: a ladder rung's {@code open} succeeded;
     *       the claim is taken <em>before</em> the render pump starts (the
     *       pump may call {@link #processBlock} before the start call
     *       returns).</li>
     *   <li>{@code RUNNING → CLOSED} / {@code RUNNING → RELEASE_PENDING} on a
     *       start failure: the claim is released (draining any seek queued in
     *       the window), then the handle is closed — {@code CLOSED} if that
     *       close succeeded AND actually gave the handle back,
     *       {@code RELEASE_PENDING} if it failed, if it was DEFERRED because
     *       the backend's control panel is open (see
     *       {@link #beginControlPanelSession(AudioBackend)}), or if the close
     *       RETURNED with the backend still holding the handle
     *       ({@link AudioBackend#isReleasePending()} — see
     *       {@link #releaseDeferredBy(AudioBackend)}).</li>
     *   <li>{@code RUNNING → PAUSED} ({@link #pauseAudioOutput()}): releases
     *       the claim. {@code PAUSED → RUNNING} ({@link #startAudioOutput()}):
     *       claims before the pump start; a failed resume returns to
     *       {@code PAUSED} and releases.</li>
     *   <li>{@code RUNNING|PAUSED|RELEASE_PENDING → CLOSED}
     *       ({@link #stopAudioOutput()}, close succeeded): releases the claim.
     *       {@code RUNNING|PAUSED → RELEASE_PENDING}: releases the claim, in
     *       three cases, all of them past a CONFIRMED render-pump exit — the
     *       close FAILED, the close was DEFERRED because the backend's
     *       control panel is open, or the close RETURNED and the BACKEND
     *       reported the release deferred
     *       ({@link AudioBackend#isReleasePending()}). When the bounded
     *       join does NOT confirm the exit, NO close is attempted at all:
     *       {@link #stopAudioOutputLocked} returns early on
     *       {@code !stopPump()}, ahead of both the clock release and any
     *       {@code close()}, so the state and the claim are preserved
     *       untouched for a later retry.</li>
     *   <li>{@code RUNNING → RELEASE_PENDING} ({@link #stop()}): another
     *       way into that state, and the one that attempts no close either.
     *       {@link #stopLocked(PendingAnnouncements)} quiesces the pump,
     *       releases the claim and leaves the handle with the backend for a
     *       later release — and it does so even when its OWN bounded join
     *       timed out, which is why {@code RELEASE_PENDING} alone is not
     *       proof the pump has exited. See {@link StreamState#RELEASE_PENDING}
     *       and {@link #drainDeferredHandleRelease()}, which re-joins rather
     *       than trusting the state.</li>
     *   <li>{@code RELEASE_PENDING → CLOSED} ({@link #startAudioOutput()}
     *       retrying the close before a fresh open, or
     *       {@link #endControlPanelSession(AudioBackend)} draining a close it
     *       deferred): the claim is already released; nothing changes until
     *       the fresh stream starts.</li>
     *   <li>{@code RUNNING|PAUSED|RELEASE_PENDING → CLOSED}
     *       ({@link #setStreamingProvision(StreamingProvision)} re-pointing
     *       the engine at a provision that no longer carries the tracked
     *       backend instance): reached only when the outgoing backend's handle
     *       actually CLOSES. Four things refuse the whole swap instead, with
     *       an {@link AudioBackendException} — an unconfirmed render-pump
     *       exit (story 316 review: nothing is touched, so the state AND the
     *       claim stay exactly as they were rather than close a backend a
     *       live thread may still be inside), an open control panel on the
     *       outgoing backend, a close that FAILED, and a close that RETURNED
     *       with the release deferred by the backend itself
     *       ({@link AudioBackend#isReleasePending()}). The latter three leave
     *       {@code RELEASE_PENDING} with that backend still tracked, so the
     *       engine keeps its retry path; all four are retryable. The claim
     *       is released the moment the pump's exit is CONFIRMED — so on those
     *       three refusal paths exactly as on the success path, since a
     *       confirmed exit means nothing is driving the transport any
     *       more.</li>
     * </ul>
     */
    private enum StreamState {
        /** No backend stream handle is held. */
        CLOSED,
        /**
         * The stream is open and started (or being started): the callback may
         * call {@link #processBlock(float[][], float[][], int)}, and the RT
         * clock is claimed.
         */
        RUNNING,
        /**
         * The stream is open but stopped via {@link #pauseAudioOutput()};
         * resumable, clock released.
         */
        PAUSED,
        /**
         * The stream is stopped but the backend still owns the handle. Four
         * ways in, and they are worth telling apart because only the first
         * three imply the pump is confirmed gone:
         * <ul>
         *   <li>a close was attempted after a CONFIRMED join and FAILED
         *       ({@link #stopAudioOutputLocked},
         *       {@link #abandonStreamOnOutgoingBackend}), or the pump start
         *       failed and its unwind's close failed
         *       ({@link #startOpenedStream});</li>
         *   <li>that same close was DEFERRED rather than attempted, because
         *       the backend's native control panel is open (see
         *       {@link #beginControlPanelSession(AudioBackend)});</li>
         *   <li>that close WAS attempted, it RETURNED NORMALLY, and the
         *       BACKEND then reported that it had not actually given the
         *       handle back ({@link AudioBackend#isReleasePending()},
         *       consulted through {@link #releaseDeferredBy(AudioBackend)}).
         *       This is the ASIO case: {@code AsioBackend} DEFERS the release
         *       of its driver shim while the asio-control thread is still
         *       executing a call the host abandoned, so the shim keeps its
         *       ownership claim while the Java-side fields the close cleared
         *       let {@code close()} return normally. A close that returns is
         *       therefore NOT proof of a release, and reading it as one would
         *       point the engine's next open at a device the driver may still
         *       be holding (story 316 re-review);</li>
         *   <li>{@link #stopLocked(PendingAnnouncements)} quiesced a
         *       {@code RUNNING} stream on {@link #stop()} and left the handle
         *       for a later release WITHOUT attempting a close — and it does
         *       so even when its own bounded join timed out, so this state
         *       alone is NOT proof that the render pump has exited. Anything
         *       about to close the retained handle must re-confirm that
         *       itself; see {@link #stopPump()}.</li>
         * </ul>
         * The clock is released in all four; the handle must be released by
         * a later close retry before any new stream can be opened. Not
         * resumable, and not reported by {@link #isStreamOpen()} — to
         * callers, output is simply stopped; the retained handle is the
         * engine's own business.
         *
         * <p>{@code openBackend} names the backend still holding it, and that
         * is what makes the retry possible: the engine retries the close
         * before the next open ({@link #releaseRetainedStreamHandle}), on the
         * next {@link #stopAudioOutput()}, and — for a panel-deferred close —
         * from {@link #endControlPanelSession(AudioBackend)}. Every path that
         * would otherwise DROP that tracking is therefore a refusal instead,
         * because a forgotten unreleasable handle means the next open puts a
         * second backend on the same device.</p>
         */
        RELEASE_PENDING
    }

    // Audio output stream state
    private volatile StreamState streamState = StreamState.CLOSED;

    /**
     * The backend whose native control panel is open right now, or
     * {@code null} — the engine-side half of the control-panel guard.
     *
     * <p>Written only inside {@link #lifecycleLock}, by
     * {@link #beginControlPanelSession(AudioBackend)} and
     * {@link #endControlPanelSession(AudioBackend)}; read only inside it too,
     * through {@link #controlPanelOpenOn(AudioBackend)}. {@code volatile}
     * anyway, so a reader added outside the lock cannot observe a stale
     * registration — the field's whole purpose is to be checked before a
     * close, and a missed registration is the failure mode it exists to
     * prevent.</p>
     *
     * <p>At most ONE session at a time: the application controller serializes
     * panel launches against each other with its own lock, so this is a
     * single slot rather than a set.</p>
     */
    private volatile AudioBackend controlPanelBackend;

    // Unified per-block render pipeline shared by live playback and offline
    // export. Owns the pre-allocated mix, per-track, and return-bus buffers.
    private RenderPipeline renderPipeline;

    // MIDI track renderer for SoundFont synthesis (volatile for safe stop() from UI thread)
    private volatile MidiTrackRenderer midiTrackRenderer;

    // The whole transport/mixer/tracks project graph is published to the
    // audio thread as ONE volatile store of an immutable record (story 314
    // review). Three separate volatile fields allowed processBlock to read
    // the OLD transport (playbackActive gate) alongside the NEW tracks and
    // mixer mid-publish — a hybrid graph. One field makes that impossible.
    private volatile EngineGraph graph = EngineGraph.EMPTY;

    // Serializes the graph mutators (setGraph / setTracks) so concurrent
    // read-modify-writes cannot lose an update. The RT read path NEVER
    // touches this lock — processBlock reads the volatile graph field only.
    private final Object graphLock = new Object();

    /**
     * Serializes the backend-stream lifecycle transition (story 316
     * re-review). The {@code streamState} / {@code openBackend} /
     * {@code openDevice} / {@code openSdkFormat} / {@code pump} quintet is a
     * multi-step STATE MACHINE, not five independent facts: an open reads the
     * state, retries a join, releases a retained handle, walks the ladder,
     * stores four fields and starts a thread. {@code volatile} gives each
     * field visibility and gives that sequence no atomicity at all — two
     * callers could both observe {@link StreamState#CLOSED}, open two
     * different rungs, overwrite each other's {@code openBackend} and
     * {@code pump}, and leave one stream orphaned on a device nobody will
     * ever close again. That race is reachable in production: a plain Play
     * calls {@link #startAudioOutput()} straight from the FX thread while the
     * application's audio controller drives the same methods from its
     * device-event and format-change workers.
     *
     * <h2>What it guards</h2>
     * <p>Fifteen public methods take it (the {@code startAudioInputOutput}
     * overloads counted once), in three shapes.</p>
     * <p>NINE read-then-write the quintet and delegate to {@code …Locked}
     * bodies that hold the whole transition: {@link #start()},
     * {@link #stop()}, {@link #setStreamingProvision(StreamingProvision)},
     * {@link #startAudioOutput()}, {@link #startAudioOutputOwned(Object)},
     * {@link #startAudioInputOutput()}, {@link #stopAudioOutput()},
     * {@link #stopOwnedAudioStream(Object)} and
     * {@link #pauseAudioOutput()}.</p>
     * <p>ONE takes it with {@link ReentrantLock#tryLock()} and never waits for
     * it: {@link #closeHaltedStream()}, the halt's own close, which the
     * application calls from the JavaFX application thread (story 337,
     * ruling E69). When another lifecycle step holds the lock it answers
     * {@link HaltedStreamClose#LIFECYCLE_BUSY} at once and the caller asks
     * again on its next frame; when it gets the lock it delegates to
     * {@code closeHaltedStreamLocked} like the nine above. Every other
     * acquisition waits.</p>
     * <p>Five take it around an INLINE body and have no {@code …Locked}
     * method of their own — {@link #setFormat(AudioFormat)},
     * {@link #setEngineSettings(AudioEngineSettings)},
     * {@link #beginControlPanelSession(AudioBackend)} and
     * {@link #endControlPanelSession(AudioBackend)}, plus {@link #shutdown()},
     * which marks the engine terminal before calling {@code stopLocked}.
     * The first two are here
     * because each is a read-then-write (a running check, then a store) over
     * a field the locked open path consumes; see their own javadoc. The
     * control-panel pair is here for a different reason: the registration it
     * publishes is what FIVE of the six engine-owned closes consult before
     * freeing a handle — the sixth is this class's own drain; see
     * {@link #beginControlPanelSession(AudioBackend)} for the split — so
     * taking it with a bare volatile store would let a close that
     * is ALREADY inside {@code backend.close()} race the registration instead
     * of being waited for. Anything that reasons about this lock from the
     * {@code …Locked} NAMING alone will miss these methods, which is why
     * {@code AudioEngineLifecycleLockContractTest} derives its root set from
     * the lock ACQUISITION in the bytecode instead.</p>
     * <p>The control-panel pair also fixes a LOCK ORDER, and it is NOT the
     * only pair reached from inside an application monitor: the controller's
     * {@code synchronized} {@code applyConfiguration}, and the
     * {@code performFormatChangeReopen} it shares its predicate with, both
     * reach {@link #setFormat(AudioFormat)} — and {@code applyConfiguration}
     * also {@link #setEngineSettings(AudioEngineSettings)} — with that
     * monitor
     * held, so [controller&nbsp;monitor → this&nbsp;lock] is an established
     * edge rather than one the panel pair introduces. The panel pair
     * deliberately does NOT take it: the controller calls both from its
     * {@code runControlPanel}, under its own {@code controlPanelLock} and
     * with the monitor released, because
     * {@link #endControlPanelSession(AudioBackend)} drains a close and can
     * therefore hold this lock for as long as a native teardown takes.</p>
     * <p>What makes that edge sound wherever it IS taken is the rule the
     * next section states, and the rule is narrower than "nothing outward
     * runs while this lock is held" — which an earlier revision of this
     * paragraph asserted, and which was never true. The accurate rule is
     * that no APPLICATION CALLBACK runs under this lock: the three seams
     * that reach application-registered code are deferred on a
     * {@link PendingAnnouncements}, while SDK extension points and untimed
     * native downcalls run under it DELIBERATELY, are catalogued below, and
     * are priced in the blocking budget. {@code endControlPanelSession}
     * itself is one of them — it reaches {@link #stopPump()} and
     * {@code close()} on the retained handle — and
     * {@code AudioEngineLifecycleLockContractTest} allow-lists
     * {@link AudioBackend} on its own grounds, which predate this drain:
     * "the SDK backend contract — driver code, not application code.
     * Bounded rather than deferred". A maintainer who
     * "restored" the absolute as written would have to delete that drain,
     * turning the panel deferral back into the leak the drain exists to
     * prevent. What these two methods may never gain is an APPLICATION
     * callback, on pain of closing the cycle.</p>
     * <p>{@link #setGraph(Transport, Mixer, List)} is NOT on this lock; it
     * has its own ({@link #graphLock}), and defers its outward calls with the
     * same {@link PendingAnnouncements} mechanism.</p>
     * <p>The RT path is untouched:
     * {@link #processBlock(float[][], float[][], int)} still reads those
     * fields volatilely and acquires nothing, so this lock can never be
     * contended by — or block — the render thread.</p>
     *
     * <h2>Internal call graph (and why the lock is REENTRANT)</h2>
     * <pre>
     * startAudioOutput      → startAudioOutputLocked
     *                           → requireQuiescedPump  → stopPump
     *                           → resumeAudioOutputLocked → startLocked
     *                           → releaseRetainedStreamHandle
     *                           → startLocked → stopPump
     *                           → openLadder → startOpenedStream
     * startAudioInputOutput → startAudioInputOutputLocked
     *                           → stopAudioOutputLocked → stopPump
     *                           → startAudioOutputLocked (as above)
     * stopAudioOutput       → stopAudioOutputLocked → stopPump
     * closeHaltedStream     → closeHaltedStreamLocked (tryLock; never waits)
     *                           → stopAudioOutputLocked → stopPump
     * pauseAudioOutput      → pauseAudioOutputLocked → stopPump
     * setStreamingProvision → setStreamingProvisionLocked
     *                           → abandonStreamOnOutgoingBackend → stopPump
     * start                 → startLocked → stopPump
     * stop                  → stopLocked  → stopPump
     * beginControlPanelSession → (inline field store only)
     * endControlPanelSession   → drainDeferredHandleRelease → stopPump
     * </pre>
     * <p>No internal path calls a PUBLIC wrapper, so every nesting above sits
     * inside ONE acquisition. {@link ReentrantLock} rather than a bare
     * monitor for two reasons — try/finally makes each critical section's
     * extent explicit at the call site, and
     * {@link ReentrantLock#isHeldByCurrentThread()} lets
     * {@link PendingAnnouncements#deliver()} verify the
     * deliver-outside-the-lock invariant.
     * Re-entrancy is no longer LOAD-BEARING: it used to be, because the
     * RT-clock release ran inline and fired the transport's change listeners
     * on this very thread, so a listener that called back into a lifecycle
     * method would have self-deadlocked on a non-reentrant lock. That release
     * is now deferred with the rest (see below), which removes the re-entry
     * rather than tolerating it.</p>
     *
     * <h2>What must NOT happen while it is held</h2>
     * <ol>
     *   <li><strong>No application callback.</strong> The hazard is always
     *       the same shape: the app layer's audio controller binds device
     *       events from a {@code synchronized} method while that same
     *       monitor's reconfigure path calls this engine's lifecycle methods,
     *       so ANY outward call under this lock gives one thread [lifecycle →
     *       controller] and the other [controller → lifecycle], a textbook
     *       inversion. THREE seams reach APPLICATION-REGISTERED code, and all
     *       three are RECORDED on a {@link PendingAnnouncements} inside the
     *       critical section and delivered by the public wrapper after the
     *       unlock (which also keeps a {@code BLOCK}-strategy event bus from
     *       parking a lifecycle thread here indefinitely). Enumerated, with
     *       the disposition of each:
     *       <ol>
     *         <li>{@link StreamOpenListener} — goes straight into the app
     *             layer. Recorded by
     *             {@link PendingAnnouncements#streamOpened}, delivered by
     *             {@link #notifyStreamOpened}. DEFERRED.</li>
     *         <li>The failed hops' {@link BackendFallbackEvent}s — go to the
     *             {@code EventBus}, whose subscribers are app-layer. Recorded
     *             by {@link PendingAnnouncements#fallbacks}, delivered by
     *             {@link #publishFallbackEvents}. DEFERRED.</li>
     *         <li>The transport's RT-clock RELEASE (story 316 re-review — the
     *             seam this bullet used to deny existed).
     *             {@link Transport#setRealTimeClockActive(boolean)} with
     *             {@code false} drains a queued seek inline and fires the
     *             transport's {@link Transport.ChangeKind#POSITION}
     *             observers, which are arbitrary app-registered consumers.
     *             Recorded by {@link #recordClockRelease}, delivered by
     *             {@link #deliverClockRelease}. DEFERRED.</li>
     *       </ol>
     *       Other calls DO leave this class without being application
     *       callbacks, and stay inside deliberately. The ones known as of
     *       this change are catalogued below with the disposition of each.
     *       Read the catalogue as a RECORD, not as a closure: it is prose, it
     *       has been wrong before in both directions (it has named a seam
     *       that does not exist — the pump's construction, seam (2) — and
     *       omitted one that does — the pump's subscription cancel, seam (7))
     *       and nothing keeps it complete across the next edit. The
     *       MECHANICAL guarantee is narrower and does not rot:
     *       {@code AudioEngineLifecycleLockContractTest} fails the BUILD for
     *       any call this class's own lock-held code makes to a type that is
     *       neither on its allow-list nor named in its {@code EXCEPTIONS}
     *       with a written reason, so a novel outward call written directly
     *       into a critical section is caught whether or not anyone updates
     *       this list. What that sentinel cannot see is a call made ONE FRAME
     *       DEEPER, inside an allow-listed collaborator — which is where
     *       every entry below that is not a bare field store actually lives.
     *       So a maintainer adding a call here owes it the RULES rather than
     *       a lookup: does it reach application-registered code (then DEFER
     *       it on a {@link PendingAnnouncements} and deliver after the
     *       unlock), does it reach an SDK extension point or an untimed
     *       native downcall (then it is unbounded by contract — price it in
     *       the budget below and say so), and does it take another lock (then
     *       name that lock, and show that nothing holding it ever waits for
     *       this one). Absence from this catalogue is not a verdict of
     *       safety:
     *       <p>The engine-owned {@link MasteringChain} preparation in
     *       {@link #startLocked()} is inward: {@code getInputChannelCount}
     *       reads a final field and {@code allocateIntermediateBuffers}
     *       sizes and publishes arrays under the chain's control monitor.
     *       Neither invokes processors, parameter commands or listeners.</p>
     *       <ol>
     *         <li>The RT-clock CLAIM ({@code setRealTimeClockActive(true)})
     *             is a bare volatile store that drains nothing and notifies
     *             nobody. INWARD in effect; proven by
     *             {@code AudioEngineLifecycleLockContractTest}, which reads
     *             the literal {@code true} out of
     *             {@link #claimTransportClock()}'s bytecode rather than
     *             trusting this sentence.</li>
     *         <li>The {@link AudioBackend} calls (open / close /
     *             negotiateFormat / supportsStreaming / isReleasePending —
     *             the last added by the story-316 re-review, which reads
     *             every close's verdict through
     *             {@link #releaseDeferredBy(AudioBackend)} — and
     *             {@code name()}, which the lock-held log lines and failure
     *             messages call and which is an SDK call like any other; see
     *             {@link #drainDeferredHandleRelease()}) are SDK DRIVER
     *             code, not application code. They cannot be deferred — the whole
     *             point of the critical section is that the ladder walk and
     *             the field stores are one transition — so they are a
     *             BLOCKING seam rather than a re-entrancy seam; and because
     *             the interface is deliberately not sealed, every one of them
     *             is unbounded by contract. Their cost is priced in the
     *             blocking budget, the next NUMBERED item of the outer list.
     *             Constructing the {@link EngineStreamPump} is NOT one of
     *             them, despite an earlier revision of this entry saying so:
     *             the constructor validates the format pair, allocates the
     *             render buffers and creates an unstarted thread, and touches
     *             the backend only to store the reference. The pump's backend
     *             contact is {@code inputBlocks().subscribe(…)} inside
     *             {@link EngineStreamPump#start()} — seam (6) — and the
     *             matching cancel on the way out — seam (7).</li>
     *         <li>{@link Mixer#prepareForPlayback(int, int)}, from
     *             {@link #startLocked()}, runs THIRD-PARTY code twice over.
     *             Its {@code recalculateDelayCompensation()} reaches
     *             {@code EffectsChain.getTotalLatencySamples()}, which calls
     *             {@code AudioProcessor.getLatencySamples()} on EVERY
     *             processor in every channel and return-bus chain; and its
     *             {@code rebindAllReflectiveParameterBindings()} re-runs
     *             {@code ReflectiveParameterBinder}'s REFLECTIVE
     *             {@code @ProcessorParam} discovery
     *             ({@code Class.getMethods()} per processor) for every
     *             channel. (The buffer allocation itself is inward — it only
     *             sizes arrays.) {@code AudioProcessor} is an SDK extension
     *             point, so a third-party plugin's {@code getLatencySamples}
     *             can block for as long as it likes, on this lock, with
     *             nothing bounding it.
     *             ACCEPTED, not deferred: the mixer must be prepared before
     *             any pump can render through it (an unprepared mixer means
     *             null scratch buffers and an NPE inside the FFM upcall), and
     *             the pump is started inside this same critical section — so
     *             moving the preparation outside it would let a concurrent
     *             open start a pump on an unprepared mixer, which is a
     *             crash rather than a stall. The same call also runs under
     *             {@link #graphLock} from {@link #handOffMixer(Mixer, Mixer)},
     *             for the same reason and with the same disposition.</li>
     *         <li>{@code Mixer.setGraphScheduler} and
     *             {@code Mixer.getGraphScheduler}, from
     *             {@link #startLocked()} and
     *             {@link #tearDownRenderCollaborators()}. INWARD: the mixer
     *             is engine-owned, and these two are a plain reference store
     *             and its identity read-back — no foreign code, no lock, no
     *             allocation, no notification. They are listed not because
     *             this catalogue is closed — it is not; see its preamble —
     *             but because a catalogue that skipped its BORING entries
     *             would teach the next reader to skip them too, and because
     *             {@code Mixer} is also the type that carries seam (3), so
     *             "it is only the mixer" is not by itself a verdict. Both
     *             call sites are already named in
     *             {@code AudioEngineLifecycleLockContractTest}'s
     *             {@code EXCEPTIONS}; this bullet is what that catalogue
     *             points at.</li>
     *         <li>{@link MidiTrackRenderer}'s CONSTRUCTION in
     *             {@link #startLocked()} and its {@code close()} from
     *             {@link #tearDownRenderCollaborators()}. The class is
     *             engine-owned, but its {@code close()} walks every per-track
     *             {@code SoundFontRenderer}, which is an SDK EXTENSION POINT
     *             ({@code com.benesquivelmusic.daw.sdk.midi.SoundFontRenderer}),
     *             and the in-tree implementations reach native teardown:
     *             {@code FluidSynthRenderer.close()} issues
     *             {@code fluid_synth_system_reset}, {@code delete_fluid_synth}
     *             and {@code delete_fluid_settings} as UNTIMED FFM downcalls
     *             and closes the render {@link java.lang.foreign.Arena}, and
     *             {@code JavaSoundRenderer.close()} closes a
     *             {@code javax.sound.midi.Synthesizer}. That is the SAME
     *             CATEGORY as seam (3) — unbounded, third-party-implementable
     *             code running under this lock — and it belongs in the budget
     *             below, where it now is. The construction side is cheaper
     *             but not free: {@code MidiTrackRenderer}'s constructor
     *             builds a {@code FluidSynthBindings}, which LOADS the native
     *             FluidSynth library through {@code NativeLibraryLoader} and
     *             binds its symbols — a filesystem and dynamic-loader hit,
     *             cheap only once the OS has the image cached.
     *             ACCEPTED, not deferred, and the deferral this class already
     *             owns does NOT cover it:
     *             {@link #collaboratorTeardownDeferred} defers the teardown
     *             along a DIFFERENT axis (until the pump's exit is CONFIRMED)
     *             and drains it from {@link #stopPump()}, which is itself
     *             only ever reached with this lock held — so reusing that
     *             path moves the call in TIME, never OUTSIDE the critical
     *             section. Moving it outside would require the teardown to
     *             clear {@code midiTrackRenderer}, {@code graphScheduler} and
     *             {@code workerPool} only when a concurrent
     *             {@link #startLocked()} had not already replaced them —
     *             identity or epoch machinery this class does not have, and
     *             that a documentation pass must not invent.</li>
     *         <li>{@link EngineStreamPump#start()}, from
     *             {@code startOpenedStream} and
     *             {@code resumeAudioOutputLocked}, executes
     *             {@code backend.inputBlocks().subscribe(new InputSubscriber())}.
     *             The subscriber is ENGINE-INTERNAL — no application code is
     *             registered on it — but the subscribe is a SECOND LOCK taken
     *             under this one: the production publishers are
     *             {@link java.util.concurrent.SubmissionPublisher}s (via the
     *             SDK's {@code AudioBackendSupport}), and its
     *             {@code subscribe} acquires the publisher's OWN
     *             {@link ReentrantLock} for the whole registration. What it
     *             does NOT do is run the subscriber's
     *             {@code onSubscribe(Flow.Subscription)} on this thread —
     *             that call is handed to the publisher's executor
     *             ({@code ForkJoinPool.commonPool()} by default) and arrives
     *             asynchronously, which is precisely the race
     *             {@code EngineStreamPump.InputSubscriber.onSubscribe}
     *             defends against. Only the {@code Executor.execute} handoff
     *             happens inline, with both locks held. No inversion exists
     *             today — nothing that holds a publisher's lock ever waits
     *             for this one; a publisher's drop handler runs engine code
     *             under its lock, the two capture subscribers'
     *             {@code inputBlockDropped}, and that code takes no lock (a
     *             volatile read and an {@code AtomicLong} increment, story
     *             338, ruling E208) — but {@link AudioBackend#inputBlocks()} is a
     *             third-party-implementable seam, so a custom
     *             {@link java.util.concurrent.Flow.Publisher} could block, or
     *             take further locks, right here. INWARD BY CONVENTION rather
     *             than inward by proof, which is why it carries an entry of
     *             its own rather than being folded into seam (2): the
     *             subscribe happens in {@code start()}, and the pump's
     *             CONSTRUCTOR makes no backend call at all — it validates the
     *             format pair, allocates the render buffers and creates an
     *             unstarted thread — so nothing else here would cover it.</li>
     *         <li>{@link EngineStreamPump#stop()}, from {@link #stopPump()},
     *             CANCELS that same subscription: its
     *             {@code cancelInputSubscription()} calls
     *             {@link java.util.concurrent.Flow.Subscription#cancel()} on
     *             a subscription object the BACKEND's publisher handed out,
     *             so the code that runs is the publisher's, not the engine's
     *             — the mirror image of seam (6), and unbounded for the same
     *             reason. For the production
     *             {@link java.util.concurrent.SubmissionPublisher} it is the
     *             JDK's own buffered-subscription teardown; for a custom
     *             {@link AudioBackend#inputBlocks()} it is whatever that
     *             implementation makes it. Unlike the subscribe it cannot
     *             even fail loudly: {@code EngineStreamPump.cancelQuietly}
     *             logs and swallows a throwing cancel, because the stop paths
     *             that reach it must never throw. ACCEPTED, not deferred — it
     *             runs BEFORE the bounded join in the same {@code stop()}, so
     *             the upstream stops delivering into a pump that is on its
     *             way out rather than after it is already gone, and a
     *             confirmed join is what lets the caller close that backend.
     *             Only the JOIN is priced as item (1) of the budget below;
     *             the cancel is priced with seam (6)'s publisher contact,
     *             which it is the other half of.</li>
     *         <li>The engine's {@link AudioHealthRecord} (story 337): its
     *             {@code attachBackendCounters} at a stream open (the first
     *             statement inside {@link #startOpenedStream}'s unwound
     *             region) and at a retained failed hop (after the hop is
     *             tracked), its {@code detachBackendCounters} in
     *             {@link #clearOpenStream()} (after the stream is
     *             forgotten), its {@code attachInputCounters} right after
     *             each input device opened beside the stream returns from
     *             {@code openInput} and its {@code detachInputCounters} in
     *             {@link #closeAdditionalInputs()} once that device's close
     *             released (story 337, rulings E4, E78 and E86), and — one
     *             frame deeper — the
     *             lane claims and retires of the pump's construction and
     *             confirmed {@code stop()} and of the worker pool's
     *             construction and {@code close()}. The record is
     *             engine-owned and takes a SECOND, private monitor of its own
     *             for each of these; nothing that holds that monitor ever
     *             waits for this lock (under it the record calls the attached
     *             source's report — the fold's read of an outgoing backend's
     *             or input device's {@link AudioBackend#threadCounters()},
     *             which reads that backend's own volatiles and never takes an
     *             engine lock — and, on that source's first failure, reads the
     *             backend's name and writes one WARNING; its readers — the
     *             application's drain and xrun feed, and
     *             {@link #capturedInputBlocksLost()} and
     *             {@link #capturedInputBlocksLostAsATakeStarts()} — read
     *             volatile snapshots and never take it), so no inversion
     *             exists. Each attach reads the source's
     *             {@link AudioBackend#threadCounters()} once, to baseline the
     *             new counts: an SDK call like any other in seam (2)
     *             and priced with it. Every read goes through the record's
     *             guard, so a report that throws anything but a
     *             {@link VirtualMachineError}, or is {@code null}, counts
     *             nothing more from that source and fails no open and no
     *             close (rulings E78 and E95); a {@link VirtualMachineError}
     *             from it freezes that source and propagates, and the three
     *             sites are ordered so that it unwinds as an ordinary start
     *             failure, leaves a retained hop tracked, and leaves a
     *             released stream forgotten. At an input device's close
     *             fold it costs the one Stop, start, halt's close, provision
     *             change or shutdown that met it: that device is already
     *             closed and any open stream stays open, and the next call
     *             that closes the input devices folds the frozen device
     *             without calling its report and does with the stream what
     *             it would have done.
     *             ALLOWED in
     *             {@code AudioEngineLifecycleLockContractTest} by type.</li>
     *         <li>The engine's count of captured input blocks lost before
     *             the capture ring (story 338, ruling E25): at the same
     *             open and close sites as the record's attach and detach
     *             (the stream's in {@link #startOpenedStream} and
     *             {@link #clearOpenStream()}, each input device's in the
     *             record start and {@link #closeAdditionalInputs()}) it reads
     *             that backend's {@link AudioBackend#dropoutCounters()} once
     *             and, for the stream's own backend, its
     *             {@link AudioBackend#failedCallbackInputBlocks()} — SDK calls
     *             priced with seam (2); a report that throws anything but a
     *             {@link VirtualMachineError}, or is {@code null} or negative,
     *             changes nothing, and the next good read counts every block
     *             lost since the last good one, except after a failure at the
     *             read made as a take starts recording, whose next good read
     *             counts nothing for its gap (rulings E261 and E262); a
     *             {@link VirtualMachineError} freezes that backend's source at
     *             that count and propagates; a backend attached again while
     *             still attached is folded first and counted from the new
     *             open (story 338, ruling E214) — under a private monitor of
     *             the nested {@code CapturedInputLoss} that only these writers
     *             take, which reads no backend, allocates nothing and calls
     *             nothing that can throw inside its fold window; its reader
     *             takes no lock. ALLOWED as a nested class.</li>
     *         <li>{@link SampleRateConversionCache#invalidateAll()}, from
     *             {@link #setFormat}, takes the cache's private lock to move
     *             its generation and publish an empty table. That lock is
     *             held only to build and publish a table, calls nothing
     *             outward and takes no other lock, so nothing holding it
     *             waits for this one. ALLOWED by type.</li>
     *       </ol></li>
     *   <li><strong>How long it can block — the honest budget.</strong> Not
     *       "no unbounded wait". The general truth first, because it is the
     *       part that cannot go stale: every call this critical section makes
     *       into an SDK EXTENSION POINT, and every UNTIMED native downcall it
     *       issues, is unbounded BY CONTRACT — the interface says nothing
     *       about how long an implementation may take, so no figure derived
     *       from today's implementations bounds tomorrow's.
     *       {@link AudioBackend} is deliberately NOT sealed (see its class
     *       javadoc: {@code daw-core} contributes adapters and JPMS sealing
     *       would forbid cross-module implementors), so EVERY backend call
     *       seam (2) enumerates — the list is not restated here, because two
     *       copies of it would rot against each other — and seam
     *       (6)'s {@code inputBlocks()} are unbounded for ANY third-party
     *       backend, whatever the in-tree ones happen to cost. That includes
     *       the {@code isReleasePending()} the SDK contract REQUIRES to be
     *       cheap and non-blocking — a requirement nothing enforces, and this
     *       paragraph's whole point is that no property of today's
     *       implementations bounds tomorrow's. The same holds
     *       for {@code AudioProcessor}, {@code SoundFontRenderer} and any
     *       {@link java.util.concurrent.Flow} implementation reached through
     *       them. The figures below are what the IN-TREE implementations cost
     *       TODAY, which is worth knowing for capacity work and for triage
     *       but is not a guarantee. Three of them are unbounded even in-tree
     *       — one native (PortAudio's untimed downcalls) and two through SDK
     *       extension points ({@code AudioProcessor.getLatencySamples},
     *       {@code SoundFontRenderer.close})
     *       — and the bounded ones are bounded PER CALL, not per transition. A
     *       maintainer adding code here should assume the following worst
     *       case, and remember that the application's
     *       {@code TransportController.start()} — the Play intent handler —
     *       calls {@link #startAudioOutput()} straight from the JavaFX
     *       application thread, so every figure below is also a UI freeze:
     *       <ol>
     *         <li>{@link EngineStreamPump#stop()}'s join — 1 s, once per
     *             {@code stopPump()}. A transition can call it more than
     *             once (an open does: {@code requireQuiescedPump} and then
     *             {@code startLocked}).</li>
     *         <li>{@link #closeAdditionalInputs()}'s wait for the blocks the
     *             input devices beside the stream are delivering —
     *             {@link #INPUT_DELIVERY_WAIT_NANOS}, 1 s, once per call however
     *             many devices it closes, spent only while a delivery is inside
     *             its claim (story 338, ruling E196).</li>
     *         <li>{@code AudioWorkerPool.close()} — its per-worker join is
     *             500 ms and the joins are SEQUENTIAL, so the bound is
     *             (pool size − 1) × 500 ms, not 500 ms. With the default
     *             sizing of {@code max(1, availableProcessors − 2)} that is
     *             6.5 s on a 16-core host.</li>
     *         <li>ASIO — {@code AsioControlThread}'s 15 s budget is PER
     *             DOWNCALL. One {@code AsioBackend.open()} issues eight or
     *             more of them (list, load, buffer-size, channel counts,
     *             createBuffers, getBufferInfos, install callback, start),
     *             all inside its own {@code DRIVER_LIFECYCLE_LOCK}, and a
     *             failed open adds its rollback's. A driver that is SLOW BUT
     *             RETURNING — every call answering just inside its own
     *             budget — therefore still costs MINUTES on a single ASIO
     *             rung, and the fallback ladder may walk several rungs. A
     *             driver that WEDGES costs ONE budget, not eight: the caller
     *             whose budget expires while the downcall is still executing
     *             marks that operation abandoned, and
     *             {@code AsioControlThread.call} then refuses every further
     *             BOUNDED call on arrival while it remains outstanding
     *             ({@code isQuiesced()}), so the rest of the open and the
     *             whole of its rollback fail instantly instead of queueing
     *             behind it. {@code AsioBackend.open()} refuses on the same
     *             check, so a later rung cannot re-enter the wedge either,
     *             and the one teardown that cannot be retried — the driver
     *             shim's {@code ASIOExit} — is handed to a background
     *             executor rather than waited for here. The bound is real (a
     *             wedged driver cannot stall the application forever) but it
     *             is not a snappy one.</li>
     *         <li>{@code CallbackBackendAdapter.close()} joins its
     *             {@code native-input-drain} thread — 2 s.</li>
     *         <li>{@code JavaxSoundBackend.close()} — its bounded output
     *             drain ({@code CLOSE_DRAIN_TIMEOUT_MILLIS}, 200 ms) and its
     *             capture-thread join ({@code CAPTURE_EXIT_TIMEOUT_MILLIS},
     *             2 s), each at most once per close of the Java Sound rung,
     *             reached for example via {@link #stopAudioOutputLocked}'s
     *             {@code backend.close()} under this lock.</li>
     *         <li>PortAudio — <strong>UNBOUNDED</strong>. There is no
     *             {@code AsioControlThread} equivalent for it:
     *             {@code CallbackBackendAdapter.open} calls
     *             {@code PortAudioBackend.openStream} and
     *             {@code startStream}, which issue {@code Pa_OpenStream} and
     *             {@code Pa_StartStream} as UNTIMED FFM downcalls on the
     *             calling thread — this thread, holding this lock. A device
     *             whose driver wedges in either one stalls every lifecycle
     *             transition in the application (Play, Stop, the
     *             device-event reopen worker, shutdown) for as long as it
     *             wedges, and freezes the UI with them. The same is true of
     *             {@code Pa_StopStream} / {@code Pa_CloseStream} on the way
     *             out. This is a KNOWN, ACCEPTED hole, not an oversight; see
     *             {@code CallbackBackendAdapter}'s class javadoc for what
     *             closing it would take and why it was not done inside a
     *             review round.</li>
     *         <li>{@link Mixer#prepareForPlayback(int, int)} —
     *             <strong>UNBOUNDED</strong>, and previously described in
     *             seam (3) above without ever appearing in this budget. Its
     *             {@code recalculateDelayCompensation()} calls
     *             {@code AudioProcessor.getLatencySamples()} once per
     *             processor across every channel and return-bus chain;
     *             {@code AudioProcessor} is an SDK extension point, so a
     *             third-party plugin may take as long as it likes in a method
     *             the engine calls with this lock held. The reflective
     *             {@code @ProcessorParam} rebind in the same call is bounded
     *             only by the number of processors and the cost of
     *             {@code Class.getMethods()} per processor, which is not a
     *             figure worth quoting but is not free either.</li>
     *         <li>{@link MidiTrackRenderer}{@code .close()} from
     *             {@link #tearDownRenderCollaborators()} —
     *             <strong>UNBOUNDED</strong>. It closes every per-track
     *             {@code SoundFontRenderer}, an SDK extension point:
     *             {@code FluidSynthRenderer.close()} makes untimed FFM
     *             downcalls into FluidSynth teardown and closes the render
     *             arena, and {@code JavaSoundRenderer.close()} closes a
     *             {@code javax.sound.midi.Synthesizer} — neither has an
     *             {@code AsioControlThread}-style budget. A third-party
     *             implementation has none either. Runs on every {@code stop()}
     *             that confirms quiescence, and on the deferred drain inside
     *             {@link #stopPump()}.</li>
     *       </ol>
     *       Joining the pump here is safe because the render loop calls only
     *       {@link #processBlock(float[][], float[][], int)} and
     *       {@link #isRunning()}, neither of which touches this lock — a pump
     *       thread can never be waiting on it while a lifecycle thread waits
     *       on the pump. Waiting for an input device's delivery is safe for the
     *       same reason: that delivery takes no engine lock.</li>
     *   <li><strong>Graph lock order.</strong> Capture meter preparation,
     *       successful capture-close cleanup, routing-description refresh,
     *       the input meters' lift at every drive build
     *       ({@code liftInputMetersForTheNewDrive}) and their refusal of the
     *       input devices beside a stream whose close stopped waiting for a
     *       block ({@code refuseTheDevicesBesideTheStreamOnTheInputMeters})
     *       take {@link #graphLock} after this lock, to bind source
     *       availability and the meters' per-stream states to the currently
     *       published registry. The reverse order is forbidden. The input
     *       meters have two locks of their own, taken inside the graph lock
     *       or with no engine lock held, and a monitor's lock also under this
     *       lock alone, where a reconnect floors the meters of a stream it
     *       closes at once ({@code muteInputMetersThrough}, through
     *       {@link InputLevelMonitorRegistry#silenceAll(long)}): the order is
     *       this lock, then {@link #graphLock}, then the
     *       {@link InputLevelMonitorRegistry}'s lock (a monitor's creation, a
     *       build's lift, a refusal), then an
     *       {@link InputLevelMonitor}'s lock (an install, a clear of the clip
     *       latch, a loss's floor), which takes no other, and no path takes
     *       them in another order; the render pump and the input devices'
     *       deliveries take neither. Other lifecycle paths
     *       read {@code graph} volatilely, and {@link #setGraph(Transport, Mixer,
     *       List)} calls no lifecycle method — it reads {@code streamState}
     *       INSIDE its own monitor, through {@link #callbackIsDriving()}, and
     *       {@code graph} volatilely, and takes nothing further. Any path
     *       needing both takes this lock first.
     *       The rule for fields is one sentence, and it is the part of this
     *       bullet worth memorising: a field WRITTEN while one of the two
     *       locks is held and READ while the other is held gets no
     *       happens-before from either, so it must be {@code volatile} (or
     *       {@code final}). Every field currently in that set satisfies it —
     *       {@link #format} and {@link #graphScheduler}, written under this
     *       lock and read by {@link #handOffMixer(Mixer, Mixer)} under
     *       {@link #graphLock}, and {@code streamState}, written under this
     *       lock and read under {@link #graphLock} by
     *       {@link #setGraph(Transport, Mixer, List)} through
     *       {@link #callbackIsDriving()}. All three are declared
     *       {@code volatile}, so an earlier revision of this bullet naming
     *       only the first two and calling the set TWO was a MISCOUNT in the
     *       prose, not a missing modifier in the code and not a race. To
     *       decide whether a NEW field needs the keyword, ask the two
     *       questions the rule is made of: is it ever stored while this lock
     *       is held, and is it ever loaded while {@code graphLock} is held —
     *       INCLUDING through a helper one of the graph bodies calls, which
     *       is exactly how {@code streamState} hid.
     *       {@link #workerPool} is volatile for a DIFFERENT reason and must
     *       not be cited as evidence for this one: it is only ever touched
     *       under THIS lock, and its cross-thread reader is the lock-free
     *       {@link #getWorkerPool()}, not the graph lock. Both are valid
     *       reasons to be volatile; they are not the same reason.
     *       {@code AudioEngineLifecycleLockContractTest}'s
     *       {@code everyFieldWrittenUnderOneLockAndReadUnderTheOtherIsVolatile}
     *       mechanises PART of that rule, and the part it does not mechanise
     *       is precisely where {@code streamState} slipped through. Its WRITE
     *       side is derived from bytecode over this lock's regions AND their
     *       transitive call closure. Its READ side is not: it collects the
     *       direct {@code GETFIELD}s in three hand-listed bodies
     *       ({@code setGraph}, {@code setTracks}, {@code handOffMixer}) and
     *       does NOT follow the calls those bodies make, so a field reached
     *       through a helper is invisible to it. What the test guarantees is
     *       "no field directly read in a listed {@code graphLock} body and
     *       written under this lock is non-volatile" — real, and strictly
     *       smaller than the rule above. The remainder is a reading
     *       obligation, which is what this bullet exists to hand over.</li>
     * </ol>
     * <p>Story 326 additionally calls immutable CaptureRoutingPlan/InputRouting values,
     * their backend-only control-thread resolver, and InputLevelMonitorRegistry/InputLevelMonitor/InputSourceAvailability
     * to preallocate meter state and attach precomputed warning text. Story 338 (rulings E175,
     * E185, E201 and E205) adds three calls on the registry: {@code liftAll}, at every render drive
     * built, inside {@code synchronized (graphLock)} (this lock, then the graph lock, the order
     * {@link #closeAdditionalInputs()} takes them in), which, under the registry's own lock,
     * raises its newest built drive, iterates its map and gives each monitor whose state belongs
     * to an older drive a new per-stream state under that monitor's lock, allocating for each
     * the state, its true-peak detector and its floor record, and then raises one epoch of the
     * monitors' shared mute by an atomic maximum; {@code refuseTheDevicesBesideTheStream}, inside
     * {@code synchronized (graphLock)} too, in the same hold in which the close of the input
     * devices beside the stream, its wait for a block one of them is delivering having passed,
     * closes that device's word and finds the block still in delivery, directly after that close,
     * which, under the registry's lock, raises its refused
     * drive, iterates its map and gives each monitor a state of the same drive that refuses
     * those devices' writes under that monitor's lock, allocating for each the state and its
     * true-peak detector; and {@code silenceAll}, where a reconnect closes at once a stream it opened on
     * another device, which raises the other epoch the same way and floors the level of each
     * monitor whose state belongs to that drive or an older one under that monitor's lock. The record start also reads
     * the render-drive epoch from the {@link AudioHealthRecord} for each input device's
     * subscriber it constructs. These collaborators invoke no application listeners or UI
     * callbacks; all user warnings remain outside the lock.</p>
     * <p>Story 328: {@code stopLocked} and {@code clearOpenStream} cancel a pending
     * {@link CountInSchedule} through {@code cancelPendingCountIn()}.
     * {@link CountInSchedule#cancel()} is one volatile store and one volatile load;
     * it never runs the schedule's record start (that {@code Runnable} is the render
     * thread's alone, and only on a fire), so nothing outward happens under the lock.</p>
     * <p>Story 338: {@code startAudioOutputLocked} builds the
     * {@link OpenedStream} it publishes as {@link #lastOpenedStream()}, and
     * the allow-list admits that whole type: it is an immutable record of a
     * number, a {@link DeviceId} and a number, with no behaviour beyond its
     * accessors and the record methods, so no call on it can reach outward
     * under the lock.</p>
     */
    private final ReentrantLock lifecycleLock = new ReentrantLock();

    // Optional callback invoked from processBlock when recording is active
    private volatile RecordingCallback recordingCallback;

    /**
     * How many capture halts have begun ({@link #haltRecordingCapture()}),
     * the halt's half of the fence a capture start checks against
     * ({@link #getCaptureHaltGeneration()}). An {@link AtomicLong} rather
     * than a volatile counter: the halt is public and nothing confines it to
     * one thread, and two racing {@code ++}s on a volatile could store the
     * same value, so a halt could leave the generation where a start had
     * already read it and the start would miss it. Never read on the audio
     * thread.
     */
    private final AtomicLong captureHaltGeneration = new AtomicLong();

    // Optional performance monitor for CPU load and underrun tracking
    private volatile PerformanceMonitor performanceMonitor;

    // Optional deadline detector the render drive ticks; read by each pump at construction
    private volatile XrunDetector xrunDetector;

    // Optional per-track CPU budget enforcer for graceful degradation
    private volatile TrackCpuBudgetEnforcer cpuBudgetEnforcer;

    /**
     * Story 338, ruling E204 — the block time of the enforcer last installed by
     * {@link #setCpuBudgetEnforcer}, stored before {@link #cpuBudgetEnforcer}
     * so the drive build, which may not call the enforcer under
     * {@link #lifecycleLock}, compares it with {@link #formatBlockNanos}. Two
     * installs racing each other can leave it holding the other install's
     * block time; only the build's detach reads it, so the worst is an
     * enforcer of the drive's block time detached or one of another kept,
     * and each block's own check ({@link #processBlock}) measures no block
     * with an enforcer of another block time either way.
     */
    private volatile long cpuBudgetBlockNanos;

    /** Compare-and-set on {@link #cpuBudgetEnforcer}, so a drive build's detach never undoes a racing install. */
    private static final VarHandle CPU_BUDGET_ENFORCER;

    static {
        try {
            CPU_BUDGET_ENFORCER = MethodHandles.lookup().findVarHandle(AudioEngine.class, "cpuBudgetEnforcer",
                    TrackCpuBudgetEnforcer.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Story 338, ruling E203 — the blocks the render thread has begun: its
     * single writer stores it once per attempted render, after the running
     * check and before the block reads {@link #cpuBudgetEnforcer}; see
     * {@link #blocksBegun()}.
     */
    private volatile long blocksBegun;

    // The conversions of clip audio to the session rate (story 126). The
    // preparer below fills it ahead of playback; the render pipeline only
    // looks up, so a clip at another rate plays at its own pitch once its
    // conversion is stored and is silent until then.
    private volatile SampleRateConversionCache srcCache = new SampleRateConversionCache();

    private final PlaybackConversionPreparer playbackConversions = new PlaybackConversionPreparer(srcCache);

    // Optional registry of input-level monitors (story 137). When set, the
    // engine taps the raw input signal per armed track ahead of any
    // processing and feeds it through the track's monitor so the mixer's
    // input-meter column and the arrangement-view clip indicator stay live.
    private volatile InputLevelMonitorRegistry inputLevelMonitorRegistry;

    // The engine-owned metering tap bus (story 318, book §3.5 / §4.3): the
    // registry every output meter subscribes to. The render path reads its
    // immutable TapSnapshot once per block (one volatile load hoisted with
    // the graph) and taps nothing when the bus is unbound. Bound / unbound /
    // refreshed by the EngineBinder; closed by shutdown().
    private final MeteringTapBus meteringTapBus = new MeteringTapBus();

    // The engine's audio health record (story 337, ruling E18; book §3.2
    // channel B): one per engine, never null, never replaced — its counters
    // only grow for the engine's life and are never reset at a stream open.
    // The render drive and every pool worker record into lanes claimed from
    // it; the open backend's own thread counters are attached to it for the
    // life of each stream, and each input device opened beside the stream's
    // for that device's life (ruling E86). As built, the RECORD is per engine and the LANES
    // are what is allocated at stream open (the story's "preallocated at
    // stream open" is met by the lanes).
    private final AudioHealthRecord audioHealth = new AudioHealthRecord();

    // Metronome click-generation pipeline (story 136). All three are
    // published volatilely so the audio thread sees a consistent view
    // without locking. The router writes its side output via
    // {@link AudioBackend#writeToChannel(int, float[])} so it requires
    // the SDK backend slot above; cue-bus contributions are written to
    // the cue bus's hardware output stereo pair on the same backend.
    private volatile Metronome metronome;
    private volatile MetronomeSideOutputRouter metronomeSideOutputRouter;
    private volatile CueBusManager cueBusManager;

    /**
     * The count-in the render thread is walking, or the last one until a
     * caller clears it (story 328, book §5.6). Written on caller threads
     * only — {@link #scheduleCountIn(CountInSchedule)},
     * {@link #cancelCountIn(CountInSchedule)}, the stop and the stream close
     * — so a render thread that loaded a spent schedule can never overwrite
     * a newer one; {@link #processBlock(float[][], float[][], int, float[])}
     * loads it once per block and hands the render pipeline only a pending one.
     */
    private volatile CountInSchedule countInSchedule;

    // Multi-core graph scheduling state (story 125). The pool size is
    // locked at start(); changing it requires a stop/start cycle. The
    // scheduler is also installed on the mixer so its mixDown() path
    // dispatches independent insert chains across the worker pool.
    private volatile AudioEngineSettings engineSettings = AudioEngineSettings.defaults();

    /**
     * The parallel-dispatch pool, and the scheduler that drives it.
     *
     * <p>Both are {@code volatile} since the story-316 re-review, but NOT
     * for the same reason — a distinction that matters to whoever adds the
     * next reader. Both are WRITTEN only under {@link #lifecycleLock}:
     * {@link #startLocked()} creates them, {@link #tearDownRenderCollaborators()}
     * and {@code startLocked}'s abandon branch clear them.</p>
     *
     * <p>{@code graphScheduler} is the CROSS-LOCK one, exactly like
     * {@link #format}: {@link #handOffMixer(Mixer, Mixer)} reads it inside
     * {@link #graphLock}. Two different locks establish no happens-before
     * between the write and the read, so without {@code volatile} an
     * {@link EngineBinder} rebind could read a stale {@code null} scheduler
     * and publish a mixer with no parallel dispatch installed, or read a
     * stale reference to a scheduler whose pool {@code stop()} has already
     * closed and install THAT on the incoming mixer.</p>
     *
     * <p>{@code workerPool} is never read under {@link #graphLock} at all —
     * {@code handOffMixer} does not touch it. It is {@code volatile} for the
     * OTHER valid reason: the lock-free reader {@link #getWorkerPool()},
     * called from threads that hold neither lock. {@link #getGraphScheduler()}
     * and {@link #getActiveThreadCount()} — which the performance monitor's
     * timer thread polls — read {@code graphScheduler} the same lock-free
     * way, so it has both reasons and the pool has one.</p>
     *
     * <p>Neither field is on the RT path:
     * {@link #processBlock(float[][], float[][], int)} reads neither — it
     * reaches the scheduler only through the mixer it was installed on.</p>
     */
    private volatile AudioWorkerPool workerPool;

    /** @see #workerPool */
    private volatile AudioGraphScheduler graphScheduler;

    /**
     * Set by {@link #stop()} when it could not confirm the render pump had
     * exited, meaning the shared render collaborators — the MIDI renderer,
     * the graph scheduler and the worker pool — were RETAINED instead of torn
     * down (story 316 review). A thread already past {@code stop()}'s
     * {@code running} check and inside
     * {@link #processBlock(float[][], float[][], int)} still uses all three,
     * so closing them there would render through a closed worker pool and a
     * closed MIDI renderer.
     *
     * <p>The deferral is DRAINED at the single choke point every lifecycle
     * path funnels through, {@link #stopPump()} — on both of its
     * confirmed-quiescence returns — so the retained state cannot be owed
     * forever. {@link #start()} carries the last-resort backstop.</p>
     */
    private volatile boolean collaboratorTeardownDeferred;

    /**
     * Creates a new audio engine with the specified format.
     *
     * @param format the audio format configuration
     */
    public AudioEngine(AudioFormat format) {
        this.format = Objects.requireNonNull(format, "format must not be null");
        this.formatBlockNanos = TrackCpuBudgetEnforcer.blockBudgetNanos(format.sampleRate(), format.bufferSize());
        this.masteringChain = new MasteringChain();
        attachInputStallCounters();
    }

    /**
     * Creates a new audio engine with the specified format and engine
     * settings (story 125 — Multi-Core Parallel Audio Graph Processing).
     *
     * <p>The {@link AudioEngineSettings#workerPoolSize() worker-pool size}
     * is locked at {@link #start()} time; changing it later requires
     * stopping and restarting the engine.</p>
     *
     * @param format         the audio format configuration
     * @param engineSettings the engine settings; must not be null
     */
    public AudioEngine(AudioFormat format, AudioEngineSettings engineSettings) {
        this.format = Objects.requireNonNull(format, "format must not be null");
        this.formatBlockNanos = TrackCpuBudgetEnforcer.blockBudgetNanos(format.sampleRate(), format.bufferSize());
        this.masteringChain = new MasteringChain();
        this.engineSettings = Objects.requireNonNull(
                engineSettings, "engineSettings must not be null");
        attachInputStallCounters();
    }

    /**
     * Story 338, rulings E11 and E15: the engine's declared input stalls count as
     * input halts in its health record, once, for the engine's life — never
     * detached, so no fold, and attached before any stream exists.
     */
    private void attachInputStallCounters() {
        audioHealth.attachInputCounters(inputStallLedger, InputStallLedger::sourceName,
                inputStallLedger::counters);
    }

    /**
     * Starts the audio engine. If already running, this method is a no-op.
     *
     * <p>Pre-allocates all processing buffers so that the audio callback
     * path is allocation-free.</p>
     *
     * <p>Deferred-teardown backstop (story 316 review): a {@link #stop()}
     * that could not confirm the render pump had exited RETAINED the shared
     * render collaborators — MIDI renderer, graph scheduler, worker pool —
     * rather than close them under a thread possibly still inside
     * {@link #processBlock(float[][], float[][], int)}. Restarting over those
     * retained references would allocate fresh ones and leak them, so the
     * join is retried once here (via {@link #stopPump()}, which drains the
     * deferral when it confirms). If quiescence STILL cannot be confirmed the
     * collaborators are ABANDONED: the references are dropped without being
     * closed, and that is logged at {@link Level#SEVERE}. Leaving one worker
     * pool and one MIDI renderer to the GC is strictly safer than calling
     * {@code close()} on them under a live render thread, which would strand
     * the scheduler's in-flight tasks on a closed pool and pull the synth's
     * handle out mid-block. The retry runs BEFORE the running flag flips
     * because the drain is gated on the engine being stopped.</p>
     *
     * @return {@code true} if the engine was started, {@code false} if already running
     */
    public boolean start() {
        lifecycleLock.lock();
        try {
            return startLocked();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * The {@link #start()} transition, under {@link #lifecycleLock}. Called
     * directly — never through the public wrapper — by
     * {@link #startAudioOutputLocked(PendingAnnouncements, CaptureRequirement)} and
     * {@link #resumeAudioOutputLocked()}, which already hold the lock.
     */
    private boolean startLocked() {
        ensureNotShutdown();
        if (collaboratorTeardownDeferred) {
            stopPump(); // retry join; drains the deferral when it confirms
            if (collaboratorTeardownDeferred) {
                LOG.severe("Engine start: the render pump retained by the previous stop has"
                        + " still not exited, so the retained MIDI renderer, graph scheduler"
                        + " and worker pool are ABANDONED to the GC rather than closed —"
                        + " closing them under a live render thread would strand the"
                        + " scheduler's in-flight tasks on a closed pool and pull the synth"
                        + " handle out from under the block being rendered");
                collaboratorTeardownDeferred = false;
                midiTrackRenderer = null;
                graphScheduler = null;
                workerPool = null;
            }
        }
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        int channels = format.channels();
        int frames = format.bufferSize();

        // Pre-allocate the unified render pipeline (owns mix/track/return buffers)
        renderPipeline = new RenderPipeline(format, MAX_TRACKS, frames, audioHealth);
        renderPipeline.setSampleRateConversionCache(srcCache);
        renderPipeline.setSrcQualityTier(srcQualityTier);

        // Pre-allocate the buffer pool (8 buffers for intermediate processing)
        bufferPool = new AudioBufferPool(8, channels, frames);

        // Prepare stereo mastering scratch, including mono/wide device adaptation.
        masteringChain.allocateIntermediateBuffers(masteringChain.getInputChannelCount(), frames);

        // Pre-allocate intermediate buffers for mixer channel insert effects
        Mixer currentMixer = this.graph.mixer();
        if (currentMixer != null) {
            currentMixer.prepareForPlayback(channels, frames);
        }

        // Pre-allocate MIDI track renderer for SoundFont synthesis
        midiTrackRenderer = new MidiTrackRenderer(format.sampleRate(), frames, audioHealth);

        // Story 125: spin up the multi-core graph scheduler and install it
        // on the mixer so independent per-channel insert chains run on the
        // worker pool. A pool size of 1 is treated as a request to disable
        // parallelism — we skip pool/scheduler creation entirely so the
        // mixer falls back to its sequential mixDown path with zero
        // coordination overhead.
        AudioEngineSettings settings = this.engineSettings;
        int poolSize = settings.workerPoolSize();
        if (poolSize > 1) {
            workerPool = new AudioWorkerPool(poolSize, audioHealth);
            graphScheduler = new AudioGraphScheduler(
                    workerPool, MAX_TRACKS, settings.minParallelBlockSize());
            if (currentMixer != null) {
                currentMixer.setGraphScheduler(graphScheduler);
            }
        }

        return true;
    }

    /**
     * Stops the audio engine, first quiescing the render drive: a still
     * {@link StreamState#RUNNING} stream's pump is stopped and joined, the
     * stream is marked {@link StreamState#RELEASE_PENDING}, and the
     * transport's RT-clock claim is released (draining any queued seek).
     * If not running, this method is a no-op.
     *
     * <p>The quiesce happens BEFORE the running flag is cleared — i.e. while
     * {@link #processBlock(float[][], float[][], int)} is still legal — so a
     * pump caught mid-block finishes that block normally instead of throwing
     * on the freshly cleared flag.</p>
     *
     * <p>Why the quiesce exists (story 316 review): when an earlier
     * {@link #stopAudioOutput()} took its {@code !stopPump()} early return
     * (the bounded join timed out), the state stayed {@code RUNNING} with an
     * orphaned pump still alive. Clearing {@code running} without touching
     * that pump killed it on its next {@code processBlock}, while
     * {@link #startAudioOutput()}'s {@code state == RUNNING} early return then
     * refused to ever restart it — permanent silence behind a UI still
     * reporting RUNNING.</p>
     *
     * <p>{@link StreamState#RELEASE_PENDING} — not {@link StreamState#PAUSED}
     * — is the honest post-state: the backend handle is still held and must
     * be released before any new open, {@link #isStreamOpen()} correctly
     * reports {@code false} (output is stopped and not resumable), and
     * {@link #startAudioOutput()} already releases a retained handle and then
     * opens <em>fresh</em> through the ladder — which is exactly what a
     * caller that changed the format while stopped needs. A pause-shaped
     * PAUSED would instead resume a stream opened at the old format.</p>
     *
     * <p>Clearing {@code running} stays unconditional — it is the documented
     * mechanism by which an orphaned pump loop exits (an orphaned pump exits
     * on {@code processBlock}'s {@code false}, story 337, ruling E6, and treats
     * any throw raised while {@code !engine.isRunning()} as a lifecycle race
     * and returns quietly, ruling E7),
     * and the {@code RELEASE_PENDING} post-state is what makes the next
     * {@link #startAudioOutput()} fail LOUDLY through
     * {@link #requireQuiescedPump()} instead of wedging into silence. What is
     * NOT unconditional any more is the collaborator teardown (story 316
     * review): a thread already past the {@code running} check and inside
     * {@link #processBlock(float[][], float[][], int)} still uses the MIDI
     * renderer, the graph scheduler and the worker pool, so when the quiesce
     * could not be CONFIRMED those three are retained and
     * {@link #tearDownRenderCollaborators()} is deferred. The deferral is
     * drained at {@link #stopPump()}'s confirmed-quiescence returns — the
     * choke point every lifecycle path already funnels through — and, failing
     * that, {@link #start()} abandons them rather than restart over them.</p>
     *
     * @return {@code true} if the engine was stopped, {@code false} if already stopped
     */
    public boolean stop() {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            return stopLocked(announcements);
        } finally {
            lifecycleLock.unlock();
            announcements.deliver();
        }
    }

    /**
     * End of the engine's life (story 318): {@linkplain #stop() stops} the
     * engine if it is running, then closes the {@linkplain #meteringTapBus()
     * metering tap bus} — every subscription is disposed and the analysis
     * thread is joined with a bounded timeout. Unlike {@link #stop()} this
     * is terminal: every start path rejects further starts. The terminal
     * state and stop transition share {@code lifecycleLock}; announcements
     * and the bus close run after unlocking. Idempotent.
     *
     * <p>The bus close is in a {@code finally}: {@link #stop()} joins the
     * render pump, tears down the render collaborators and delivers
     * announcement callbacks into app code, so a failure there must not
     * strand the {@code daw-metering-analysis} thread — the one resource
     * only this method releases.</p>
     */
    public void shutdown() {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            shutdown = true;
            stopLocked(announcements);
            if (pump == null && !additionalInputs.isEmpty()) closeAdditionalInputs();
        } finally {
            lifecycleLock.unlock();
            try {
                announcements.deliver();
            } finally {
                meteringTapBus.close();
            }
        }
    }

    private void ensureNotShutdown() {
        if (shutdown) {
            throw new IllegalStateException("AudioEngine has been shut down");
        }
    }

    /**
     * The {@link #stop()} transition, under {@link #lifecycleLock} — the
     * quiesce, the state store, the clock release and the collaborator
     * teardown are ONE transition, so a concurrent open can neither observe
     * a half-stopped engine nor start a second pump over this one's join.
     *
     * @param announcements collects the RT-clock release this stop owes;
     *                      delivered by the caller after the unlock
     */
    private boolean stopLocked(PendingAnnouncements announcements) {
        if (!running.get()) {
            return false;
        }
        // Honest quiescence: with no pump reference held, no thread can be
        // inside processBlock on our behalf; otherwise only a CONFIRMED join
        // proves it.
        boolean pumpQuiesced = this.pump == null;
        if (this.openBackend != null && streamState == StreamState.RUNNING) {
            // Quiesce while processBlock is still legal (see the javadoc).
            boolean joined = stopPump();
            pumpQuiesced = joined;
            streamState = StreamState.RELEASE_PENDING;
            recordClockRelease(announcements);
            if (!joined) {
                LOG.severe("Engine stop: the render pump did not join in time and may"
                        + " still be inside processBlock — the pump reference is kept so"
                        + " the next open re-joins it instead of starting a second render"
                        + " thread; the backend handle is retained for release");
            }
        }
        if (!running.compareAndSet(true, false)) {
            return false;
        }
        // Story 328: no block will render until the next start, so a pending
        // count-in could never fire; cancel it rather than strand it.
        cancelPendingCountIn();
        if (pumpQuiesced) {
            tearDownRenderCollaborators();
        } else {
            collaboratorTeardownDeferred = true;
            LOG.severe("Engine stop: the MIDI renderer, graph scheduler and worker pool are"
                    + " RETAINED because the render pump's join was not confirmed — a thread"
                    + " already past the running check and inside processBlock would"
                    + " otherwise render through a closed worker pool and a closed MIDI"
                    + " renderer; the teardown is drained by the next confirmed stopPump()");
        }
        return true;
    }

    /**
     * Closes and forgets the render collaborators shared by every
     * {@link #processBlock(float[][], float[][], int)} call — the MIDI
     * renderer and, since story 125, the multi-core graph scheduling state.
     * The scheduler is detached from the mixer FIRST so subsequent
     * {@code mixDown} calls (e.g. via offline export) revert to the
     * single-threaded path even if the mixer reference outlives the engine
     * restart.
     *
     * <p>Extracted from {@link #stop()} (story 316 review) precisely because
     * it must be skippable there: run only once no render thread can still be
     * using these objects — inline when {@code stop()} confirmed the pump's
     * exit, else from {@link #stopPump()} when a later lifecycle call finally
     * confirms it.</p>
     */
    private void tearDownRenderCollaborators() {
        if (midiTrackRenderer != null) {
            midiTrackRenderer.close();
            midiTrackRenderer = null;
        }
        Mixer currentMixer = this.graph.mixer();
        if (currentMixer != null && currentMixer.getGraphScheduler() == graphScheduler) {
            currentMixer.setGraphScheduler(null);
        }
        graphScheduler = null;
        if (workerPool != null) {
            workerPool.close();
            workerPool = null;
        }
    }

    /**
     * Runs a teardown {@link #stop()} deferred, now that {@link #stopPump()}
     * has confirmed no thread can be inside
     * {@link #processBlock(float[][], float[][], int)} any more.
     *
     * <p>Gated on the engine being stopped so the inline call from within
     * {@code stop()} — which runs while {@code running} is still {@code true}
     * — cannot double-fire the teardown, and so a drain can never close the
     * collaborators of a RESTARTED engine.</p>
     */
    private void drainDeferredCollaboratorTeardown() {
        if (collaboratorTeardownDeferred && !running.get()) {
            collaboratorTeardownDeferred = false;
            tearDownRenderCollaborators();
        }
    }

    /**
     * Returns whether the audio engine is currently running.
     *
     * @return {@code true} if running
     */
    public boolean isRunning() {
        return running.get();
    }

    /**
     * Returns the audio format used by this engine.
     *
     * @return the audio format
     */
    public AudioFormat getFormat() {
        return format;
    }

    /**
     * Replaces the audio format. Must only be called while the engine is
     * stopped; a subsequent {@link #start()} will re-allocate buffers to
     * match the new format's channel count and buffer size.
     *
     * <p>Runs under {@link #lifecycleLock} (story 316 re-review). The body is
     * a read-then-write — the running check, the sample-rate comparison
     * against the OLD format, and the store — over a field the whole locked
     * open path consumes: {@link #startLocked()} sizes the render pipeline
     * and buffer pool from it, {@link #openLadder} builds the requested SDK
     * format from it, and the {@link EngineStreamPump} constructor shapes its
     * planes from it. Unlocked, a settings apply could store a new format
     * BETWEEN a concurrent open's ladder walk and its pump construction, and
     * the engine would render a pipeline of one shape into a stream opened
     * for another. The {@code IllegalStateException} contract is unchanged —
     * but it is now CHECKED under the lock rather than racing the
     * {@link #start()} that would invalidate it.</p>
     *
     * <p>It also refuses while the engine keeps a render pump whose exit a
     * {@link #stop()} could not confirm: it retries that join
     * ({@link #stopPump()}) and throws while the pump is still alive, before
     * it stores or invalidates anything, so no render thread is alive across
     * a format change (story 338, ruling E204).</p>
     *
     * <p>Callers that already hold the lock: none today. The lock is
     * reentrant, so a future {@code …Locked} body may call this safely; a
     * PUBLIC caller must not, since re-entering a public wrapper would defer
     * announcements while the lock is still held (which
     * {@link PendingAnnouncements#deliver()} logs at
     * {@link Level#SEVERE}).</p>
     *
     * @param format the new audio format (must not be {@code null})
     * @throws IllegalStateException if the engine is running, or a render
     *         pump whose exit a stop could not confirm is still alive after
     *         a retried join
     */
    public void setFormat(AudioFormat format) {
        long blockNanos = format == null ? 0L
                : TrackCpuBudgetEnforcer.blockBudgetNanos(format.sampleRate(), format.bufferSize());
        boolean rateChanged = false;
        lifecycleLock.lock();
        try {
            if (running.get()) {
                throw new IllegalStateException(
                        "Cannot change format while engine is running");
            }
            Objects.requireNonNull(format, "format must not be null");
            if (!stopPump()) {
                throw new IllegalStateException("Cannot change format: a render pump whose exit the last stop"
                        + " could not confirm may still be inside processBlock; retry once it exits");
            }
            rateChanged = this.format == null || this.format.sampleRate() != format.sampleRate();
            this.format = format;
            this.formatBlockNanos = blockNanos;
            // Drop every cached SRC entry when the session sample rate
            // changes — otherwise stale conversions targeting the old rate
            // would be replayed at the new rate (story 126). After the write:
            // a sweep that reads the new generation must read the new rate.
            if (rateChanged) {
                srcCache.invalidateAll();
            }
        } finally {
            lifecycleLock.unlock();
        }
        if (rateChanged) {
            preparePlaybackConversions();
        }
    }

    /**
     * Returns the engine-owned mastering stages, after mixer master inserts and before monitor gain.
     *
     * @return the live mastering chain
     */
    public MasteringChain getMasteringChain() {
        return masteringChain;
    }

    /**
     * Returns the MIDI track renderer used for SoundFont synthesis, or
     * {@code null} if the engine has not been started.
     *
     * @return the MIDI track renderer
     */
    MidiTrackRenderer getMidiTrackRenderer() {
        return midiTrackRenderer;
    }

    /**
     * Replaces the MIDI track renderer. Package-private for testing — allows
     * tests to inject a custom renderer without reflection.
     *
     * @param renderer the MIDI track renderer to use, or {@code null}
     */
    void setMidiTrackRenderer(MidiTrackRenderer renderer) {
        this.midiTrackRenderer = renderer;
    }

    /**
     * Returns the pre-allocated buffer pool, or {@code null} if the engine
     * has not been started.
     *
     * @return the buffer pool
     */
    public AudioBufferPool getBufferPool() {
        return bufferPool;
    }

    /**
     * Replaces the engine's streaming provision — the requested backend plus
     * its explicit fallback ladder (story 316). Must be called while the
     * engine is stopped.
     *
     * <p>Story 315 review, carried forward — a stream handle the engine
     * still tracks (running, paused, or RETAINED: a close that failed, a
     * close DEFERRED for an open control panel, a close the BACKEND returned
     * from without releasing, or a {@link #stop()} that
     * attempted none at all — see
     * {@link StreamState#RELEASE_PENDING}) belongs to a backend of the
     * <em>outgoing</em> provision. When the incoming provision no longer
     * carries that backend instance, this method first hands that stream
     * back: it joins the render pump, releases the transport's RT clock
     * (which drains any queued seek) and closes the handle, marking the
     * stream {@link StreamState#CLOSED} only when that close SUCCEEDED. A
     * provision that still carries the tracked instance leaves the stream
     * state untouched: a paused stream stays paused and resumable.</p>
     *
     * <p>That hand-back is refused OUTRIGHT — and with it the whole swap —
     * in four cases, all of them an {@link AudioBackendException} and all of
     * them retryable; see
     * {@link #abandonStreamOnOutgoingBackend(AudioBackend, PendingAnnouncements)}
     * for each. The render pump's exit cannot be confirmed (story 316
     * review): closing the outgoing backend under a thread possibly still
     * inside its {@code sink} / {@code awaitSinkCapacity} would race native
     * state. The backend's native control panel is open: closing its handle
     * would free the native state that modal dialog is running on. The
     * close was attempted and FAILED: an unreleasable handle is exactly the
     * case in which re-pointing the engine at another provision would let the
     * next open put a second backend on the same device, so the engine keeps
     * tracking the handle ({@link StreamState#RELEASE_PENDING}) and retries
     * the release on the next start or stop instead of abandoning it. Or the
     * close RETURNED and the backend reported the release DEFERRED
     * ({@link AudioBackend#isReleasePending()}): the handle is just as
     * retained, and reading a quiet return as a release is how an
     * {@code AsioBackend} whose driver shim queued its teardown would slip
     * past the previous case.</p>
     *
     * <p>The swap then fails WHOLE: the incoming provision is never stored,
     * the engine stays pointed at the outgoing provision, and — because the
     * controller installs the provision BEFORE closing the outgoing instances
     * — those instances stay alive too.</p>
     *
     * <p>Closing the outgoing provision's backend <em>instances</em> is the
     * caller's job — the controller owns backend lifecycles.</p>
     *
     * @param provision the new provision, or {@code null} to stream nothing
     *                  (engine-only mode)
     * @throws IllegalStateException  if the engine is currently running
     * @throws AudioBackendException  if a tracked stream must be handed back
     *                                but the render pump has not exited yet,
     *                                the outgoing backend's control panel is
     *                                open, its handle could not be
     *                                released, or its close returned with the
     *                                release still deferred; the whole swap is
     *                                aborted, unapplied and retryable
     */
    public void setStreamingProvision(StreamingProvision provision) {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            setStreamingProvisionLocked(provision, announcements);
        } finally {
            lifecycleLock.unlock();
            announcements.deliver();
        }
    }

    /**
     * The provision swap, under {@link #lifecycleLock} (story 316
     * re-review): the hand-back of a tracked stream — join, release the
     * clock, close, forget — and the store of the incoming provision must be
     * ONE transition, or a concurrent open could walk the incoming ladder
     * while the outgoing handle is still being closed, putting two backends
     * on one device.
     *
     * <p>That is also why the store is the LAST statement and is not
     * guarded: an {@link AudioBackendException} out of
     * {@link #abandonStreamOnOutgoingBackend(AudioBackend, PendingAnnouncements)}
     * — the pump is not confirmed gone, the outgoing backend's control panel
     * is open, its handle could not be released, or its close returned with
     * the release deferred — propagates straight
     * through this body, so {@code streamingProvision} is never assigned and
     * the engine stays pointed at the outgoing provision. The swap is refused
     * whole rather than applied over an unreleased handle.</p>
     *
     * @param announcements collects the RT-clock release a hand-back owes;
     *                      delivered by the caller after the unlock, on the
     *                      throwing path too
     */
    private void setStreamingProvisionLocked(StreamingProvision provision,
                                             PendingAnnouncements announcements) {
        if (running.get()) {
            throw new IllegalStateException(
                    "Cannot change streaming provision while engine is running");
        }
        if (!additionalInputs.isEmpty()) closeAdditionalInputs();
        validatedInputRoutes.clear();
        AudioBackend outgoing = this.openBackend;
        if (streamState != StreamState.CLOSED && outgoing != null
                && !ladderContains(provision, outgoing)) {
            abandonStreamOnOutgoingBackend(outgoing, announcements);
        }
        this.streamingProvision = provision;
    }

    /**
     * Returns the currently installed streaming provision, or {@code null}
     * when the engine streams nothing.
     */
    public StreamingProvision getStreamingProvision() {
        return streamingProvision;
    }

    private static boolean ladderContains(StreamingProvision provision, AudioBackend backend) {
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

    /**
     * Hands back the stream the engine still tracks on a backend that the
     * incoming provision no longer carries: joins the pump, releases the RT
     * clock, and closes the handle. Only a close that actually SUCCEEDS —
     * and that the backend does not then report as a DEFERRED release —
     * reaches {@link StreamState#CLOSED} and forgets the backend; every
     * other outcome REFUSES the swap and leaves the engine tracking the
     * outgoing handle so it can retry the release later.
     *
     * <p>Four refusals, in the order they are checked, all of them
     * {@link AudioBackendException} out of
     * {@link #setStreamingProvisionLocked(StreamingProvision, PendingAnnouncements)}
     * — which is what aborts the swap WHOLE, since the incoming provision is
     * stored only after this method returns normally:</p>
     * <ol>
     *   <li><strong>The render pump's exit cannot be confirmed</strong>
     *       (story 316 review). Nothing is closed and the state is untouched.
     *       A pump whose bounded join timed out may still be executing
     *       {@link AudioBackend#sink(AudioBlock)} or
     *       {@link AudioBackend#awaitSinkCapacity(long)} on {@code outgoing},
     *       and this method's next act would be to close exactly that
     *       backend: releasing an ASIO upcall arena and its
     *       {@code bufferSwitch} shim, a Java Sound {@code SourceDataLine},
     *       or a PortAudio stream handle underneath a live thread already
     *       inside the native call is a use-after-free, not a logged
     *       inconvenience. Aborting instead leaves the outgoing handle open
     *       and the engine still pointed at it, so a later retry can join
     *       first — the pump reference is deliberately kept (exactly what
     *       {@link #stopPump()} does on a failed join), and the abandoned
     *       loop exits on the cleared {@code running} flag, which is already
     *       clear here because
     *       {@link #setStreamingProvision(StreamingProvision)} refuses to run
     *       while the engine is running.</li>
     *   <li><strong>The backend's native control panel is open</strong>
     *       ({@link #beginControlPanelSession(AudioBackend)}). The close is
     *       DEFERRED, not attempted: it would free the native state the modal
     *       dialog is running on. The state becomes
     *       {@link StreamState#RELEASE_PENDING} with {@code outgoing} still
     *       tracked, and {@link #endControlPanelSession(AudioBackend)} drains
     *       the deferred close when the dialog returns.</li>
     *   <li><strong>The close itself failed.</strong> The state becomes
     *       {@link StreamState#RELEASE_PENDING} with {@code outgoing} still
     *       tracked, and the engine retries the release on the next start or
     *       stop. Abandoning the handle here instead — which is what this
     *       method used to do, on the premise that "no later retry could
     *       reach this backend once the engine points elsewhere" — discarded
     *       the engine's ONLY retry path and then let the next open put a
     *       second backend on the same device.</li>
     *   <li><strong>The close RETURNED, but the backend deferred the actual
     *       release</strong> ({@link AudioBackend#isReleasePending()}, read
     *       through {@link #releaseDeferredBy(AudioBackend)} — story 316
     *       re-review). Indistinguishable from the previous case in every way
     *       that matters here: the handle is still out with {@code outgoing},
     *       so the state becomes {@link StreamState#RELEASE_PENDING} with it
     *       still tracked and the engine retries the release on the next
     *       start or stop. It is reached where the case above is not — an
     *       {@code AsioBackend} whose driver shim queued its teardown behind
     *       an over-budget downcall clears its Java-side fields and returns
     *       from {@code close()} without complaint, so treating a normal
     *       return as a release would let this swap succeed while the ASIO
     *       driver was still holding the device.</li>
     * </ol>
     *
     * <p>The RT-clock release is recorded immediately after the CONFIRMED
     * join — so before every refusal that can follow one, though necessarily
     * after the join refusal itself, which is the one path that touches
     * nothing — exactly as
     * {@link #stopAudioOutputLocked(PendingAnnouncements)} orders it: the
     * pump is provably gone at that point, so the claim is owed on those
     * refusal paths just as much as on the success path — recording it only
     * after a successful close would strand the claim, and any seek queued
     * behind it, whenever the close is deferred or refused. The public
     * wrapper delivers it from a {@code finally}, so it still goes out when
     * this method throws.</p>
     *
     * @param outgoing      the backend whose tracked handle is handed back
     * @param announcements collects the RT-clock release; delivered by the
     *                      caller after the unlock, on the throwing path too
     * @throws AudioBackendException if the render pump has not exited yet, if
     *                               the backend's control panel is open, if
     *                               the handle could not be released, or if
     *                               the close returned with the backend still
     *                               holding it; the swap is refused whole and
     *                               is retryable
     */
    private void abandonStreamOnOutgoingBackend(AudioBackend outgoing,
                                                PendingAnnouncements announcements) {
        if (!stopPump()) {
            throw new AudioBackendException(
                    "Cannot replace the streaming provision: the render pump has not exited"
                            + " yet and may still be inside sink/awaitSinkCapacity on "
                            + outgoing.name() + ", whose handle this swap would close;"
                            + " retry the swap once the pump unblocks");
        }
        // The join is CONFIRMED, so the claim is owed whatever happens to the
        // handle below — including on the three refusal paths, which throw.
        recordClockRelease(announcements);
        if (controlPanelOpenOn(outgoing)) {
            streamState = StreamState.RELEASE_PENDING;
            throw new AudioBackendException(
                    "Cannot replace the streaming provision: " + outgoing.name()
                            + " has its native control panel open, and closing its stream"
                            + " handle would free the native state that modal dialog is"
                            + " running on. The engine retains the handle and releases it"
                            + " when the panel closes; retry the swap then");
        }
        try {
            outgoing.close();
        } catch (RuntimeException closeFailure) {
            // NOT cleared: the engine must keep tracking `outgoing`, because
            // the retained handle's only release path is the engine's own
            // retry on the next start or stop.
            streamState = StreamState.RELEASE_PENDING;
            throw new AudioBackendException(
                    "Cannot replace the streaming provision: the audio stream handle held by "
                            + outgoing.name() + " could not be released. The engine retains"
                            + " the handle and retries the release on the next start or"
                            + " stop; the swap is refused rather than point the engine at a"
                            + " provision it could open a second backend from, beside a"
                            + " backend that may still hold the device",
                    closeFailure);
        }
        if (releaseDeferredBy(outgoing)) {
            // The close RETURNED, and the handle still did not come back:
            // the backend deferred its own release (story 316 re-review).
            // Identical treatment to a close that threw, for an identical
            // reason — `outgoing` may still hold the device, and pointing the
            // engine at a provision it could open a second backend from is
            // precisely what this refusal exists to prevent. NOT cleared,
            // for the same reason as above.
            streamState = StreamState.RELEASE_PENDING;
            throw new AudioBackendException(
                    "Cannot replace the streaming provision: " + outgoing.name()
                            + " returned from close() without releasing the audio stream"
                            + " handle — the release is DEFERRED, so it may still hold the"
                            + " device. The engine retains the handle and retries the"
                            + " release on the next start or stop; the swap is refused"
                            + " rather than point the engine at a provision it could open a"
                            + " second backend from, beside a backend that has not let go");
        }
        streamState = StreamState.CLOSED;
        clearOpenStream();
    }

    /**
     * Returns the PROVISIONED backend — the engine's answer to "which
     * backend should be queried or configured next": the OPEN stream's
     * backend while a stream is open (running or paused), else the
     * provision's first rung's backend (the one the next open will try
     * first — the requested backend when it passed the app layer's gate),
     * else {@code null}.
     *
     * <p>This is deliberately NOT the "active backend" fact (story 316
     * review). Book &sect;2.4 / &sect;5.2's "reported state equals the open
     * stream" governs what a surface may LABEL as active, and the honest
     * query for that is {@link #openStreamBackendName()}, which is empty
     * whenever nothing streams. The else-branch here answers from the
     * installed provision instead, precisely because capability queries,
     * device enumeration and metronome routing must still resolve a backend
     * while the transport is stopped — book &sect;3.2's provisioned row.
     * While a stream IS open the two coincide, so routing that reaches the
     * hardware never addresses a backend other than the streaming one.</p>
     *
     * @return the open stream's backend, the first rung's backend, or
     *         {@code null}
     */
    public AudioBackend getBackend() {
        AudioBackend backend = this.openBackend;
        if (backend != null && isStreamOpen()) {
            return backend;
        }
        StreamingProvision provision = this.streamingProvision;
        return provision != null ? provision.firstRung().backend() : null;
    }

    /**
     * Returns the name of the backend carrying the OPEN stream, or empty
     * when no stream is open (a retained {@link StreamState#RELEASE_PENDING}
     * handle is not an open stream). This is the truth query behind honest
     * "active backend" reporting: it can never name a backend that holds no
     * device.
     *
     * <p>Open means {@link StreamState#RUNNING} <em>or</em>
     * {@link StreamState#PAUSED} — see {@link #isStreamOpen()}. A PAUSED
     * stream renders nothing, but it still owns the device handle and still
     * holds the driver, so it is deliberately named: answering empty there
     * would tell a surface the device is free while the engine is still
     * holding it, which is the opposite of the honesty this query exists
     * for. "Nothing is audible" is a TRANSPORT question, not a backend one.
     * </p>
     */
    public Optional<String> openStreamBackendName() {
        AudioBackend backend = this.openBackend;
        return backend != null && isStreamOpen()
                ? Optional.of(backend.name())
                : Optional.empty();
    }

    /**
     * Returns the device identity of the OPEN stream, or empty when no
     * stream is open. The identity is the winning ladder rung's stable
     * {@link DeviceId}, resolved by the backend on every open (&sect;3.2).
     */
    public Optional<DeviceId> openStreamDevice() {
        DeviceId device = this.openDevice;
        return device != null && isStreamOpen()
                ? Optional.of(device)
                : Optional.empty();
    }

    /**
     * The stream this engine last opened: its serial, device and rate. It
     * is published before the stream reads as open and replaced only by a
     * later open's, so its serial only rises: it stays after the stream
     * closes, and also when the stream's start fails after its open. A
     * reader that saw {@link #isStreamOpen()} answer {@code true} and then
     * reads this gets that stream or a later one, never an earlier one. A
     * resume of a paused stream is the same stream and publishes nothing.
     * One volatile read, no lock, any thread.
     *
     * @return the last opened stream, empty before the first open
     */
    public Optional<OpenedStream> lastOpenedStream() {
        return Optional.ofNullable(lastOpenedStream);
    }

    /**
     * The OPEN stream's external-clock lock state, as its backend measures it
     * ({@link AudioBackend#clockLockStatus()}); empty when no stream is open
     * or its backend measures no lock. Volatile reads only, never the
     * lifecycle lock: safe on the JavaFX thread every frame.
     *
     * @return the open stream's clock-lock status
     */
    public Optional<ClockLockStatus> openStreamClockLockStatus() {
        AudioBackend backend = this.openBackend;
        return backend != null && isStreamOpen() ? backend.clockLockStatus() : Optional.empty();
    }

    /**
     * Takes the complete attribution bound to one failed stream-start
     * invocation, consuming that one-shot context.
     *
     * <p>The endpoint and START/RESUME operation were captured under
     * {@link #lifecycleLock}; neither is reconstructed from live stream or
     * provision state here. Matching the exact throwable and confining the
     * context to this lifecycle caller's thread keeps a previous, reentrant,
     * or concurrent failure from being attributed to this caller. All
     * completed contexts on the thread are removed after the lookup, even
     * when the throwable does not match, so a reused exception instance can
     * never revive stale attribution. This method is for immediate
     * lifecycle/UI reporting only and never participates in audio processing.
     * </p>
     *
     * @param failure the exact throwable returned by {@link #startAudioOutput()}
     *                or {@link #startAudioInputOutput()}
     * @return the failure-bound endpoint and operation, or empty when no
     *         endpoint was configured, the throwable belongs to another
     *         caller, or the context was already consumed
     */
    public Optional<StreamStartFailure> takeFailedStreamStart(Throwable failure) {
        Objects.requireNonNull(failure, "failure must not be null");
        FailedStreamStartContexts contexts = failedStreamStartContexts.get();
        FailedStreamStartContext match = null;
        for (FailedStreamStartContext context : contexts.completed()) {
            if (context.failure() == failure) {
                match = context;
                break;
            }
        }
        contexts.completed().clear();
        if (contexts.active().isEmpty()) {
            failedStreamStartContexts.remove();
        }
        return match != null
                ? Optional.of(new StreamStartFailure(
                        new StreamStartEndpoint(
                                match.attempt().backendName(), match.attempt().device()),
                        match.attempt().operation()))
                : Optional.empty();
    }

    /**
     * Forgets the tracked stream's backend, device and negotiated format,
     * then folds the backend's counters into the health record (story 337,
     * rulings E4 and E78). The fold runs last, so a stream that was released
     * is forgotten whatever the backend's report does.
     */
    private void clearOpenStream() {
        AudioBackend closing = this.openBackend;
        this.openBackend = null;
        this.openDevice = null;
        this.openSdkFormat = null;
        // Story 328: the closed stream's pump renders no further block.
        cancelPendingCountIn();
        // Story 337, ruling E4: the close-time fold of the backend's counters.
        audioHealth.detachBackendCounters();
        if (closing != null) {
            capturedInputLoss.detach(closing);
        }
    }

    /**
     * Whether a {@code close()} that has just returned NORMALLY actually gave
     * the stream handle back, or only promised to (story 316 re-review). This
     * is the ONE definition of "that close was not a release" that all SIX
     * engine-owned closes share, so the outcome cannot mean one thing on the
     * ladder walk and another on a stop.
     *
     * <p>A normal return from {@link AudioBackend#close()} is not proof of a
     * release. {@code AsioBackend} can DEFER the release of its driver shim:
     * while the asio-control thread is still executing a call the host
     * abandoned, the shim deliberately keeps its ownership claim and the
     * teardown is queued until that call returns, while the Java-side fields
     * the close already cleared let {@code close()} itself
     * return normally. {@link AudioBackend#isReleasePending()} is how a
     * backend says so. Read that outcome as a release and the engine's very
     * next act — advancing the ladder onto a fallback rung, forgetting the
     * tracked backend, opening a fresh stream — lands beside a driver that
     * may still be acquiring or holding the device: the
     * two-backends-on-one-device outcome every retained-handle guard in this
     * class exists to prevent. A retained handle is a non-release however it
     * came about, so every caller answers a {@code true} here exactly as it
     * answers a close that THREW.</p>
     *
     * <p>Call this only AFTER a {@code close()} that returned normally. A
     * close that threw has already answered the question, and asking a
     * backend that has just failed a teardown to introspect its own state
     * buys nothing.</p>
     *
     * <p>The condition is self-clearing by COMPLETION, not by time — the
     * backend answers {@code false} again once the deferred release actually
     * completes, which is what makes every caller's response a RETRY rather
     * than a permanent refusal; until then it answers {@code true}, and
     * {@code AsioBackend} keeps it {@code true} for as long as its driver has
     * not returned — for the life of the backend once its wait can no longer
     * be re-queued, in which case the retry never succeeds and the handle
     * stays RETAINED. Wherever the engine is holding a TRACKED handle the
     * retry is its own: the handle stays in {@link StreamState#RELEASE_PENDING},
     * and the next start, the next stop or a control-panel drain closes it
     * again and finds it released — or still retained, and stays put.
     * {@link #closeFailedHop(BackendStreamRung, Throwable)} is
     * the one caller for which that is NOT the shape — a failed hop happens
     * mid-open, before {@code openBackend} is assigned, so the engine tracks
     * nothing and there is no {@code RELEASE_PENDING} to drain; the retry
     * there is simply the next open, which walks the ladder again (see
     * {@link #drainDeferredHandleRelease()}, which says the same about the
     * panel-deferred variant of that hop).</p>
     *
     * <h2>Why it GUARDS, and why only against {@link RuntimeException}</h2>
     * <p>It guards because this helper must not become a new way for an SDK
     * call to break a lifecycle path, and the call sites are not all equally
     * exposed. Story 316 re-review, checked site by site:</p>
     * <ul>
     *   <li>{@link #abandonStreamOnOutgoingBackend(AudioBackend,
     *       PendingAnnouncements)} and
     *       {@link #releaseRetainedStreamHandle(AudioBackend)} ask the
     *       question AFTER their own {@code catch} has closed. This is where
     *       the guard actually earns its keep: unguarded, a throw from the
     *       query would leave a swap or an open half-done and escape as
     *       neither an {@link AudioBackendException} nor a release
     *       verdict.</li>
     *   <li>{@link #closeFailedHop(BackendStreamRung, Throwable)},
     *       {@link #startOpenedStream},
     *       {@link #stopAudioOutputLocked(PendingAnnouncements)} and
     *       {@link #drainDeferredHandleRelease()} ask it from INSIDE a
     *       {@code catch} region of their own, which would absorb an
     *       unguarded throw and treat it as a failed close. The explicit
     *       promises some of them carry — that a teardown seam never MASKS
     *       the hop failure it is unwinding, the same of the start failure,
     *       and that no {@code RuntimeException} reaches
     *       {@link #endControlPanelSession(AudioBackend)}'s {@code finally}
     *       caller — would therefore survive without this guard. Here it is
     *       belt and braces, and it buys honest reporting rather than
     *       correctness: a query that failed is logged as a query that
     *       failed, instead of being suppressed onto an unrelated failure as
     *       though the {@code close()} had thrown.</li>
     * </ul>
     * <p>Since the interface is deliberately not sealed, a third-party
     * backend really can throw out of what the contract calls a cheap,
     * non-blocking read, so neither shape is hypothetical.</p>
     *
     * <p>A throw is reported as {@code true} — NOT released — because that is
     * the conservative answer to the only question being asked: a backend
     * that cannot say whether it gave the handle back has not shown that it
     * did. {@code true} keeps the handle treated as RETAINED and the release
     * retryable, which costs one deferred close; {@code false} would let the engine
     * forget a handle a driver may still hold, and nothing would ever come
     * back for it. The throwable is LOGGED rather than attached to anything:
     * this helper has no in-flight failure to suppress it onto, and its catch
     * deliberately makes no further SDK call — not even
     * {@link AudioBackend#name()} — because the backend that has just thrown
     * is the last thing to trust for a log message, and whatever it chose to
     * say travels on the throwable. That is
     * {@link #drainDeferredHandleRelease()}'s own rule, applied here so that
     * method keeps it while calling this one.</p>
     *
     * <p>{@link Error} is deliberately NOT caught, which is the established
     * policy rather than a new one: {@link #stopAudioOutputLocked},
     * {@link #releaseRetainedStreamHandle} and
     * {@link #drainDeferredHandleRelease} all catch {@link RuntimeException}
     * only and let an {@code Error} propagate. The two callers an escaping
     * {@code Error} could actually mask — the ladder hop's unwind and the
     * pump start's — call this from INSIDE their existing
     * {@code catch (RuntimeException | Error)} region, so an {@code Error}
     * raised by the query unwinds there exactly as an {@code Error} raised by
     * the close does: suppressed onto the in-flight failure, logged, and
     * treated as a non-release.</p>
     *
     * @param backend the backend whose {@code close()} has just returned
     *                normally
     * @return {@code true} when the handle was NOT given back — the backend
     *         deferred the release, or could not say — so the caller must
     *         treat this close exactly as it treats one that failed;
     *         {@code false} when the handle really is released
     */
    private static boolean releaseDeferredBy(AudioBackend backend) {
        try {
            return backend.isReleasePending();
        } catch (RuntimeException queryFailure) {
            LOG.log(Level.WARNING,
                    "A backend could not say whether its close released the audio stream"
                            + " handle, so the handle is treated as RETAINED: the engine"
                            + " keeps tracking it and retries the release rather than open"
                            + " a second backend on a device this one may still hold",
                    queryFailure);
            return true;
        }
    }

    // ── Audio output stream lifecycle ────────────────────────────────────────
    //
    // The backend stream's lifecycle is one volatile StreamState (see the enum
    // javadoc for the state machine and for which transitions claim or release
    // the transport's RT clock). Lifecycle methods run on non-RT threads only
    // (controller / UI thread, device-event thread) — never from the audio
    // callback or the render pump.

    /**
     * Starts audio output: walks the installed {@link StreamingProvision}'s
     * fallback ladder, opens the first rung whose backend accepts its device
     * and negotiated format, and starts the engine-owned render pump that
     * drives {@link #processBlock} at the device's buffer rate.
     *
     * <p>Per rung, the engine calls
     * {@link AudioBackend#negotiateFormat(com.benesquivelmusic.daw.sdk.audio.AudioFormat)}
     * and passes the negotiated format to
     * {@link AudioBackend#open(DeviceId, com.benesquivelmusic.daw.sdk.audio.AudioFormat, int, CaptureRequirement)}
     * under {@link CaptureRequirement#OPTIONAL} (story 316 review): a
     * playback open that produces no capture at all is a SUCCESS, which is
     * the historical contract and the right one — a playback-only interface
     * has no inputs to offer and must still open. Only
     * {@link #startAudioInputOutput()} asks for
     * {@link CaptureRequirement#REQUIRED}, so nothing on this path changed
     * when that requirement was introduced.
     * Only the BIT DEPTH may be renegotiated: a rung that returns a different
     * sample rate or channel count is treated as a failed hop (story 316
     * review — see {@link #requireRenderableNegotiation}), because the engine
     * renders through one pipeline shaped by its own format.
     * Every FAILED hop publishes a {@link BackendFallbackEvent} on the
     * {@link com.benesquivelmusic.daw.core.event.EventBusPublisher EventBus}
     * (non-RT, on this caller's thread) so requested &ne; active is always a
     * visible fact; when every rung fails, the FIRST rung's exception — the
     * requested backend's failure, the actionable one — is rethrown.</p>
     *
     * <p>The walk does not always reach the last rung. A rung that reached
     * {@link AudioBackend#open(DeviceId,
     * com.benesquivelmusic.daw.sdk.audio.AudioFormat, int, CaptureRequirement)}
     * and could not then give its handle back ABANDONS the walk (see
     * {@link #openLadder}): it may still hold the device, and a fallback
     * rung opened beside it would be the second backend on one device
     * this ladder exists to prevent. Its hops are still published, naming
     * {@code "none"} active, and the failure that propagates is a new
     * {@link AudioBackendException} carrying the hop failure as its cause.
     * A rung refused BEFORE {@code open} — the ASIO rung on a host whose
     * {@code asioshim} lacks the story-311 streaming symbols, say — holds
     * no device and still falls through to the next rung.</p>
     *
     * <p>Ordering of the open (story 316 review): the ladder walk opens the
     * winning rung's handle, {@link #startOpenedStream} then starts the
     * render pump on it, and only AFTER that start returns are the failed
     * hops' events published naming the winner as active — an event must
     * never name as active a stream whose pump never started. When the pump
     * start fails, {@link #startOpenedStream} has already given the handle
     * back, so the same causes are published naming {@code "none"} before
     * the failure is rethrown: the fallbacks still happened, and requested
     * &ne; active must always leave a published event. The
     * {@link StreamOpenListener} fires last of all.</p>
     *
     * <p>If the stream was previously paused via {@link #pauseAudioOutput()},
     * this resumes it (a fresh pump on the same open backend) without
     * re-opening the stream. If an earlier stop left a backend holding an
     * unreleasable stream handle (see {@link StreamState#RELEASE_PENDING}),
     * that close is retried first and the method fails — without opening a
     * second stream — when the handle still cannot be released.</p>
     *
     * <p>If no provision is installed, the open is refused before the engine
     * starts. Playback without a hardware callback has no clock and therefore
     * cannot be represented honestly as PLAYING; recording additionally has
     * no capture source. Both callers receive an actionable
     * {@link AudioBackendException} instead of a normally-returning silent
     * engine (story 317).</p>
     *
     * <p>The whole transition runs under {@link #lifecycleLock} (story 316
     * re-review), so two callers — a Play from the FX thread and a reopen
     * from a device-event worker, say — can never both observe
     * {@link StreamState#CLOSED}, open two rungs and orphan one of them. The
     * {@link StreamOpenListener} and the failed hops' events are delivered
     * only AFTER that lock is released; see {@link PendingAnnouncements}.</p>
     *
     * @throws AudioBackendException if no streaming provision is installed,
     *                               every ladder rung failed to open (the
     *                               first rung's failure), or a rung that had
     *                               reached {@code open} could not give its
     *                               handle back and the walk was abandoned,
     *                               or a previously retained stream handle
     *                               still cannot be released — including
     *                               because that backend's native control
     *                               panel is open (see
     *                               {@link #beginControlPanelSession(AudioBackend)})
     *                               and including because its close RETURNED
     *                               with the backend still holding the handle
     *                               ({@link AudioBackend#isReleasePending()}),
     *                               or a previous render pump has
     *                               not exited yet (see
     *                               {@link #requireQuiescedPump()} — this
     *                               open would otherwise put a SECOND thread
     *                               into the single shared render pipeline)
    */
    /** Opens output with an atomic ownership receipt, including a partial failed open. */
    public Object startAudioOutputOwned(Object attemptGeneration) {
        beginStreamStartInvocation();
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            if (streamState == StreamState.CLOSED) streamGeneration = attemptGeneration;
            pendingStreamGeneration = attemptGeneration;
            startAudioOutputLocked(announcements, CaptureRequirement.OPTIONAL);
            return streamGeneration;
        } catch (RuntimeException | Error failure) {
            bindFailedStreamStart(failure); throw failure;
        } finally {
            pendingStreamGeneration = null;
            lifecycleLock.unlock(); announcements.deliver(); finishStreamStartInvocation();
        }
    }

    /** What {@link #reopenAndPark(DeviceId)} did. */
    public enum ParkedReopen {
        /**
         * This call opened the stream on the wanted device and parked it. A
         * pause the pump did not join in time is logged and leaves the stream
         * RUNNING, as {@link #pauseAudioOutput()} documents.
         */
        PARKED,
        /**
         * This call's open landed on another device than the wanted one and
         * was closed again in the same section; its stream-open announcement
         * is not delivered unless the close was deferred and the stream is
         * still open.
         */
        CLOSED_ON_ANOTHER_DEVICE,
        /** A stream was already open, or another caller's open won: nothing was opened, parked or closed. */
        OPENED_BY_ANOTHER
    }

    /**
     * Opens output, checks that it landed on {@code wanted}, and parks it —
     * or, on another device, closes it again — in ONE section of
     * {@link #lifecycleLock}, so no other caller can find this open's stream
     * RUNNING before it is parked or closed: a Play that waited behind it
     * finds a PAUSED stream, which its own open resumes, or none, which it
     * opens itself. A stream already open (running or paused) when the lock
     * is taken is left as it is. The announcements are delivered after the
     * unlock, on every path, as {@link #startAudioOutput()} delivers them.
     *
     * @param wanted the device the stream must open on — the same id or the
     *               same name, as the application layer matches devices — or
     *               {@code null} for whichever rung the provision ladder opens
     * @return what this call did
     * @throws AudioBackendException as {@link #startAudioOutput()} does
     */
    public ParkedReopen reopenAndPark(DeviceId wanted) {
        Object attempt = new Object();
        beginStreamStartInvocation();
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            return reopenAndParkLocked(attempt, wanted, announcements);
        } catch (RuntimeException | Error failure) {
            bindFailedStreamStart(failure);
            throw failure;
        } finally {
            pendingStreamGeneration = null;
            lifecycleLock.unlock();
            announcements.deliver();
            finishStreamStartInvocation();
        }
    }

    private ParkedReopen reopenAndParkLocked(Object attempt, DeviceId wanted, PendingAnnouncements announcements) {
        if (isStreamOpen()) {
            return ParkedReopen.OPENED_BY_ANOTHER;
        }
        if (streamState == StreamState.CLOSED) {
            streamGeneration = attempt;
        }
        pendingStreamGeneration = attempt;
        startAudioOutputLocked(announcements, CaptureRequirement.OPTIONAL);
        if (streamGeneration != attempt) {
            return ParkedReopen.OPENED_BY_ANOTHER;
        }
        DeviceId opened = this.openDevice;
        if (wanted != null && (opened == null
                || !(wanted.equals(opened) || wanted.name().equals(opened.name())))) {
            long closedDrive = audioHealth.renderDriveEpoch();
            stopAudioOutputLocked(announcements);
            muteInputMetersThrough(closedDrive);
            if (!isStreamOpen()) {
                announcements.streamClosedAgain();
            }
            return ParkedReopen.CLOSED_ON_ANOTHER_DEVICE;
        }
        pauseAudioOutputLocked(announcements);
        return ParkedReopen.PARKED;
    }

    public void startAudioOutput() {
        beginStreamStartInvocation();
        try {
            PendingAnnouncements announcements = new PendingAnnouncements();
            lifecycleLock.lock();
            try {
                try {
                    startAudioOutputLocked(announcements, CaptureRequirement.OPTIONAL);
                } catch (RuntimeException | Error failure) {
                    bindFailedStreamStart(failure);
                    throw failure;
                }
            } finally {
                lifecycleLock.unlock();
                // Outside the lock, on EVERY path — a failed open owes its
                // fallback events just as a successful one owes the listener.
                announcements.deliver();
            }
        } finally {
            // AFTER announcement delivery: those callbacks may re-enter this
            // method on the same thread, and that nested invocation needs its
            // own frame without clearing the outer failure context.
            finishStreamStartInvocation();
        }
    }

    /**
     * The whole open transition, under {@link #lifecycleLock} (story 316
     * re-review): the state read, the join retry, the retained-handle
     * release, the ladder walk, the four field stores and the pump start are
     * ONE critical section, so two callers can never both see
     * {@link StreamState#CLOSED} and open two rungs onto one device.
     *
     * <p>Nothing here calls out to the application. The failed hops'
     * {@link BackendFallbackEvent}s and the {@link StreamOpenListener} are
     * RECORDED on {@code announcements} at exactly the points the old code
     * published them, and delivered by {@link #startAudioOutput()} once the
     * lock is released — see {@link PendingAnnouncements}.</p>
     *
     * <p>The ONE seam both entry points share (story 316 review):
     * {@link #startAudioOutput()} asks for
     * {@link CaptureRequirement#OPTIONAL} and
     * {@link #startAudioInputOutputLocked(PendingAnnouncements)} asks for
     * {@link CaptureRequirement#REQUIRED}. Everything below behaves
     * identically except in each rung's post-{@code open} verification inside
     * {@link #openLadder(StreamingProvision, PendingAnnouncements,
     * CaptureRequirement)}, where {@code REQUIRED} fails instead of
     * succeeding into a stream that could never record. No provision is a
     * failure for both directives: neither playback nor recording may claim a
     * rolling state without a callback. The two
     * shortcuts above them — the {@link StreamState#RUNNING} early return
     * (taken only while the render drive is alive — a halted drive is reaped
     * and reopened through the ladder walk below, story 337, ruling E10; a
     * reap that cannot close refuses, ruling E61) and the
     * {@link StreamState#PAUSED} resume — open nothing, so there is
     * nothing for them to verify; they are unreachable under
     * {@code REQUIRED} anyway, because
     * {@link #startAudioInputOutputLocked(PendingAnnouncements)} closes the
     * previous stream first and refuses to continue unless the state really
     * became {@link StreamState#CLOSED}.</p>
     *
     * @param announcements collects the facts this open owes the outside
     *                      world; delivered by the caller after the unlock
     * @param capture       whether an opened rung must provide capture
     *                      ({@link CaptureRequirement#REQUIRED}) or may be
     *                      playback-only ({@link CaptureRequirement#OPTIONAL})
     */
    private void startAudioOutputLocked(PendingAnnouncements announcements,
                                        CaptureRequirement capture) {
        ensureNotShutdown();
        // Every Play and Record start passes here, a running stream included.
        announcements.playbackConversionsOwed();
        StreamState state = this.streamState;
        if (state == StreamState.RUNNING) {
            if (isRenderDriveAlive()) {
                return; // already running
            }
            // Story 337, ruling E10: a render drive that halted honestly
            // leaves RUNNING behind. Reap it through the existing stop, then
            // open through the existing path below, so Play is never wedged
            // on a dead drive. The stop leaves CLOSED, or RELEASE_PENDING when
            // the handle could not be given back (released further down).
            stopAudioOutputLocked(announcements);
            state = this.streamState;
            if (state == StreamState.RUNNING) {
                // The reap's join timed out: the previous pump may still be
                // inside processBlock, and its stream is still open with the RT
                // clock claimed. Never open over it (story 337, ruling E61).
                // The refusal names the requested endpoint, as every other refusal of this invocation does.
                rememberRequestedStreamStartAttempt(this.streamingProvision);
                throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                        "Cannot start audio output: the previous render pump has not exited yet,"
                                + " so its stream could not be closed; retry once the pump unblocks");
            }
        }
        StreamingProvision provision = null;
        if (state == StreamState.PAUSED) {
            AudioBackend pausedBackend = this.openBackend;
            DeviceId pausedDevice = this.openDevice;
            if (pausedBackend != null && pausedDevice != null) {
                rememberStreamStartAttempt(pausedBackend.name(), pausedDevice,
                        StreamStartFailure.Operation.RESUME);
            }
        } else {
            // This is the one provision snapshot the invocation uses. Bind its
            // requested endpoint before any quiescence/release/engine/open
            // failure can escape, so a later reprovision cannot rewrite the
            // diagnostic history of this call.
            provision = this.streamingProvision;
            rememberRequestedStreamStartAttempt(provision);
        }
        if (!additionalInputs.isEmpty() && state != StreamState.RUNNING) closeAdditionalInputs();
        requireQuiescedPump();
        if (state == StreamState.PAUSED) {
            resumeAudioOutputLocked(announcements);
            return;
        }

        AudioBackend retained = this.openBackend;
        if (state == StreamState.RELEASE_PENDING && retained != null) {
            // Backends refuse open() while they still hold a handle, so the
            // retained one must go before a fresh open.
            releaseRetainedStreamHandle(retained);
        }

        if (provision == null) {
            String purpose = capture == CaptureRequirement.REQUIRED
                    ? "recording" : "playback";
            throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.NOT_AVAILABLE,
                    "Cannot open a " + purpose + " stream: no audio backend is configured,"
                            + " so no device can be opened. Select an audio device in Audio"
                            + " Settings before " + purpose);
        }

        // Pre-allocate render collaborators before opening the device. If
        // this call started the engine, every failed open owns the matching
        // rollback; a previously running engine is deliberately preserved.
        boolean startedHere = startEngineForStream(announcements);
        OpenedRung opened;
        try {
            opened = openLadder(provision, announcements, capture);
        } catch (RuntimeException | Error openFailure) {
            rollbackEngineStart(startedHere, announcements, openFailure);
            throw openFailure;
        }
        // An opened fallback is now the endpoint whose pump is about to
        // start. It supersedes the requested endpoint for a pump-start
        // failure, even though unwind may immediately clear live stream state.
        rememberStreamStartAttempt(opened.backendName(), opened.rung().device(),
                StreamStartFailure.Operation.START);
        this.streamGeneration = pendingStreamGeneration == null ? new Object() : pendingStreamGeneration;
        this.openBackend = opened.rung().backend();
        this.openDevice = opened.rung().device();
        this.openSdkFormat = opened.negotiatedFormat();
        // Before startOpenedStream makes the stream read as open: a reader that sees it open gets this record.
        this.lastOpenedStream = new OpenedStream(++openedStreamSerial, opened.rung().device(),
                (int) Math.round(format.sampleRate()));
        try {
            startOpenedStream(opened.rung().backend(), opened.negotiatedFormat(),
                    announcements);
        } catch (RuntimeException | Error startFailure) {
            // The rung's handle is already unwound (or RELEASE_PENDING); no
            // stream became active, so the carried fallbacks name "none"
            // rather than the rung that never started (story 316 review).
            announcements.fallbacks(provision, opened.failedHopCauses(), "none", "none");
            rollbackEngineStart(startedHere, announcements, startFailure);
            throw startFailure;
        }
        // Only now is the winner the active stream, so only now may the
        // failed hops' events name it (story 316 review). The name is the one
        // the ladder read at the open: a backend whose name() throws cannot
        // fail a start whose stream is already running (story 337, ruling E78).
        announcements.fallbacks(provision, opened.failedHopCauses(),
                opened.backendName(), opened.rung().device().name());

        LOG.info("Audio output started via " + opened.backendName()
                + " (device: " + opened.rung().device().name() + ")");

        // Announce the WINNER, not the requested rung (story 316 review).
        // Last, because only a stream that actually started is an open.
        announcements.streamOpened(opened.rung().backend(), opened.rung().device());
    }

    /** Starts stream-owned engine state and rolls back a partial preparation failure. */
    private boolean startEngineForStream(PendingAnnouncements announcements) {
        boolean wasRunning = running.get();
        try {
            return startLocked();
        } catch (RuntimeException | Error startFailure) {
            // startLocked publishes running=true before it allocates and
            // prepares every render collaborator. If a later preparation
            // throws, ownership is visible from the before/after state even
            // though startLocked never returned its boolean result.
            boolean startedBeforeFailure = !wasRunning && running.get();
            rollbackEngineStart(startedBeforeFailure, announcements, startFailure);
            throw startFailure;
        }
    }

    /** Stops only the engine allocation owned by a failed open or resume. */
    private void rollbackEngineStart(boolean startedHere,
                                     PendingAnnouncements announcements,
                                     Throwable failure) {
        if (!startedHere) {
            return;
        }
        try {
            stopLocked(announcements);
        } catch (RuntimeException | Error rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
            LOG.log(Level.WARNING,
                    "Audio stream failed and the engine start it triggered could not be"
                            + " rolled back cleanly",
                    rollbackFailure);
        }
    }

    /**
     * Notified when {@link #startAudioOutput()} completes an open, carrying
     * the ladder rung that actually WON.
     *
     * <p>Story 316 review — the app layer subscribes to a backend's
     * {@code deviceEvents()} and remembers one active {@link DeviceId} to
     * drive hot-unplug handling, channel queries and latency overrides. It
     * could only bind that subscription where IT drove the open, but a plain
     * Play calls {@link #startAudioOutput()} straight from the transport
     * controller: when ASIO then failed and PortAudio opened, the app layer
     * stayed subscribed to ASIO and still named the requested device, so
     * every one of those three consumers targeted a backend/device that was
     * not the open stream. This seam moves the binding to the one place that
     * knows the winner.</p>
     */
    @FunctionalInterface
    public interface StreamOpenListener {

        /**
         * Called on the thread that completed the open, after the render
         * pump has started, with the winning rung's backend and device.
         *
         * @param backend the backend now carrying the stream
         * @param device  the device it actually opened
         */
        void streamOpened(AudioBackend backend, DeviceId device);
    }

    /**
     * Installs the listener notified whenever {@link #startAudioOutput()}
     * completes an open (story 316 review). At most one listener; passing
     * {@code null} clears it, which is what a shutting-down app layer does
     * so a dead subscriber is never called back.
     *
     * <p>Deliberately NOT fired by a resume ({@link #startAudioOutput()} on
     * a {@link StreamState#PAUSED} stream): a resume
     * puts a fresh pump on a stream that is still OPEN on the same backend
     * and device, so nothing a listener tracks has changed — firing there
     * would re-subscribe the app layer's device-event consumer for no
     * reason.</p>
     *
     * @param listener the listener, or {@code null} to clear
     */
    public void setStreamOpenListener(StreamOpenListener listener) {
        this.streamOpenListener = listener;
    }

    /**
     * Notifies the {@link StreamOpenListener}, if any. A listener failure is
     * logged and swallowed: the stream IS open and rendering by now, so
     * letting an app-layer callback throw would fail an open that actually
     * succeeded — and unwind nothing, because the pump is already running.
     *
     * <p>Called ONLY from {@link PendingAnnouncements#deliver()}, i.e. after
     * {@link #lifecycleLock} has been released (story 316 re-review). The
     * application's listener re-enters the app layer's own monitor — the
     * audio controller's {@code bindBackendDeviceEvents} is
     * {@code synchronized} — while that same monitor's reconfigure path
     * calls this engine's lifecycle methods, so notifying under the
     * lifecycle lock would close a two-lock cycle and hang the pair. Never
     * call this from inside a {@code …Locked} body.</p>
     */
    private void notifyStreamOpened(AudioBackend backend, DeviceId device) {
        StreamOpenListener listener = this.streamOpenListener;
        if (listener == null) {
            return;
        }
        try {
            listener.streamOpened(backend, device);
        } catch (RuntimeException listenerFailure) {
            LOG.log(Level.WARNING,
                    "Stream-open listener failed after " + backend.name()
                            + " opened device '" + device.name()
                            + "'; the stream is open and rendering regardless",
                    listenerFailure);
        }
    }

    /**
     * What a critical section owes the OUTSIDE WORLD, collected while a lock
     * is held and delivered after it is released (story 316 re-review).
     *
     * <p>Used by BOTH of the engine's locks. The lifecycle transitions under
     * {@link #lifecycleLock} record all four of the seams that leave the
     * engine's own code — the failed hops' {@link BackendFallbackEvent}s go
     * to the {@code EventBus}; the {@link StreamOpenListener} goes straight
     * into the application layer; the transport's RT-clock release drains
     * a queued seek inline, firing {@link Transport.ChangeKind#POSITION} on
     * observers the application registered; and a Play or Record start's
     * sweep of the conversions playback needs calls the preparation's
     * listener, which the application installed. {@link #setGraph(Transport,
     * Mixer, List)}, under {@link #graphLock}, records the clock release twice
     * (the outgoing transport's release and, when nothing is driving, the
     * incoming one's). The application's audio controller binds device events
     * from a {@code synchronized} method and drives this engine from that
     * same monitor, so calling ANY of them under either lock gives one thread
     * [engine&nbsp;lock → controller&nbsp;monitor] while the other holds
     * [controller&nbsp;monitor → engine&nbsp;lock]: a guaranteed deadlock.
     * Recording them here and delivering afterwards keeps the transition
     * atomic AND the callbacks lock-free, and it also stops a
     * {@code BLOCK}-strategy event bus with a full buffer from parking a
     * lifecycle thread inside the critical section.</p>
     *
     * <p>Delivery is outside the ENGINE's locks; it is not outside a CALLER's.
     * {@link EngineBinder#bind} and {@link EngineBinder#unbind} call
     * {@code setGraph} while holding their own {@code bindingLock}, so the
     * observers a rebind's release fires still run under that monitor. The
     * engine cannot fix that from here — a caller that wraps a publish in its
     * own lock owns the ordering — and it is materially safer than the
     * inversion this class removes, because {@code bindingLock} is private to
     * {@code EngineBinder} and is never taken by a lifecycle path.</p>
     *
     * <p>The clock release is the one recorded fact that can be SUPERSEDED
     * before it is delivered — a concurrent start may claim the clock in the
     * window — so its delivery re-checks; see
     * {@link AudioEngine#deliverClockRelease(Transport)}.</p>
     *
     * <p>Not thread-safe by design and not required to be: an instance is
     * created, filled and delivered by ONE call on ONE thread.</p>
     */
    private final class PendingAnnouncements {

        private StreamingProvision provision;
        private List<String> failedHopCauses = List.of();
        private String activeBackendName = "none";
        private String activeDeviceName = "none";
        private AudioBackend openedBackend;
        private DeviceId openedDevice;
        private boolean playbackConversionsOwed;

        /**
         * The transports whose RT-clock release this transition owes, in the
         * order the pre-deferral code performed them.
         *
         * <p>A LIST rather than one slot because {@link #setGraph(Transport,
         * Mixer, List)} can owe two in a single critical section: the
         * outgoing transport's release (handing the claim back) and, when no
         * stream is driving, the incoming transport's (making sure the graph
         * that arrives is not left holding a claim nothing honours). Every
         * lifecycle transition still records at most one.</p>
         */
        private final List<Transport> clockReleases = new ArrayList<>(2);

        /**
         * Records the RT-clock release this transition owes, to be performed
         * once the lock is released — see
         * {@link AudioEngine#recordClockRelease(PendingAnnouncements)}.
         *
         * <p>De-duplicating: the same transport recorded twice would drain
         * twice, and the second drain would fire a {@code POSITION} the first
         * already delivered.</p>
         */
        void clockReleased(Transport transport) {
            if (!clockReleases.contains(transport)) {
                clockReleases.add(transport);
            }
        }

        /**
         * Records the failed hops to publish once the lock is released, with
         * the active endpoint they may honestly name. Recorded at exactly
         * the points the pre-lock code published them, so ordering and
         * content are unchanged.
         */
        void fallbacks(StreamingProvision provision, List<String> causes,
                       String activeBackendName, String activeDeviceName) {
            this.provision = provision;
            this.failedHopCauses = causes;
            this.activeBackendName = activeBackendName;
            this.activeDeviceName = activeDeviceName;
        }

        /** Records the winning rung, whose listener callback fires last. */
        void streamOpened(AudioBackend backend, DeviceId device) {
            this.openedBackend = backend;
            this.openedDevice = device;
        }

        /** Forgets the winning rung: the same section closed its stream again, so there is no open to announce. */
        void streamClosedAgain() {
            this.openedBackend = null;
            this.openedDevice = null;
        }

        /** Records that a Play or Record start owes a sweep of the conversions playback needs. */
        void playbackConversionsOwed() {
            this.playbackConversionsOwed = true;
        }

        /**
         * Delivers everything recorded, in the order the pre-lock code used:
         * the RT-clock release first (it happened at the transition point,
         * ahead of any event the transition went on to publish), then the
         * fallback events, then the stream-open listener, and last the sweep
         * of the conversions playback needs. Never throws — it
         * runs in a {@code finally}, where an escaping exception would
         * REPLACE the lifecycle failure that is already unwinding, hiding the
         * actionable one.
         */
        void deliver() {
            if (lifecycleLock.isHeldByCurrentThread()) {
                // A programming error, not a race: some internal path called
                // a PUBLIC lifecycle wrapper from inside the critical
                // section, so this delivery is about to re-enter the app
                // layer under the lock. Deliver anyway — the facts are owed
                // — but say so loudly.
                LOG.severe("Stream announcements are being delivered while the audio"
                        + " engine's lifecycle lock is still held by this thread; a"
                        + " lifecycle path must call the …Locked methods, never the"
                        + " public wrappers");
            }
            if (Thread.holdsLock(graphLock)) {
                // The graphLock half of the same programming error: a graph
                // mutator delivered from INSIDE its own monitor. Same
                // treatment — deliver the owed facts, but say so loudly.
                LOG.severe("Stream announcements are being delivered while the audio"
                        + " engine's graph lock is still held by this thread; the"
                        + " delivery must sit outside the synchronized block, in the"
                        + " mutator's finally");
            }
            while (!clockReleases.isEmpty()) {
                // Removed BEFORE the call, not after: an observer that throws
                // must not leave the entry behind for a later deliver() on
                // this same record to repeat.
                Transport releasing = clockReleases.remove(0);
                try {
                    deliverClockRelease(releasing);
                } catch (RuntimeException releaseFailure) {
                    LOG.log(Level.WARNING,
                            "The transport's real-time clock claim could not be released;"
                                    + " the stream lifecycle transition itself already"
                                    + " completed",
                            releaseFailure);
                }
            }
            if (provision != null) {
                try {
                    publishFallbackEvents(provision, failedHopCauses,
                            activeBackendName, activeDeviceName);
                } catch (RuntimeException publishFailure) {
                    LOG.log(Level.WARNING,
                            "Backend fallback events could not be published; the stream"
                                    + " lifecycle transition itself already completed",
                            publishFailure);
                }
            }
            if (openedBackend != null && openedDevice != null) {
                notifyStreamOpened(openedBackend, openedDevice);
            }
            if (playbackConversionsOwed) {
                playbackConversionsOwed = false;
                try {
                    preparePlaybackConversions();
                } catch (RuntimeException sweepFailure) {
                    LOG.log(Level.WARNING, "The conversions playback needs could not be queued; the stream"
                            + " lifecycle transition itself already completed", sweepFailure);
                }
            }
        }
    }

    /**
     * Guarantees no render pump can still be inside {@link #processBlock}
     * before this open creates another one (story 316 review). Retries the
     * bounded join of a pump whose previous stop timed out — the one case
     * where {@link #stopPump()} deliberately KEEPS the reference — and fails
     * the open outright when it still has not exited.
     *
     * <p>Two live pumps would both call {@link #processBlock}, which renders
     * through the SINGLE pre-allocated {@link RenderPipeline} allocated once
     * in {@link #start()} — one set of mix, per-track and return-bus buffers
     * shared by both threads. The result is interleaved garbage, not a
     * doubled signal, so this must be a hard failure rather than a warning.
     * The retry-join also covers the {@link StreamState#RELEASE_PENDING}
     * release that follows it: the backend is never closed out from under a
     * live pump thread.</p>
     *
     * @throws AudioBackendException if the previous pump has not exited yet
     */
    private void requireQuiescedPump() {
        if (!stopPump()) {
            throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                    "Cannot start audio output: the previous render pump has not exited yet"
                            + " and may still be inside processBlock; retry once it unblocks");
        }
    }

    /**
     * A ladder rung that opened, with the format it actually opened at and
     * the causes of every hop that failed before it (gate rejections first,
     * then this walk's own, in chronological order).
     *
     * <p>The causes ride along instead of being published inside
     * {@link #openLadder(StreamingProvision, PendingAnnouncements,
     * CaptureRequirement)} (story 316 review): a
     * {@link BackendFallbackEvent} names its active backend, and the rung
     * that opened is not the active stream until
     * {@link #startOpenedStream(AudioBackend,
     * com.benesquivelmusic.daw.sdk.audio.AudioFormat)} has started the render
     * pump on it. Carrying the causes lets {@link #startAudioOutput()}
     * publish only once it knows whether that pump started — naming the rung
     * when it did, or {@code "none"} when the start failed and the handle
     * was given back.</p>
     */
    private record OpenedRung(
            BackendStreamRung rung,
            com.benesquivelmusic.daw.sdk.audio.AudioFormat negotiatedFormat,
            List<String> failedHopCauses,
            String backendName) {

        private OpenedRung {
            failedHopCauses = List.copyOf(failedHopCauses);
            Objects.requireNonNull(backendName, "backendName must not be null");
        }
    }

    /** Raw failure-attribution snapshot safe to create while lifecycleLock is held. */
    private record StreamStartAttempt(
            String backendName,
            DeviceId device,
            StreamStartFailure.Operation operation) {

        private StreamStartAttempt {
            Objects.requireNonNull(backendName, "backendName must not be null");
            Objects.requireNonNull(device, "device must not be null");
            Objects.requireNonNull(operation, "operation must not be null");
        }
    }

    /** Exact-identity diagnostic association for a failed start invocation. */
    private record FailedStreamStartContext(
            Throwable failure, StreamStartAttempt attempt) {

        private FailedStreamStartContext {
            Objects.requireNonNull(failure, "failure must not be null");
            Objects.requireNonNull(attempt, "attempt must not be null");
        }
    }

    /** One active public start invocation, including reentrant starts. */
    private static final class FailedStreamStartFrame {
        private StreamStartAttempt attempt;
        private FailedStreamStartContext context;
    }

    /** Thread-confined active frames plus bounded completed contexts. */
    private static final class FailedStreamStartContexts {
        private final Deque<FailedStreamStartFrame> active = new ArrayDeque<>();
        private final Deque<FailedStreamStartContext> completed = new ArrayDeque<>();

        Deque<FailedStreamStartFrame> active() {
            return active;
        }

        Deque<FailedStreamStartContext> completed() {
            return completed;
        }
    }

    /** Opens an invocation frame without invalidating an active outer call. */
    private void beginStreamStartInvocation() {
        FailedStreamStartContexts contexts = failedStreamStartContexts.get();
        if (contexts.active().isEmpty()) {
            // A new top-level lifecycle occurrence invalidates any failure a
            // previous caller chose not to consume.
            contexts.completed().clear();
        }
        contexts.active().addFirst(new FailedStreamStartFrame());
    }

    /** Completes the current frame after its post-unlock announcements. */
    private void finishStreamStartInvocation() {
        FailedStreamStartContexts contexts = failedStreamStartContexts.get();
        FailedStreamStartFrame frame = contexts.active().pollFirst();
        if (frame == null) {
            failedStreamStartContexts.remove();
            throw new IllegalStateException("no audio stream-start invocation is active");
        }
        if (frame.context != null) {
            contexts.completed().addFirst(frame.context);
            while (contexts.completed().size() > MAX_COMPLETED_STREAM_START_CONTEXTS) {
                contexts.completed().removeLast();
            }
        }
        if (contexts.active().isEmpty() && contexts.completed().isEmpty()) {
            failedStreamStartContexts.remove();
        }
    }

    /** Records the provision endpoint read by a fresh start invocation. */
    private void rememberRequestedStreamStartAttempt(StreamingProvision provision) {
        if (provision != null) {
            rememberStreamStartAttempt(
                    provision.requestedBackendName(), provision.requestedDevice(),
                    StreamStartFailure.Operation.START);
        }
    }

    /** Replaces the active invocation's raw attempt snapshot under lifecycleLock. */
    private void rememberStreamStartAttempt(
            String backendName,
            DeviceId device,
            StreamStartFailure.Operation operation) {
        FailedStreamStartFrame frame =
                failedStreamStartContexts.get().active().peekFirst();
        if (frame == null) {
            throw new IllegalStateException("no audio stream-start invocation is active");
        }
        frame.attempt = new StreamStartAttempt(backendName, device, operation);
    }

    /** Records the concrete ladder endpoint whose start failure may propagate. */
    private void rememberStreamStartAttempt(BackendStreamRung rung) {
        rememberStreamStartAttempt(
                rung.backend().name(), rung.device(), StreamStartFailure.Operation.START);
    }

    /** Binds the exact propagated object to the active attempt while locked. */
    private void bindFailedStreamStart(Throwable failure) {
        FailedStreamStartFrame frame =
                failedStreamStartContexts.get().active().peekFirst();
        if (frame == null) {
            throw new IllegalStateException("no audio stream-start invocation is active");
        }
        if (frame.attempt != null) {
            frame.context = new FailedStreamStartContext(failure, frame.attempt);
        }
    }

    /**
     * Walks the provision's ladder in order. First successful open wins and
     * is returned WITHOUT publishing: the failed-hop causes travel on the
     * {@link OpenedRung} so {@link #startAudioOutput()} can publish them
     * after the pump start settles and the events can honestly name the rung
     * that ended up carrying the stream (story 316 review — an event must
     * never name as active a stream whose pump never started). Only the
     * all-rungs-failed path RECORDS its events here, with the literal
     * {@code "none"}: no stream became active, so those events are already
     * truthful. Recording rather than publishing is what lets the caller
     * deliver them once {@link #lifecycleLock} is released (story 316
     * re-review) — nothing outward-facing may be called from inside this
     * walk.
     *
     * <p>The hop list is SEEDED with
     * {@link StreamingProvision#pendingFailedHopCauses()} (story 316 review):
     * a request the app layer's availability/streaming gate rejected never
     * reaches the ladder, so this walk would record no failed hop for it and
     * a fallback head that opens first try would make {@code requested !=
     * active} a silent substitution on the EventBus seam. Seeding — rather
     * than publishing at gate time — is what lets those events name the rung
     * that actually won, which is only known to the caller.</p>
     *
     * <p>Those pending causes are re-seeded on EVERY open, not consumed by
     * the first one: {@link StreamingProvision} is immutable and nothing
     * clears the list, so a gate-refused request republishes its
     * {@link BackendFallbackEvent} on every Play for the life of that
     * provision — until a reconfigure installs a new one. That is deliberate
     * (the substitution is still true on the tenth open as on the first),
     * but it means the stream is REPETITIVE rather than one-shot. Today the
     * only consumer is {@code JournalEventRecorder}, so the cost is
     * crash-journal noise; anyone adding a UI subscriber must de-duplicate
     * or it will toast on every Play.</p>
     *
     * <p>Each rung is first asked {@link AudioBackend#supportsStreaming()}
     * (story 316 review, engine-side guard): the app layer's availability
     * gate keeps non-streaming backends off the ladder in production, but
     * the engine is the authority that actually opens a stream, and a
     * backend whose streaming path is unavailable on this host — ASIO with
     * an {@code asioshim} that lacks the story-311 symbols, say — would
     * otherwise open an honest-looking handle whose {@code sink} discards
     * every block: silence with nothing in the log. Refusing it inside the
     * per-rung {@code try} makes it an ordinary failed hop — a published
     * {@link BackendFallbackEvent} and a fall-through to the next rung —
     * rather than a silent stream.</p>
     *
     * <p>A rung that FAILED has its handle given back before the walk
     * advances (story 316 re-review). {@link AudioBackend#open(DeviceId,
     * com.benesquivelmusic.daw.sdk.audio.AudioFormat, int)} promises no
     * rollback of a partial acquisition, so a rung that took a native handle
     * and then threw would keep holding the device while the next rung opens
     * it: two backends on one device, which is precisely the
     * no-parallel-stream invariant this ladder exists to protect. See
     * {@link #closeFailedHop(BackendStreamRung, Throwable)} for why that
     * close can never mask — nor be mistaken for — the hop failure.</p>
     *
     * <p>When that release does NOT succeed, the walk is ABANDONED rather
     * than continued. "Does not succeed" is
     * {@link #closeFailedHop(BackendStreamRung, Throwable)} answering
     * {@code false}, and it covers THREE outcomes: the close threw, the close
     * was skipped because that backend's control panel is open, or the close
     * RETURNED and the backend reported that it had not actually given the
     * handle back ({@link AudioBackend#isReleasePending()} — story 316
     * re-review). The third is why a quiet return from {@code close()} is not
     * enough to justify advancing: {@code AsioBackend.open()} can fail while
     * DEFERRING its driver-shim release, and its {@code close()} then returns
     * normally over a shim that still holds its ownership claim. The walk
     * stops in all three — but only for a rung that actually reached
     * {@code open()}, which is what the {@code openAttempted} local tracks.
     * The distinction is the whole point, and it is load-bearing in
     * production:</p>
     * <ul>
     *   <li>A rung whose {@code open()} was ATTEMPTED may hold the device
     *       whatever happened next, so an unreleasable handle on it means a
     *       fallback rung would open BESIDE it. That is the two-streams-on-
     *       one-device bug this ladder exists to prevent, so the walk stops
     *       and this method throws a new {@link AudioBackendException} naming
     *       the rung, with the hop failure as its cause — so when a close was
     *       attempted and threw, that close failure travels too, suppressed
     *       on the cause. A close that RETURNED with the release deferred
     *       carries no exception of its own, so nothing is suppressed and the
     *       cause is simply the hop failure; the log line
     *       {@link #closeFailedHop(BackendStreamRung, Throwable)} writes is
     *       what tells the two apart. The failed hops recorded so far, this
     *       one included, are still recorded for publication naming
     *       {@code "none"} active: nothing became active.</li>
     *   <li>A rung refused BEFORE {@code open()} —
     *       {@link #requireStreamingSupport(BackendStreamRung)} and
     *       {@link #requireRenderableNegotiation} both throw ahead of it —
     *       holds no device, so a NON-release on it is spurious and the
     *       walk falls through to the next rung exactly as it always has.
     *       That is true whichever of the three shapes the non-release takes,
     *       a deferred release included: the rung was never asked for the
     *       device, so whatever its backend is still holding is not this
     *       walk's to wait for. This is the ASIO path: when {@code asioshim}
     *       lacks the story-311
     *       streaming symbols, {@code requireStreamingSupport} refuses that
     *       rung, and that refusal must still reach PortAudio or Java
     *       Sound.</li>
     * </ul>
     *
     * <p>A rung whose {@code open} SUCCEEDS is still refused when the caller
     * asked for {@link CaptureRequirement#REQUIRED} and the stream it opened
     * has no capture channels (story 316 review). That check —
     * {@link #requireCaptureOpened(BackendStreamRung, CaptureRequirement)} —
     * is the ONLY guard that runs after {@code open} rather than before it,
     * because the count is not knowable until the driver has answered, and it
     * is deliberately inside the per-rung {@code try} so a capture-less rung
     * is an ORDINARY failed hop: its handle is given back, a
     * {@link BackendFallbackEvent} carries the reason, and the walk falls
     * through to the next rung. An ASIO head that exposes no inputs should
     * let PortAudio take the recording. Being after {@code open} also means
     * {@code openAttempted} is already {@code true}, so a capture-less rung
     * whose CLOSE fails abandons the walk under the same rule as any other
     * hop that reached {@code open} — it may still hold the device.</p>
     *
     * @param provision     the ladder to walk
     * @param announcements collects the failed hops' events when every rung
     *                      failed, and when a {@link RuntimeException} hop's
     *                      unreleasable handle abandons the walk; an
     *                      {@link Error} hop abandons the walk WITHOUT
     *                      collecting any; delivered by the caller after the
     *                      unlock
     * @param capture       passed to every rung's
     *                      {@link AudioBackend#open(DeviceId,
     *                      com.benesquivelmusic.daw.sdk.audio.AudioFormat,
     *                      int, CaptureRequirement)} as a directive, AND
     *                      verified afterwards against
     *                      {@link AudioBackend#openedInputChannels()} —
     *                      the directive's default body ignores it, so the
     *                      verification is what makes the guarantee hold
     * @return the rung that opened, with its negotiated format and the causes
     *         of every hop that failed before it
     * @throws AudioBackendException a NEW exception, caused by the hop
     *                          failure, when a rung that had reached
     *                          {@code open()} could not give its handle back
     *                          — the walk is ABANDONED rather than continued
     *                          onto a fallback rung
     * @throws RuntimeException the FIRST rung's failure when every rung failed
     *                          — which, under
     *                          {@link CaptureRequirement#REQUIRED}, includes
     *                          every rung that opened without capture
     * @throws Error            a hop's own {@code Error}, after that rung's
     *                          handle has been given back OR the attempt to
     *                          give it back has been reported as failed —
     *                          {@link #closeFailedHop(BackendStreamRung,
     *                          Throwable)} answers {@code false} when the
     *                          close threw, when a control panel made it
     *                          unsafe to attempt, and when it returned with
     *                          the backend still holding the handle, and the
     *                          log records which of the three happened. The
     *                          walk is ABANDONED in every case, which is what
     *                          makes the unreleased case safe to report
     *                          rather than act on; see the catch
     */
    private OpenedRung openLadder(StreamingProvision provision,
                                  PendingAnnouncements announcements,
                                  CaptureRequirement capture) {
        com.benesquivelmusic.daw.sdk.audio.AudioFormat requested =
                new com.benesquivelmusic.daw.sdk.audio.AudioFormat(
                        format.sampleRate(), format.channels(), format.bitDepth());
        RuntimeException firstFailure = null;
        // Gate rejections FIRST: they happened before the ladder existed, so
        // publishing them ahead of this walk's own failures keeps the event
        // order the chronological order of the fallbacks.
        List<String> failedHopCauses = new ArrayList<>(provision.pendingFailedHopCauses());
        for (BackendStreamRung rung : provision.ladder()) {
            // Whether this rung's backend was ever asked for the device. The
            // two guards below throw BEFORE open(), so a rung they refuse
            // holds nothing and a failed close on it is spurious; a rung that
            // reached open() may hold the device whatever open() did next.
            boolean openAttempted = false;
            try {
                requireStreamingSupport(rung);
                com.benesquivelmusic.daw.sdk.audio.AudioFormat negotiated =
                        rung.backend().negotiateFormat(requested);
                requireRenderableNegotiation(rung, requested, negotiated);
                CaptureRoutingPlan plan = captureRoutingPlan;
                if (capture == CaptureRequirement.REQUIRED && plan != null && !plan.sources().isEmpty()) {
                    if (rung.backend() != plan.backend()) {
                        CaptureRoutingPlan.Route explicit = captureRouteRequests.stream().filter(route -> route.hasExplicitDevice() && !route.routing().isNone()).findFirst().orElse(null);
                        if (explicit != null) throw new AudioBackendException("Track '" + explicit.name() + "', "
                                + CaptureRoutingPlan.describe(plan.sources().get(plan.trackSources().get(explicit.id())).device())
                                + ": capture cannot preserve this device on backend '" + rung.backend().name() + "'");
                        plan = CaptureRoutingPlan.resolveSnapshots(rung, captureRouteRequests, rung.backend().listDevices(), true);
                    }
                    CaptureRoutingPlan.Source input = plan.sources().getFirst();
                    openAttempted = true;
                    CaptureRequirement inputRequirement = inputSourcePreviouslyValidated(plan, 0)
                            ? CaptureRequirement.OPTIONAL : capture;
                    rung.backend().open(rung.device(), negotiated, format.bufferSize(), inputRequirement, input.device(), input.requestedChannels());
                    captureRoutingPlan = plan;
                } else {
                    openAttempted = true;
                    rung.backend().open(rung.device(), negotiated, format.bufferSize(), capture);
                }
                // AFTER the open, inside the same try: the only guard that
                // cannot run earlier, because the capture channel count is
                // not knowable until the driver has answered (story 316
                // review). A refusal here is an ordinary failed hop — the
                // handle goes back through closeFailedHop and the walk
                // continues onto a rung that may have inputs.
                requireCaptureOpened(rung, capture);
                return new OpenedRung(
                        rung,
                        negotiated,
                        failedHopCauses,
                        rung.backend().name());
            } catch (RuntimeException hopFailure) {
                // FIRST, before any bookkeeping: give the rung's handle back
                // so no partial acquisition outlives the hop (story 316
                // re-review).
                boolean released = closeFailedHop(rung, hopFailure);
                if (!released && openAttempted) {
                    retainFailedHop(rung, requested);
                    // This new abandonment exception is the object that
                    // propagates, so its attribution belongs to THIS terminal
                    // rung even when an earlier ordinary hop failure was
                    // already remembered.
                    rememberStreamStartAttempt(rung);
                    // The rung reached open() and its handle could NOT be
                    // given back, so it may still hold the device. Walking on
                    // would open a fallback rung beside it — two backends on
                    // one device, the exact invariant this ladder exists to
                    // protect. The record is completed first so the published
                    // events still describe every hop that failed.
                    failedHopCauses.add(causeMessage(hopFailure));
                    announcements.fallbacks(provision, failedHopCauses, "none", "none");
                    LOG.log(Level.SEVERE,
                            "Backend ladder hop failed and its handle could not be released: "
                                    + rung.backend().name() + " may still hold device '"
                                    + rung.device().name() + "'. The ladder walk is ABANDONED"
                                    + " rather than continued onto a fallback rung",
                            hopFailure);
                    throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                            "Cannot open an audio stream: " + rung.backend().name()
                                    + " failed to open device '" + rung.device().name()
                                    + "' and its handle could not be released, so it may"
                                    + " still hold that device. Opening a fallback rung"
                                    + " beside it would put two backends on one device, so"
                                    + " the ladder walk is abandoned; retry once the handle"
                                    + " is released",
                            hopFailure);
                }
                if (firstFailure == null) {
                    firstFailure = hopFailure;
                    // All released hops may fail, in which case this exact
                    // object is rethrown below. The requested endpoint can be
                    // absent from the ladder after the availability gate, so
                    // bind the first concrete rung alongside its exception.
                    rememberStreamStartAttempt(rung);
                }
                failedHopCauses.add(causeMessage(hopFailure));
                LOG.log(Level.WARNING,
                        "Backend ladder hop failed: " + rung.backend().name()
                                + " could not open device '" + rung.device().name() + "'",
                        hopFailure);
            } catch (Error hopError) {
                // An Error leaks a partial acquisition exactly like a
                // RuntimeException does, so the handle is given back the same
                // way — or the failure to give it back is REPORTED, which is
                // the only honest thing to log when closeFailedHop answers
                // false. The walk STOPS here either way (story 316
                // re-review, E4).
                //
                // Closing and rethrowing, rather than closing and walking on,
                // is the deliberate half-measure: the leak this unwind exists
                // for is fixed either way, while continuing would allocate a
                // second rung's native buffers and render pipeline after an
                // OutOfMemoryError, and would bury an InternalError under a
                // fallback that "worked". The ladder's purpose is to route
                // around a DEVICE refusal, and the SDK contract says a
                // backend signals those with AudioBackendException — not with
                // an Error. A rung whose native binding is broken on this
                // host is not an Error case either: the shims capture their
                // own linkage failures and report
                // AudioBackend#supportsStreaming() false, which this walk
                // already treats as an ordinary failed hop.
                //
                // The verdict is KEPT rather than discarded: closeFailedHop
                // answers false when the close threw, when a control panel
                // made it unsafe to attempt, and when the close RETURNED
                // with the backend still holding the handle (all three the
                // two-backends-on-one-device case), and a maintainer reading
                // this SEVERE line is reading it to find out whether the
                // device is free.
                // This exact Error is propagated immediately, so its concrete
                // rung supersedes the requested endpoint and any earlier
                // recoverable hop.
                rememberStreamStartAttempt(rung);
                boolean released = closeFailedHop(rung, hopError);
                if (!released && openAttempted) retainFailedHop(rung, requested);
                LOG.log(Level.SEVERE,
                        "Backend ladder hop failed with an Error: " + rung.backend().name()
                                + " on device '" + rung.device().name() + "'. "
                                + (released
                                        ? "The rung's handle was released"
                                        : "The rung's handle could NOT be released, so it"
                                                + " may still hold that device")
                                + ", and the ladder walk is ABANDONED"
                                + " rather than continued onto a fallback rung",
                        hopError);
                throw hopError;
            }
        }
        // Recorded, not published: the caller delivers it once the lifecycle
        // lock is released (story 316 re-review).
        announcements.fallbacks(provision, failedHopCauses, "none", "none");
        throw firstFailure;
    }

    /**
     * Retains a partial acquisition so its generation-fenced cleanup can retry
     * release. The handle is tracked first and its counters attached last
     * (story 337, rulings E4, E78 and E95): the retained handle's counters
     * count until it goes, and a {@link VirtualMachineError} from its report
     * leaves the handle tracked for that retry.
     */
    private void retainFailedHop(BackendStreamRung rung, com.benesquivelmusic.daw.sdk.audio.AudioFormat requested) {
        openBackend = rung.backend();
        openDevice = rung.device();
        openSdkFormat = requested;
        streamGeneration = pendingStreamGeneration == null ? new Object() : pendingStreamGeneration;
        streamState = StreamState.RELEASE_PENDING;
        audioHealth.attachBackendCounters(rung.backend()::name, rung.backend()::threadCounters);
    }

    /**
     * Gives a FAILED ladder rung's handle back before the walk advances, and
     * REPORTS whether that succeeded (story 316 re-review). A backend's
     * {@code open} may acquire a native handle and then throw — the SDK
     * contract promises no rollback — and a rung left holding one would still
     * own the device while the fallback rung opens and renders through it:
     * two live streams on one device. Closing here bounds a partial
     * acquisition to the hop that made it; the {@code boolean} is what lets
     * {@link #openLadder} refuse to advance when the bound could not be
     * placed.
     *
     * <p>The rung may also have failed BEFORE {@code open} was ever called —
     * {@link #requireStreamingSupport(BackendStreamRung)} and
     * {@link #requireRenderableNegotiation} both throw ahead of it — so this
     * closes backends that were never opened. That is safe: every in-tree
     * backend's {@code close()} is guarded and idempotent
     * ({@code AsioBackend} null-guards each shim under its driver lock,
     * {@code JavaxSoundBackend} null-guards its lines,
     * {@code CallbackBackendAdapter} gates the stream teardown on its own
     * {@code open} flag, {@code MockAudioBackend} closes idempotent
     * publishers) — and a rung that only negotiated may still have
     * INITIALIZED its driver, which this is the one chance to give back.
     * A {@code false} from such a rung is SPURIOUS, and this method cannot
     * tell the two apart: it does not know whether {@code open} was reached.
     * {@link #openLadder} does, and pairs this verdict with its own
     * {@code openAttempted} flag before deciding to abandon the walk — which
     * is what keeps a streaming-refused ASIO rung falling through to
     * PortAudio or Java Sound.
     *
     * <p>A close is not even ATTEMPTED while that backend's native control
     * panel is open ({@link #beginControlPanelSession(AudioBackend)}): it
     * would free the native state the modal dialog is running on. The verdict
     * is then {@code false} — the handle really was not released — which is
     * the honest answer and the one that stops the walk from opening a
     * fallback rung beside it.
     *
     * <p>A close that RETURNS is not automatically a release either (story
     * 316 re-review). {@link #releaseDeferredBy(AudioBackend)} asks the
     * backend, and a {@code true} there is reported as the same
     * {@code false} verdict, for the same reason. This is the case the
     * REPORTED finding was about, and it is reachable in production exactly
     * where it hurts most: {@code AsioBackend.open()} is where a driver-shim
     * release gets deferred, so the rung whose {@code open} just failed is
     * the likeliest one to be holding a queued teardown. Its {@code close()}
     * then returns normally — the Java-side fields were already cleared — and
     * before this check the walk read that as an ordinary released hop and
     * opened PortAudio or Java Sound over a device the ASIO driver may still
     * have been acquiring. Nothing is attached to {@code hopFailure} on this
     * path: there is no exception to attach, and the recorded cause must keep
     * describing the OPEN failure.
     *
     * <p>A close that itself fails must never replace the hop failure: it is
     * attached as a {@linkplain Throwable#addSuppressed suppressed}
     * exception on {@code hopFailure} — the very exception the caller may
     * rethrow as {@code firstFailure} or wrap as the abandonment's cause, and
     * whose message {@link #causeMessage(RuntimeException)} records — so the
     * recorded cause and the published {@link BackendFallbackEvent} keep
     * describing the OPEN failure, the actionable one, with the close failure
     * carried alongside rather than in place of it. That property is
     * unchanged; what it no longer implies is that the walk CONTINUES. Not
     * masking the hop failure and not advancing past an unreleased handle are
     * two different guarantees, and this helper now serves both — reporting
     * the release, never rewriting the failure.
     *
     * <p>Both catches are widened to {@code Error} (story 316 re-review, E4).
     * The OUTER one because the leak an {@code Error} leaves behind is the
     * same partial native acquisition a {@code RuntimeException} leaves — see
     * {@link #openLadder} for why that hop still aborts the walk. The INNER
     * one because "a close failure never masks the hop failure" has to hold
     * for every throwable a {@code close()} can raise: an escaping
     * {@code Error} here would REPLACE the actionable open failure with a
     * teardown failure. It is reported as a non-release exactly like a
     * {@code RuntimeException}, because an unreleased handle is unreleased
     * whatever the close threw.</p>
     *
     * @param rung       the rung whose hop failed
     * @param hopFailure the hop failure being recorded; a close failure is
     *                   suppressed onto it
     * @return {@code true} when the rung's handle was released, {@code false}
     *         in three cases — the close threw, it was skipped for an open
     *         control panel, or it returned with the backend still holding
     *         the handle
     */
    private boolean closeFailedHop(BackendStreamRung rung,
                                   Throwable hopFailure) {
        if (controlPanelOpenOn(rung.backend())) {
            LOG.severe("Backend ladder hop failed and its handle is deliberately RETAINED: "
                    + rung.backend().name() + " has its native control panel open, and"
                    + " closing it would free the native state that modal dialog is running"
                    + " on. The rung may still hold device '" + rung.device().name() + "'");
            return false;
        }
        try {
            rung.backend().close();
            if (releaseDeferredBy(rung.backend())) {
                // The close RETURNED and the handle still did not come back.
                // Nothing is attached to hopFailure: there is no exception to
                // attach, and the recorded cause must keep describing the
                // OPEN failure.
                LOG.severe("Backend ladder hop failed and its handle is deliberately"
                        + " RETAINED: " + rung.backend().name() + " returned from close()"
                        + " with the release DEFERRED — its driver teardown is queued"
                        + " behind a downcall that has not returned. The rung may still"
                        + " hold device '" + rung.device().name() + "'");
                return false;
            }
            return true;
        } catch (RuntimeException | Error closeFailure) {
            if (closeFailure != hopFailure) {
                // addSuppressed(self) throws, which would REPLACE the hop
                // failure with an IllegalArgumentException from this unwind.
                hopFailure.addSuppressed(closeFailure);
            }
            LOG.log(Level.WARNING,
                    "Backend ladder hop failed and its handle could not be released: "
                            + rung.backend().name() + " may still hold device '"
                            + rung.device().name() + "'",
                    closeFailure);
            return false;
        }
    }

    /**
     * Refuses a rung whose backend cannot stream on this host (story 316
     * review). {@link AudioBackend#supportsStreaming()} is the backend's own
     * word that {@code sink} reaches the device — for ASIO it is now a live
     * probe of the native shim's streaming symbols rather than a constant —
     * so the engine, which is the authority that opens streams, asks it
     * here rather than trusting the app layer's gate to have asked first.
     *
     * <p>Called inside {@link #openLadder(StreamingProvision,
     * PendingAnnouncements, CaptureRequirement)}'s per-rung
     * {@code try} BEFORE negotiation, so the refusal costs the rung nothing
     * and fails like any refused open: the ladder falls through and the hop
     * publishes a {@link BackendFallbackEvent} carrying this message.</p>
     *
     * @throws AudioBackendException if the backend reports no streaming path
     */
    private static void requireStreamingSupport(BackendStreamRung rung) {
        if (rung.backend().supportsStreaming()) {
            return;
        }
        throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.NOT_AVAILABLE,
                rung.backend().name() + " cannot stream on this host: its streaming"
                        + " path is unavailable, so the ladder skipped it");
    }

    /**
     * Rejects a negotiated format the engine cannot actually render (story
     * 316 review). Only the BIT DEPTH may be renegotiated today: the engine
     * renders through a SINGLE {@link RenderPipeline} allocated in
     * {@link #start()} for {@code format.channels()} planes at
     * {@code format.sampleRate()}, and {@link EngineStreamPump} interleaves
     * exactly that shape. A negotiated format with a different channel count
     * would therefore make every {@link AudioBackend#sink(AudioBlock)} reject
     * the block, and a different sample rate would merely RELABEL
     * un-resampled audio — audible as a pitch shift, with nothing in the log.
     * Bit depth is safe because it is the backend's own encoding concern:
     * the pump always hands over normalized floats.
     *
     * <p>Called inside {@link #openLadder(StreamingProvision,
     * PendingAnnouncements, CaptureRequirement)}'s per-rung
     * {@code try} on purpose, so a violating rung fails like any refused
     * open: the ladder falls through to the next rung and the hop publishes a
     * {@link BackendFallbackEvent} carrying this message as its cause, which
     * makes the mis-negotiation a visible fact rather than silent breakage.
     * Story 317 broadens the backend's concrete encoding negotiation, but
     * render-shape conversion through resampling or re-planing remains
     * deliberately unsupported.</p>
     *
     * @throws AudioBackendException if the sample rate or channel count differs
     */
    private static void requireRenderableNegotiation(
            BackendStreamRung rung,
            com.benesquivelmusic.daw.sdk.audio.AudioFormat requested,
            com.benesquivelmusic.daw.sdk.audio.AudioFormat negotiated) {
        boolean channelsDiffer = negotiated.channels() != requested.channels();
        boolean rateDiffers =
                Double.compare(negotiated.sampleRate(), requested.sampleRate()) != 0;
        if (!channelsDiffer && !rateDiffers) {
            return;
        }
        String differed = channelsDiffer && rateDiffers
                ? "the channel count and the sample rate differ"
                : channelsDiffer ? "the channel count differs" : "the sample rate differs";
        throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.UNUSABLE_FORMAT,
                "Backend " + rung.backend().name() + " negotiated a format the engine"
                        + " cannot render: requested " + requested + " but negotiated "
                        + negotiated + " — " + differed
                        + "; only the bit depth may be renegotiated today");
    }

    /**
     * Refuses a rung whose {@code open} SUCCEEDED but produced no capture
     * channels, when the caller asked for {@link CaptureRequirement#REQUIRED}
     * (story 316 review). The third engine-side per-rung guard, and the one
     * that closes the silent take.
     *
     * <h2>Why it runs AFTER open, not before</h2>
     * <p>Its two siblings —
     * {@link #requireStreamingSupport(BackendStreamRung)} and
     * {@link #requireRenderableNegotiation} — can answer from what the
     * backend already knows, so they run ahead of {@code open()} and cost the
     * rung nothing. This one cannot: the number of capture channels a stream
     * really opened with is not knowable until the driver has answered.
     * {@link AudioDeviceInfo#maxInputChannels()} is an ENUMERATION capability
     * (and may legitimately be {@link AudioDeviceInfo#CHANNEL_COUNT_UNKNOWN},
     * "offered, but not knowable until the driver is loaded"), and the
     * requested channel count is a wish; only
     * {@link AudioBackend#openedInputChannels()} is the outcome. So the rung
     * is opened, asked, and — when the answer is zero — closed again. Paying
     * for one open-and-close on a capture-less head is the price of never
     * shipping a silent take.</p>
     *
     * <h2>Why the ENGINE checks rather than the backend</h2>
     * <p>{@link CaptureRequirement} is a DIRECTIVE, and
     * {@link AudioBackend#open(DeviceId,
     * com.benesquivelmusic.daw.sdk.audio.AudioFormat, int, CaptureRequirement)}
     * ships a {@code default} body that ignores it entirely and delegates to
     * the three-argument {@code open}. A backend that never overrides it
     * therefore honours nothing, and the interface is deliberately unsealed,
     * so out-of-tree backends exist that this tree has never seen. A REQUIRED
     * open returning normally proves nothing on its own; the engine is the
     * authority that actually opens streams, so the engine verifies the
     * outcome. Backends that CAN detect the degradation still override the
     * directive, because failing early attaches the precise native cause and
     * never grabs the device output-only just to have it rejected a moment
     * later — but that is an optimisation on top of this check, never a
     * substitute for it.</p>
     *
     * <h2>Why a throw, and what the throw buys</h2>
     * <p>Called inside {@link #openLadder(StreamingProvision,
     * PendingAnnouncements, CaptureRequirement)}'s per-rung {@code try},
     * immediately after {@code open} returns, so the existing machinery does
     * the rest for free:
     * {@link #closeFailedHop(BackendStreamRung, Throwable)} gives the rung's
     * handle back before the walk advances, so the device is released rather
     * than held by a stream nobody wants; {@code openAttempted} is already
     * {@code true} at this point, so a rung whose CLOSE then fails abandons
     * the walk instead of opening a fallback beside a backend that may still
     * hold the device; and otherwise the walk simply falls through to the
     * next rung. That fall-through is the desired behaviour, not a
     * consolation: an ASIO head whose driver exposes no inputs should let
     * PortAudio take the recording, and the refusal is published as an
     * ordinary {@link BackendFallbackEvent} carrying this message.</p>
     *
     * <p>Under {@link CaptureRequirement#OPTIONAL} this is a no-op, which is
     * what keeps the playback contract byte-for-byte unchanged: a
     * playback-only interface, or an ASIO4ALL with only speakers enabled,
     * must still open.</p>
     *
     * <p>A frozen physical input plan has one deliberate exception: every
     * route on its primary source was previously proven on this same backend
     * and device. If that source shrank to zero channels, the output clock
     * still drives a positive-duration silent take and the unavailable route
     * is persisted and warned by the recording pipeline. Unproven routes
     * retain the refusal above.</p>
     *
     * @param rung    the rung whose {@code open} has just returned
     * @param capture what the caller asked for; {@link
     *                CaptureRequirement#OPTIONAL} makes this a no-op
     * @throws AudioBackendException if {@code capture} is
     *                               {@link CaptureRequirement#REQUIRED} and
     *                               the backend reports no capture channels
     *                               on the stream it just opened
     */
    private void requireCaptureOpened(BackendStreamRung rung,
                                             CaptureRequirement capture) {
        if (capture != CaptureRequirement.REQUIRED) {
            return;
        }
        int openedInputChannels = rung.backend().openedInputChannels();
        if (openedInputChannels > 0) {
            return;
        }
        CaptureRoutingPlan plan = captureRoutingPlan;
        if (plan != null && plan.backend() == rung.backend() && !plan.sources().isEmpty()
                && inputSourcePreviouslyValidated(plan, 0)) {
            return;
        }
        throw new AudioBackendException(
                "Backend " + rung.backend().name() + " opened device '"
                        + rung.device().name() + "' with no capture channels ("
                        + openedInputChannels + "), so this stream could never record."
                        + " A recording open must not degrade to output-only — that is"
                        + " what produces a silent take — so the rung is refused and its"
                        + " handle given back");
    }

    /**
     * Publishes one {@link BackendFallbackEvent} per failed ladder hop.
     * Non-RT context — runs on the lifecycle caller's thread.
     */
    private static void publishFallbackEvents(StreamingProvision provision,
                                              List<String> failedHopCauses,
                                              String activeBackend,
                                              String activeDevice) {
        for (String cause : failedHopCauses) {
            EventBusPublisher.publish(new BackendFallbackEvent(
                    provision.requestedBackendName(),
                    // The provision's carried requested device, NOT the first
                    // rung's: when the app layer's availability/streaming gate
                    // rejected the requested backend, the ladder already starts
                    // on a FALLBACK rung, so the first rung's device belongs to
                    // that fallback and would be paired with the user's
                    // requested backend name here (story 316 review).
                    provision.requestedDevice().name(),
                    activeBackend,
                    activeDevice,
                    cause));
        }
    }

    private static String causeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        return message != null ? message : failure.toString();
    }

    /**
     * Starts the render pump on the backend a ladder rung has just opened,
     * claiming the transport's RT clock <em>before</em> the pump start and
     * unwinding both the claim and the handle when the start fails.
     *
     * <p>Story 315 review, carried onto the pump — the pump may call
     * {@link #processBlock} before its start call returns, so claiming
     * afterwards would leave a window in which the render thread advanced
     * the transport while UI seeks still applied inline. Claiming first
     * closes that window: a seek issued in it is queued and applied by the
     * first rendered block. Should the start then fail, the claim is
     * released first — which drains that queued seek inline instead of
     * stranding it — and the handle is given back best-effort: a close that
     * also fails leaves the stream {@link StreamState#RELEASE_PENDING} and
     * is attached as a suppressed exception, never masking the start
     * failure. The close is SKIPPED entirely, leaving the same
     * {@code RELEASE_PENDING} with the backend still tracked, while that
     * backend's native control panel is open
     * ({@link #beginControlPanelSession(AudioBackend)}) — closing the handle
     * would free the native state the modal dialog is running on, and
     * {@link #endControlPanelSession(AudioBackend)} drains it instead. A
     * close that RETURNS is not read as a release either (story 316
     * re-review): when {@link #releaseDeferredBy(AudioBackend)} reports the
     * backend still holding the handle, the unwind leaves that same
     * {@code RELEASE_PENDING} with the backend TRACKED rather than forgetting
     * it, because a handle nobody tracks is a handle nobody retries. The
     * start failure is rethrown unchanged on every one of those paths. The
     * unwind covers <em>every</em> throwable from the start
     * call — a start that escaped it would leave the engine {@code RUNNING}
     * with the clock claimed and nothing driving, a permanent wedge.</p>
     *
     * <p>The backend's counters are attached to the engine's
     * {@link AudioHealthRecord} as the first step of that same unwound
     * region (story 337, rulings E4, E78 and E95). A report that throws
     * anything but a {@link VirtualMachineError}, or is {@code null}, is
     * absorbed by the record's guard and the stream opens as chosen; a
     * {@link VirtualMachineError} from it fails the start through the unwind
     * above, so the opened handle is never left behind.</p>
     *
     * @param backend          the backend whose handle the ladder just opened
     * @param negotiatedFormat the format that rung actually opened at
     * @param announcements    collects the RT-clock release a failed start
     *                         owes; delivered by the caller after the unlock
     * @throws RuntimeException the pump-start failure, rethrown as-is after
     *                          the unwind (an {@link Error} unwinds the same
     *                          way)
     */
    private void startOpenedStream(AudioBackend backend,
                                   com.benesquivelmusic.daw.sdk.audio.AudioFormat negotiatedFormat,
                                   PendingAnnouncements announcements) {
        streamState = StreamState.RUNNING;
        claimTransportClock();
        try {
            // Story 337, rulings E4, E78 and E95: the open backend's own thread
            // counters are read live by the health record until the stream
            // closes, then folded. First inside the unwound region, so a
            // VirtualMachineError from the backend's report closes the opened
            // handle and fails the start like any other start failure.
            audioHealth.attachBackendCounters(backend::name, backend::threadCounters);
            capturedInputLoss.attachStream(backend);
            EngineStreamPump newPump = newRenderDrive(backend, negotiatedFormat);
            newPump.start();
            this.pump = newPump;
        } catch (RuntimeException | Error startFailure) {
            // The pump is not running, and the backend still holds the
            // handle — until the close below both RUNS and actually gives it
            // back. Every other outcome (skipped for an open panel, thrown,
            // or returned with the release deferred) leaves this state
            // standing and the engine tracking the handle for a retry.
            streamState = StreamState.RELEASE_PENDING;
            recordClockRelease(announcements);
            if (controlPanelOpenOn(backend)) {
                // Skip the close entirely: it would free the native state the
                // modal control panel is running on. RELEASE_PENDING is
                // already set above, so the engine keeps tracking the handle
                // and endControlPanelSession drains the close.
                LOG.severe("Audio stream failed to start and its handle is deliberately"
                        + " RETAINED: " + backend.name() + " has its native control panel"
                        + " open and closing the handle would free the native state that"
                        + " modal dialog is running on");
            } else {
                try {
                    backend.close();
                    if (releaseDeferredBy(backend)) {
                        // The close RETURNED and the handle still did not
                        // come back. RELEASE_PENDING is already set above and
                        // the backend stays TRACKED — deliberately no
                        // clearOpenStream() — so the retry path survives,
                        // exactly as when the close throws.
                        LOG.severe("Audio stream failed to start and its handle was NOT"
                                + " released: " + backend.name() + " returned from close()"
                                + " with the release DEFERRED, so it may still hold the"
                                + " device. The engine retains the handle; the release is"
                                + " retried by the next start or stop");
                    } else {
                        streamState = StreamState.CLOSED;
                        clearOpenStream();
                    }
                } catch (RuntimeException | Error closeFailure) {
                    // Widened with closeFailedHop's inner catch (story 316
                    // re-review, E4): this method's javadoc promises the close
                    // failure is "attached as a suppressed exception, never
                    // masking the start failure", and that promise has to hold
                    // for an Error too — otherwise a teardown failure REPLACES
                    // the actionable start failure on its way out.
                    startFailure.addSuppressed(closeFailure);
                    LOG.log(Level.WARNING,
                            "Audio stream failed to start and its handle could not be"
                                    + " released; the release is retried by the next start"
                                    + " or stop",
                            closeFailure);
                }
            }
            throw startFailure;
        }
    }

    /**
     * Retries the close a previous stop could not complete — or deliberately
     * deferred — so the backend no longer owns the stale handle and a fresh
     * stream can be opened. Only called in
     * {@link StreamState#RELEASE_PENDING}, where the pump is known stopped
     * and the clock is already released.
     *
     * <p>The close is not even ATTEMPTED while that backend's native control
     * panel is open ({@link #beginControlPanelSession(AudioBackend)}): the
     * open is refused instead, because closing the handle would free the
     * native state the modal dialog is running on, and opening a fresh stream
     * without closing it would put a second backend on the same device. The
     * state stays {@code RELEASE_PENDING} with the backend still tracked, and
     * {@link #endControlPanelSession(AudioBackend)} drains the close when the
     * dialog returns.</p>
     *
     * <p>A close that RETURNS refuses the open just as firmly when the
     * backend then reports that it kept the handle
     * ({@link #releaseDeferredBy(AudioBackend)} — story 316 re-review).
     * Proceeding on a quiet return would be the whole point of this method
     * undone: the fresh ladder open would be the second backend on a device
     * the previous one has not let go of. The state stays
     * {@code RELEASE_PENDING} with the backend tracked there too, so the next
     * start retries — and, the condition being self-clearing, succeeds once
     * the driver's queued teardown completes.</p>
     *
     * @throws AudioBackendException if the backend's control panel is open,
     *                               if the handle still cannot be released,
     *                               or if the close returned with the release
     *                               deferred; the state stays
     *                               {@code RELEASE_PENDING} in all three
     */
    private void releaseRetainedStreamHandle(AudioBackend backend) {
        if (controlPanelOpenOn(backend)) {
            throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                    "Cannot open a new audio stream: the previous stream's handle is still"
                            + " held by " + backend.name() + ", whose native control panel"
                            + " is open — closing the handle would free the native state"
                            + " that modal dialog is running on, and opening without closing"
                            + " it would put a second backend on the same device. Retry once"
                            + " the panel closes");
        }
        try {
            backend.close();
        } catch (RuntimeException closeFailure) {
            throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                    "Cannot open a new audio stream: the previous stream's handle is still"
                            + " held by " + backend.name()
                            + " and could not be released",
                    closeFailure);
        }
        if (releaseDeferredBy(backend)) {
            // The close RETURNED and the handle still did not come back, so
            // the open is refused exactly as it is when the close throws.
            // Neither the state nor the tracking is touched: this method is
            // only ever called in RELEASE_PENDING with `backend` tracked, and
            // leaving both standing is what keeps the retry reachable.
            throw new StreamOpenRefusedException(StreamOpenRefusedException.Reason.PREVIOUS_STREAM_NOT_RELEASED,
                    "Cannot open a new audio stream: the previous stream's handle is still"
                            + " held by " + backend.name() + ", which returned from close()"
                            + " with the release DEFERRED — its driver teardown is queued"
                            + " behind a downcall that has not returned, and opening"
                            + " without releasing it would put a second backend on the same"
                            + " device. Retry once the release completes");
        }
        streamState = StreamState.CLOSED;
        clearOpenStream();
    }

    /**
     * Stops and joins the render pump, if one is running. Never throws.
     *
     * <p>This is also where a {@link #stop()} deferred by an unconfirmed join
     * is DRAINED (story 316 review): every lifecycle path that can quiesce
     * the pump — EIGHT call sites: {@link #stop()}, {@link #stopAudioOutput()},
     * {@link #pauseAudioOutput()}, {@link #requireQuiescedPump()},
     * {@link #abandonStreamOnOutgoingBackend(AudioBackend, PendingAnnouncements)},
     * {@link #start()} (whose {@code startLocked} retries the join to drain
     * the deferred collaborator teardown),
     * {@link #setFormat(AudioFormat)} (which refuses the change while the
     * join stays unconfirmed)
     * and, since the control-panel guard gained its drain,
     * {@link #drainDeferredHandleRelease()}
     * — funnels through
     * this one method, so hanging the drain off its confirmed-quiescence
     * returns is what makes the deferral legitimate rather than a leak with a
     * comment.</p>
     *
     * <p>The two RETAINED-handle closes reach a backend without being
     * textually preceded by a call to this method, and both are nonetheless
     * gated on one. {@link StreamState#RELEASE_PENDING} on its own does NOT
     * prove the pump has exited —
     * {@link #stopLocked(PendingAnnouncements)} enters that state on every
     * {@link #stop()} of a {@code RUNNING} stream, including when its own
     * join timed out — so neither may simply trust the state:
     * {@link #releaseRetainedStreamHandle(AudioBackend)} is reached only past
     * {@link #requireQuiescedPump()}, which re-joins and THROWS the open when
     * the exit is unconfirmed, and {@link #drainDeferredHandleRelease()}
     * calls this method itself and leaves the deferral in place when it
     * returns {@code false}.</p>
     *
     * @return {@code true} when no pump thread can call {@link #processBlock}
     *         any more (no pump existed, or the join was confirmed); on a
     *         timed-out join the pump reference is KEPT so a later stop can
     *         retry the join once the abandoned loop exits on its cleared
     *         running flag
     */
    private boolean stopPump() {
        EngineStreamPump current = this.pump;
        if (current == null) {
            drainDeferredCollaboratorTeardown();
            return true;
        }
        boolean joined = current.stop();
        if (joined) {
            this.pump = null;
            drainDeferredCollaboratorTeardown();
        }
        return joined;
    }

    /**
     * Stops the audio output stream and closes it. Best-effort: backend
     * failures are logged, never thrown.
     *
     * <p>Story 316 — the engine owns the render drive: the pump is stopped
     * and joined first. Only a <em>confirmed</em> join proves nothing can
     * call {@link #processBlock} any more; when the bounded join times out
     * (the pump thread may still be mid-{@code processBlock}), the story-315
     * conservative-preserve rule applies — the transport's RT-clock claim is
     * kept, the backend stays open, and the state stays
     * {@link StreamState#RUNNING} so a later stop retries once the abandoned
     * loop exits on its cleared running flag. After a confirmed join the
     * claim is released (draining any seek queued microseconds earlier
     * rather than stranding it — the story-315 bug class) and the backend
     * close is attempted best-effort: success is {@link StreamState#CLOSED};
     * a refused close is {@link StreamState#RELEASE_PENDING} with the
     * backend retained, and the close is retried by the next stop or before
     * the next open.</p>
     *
     * <p>One case DEFERS that close rather than attempting it: the backend's
     * native control panel is open
     * ({@link #beginControlPanelSession(AudioBackend)}). Closing the handle
     * would free the native state that modal dialog is running on, so the
     * state becomes {@link StreamState#RELEASE_PENDING} with the backend
     * retained and nothing is closed. Output really is stopped — the pump has
     * joined and the claim is released — so this returns {@code true}; see
     * the return-value paragraph below.
     * {@link #endControlPanelSession(AudioBackend)} drains that close when
     * the panel returns.</p>
     *
     * <p>The BACKEND can defer it too, and that one is the close's own
     * verdict rather than the engine's (story 316 re-review). An
     * {@code AsioBackend} whose driver shim has queued its teardown behind an
     * over-budget downcall returns from {@code close()} normally and then
     * reports {@link AudioBackend#isReleasePending()} — so a close that
     * returned is read through {@link #releaseDeferredBy(AudioBackend)}
     * before it is believed. A deferred release lands in exactly the state a
     * FAILED close does: {@link StreamState#RELEASE_PENDING} with the backend
     * retained, the release retried by the next start or stop, and this
     * method still returning {@code true} — the pump has joined either
     * way.</p>
     *
     * <p>A subsequent call to {@link #startAudioOutput()} will open a fresh
     * stream once the handle is released.</p>
     *
     * <p>The return value reports QUIESCENCE, not success (story 316 review):
     * {@code false} means only that a thread may still be inside
     * {@link #processBlock(float[][], float[][], int)}, which is the one
     * condition under which a caller must not tear anything shared down or
     * open anything new. No retained handle is reported as {@code false} —
     * not a failed close, not a panel-deferred one, and not one the BACKEND
     * deferred: in all three the pump is confirmed gone
     * and the engine merely retains a handle it will release itself (on the
     * next start or stop, or from
     * {@link #endControlPanelSession(AudioBackend)}), and conflating that
     * with a live render thread would make callers defer work that is
     * perfectly safe to do.</p>
     *
     * <p>The result is therefore only interesting to a caller that is about
     * to do one of those two things. A caller that merely stops the transport
     * and refreshes its own UI state — {@code TransportController}'s stop and
     * post-roll paths, say — owns nothing shared, releases nothing and opens
     * nothing, so DISCARDING the result is correct there rather than a
     * dropped error: a deferred stop retries on its own (the next stop, or
     * before the next open), and there is nothing for such a caller to do
     * differently in the meantime.</p>
     *
     * <p>The two paths that DO tear down or reopen are each protected
     * differently, and only one of them reads this value:</p>
     * <ul>
     *   <li><strong>Application shutdown</strong> BRANCHES on it. It is the
     *       one caller that frees backend instances outright, and nothing
     *       downstream can re-check quiescence for it, so
     *       {@code DefaultAudioEngineController.closeProvisionBackendsOnceQuiesced()}
     *       retries the stop and skips the closes entirely when the verdict
     *       stays {@code false}.</li>
     *   <li><strong>The settings-apply reconfigure</strong> BRANCHES on it
     *       too (story 316 re-review — this bullet used to claim the
     *       opposite, and the claim was false). The engine's own refusal
     *       SITES — FOUR of them now — cover only PART
     *       of a reconfigure: {@link #setStreamingProvision(StreamingProvision)}
     *       refuses the whole swap whenever the outgoing handle cannot be
     *       given back — an unconfirmed pump exit, an open control panel, a
     *       close that failed, or a close that returned with the backend
     *       still holding the handle, every one of them throwing
     *       {@code AudioBackendException} out of
     *       {@link #abandonStreamOnOutgoingBackend(AudioBackend, PendingAnnouncements)}
     *       — {@link #requireQuiescedPump()} refuses the reopen inside
     *       {@link #startAudioOutput()},
     *       {@link #releaseRetainedStreamHandle(AudioBackend)} refuses that
     *       same reopen when the previous handle is still held, and
     *       {@link #openLadder} abandons the walk when a hop that reached
     *       {@code open()} could not give its handle back. NONE of the four
     *       runs on a FORMAT-ONLY
     *       change: no provision is rebuilt when the requested endpoint is
     *       unchanged, and nothing is reopened while output was not open —
     *       which also keeps the last two, both of which live on the open
     *       path, out of it.
     *       That path's only engine-side gate is
     *       {@link #setFormat(AudioFormat)}, which refuses while
     *       {@link #isRunning()} and, after retrying the join, while a pump
     *       whose bounded join timed out is still alive, so the format is
     *       never stored under a live render. It guards the format alone,
     *       though. So {@code DefaultAudioEngineController.applyConfiguration()}
     *       keeps this verdict, gives {@link #stop()}'s own retry-join a
     *       chance, re-checks once — and refuses the WHOLE reconfigure (format,
     *       worker pool, xrun detector, provision, restart) before it changes
     *       any of them. Its sibling, the
     *       device-driven {@code performFormatChangeReopen}, BRANCHES on this
     *       verdict too, through the same shared predicate
     *       ({@code stopAndConfirmPumpQuiesced()}) and refusing through
     *       {@code refuseFormatChangeReopen()} before it reaches its own
     *       {@link #setFormat(AudioFormat)} — so both format-mutating paths
     *       are covered by the same rule. The fixed drain sleep that path
     *       used to stand on instead is gone; a timed sleep never proved the
     *       pump had left {@link #processBlock(float[][], float[][], int)},
     *       and a confirmed join does.</li>
     * </ul>
     *
     * @return {@code true} when no render thread can call
     *         {@link #processBlock(float[][], float[][], int)} any more —
     *         including the no-op early return (no stream, hence no pump of
     *         ours), the path where the close FAILED and left
     *         {@link StreamState#RELEASE_PENDING}, the path where the
     *         close was DEFERRED for an open control panel and left the same
     *         state, and the path where the close RETURNED but the backend
     *         deferred the release and left the same state again;
     *         {@code false} only when the pump's bounded join timed
     *         out and the whole stop was deferred for a retry
     */
    public boolean stopAudioOutput() {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            return stopAudioOutputLocked(announcements);
        } finally {
            lifecycleLock.unlock();
            announcements.deliver();
        }
    }

    /**
     * The stop transition, under {@link #lifecycleLock}. Called directly —
     * never through the public wrapper — by
     * {@link #startAudioInputOutputLocked(PendingAnnouncements)}, which
     * already holds the lock and must not let another caller open a stream
     * between its close and its reopen.
     *
     * @param announcements collects the RT-clock release this stop owes;
     *                      delivered by the outermost caller after the unlock
     */
    private boolean stopAudioOutputLocked(PendingAnnouncements announcements) {
        AudioBackend backend = this.openBackend;
        if (backend == null || streamState == StreamState.CLOSED) {
            closeAdditionalInputs();
            return true;
        }
        if (!stopPump()) {
            LOG.severe("Audio output stop deferred: the render pump did not join in time"
                    + " and may still be inside processBlock — the RT-clock claim and the"
                    + " backend handle are preserved; retry the stop");
            return false;
        }
        RuntimeException inputCloseFailure = null;
        try { closeAdditionalInputs(); } catch (RuntimeException e) { inputCloseFailure = e; }
        recordClockRelease(announcements);
        if (controlPanelOpenOn(backend)) {
            // Deliberately NOT closed. The pump is gone and the clock is
            // released, so output really is stopped — but the handle stays
            // with the backend, because closing it frees exactly the native
            // state the modal control panel is running on.
            streamState = StreamState.RELEASE_PENDING;
            LOG.severe("Audio output stopped, but the stream handle is deliberately"
                    + " RETAINED: " + backend.name() + " has its native control panel open"
                    + " and closing the handle would free the native state that modal"
                    + " dialog is running on. endControlPanelSession drains this close when"
                    + " the panel returns");
            if (inputCloseFailure != null) throw inputCloseFailure;
            return true;
        }
        try {
            backend.close();
            if (releaseDeferredBy(backend)) {
                // The close RETURNED and the handle still did not come back:
                // the backend deferred its own release. Identical handling to
                // the failed close below — the engine keeps tracking the
                // handle so a later stop, the next start, or a control-panel
                // drain retries it.
                streamState = StreamState.RELEASE_PENDING;
                LOG.severe("Audio output stopped, but the stream handle was NOT released: "
                        + backend.name() + " returned from close() with the release"
                        + " DEFERRED, so it may still hold the device. The engine retains"
                        + " the handle and retries the release on the next start or stop");
            } else {
                streamState = StreamState.CLOSED;
                clearOpenStream();
            }
        } catch (RuntimeException closeFailure) {
            // The backend kept the handle; the engine keeps tracking it so a
            // later stop — or the next start — retries the close.
            streamState = StreamState.RELEASE_PENDING;
            LOG.log(Level.WARNING,
                    "Error closing audio output stream; the backend retains the handle"
                            + " and the close is retried by the next start or stop",
                    closeFailure);
        }
        if (inputCloseFailure != null) throw inputCloseFailure;
        // Quiescence was confirmed above; a retained handle is a release
        // failure, a deliberate panel deferral, or a release the BACKEND
        // deferred over a driver teardown it has queued — never a reason to
        // tell the caller a thread may still render.
        return true;
    }

    /**
     * Starts audio I/O for recording. Story 316 — the SDK
     * {@link AudioBackend#open(DeviceId, com.benesquivelmusic.daw.sdk.audio.AudioFormat, int, CaptureRequirement)}
     * seam is inherently duplex (backends open capture when the provisioned
     * device has it, publishing blocks on
     * {@link AudioBackend#inputBlocks()}), so this runs the same ladder,
     * device identity and pump as {@link #startAudioOutput()}. The record
     * path therefore opens the <em>provisioned</em> device — no index
     * parameter exists any more. Per-track input CHANNEL routing stays on
     * {@code Track.getInputRouting()}; multi-device capture routing is story
     * 326, which is why this method keeps its own name and seam.
     *
     * <p>Unlike {@code startAudioOutput()}, a stream that is already open
     * (running or paused) is <em>closed first</em> and reopened: the open
     * stream may predate the input device — or have been opened by a
     * backend/rung without capture — and record must never silently proceed
     * with zero input channels. When that close does not release the
     * backend's handle, this method fails instead of attempting a second
     * open that the production backends reject (the pre-316
     * {@code startAudioInputOutput(int)} contract).</p>
     *
     * <h2>"Never silently proceed with zero input channels" is now
     * ENFORCED (story 316 review)</h2>
     * <p>That sentence used to describe an INTENTION. The close-and-reopen
     * above is only the first half of it: it guarantees the record path
     * walks a fresh ladder rather than inheriting a stream that predates the
     * input device, and then the walk was the ordinary PLAYBACK walk, whose
     * whole contract is that capture degrades quietly. Three degradations
     * rode straight through it and each one produced an output-only stream
     * the caller could not tell from a duplex one — {@code JavaxSoundBackend}
     * swallowing a refused capture line, {@code CallbackBackendAdapter}
     * resolving no input device or retrying a refused duplex open
     * output-only. The recording pipeline then subscribed to
     * {@link AudioBackend#inputBlocks()}, no block ever arrived, and the take
     * was SILENT with nothing in the log.</p>
     *
     * <p>So this entry point now walks the ladder under
     * {@link CaptureRequirement#REQUIRED} while {@link #startAudioOutput()}
     * keeps {@link CaptureRequirement#OPTIONAL}, and the engine VERIFIES the
     * outcome rather than trusting the directive: after each rung's
     * {@code open} returns, {@link #requireCaptureOpened(BackendStreamRung,
     * CaptureRequirement)} reads {@link AudioBackend#openedInputChannels()}
     * and turns a zero into an ordinary failed hop. A rung with no capture is
     * therefore CLOSED and skipped, not opened — an ASIO head whose driver
     * exposes no inputs lets PortAudio take the recording — and only when
     * every rung fails that way does the open fail. Playback is untouched:
     * the same capture-less provision still opens through
     * {@link #startAudioOutput()}.</p>
     *
     * @throws AudioBackendException if every ladder rung failed to open —
     *                               INCLUDING a rung refused because its open
     *                               produced no capture channels, which is
     *                               where a recording open on hardware with
     *                               no usable input now lands — or a rung
     *                               that had reached {@code open} could
     *                               not give its handle back and the walk was
     *                               abandoned, or NO STREAMING PROVISION is
     *                               configured at all (both playback and
     *                               recording refuse that configuration;
     *                               recording additionally requires a usable
     *                               capture device), or the previous stream
     *                               could
     *                               not be closed first, or a previously
     *                               retained stream handle still cannot be
     *                               released — including because that
     *                               backend's native control panel is open
     *                               (see
     *                               {@link #beginControlPanelSession(AudioBackend)})
     *                               and including because its close RETURNED
     *                               with the release still deferred
     *                               ({@link AudioBackend#isReleasePending()});
     *                               either of those is also what makes the
     *                               close-first step above fail
     */
    public void startAudioInputOutput() {
        beginStreamStartInvocation();
        try {
            PendingAnnouncements announcements = new PendingAnnouncements();
            lifecycleLock.lock();
            try {
                try {
                    startAudioInputOutputLocked(announcements);
                } catch (RuntimeException | Error failure) {
                    bindFailedStreamStart(failure);
                    throw failure;
                }
            } finally {
                lifecycleLock.unlock();
                announcements.deliver();
            }
        } finally {
            finishStreamStartInvocation();
        }
    }

    /**
     * The close-then-reopen duplex transition, under {@link #lifecycleLock}
     * (story 316 re-review) — ONE critical section covering both halves, so
     * no other caller can slip an open in between the close and the reopen
     * and take the very device the record path is about to ask for.
     *
     * <p>The reopen asks for {@link CaptureRequirement#REQUIRED} (story 316
     * review). That is the ONLY difference from
     * {@link #startAudioOutput()}'s call into the same method, and it is what
     * makes the close above worth doing: closing a capture-less stream just
     * to reopen one under the playback contract would have reopened another
     * capture-less stream. The close-first step also means the shared method
     * is always entered from {@link StreamState#CLOSED} on this path — a
     * non-CLOSED state throws just above — so a REQUIRED walk can never take
     * the RUNNING early return or the PAUSED resume shortcut, neither of
     * which opens anything to verify.</p>
     *
     * @param announcements collects the reopen's outward-facing facts;
     *                      delivered by the caller after the unlock
     */
    private void startAudioInputOutputLocked(PendingAnnouncements announcements) {
        ensureNotShutdown();
        // A close-first refusal still belongs to this recording start, so bind
        // the provision this invocation read before touching the old stream.
        rememberRequestedStreamStartAttempt(this.streamingProvision);
        if (streamState != StreamState.CLOSED) {
            stopAudioOutputLocked(announcements);
            if (streamState != StreamState.CLOSED) {
                throw new AudioBackendException(
                        "Cannot open a full-duplex audio stream: the previous stream's"
                                + " handle is still held by the backend and could not be"
                                + " released");
            }
        }
        startAudioOutputLocked(announcements, CaptureRequirement.REQUIRED);
    }

    /**
     * Pauses audio output by stopping the render pump without closing the
     * backend stream, allowing a fast resume via {@link #startAudioOutput()}
     * (a fresh pump on the same open backend). Only a
     * {@link StreamState#RUNNING} stream can be paused; in every other state
     * this is a no-op.
     *
     * <p>Like {@link #stopAudioOutput()}, a pump whose bounded join timed
     * out (possibly still inside {@link #processBlock}) preserves the
     * RT-clock claim and the {@code RUNNING} state — a later pause or stop
     * retries once the abandoned loop has exited.</p>
     */
    public void pauseAudioOutput() {
        PendingAnnouncements announcements = new PendingAnnouncements();
        lifecycleLock.lock();
        try {
            pauseAudioOutputLocked(announcements);
        } finally {
            lifecycleLock.unlock();
            announcements.deliver();
        }
    }

    /**
     * The pause transition, under {@link #lifecycleLock}.
     *
     * @param announcements collects the RT-clock release this pause owes;
     *                      delivered by the caller after the unlock
     */
    private void pauseAudioOutputLocked(PendingAnnouncements announcements) {
        if (this.openBackend != null && streamState == StreamState.RUNNING) {
            if (!stopPump()) {
                LOG.severe("Audio output pause deferred: the render pump did not join in"
                        + " time and may still be inside processBlock — the RT-clock claim"
                        + " is preserved; retry the pause or stop");
                return;
            }
            streamState = StreamState.PAUSED;
            recordClockRelease(announcements);
        }
    }

    /**
     * Returns whether audio output is live or resumable — the stream is
     * {@link StreamState#RUNNING} or {@link StreamState#PAUSED}. This is what
     * the settings-apply path reads to decide whether to restart output after
     * a reconfigure.
     *
     * <p>A stream whose close failed — or was deferred for an open control
     * panel — and whose backend handle the engine still retains
     * ({@link StreamState#RELEASE_PENDING}) is <em>not</em> reported
     * open: output is stopped and not resumable, so a caller that restarted
     * output on this answer would start hardware against a stopped transport.
     * The engine releases that retained handle itself — on the next
     * {@link #stopAudioOutput()}, before the next open, or from
     * {@link #endControlPanelSession(AudioBackend)}.</p>
     *
     * @return {@code true} only in {@link StreamState#RUNNING} or
     *         {@link StreamState#PAUSED}
     */
    public boolean isStreamOpen() {
        StreamState state = this.streamState;
        return state == StreamState.RUNNING || state == StreamState.PAUSED;
    }

    /**
     * Returns whether the render drive is alive: the stream is
     * {@link StreamState#RUNNING} and its pump thread is running (story 337,
     * ruling E10). Read-only; never takes the lifecycle lock.
     *
     * <p>Unlike {@link #isStreamOpen()}, this is {@code false} once the drive
     * has halted honestly after a sustained render fault — the stream still
     * counts as open (its handle is held and the state is {@code RUNNING})
     * until the halt is reaped, which the next {@link #startAudioOutput()}
     * does through the existing stop and open transitions — and while a
     * stream is paused.</p>
     *
     * @return {@code true} only while a running stream's render drive runs
     */
    public boolean isRenderDriveAlive() {
        EngineStreamPump current = this.pump;
        return streamState == StreamState.RUNNING && current != null && current.isRunning();
    }

    /**
     * What {@link #closeHaltedStream()} did (story 337, ruling E69).
     */
    public enum HaltedStreamClose {
        /** The halted stream was closed: stopped, its handle released or retained for a retry. */
        CLOSED,
        /**
         * Nothing was closed: the open stream's render drive is not one that
         * halted itself — the halted stream was already reaped, replaced,
         * paused or closed, or no stream is open. Nothing more is owed.
         */
        NOT_HALTED,
        /**
         * Nothing was closed: another lifecycle step held the lifecycle lock,
         * and the close does not wait for it. The close is still owed; ask
         * again later.
         */
        LIFECYCLE_BUSY,
        /**
         * The stop ran, but the halted pump's bounded join timed out, so the
         * stream was kept for a later stop. A halted pump has already left
         * its render loop, so this does not happen in practice; nothing more
         * is owed for the halt (story 337, ruling E69).
         */
        PUMP_NOT_JOINED
    }

    /**
     * Returns whether the open stream's render drive is one that ended
     * itself through the honest exit (story 337, rulings E10 and E69): the
     * stream is {@link StreamState#RUNNING} and its current pump recorded its
     * own {@code audio.render.halted}. Read-only and lock-free; any thread.
     *
     * <p>The test is that pump's own halt fact, not the stream generation: a
     * resume keeps the generation and builds a new drive. So this is
     * {@code false} once the halted stream is reaped and reopened by
     * {@link #startAudioOutput()}, replaced by any other reopen, paused,
     * closed, or while no stream is open — and for a live drive. Unlike
     * {@code !}{@link #isRenderDriveAlive()}, a paused or closed stream is
     * not a halted one.</p>
     *
     * @return {@code true} only while the open stream's drive is the drive
     *         that halted itself
     */
    public boolean isRenderDriveHalted() {
        EngineStreamPump current = this.pump;
        return streamState == StreamState.RUNNING && current != null && current.hasHalted();
    }

    /**
     * The halt's own close (story 337, rulings E11 and E69): stops and closes
     * the open stream only while its render drive is the drive that halted
     * itself, and never waits for the lifecycle lock — the application calls
     * it from the JavaFX application thread.
     *
     * <p>It takes {@link #lifecycleLock} with {@link ReentrantLock#tryLock()}
     * and answers {@link HaltedStreamClose#LIFECYCLE_BUSY} at once when
     * another lifecycle step holds it — a reopen being opened on another
     * thread, a restart, a Settings apply, a device-event worker. With the
     * lock held it asks {@link #isRenderDriveHalted()} again and closes
     * nothing ({@link HaltedStreamClose#NOT_HALTED}) when the halted stream
     * was already reaped and reopened by Play, replaced by Restart Audio
     * Engine, Settings ▸ Apply, a format-change or a device-return reopen,
     * closed by a take's cleanup or the user's Stop, or paused after the
     * halt. Otherwise it runs the ordinary stop transition
     * ({@link #stopAudioOutput()}'s body) and answers
     * {@link HaltedStreamClose#CLOSED}, or
     * {@link HaltedStreamClose#PUMP_NOT_JOINED} when that stop's bounded join
     * timed out. The RT-clock release that stop owes is delivered after the
     * unlock, as every public wrapper delivers its announcements.</p>
     *
     * @return what was done; never {@code null}
     * @throws RuntimeException a failure to close an input device opened
     *                          beside the stream, rethrown after the stream
     *                          itself was stopped and closed or retained, as
     *                          {@link #stopAudioOutput()} does
     */
    public HaltedStreamClose closeHaltedStream() {
        if (!lifecycleLock.tryLock()) {
            return HaltedStreamClose.LIFECYCLE_BUSY;
        }
        PendingAnnouncements announcements = new PendingAnnouncements();
        try {
            return closeHaltedStreamLocked(announcements);
        } finally {
            lifecycleLock.unlock();
            announcements.deliver();
        }
    }

    /**
     * The halt's close, under {@link #lifecycleLock}: re-checks the halted
     * drive with the lock held, then runs the stop transition.
     *
     * @param announcements collects the RT-clock release the stop owes;
     *                      delivered by the caller after the unlock
     */
    private HaltedStreamClose closeHaltedStreamLocked(PendingAnnouncements announcements) {
        if (!isRenderDriveHalted()) {
            return HaltedStreamClose.NOT_HALTED;
        }
        return stopAudioOutputLocked(announcements)
                ? HaltedStreamClose.CLOSED
                : HaltedStreamClose.PUMP_NOT_JOINED;
    }

    /**
     * Returns whether the audio output stream is paused via
     * {@link #pauseAudioOutput()} and resumable via {@link #startAudioOutput()}.
     * A RETAINED handle ({@link StreamState#RELEASE_PENDING}, however it got
     * there) is <em>not</em> paused: it is stopped, but not resumable.
     *
     * @return {@code true} only in {@link StreamState#PAUSED}
     */
    public boolean isStreamPaused() {
        return streamState == StreamState.PAUSED;
    }

    // ── Native control-panel sessions (story 316 re-review) ──────────────

    /**
     * Registers {@code backend} as running its native, modal control panel,
     * so no engine-owned close reaches its stream handle until
     * {@link #endControlPanelSession(AudioBackend)} withdraws the
     * registration.
     *
     * <p>The application controller already refuses to close the backend
     * INSTANCES it owns while a panel is up, but that guard cannot see the
     * engine's own handle closes — {@link #stopAudioOutput()},
     * {@link #setStreamingProvision(StreamingProvision)}, the retained-handle
     * release before a fresh open, a failed pump start's unwind, and a failed
     * ladder hop's unwind. Those FIVE now consult this registration and
     * REFUSE or DEFER instead, because a driver's control panel runs on the
     * very native state the close frees: a Stop, a shutdown or a concurrent
     * endpoint reconfigure would otherwise tear the backend down underneath
     * a live modal dialog. They are five of the SIX places this class calls
     * {@link AudioBackend#close()}; the sixth is
     * {@link #drainDeferredHandleRelease()}, which deliberately does not
     * consult it — it runs only after
     * {@link #endControlPanelSession(AudioBackend)} has cleared the
     * registration, so the guard no longer applies and a check there would
     * be dead code: {@link #controlPanelOpenOn(AudioBackend)} already
     * answers {@code false} by then.</p>
     *
     * <p>The registration is taken under {@link #lifecycleLock} rather than
     * published with a bare volatile store, and that is the point of the
     * method: a close already INSIDE {@code backend.close()} holds the lock,
     * so this call waits for it to finish rather than racing it. On return,
     * every subsequent engine-owned close of this backend sees the
     * registration.</p>
     *
     * <h2>Lock order — read this before calling</h2>
     * <p>The controller calls this and its release from
     * {@code runControlPanel}, under that class's own
     * {@code controlPanelLock} and with its monitor RELEASED, giving that
     * thread [controlPanelLock → {@code lifecycleLock}] and never
     * [controller&nbsp;monitor → {@code lifecycleLock}] on this path. The
     * monitor is deliberately kept out because
     * {@link #endControlPanelSession(AudioBackend)} drains a close and can
     * hold this lock for a native teardown; a caller that reinstates the
     * monitor around either call reinstates that stall. Whichever way it is
     * called, the direction is safe only because the engine never calls the
     * APPLICATION while holding {@code lifecycleLock} — see the lock's own
     * javadoc. Neither of these two methods may ever gain an application
     * callback, or the cycle closes.</p>
     *
     * @param backend the backend whose control panel is being opened
     * @throws NullPointerException if {@code backend} is {@code null}
     */
    public void beginControlPanelSession(AudioBackend backend) {
        Objects.requireNonNull(backend, "backend");
        lifecycleLock.lock();
        try {
            controlPanelBackend = backend;
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Withdraws {@code backend}'s control-panel registration and DRAINS the
     * close that registration deferred.
     *
     * <p>The drain is what makes the deferral legitimate rather than a leak
     * with a comment — the same reasoning as
     * {@link #drainDeferredCollaboratorTeardown()}, which hangs a deferred
     * teardown off the one method that can confirm it is safe. A stop that
     * ran while the panel was up left {@link StreamState#RELEASE_PENDING}
     * with the handle still tracked; this retries that close while still
     * holding {@link #lifecycleLock}, reaching {@link StreamState#CLOSED} on
     * success and staying {@code RELEASE_PENDING} when the backend still
     * refuses (logged at WARNING), when the backend RETURNS from the close
     * with its own release still deferred (logged at SEVERE), or when the
     * render pump's exit still
     * cannot be confirmed (logged at SEVERE — see
     * {@link #drainDeferredHandleRelease()}, which re-joins rather than
     * trusting the state). Without it the only owner of that deferral would
     * be "the next start or stop, maybe".</p>
     *
     * <p>That drain is why this method is NOT cheap and why the controller
     * calls it with its monitor released: {@link #stopPump()}'s bounded join
     * and then an {@link AudioBackend#close()} run under
     * {@link #lifecycleLock}, and the close is priced in this lock's own
     * blocking budget as UNBOUNDED for PortAudio and as minutes for a slow
     * ASIO driver.</p>
     *
     * <p>Compares by IDENTITY and clears only its own registration, so a late
     * release cannot clear a newer one. Throws no
     * {@link RuntimeException}: the controller calls it from a
     * {@code finally}, where an escaping exception would replace whatever the
     * panel action was already failing with, so the whole drain — including
     * the {@link AudioBackend#name()} calls its log messages make — sits
     * inside {@link #drainDeferredHandleRelease()}'s guarded region. An
     * {@link Error} is deliberately
     * left to propagate, matching {@link #releaseRetainedStreamHandle} and
     * {@link #stopAudioOutputLocked}; the controller's {@code finally} is
     * nested so that one cannot strand its half of the guard.</p>
     *
     * <p>Same lock-order constraint as
     * {@link #beginControlPanelSession(AudioBackend)}; a {@code null}
     * argument is ignored rather than rejected, so a {@code finally} can call
     * it unconditionally.</p>
     *
     * @param backend the backend whose control panel has closed
     */
    public void endControlPanelSession(AudioBackend backend) {
        lifecycleLock.lock();
        try {
            if (backend != null && controlPanelBackend == backend) {
                controlPanelBackend = null;
                drainDeferredHandleRelease();
            }
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Whether {@code backend}'s native control panel is open — the predicate
     * consulted by every engine-owned close that can run WHILE a panel is up.
     *
     * <p>Called only with {@link #lifecycleLock} held, from exactly five
     * sites: {@link #stopAudioOutputLocked(PendingAnnouncements)},
     * {@link #releaseRetainedStreamHandle(AudioBackend)},
     * {@link #abandonStreamOnOutgoingBackend(AudioBackend, PendingAnnouncements)},
     * {@link #startOpenedStream}'s failure unwind and
     * {@link #closeFailedHop(BackendStreamRung, Throwable)}. The sixth
     * {@link AudioBackend#close()} in this class,
     * {@link #drainDeferredHandleRelease()}, is deliberately not one of
     * them: it runs after the registration has been cleared, so a check
     * there would answer {@code false} anyway — dead code, not a
     * refusal.</p>
     */
    private boolean controlPanelOpenOn(AudioBackend backend) {
        return backend != null && this.controlPanelBackend == backend;
    }

    /**
     * Releases the handle the engine still tracks, now that a control-panel
     * session has ended — normally the close that session's registration
     * deferred.
     *
     * <p>Normally, but not by identity: the gate is the TRACKED handle, not
     * the backend whose panel just closed. So a handle left
     * {@link StreamState#RELEASE_PENDING} by an ordinary failed close, or by
     * a {@link #stop()} that attempted none, is released here too. That is a
     * strictly earlier retry than "the next start or stop", never a wrong
     * one — but it is also why the log messages below say only what is
     * actually known, "a control-panel session ended and the engine still
     * holds this handle", and never attribute the PANEL to that handle's
     * backend. With no stream open {@link #getBackend()} answers with
     * the provision's HEAD rung, so a panel opened while stopped can easily
     * belong to a different backend from the one holding the retained
     * handle.</p>
     *
     * <p>Gated on {@link StreamState#RELEASE_PENDING} with a tracked backend,
     * which is the only state a deferred close of the TRACKED handle can
     * have left behind: a {@code RUNNING} or {@code PAUSED} stream was never
     * closed at all (a panel does not stop the transport), and
     * {@code CLOSED} means the handle is already gone. A close deferred by
     * {@link #closeFailedHop(BackendStreamRung, Throwable)} is outside that
     * gate and is NOT drained here: a failed hop happens mid-open, before
     * {@code openBackend} is assigned, so it leaves that rung's handle
     * unreleased while the engine tracks nothing — the controller's own
     * INSTANCE close is what eventually reclaims that one. Runs
     * with {@link #lifecycleLock} held, so it cannot race a concurrent open
     * that is about to take the same device.</p>
     *
     * <p>Gated a SECOND time on {@link #stopPump()}, and that gate is not
     * redundant: {@code RELEASE_PENDING} does NOT by itself imply the render
     * pump has exited. {@link #stopLocked(PendingAnnouncements)} enters this
     * state on every {@link #stop()} of a {@code RUNNING} stream — including
     * when its own bounded join TIMED OUT, where it deliberately keeps the
     * pump reference for a later retry. Closing the handle there would
     * release native state a thread still inside
     * {@link AudioBackend#sink(AudioBlock)} is using. So this re-joins first
     * and simply leaves the deferral in place (logged at SEVERE) when the
     * exit still cannot be confirmed — the next start or stop retries it,
     * exactly as it would have without a control panel in the picture. This
     * is the same protection {@link #releaseRetainedStreamHandle} gets from
     * {@link #requireQuiescedPump()} on the open path.</p>
     *
     * <p>A close that RETURNS is not taken for a release here either (story
     * 316 re-review): {@link #releaseDeferredBy(AudioBackend)} is consulted,
     * and a backend that reports the release still DEFERRED leaves the state
     * {@code RELEASE_PENDING} with the handle still tracked, logged at
     * SEVERE. Nothing about that outcome is special to a control panel —
     * this is simply the earliest of the engine's retries meeting a handle
     * that is not ready yet, and the next start or stop retries again.</p>
     *
     * <p>Catches {@link RuntimeException} only, and the guarded region is
     * the WHOLE body rather than just the close: {@link AudioBackend#name()}
     * is an SDK call like any other — as is the
     * {@link AudioBackend#isReleasePending()} behind
     * {@link #releaseDeferredBy(AudioBackend)}, which is why that check sits
     * inside this {@code try} and not after it — and
     * {@link #endControlPanelSession(AudioBackend)} promises the
     * controller's {@code finally} that no {@code RuntimeException} escapes,
     * so neither building a log message nor asking a backend how its close
     * went may be the one seam that breaks it. (The helper guards itself as
     * well, for the callers that have no such {@code try}; the two guards are
     * belt and braces, not redundancy to remove — deleting this one would
     * still leave {@code name()} unguarded.) An
     * {@link Error} still propagates, exactly as it does out of
     * {@link #releaseRetainedStreamHandle} and
     * {@link #stopAudioOutputLocked}. {@link #stopPump()} never throws.</p>
     */
    private void drainDeferredHandleRelease() {
        AudioBackend retained = this.openBackend;
        if (streamState != StreamState.RELEASE_PENDING || retained == null) {
            return;
        }
        try {
            if (!stopPump()) {
                LOG.severe("A control-panel session ended while the engine still held the"
                        + " audio stream handle of " + retained.name() + ", and it is NOT"
                        + " being released: the render pump did not join in time and may"
                        + " still be inside processBlock on that backend. The engine keeps"
                        + " tracking the handle; the next start or stop retries the"
                        + " release");
                return;
            }
            retained.close();
            if (releaseDeferredBy(retained)) {
                // The close RETURNED and the handle still did not come back:
                // the backend deferred its own release. The state stays
                // RELEASE_PENDING with `retained` still tracked — no
                // clearOpenStream() — so the next start or stop retries it,
                // exactly as when the close throws. The query lives INSIDE
                // this guarded region because it is an SDK call like any
                // other, and this method promises no RuntimeException
                // escapes.
                LOG.severe("A control-panel session ended and the audio stream handle the"
                        + " engine still holds was NOT released: " + retained.name()
                        + " returned from close() with the release DEFERRED, so it may"
                        + " still hold the device. The engine keeps tracking the handle;"
                        + " the next start or stop retries the release");
                return;
            }
            streamState = StreamState.CLOSED;
            clearOpenStream();
        } catch (RuntimeException drainFailure) {
            // No name() here: this catch is the last line of the
            // no-RuntimeException promise, so it must not make an SDK call
            // of its own — including the one that threw. Whatever the
            // backend chose to say travels on the throwable.
            LOG.log(Level.WARNING,
                    "A control-panel session ended and the audio stream handle the engine"
                            + " still holds could not be released; it keeps tracking the"
                            + " handle and retries on the next start or stop",
                    drainFailure);
        }
    }

    /**
     * Restarts a paused stream: claims the RT clock, then starts a fresh
     * render pump on the SAME still-open backend (see
     * {@link #startOpenedStream(AudioBackend, com.benesquivelmusic.daw.sdk.audio.AudioFormat)}
     * for why the claim precedes the start). On a start failure of any kind
     * the stream stays open and paused (the resume is retryable) and the
     * claim is released again.
     *
     * <p>The engine itself is (re)started first (story 316 review): a stream
     * can be {@link StreamState#PAUSED} across an {@link #stop()}, because
     * {@link #pauseAudioOutput()} leaves the engine running and {@code stop()}
     * only quiesces a {@link StreamState#RUNNING} stream. Resuming against a
     * stopped engine would start a pump whose every {@link #processBlock}
     * throws and whose loop then exits — silence. {@link #start()} is a no-op
     * when the engine is already running, and re-allocates the render buffers
     * when it is not.</p>
     *
     * @param announcements collects the RT-clock release a failed resume
     *                      owes; delivered by the caller after the unlock
     * @throws RuntimeException an engine-preparation or pump-start failure,
     *                          rethrown as-is (an {@link Error} unwinds the
     *                          same way)
     */
    private void resumeAudioOutputLocked(PendingAnnouncements announcements) {
        AudioBackend backend = this.openBackend;
        com.benesquivelmusic.daw.sdk.audio.AudioFormat negotiated = this.openSdkFormat;
        if (backend != null && negotiated != null && streamState == StreamState.PAUSED) {
            // No-op when already running; re-allocates the render pipeline
            // when this resume follows a stop() (see the javadoc). A failure
            // rolls back only an engine start performed by this attempt; the
            // still-open stream remains PAUSED and retryable.
            boolean startedHere = startEngineForStream(announcements);
            streamState = StreamState.RUNNING;
            claimTransportClock();
            try {
                EngineStreamPump newPump = newRenderDrive(backend, negotiated);
                newPump.start();
                this.pump = newPump;
            } catch (RuntimeException | Error startFailure) {
                streamState = StreamState.PAUSED;
                recordClockRelease(announcements);
                rollbackEngineStart(startedHere, announcements, startFailure);
                throw startFailure;
            }
        }
    }

    /**
     * Builds the render drive both start paths start, with the input meters
     * started for it ({@link #liftInputMetersForTheNewDrive()}) between its
     * construction, which claims its lane, and its start. A throwable from
     * the meters retires that lane — the pump never ran — and is rethrown
     * into the caller's unwind, as a failed start's is.
     *
     * <p>First, story 338, ruling E204: an installed CPU budget enforcer whose
     * block time is not this drive's format's is detached, by
     * compare-and-set, so an install racing this build is kept; a restart at
     * the same block time keeps it. One installed afterwards with another
     * block time measures no block: each block compares it with
     * {@link #formatBlockNanos}.</p>
     */
    private EngineStreamPump newRenderDrive(AudioBackend backend,
                                            com.benesquivelmusic.daw.sdk.audio.AudioFormat negotiated) {
        TrackCpuBudgetEnforcer installed = cpuBudgetEnforcer;
        if (installed != null && cpuBudgetBlockNanos != formatBlockNanos) {
            CPU_BUDGET_ENFORCER.compareAndSet(this, installed, (TrackCpuBudgetEnforcer) null);
        }
        EngineStreamPump newPump = new EngineStreamPump(backend, this, format, negotiated);
        try {
            liftInputMetersForTheNewDrive();
        } catch (RuntimeException | Error liftFailure) {
            newPump.stop();
            throw liftFailure;
        }
        return newPump;
    }

    /**
     * Story 338, rulings E175, E185 and E201: every render drive just built —
     * the newest, its lane claimed in its constructor — gives each input
     * meter a new per-stream state at the floor, with the clip latch and the
     * routing and physical-input flags the old state holds and a true-peak
     * detector of its own, before it starts, and the newest build also ends a
     * device loss's input-meter mute. Both places that build a drive call
     * this, after the previous drive has exited and the input devices beside
     * it were closed.
     * Of a block such a device was still delivering when its close stopped
     * waiting, nothing it writes after that close shows: from the close the
     * meters refused those devices
     * ({@link #refuseTheDevicesBesideTheStreamOnTheInputMeters()}, ruling
     * E205), so the old states this build copies hold none of it, and the
     * new states refuse it as a block of an older drive. Under
     * {@link #graphLock}, so the routing and physical-input flags a new state
     * takes from the old one cannot overwrite a routing update
     * ({@code updateInputMeterDescriptions}, under that lock) made while the
     * state is copied. A monitor created on a thread that does not hold the
     * graph lock, the FX thread's, is created before the lift's installs or
     * after them, never between, because the registry's lock covers both
     * ({@link InputLevelMonitorRegistry#getOrCreate(String)}). An
     * engine-state delivery never lifts the mute: a stream opens without one
     * after a failed Settings apply.
     */
    private void liftInputMetersForTheNewDrive() {
        synchronized (graphLock) {
            InputLevelMonitorRegistry meters = inputLevelMonitorRegistry;
            if (meters != null) {
                meters.liftAll(audioHealth.renderDriveEpoch());
            }
        }
    }

    /**
     * Story 338, ruling E205: the close of the input devices beside the
     * stream gave up on a block one of them is still delivering, so from now
     * the input meters take nothing more from those devices, before any
     * newer drive is built and after; what they show stays
     * ({@link InputLevelMonitorRegistry#refuseTheDevicesBesideTheStream()}).
     * The give-up is the close of that device's word, under
     * {@link #graphLock}, which finds the delivery still inside its claim;
     * {@link #closeAdditionalInputs()} calls this in that same hold of the
     * lock, directly after that close, before it calls anything else, and
     * each meter's refusing state is installed in that hold too. Between
     * the close of the word and a meter's refusing install lie only the
     * wait for the registry's lock, which another thread holds only to
     * construct a monitor; the installs of the monitors iterated before
     * that meter; and the wait for that meter's own lock, which another
     * thread holds only for a clear of the clip latch or a loss's floor.
     */
    private void refuseTheDevicesBesideTheStreamOnTheInputMeters() {
        synchronized (graphLock) {
            InputLevelMonitorRegistry meters = inputLevelMonitorRegistry;
            if (meters != null) {
                meters.refuseTheDevicesBesideTheStream();
            }
        }
    }

    /**
     * Story 338, ruling E185: a stream a reconnect opened on another device
     * than the lost one, and closed again at once, does not end the loss for
     * the input meters. From that close they read the floor, clip latch
     * kept, until the next drive is built, through the same registry call
     * the loss's FX delivery makes.
     *
     * @param closedDrive the render-drive epoch of the stream just closed
     */
    private void muteInputMetersThrough(long closedDrive) {
        InputLevelMonitorRegistry meters = inputLevelMonitorRegistry;
        if (meters != null) {
            meters.silenceAll(closedDrive);
        }
    }

    // ── Real-time clock ownership (story 315 review) ─────────────────────

    /**
     * Returns {@code true} while a backend stream is {@link StreamState#RUNNING},
     * i.e. while {@link #processBlock(float[][], float[][], int)} is (or is
     * about to be) called by the backend and therefore driving
     * {@link Transport#advancePosition(double)}.
     *
     * <p>This — not {@link Transport#getState()} — is the truth condition
     * behind {@link Transport#setRealTimeClockActive(boolean)}.
     * {@link #startAudioOutput()} never returns successfully without a
     * RUNNING stream, so callers can refuse their transport transition when
     * the callback cannot take this clock (story 317).</p>
     */
    private boolean callbackIsDriving() {
        return streamState == StreamState.RUNNING;
    }

    /**
     * Claims the RT clock on the currently published transport. Called only
     * from the paths that are about to start a backend stream registered on
     * {@link #processBlock(float[][], float[][], int)} — immediately before
     * the start call, so the very first callback block cannot race an inline
     * seek. The same paths release the claim again should the start fail.
     *
     * <p>Claiming is safe INSIDE {@link #lifecycleLock}:
     * {@link Transport#setRealTimeClockActive(boolean)} with {@code true} is
     * a bare volatile store — it drains nothing and notifies nobody, so no
     * application code can run on this thread. Only the RELEASE is
     * outward-facing; see {@link #recordClockRelease(PendingAnnouncements)}.
     * </p>
     *
     * <p>A claim taken AFTER a release was recorded in the same critical
     * section — {@link #startAudioInputOutputLocked(PendingAnnouncements)}
     * closes and reopens inside ONE — needs no bookkeeping here: the recorded
     * release is dropped by {@link #deliverClockRelease(Transport)}'s
     * pre-check, which sees the fresh {@link StreamState#RUNNING} and leaves
     * the claim (and any seek the new pump now owns) alone.</p>
     */
    private void claimTransportClock() {
        Transport transport = this.graph.transport();
        if (transport != null) {
            transport.setRealTimeClockActive(true);
        }
    }

    /**
     * RECORDS the RT-clock release a stop, a pause or a failed start owes,
     * for delivery once {@link #lifecycleLock} has been released (story 316
     * re-review).
     *
     * <p>This is the THIRD outward seam, and the one the lock's javadoc used
     * to deny existed. {@link Transport#setRealTimeClockActive(boolean)} with
     * {@code false} drains any queued seek INLINE, and that drain fires the
     * transport's {@link Transport.ChangeKind#POSITION} observers — arbitrary
     * {@link java.util.function.Consumer}s registered through
     * {@link Transport#addChangeListener(java.util.function.Consumer)} by the
     * application layer, whose audio controller binds device events from a
     * {@code synchronized} method and drives this engine's lifecycle from
     * that same monitor. Running it under the lifecycle lock gives one thread
     * [lifecycle&nbsp;lock → controller&nbsp;monitor] while the other holds
     * [controller&nbsp;monitor → lifecycle&nbsp;lock]: the same inversion the
     * {@link StreamOpenListener} is deferred for.</p>
     *
     * <p>Deferring costs only that the claim stays set for the handful of
     * statements between the unlock and the delivery. A seek issued in that
     * window is QUEUED rather than applied inline, and the delivery's own
     * drain applies it — nothing is lost, which is the whole point of
     * draining on release.</p>
     *
     * @param announcements the current call's deferred-announcement record
     */
    private void recordClockRelease(PendingAnnouncements announcements) {
        Transport transport = this.graph.transport();
        if (transport != null) {
            announcements.clockReleased(transport);
        }
    }

    /**
     * Performs a recorded RT-clock release, OUTSIDE {@link #lifecycleLock}.
     *
     * <p>Deferral opens one window the inline call did not have: another
     * thread may take the lock and START a stream between this call's unlock
     * and this delivery, claiming the very clock the delivery is about to
     * release. The pre-check skips a release such a restart has already
     * superseded; the post-check REPAIRS the case the pre-check cannot see.
     * </p>
     *
     * <h2>What the repair guarantees, and what it does not</h2>
     * <p>The CLAIM FLAG is repaired exactly. {@link #startOpenedStream} and
     * {@link #resumeAudioOutputLocked} both store
     * {@code streamState = RUNNING} <em>before</em> they claim, and every
     * access here is volatile, so the two outcomes are total-order
     * exhaustive: if the post-check does not observe {@code RUNNING} then
     * this release precedes the competing {@code RUNNING} store, which
     * precedes the competing claim, so that claim lands last and stands; if
     * it does observe {@code RUNNING}, this re-assert restores the claim. The
     * re-assert calls nothing outward — a {@code true} claim is a bare
     * volatile store (see {@link #claimTransportClock()}).</p>
     *
     * <p>The release's SIDE EFFECT is NOT repaired, and this is
     * check-then-act, not atomic. A start that claims between the pre-check
     * and the {@code false} store makes that store run against a transport
     * whose pump is already live, and the store's inline
     * {@code drainPendingSeekInline()} then applies one queued seek on THIS
     * thread and fires {@link Transport.ChangeKind#POSITION} for it. The
     * re-assert puts the flag back; it cannot un-apply the seek. The residual
     * exposure is therefore exactly: at most one queued seek applied by a
     * lifecycle thread instead of by the render pump, in a window a few
     * statements wide, on a transport a competing start claimed inside it.
     * The seek's VALUE is the same either way (the pump's drain would have
     * applied the same queued target), and {@code POSITION} observers already
     * receive that event from several threads, so the consequence is an
     * out-of-order position notification rather than a lost or wrong seek.
     * </p>
     *
     * <p>Closing it properly would mean holding {@link #lifecycleLock} across
     * the release — which is the deadlock this deferral exists to remove — or
     * giving {@link Transport} a compare-and-release primitive that tests the
     * engine's {@code streamState} atomically with its own flag, i.e. moving
     * the engine's state machine into the transport. Neither is worth the
     * cost of the window described above, so the window is documented rather
     * than eliminated. Do not restate this method as exact.</p>
     *
     * @param transport the transport whose claim this release owes
     */
    private void deliverClockRelease(Transport transport) {
        if (claimSupersededBy(transport)) {
            // Not merely an optimisation: releasing here would DRAIN a queued
            // seek inline while the superseding pump is already advancing the
            // same transport — the very interleaving the claim exists to
            // prevent. The reachable case is not even a race:
            // startAudioInputOutput closes and reopens inside ONE critical
            // section, so its stop's recorded release arrives with the
            // reopen's pump already running.
            return;
        }
        transport.setRealTimeClockActive(false);
        if (claimSupersededBy(transport)) {
            transport.setRealTimeClockActive(true);
        }
    }

    /**
     * Whether a stream is driving {@code transport} right now — i.e. whether
     * a concurrent (re)start has claimed the clock a deferred release still
     * owes. Reads {@code streamState} and the published graph volatilely and
     * takes no lock, so it is safe to call outside {@link #lifecycleLock}.
     */
    private boolean claimSupersededBy(Transport transport) {
        return callbackIsDriving() && this.graph.transport() == transport;
    }

    // ── Project graph publication (story 314) ────────────────────────────

    /**
     * Atomically publishes the whole project graph — transport, mixer, and
     * track list — to the audio thread as a single volatile store of an
     * immutable snapshot record.
     *
     * <p>This is the {@link EngineBinder}'s publish seam. Because all three
     * components land in one store, the next
     * {@link #processBlock(float[][], float[][], int)} observes either the
     * entire previous graph or the entire new one — never a hybrid such as
     * the old (still playing) transport gating playback over the new tracks
     * and mixer. The same source-scan conformance sentinel that restricts
     * {@link #setTracks(List)} applies to this method: only
     * {@code EngineBinder} may call it from production code.</p>
     *
     * <p>Non-RT preparation runs before the store (see
     * {@link #handOffMixer(Mixer, Mixer)}): the graph scheduler is detached
     * from the outgoing mixer (story 125) and, when the engine is running,
     * the incoming mixer is prepared for playback and the scheduler
     * re-installed (story 314 review) so the audio thread never renders
     * through an unprepared mixer.</p>
     *
     * <p>The RT-clock claim (story 315 review) is handed over with the graph:
     * the outgoing transport is released — draining any seek it had queued —
     * and the incoming one is claimed only when a backend stream is actually
     * running, so an {@link EngineBinder} rebind mid-playback leaves exactly
     * one claimed transport, and a rebind with no stream open leaves none.</p>
     *
     * <p>Both RELEASES are DEFERRED past the monitor (story 316 re-review).
     * {@link Transport#setRealTimeClockActive(boolean)} with {@code false}
     * drains a queued seek inline and fires
     * {@link Transport.ChangeKind#POSITION} on arbitrary app-registered
     * consumers — the same [engine lock → app observer] inversion the
     * lifecycle lock defers its three seams for, and one this monitor is no
     * more entitled to than that lock is. Only the CLAIM ({@code true}) stays
     * inside, because it is a bare volatile store that drains nothing and
     * notifies nobody.</p>
     *
     * <p>Deferring does NOT weaken the atomic publish. Both releases target
     * the clock flag, never the {@code graph} field: the RT thread reads only
     * {@code graph}, still sees exactly one store, and by the time it renders
     * the new graph the outgoing transport is out of it whether its claim has
     * been handed back yet or not. What the deferral does open is a window of
     * a few statements, on this thread only, in which BOTH transports look
     * claimed (the outgoing one still holds the claim it is about to give up,
     * the incoming one has already taken its own). Nothing is lost in it: a
     * seek issued against a still-claimed transport is QUEUED, and the
     * delivery's own drain applies it. The window closes before this method
     * returns — {@code deliver()} runs in the {@code finally} — so no caller
     * can observe it except from inside an observer callback the delivery
     * itself is running.</p>
     *
     * <p>Lifecycle-thread only — never call from the audio callback.</p>
     *
     * @param transport the transport, or {@code null} to disable playback rendering
     * @param mixer     the mixer, or {@code null} to disable playback rendering
     * @param tracks    an immutable track-list snapshot, or {@code null} to
     *                  disable playback rendering
     */
    public void setGraph(Transport transport, Mixer mixer, List<Track> tracks) {
        setGraph(transport, mixer, tracks, meteringTapBus.epoch());
    }

    /** Publishes the graph's binding generation for matching its metering snapshot. */
    public void setGraph(Transport transport, Mixer mixer, List<Track> tracks, long meteringEpoch) {
        PendingAnnouncements announcements = new PendingAnnouncements();
        try {
            synchronized (graphLock) {
                handOffMixer(this.graph.mixer(), mixer);
                Transport outgoing = this.graph.transport();
                if (outgoing != null && outgoing != transport) {
                    announcements.clockReleased(outgoing);
                }
                updateInputMeterDescriptions(inputLevelMonitorRegistry, tracks);
                this.graph = new EngineGraph(transport, mixer, tracks, meteringEpoch);
                if (transport != null) {
                    if (callbackIsDriving()) {
                        transport.setRealTimeClockActive(true);
                    } else {
                        announcements.clockReleased(transport);
                    }
                }
            }
        } finally {
            announcements.deliver();
        }
    }

    /**
     * Returns the transport from the current graph snapshot, or {@code null}.
     *
     * @return the transport
     */
    public Transport getTransport() {
        return graph.transport();
    }

    /**
     * Returns the mixer from the current graph snapshot, or {@code null}.
     *
     * @return the mixer
     */
    public Mixer getMixer() {
        return graph.mixer();
    }

    /**
     * Non-RT mixer hand-off run before a graph store (factored from the
     * pre-story-314-review {@code setMixer}). Detaches the graph scheduler
     * from the outgoing mixer (story 125) so stale references do not
     * attempt parallel dispatch after the pool is closed in {@link #stop()}
     * — safe even when the old mixer is null or no scheduler is installed.
     * When the engine is running, the INCOMING mixer is prepared BEFORE the
     * caller's volatile store: publishing first would let the RT thread
     * mixDown an unprepared mixer (null scratch buffers → NPE inside the
     * FFM upcall) for the whole multi-ms prepare window, and the scheduler
     * is re-installed so parallel insert dispatch keeps working after a
     * hot mixer swap.
     *
     * <p>{@code prepareForPlayback} runs THIRD-PARTY code — one
     * {@code AudioProcessor.getLatencySamples()} per insert and a reflective
     * {@code @ProcessorParam} rebind per channel — and it runs here inside
     * {@link #graphLock}, exactly as it does inside {@link #lifecycleLock}
     * from {@link #startLocked()}. Same disposition, same reason: an
     * unprepared mixer must never be published to the render thread, so the
     * preparation cannot move outside the critical section that publishes it.
     * It is enumerated in {@link #lifecycleLock}'s "No application callback"
     * bullet, among the calls that leave this class without being application
     * callbacks.</p>
     */
    private void handOffMixer(Mixer previousMixer, Mixer incomingMixer) {
        if (incomingMixer != null) incomingMixer.setMasteringChain(masteringChain);
        if (previousMixer != null && graphScheduler != null
                && previousMixer.getGraphScheduler() == graphScheduler) {
            previousMixer.setGraphScheduler(null);
        }
        if (incomingMixer != null && running.get()) {
            incomingMixer.prepareForPlayback(format.channels(), format.bufferSize());
            if (graphScheduler != null) {
                incomingMixer.setGraphScheduler(graphScheduler);
            }
        }
    }

    /**
     * Returns the total system latency introduced by plugin delay
     * compensation, in samples.
     *
     * <p>This is the maximum insert-chain latency across all mixer channels
     * and return buses, plus serial master inserts and active mastering stages.
     * The transport can use this value to offset the
     * playback start position so that the first audible sample aligns
     * with beat 1.</p>
     *
     * @return the system latency in sample frames
     */
    public int getSystemLatencySamples() {
        Mixer currentMixer = this.graph.mixer();
        return currentMixer != null ? currentMixer.getSystemLatencySamples() : masteringChain.getLatencySamples();
    }

    /**
     * Replaces only the track list in the published graph, keeping the
     * current transport and mixer — a read-modify-write that still lands as
     * one volatile store of a fresh immutable snapshot. This is the
     * {@link EngineBinder}'s structural-change refresh seam (track
     * add/remove/move/duplicate); the source-scan conformance sentinel
     * restricts production callers to {@code EngineBinder}.
     *
     * <p>To avoid concurrent-modification issues, pass an immutable or
     * snapshot list. Lifecycle-thread only — never call from the audio
     * callback.</p>
     *
     * @param tracks the track list, or {@code null} to disable playback rendering
     */
    public void setTracks(List<Track> tracks) {
        synchronized (graphLock) {
            EngineGraph current = this.graph;
            updateInputMeterDescriptions(inputLevelMonitorRegistry, tracks);
            this.graph = new EngineGraph(current.transport(), current.mixer(), tracks, current.meteringEpoch());
        }
    }

    /**
     * Returns the track list from the current graph snapshot, or {@code null}.
     *
     * @return the track list
     */
    public List<Track> getTracks() {
        return graph.tracks();
    }

    /**
     * Sets the callback invoked from {@link #processBlock(float[][], float[][], int)}
     * to capture input audio data during recording.
     *
     * @param callback the recording callback, or {@code null} to disable recording capture
     */
    public void setRecordingCallback(RecordingCallback callback) {
        this.recordingCallback = callback;
    }

    /**
     * Returns the currently configured recording callback, or {@code null}.
     *
     * @return the recording callback
     */
    public RecordingCallback getRecordingCallback() {
        return recordingCallback;
    }

    /**
     * Returns a copy of the additional recording callbacks installed now —
     * one per sibling input source, in source order; empty when none is.
     * Not for the audio thread: the copy allocates.
     *
     * @return a copy of the additional recording callbacks
     */
    public RecordingCallback[] getAdditionalRecordingCallbacks() {
        return additionalRecordingCallbacks.clone();
    }

    /**
     * Ends capture into the callbacks installed now — the recording callback
     * and the additional recording callbacks — without waiting for the audio
     * thread and without touching the stream: the
     * {@linkplain #getCaptureHaltGeneration() capture-halt generation} is
     * advanced first; then each installed callback is told through
     * {@link RecordingCallback#onCaptureHalted()} (the recording pipeline's
     * callback closes its ring's producer gate there); then both slots are
     * emptied, so a render pump started afterwards reads {@code null} and
     * runs no callback, and a callback a running pump has already loaded
     * finishes its block under the gate it reads. Any thread but the audio
     * callback; no locks, no waiting. With no callback installed it advances
     * the generation, calls no callback and stores the two empty slots
     * again.
     *
     * <p>Story 327 (PR #982 review): the device-loss path calls this on the
     * thread that declares the loss, before it publishes {@code DEVICE_LOST}
     * — the device-event thread for a removal, the engine-health monitor's
     * for a stall, the format-change worker for a driver reset whose reopen
     * failed (story 338) — because {@link #stop()} leaves the recording
     * callback installed and the pipeline's own stop runs later, on the FX
     * thread; a stream reopened in between would otherwise have published
     * into the take being rescued. For a removal or a stall the halt comes
     * BEFORE the lost stream is closed — a reopen needs a closed stream, so
     * the halt precedes every reopen, the lost device's return included;
     * after a failed reset, the reset had already closed the stream.
     * The stores are volatile: the pump's next
     * {@link #processBlock(float[][], float[][], int, float[])} loads
     * {@code null}; a callback in flight read the gate before this store or
     * after it, and publishes only if it read it open — the stop fence of
     * {@code RecordingPipeline.requestStop}, whose own closing of the gate
     * and removal of the callback then repeat these stores harmlessly.</p>
     *
     * <p><strong>A capture start that overlaps the halt</strong> (PR #982
     * review r4297840180). The halt reaches only the callbacks it reads. A
     * take whose start was under way when the halt began — its stream
     * opened, or its take still being prepared — may have
     * {@code RecordingPipeline.beginCapture} install its callbacks on the
     * FX thread after that read, even inside the halt's own window between
     * reading the slots and storing {@code null}; a stream reopened before
     * the loss's FX turn would then publish into the interrupted take. The
     * generation closes that. The take keeps a baseline of it — the record
     * coordinator reads it when Record is pressed, before the take's stream
     * is opened, and hands it to {@code RecordingPipeline.prepare(long)} —
     * and {@code beginCapture} reads the
     * generation again after installing both callbacks and before it opens
     * their start gate, and rejects the start
     * — its ordinary all-or-nothing rollback: gates closed, callbacks
     * removed, rethrown — if it has moved. The two sides are a Dekker pair:
     * the halt advances the generation, then loads the slots; the start
     * stores the slots, then loads the generation. Those volatile accesses
     * and the atomic's update are totally ordered, consistently with each
     * thread's program order, and a read sees the last write before it in
     * that order, so at least one side sees the other: either the start's
     * load sees the advance and the start is rejected, or that load comes
     * before the advance, so the start's stores come before the halt's
     * loads, and the halt sees the installed callbacks and closes their
     * gates. A start whose installation lands inside the halt's
     * read-to-store window is the first case — its stores come after the
     * halt's loads, so after the advance — and is rejected; the halt's
     * {@code null} store and the rollback's agree. A take whose baseline was
     * read after the advance is not this halt's to reject: its start goes
     * on, and the loss's own handling — the {@code DEVICE_LOST} the
     * device-loss path publishes — still reaches it. The audio thread never
     * reads the generation: the capture path is unchanged.</p>
     */
    public void haltRecordingCapture() {
        captureHaltGeneration.incrementAndGet();
        RecordingCallback primary = this.recordingCallback;
        RecordingCallback[] additional = this.additionalRecordingCallbacks;
        if (primary != null) {
            primary.onCaptureHalted();
        }
        for (RecordingCallback callback : additional) {
            callback.onCaptureHalted();
        }
        this.recordingCallback = null;
        this.additionalRecordingCallbacks = new RecordingCallback[0];
    }

    /**
     * How many {@link #haltRecordingCapture()} calls have begun — the
     * device-loss fence a capture start checks: a start that reads, after
     * installing its callbacks, a value other than its take's baseline
     * overlapped a halt and is rejected
     * ({@code RecordingPipeline.beginCapture}; the ordering argument is on
     * {@link #haltRecordingCapture()}). It only ever grows; a start compares
     * for equality. Any thread but the audio callback; one volatile read.
     *
     * @return the capture-halt generation
     */
    public long getCaptureHaltGeneration() {
        return captureHaltGeneration.get();
    }

    /** Whether the track can record a hosted instrument without an input device. */
    public boolean hasGraphInstrument(Track track) {
        EngineGraph current = graph;
        if (current.mixer() == null || current.tracks() == null) {
            return false;
        }
        int index = current.tracks().indexOf(track);
        return index >= 0 && index < current.mixer().getChannels().size()
                && current.mixer().getChannels().get(index).hasInstrumentInsert();
    }

    /** Current post-insert track buffer; consumed only during the recording callback. */
    @RealTimeSafe
    public float[][] graphInstrumentRecordingBuffer(Track track) {
        return renderPipeline.graphInstrumentRecordingBuffer(track);
    }

    /**
     * Sets the performance monitor used to track CPU load and buffer underruns.
     *
     * <p>When set, the engine measures the time taken by each
     * {@link #processBlock(float[][], float[][], int)} call and reports it
     * to the monitor.</p>
     *
     * @param monitor the performance monitor, or {@code null} to disable monitoring
     */
    public void setPerformanceMonitor(PerformanceMonitor monitor) {
        this.performanceMonitor = monitor;
    }

    /**
     * Returns the currently configured performance monitor, or {@code null}.
     *
     * @return the performance monitor
     */
    public PerformanceMonitor getPerformanceMonitor() {
        return performanceMonitor;
    }

    /**
     * Sets the detector the render drive records each rendered block's
     * processing time into. A pump reads it once, when it is built, so a new
     * detector takes effect at the next stream open or resume; set it while
     * no pump runs (after a confirmed stop) to keep the render drive its only
     * tick writer. Lock-free; any non-real-time thread.
     *
     * @param detector the detector, or {@code null} for no ticks
     */
    public void setXrunDetector(XrunDetector detector) {
        this.xrunDetector = detector;
    }

    /**
     * Returns the detector set by {@link #setXrunDetector(XrunDetector)}, or
     * {@code null}. Lock-free; any thread.
     *
     * @return the detector, or {@code null}
     */
    public XrunDetector getXrunDetector() {
        return xrunDetector;
    }

    /**
     * Returns the observed-drop counts of the open stream's backend
     * ({@link AudioBackend#dropoutCounters()}), or
     * {@link BackendDropoutCounters#NONE} while no stream is open. The counts
     * are monotonic per backend object, so a reader re-baselines when the
     * stream is reopened or a count decreases. Lock-free; any non-real-time
     * thread; never throws.
     *
     * @return the counts, never {@code null}
     */
    public BackendDropoutCounters dropoutCounters() {
        AudioBackend backend = this.openBackend;
        if (backend == null || !isStreamOpen()) {
            return BackendDropoutCounters.NONE;
        }
        try {
            BackendDropoutCounters counters = backend.dropoutCounters();
            return counters != null ? counters : BackendDropoutCounters.NONE;
        } catch (RuntimeException brokenContract) {
            LOG.log(Level.FINE, "dropoutCounters() of " + backend.getClass().getName() + " threw",
                    brokenContract);
            return BackendDropoutCounters.NONE;
        }
    }

    /**
     * Takes up the arrivals of the open stream's backend's driver resync
     * requests that no earlier call took up
     * ({@link AudioBackend#takeDriverResyncArrivals()}), so the xrun feed can
     * date each request at its own arrival (story 338, rulings E270 and E279);
     * {@link DriverResyncArrivals#NONE} while no stream is open, or when the
     * backend's answer is {@code null} or throws. A take frees the backend's
     * store for the requests after it, so only the xrun feed calls this.
     * Takes no engine lock; any non-real-time thread; never throws.
     *
     * @return the arrivals taken up; never {@code null}
     */
    public DriverResyncArrivals takeDriverResyncArrivals() {
        AudioBackend backend = this.openBackend;
        if (backend == null || !isStreamOpen()) {
            return DriverResyncArrivals.NONE;
        }
        try {
            DriverResyncArrivals taken = backend.takeDriverResyncArrivals();
            return taken != null ? taken : DriverResyncArrivals.NONE;
        } catch (RuntimeException brokenContract) {
            LOG.log(Level.FINE, "takeDriverResyncArrivals() of " + backend.getClass().getName() + " threw",
                    brokenContract);
            return DriverResyncArrivals.NONE;
        }
    }

    /**
     * The open stream's capture inputs and how many blocks each has
     * delivered so far (story 338): the stream's own input
     * while its render drive runs, has an opened input and the input has not
     * ended, then each input opened beside the stream whose publisher still
     * owns its source. A delivery is counted when the block arrives, whatever
     * its content (ruling E53). Each call reads the counts anew; a handle
     * stays the same object for the life of its input, so a reader keys on
     * it. Lock-free; any non-real-time thread.
     *
     * @return the inputs, immutable; empty while nothing captures
     */
    public List<CaptureInputSnapshot> captureInputs() {
        List<CaptureInputSnapshot> inputs = new ArrayList<>();
        EngineStreamPump current = this.pump;
        if (current != null && current.hasOwnInput() && current.inputLive()) {
            inputs.add(new CaptureInputSnapshot(current, primaryInputName(),
                    current.deliveredInputBlocks(), true));
        }
        for (AdditionalInputSubscriber subscriber : liveInputSubscribers) {
            if (subscriber.isLive()) {
                inputs.add(new CaptureInputSnapshot(subscriber, subscriber.name,
                        subscriber.deliveredBlocks.get(), false));
            }
        }
        return List.copyOf(inputs);
    }

    /**
     * Ends a capture input the engine's watchdog found stalled (story 338,
     * amendment A10). It acts on {@code handle}'s own object —
     * the stream's own input through its render pump, an input opened beside
     * the stream through its own subscriber — so a stream reopened between
     * the verdict and this call keeps its input. The take then flags the
     * input's tracks and warns once, as for an input whose publisher closed
     * (story 326). An input that {@code STOPPED} also counts one input halt
     * in the engine's health record, with the fault
     * {@code input from “<name>” stopped delivering audio} (ruling E11); one
     * that {@code NEVER_DELIVERED} does not (ruling E52). Idempotent; any
     * non-real-time thread; lock-free.
     *
     * @param handle a {@link CaptureInputSnapshot#handle()} of this engine
     * @param kind   how the input stalled
     * @return {@code true} only for the call that ended a live input
     * @throws IllegalArgumentException if {@code handle} is not a capture
     *                                  input handle of this engine
     */
    public boolean declareInputStalled(Object handle, InputStallKind kind) {
        Objects.requireNonNull(handle, "handle must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        String name;
        boolean ended;
        if (handle instanceof EngineStreamPump streamPump && streamPump.belongsTo(this)) {
            ended = streamPump.declareInputStalled();
            name = ended ? primaryInputName() : null;
        } else if (handle instanceof AdditionalInputSubscriber subscriber && subscriber.owner() == this) {
            ended = subscriber.terminateInputSource();
            name = subscriber.name;
        } else {
            throw new IllegalArgumentException("not a capture input of this engine: " + handle);
        }
        if (ended && kind == InputStallKind.STOPPED) {
            inputStallLedger.recordStall(name);
        }
        return ended;
    }

    /** The name the plan gives the stream's own input, else the open device's; empty when there is none. */
    private String primaryInputName() {
        CaptureRoutingPlan plan = captureRoutingPlan;
        if (plan != null && !plan.sources().isEmpty()) {
            return plan.sources().get(0).device().name();
        }
        DeviceId device = this.openDevice;
        return device == null ? "" : device.name();
    }

    /**
     * Whether a take's recording callback is installed (story 338, rulings
     * E7 and E15): true from a record start, through its count-in, until the take
     * stops or a device loss halts capture. One volatile read; any thread.
     */
    public boolean isRecordingCaptureActive() {
        return recordingCallback != null;
    }

    /**
     * Captured input blocks lost before they reached a capture ring, for the
     * life of this engine (story 338, rulings E25, E45, E206, E208, E211,
     * E214, E261 and E262). The sources:
     * <ul>
     *   <li>the blocks the engine's two capture subscribers lost: the render
     *       pump's full input queue, and a block a publisher dropped for
     *       either subscriber;</li>
     *   <li>each backend's {@link BackendDropoutCounters#inputBlocksDropped()},
     *       for the stream's own backend with the captured blocks its device
     *       lost in a failed device callback
     *       ({@link AudioBackend#failedCallbackInputBlocks()}, ruling E211),
     *       from its first good read since the open that attached it, kept
     *       when its stream closes. A report that fails, or is {@code null}
     *       or negative, changes nothing, and the next good read counts every
     *       block lost since the last good one; after a failure at the read
     *       made as a take starts ({@link #capturedInputBlocksLostAsATakeStarts()})
     *       that next good read counts nothing for its gap;</li>
     *   <li>the input blocks the backends' own threads lost as the health
     *       record counts them ({@link AudioHealthRecord#backendCounters()}),
     *       for an input beside the stream its failed device callbacks too
     *       (story 337, ruling E86); never an input halt (ruling E207).</li>
     * </ul>
     *
     * <p>Monotonic: a take baselines it with
     * {@link #capturedInputBlocksLostAsATakeStarts()}. It takes no engine
     * lock; any non-real-time thread. A report read through the record's
     * guard may log one WARNING per failing source on the calling thread, and
     * a {@link VirtualMachineError} from a report propagates to the one call
     * that meets it (story 337, rulings E78 and E95).</p>
     */
    public long capturedInputBlocksLost() {
        return capturedInputLoss.total(false) + audioHealth.backendCounters().inputBlocksLost();
    }

    /**
     * {@link #capturedInputBlocksLost()} as read when a take starts recording
     * (story 338, rulings E261 and E262): the same total, except that a
     * backend whose dropout report fails at this read counts nothing, at its
     * next good read, for the blocks it lost since its last good one, so a
     * take baselined on this read never counts a block lost before it. Same
     * threads, locks and failures as {@link #capturedInputBlocksLost()}.
     *
     * @return the total, never decreasing
     */
    public long capturedInputBlocksLostAsATakeStarts() {
        return capturedInputLoss.total(true) + audioHealth.backendCounters().inputBlocksLost();
    }

    /**
     * Called by the render pump's input subscriber when its queue refused a
     * block or its publisher dropped one for it, and by an input subscriber
     * beside the stream for a publisher's drop.
     */
    void noteCapturedInputBlockLost() {
        capturedInputLoss.noteSubscriberLoss();
    }

    /** Pump thread only, on the render drive around {@link #processBlock}: see {@link #capturedInputStarved}. */
    @RealTimeSafe
    void setCapturedInputStarved(boolean starved) {
        capturedInputStarved = starved;
    }

    /**
     * Whether the block being rendered has no captured input behind it while
     * the stream's input is live (story 338, amendment A6). Read only by the
     * take's capture callback for the stream's own input, on the render
     * thread inside {@link #processBlock}; {@code false} for every block not
     * rendered by the engine's own pump.
     */
    @RealTimeSafe
    public boolean isCapturedInputStarved() {
        return capturedInputStarved;
    }

    /**
     * Captured blocks lost before the capture ring: the blocks the engine's
     * capture subscribers lost, counted where they happen, and each attached
     * backend's dropout count — for the stream's own backend with the blocks
     * its failed device callbacks lost (ruling E211) — from its first good
     * read since its attach. A failed or {@code null} report changes nothing,
     * and the next good read counts every block lost since the last good one,
     * except after a failure at a read made as a take starts recording
     * ({@link #total(boolean)}): that next good read counts nothing for its
     * gap, so no block lost before the take joins it (rulings E214, E261 and
     * E262). A {@link VirtualMachineError} freezes the source, which is never
     * read again while attached, and propagates. A backend's count is folded
     * into the total at its close, or when the same backend is attached again
     * while still attached. Never decreases.
     *
     * <p>Each source's counts are one immutable value replaced by a
     * compare-and-set, so a reader and a lifecycle thread never interleave
     * half an update. Writers are the lifecycle paths under the engine's
     * lifecycle lock. A fold first seals the source's counts, so no read moves
     * them again, and reads, computes and allocates everything before its odd
     * version window; inside it, it only publishes the new total and sources,
     * so nothing there can throw and leave the version odd. The reader takes
     * no lock and retries while a fold is half done, so the total never counts
     * a fold twice or loses it. Package-private, with {@link Counts} and
     * {@link #UNREAD}, for its unit test.</p>
     */
    static final class CapturedInputLoss {

        /** A count no good read gives: every count read here is never negative. */
        static final long UNREAD = -1L;

        /**
         * One source's counts, replaced whole.
         *
         * @param baseline    the count its growth is measured from; UNREAD until a good read lands
         * @param highest     the highest count a good read gave; UNREAD until one
         * @param skipNextGap a read made as a take started recording failed: the next good read counts nothing for
         *                    the blocks lost since the last good one
         * @param sealed      a fold took these counts: no read moves them again
         */
        record Counts(long baseline, long highest, boolean skipNextGap, boolean sealed) {

            static Counts from(long first) {
                return new Counts(first, first, false, false);
            }

            long grownSoFar() {
                return baseline == UNREAD ? 0L : Math.max(0L, highest - baseline);
            }

            /** These counts after a read that gave {@code now}; {@code this} when the read changes nothing. */
            Counts after(long now, boolean asATakeStarts) {
                if (sealed) {
                    return this;
                }
                if (now == UNREAD) {
                    return asATakeStarts && !skipNextGap ? new Counts(baseline, highest, true, false) : this;
                }
                if (baseline == UNREAD) {
                    // A later-landing lower read would add losses from before a figure already handed out.
                    return from(now);
                }
                if (skipNextGap) {
                    return new Counts(baseline + Math.max(0L, now - highest), Math.max(highest, now), false, false);
                }
                return now > highest ? new Counts(baseline, now, false, false) : this;
            }
        }

        /** One attached backend. Fields only: every read of its backend is {@link CapturedInputLoss}'s own. */
        private static final class Source {
            final AudioBackend backend;
            /** The stream's own backend, whose failed device callbacks count here (ruling E211). */
            final boolean stream;
            final AtomicReference<Counts> counts;
            /** Set when a read met a VirtualMachineError: never read again while attached. */
            volatile boolean frozen;

            Source(AudioBackend backend, boolean stream, long first) {
                this.backend = backend;
                this.stream = stream;
                this.counts = new AtomicReference<>(Counts.from(first));
            }
        }

        private final AtomicLong subscriberLosses = new AtomicLong();
        /** Odd while a writer publishes a fold. */
        private final AtomicLong version = new AtomicLong();
        private volatile long folded;
        private volatile Source[] sources = new Source[0];

        void noteSubscriberLoss() {
            subscriberLosses.incrementAndGet();
        }

        void attachStream(AudioBackend backend) {
            attach(backend, true);
        }

        void attachInput(AudioBackend backend) {
            attach(backend, false);
        }

        private synchronized void attach(AudioBackend backend, boolean stream) {
            int slot = indexOf(backend);
            boolean role = slot < 0 ? stream : sources[slot].stream;
            long now;
            try {
                now = read(backend, role);
            } catch (VirtualMachineError fatal) {
                if (slot >= 0) {
                    sources[slot].frozen = true;
                }
                throw fatal;
            }
            if (slot < 0) {
                Source[] grown = java.util.Arrays.copyOf(sources, sources.length + 1);
                grown[sources.length] = new Source(backend, role, now);
                sources = grown;
                return;
            }
            Source old = sources[slot];
            if (!old.frozen) {
                note(old, now, false);
            }
            Counts last = seal(old);
            long foldedAfter = folded + last.grownSoFar();
            Source[] replaced = java.util.Arrays.copyOf(sources, sources.length);
            replaced[slot] = new Source(backend, role, now == UNREAD ? UNREAD : Math.max(now, last.highest()));
            version.incrementAndGet();
            folded = foldedAfter;
            sources = replaced;
            version.incrementAndGet();
        }

        synchronized void detach(AudioBackend backend) {
            int slot = indexOf(backend);
            if (slot < 0) {
                return;
            }
            Source source = sources[slot];
            refresh(source, false);
            Counts last = seal(source);
            long foldedAfter = folded + last.grownSoFar();
            Source[] shrunk = new Source[sources.length - 1];
            System.arraycopy(sources, 0, shrunk, 0, slot);
            System.arraycopy(sources, slot + 1, shrunk, slot, sources.length - slot - 1);
            version.incrementAndGet();
            folded = foldedAfter;
            sources = shrunk;
            version.incrementAndGet();
        }

        /**
         * The total, reading every attached backend once more.
         *
         * @param asATakeStarts whether this is the read made as a take starts recording, at which a failed report
         *                      makes that backend's next good read count nothing for its gap (ruling E261)
         */
        long total(boolean asATakeStarts) {
            while (true) {
                long before = version.get();
                if ((before & 1L) == 0L) {
                    long sum = folded;
                    for (Source source : sources) {
                        refresh(source, asATakeStarts);
                        sum += source.counts.get().grownSoFar();
                    }
                    if (version.get() == before) {
                        return sum + subscriberLosses.get();
                    }
                }
                Thread.onSpinWait();
            }
        }

        private int indexOf(AudioBackend backend) {
            Source[] current = sources;
            for (int i = 0; i < current.length; i++) {
                if (current[i].backend == backend) {
                    return i;
                }
            }
            return -1;
        }

        private static void refresh(Source source, boolean asATakeStarts) {
            if (source.frozen || source.counts.get().sealed()) {
                return;
            }
            long now;
            try {
                now = read(source.backend, source.stream);
            } catch (VirtualMachineError fatal) {
                source.frozen = true;
                throw fatal;
            }
            note(source, now, asATakeStarts);
        }

        private static void note(Source source, long now, boolean asATakeStarts) {
            while (true) {
                Counts current = source.counts.get();
                Counts next = current.after(now, asATakeStarts);
                if (next == current || source.counts.compareAndSet(current, next)) {
                    return;
                }
            }
        }

        /** Seals {@code source}'s counts for a fold and returns them: no read moves them again. */
        private static Counts seal(Source source) {
            while (true) {
                Counts current = source.counts.get();
                if (current.sealed()) {
                    return current;
                }
                Counts sealed = new Counts(current.baseline(), current.highest(), current.skipNextGap(), true);
                if (source.counts.compareAndSet(current, sealed)) {
                    return sealed;
                }
            }
        }

        private static long read(AudioBackend backend, boolean stream) {
            try {
                BackendDropoutCounters counters = backend.dropoutCounters();
                if (counters == null) {
                    return UNREAD;
                }
                long failedCallbacks = stream ? backend.failedCallbackInputBlocks() : 0L;
                return failedCallbacks < 0L ? UNREAD : counters.inputBlocksDropped() + failedCallbacks;
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable broken) {
                return UNREAD;
            }
        }
    }

    /**
     * Sets the per-track CPU budget enforcer for graceful degradation.
     *
     * <p>When set, the engine measures the time taken by each track's mixer
     * processing and feeds the measurements to the enforcer. The enforcer
     * evaluates per-track and master budgets each block. When a track
     * persistently exceeds its budget, the enforcer applies the configured
     * {@link com.benesquivelmusic.daw.sdk.audio.performance.DegradationPolicy}
     * and publishes events for the UI.</p>
     *
     * <p>Each block reads the enforcer once, so the block in flight when this
     * replaces or removes one may still use the previous enforcer (story 338,
     * ruling E203). A caller tells that it has ended by reading
     * {@link #blocksBegun()} and then the
     * {@linkplain MeteringTapBus#blockIndex() metering block index} after this
     * call: equal, no block can still be using the previous enforcer;
     * otherwise the block in flight has ended once either has changed.</p>
     *
     * <p>A block uses the enforcer only when the enforcer's block time
     * ({@link TrackCpuBudgetEnforcer#blockBudgetNanos(double, int)}) is that
     * of the stream it renders (ruling E204): a render drive built for
     * another block time detaches it before its first block, and one
     * installed on a running stream of another block time measures no block;
     * install one built for the stream's format.</p>
     *
     * @param enforcer the CPU budget enforcer, or {@code null} to disable
     */
    public void setCpuBudgetEnforcer(TrackCpuBudgetEnforcer enforcer) {
        this.cpuBudgetBlockNanos = enforcer == null ? 0L : enforcer.getBlockBudgetNanos();
        this.cpuBudgetEnforcer = enforcer;
    }

    /**
     * Returns the currently configured per-track CPU budget enforcer, or
     * {@code null}.
     *
     * @return the CPU budget enforcer
     */
    public TrackCpuBudgetEnforcer getCpuBudgetEnforcer() {
        return cpuBudgetEnforcer;
    }

    /**
     * Returns the {@link SampleRateConversionCache} that holds the
     * conversions, made ahead of playback, of clips whose native rate
     * differs from the session rate. Story 126.
     *
     * @return the cache, never {@code null}
     */
    public SampleRateConversionCache getSampleRateConversionCache() {
        return srcCache;
    }

    /**
     * Sets the one listener told of the conversions playback needs, or
     * removes it with {@code null}. It is called on the thread that sweeps
     * and on conversion threads.
     *
     * @param listener the listener, or {@code null}
     */
    public void setPlaybackPreparationListener(PlaybackConversionPreparer.Listener listener) {
        playbackConversions.setListener(listener);
    }

    /**
     * Returns the preparer of the conversions playback needs, whose counts a
     * {@linkplain #setPlaybackPreparationListener listener} reads.
     *
     * @return the preparer, never {@code null}
     */
    public PlaybackConversionPreparer getPlaybackConversionPreparer() {
        return playbackConversions;
    }

    /**
     * Queues, in the background, the conversion to the session rate of every
     * buffer the tracks' clips play that needs one and has none stored. Any
     * thread; returns at once. A no-op while the format is unset.
     *
     * <p>The cache's generation is read before the tracks, the rate and the
     * tier, and every changer of those writes them before it moves the
     * generation: a sweep that read the new generation read the new values,
     * and one planned under an older generation is dropped.</p>
     */
    public void preparePlaybackConversions() {
        long plannedGeneration = srcCache.generation();
        List<Track> tracks = getTracks();
        AudioFormat current = this.format;
        if (current == null) {
            return;
        }
        playbackConversions.prepare(tracks, (int) Math.round(current.sampleRate()), srcQualityTier,
                plannedGeneration);
    }

    /**
     * Prepares the new audio a clip was given for playback at the session
     * rate. The conversion of the clip's old audio, if any, is kept while the
     * session still holds that audio (the undo history, the clipboard) and is
     * released after it has been collected.
     *
     * @param clipId the id of the clip whose audio was replaced
     */
    public void clipAudioReplaced(String clipId) {
        preparePlaybackConversions();
    }

    /** Drops every conversion and every pending or failed mark; called when a project is released. */
    public void releasePlaybackConversions() {
        srcCache.invalidateAll();
    }

    /**
     * Sets the SRC quality tier ({@code LOW} / {@code MEDIUM} /
     * {@code HIGH}) playback converts at. Story 126. A change drops every
     * conversion and prepares them again at the new tier.
     *
     * @param tier quality tier (must not be {@code null})
     */
    public void setSrcQualityTier(
            com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier tier) {
        Objects.requireNonNull(tier, "tier must not be null");
        com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier previous = this.srcQualityTier;
        if (renderPipeline != null) {
            renderPipeline.setSrcQualityTier(tier);
        }
        this.srcQualityTier = tier;
        if (previous != tier) {
            srcCache.invalidateAll();
            preparePlaybackConversions();
        }
    }

    /** Returns the SRC quality tier currently in effect. */
    public com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier getSrcQualityTier() {
        return srcQualityTier;
    }

    /** Cached tier reapplied to the render pipeline on each {@link #start()}. */
    private volatile com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier srcQualityTier
            = com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier.MEDIUM;

    /**
     * Binds an {@link InputLevelMonitorRegistry} to the engine so that the
     * raw input signal for each armed track is tapped ahead of any
     * processing and fed through a per-track monitor (user story 137).
     *
     * <p>When set, every {@link #processBlock(float[][], float[][], int)}
     * call iterates the armed tracks and forwards the configured input-
     * channel slice to {@link InputLevelMonitor#processInputChannels} on
     * the matching monitor. The mixer and arrangement-view UI read the
     * resulting snapshots to drive the input-meter column and the clip
     * LED.</p>
     *
     * <p>Pass {@code null} to disable the tap (the engine then reverts to
     * pre-story-137 behavior — zero per-block overhead).</p>
     *
     * @param registry the registry, or {@code null} to disable
     */
    private void updateInputMeterDescriptions() {
        synchronized (graphLock) {
            updateInputMeterDescriptions(inputLevelMonitorRegistry, graph.tracks());
        }
    }

    /** Refreshes shared meter routing after a control-thread edit, even without rendering. */
    public void refreshInputMeterRouting() {
        updateInputMeterDescriptions();
    }

    private CaptureMeterSources prepareCaptureMeters(CaptureRoutingPlan plan) {
        List<InputSourceAvailability> availability = new ArrayList<>(plan.sources().size());
        for (int i = 0; i < plan.sources().size(); i++) availability.add(new InputSourceAvailability());
        CaptureMeterSources sources = new CaptureMeterSources(plan, List.copyOf(availability));
        synchronized (graphLock) {
            captureMeterSources = sources;
            updateInputMeterDescriptions(inputLevelMonitorRegistry, graph.tracks());
        }
        return sources;
    }

    private void updateInputMeterDescriptions(InputLevelMonitorRegistry registry, List<Track> tracks) {
        if (registry == null || tracks == null) return;
        CaptureRoutingPlan plan = captureRoutingPlan;
        for (Track track : tracks) {
            InputLevelMonitor monitor = registry.getOrCreate(track.getId());
            monitor.setPhysicalInput(!track.getInputRouting().isNone());
            Integer source = plan == null ? null : plan.trackSources().get(track.getId());
            monitor.setSourceAvailability(source == null || captureMeterSources == null || captureMeterSources.plan() != plan
                    ? null : captureMeterSources.availability().get(source));
            if (track.getInputRouting().isNone()) {
                monitor.setRoutingUnavailable(false);
                monitor.setRoutingDescription("");
                continue;
            }
            String device = source == null ? "selected input device" : plan.sources().get(source).device().name();
            monitor.setRoutingDescription("Track '" + track.getName() + "', device '" + device + "': " + track.getInputRouting().displayName() + " unavailable; input is silent");
        }
    }

    public void setInputLevelMonitorRegistry(InputLevelMonitorRegistry registry) {
        synchronized (graphLock) {
            updateInputMeterDescriptions(registry, graph.tracks());
            this.inputLevelMonitorRegistry = registry;
        }
    }

    /**
     * Returns the currently bound input-level monitor registry, or {@code null}.
     */
    public InputLevelMonitorRegistry getInputLevelMonitorRegistry() {
        return inputLevelMonitorRegistry;
    }

    /**
     * Story 318 — the engine-owned metering tap bus every output meter
     * subscribes to (book §3.5). The {@link EngineBinder} binds it to the
     * live project's mixer under the binding epoch, refreshes its slots on
     * structural change, and unbinds it with the project; the render path
     * reads its snapshot once per block. Never {@code null}.
     *
     * @return the metering tap bus
     */
    public MeteringTapBus meteringTapBus() {
        return meteringTapBus;
    }

    /**
     * Story 338, ruling E203 — how many blocks the render thread has begun:
     * one per attempted render, counted after the running check and before
     * the block reads its CPU budget enforcer, never on a stopped engine.
     * The {@linkplain MeteringTapBus#blockIndex() metering block index}
     * counts the same blocks as they end, after the block's last use of that
     * enforcer, so while the two differ a block is in flight, or a block
     * threw after its count and before the {@code try} whose {@code finally}
     * counts it ended, so no end was counted for it, which left the two apart
     * from then on; a reader that waits for either to change then waits for
     * the next block. One volatile read; never reset.
     *
     * @return the blocks begun
     */
    public long blocksBegun() {
        return blocksBegun;
    }

    /**
     * Story 337 — the engine's audio health record (failure-surfacing book
     * §3.2 channel B, §4.3; ruling E18): the render drive and every pool
     * worker record their failures into lanes of it, and the open backend's
     * own thread counters are attached to it for the life of each stream —
     * and each input device opened beside the stream's, as input failures,
     * for that device's life (ruling E86).
     * One per engine, for the engine's whole life; its counters only grow.
     * Never {@code null}.
     *
     * @return the health record
     */
    public AudioHealthRecord audioHealth() {
        return audioHealth;
    }

    /**
     * Story 136 — sets the {@link Metronome} the audio callback uses to
     * generate a click on each scheduled beat (and subdivision) that
     * lands inside the current buffer.
     *
     * <p>Pass {@code null} to disable click generation entirely. The
     * field is {@code volatile} so the audio thread observes the
     * latest reference without locking.</p>
     *
     * @param metronome the metronome, or {@code null}
     */
    public void setMetronome(Metronome metronome) {
        this.metronome = metronome;
    }

    /**
     * Returns the currently bound metronome, or {@code null}.
     */
    public Metronome getMetronome() {
        return metronome;
    }

    /**
     * Installs a count-in for the render thread to walk (story 328, book
     * §5.6): from the next block on, while the schedule is pending and the
     * bound transport is not rolling, each block renders the schedule's
     * clicks through the metronome voice into the main mix — whether or not
     * the metronome's running click is enabled — and holds the transport
     * where it is; at the block boundary where the schedule's
     * {@link CountInSchedule#totalFrames()} is reached the render thread runs
     * the schedule's record start. A schedule pending while the transport
     * rolls is parked: no click, no progress; cancel it. The engine must be
     * running for the walk to happen ({@link #start()}).
     *
     * <p>The schedule's frames are the engine's stream frames: it must have
     * been built with this engine's {@link #getFormat() format} rate and
     * block size, so that its block-aligned end frame is a boundary of the
     * blocks the render thread walks and its clicks land where its beat grid
     * says. A mismatch is refused here rather than walked, since the render
     * thread would fire at the first boundary past the end frame — up to a
     * block late — and the window the MIDI recorders were given would miss
     * it. The format is the one the stream was opened with; a backend that
     * hands out blocks of another size than it was opened with is not
     * detected here (the render thread fires at the first boundary at or
     * past the end frame regardless).</p>
     *
     * <p>Caller threads only. The slot keeps the schedule until
     * {@link #cancelCountIn(CountInSchedule)}, a stop or a stream close
     * clears it, or a later schedule replaces a fired or cancelled one; the
     * render thread never writes it.</p>
     *
     * @param schedule the count-in, still pending, in this engine's rate and block size
     * @throws IllegalStateException if the schedule's block size or sample
     *                               rate is not the engine's, if the bound
     *                               transport is already rolling (the
     *                               count-in is skipped then: punch on the
     *                               fly records at once), or a pending
     *                               count-in is already installed
     * @throws IllegalArgumentException if the schedule has fired or was cancelled
     */
    public void scheduleCountIn(CountInSchedule schedule) {
        Objects.requireNonNull(schedule, "schedule must not be null");
        if (!schedule.isPending()) {
            throw new IllegalArgumentException("a count-in schedule is installed once, while pending; this one is "
                    + schedule.phase());
        }
        AudioFormat streamFormat = this.format;
        if (schedule.blockSize() != streamFormat.bufferSize() || schedule.sampleRate() != streamFormat.sampleRate()) {
            throw new IllegalStateException("the count-in was built for " + schedule.blockSize() + "-frame blocks at "
                    + schedule.sampleRate() + " Hz, but the engine's stream renders " + streamFormat.bufferSize()
                    + "-frame blocks at " + streamFormat.sampleRate() + " Hz: build the schedule from the engine's format");
        }
        Transport current = graph.transport();
        if (current != null && (current.getState() == TransportState.PLAYING
                || current.getState() == TransportState.RECORDING)) {
            throw new IllegalStateException("the transport is rolling: a count-in holds at the record position,"
                    + " so a rolling transport records at once instead");
        }
        CountInSchedule installed = this.countInSchedule;
        if (installed != null && installed.isPending()) {
            throw new IllegalStateException("a count-in is already pending; cancel it first");
        }
        this.countInSchedule = schedule;
    }

    /**
     * Cancels a count-in from a caller thread and clears the slot if it holds
     * that schedule: {@link CountInSchedule#cancel()}, whose verdict this
     * returns. Safe for a schedule that was never installed, or already fired.
     *
     * @param schedule the count-in to cancel
     * @return whether the cancel won: the record start has not run and will not
     */
    public boolean cancelCountIn(CountInSchedule schedule) {
        Objects.requireNonNull(schedule, "schedule must not be null");
        boolean won = schedule.cancel();
        if (this.countInSchedule == schedule) {
            this.countInSchedule = null;
        }
        return won;
    }

    /**
     * The count-in the render thread is walking, if one is pending. The
     * engine's inspection contract for the count-in (story 328): production
     * keeps its own handle on the schedule it installed, so this is read by
     * the contract tests of the record coordinator and the render path,
     * which live in other modules and packages.
     *
     * @return the pending count-in, or empty
     */
    public Optional<CountInSchedule> pendingCountIn() {
        CountInSchedule installed = this.countInSchedule;
        return installed != null && installed.isPending() ? Optional.of(installed) : Optional.empty();
    }

    /**
     * Cancels whatever count-in is installed and empties the slot: a stopped
     * engine or a closed stream renders no block that could ever fire it, so
     * a schedule left pending would strand its record start for good.
     */
    private void cancelPendingCountIn() {
        CountInSchedule installed = this.countInSchedule;
        if (installed != null) {
            installed.cancel();
            this.countInSchedule = null;
        }
    }

    /**
     * Story 136 — sets the {@link MetronomeSideOutputRouter} that gates
     * each generated click into (a) the main mix, (b) a direct hardware
     * channel via {@link AudioBackend#writeToChannel(int, float[])}, and
     * (c) any cue-bus contributions configured by the user.
     *
     * <p>The router is thread-safe: its internal cue-bus level map is
     * published via {@link java.util.concurrent.atomic.AtomicReference}
     * using copy-on-write semantics, so the UI thread can mutate levels
     * while the audio callback reads a consistent immutable snapshot
     * without locking and without risking
     * {@link java.util.ConcurrentModificationException}.</p>
     *
     * <p>Pass {@code null} to bypass routing — no click is summed into
     * the main mix and no side-output is written.</p>
     *
     * @param router the side-output router, or {@code null}
     */
    public void setMetronomeSideOutputRouter(MetronomeSideOutputRouter router) {
        this.metronomeSideOutputRouter = router;
    }

    /**
     * Returns the currently bound side-output router, or {@code null}.
     */
    public MetronomeSideOutputRouter getMetronomeSideOutputRouter() {
        return metronomeSideOutputRouter;
    }

    /**
     * Story 136 — sets the {@link CueBusManager} the audio callback consults
     * when summing cue-bus click contributions to each bus's hardware
     * output stereo pair. Pass {@code null} to skip cue-bus routing.
     *
     * @param cueBusManager the cue bus manager, or {@code null}
     */
    public void setCueBusManager(CueBusManager cueBusManager) {
        this.cueBusManager = cueBusManager;
    }

    /**
     * Returns the currently bound cue bus manager, or {@code null}.
     */
    public CueBusManager getCueBusManager() {
        return cueBusManager;
    }

    /**
     * Processes a single block of audio by delegating to the unified
     * {@link RenderPipeline}.
     *
     * <p>When a transport, mixer, and track list are configured and the
     * transport is in {@link TransportState#PLAYING} or
     * {@link TransportState#RECORDING} state, the pipeline renders clip
     * audio, applies automation, mixes through the mixer, and applies the
     * master effects chain. Otherwise, {@code inputBuffer} is passed
     * through the master effects chain (the original passthrough
     * behavior).</p>
     *
     * <p>This method is designed to be called from the audio callback
     * thread. The core track-mixdown/master-chain path performs zero
     * allocations and zero lock acquisitions — all buffers are
     * pre-allocated during {@link #start()}, and the
     * {@link RenderPipeline} reads from one atomic volatile snapshot of
     * the immutable transport/mixer/tracks graph (published whole via
     * {@link #setGraph(Transport, Mixer, List)}) plus volatile snapshots
     * of the MIDI renderer and other collaborators. When an enforcer of
     * the stream's block time is installed (see
     * {@link #setCpuBudgetEnforcer}), per-track CPU timing occurs and the enforcer acquires
     * an internal lock for each measurement; the enforcer pre-allocates
     * its own buffers to minimize GC pressure on the audio thread.</p>
     *
     * <p><b>Allocation note (story 136):</b> when a metronome and
     * side-output router are attached and clicks are scheduled in this
     * block, bounded short-lived allocations occur for click generation
     * and routing buffers (see
     * {@link RenderPipeline#renderBlock(float[][], float[][], int,
     * Transport, Mixer, java.util.List, MidiTrackRenderer, EffectsChain,
     * RecordingCallback, PerformanceMonitor, TrackCpuBudgetEnforcer,
     * Metronome, MetronomeSideOutputRouter, CueBusManager,
     * AudioBackend)}).</p>
     *
     * <p>This planar-only overload does not publish {@code MASTER_OUT}.
     * Interface consumers use {@link #processBlock(float[][], float[][], int, float[])}
     * so the meter is accumulated during the required output write.</p>
     *
     * @param inputBuffer  the input audio data {@code [channel][frame]}
     * @param outputBuffer the output audio data {@code [channel][frame]}
     * @param numFrames    the number of sample frames to process
     * @return {@code true} when the block was rendered; {@code false} when the
     *         engine is not running — silence written, nothing rendered, no
     *         failure recorded (story 337, ruling E6)
     */
    @RealTimeSafe
    public boolean processBlock(float[][] inputBuffer, float[][] outputBuffer, int numFrames) {
        return processBlock(inputBuffer, outputBuffer, numFrames, null);
    }

    /**
     * Processes a block and writes the final samples into the stream pump's
     * preallocated interleaved interface destination. {@code MASTER_OUT} is
     * accumulated in that existing output-write loop, after master effects and
     * all direct routes, and published before the bus completes the block.
     * The planar-only overload omits this write and does not publish that tap.
     *
     * <p>On a stopped engine this writes silence and returns {@code false}
     * (story 337, ruling E6): it zeroes {@code [0, min(max(numFrames, 0),
     * plane.length))} of every non-null output plane and all of
     * {@code interleavedOutput} — the block the stream pump sinks next, which
     * would otherwise replay the last one — and returns BEFORE the tap
     * snapshot, so no metering stamp is consumed and nothing is recorded. The
     * stream pump, the only production caller, exits on that {@code false}:
     * the exit decision is the same read that rendered silence, so a stop and
     * restart between a throw and a re-read can no longer leave an orphaned
     * pump rendering on the restarted engine.</p>
     *
     * @param interleavedOutput interface samples, or {@code null} for planar-only output
     * @return {@code true} when the block was rendered; {@code false} when the
     *         engine is not running — silence written, nothing rendered, no
     *         failure recorded (story 337, ruling E6)
     */
    @RealTimeSafe
    public boolean processBlock(float[][] inputBuffer, float[][] outputBuffer, int numFrames,
                                float[] interleavedOutput) {
        if (!running.get()) {
            renderStoppedSilence(outputBuffer, numFrames, interleavedOutput);
            return false;
        }
        // Story 338, ruling E203: counted before the enforcer is read, so a
        // replacement that detaches it after this store finds this block in flight.
        blocksBegun = blocksBegun + 1L;

        // Snapshot volatile references once for this block so that the
        // UI thread cannot tear the configuration mid-render. The whole
        // transport/mixer/tracks graph arrives as ONE volatile load of an
        // immutable record (story 314 review), so a concurrent EngineBinder
        // publish can never expose a half-swapped hybrid graph.
        EngineGraph currentGraph = this.graph;
        Transport currentTransport = currentGraph.transport();
        Mixer currentMixer = currentGraph.mixer();
        List<Track> currentTracks = currentGraph.tracks();
        MidiTrackRenderer currentMidiRenderer = this.midiTrackRenderer;
        RecordingCallback cb = this.recordingCallback;
        PerformanceMonitor monitor = this.performanceMonitor;
        TrackCpuBudgetEnforcer enforcer = this.cpuBudgetEnforcer;
        if (enforcer != null && enforcer.getBlockBudgetNanos() != formatBlockNanos) {
            // Ruling E204: an enforcer built for another block time measures no block of this stream.
            enforcer = null;
        }
        InputLevelMonitorRegistry inputRegistry = this.inputLevelMonitorRegistry;
        Metronome currentMetronome = this.metronome;
        MetronomeSideOutputRouter currentRouter = this.metronomeSideOutputRouter;
        CueBusManager currentCueBusManager = this.cueBusManager;
        // Story 328: the count-in, one volatile load; a fired or cancelled
        // schedule is handed on as none (the slot is the caller's to clear).
        CountInSchedule currentCountIn = this.countInSchedule;
        if (currentCountIn != null && !currentCountIn.isPending()) {
            currentCountIn = null;
        }
        // The OPEN stream's backend (story 316): metronome writeToChannel
        // routing finally targets the stream that is actually playing.
        AudioBackend currentBackend = this.openBackend;
        // Story 318: the metering slot set for this block — one volatile
        // load, used for the whole block. Matching both graph identity and
        // epoch rejects either order of a concurrent binding publication;
        // format matching also covers a deferred format-refresh callback.
        TapSnapshot taps = meteringTapBus.snapshot();
        if (!taps.matches(currentMixer, currentGraph.meteringEpoch()) || !taps.matchesFormat(format)) {
            taps = null;
        }

        if (taps != null) {
            taps.beginPublication();
        }
        boolean rendered = false;
        try {
            // Reads only: a sibling source is this thread's to clock iff its word reads CLOCKED_SILENT.
            RecordingCallback[] additionalCallbacks = additionalRecordingCallbacks;
            java.util.concurrent.atomic.AtomicIntegerArray sourceStates = inputSourceModes.states();
            for (int source = 1, sources = sourceStates.length(); source < sources; source++) {
                if (source - 1 < additionalCallbacks.length && sourceStates.get(source) == SOURCE_CLOCKED_SILENT) {
                    additionalCallbacks[source - 1].onAudioCaptured(EMPTY_CAPTURE_INPUT, numFrames);
                }
            }
            // Story 137: tap the raw input signal per armed track BEFORE any
            // processing so the mixer's input-meter column and the clip LED
            // always reflect the converter-side signal (not post-gain / post-
            // inserts). No-op when no registry is bound or no track is armed.
            if (inputRegistry != null && inputBuffer != null && currentTracks != null) {
                tapArmedTrackInputs(inputRegistry, inputBuffer, numFrames, currentTracks);
            }

            renderPipeline.renderBlock(inputBuffer, outputBuffer, numFrames,
                    currentTransport, currentMixer, currentTracks,
                    currentMidiRenderer, masteringChain, cb, monitor,
                    enforcer,
                    currentMetronome, currentRouter,
                    currentCueBusManager, currentBackend, taps, interleavedOutput, currentCountIn);
            rendered = true;
        } finally {
            try {
                if (!rendered && taps != null) {
                    taps.abortBlock(format.channels(), numFrames);
                }
            } finally {
                // Every attempted render consumes one stamp, including a failed
                // block that the stream pump replaces with silence.
                meteringTapBus.blockCompleted(taps);
            }
        }
        return true;
    }

    /**
     * The silence a stopped engine renders (story 337, ruling E6): zeroes
     * {@code [0, min(max(numFrames, 0), plane.length))} of every non-null
     * output plane and all of {@code interleaved} when it is non-null.
     */
    @RealTimeSafe
    private static void renderStoppedSilence(float[][] out, int numFrames, float[] interleaved) {
        if (out != null) {
            int frames = Math.max(numFrames, 0);
            for (float[] plane : out) {
                if (plane != null) {
                    java.util.Arrays.fill(plane, 0, Math.min(frames, plane.length), 0f);
                }
            }
        }
        if (interleaved != null) {
            java.util.Arrays.fill(interleaved, 0f);
        }
    }

    /**
     * Iterates the armed tracks and forwards the raw input-channel slice
     * for each one to its {@link InputLevelMonitor}.
     *
     * <p>Allocation-free hot path: the only per-block state is the snapshot
     * volatile field read at the top of {@link
     * #processBlock(float[][], float[][], int)}. Monitors are looked up by
     * track id via {@link InputLevelMonitorRegistry#get(String)}. Graph and
     * registry publication prepare every track's monitor on the control
     * thread, including tracks whose input routing is currently NONE.</p>
     */
    @RealTimeSafe
    private void tapArmedTrackInputs(InputLevelMonitorRegistry registry,
                                            float[][] inputBuffer,
                                            int numFrames,
                                            List<Track> currentTracks) {
        tapInputSource(0, Long.MAX_VALUE, inputBuffer, numFrames);
    }

    /**
     * Taps {@code source}'s block into the meters of the armed tracks it
     * feeds. {@code drive} is the render drive built for the block's stream,
     * {@code Long.MAX_VALUE} for the stream's own input, which no meter
     * refuses: every meter write goes through the monitor's overloads that
     * take it, so a meter whose state belongs to a newer drive (ruling E201),
     * or refuses the input devices beside its stream (ruling E205), refuses
     * the block's level, clip, routing flag and physical-input flag.
     */
    private void tapInputSource(int source, long drive, float[][] inputBuffer, int numFrames) {
        InputLevelMonitorRegistry registry = inputLevelMonitorRegistry;
        List<Track> currentTracks = graph.tracks();
        if (registry == null || currentTracks == null) return;
        int numInputChannels = inputBuffer.length;
        for (int i = 0, n = currentTracks.size(); i < n; i++) {
            Track track = currentTracks.get(i);
            if (track == null || !track.isArmed()) {
                continue;
            }
            InputLevelMonitor monitor = registry.get(track.getId());
            if (monitor == null) continue;
            InputRouting routing = track.getInputRouting();
            monitor.setPhysicalInput(routing != null && !routing.isNone(), drive);
            if (routing == null || routing.isNone()) {
                monitor.setRoutingUnavailable(false, drive);
                continue;
            }
            CaptureRoutingPlan plan = captureRoutingPlan;
            if (plan != null) {
                Integer ordinal = plan.trackSources().get(track.getId());
                if (ordinal == null) {
                    if (source == 0) monitor.setRoutingUnavailable(true, drive);
                    continue;
                }
                if (ordinal.intValue() != source) continue;
            }
            int first = routing.firstChannel();
            int count = routing.channelCount();
            if (first < 0 || count <= 0 || (long) first + count > numInputChannels) {
                monitor.setRoutingUnavailable(true, drive);
                continue;
            }
            monitor.setRoutingUnavailable(false, drive);
            monitor.processInputChannels(inputBuffer, first, count, numFrames, drive);
        }
    }

    /**
     * Returns the unified render pipeline used by this engine. Package
     * private so that offline export callers (e.g., master rendering,
     * stem export, track bouncing) can construct their own pipeline or
     * reuse the engine’s to render with identical semantics.
     *
     * @return the render pipeline, or {@code null} if the engine has not
     *         been started
     */
    RenderPipeline getRenderPipeline() {
        return renderPipeline;
    }

    // ── Multi-core graph scheduling (story 125) ─────────────────────────

    /**
     * Returns the current multi-core engine settings (worker-pool size and
     * minimum parallel block size). Story 125.
     *
     * @return the engine settings, never {@code null}
     */
    public AudioEngineSettings getEngineSettings() {
        return engineSettings;
    }

    /**
     * Replaces the multi-core engine settings. Must only be called while
     * the engine is stopped — the worker-pool size locks at
     * {@link #start()} time so changing it requires a stop/start cycle.
     * Story 125.
     *
     * <p>Under {@link #lifecycleLock} for the same reason as
     * {@link #setFormat(AudioFormat)} (story 316 re-review): the running
     * check and the store are a read-then-write over a field
     * {@link #startLocked()} consumes inside the lock to size the worker pool
     * and the graph scheduler. Unlocked, a settings apply could pass the
     * check against a stopped engine and land its store after a concurrent
     * {@link #startAudioOutput()} had already read the OLD settings — a pool
     * sized from settings the caller believes were superseded, with nothing
     * in the log. The field stays {@code volatile} because
     * {@link #getWorkerPoolSize()} reads it lock-free.</p>
     *
     * @param settings the new settings; must not be null
     * @throws IllegalStateException if the engine is currently running
     */
    public void setEngineSettings(AudioEngineSettings settings) {
        lifecycleLock.lock();
        try {
            if (running.get()) {
                throw new IllegalStateException(
                        "Cannot change engine settings while engine is running");
            }
            this.engineSettings =
                    Objects.requireNonNull(settings, "settings must not be null");
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Returns the {@link AudioWorkerPool} currently driving parallel insert
     * dispatch, or {@code null} if the engine is not running or
     * parallelism is disabled (worker-pool size = 1). Story 125.
     *
     * @return the worker pool, or {@code null}
     */
    public AudioWorkerPool getWorkerPool() {
        return workerPool;
    }

    /**
     * Returns the {@link AudioGraphScheduler} currently installed on the
     * mixer, or {@code null} if the engine is not running or parallelism
     * is disabled. Story 125.
     *
     * @return the graph scheduler, or {@code null}
     */
    public AudioGraphScheduler getGraphScheduler() {
        return graphScheduler;
    }

    /**
     * Returns the configured worker-pool size (including the audio
     * callback as the coordinator). Reflects {@link AudioEngineSettings}
     * even when the engine is stopped. A return value of {@code 1}
     * indicates parallelism is disabled.
     *
     * @return the worker-pool size; {@code >= 1}
     */
    public int getWorkerPoolSize() {
        return engineSettings.workerPoolSize();
    }

    /**
     * Returns the number of parallel insert tasks dispatched during the
     * most recent block — the live "threads in use" reading shown in the
     * UI performance area (story 125). Returns {@code 0} when parallelism
     * is disabled, the engine is not running, or the previous block fell
     * back to sequential execution.
     *
     * @return the dispatched task count for the previous block; {@code >= 0}
     */
    public int getActiveThreadCount() {
        AudioGraphScheduler scheduler = this.graphScheduler;
        return scheduler == null ? 0 : scheduler.getLastDispatchedTaskCount();
    }


    /**
     * Immutable whole-project graph snapshot (story 314 review). Published
     * with a single volatile store so the RT callback can never observe a
     * half-swapped graph. Every component is nullable — {@code null} means
     * playback rendering is disabled for that aspect. In particular,
     * {@code tracks} is deliberately NOT normalized to an empty list:
     * {@link #getTracks()} must keep returning {@code null} when unset.
     */
    private record EngineGraph(Transport transport, Mixer mixer, List<Track> tracks, long meteringEpoch) {
        static final EngineGraph EMPTY = new EngineGraph(null, null, null, 0L);
    }

    /**
     * Callback interface invoked from the audio thread to capture input audio
     * data during recording.
     */
    @FunctionalInterface
    public interface RecordingCallback {

        /**
         * Called from the audio thread with captured input audio data.
         *
         * @param inputBuffer the input audio data {@code [channel][frame]}
         * @param numFrames   the number of sample frames captured
         */
        @RealTimeSafe
        void onAudioCaptured(float[][] inputBuffer, int numFrames);

        /**
         * Called once, on the thread that removed this callback through
         * {@link AudioEngine#haltRecordingCapture()}, never on the audio
         * thread: the capture it fed has ended for good. An implementation
         * closes whatever gate it publishes behind (one volatile store, no
         * waiting), so that a render pump started afterwards — one that
         * never sees this callback — cannot be joined by a block of this
         * callback's either. Default: nothing.
         */
        default void onCaptureHalted() {
        }
    }
}
