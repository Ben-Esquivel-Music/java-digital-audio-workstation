package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.diagnostics.HaltContext;
import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.icons.IconNode;
import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.vm.command.CoreTransportIntentHandler;
import com.benesquivelmusic.daw.app.ui.vm.command.TransportIntentHandler;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.StreamStartFailure;
import com.benesquivelmusic.daw.core.event.EventBusPublisher;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.recording.CapturePeakSnapshot;
import com.benesquivelmusic.daw.core.recording.CountInMode;
import com.benesquivelmusic.daw.core.recording.EarlySeal;
import com.benesquivelmusic.daw.core.recording.FinalManifestFailure;
import com.benesquivelmusic.daw.core.recording.RecordingPipeline;
import com.benesquivelmusic.daw.core.recording.StopSealFailure;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.core.transport.TransportState;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.audio.DeviceId;
import com.benesquivelmusic.daw.sdk.audio.RoundTripLatency;
import com.benesquivelmusic.daw.sdk.event.TransportEvent;
import com.benesquivelmusic.daw.app.ui.recording.RecordState;
import com.benesquivelmusic.daw.sdk.transport.PreRollPostRoll;
import com.benesquivelmusic.daw.sdk.transport.PunchRegion;
import com.benesquivelmusic.daw.app.ui.motion.MotionManager;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.util.Duration;

import javax.sound.midi.MidiDevice;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages playback actions and delegates recording to {@link RecordCoordinator} — the
 * <em>production</em> {@link TransportIntentHandler} that every story-290
 * {@code TransportCommand} executes against (story 315 adopted the command
 * layer; Audio Engine Wiring Design Book §5.1, Stage 2).
 *
 * <p>Extracted from {@link MainController} to isolate transport behavior into
 * a dedicated, independently testable class. All dependencies are received via
 * constructor injection (story 293 retired the former {@code Host} callback-up
 * interface). Most intent methods compose the VALIDATE→MUTATE→PROJECT→ANNOUNCE
 * cascade of {@link CoreTransportIntentHandler} with the engine-lifecycle and
 * status-bar side effects that belong to this surface (stop, the skips, record
 * and play-with-pre-roll run their own); where a flow cannot delegate (the
 * recording pipeline mutates the transport itself), the ANNOUNCE is published
 * here at the point where the transport actually transitions.</p>
 *
 * <p>The time display is no longer written here: it is bound to the
 * beats→time projection by {@code TransportControlBinder.bindTimeDisplay}
 * (story 315 — a bound label throws on {@code setText}). Likewise the
 * play/record/loop {@code :active} pseudo-classes are driven solely by the
 * binder from {@code TransportVM} — this class never pokes them.</p>
 */
final class TransportController implements TransportIntentHandler {

    private static final Logger LOG = Logger.getLogger(TransportController.class.getName());

    /**
     * Story 323 (D6): an audio take streams to disk under the project's own
     * {@code audio/takes} folder and never to the OS temp directory, so a
     * project that has no directory yet cannot record audio. Shown as the
     * ERROR toast and the status-bar text when {@link #onRecord()} refuses.
     */
    static final String NO_PROJECT_FOLDER_MESSAGE =
            "Recording needs a project folder — save the project first";

    /**
     * PR #978 review 5391920205 (F2): the status-bar text while Record's take
     * is being prepared — its take directory allocated, then its files
     * created by the take's capture thread — before capture begins. The REC
     * indicator stays off meanwhile: nothing is being recorded yet.
     */
    static final String TAKE_PREPARING_MESSAGE = "Preparing the take…";

    /**
     * PR #978 review 5391920205 (F2): the status-bar text when Stop, Record
     * pressed again, or the end of a post-roll — the deferred half of a
     * Stop — cancels a take that was still being prepared (Recording
     * Reliability book §5.2, toggle semantics). Nothing was recorded.
     */
    static final String RECORDING_CANCELLED_MESSAGE = "Recording cancelled — no take was started";

    /**
     * PR #978 review 5391920205 (F1): the status-bar text from a Stop until
     * the take is published — first the take's capture thread seals its
     * segments and writes its manifest, then the take's audio is read back
     * from those segments off the FX thread, and the clips appear once that
     * read has ended.
     */
    static final String TAKE_FINISHING_MESSAGE = "Recording stopped — finishing the take…";

    /**
     * How long after a Stop a take that has still not been published is
     * reported as {@link #TAKE_STILL_WRITING_MESSAGE}.
     */
    static final java.time.Duration TAKE_STILL_WRITING_DELAY = java.time.Duration.ofSeconds(2);

    /**
     * Story 323 review: a take that has still not been published
     * {@link #TAKE_STILL_WRITING_DELAY} after its Stop. Shown as the WARNING
     * toast and, in place of {@link #TAKE_FINISHING_MESSAGE}, as the
     * status-bar text; the clips are published when the take's capture
     * thread has finished and the take's audio has been read back from its
     * segments — the wording covers both, since the delay may end in
     * either.
     */
    static final String TAKE_STILL_WRITING_MESSAGE =
            "Recording stopped — the take is still being written to disk or read back from it;"
                    + " its clips will appear when that is done";

    /**
     * Replaces {@link #TAKE_FINISHING_MESSAGE} or
     * {@link #TAKE_STILL_WRITING_MESSAGE} in the status bar when that take
     * produced no clip.
     */
    static final String TAKE_WRITTEN_WITHOUT_CLIPS_MESSAGE =
            "Recording stopped — the take has been written to disk; it holds no audio";

    /**
     * Replaces {@link #TAKE_FINISHING_MESSAGE} or
     * {@link #TAKE_STILL_WRITING_MESSAGE} in the status bar when a
     * {@linkplain #retire() retired} controller's take has finished: the
     * short form of {@link #takeOfAReplacedProjectMessage}.
     */
    static final String TAKE_OF_A_REPLACED_PROJECT_STATUS =
            "Recording stopped — the take was not added to any project: the project it was recorded in was replaced";

    /**
     * Story 323 review: Record while the previous take is still being
     * written or read back for its publication, or while the files of a
     * cancelled or failed start are still being removed (Recording
     * Reliability book §5.2 — Record is valid only from IDLE, and FINALIZING
     * returns to IDLE once the seal and the manifest are complete). Shown as
     * the WARNING toast and the status-bar text.
     */
    static final String RECORD_WHILE_WRITING_MESSAGE =
            "Record is unavailable until the last take has been finished";

    private final DawProject project;
    private final AudioEngine audioEngine;
    private final UndoManager undoManager;
    private final NotificationBar notificationBar;
    private final Label statusLabel;
    private final Label statusBarLabel;
    private final Label recIndicator;
    /**
     * Play is disabled during RECORDING by {@link #updateStatus()}; Record's
     * blink appearance is restored on stop. Stop and Loop are no longer held
     * here — their state is entirely binder-driven (story 315).
     */
    private final Button playButton;
    private final Button recordButton;

    /**
     * Story 315 — the VALIDATE→MUTATE→PROJECT→ANNOUNCE cascade over this
     * controller's transport, PROJECT marking this controller's project dirty
     * for a loop or punch edit. Composed (not inherited) so the flows that align
     * with the neutral cascade delegate to it, while the flows with UI /
     * engine side effects (stop's recording finalize, record's pipeline) keep
     * their orchestration here and announce at the true transition points.
     */
    private final CoreTransportIntentHandler core;
    private final RecordCoordinator recordCoordinator;

    /**
     * Story 293 — direct collaborators replacing the retired {@code Host}
     * callback-up interface (CONTROL_SYNCHRONIZATION_DESIGN_BOOK §9). Although
     * this controller is reconstructed on every project load (so the project /
     * undo manager are passed by value), these collaborators are
     * {@link Supplier}/functional seams because they read state that may be
     * absent at construction time or change during the controller's life
     * (snap/grid from the view-navigation controller, count-in from the
     * metronome controller, latency from the audio-engine controller) — exactly
     * what the former {@code Host} closed over lazily. MIDI activity events are
     * produced on the MIDI receiver thread; this controller marshals to the FX
     * thread via {@link #postFx(Runnable)} before invoking {@code flashMidiActivity}.
     */
    private final BooleanSupplier snapEnabled;
    private final Supplier<GridResolution> gridResolution;
    private final Supplier<CountInMode> countInMode;
    private final Consumer<Track> flashMidiActivity;
    private final BooleanSupplier applyLatencyCompensation;
    private final Supplier<RoundTripLatency> reportedLatency;

    /** Opens the Audio category from an actionable stream-refusal toast. */
    private final Runnable openAudioSettings;

    /**
     * The FX-thread marshalling seam (story 289). Injected on the production
     * path by the composition root; {@code null} in a pure-unit context (the
     * compatibility constructor defaults it to {@link FxDispatcher#getDefault()},
     * which is unset when {@code DawApplication} never started). {@link #postFx}
     * tolerates the null and falls back to the static seam.
     */
    private final FxDispatcher fxDispatcher;
    /**
     * Story 323 review — set by {@link #retire()} once {@code MainController}
     * has replaced this controller with the next project's. Written on the
     * FX thread; volatile because the storage task that reads a stopped
     * take's audio back ({@link #readRecordedAudio}) reads it before each
     * clip, to stop reading for a project that is no longer open.
     */
    private volatile boolean retired;

    /**
     * Story 134 — Pre-roll / Post-Roll transport controls. Each toggle is
     * selected while its side rolls (the transport's configuration is
     * enabled and that side's bar count is above zero), and the spinners
     * always show the stored bar counts (range 0–{@link PreRollPostRoll#MAX_BARS},
     * default 2), enabled or not. They are created lazily by
     * {@link #createPreRollPostRollControls()}; building them changes nothing
     * the transport holds — the configuration the project was saved with
     * (story 330) or {@link PreRollPostRoll#DISABLED}.
     */
    private ToggleButton preRollToggle;
    private ToggleButton postRollToggle;
    private Spinner<Integer> preRollSpinner;
    private Spinner<Integer> postRollSpinner;
    /** Cached container returned by {@link #createPreRollPostRollControls()}. */
    private HBox preRollControlsBox;
    /**
     * Whether the project may be edited now — the window's edit gate,
     * {@code MainController.projectActionsAllowed()}, once the host sets it
     * ({@link #setProjectActionsAllowed}); always yes until then. Read on the
     * FX thread by the pre/post-roll controls' one write
     * ({@link #commitPreRollPostRoll}) and by the rescued take's Review
     * ({@code RecordCoordinator.rescuedTakeReview}, through
     * {@link #projectActionsAllowed()}), whatever raised them (PR #989 review
     * 5711460812).
     */
    private BooleanSupplier projectActionsAllowed = () -> true;

    /**
     * Bar count a pre/post-roll toggle turns a side on with when that side
     * holds none, and the spinners' value before their first sync.
     */
    static final int DEFAULT_BARS = 2;

    /**
     * Story 134 — Post-roll completion timer. Schedules
     * {@link #finishPostRoll()} after the configured post-roll duration
     * has elapsed. Kept as a field so a second stop request can cancel
     * a pending timer before rescheduling, and {@link #retire()} can stop
     * it; dropped when it fires.
     */
    private PauseTransition postRollTimer;

    void cancelPostRollForRecording() {
        if (postRollTimer != null) {
            postRollTimer.stop();
            postRollTimer = null;
        }
    }

    /**
     * Sets the window's edit gate the pre/post-roll controls read: while it
     * says no, a toggle click or a spinner edit — whatever raised it — writes
     * nothing, and the controls show the stored value again; the rescued
     * take's Review reads it too ({@link #projectActionsAllowed()}) (PR #989
     * review 5711460812). FX thread.
     *
     * @param projectActionsAllowed whether the project may be edited now; must not be {@code null}
     */
    void setProjectActionsAllowed(BooleanSupplier projectActionsAllowed) {
        this.projectActionsAllowed = Objects.requireNonNull(
                projectActionsAllowed, "projectActionsAllowed must not be null");
    }

    /**
     * Whether the window's edit gate admits a project action now
     * ({@link #setProjectActionsAllowed}), for the record coordinator's
     * rescued-take Review (PR #989 review 5711460812). FX thread.
     */
    boolean projectActionsAllowed() {
        return projectActionsAllowed.getAsBoolean();
    }

    TransportController(DawProject project,
                        AudioEngine audioEngine,
                        UndoManager undoManager,
                        NotificationBar notificationBar,
                        Label statusLabel,
                        Label statusBarLabel,
                        Label recIndicator,
                        Button playButton,
                        Button recordButton,
                        BooleanSupplier snapEnabled,
                        Supplier<GridResolution> gridResolution,
                        Supplier<CountInMode> countInMode,
                        Consumer<Track> flashMidiActivity,
                        BooleanSupplier applyLatencyCompensation,
                        Supplier<RoundTripLatency> reportedLatency) {
        this(project, audioEngine, undoManager, notificationBar, statusLabel,
                statusBarLabel, recIndicator, playButton,
                recordButton, snapEnabled, gridResolution, countInMode,
                flashMidiActivity, applyLatencyCompensation, reportedLatency,
                FxDispatcher.getDefault());
    }

    TransportController(DawProject project,
                        AudioEngine audioEngine,
                        UndoManager undoManager,
                        NotificationBar notificationBar,
                        Label statusLabel,
                        Label statusBarLabel,
                        Label recIndicator,
                        Button playButton,
                        Button recordButton,
                        BooleanSupplier snapEnabled,
                        Supplier<GridResolution> gridResolution,
                        Supplier<CountInMode> countInMode,
                        Consumer<Track> flashMidiActivity,
                        BooleanSupplier applyLatencyCompensation,
                        Supplier<RoundTripLatency> reportedLatency,
                        FxDispatcher fxDispatcher) {
        this(project, audioEngine, undoManager, notificationBar, statusLabel,
                statusBarLabel, recIndicator, playButton, recordButton,
                snapEnabled, gridResolution, countInMode, flashMidiActivity,
                applyLatencyCompensation, reportedLatency,
                () -> { }, fxDispatcher);
    }

    TransportController(DawProject project,
                        AudioEngine audioEngine,
                        UndoManager undoManager,
                        NotificationBar notificationBar,
                        Label statusLabel,
                        Label statusBarLabel,
                        Label recIndicator,
                        Button playButton,
                        Button recordButton,
                        BooleanSupplier snapEnabled,
                        Supplier<GridResolution> gridResolution,
                        Supplier<CountInMode> countInMode,
                        Consumer<Track> flashMidiActivity,
                        BooleanSupplier applyLatencyCompensation,
                        Supplier<RoundTripLatency> reportedLatency,
                        Runnable openAudioSettings,
                        FxDispatcher fxDispatcher) {
        this.project = Objects.requireNonNull(project, "project must not be null");
        this.audioEngine = Objects.requireNonNull(audioEngine, "audioEngine must not be null");
        this.undoManager = Objects.requireNonNull(undoManager, "undoManager must not be null");
        this.notificationBar = Objects.requireNonNull(notificationBar, "notificationBar must not be null");
        this.statusLabel = Objects.requireNonNull(statusLabel, "statusLabel must not be null");
        this.statusBarLabel = Objects.requireNonNull(statusBarLabel, "statusBarLabel must not be null");
        this.recIndicator = Objects.requireNonNull(recIndicator, "recIndicator must not be null");
        this.playButton = Objects.requireNonNull(playButton, "playButton must not be null");
        this.recordButton = Objects.requireNonNull(recordButton, "recordButton must not be null");
        this.snapEnabled = Objects.requireNonNull(snapEnabled, "snapEnabled must not be null");
        this.gridResolution = Objects.requireNonNull(gridResolution, "gridResolution must not be null");
        this.countInMode = Objects.requireNonNull(countInMode, "countInMode must not be null");
        this.flashMidiActivity = Objects.requireNonNull(flashMidiActivity, "flashMidiActivity must not be null");
        this.applyLatencyCompensation = Objects.requireNonNull(
                applyLatencyCompensation, "applyLatencyCompensation must not be null");
        this.reportedLatency = Objects.requireNonNull(reportedLatency, "reportedLatency must not be null");
        this.openAudioSettings = Objects.requireNonNull(
                openAudioSettings, "openAudioSettings must not be null");
        // May be null in a pure-unit context; postFx() falls back to the
        // static seam, preserving today's behaviour byte-for-byte.
        this.fxDispatcher = fxDispatcher;
        // Story 315 — the composed VALIDATE→MUTATE→PROJECT→ANNOUNCE cascade over
        // this controller's (per-project-load) transport; its PROJECT phase marks
        // this controller's project dirty for a loop or punch edit (PR #984
        // review). A bound reference is right here, unlike in the session-lifetime
        // ruler: MainController builds a new controller, and so a new core, for
        // every project it loads. The core also owns the single beats→frames
        // conversion behind every TransportEvent frame field (core.beatsToFrames);
        // this class keeps no copy.
        this.core = new CoreTransportIntentHandler(
                project.getTransport(), project.getFormat().sampleRate(), project::markDirty);
        this.recordCoordinator = new RecordCoordinator(this, project, audioEngine, undoManager,
                notificationBar, statusBarLabel, recIndicator, core, countInMode,
                flashMidiActivity, applyLatencyCompensation, reportedLatency, fxDispatcher);
    }

    /**
     * Posts {@code work} to the FX thread through the injected
     * {@link FxDispatcher} when present, else the static app-scoped seam — the
     * null branch reproduces today's behaviour exactly (story 289).
     */
    private void postFx(Runnable work) {
        FxDispatcher.runOnFx(fxDispatcher, work);
    }

    // ── Transport intent handlers (story-290 command layer, adopted in 315) ──

    /**
     * Starts playback from the current position (§5.2 "Start / Play").
     *
     * <p>VALIDATE mirrors the retired {@code onPlay} guard: a no-op while
     * already PLAYING (a stale Start intent) and while RECORDING (Stop is the
     * only way out of record) — and while a take is being prepared, which is
     * on its way to RECORDING. The Play-toggles-pause pairing is resolved by
     * {@link #togglePlayPause()} — the gesture layer raises the toggle intent
     * and never decides for itself (story 315 review).</p>
     */
    @Override
    public void start() {
        TransportState state = project.getTransport().getState();
        // Story 328: a Play during a count-in would roll the transport under
        // the schedule, which the render thread then parks for good.
        if (recordCoordinator.isPreparingTake() || recordCoordinator.isCountingIn()
                || state == TransportState.PLAYING || state == TransportState.RECORDING) {
            return;
        }
        if (refusePlaybackWhileDeviceLost()) {
            return;
        }
        if (!startAudioOutputOrRefuse("Playback")) {
            return;
        }
        // MUTATE + ANNOUNCE (Transport.play() → TransportEvent.Started).
        core.start();
        updateStatus();
        statusBarLabel.setText("Playing...");
        statusBarLabel.setGraphic(IconNode.of(DawIcon.PLAY_CIRCLE, 12));
    }

    /**
     * Story 327 — Play is refused while the record state is DEVICE_LOST,
     * before the engine is touched: the provision ladder could otherwise
     * open a fallback rung (the system default the OS re-pointed after the
     * unplug) and roll the transport under a status that says "Device
     * lost". The refusal is the WARNING of
     * {@link RecordCoordinator#refuseWhileDeviceLost}, naming the lost
     * device and the ways out; nothing opens. FX thread.
     *
     * @return {@code true} when Play was refused
     */
    private boolean refusePlaybackWhileDeviceLost() {
        if (recordCoordinator.getState() != RecordState.DEVICE_LOST) {
            return false;
        }
        recordCoordinator.refuseWhileDeviceLost("Playback");
        return true;
    }

    /**
     * Starts the callback that owns transport time, refusing the caller's
     * state transition on either a thrown open or a normally-returning open
     * that did not produce a RUNNING stream (story 317).
     */
    boolean startAudioOutputOrRefuse(String intent) {
        RuntimeException failure = null;
        try {
            audioEngine.startAudioOutput();
        } catch (RuntimeException openFailure) {
            failure = openFailure;
        }
        if (failure == null
                && audioEngine.isStreamOpen()
                && !audioEngine.isStreamPaused()) {
            return true;
        }

        if (failure != null) {
            LOG.log(Level.WARNING, "Failed to start audio output", failure);
        } else {
            LOG.warning("Audio output start returned without a running callback stream");
        }
        String message = streamRefusalMessage(intent, failure);
        updateStatus();
        statusBarLabel.setText(message);
        statusBarLabel.setGraphic(IconNode.of(DawIcon.HEADPHONES, 12));
        notificationBar.show(NotificationLevel.ERROR, message,
                NotificationBarSink.OPEN_AUDIO_SETTINGS, openAudioSettings);
        return false;
    }

    private String streamRefusalMessage(String intent, RuntimeException failure) {
        Optional<StreamStartFailure> attribution = failure == null
                ? Optional.empty()
                : audioEngine.takeFailedStreamStart(failure);
        String endpoint;
        if (attribution.isPresent()) {
            StreamStartFailure attempt = attribution.orElseThrow();
            String operation = switch (attempt.operation()) {
                case START -> "start";
                case RESUME -> "resume";
            };
            endpoint = "backend '" + attempt.endpoint().backendName() + "' device '"
                    + attempt.endpoint().device().name() + "' could not " + operation;
        } else {
            endpoint = "no audio backend/device was bound to this failed attempt";
        }
        String reason = failure == null || failure.getMessage() == null
                || failure.getMessage().isBlank()
                ? "no running audio callback was created"
                : failure.getMessage();
        return "Audio output refused for " + intent.toLowerCase(Locale.ROOT)
                + " — " + endpoint + ": " + reason
                + ". Reconnect the device or choose another in Audio Settings.";
    }

    /**
     * Pauses playback at the current position (§5.2; story 315). VALIDATE (in
     * {@link CoreTransportIntentHandler#pause()} and re-checked here for the UI
     * tail): only meaningful from PLAYING or RECORDING — a stale Pause intent
     * leaves both the transport and the status bar untouched.
     */
    @Override
    public void pause() {
        if (recordCoordinator.isRecordingInFlight()) return;
        TransportState state = project.getTransport().getState();
        if (state != TransportState.PLAYING && state != TransportState.RECORDING) {
            return;
        }
        core.pause();
        if (!hasGraphInstruments()) audioEngine.pauseAudioOutput();
        updateStatus();
        statusBarLabel.setText("Paused");
        statusBarLabel.setGraphic(IconNode.of(DawIcon.PAUSE_CIRCLE, 12));
    }

    /**
     * Resolves the Play gesture here, where the authoritative
     * {@link Transport#getState()} lives (story 315 review): PLAYING pauses,
     * anything else starts. Delegating to this class's own {@link #pause()} /
     * {@link #start()} keeps the engine lifecycle and status-bar tails on both
     * halves — a direct {@code core.togglePlayPause()} would mutate the
     * transport without ever touching the audio output.
     *
     * <p>Every Play surface (toolbar button, spacebar, Performance Stage) now
     * raises the same {@code TogglePlayPauseCommand} into here, so none of them
     * can decide from the async {@code TransportVM} mirror and drop a click into
     * the one-FX-turn lag window (§2.8 "one path").</p>
     *
     * <p>A no-op while a take is being prepared, as Play is while RECORDING.</p>
     */
    @Override
    public void togglePlayPause() {
        if (recordCoordinator.isPreparingTake() || recordCoordinator.isCountingIn()) {
            return;
        }
        if (project.getTransport().getState() == TransportState.PLAYING) {
            pause();
        } else {
            start();
        }
    }

    /**
     * Stops the transport (§5.2 "Stop"), finalizing any active recording and
     * honouring a configured post-roll.
     *
     * <p><strong>Double-stop gesture</strong> (story 315): a Stop while the
     * transport is already STOPPED <em>and nothing is recording</em> rewinds the
     * playhead to zero. This is a gesture-level semantic deliberately NOT in
     * {@link Transport#stop()} — internal callers (e.g.
     * {@code RecordingPipeline.requestStop()}) must be able to stop the transport
     * without a follow-up UI stop yanking recordings to zero. No
     * {@link TransportEvent.Stopped} is announced for the rewind: the transport
     * did not stop again.</p>
     *
     * <p>The rewind honours {@link Transport#isReturnToStartOnStop()} (story 315
     * review): the shipped {@code transport.returnToStartOnStop} preference
     * promises "when off, the playhead stays where it stopped", so with the
     * setting off a second Stop leaves the playhead — and the status bar —
     * alone.</p>
     *
     * <p><strong>Why the rewind is gated on "nothing is recording"</strong>: the
     * pipeline can be ACTIVE while the transport is still STOPPED — for the
     * whole of every audio count-in (story 328, book §5.6: {@code beginCapture}
     * has run and the engine is started, while {@code Transport.record()} is
     * deferred to the render thread at the count-in's last block boundary),
     * and after an internal caller stopped the transport underneath a running
     * pipeline. (Before story 323 a throw inside the pipeline's start was a
     * second way in; its start is now all-or-nothing — {@code prepare(long)},
     * then {@code beginCapture()} — and a failed start is abandoned
     * ({@link #abandonStart}), so no active pipeline is left behind.)
     * Returning early on that
     * state would leak recording sessions and segment files, leave per-track
     * recording flags set and the REC indicator lit forever — every further
     * Stop hitting the same early return.
     * Falling through instead runs the finalize exactly once: on an
     * already-STOPPED transport {@link Transport#requestStop()} takes the
     * {@code stop()} branch, which is an idempotent no-op, so the tail below is
     * reached with nothing double-stopped.</p>
     *
     * <p>{@link TransportEvent.Stopped} carries the position at which the
     * transport actually stopped, captured <em>before</em> any internal
     * {@code Transport.stop()} (the one inside the recording pipeline's
     * {@code requestStop()}, or the one inside the transport's own
     * {@code requestStop()}) rewinds the playhead to the play-start anchor. It
     * is announced only when the transport was actually rolling on entry: on the
     * aborted-record path above it never started, so announcing would put a
     * fiction — an unmatched Stopped — on the bus (the same {@code wasRolling}
     * rule {@link #finishPostRoll()} follows).</p>
     *
     * <p><strong>A take being prepared</strong> (PR #978 review 5391920205,
     * F2). A Stop while Record's take is still being prepared cancels it
     * ({@link #cancelPendingStartByUser}): nothing was captured, the cancel
     * writes {@link #RECORDING_CANCELLED_MESSAGE} into the status bar, and
     * the removal of the take's files is arranged off the FX thread
     * ({@link #cancelPendingStart}). Over a STOPPED transport the Stop then
     * closes the output stream Record opened, as every other Stop does
     * ({@link #stopAudioOutputWhenIdle}), and that is the whole Stop — no
     * rewind, nothing announced, the transport untouched. Over a transport
     * that is not STOPPED the Stop then goes on as an ordinary Stop of that
     * playback. When it enters no post-roll — the transport is PAUSED, or no
     * post-roll is configured — it stops the transport and hands the stream
     * to {@link #stopAudioOutputWhenIdle} at once, and the cancel's text
     * stays in the status bar. Over a PLAYING transport with a post-roll
     * configured it plays the tail instead: the "Post-roll: …" text
     * replaces the cancel's, and the end of that post-roll
     * ({@link #finishPostRoll}) stops the transport, hands the stream to
     * {@link #stopAudioOutputWhenIdle} and writes "Stopped" unless the
     * status bar shows what became of a recording
     * ({@link #statusShowsARecordingOutcome}), which the tail's text does
     * not. The end of a post-roll, the deferred half of a Stop, cancels a
     * take being prepared the same way ({@link #finishPostRoll}).</p>
     *
     * <p><strong>Stop never waits for the take</strong> (PR #978 review
     * 5391920205, F1). {@code RecordingPipeline.requestStop()} removes the
     * recording callback, clears the recording flags, stops the transport and
     * asks the take's capture thread to seal the take, and returns that
     * thread's termination signal at once; this Stop never joins it. The rest
     * of this Stop runs at once (MIDI stop, the transport's
     * {@code requestStop()}, the Stopped announce, the UI reset, the REC
     * indicator), and the status bar says
     * {@link #TAKE_FINISHING_MESSAGE}; no post-roll follows a recorded take:
     * the pipeline has already stopped the transport, so the transport's
     * {@code requestStop()} finds it stopped. When the capture thread has
     * terminated, its signal hands the rest to the FX thread through
     * {@link #postFx} ({@link #publishWhenWritten}): on that later turn
     * {@link #finishWrittenTake} hands the read of the take's audio to the
     * storage executor, and on the FX turn that read posts
     * {@link #publishWrittenTake} completes the take with that audio and
     * publishes its clips ({@link #publishRecordedTake}) — or, if the
     * completion fails, the failure is
     * logged and shown as an ERROR toast. If the take has still not been
     * published {@link #TAKE_STILL_WRITING_DELAY} after this Stop, a WARNING
     * toast says {@link #TAKE_STILL_WRITING_MESSAGE}
     * ({@link #warnTakeStillWriting}). Until the take is published
     * {@link #onRecord()} refuses, and {@link #isTakeBeingWritten()} tells
     * {@code ProjectLifecycleController} to refuse the in-app doors that
     * replace the open project; a Stop meanwhile is an ordinary Stop with no
     * recording in flight (see {@link #isRecordingInFlight()}) and never calls
     * the pipeline again.</p>
     *
     * <p>The "Record Audio" undo entry of a take is pushed when its clips are
     * published, not when Stop was pressed: it lands on top of any edit made
     * while the take was being written, and — as every
     * {@link UndoManager#execute} does — clears the redo stack. The project
     * is marked dirty then too, and not before: a take still being written is
     * not in the project yet. A controller {@linkplain #retire() retired}
     * before that turn runs publishes nothing at all.</p>
     *
     * <p><strong>A take the capture thread sealed early</strong> (story 323
     * review). When the capture thread seals the take on its own — its
     * disk-headroom watch reported the disk exhausted, or writing or
     * capturing the take failed — this Stop runs for it on an FX turn
     * ({@link #stopWhenSealedEarly}), unless a Stop
     * got there first or the controller was {@linkplain #retire() retired}.</p>
     *
     * <p><strong>A take whose finalisation did not end cleanly</strong> (story
     * 323 review): the capture thread sealed it early, a lane threw in
     * the seal this Stop requested ({@link StopSealFailure}) — a segment
     * whose own seal failed is then left as its {@code .part} file — or the
     * final manifest write failed on every attempt
     * ({@link FinalManifestFailure}; PR #982 review) — the manifest on disk
     * then says nothing of the seal, and the recovery scan
     * ({@code TakeRecovery.scan}; story 332 runs it on project open)
     * rebuilds it. The FX turn that publishes such a take
     * ({@link #publishWrittenTake}) reads how its finalisation ended once
     * ({@link #finalizationFailureReport}), publishes its clips, the "Record
     * Audio" undo entry and the dirty mark as always, but instead of the
     * SUCCESS toast and its status text it shows that report once, as the
     * ERROR toast — after this Stop's MIDI toast — and as the status text:
     * {@link #takeSealedEarlyMessage}, {@link #stopSealFailedMessage} or
     * {@link #finalManifestNotWrittenMessage}.</p>
     */
    @Override
    public void stop() {
        stopTransport(this::stopAudioOutputWhenIdle);
    }

    /**
     * The whole of {@link #stop()}, with the stream's idle close it runs at
     * each of its ends handed in: the user's Stop closes through
     * {@link #stopAudioOutputWhenIdle}, a render-drive halt's Stop through
     * nothing, because the halt's own close follows on the same frame (story
     * 337, ruling E69).
     *
     * @param closeWhenIdle what closes the output stream where the Stop is done with it
     * @return whether this Stop ended a take that had started recording
     *         ({@link RecordCoordinator#stopAudioTake()})
     */
    private boolean stopTransport(Runnable closeWhenIdle) {
        Transport transport = project.getTransport();
        boolean wasRolling = transport.getState() != TransportState.STOPPED;
        if (recordCoordinator.isPreparingTake()) {
            recordCoordinator.cancelPendingStartByUser();
            if (!wasRolling) {
                closeWhenIdle.run();
                return false;
            }
        }
        if (!wasRolling && !isRecordingInFlight()) {
            closeWhenIdle.run();
            if (recordCoordinator.getState() == RecordState.DEVICE_LOST) {
                // Story 327: the first Stop after a device loss leaves
                // DEVICE_LOST (RecordCoordinator.stopAudioTake); it is not a
                // double-stop, so the playhead stays where the rescued take
                // ended.
                recordCoordinator.stopAudioTake();
                updateStatus();
                return false;
            }
            // Double-stop: second Stop returns to zero, if the preference says
            // so. Immediate while stopped — fires POSITION so the VM/playhead/
            // time display follow.
            if (transport.isReturnToStartOnStop()) {
                transport.setPositionInBeats(0.0);
                statusBarLabel.setText("Returned to start");
                statusBarLabel.setGraphic(IconNode.of(DawIcon.SKIP_BACK, 12));
            }
            return false;
        }

        // Captured before the rewind-to-anchor inside any stop() below.
        long stoppedAtFrames = core.beatsToFrames(transport.getPositionInBeats());

        // Stop the audio take, if one is recording: the seal is requested and
        // the take is published on a later FX turn, once its capture thread
        // has terminated. Nothing here waits for that thread.
        boolean endedAStartedTake = recordCoordinator.stopAudioTake();

        // Finalize MIDI recording if any MIDI recorders are active. Its toast
        // comes before the audio take's SUCCESS or report, which the later
        // publication shows.
        recordCoordinator.stopMidiRecording();

        // Story 134 — use requestStop() so that a configured post-roll
        // keeps the transport running for postBars × barLength before
        // finally stopping. If no post-roll is configured (or disabled),
        // requestStop() is equivalent to stop().
        boolean enteredPostRoll = transport.requestStop();
        if (enteredPostRoll) {
            // Transport is still running in post-roll — schedule
            // finishPostRoll() after the configured duration. No Stopped
            // announce yet: the deferred stop announces in finishPostRoll().
            PreRollPostRoll prpr = transport.getPreRollPostRoll();
            double postRollBeats = prpr.postRollBeats(
                    transport.getTimeSignatureNumerator());
            double postRollSeconds = postRollBeats * (60.0 / transport.getTempo());
            statusBarLabel.setText(String.format(
                    "Post-roll: %.1f beats — tail playing…", postRollBeats));
            statusBarLabel.setGraphic(IconNode.of(DawIcon.PLAY_CIRCLE, 12));
            // Cancel any pending post-roll timer from a previous stop request
            if (postRollTimer != null) {
                postRollTimer.stop();
            }
            postRollTimer = new PauseTransition(
                    Duration.seconds(postRollSeconds));
            PauseTransition timer = postRollTimer;
            timer.setOnFinished(_ -> {
                if (postRollTimer == timer) finishPostRoll();
            });
            postRollTimer.play();
            updateStatus();
            return endedAStartedTake;
        }

        // ANNOUNCE (story 315): the transport actually stopped on this path —
        // either just now inside requestStop(), or earlier inside
        // RecordingPipeline.requestStop() (whose internal Transport.stop()
        // makes the requestStop() above an idempotent no-op). Suppressed when
        // the transport was already STOPPED on entry (the aborted-record
        // finalize): nothing transitioned, so nothing may be announced.
        if (wasRolling) {
            EventBusPublisher.publish(new TransportEvent.Stopped(stoppedAtFrames, Instant.now()));
        }
        closeWhenIdle.run();
        updateStatus();
        if (!statusShowsARecordingOutcome()) {
            statusBarLabel.setText("Stopped");
        }
        statusBarLabel.setGraphic(IconNode.of(DawIcon.POWER, 12));
        // Restore button appearance in case the record blink was active
        recordButton.setOpacity(1.0);
        recordButton.setStyle("");
        // Hide the REC indicator
        return endedAStartedTake;
    }

    /** The idle close of a render-drive halt's Stop: none, the halt's own close follows (story 337, ruling E69). */
    private static final Runnable NO_CLOSE = () -> { };

    /**
     * Story 337, rulings E67 and E101 — the Stop of a render-drive halt, run
     * only when the transport is rolling or a take is in flight: the normal
     * Stop ({@link #stopTransport}), which cancels a take still being prepared
     * or counting in and ends a recording take through its normal
     * finalization, and then the end of any post-roll at once
     * ({@link #endPostRoll(Runnable)}, its timer stopped first), because no
     * tail can play on a dead drive — so on this turn the transport is STOPPED
     * and out of post-roll, and the post-roll's deferred half (its Stopped
     * announce and status) has run. Neither closes the stream through the idle
     * close: the halt's own close ({@link #closeStreamAfterEngineHalt()})
     * follows on the same frame and closes only the halted stream (story 337,
     * ruling E69). FX thread; the audio health drain's halt response calls it.
     *
     * <p>It answers what this Stop did, which is all the halt notice's context
     * sentence says (ruling E101): {@link HaltContext#RECORDING} "exactly when
     * that Stop ended a take that had started recording, meaning the take was
     * past its preparation and any count-in", as the Stop reports it — a
     * count-in that fired before this Stop started its take; otherwise
     * {@link HaltContext#PLAYBACK} "when that Stop stopped a playing transport,
     * a post-roll tail included, and that holds when the same Stop also
     * cancelled a take still being prepared"; otherwise {@link HaltContext#IDLE},
     * "when that Stop only cancelled a take still being prepared over a stopped
     * transport, or cancelled a count-in (audio, mixed or MIDI-only), or when no
     * Stop ran". The count-in is read before the Stop, on this FX turn, which
     * is the only thread that writes it: a count-in can run over a paused
     * transport, which this Stop also stops, and that is no playback.</p>
     *
     * @return what this Stop did, for the halt notice's context sentence
     */
    HaltContext stopForEngineHalt() {
        Transport transport = project.getTransport();
        boolean wasRolling = transport.getState() != TransportState.STOPPED;
        if (!wasRolling && !isRecordingInFlight()) {
            return HaltContext.IDLE;
        }
        boolean countingIn = recordCoordinator.isCountingIn();
        boolean endedAStartedTake = stopTransport(NO_CLOSE);
        if (transport.isInPostRoll()) {
            if (postRollTimer != null) {
                postRollTimer.stop();
            }
            endPostRoll(NO_CLOSE);
        }
        if (endedAStartedTake) {
            return HaltContext.RECORDING;
        }
        return wasRolling && !countingIn ? HaltContext.PLAYBACK : HaltContext.IDLE;
    }

    /**
     * Stops the transport for a close (story 333; the studio engineer's
     * rulings R1, R2 and B2): a take that is recording or counting in gets
     * its ordinary Stop ({@link #stop()}) — its seal requested, the MIDI
     * recorders stopped, a count-in ended — also when Record started it
     * inside a running post-roll's tail (PR #989 review 5704604621), so no
     * take still records when this returns: an audio take that was
     * recording is then being written ({@link #isTakeBeingWritten()}), and
     * the close waits for its publication. A take still being
     * prepared gets the Stop too, which cancels it — except in post-roll
     * ({@link Transport#isInPostRoll()}: a running tail, or one paused
     * inside it), whose end ({@link #finishPostRoll()}) cancels it as it
     * always does and leaves the cancel's text in the status bar. With
     * nothing recording, the Stop runs only over a transport that is not
     * stopped and not in post-roll; in post-roll it is never run: over a
     * running tail it would enter a new tail, and over a paused one the
     * tail's end stops the transport just as that Stop would.
     *
     * <p>It leaves no post-roll running: one its Stop enters — the Stop of a
     * MIDI-only take, or of a playing transport, with a post-roll configured —
     * or one already in progress, running or paused, ends on this turn
     * ({@link #finishPostRoll()}, its timer stopped first), so exactly one
     * {@code TransportEvent.Stopped} is published on this turn when the
     * transport was rolling, the close's capture is taken of a stopped
     * transport and nothing is journaled after it. Does nothing when the transport is already stopped and nothing
     * records — never the double-stop rewind. FX thread; wait-free: an audio
     * take's seal is only requested here, and its capture thread seals it.</p>
     *
     * @return whether the transport is now STOPPED, not in post-roll, and
     *         nothing still records or counts in — the fact the close's
     *         consent reads ({@link #isRecordingInFlight()},
     *         {@link #isCountingIn()})
     */
    boolean stopForClose() {
        Transport transport = project.getTransport();
        boolean takeInFlight = isRecordingInFlight() || isCountingIn();
        boolean preparedInsideTheTail = transport.isInPostRoll() && recordCoordinator.isPreparingTake();
        boolean rollingOutsideATail = !transport.isInPostRoll() && transport.getState() != TransportState.STOPPED;
        if (takeInFlight ? !preparedInsideTheTail : rollingOutsideATail) {
            stop();
        }
        if (transport.isInPostRoll()) {
            if (postRollTimer != null) {
                postRollTimer.stop();
            }
            finishPostRoll();
        }
        return transport.getState() == TransportState.STOPPED && !transport.isInPostRoll()
                && !isRecordingInFlight() && !isCountingIn();
    }

    /**
     * Whether the status bar shows what became of a recording — a stopped
     * take ("Recording stopped …") or a cancelled one — which the end of a
     * Stop leaves in place instead of writing "Stopped". FX thread.
     */
    private boolean statusShowsARecordingOutcome() {
        String text = statusBarLabel.getText();
        if (text == null) {
            return false;
        }
        String cell = stripCellSeparator(text);
        return cell.startsWith("Recording stopped") || cell.startsWith("MIDI recording stopped")
                || cell.equals(RECORDING_CANCELLED_MESSAGE)
                || cell.equals(RecordCoordinator.COUNT_IN_CANCELLED_MESSAGE);
    }

    void stopAudioOutputWhenIdle() {
        if (recordCoordinator.deferInputStreamStop()) return;
        if (!hasGraphInstruments()) audioEngine.stopAudioOutput();
    }

    /**
     * Story 337, ruling E11 step 2 — closes the engine's stream after its
     * render drive halted, once the record coordinator no longer defers the
     * input-stream stop: unlike {@link #stopAudioOutputWhenIdle()}, also with
     * graph instruments, because a stream left open behind a dead drive keeps
     * its clock claim and every queued seek waits on it. It closes only the
     * halted stream and never waits: {@link AudioEngine#closeHaltedStream()}
     * takes the engine's lifecycle lock without waiting, re-checks under it
     * that the open stream's drive is still the one that halted, and closes
     * nothing otherwise — a stream reopened, resumed or replaced since the
     * halt stays open (story 337, ruling E69). The halted pump has already
     * ended, so the stop joins it at once. Never reopens the stream. FX
     * thread; the audio health drain calls it once, on the halt's frame,
     * after the halt's Stop ({@link #stopForEngineHalt()}); each later frame
     * that still owes the close retries through
     * {@link #retryCloseStreamAfterEngineHalt()} instead (story 337, ruling
     * E66).
     *
     * @return {@code true} when nothing more is owed — the halted stream was
     *         closed, or is no longer the open one; {@code false} while the
     *         take still defers the stop, or while another lifecycle step holds
     *         the engine's lifecycle lock ("busy" keeps the close owed)
     */
    boolean closeStreamAfterEngineHalt() {
        if (recordCoordinator.deferInputStreamStop()) return false;
        return audioEngine.closeHaltedStream() != AudioEngine.HaltedStreamClose.LIFECYCLE_BUSY;
    }

    /**
     * Story 337, ruling E66 — a later frame's retry of
     * {@link #closeStreamAfterEngineHalt()}: it only asks the record
     * coordinator whether the take still defers the input-stream stop
     * ({@link RecordCoordinator#isInputStreamStopDeferred()}), so a retry
     * never restarts a failed input cleanup or repeats its ERROR toast; after
     * the halt frame's own attempt, only the user's Stop retries that cleanup.
     * Closes the stream, also with graph instruments, once the take no longer
     * defers it — only the halted stream, through
     * {@link AudioEngine#closeHaltedStream()}, which never waits for the
     * lifecycle lock (story 337, ruling E69). Never reopens the stream. FX
     * thread.
     *
     * @return {@code true} when nothing more is owed; {@code false} while the
     *         take still defers the stop, or while the lifecycle lock is held
     */
    boolean retryCloseStreamAfterEngineHalt() {
        if (recordCoordinator.isInputStreamStopDeferred()) return false;
        return audioEngine.closeHaltedStream() != AudioEngine.HaltedStreamClose.LIFECYCLE_BUSY;
    }

    /**
     * Story 327 — the tail of {@link #stop()} for a transport a device loss
     * stopped, first written for a take the record
     * coordinator rescued on device loss ({@link RecordCoordinator#onDeviceLost}),
     * which stopped the transport through the pipeline's own stop: the
     * Stopped announce when the transport was rolling (the pipeline's stop
     * found it rolling and stopped it, so this is the true transition, as
     * in {@link #stop()}), the stream the engine already closed, the status
     * and the Record button's appearance. No post-roll follows a rescued
     * take. A stream found OPEN here ({@link AudioEngine#isStreamOpen()},
     * RUNNING or PAUSED) is not closed, because on this turn it can only be
     * a post-loss reopen: the publisher of the loss closed the stream before
     * publishing it — the precondition this tail rests on, stated as the
     * publisher contract on {@link EngineState#DEVICE_LOST}
     * ({@code declareDeviceLost}, for every cause of a loss, calls
     * {@code stopAudioOutput()}, then {@code stop()}, before it publishes
     * DEVICE_LOST; a {@code stopAudioOutput()} whose pump did not join keeps
     * the stream RUNNING, but the engine's {@code stop()} that follows it then marks
     * it RELEASE_PENDING, which {@code isStreamOpen()} reports as closed) —
     * for the rescue's call, the coordinator was RECORDING until this turn,
     * and nothing the transport drives opens a stream in that state (the
     * count-in abort of {@code onDeviceLost} and the stop in place of a
     * playback-only loss, {@link #stopInPlaceAfterTheDeviceLoss}, call it on
     * the same delivery turn and, by the same test, leave open any stream
     * reopened since the loss) — {@link #start()} and
     * {@link #playWithPreRoll()} return early while RECORDING, Record
     * pressed while RECORDING is the Stop, and a driver's format-change
     * reopen restores only a stream that was open ({@code wasOpen} is false
     * after the loss). What can have opened one is {@code onDeviceArrived}'s
     * reopen of the returned device on the device-event thread (a fast
     * re-plug: RUNNING until its {@code pauseAudioOutput()} parks it, so a
     * PAUSED test missed that window and closed a stream the STOPPED that
     * followed needed open — {@link #onEngineState} counts only an
     * open-stream STOPPED or RUNNING as the return) or the instrument-audio open of
     * {@code MainController.pluginGraphChanged}, which may legitimately stay
     * open. FX thread.
     *
     * @param wasRolling      whether the transport was rolling when the device was lost
     * @param stoppedAtFrames the transport position then, in frames
     */
    void finishDeviceLossStop(boolean wasRolling, long stoppedAtFrames) {
        if (wasRolling && project.getTransport().getState() == TransportState.STOPPED) {
            EventBusPublisher.publish(new TransportEvent.Stopped(stoppedAtFrames, Instant.now()));
        }
        if (!audioEngine.isStreamOpen()) {
            stopAudioOutputWhenIdle();
        }
        updateStatus();
        recordButton.setOpacity(1.0);
        recordButton.setStyle("");
    }

    /**
     * Story 327 — the bridge from the engine's lifecycle to the record
     * state machine (Recording Reliability book §6.5): {@code MainController}
     * subscribes once to {@code AudioEngineController.engineStateEvents()}
     * and posts every {@link EngineStateChange} here, on the FX thread, as
     * the state and the device the controller watched at that transition
     * (captured together there, never looked up at delivery — PR #982
     * review). {@link EngineState#DEVICE_LOST} is the loss of the device it
     * carries ({@link RecordCoordinator#onDeviceLost}) and latches
     * {@link #deviceLost}; when the coordinator rescued no take, a transport
     * still rolling is then stopped in place
     * ({@link #stopInPlaceAfterTheDeviceLoss}; story 338, ruling E65). The
     * lost device's return is the first
     * {@link EngineState#STOPPED} or {@link EngineState#RUNNING} delivered
     * after that <em>with the stream open</em>
     * ({@link AudioEngine#isStreamOpen()}, read here at delivery): the
     * engine has a stream open again. Its producers, while the coordinator
     * is DEVICE_LOST, are {@code DefaultAudioEngineController.onDeviceArrived}
     * (the lost device returned: it reopens the stream, parks it, and only
     * then publishes the STOPPED — so this turn, and a Play inside the
     * window, find the stream open-but-parked, barring a pause the engine
     * deferred (logged SEVERE, the stream left RUNNING) or an open the
     * controller did not drive completing inside that handler's window
     * (its reopen skipped, the STOPPED published with that stream RUNNING
     * and no park owed) — never RUNNING with a park still to land) and the
     * engine's stream-open seam,
     * {@code onStreamOpened}, for any open the controller did not drive —
     * Play and Record are refused while DEVICE_LOST, so the one left is the
     * instrument-audio open of {@code MainController.pluginGraphChanged},
     * an unguarded {@code startAudioOutput()} on a virtual thread that
     * walks the provision ladder and opens whatever rung it yields; the
     * device delivered with its STOPPED is whichever rung opened — the seam
     * binds the watch to it before it publishes — another device while the
     * interface is unplugged, which the coordinator reads as the loss ending
     * on another device (no seek), or the lost device itself if it is
     * physically back and the ladder, which honours the configured
     * {@code DeviceId}, lands on it, which is the return. A
     * {@code FormatChangeRequested} publishes nothing while the device is
     * lost ({@code performFormatChangeReopen} drops any request it runs
     * then); a Settings apply leaves DEVICE_LOST through FINALIZING before its
     * own RECONFIGURING and then its STOPPED are published, so that STOPPED
     * meets an IDLE coordinator. The return
     * clears the latch and is handed, with the device it carries, to
     * {@link RecordCoordinator#onLostDeviceReturned}, which ignores it in
     * any state but DEVICE_LOST and identity-matches it. A STOPPED
     * delivered with the stream CLOSED — a failed reopen, a refused format
     * change — and a RECONFIGURING are only remembered: the latch stays. A
     * device the controller did not name is reported as
     * {@link #UNKNOWN_DEVICE}. FX thread.
     *
     * @param state   the engine state just published
     * @param watched the device the engine controller watched at that
     *                transition, if any
     */
    void onEngineState(EngineState state, Optional<DeviceId> watched) {
        Objects.requireNonNull(state, "state must not be null");
        onEngineState(state, watched, EngineStateChange.defaultCause(state));
    }

    /**
     * {@link #onEngineState(EngineState, Optional)} with how a
     * {@link EngineState#DEVICE_LOST} came about, handed on to the record
     * coordinator with the loss (story 338, ruling E5). FX thread.
     *
     * @param state   the engine state just published
     * @param watched the device the engine controller watched at that
     *                transition, if any
     * @param cause   the loss cause the change carried
     */
    void onEngineState(EngineState state, Optional<DeviceId> watched, EngineStateChange.LossCause cause) {
        Objects.requireNonNull(state, "state must not be null");
        Objects.requireNonNull(watched, "watched must not be null");
        Objects.requireNonNull(cause, "cause must not be null");
        DeviceId device = watched.orElse(UNKNOWN_DEVICE);
        if (state == EngineState.DEVICE_LOST) {
            deviceLost = true;
            boolean startAbortedByTheLoss = recordCoordinator.isPreparingTake() || recordCoordinator.isCountingIn();
            recordCoordinator.onDeviceLost(device, cause);
            if (recordCoordinator.getState() != RecordState.DEVICE_LOST) {
                stopInPlaceAfterTheDeviceLoss(!startAbortedByTheLoss);
            }
            return;
        }
        boolean reopened = state == EngineState.STOPPED || state == EngineState.RUNNING;
        if (deviceLost && reopened && audioEngine.isStreamOpen()) {
            deviceLost = false;
            recordCoordinator.onLostDeviceReturned(device);
        }
    }

    /**
     * Story 338, rulings E36 and E65 — the transport's reaction to a device
     * loss that rescued no take: a transport still rolling (PLAYING, a
     * post-roll tail included, or PAUSED) over the lost stream is
     * stopped where the audio stopped. The playhead is not rewound by
     * return-to-start; one {@link TransportEvent.Stopped} carries that
     * position; the post-roll timer is cancelled; the status and the Record
     * button read stopped ({@link #finishDeviceLossStop}), and the status bar
     * says "Stopped" unless it reports a take's outcome, among them the abort
     * of a take the loss caught preparing or counting in. It never runs the
     * Stop gesture ({@code stopTransport}), whose {@code requestStop()} could
     * enter a post-roll over a dead stream, and, like
     * {@code finishDeviceLossStop}, it never closes a stream opened again
     * since the loss. A stopped transport is left alone. Not run for a loss
     * that rescued a take: the rescue stopped the transport already. FX
     * thread.
     *
     * @param sayStopped whether the status bar may say "Stopped": false when
     *                   the loss aborted a take's start, whose message stays
     */
    private void stopInPlaceAfterTheDeviceLoss(boolean sayStopped) {
        Transport transport = project.getTransport();
        if (transport.getState() == TransportState.STOPPED) {
            return;
        }
        if (postRollTimer != null) {
            postRollTimer.stop();
            postRollTimer = null;
        }
        double stoppedAt = transport.getPositionInBeats();
        transport.stop();
        if (transport.getPositionInBeats() != stoppedAt) {
            transport.setPositionInBeats(stoppedAt);
        }
        finishDeviceLossStop(true, core.beatsToFrames(stoppedAt));
        if (sayStopped && !statusShowsARecordingOutcome()) {
            statusBarLabel.setText("Stopped");
            statusBarLabel.setGraphic(IconNode.of(DawIcon.POWER, 12));
        }
    }

    /** The device named when the engine controller watches none (story 327). */
    static final DeviceId UNKNOWN_DEVICE = new DeviceId("unknown", "Unknown audio device");

    /**
     * Story 327 — latched by a {@link EngineState#DEVICE_LOST}
     * {@link #onEngineState} saw, cleared by the lost device's return (the
     * first STOPPED or RUNNING delivered with the stream open). A superset
     * of "the coordinator is DEVICE_LOST": it may stay set after a
     * closed-stream STOPPED, or after the coordinator left DEVICE_LOST by
     * Stop or a Settings apply — harmless, because
     * {@link RecordCoordinator#onLostDeviceReturned} ignores every state but
     * DEVICE_LOST, and a new DEVICE_LOST re-latches it. FX thread.
     */
    private boolean deviceLost;

    /**
     * {@link #stopAudioOutputWhenIdle()}, unless the transport is rolling —
     * PLAYING or RECORDING — when the stream is left running. Run when
     * an audio take Record started ends before capture began: Record pressed
     * again cancels it ({@link #toggleRecord()}), its take directory could not
     * be allocated, or its pipeline could not be built
     * ({@link #onTakeDirectoryAllocated}). FX thread.
     */
    void stopAudioOutputUnlessRolling() {
        TransportState state = project.getTransport().getState();
        if (state != TransportState.PLAYING && state != TransportState.RECORDING) {
            stopAudioOutputWhenIdle();
        }
    }

    boolean hasGraphInstruments() {
        var mixer = project.getMixer();
        // Retain the callback for bypassed instruments so unbypassing while stopped can audition immediately.
        return mixer.getChannels().stream().anyMatch(com.benesquivelmusic.daw.core.mixer.MixerChannel::hasInstrumentInsert)
                || mixer.getReturnBuses().stream().anyMatch(com.benesquivelmusic.daw.core.mixer.MixerChannel::hasInstrumentInsert)
                || mixer.getMasterChannel().hasInstrumentInsert();
    }

    /**
     * Retires this controller. {@code MainController} builds a new
     * {@code TransportController} every time it rebuilds for a project it has
     * loaded, created, imported or restored, and retires the one it replaces,
     * whose project is no longer open. javafx-application-design §15 flags
     * "Unbounded listener registration without matching removal in
     * {@code dispose()}"; the dependents this controller registers on a take
     * cannot be removed from it, so retiring neutralises them. The auto-Stop
     * of a take the capture thread seals early ({@link #stopWhenSealedEarly})
     * is retired: its posted FX turn does nothing — the take's pipeline is
     * left as it is, and nothing is published or shown. So is the turn that
     * publishes a take this controller stopped:
     * when that take's capture thread has terminated,
     * {@link #finishWrittenTake} reads nothing, and neither it nor — for a
     * controller retired while the take's audio was being read back, whose
     * read stops before its next clip — {@link #publishWrittenTake}
     * completes the take or publishes
     * anything — no clip on the replaced project's tracks, no audio attached,
     * no undo entry, no dirty mark, no SUCCESS toast, no report of an early
     * seal or of a failed seal — and instead logs and shows the
     * WARNING of {@link #takeOfAReplacedProjectMessage}, and replaces a status
     * bar that still says {@link #TAKE_FINISHING_MESSAGE} or
     * {@link #TAKE_STILL_WRITING_MESSAGE} with
     * {@link #TAKE_OF_A_REPLACED_PROJECT_STATUS}; the delayed still-writing
     * warning does nothing. Since
     * {@code ProjectLifecycleController} refuses the in-app doors that replace
     * the open project while {@link #isRecordingInFlight()} or
     * {@link #isTakeBeingWritten()}, this is the fallback for a take being
     * written when a replacement bypasses that guard. A take still being
     * prepared is cancelled ({@link #cancelPendingStart}): capture never
     * begins, and the removal of its files is arranged off the FX thread;
     * nothing is shown. For a recording that has begun
     * it is no fallback: retiring stops nothing — an audio take's
     * pipeline stays active with its recording callback installed on the
     * engine, a MIDI recorder stays started on its input, and nothing
     * publishes their clips or notes — and its only effects are that an audio
     * take's auto-Stop does nothing and that the end of a post-roll it was
     * recorded in never comes (below). A post-roll still running is retired
     * too: its timer is stopped and dropped, and the end of a post-roll does
     * nothing once this controller is retired ({@link #finishPostRoll}). The
     * replaced project's transport is left as it is — PLAYING, in its
     * post-roll — as the transport of a project replaced while it is simply
     * PLAYING is left PLAYING: neither this controller nor
     * {@code MainController} stops it. So the engine's output stream, which
     * the next project's controller shares, and the status bar and REC
     * indicator, which it shares too, are not touched; a take that
     * controller is preparing keeps its stream. Quitting the
     * application retires nothing: it replaces no controller. Nothing else is
     * retired: a record-start input check still waiting for its device list
     * finishes as it would have. The live peak channels of the take in hand
     * are closed ({@link #closeCapturePeaks}) — the pipeline of a recording
     * that has begun keeps publishing snapshots, into channels nothing
     * drains any more. Cannot be undone. FX thread.
     */
    void retire() {
        retired = true;
        if (recordCoordinator.isPreparingTake()) {
            recordCoordinator.cancelPendingStart();
        }
        recordCoordinator.retire();
        if (postRollTimer != null) {
            postRollTimer.stop();
            postRollTimer = null;
        }
    }

    /**
     * How {@link #publishWrittenTake} completes a stopped take once its
     * capture thread has terminated and its audio has been read back.
     * Production: {@code RecordingPipeline::completeStop}, the form that is
     * handed the audio. A test seam for the completions this module cannot
     * cause through the real pipeline — one that throws, or one that hands
     * back no clip.
     */
    @FunctionalInterface
    interface TakeCompletion {
        /**
         * @param loadedAudio from a clip's segment-path list to the audio
         *                    read back for it, or {@code null} for none
         */
        List<AudioClip> complete(RecordingPipeline pipeline, Function<List<String>, float[][]> loadedAudio);
    }

    /**
     * How {@link #stop()} schedules the still-writing warning
     * ({@link #warnTakeStillWriting}) {@link #TAKE_STILL_WRITING_DELAY} after
     * a Stop. Production: {@link #afterOnFx}, a {@link PauseTransition}
     * played on the FX thread, which runs {@code action} on a later FX pulse
     * and never blocks the FX thread. A test seam, so that a test runs the
     * action when it chooses instead of when a clock says.
     */
    @FunctionalInterface
    interface FxDelay {
        void after(java.time.Duration delay, Runnable action);
    }

    /**
     * How {@link #stopWhenSealedEarly} and the turn that publishes a take
     * read the take's early-seal signal. Production:
     * {@code RecordingPipeline::earlySeal}. A test seam — the core's ways of
     * sealing a take early (an injected disk-headroom watch, a writer set to
     * fail) are not reachable from this module.
     */
    @FunctionalInterface
    interface EarlySealSignal {
        CompletionStage<EarlySeal> of(RecordingPipeline pipeline);
    }

    /**
     * How the seal a take's Stop — or its device-loss rescue — requested
     * ended, read once by the turn that publishes the take
     * ({@link #finalizationFailureReport}), once the take's completion has
     * returned the clips: the lanes ({@link StopSealFailure}: one threw in
     * the seal) and the final manifest write ({@link FinalManifestFailure}:
     * it failed on every attempt, so the manifest on disk says nothing of
     * the seal). Clean when both are empty: no lane threw, and the final
     * manifest write landed. The early-seal signal is no part of it — it
     * has its own reader ({@link EarlySealSignal}), and the publication
     * turn reads it beside this — so a rescued take is registered only when
     * this is clean and that signal is empty: an early seal can complete
     * inside the stop's own final sweep (an exhaustion, or a write failure
     * applying a block the sweep drains), and such a rescue is reported,
     * not registered (PR #982 review, round 2).
     *
     * @param laneFailure     the failure of a lane's seal, if one threw
     * @param manifestFailure the failure of the final manifest write, if it
     *                        failed on every attempt
     */
    record StopSealOutcome(Optional<StopSealFailure> laneFailure, Optional<FinalManifestFailure> manifestFailure) {

        StopSealOutcome {
            Objects.requireNonNull(laneFailure, "laneFailure must not be null");
            Objects.requireNonNull(manifestFailure, "manifestFailure must not be null");
        }

        /** The outcome the pipeline reports — the production reading. */
        static StopSealOutcome of(RecordingPipeline pipeline) {
            return new StopSealOutcome(pipeline.stopSealFailure(), pipeline.finalManifestFailure());
        }

        /** No lane threw in the seal and the final manifest write landed; says nothing of an early seal, which the caller reads beside it. */
        boolean isClean() {
            return laneFailure.isEmpty() && manifestFailure.isEmpty();
        }
    }

    /**
     * How the turn that publishes a take reads its {@link StopSealOutcome}.
     * Production: {@link StopSealOutcome#of} — the pipeline's own accessors,
     * read once the take's completion has returned the clips. A test seam
     * for the failures this module cannot cause on disk — an {@link Error},
     * a failure after every segment was sealed, a reason of the test's
     * choosing; a real one — a file already at a segment's sealed path, a
     * directory where the manifest's staging file goes — fails the seal
     * through the production wiring.
     */
    @FunctionalInterface
    interface StopSealOutcomeReader {
        StopSealOutcome of(RecordingPipeline pipeline);
    }

    /**
     * Completes a post-roll window: stops the transport and audio engine and
     * resets UI state — the deferred half of the Stop intent. Called
     * automatically by the {@link #postRollTimer} after the configured
     * post-roll duration. Announces {@link TransportEvent.Stopped} with the
     * position at which the tail actually stopped, captured before
     * {@link Transport#finishPostRoll()} rewinds to the play-start anchor
     * (story 315); nothing is announced if the transport was already stopped.
     *
     * <p>Being the deferred half of a Stop, it first cancels an audio take
     * that Record started inside the tail and that is still being prepared,
     * exactly as a Stop cancels it ({@link #cancelPendingStartByUser}).
     * Otherwise that take's readiness turn would still call
     * {@code RecordingPipeline.beginCapture()} after this has stopped the
     * transport and, without an instrument insert, closed the output stream:
     * the transport would go RECORDING, and the take be announced, over a
     * stream that delivers no block. As at the end of a Stop, a status bar
     * that says what became of a recording
     * ({@link #statusShowsARecordingOutcome}) is left as it is instead of
     * saying "Stopped".</p>
     *
     * <p>The cancel and the stop happen only while this controller's tail is
     * still running: the controller is not {@linkplain #retire() retired},
     * and its transport is still in the post-roll a Stop entered
     * ({@link Transport#isInPostRoll()}). The transport leaves that post-roll
     * when the tail ends some other way — for example, Shift+Space
     * ({@link #playWithPreRoll}) or Pause then Play replays, and a Stop over
     * the paused tail, a Stop once the post-roll has been turned off, or the
     * Stop of an audio or mixed take recorded inside the tail stops the
     * transport — but not on a Pause or a Record inside the tail. While a
     * post-roll is still configured, a Stop over the playing tail, or the
     * Stop of a MIDI-only take recorded inside it, does not take the
     * transport out of post-roll either: that Stop enters a new post-roll,
     * stopping this timer and starting the new tail's own. A timer
     * whose tail already ended, or whose controller was retired, does
     * nothing when it fires: no take is cancelled, no transport stopped,
     * nothing announced, and the output stream, the status bar and the REC
     * indicator are left alone. Whatever it does, the timer is
     * dropped.</p>
     */
    private void finishPostRoll() {
        endPostRoll(this::stopAudioOutputWhenIdle);
    }

    /**
     * The whole of {@link #finishPostRoll()}, with the stream's idle close
     * handed in: the post-roll timer, a Stop and a close end the tail through
     * {@link #stopAudioOutputWhenIdle}, a render-drive halt's Stop through
     * nothing, because the halt's own close follows on the same frame (story
     * 337, ruling E69).
     *
     * @param closeWhenIdle what closes the output stream once the tail has stopped
     */
    private void endPostRoll(Runnable closeWhenIdle) {
        postRollTimer = null;
        Transport transport = project.getTransport();
        if (retired || !transport.isInPostRoll()) {
            return;
        }
        if (recordCoordinator.isPreparingTake()) {
            recordCoordinator.cancelPendingStartByUser();
        }
        long stoppedAtFrames = core.beatsToFrames(transport.getPositionInBeats());
        boolean wasRolling = transport.getState() != TransportState.STOPPED;
        transport.finishPostRoll();
        if (wasRolling) {
            EventBusPublisher.publish(new TransportEvent.Stopped(stoppedAtFrames, Instant.now()));
        }
        closeWhenIdle.run();
        updateStatus();
        if (!statusShowsARecordingOutcome()) {
            statusBarLabel.setText("Stopped");
        }
        statusBarLabel.setGraphic(IconNode.of(DawIcon.POWER, 12));
        recordButton.setOpacity(1.0);
        recordButton.setStyle("");
    }

    /** The status text of a seek refused while a take counts in (story 328 review). */
    static final String SEEK_REFUSED_DURING_COUNT_IN = "Cannot move the playhead during the count-in — stop first";

    /** The status text of a loop toggle refused while a loop-record take is in progress (story 328 review round 2). */
    static final String LOOP_REFUSED_DURING_LOOP_RECORD_TAKE =
            "Loop: cannot change while a loop-record take is in progress — stop first";

    /**
     * Story 328 review — a seek while a take counts in is refused at the
     * same layer that refuses Play: the take's clip and MIDI anchors were
     * fixed at the record position when the count-in began, and the render
     * thread's record start stamps the capture origin from the live
     * position, so a seek in between would record from one place and place
     * the take at another. Every user seek entry — Home/End and the skip
     * buttons here, the ruler click and clip-gesture seeks through
     * {@code MainController.seekToPosition} — asks this first. Stop cancels
     * the count-in and frees the playhead. FX thread.
     *
     * @return {@code true} when the seek was refused and the status line says so
     */
    boolean refuseSeekWhileCountingIn() {
        if (!recordCoordinator.isCountingIn()) {
            return false;
        }
        statusBarLabel.setText(SEEK_REFUSED_DURING_COUNT_IN);
        statusBarLabel.setGraphic(IconNode.of(DawIcon.PHANTOM_POWER, 12));
        LOG.fine(SEEK_REFUSED_DURING_COUNT_IN);
        return true;
    }

    @Override
    public void skipBack() {
        if (refuseSeekWhileCountingIn()) {
            return;
        }
        // While PLAYING/RECORDING the seek is queued and lands at the next
        // block boundary (story 315); when idle it applies immediately. Either
        // way the bound time display follows the VM playhead — no direct write.
        // Absolute target (zero), so no seek base is read at all.
        project.getTransport().setPositionInBeats(0.0);
        statusBarLabel.setText("Skipped to beginning");
        statusBarLabel.setGraphic(IconNode.of(DawIcon.SKIP_BACK, 12));
    }

    @Override
    public void skipForward() {
        if (refuseSeekWhileCountingIn()) {
            return;
        }
        Transport transport = project.getTransport();
        double jump = 4.0 * transport.getTimeSignatureNumerator();
        // RELATIVE seek — compose against the pending seek target, not the
        // committed position (story 315 review). While the RT clock owns the
        // transport a seek sits in a single-slot, last-writer-wins queue and the
        // committed position does not move until the next block boundary; two
        // Skip Forwards inside one block would both add the jump to the same
        // base and the queue would keep only the second, landing one jump ahead
        // instead of two. getSeekTargetInBeats() returns the queued target when
        // one is pending, so successive relative seeks accumulate.
        double newPosition = transport.getSeekTargetInBeats() + jump;
        if (snapEnabled.getAsBoolean()) {
            newPosition = SnapQuantizer.quantize(newPosition, gridResolution.get(),
                    transport.getTimeSignatureNumerator());
        }
        transport.setPositionInBeats(newPosition);
        statusBarLabel.setText("Skipped forward");
        statusBarLabel.setGraphic(IconNode.of(DawIcon.SKIP_FORWARD, 12));
    }

    /**
     * Sets the initial tempo (§5.2 "Set tempo") — a pure delegate to the
     * composed cascade: VALIDATE throws {@link IllegalArgumentException} for
     * an out-of-range/NaN tempo (the contract the tempo-field binder's
     * snap-back relies on), MUTATE fires the core signal, ANNOUNCE publishes
     * {@link TransportEvent.TempoChanged}.
     *
     * @param bpm the requested tempo in beats per minute
     */
    @Override
    public void setTempo(double bpm) {
        core.setTempo(bpm);
    }

    /**
     * Toggles loop playback (§5.2 "Toggle loop"). MUTATE, PROJECT (the
     * project is marked dirty: the loop's enabled flag is saved with it) and
     * ANNOUNCE delegate to the composed cascade; a toggle refused below
     * reaches none of them. The Loop button's {@code :active} pseudo-class
     * is driven solely by {@code TransportControlBinder.bindLoop} observing
     * {@code TransportVM.loopRegion} — the imperative poke (and the retired
     * {@code syncLoopButtonState()}) are gone, so a loop defined from ANY
     * surface (toolbar, ruler Shift-click/drag) lights the button the same way
     * (story 315).
     */
    @Override
    public void toggleLoop() {
        if (project.getTransport().isLoopRecordEnabled() && recordCoordinator.isRecordingInFlight()) {
            // Story 328 review round 2 (book §5.6): a loop-record take took
            // "loop playback on" into its configuration once, before
            // prepare — the flush thread seals a lap per wrap. Loop off
            // mid-take would wrap no more and the take would end as a
            // one-lane stack with a comp clip; refused like Loop Rec
            // itself. Every loop toggle — the Loop button, the keyboard
            // shortcut — is the one command cascade through here. The
            // ruler's gestures are not gated (future story 358): they move
            // the loop's bounds, and an upper-half Shift+press defines and
            // enables a loop.
            statusBarLabel.setText(LOOP_REFUSED_DURING_LOOP_RECORD_TAKE);
            statusBarLabel.setGraphic(IconNode.of(DawIcon.LOOP, 12));
            LOG.fine(LOOP_REFUSED_DURING_LOOP_RECORD_TAKE);
            return;
        }
        core.toggleLoop();
        String loopState = project.getTransport().isLoopEnabled() ? "Loop: ON" : "Loop: OFF";
        statusBarLabel.setText(loopState);
        statusBarLabel.setGraphic(IconNode.of(DawIcon.LOOP, 12));
        LOG.fine(loopState);
    }

    /**
     * Toggles loop-record (story 328, book §5.6; sibling of
     * {@link #toggleLoop()}). VALIDATE: refused — no MUTATE, no ANNOUNCE,
     * a status-line message — while a take is being prepared, counting in,
     * recording or still being written, because the mode is part of a
     * take's configuration and the pipeline takes it once, before prepare
     * ({@code RecordCoordinator}). The Loop Rec button's {@code :active}
     * pseudo-class follows {@code TransportVM.loopRecord} through
     * {@code TransportControlBinder.bindLoopRecord}.
     */
    @Override
    public void toggleLoopRecord() {
        if (recordCoordinator.isRecordingInFlight() || recordCoordinator.isTakeBeingWritten()) {
            String refused = "Loop Record: cannot change while a take is in progress — stop first";
            statusBarLabel.setText(refused);
            statusBarLabel.setGraphic(IconNode.of(DawIcon.LOOP, 12));
            LOG.fine(refused);
            return;
        }
        core.toggleLoopRecord();
        String state = project.getTransport().isLoopRecordEnabled()
                ? "Loop Record: ON — each loop lap stacks a take lane"
                : "Loop Record: OFF";
        statusBarLabel.setText(state);
        statusBarLabel.setGraphic(IconNode.of(DawIcon.LOOP, 12));
        LOG.fine(state);
    }

    // ── Punch (story 328, book §5.6) ─────────────────────────────────────────

    /**
     * Sets punch-in at the playhead (sibling of {@link #toggleLoop()}): the
     * composed cascade owns the region rules, the dirty mark — when the region
     * it installs differs from the one installed before — and the
     * {@code PunchChanged} announce; this layer only reports the result on the
     * status line.
     */
    @Override
    public void setPunchIn() {
        core.setPunchIn();
        reportPunch("Punch In set");
    }

    /** Sets punch-out at the playhead; see {@link #setPunchIn()}. */
    @Override
    public void setPunchOut() {
        core.setPunchOut();
        reportPunch("Punch Out set");
    }

    /**
     * Flips the punch region's enabled flag, which marks the project dirty.
     * With no region installed the cascade leaves the transport and the
     * project's dirty flag untouched, and the status line explains how to
     * create one.
     */
    @Override
    public void togglePunch() {
        core.togglePunch();
        reportPunch("Punch");
    }

    private void reportPunch(String prefix) {
        PunchRegion region = project.getTransport().getPunchRegion();
        String text = region == null
                ? "Punch: no region — set Punch In (I) or Punch Out (O) at the playhead first"
                : prefix + " — " + (region.enabled() ? "ON" : "OFF")
                        + " [" + formatFrames(region.startFrames()) + " .. " + formatFrames(region.endFrames()) + "]";
        statusBarLabel.setText(text);
        statusBarLabel.setGraphic(IconNode.of(DawIcon.MARKER, 12));
        LOG.fine(text);
    }

    private String formatFrames(long projectFrames) {
        double seconds = projectFrames / project.getFormat().sampleRate();
        return String.format("%.3f s", seconds);
    }

    // ── Pre-Roll / Post-Roll (Story 134) ─────────────────────────────────────

    /**
     * Starts playback with pre-roll applied (Story 134). The transport
     * is seeked back by the configured pre-roll bar count and playback
     * begins. If pre-roll is disabled or {@code preBars == 0}, this is
     * equivalent to {@link #start()}.
     *
     * <p>During the pre-roll window the transport's
     * {@link Transport#isInputCaptureGated()} flag is {@code true} —
     * the recording pipeline reads it to suppress capture so the user
     * hears context but no input is recorded.</p>
     *
     * <p>VALIDATE (story 315 review): a no-op while RECORDING — Stop is the
     * only way out of record, exactly as in {@link #start()}. The guard sits
     * before the engine call so neither the audio output nor the status bar is
     * touched by a rejected intent; {@link Transport#playWithPreRoll()} itself
     * is permissive and would otherwise drop the transport out of record
     * without finalizing the active recording pipeline.</p>
     *
     * <p>ANNOUNCE (story 315 review): {@link TransportEvent.Started} is
     * published here too, carrying the <em>post-rewind</em> position — this was
     * the one start path that announced nothing, so a bus consumer pairing
     * Started with Stopped saw an unmatched Stopped whenever the user started
     * with pre-roll. {@link Transport#playWithPreRoll()} always transitions the
     * transport to PLAYING (re-anchoring and rewinding when a pre-roll is
     * configured), so once VALIDATE passes the announce always follows the
     * actual transition.</p>
     */
    @Override
    public void playWithPreRoll() {
        // Story 315 review — VALIDATE before touching the engine (mirrors
        // start()): Shift+Space while RECORDING must not leave record, nor
        // start playback under a take that is being prepared.
        if (recordCoordinator.isPreparingTake() || recordCoordinator.isCountingIn()
                || project.getTransport().getState() == TransportState.RECORDING) {
            return;
        }
        if (refusePlaybackWhileDeviceLost()) {
            return;
        }
        if (!startAudioOutputOrRefuse("Pre-roll playback")) {
            return;
        }
        double shift = project.getTransport().playWithPreRoll();
        EventBusPublisher.publish(new TransportEvent.Started(
                core.beatsToFrames(project.getTransport().getPositionInBeats()), Instant.now()));
        updateStatus();
        if (shift > 0) {
            statusBarLabel.setText(String.format(
                    "Pre-roll: %.1f beats (monitoring only)…", shift));
        } else {
            statusBarLabel.setText("Playing...");
        }
        statusBarLabel.setGraphic(IconNode.of(DawIcon.PLAY_CIRCLE, 12));
    }

    /**
     * Toggles pre-roll — the Pre-Roll button, and the keyboard shortcut —
     * without changing whether post-roll rolls. The stored
     * {@code (preBars, postBars, enabled)} are three facts the project file
     * keeps (story 330), so the click works from what the toggle shows, the
     * transport's value (pre-roll rolls when {@code enabled && preBars > 0}),
     * not from the bar count alone:
     * <ul>
     *   <li>turning it off while post-roll rolls keeps post-roll on and
     *       zeroes the pre-roll bars, {@code (0, postBars, true)}; with
     *       post-roll off it clears {@code enabled} and keeps the bar count,
     *       {@code (preBars, 0, false)};</li>
     *   <li>turning it on uses the stored bar count, or
     *       {@value #DEFAULT_BARS} when there is none, and sets
     *       {@code enabled}; post-roll keeps its bars when it rolls, and an
     *       inert post-roll amount is dropped rather than armed by a click on
     *       the other side.</li>
     * </ul>
     * A changed value marks the project dirty, with no undo entry
     * ({@link #commitPreRollPostRoll}). A click the window's edit gate
     * refuses writes no status text (PR #989 review 5711460812).
     */
    void onTogglePreRoll() {
        PreRollPostRoll next = toggled(project.getTransport().getPreRollPostRoll(), true);
        if (commitPreRollPostRoll(next)) {
            statusBarLabel.setText("Pre-roll: " + (rolls(next, true) ? "ON" : "OFF"));
        }
    }

    /**
     * Toggles post-roll without changing whether pre-roll rolls: the mirror
     * of {@link #onTogglePreRoll()}, by the same rules with the sides
     * swapped. A changed value marks the project dirty, with no undo entry
     * ({@link #commitPreRollPostRoll}). A click the window's edit gate
     * refuses writes no status text (PR #989 review 5711460812).
     */
    void onTogglePostRoll() {
        PreRollPostRoll next = toggled(project.getTransport().getPreRollPostRoll(), false);
        if (commitPreRollPostRoll(next)) {
            statusBarLabel.setText("Post-roll: " + (rolls(next, false) ? "ON" : "OFF"));
        }
    }

    /** Whether the pre-roll ({@code pre}) or the post-roll side of {@code prpr} rolls: what its toggle shows. */
    private static boolean rolls(PreRollPostRoll prpr, boolean pre) {
        return prpr.enabled() && (pre ? prpr.preBars() : prpr.postBars()) > 0;
    }

    /**
     * The value a click on the pre-roll ({@code pre}) or the post-roll
     * toggle commits over {@code current} ({@link #onTogglePreRoll()}). A
     * click never changes whether the other side rolls; where the single
     * {@code enabled} flag forces a choice, the other side's inert amount is
     * dropped.
     */
    private static PreRollPostRoll toggled(PreRollPostRoll current, boolean pre) {
        int bars = pre ? current.preBars() : current.postBars();
        int otherBars = pre ? current.postBars() : current.preBars();
        boolean otherRolls = rolls(current, !pre);
        int nextBars;
        int nextOtherBars;
        boolean enabled;
        if (rolls(current, pre)) {
            // Off. With the other side off as well, enabled is all that
            // stops this side, and the other side's bars are already 0.
            nextBars = otherRolls ? 0 : bars;
            nextOtherBars = otherRolls ? otherBars : 0;
            enabled = otherRolls;
        } else {
            nextBars = bars > 0 ? bars : DEFAULT_BARS;
            nextOtherBars = otherRolls ? otherBars : 0;
            enabled = true;
        }
        return pre
                ? new PreRollPostRoll(nextBars, nextOtherBars, enabled)
                : new PreRollPostRoll(nextOtherBars, nextBars, enabled);
    }

    /**
     * The one way a pre/post-roll control writes the transport — both
     * toggles and both spinners (Control Synchronization Design Book §5.2):
     * a value different from the stored one is set and marks the project
     * dirty, since the project file stores it; the stored value itself is
     * not written again and does not mark it. Either way the controls are
     * synced. No undo entry: pre/post-roll is a dirty-only transport
     * setting, like the loop and the punch region (Control Synchronization
     * Design Book §5.2). No bus event either: no {@code TransportEvent}
     * exists for pre/post-roll. Refused while the project's actions are not
     * allowed (the close's gate, whatever raised the edit — a click, a key,
     * a focus change or an assistive technology's action): the controls are
     * synced back and nothing is written (PR #989 review 5711460812).
     *
     * @return whether the edit was admitted
     */
    private boolean commitPreRollPostRoll(PreRollPostRoll next) {
        if (!projectActionsAllowed.getAsBoolean()) {
            syncPreRollControls();
            return false;
        }
        Transport transport = project.getTransport();
        if (!next.equals(transport.getPreRollPostRoll())) {
            transport.setPreRollPostRoll(next);
            project.markDirty();
        }
        syncPreRollControls();
        return true;
    }

    /**
     * Builds the toggle buttons and bar-count spinners for pre-roll and
     * post-roll, returning an {@link HBox} suitable for mounting on the
     * transport bar. The controls are wired bidirectionally with
     * {@link Transport#setPreRollPostRoll}: a toggle click
     * ({@link #onTogglePreRoll()}, {@link #onTogglePostRoll()}) or a spinner
     * edit changes the configuration, and {@link #syncPreRollControls()}
     * shows it. Range 0–{@link PreRollPostRoll#MAX_BARS}, default
     * {@value #DEFAULT_BARS}.
     *
     * <p>Building them writes nothing: the controls are rebuilt for every
     * project load, after the project is marked clean, and the sync that
     * shows the restored value — every stored value, an inert
     * {@code (2, 0, false)} included — leaves the transport and the
     * project's clean state as they were. Every count a stored value can
     * hold is one the spinners show: {@link PreRollPostRoll} rejects a count
     * above {@link PreRollPostRoll#MAX_BARS}, the spinners' bound.</p>
     *
     * <p>This method is package-private and idempotent: calling it more
     * than once returns the <em>same</em> cached {@link HBox} instance,
     * avoiding the JavaFX restriction that a {@code Node} can only have
     * one parent.</p>
     *
     * @return an {@link HBox} containing the pre-roll and post-roll
     *         toggles and spinners
     */
    HBox createPreRollPostRollControls() {
        if (preRollControlsBox != null) {
            return preRollControlsBox;
        }
        preRollToggle = new ToggleButton("Pre-Roll");
        preRollToggle.getStyleClass().addAll("dawg-button", "size-transport", "pre-roll-button");
        preRollToggle.setGraphic(IconNode.of(DawIcon.REWIND, 12));
        preRollToggle.setTooltip(new Tooltip(
                "Pre-Roll: seek back by N bars before playback"));
        preRollToggle.setOnAction(_ -> onTogglePreRoll());

        postRollToggle = new ToggleButton("Post-Roll");
        postRollToggle.getStyleClass().addAll("dawg-button", "size-transport", "post-roll-button");
        postRollToggle.setGraphic(IconNode.of(DawIcon.FAST_FORWARD, 12));
        postRollToggle.setTooltip(new Tooltip(
                "Post-Roll: keep playing for N bars after stop"));
        postRollToggle.setOnAction(_ -> onTogglePostRoll());

        // A listener, not a binding: the spinner is a two-way control. It
        // reads the spinner's live value — a later listener of a nested
        // change is handed stale values — and is a no-op for the stored bar
        // count, which is every value the sync below sets.
        preRollSpinner = createBarSpinner();
        preRollSpinner.valueProperty().addListener((_, _, _) -> applySpinnerChange(/*pre=*/true));

        postRollSpinner = createBarSpinner();
        postRollSpinner.valueProperty().addListener((_, _, _) -> applySpinnerChange(/*pre=*/false));

        syncPreRollControls();

        preRollControlsBox = new HBox(4, preRollToggle, preRollSpinner,
                postRollToggle, postRollSpinner);
        preRollControlsBox.setAlignment(Pos.CENTER);
        preRollControlsBox.getStyleClass().add("toolbar-button-group");
        return preRollControlsBox;
    }

    private static Spinner<Integer> createBarSpinner() {
        SpinnerValueFactory.IntegerSpinnerValueFactory factory =
                new SpinnerValueFactory.IntegerSpinnerValueFactory(0, PreRollPostRoll.MAX_BARS, DEFAULT_BARS);
        Spinner<Integer> spinner = new Spinner<>(factory);
        spinner.setEditable(true);
        spinner.setPrefWidth(64);
        spinner.getStyleClass().add("pre-roll-spinner");
        return spinner;
    }

    /**
     * Applies an edit of the pre-roll ({@code pre}) or the post-roll
     * spinner: only that side's bar count changes, and {@code enabled}
     * stays as stored — so changing the amount of a side that is off does
     * not arm it, and with {@code enabled} set a side moved off zero rolls.
     * Both counts at zero is {@link PreRollPostRoll#DISABLED}. The spinner's
     * live value is read, never the listener's new value (a later listener
     * of a nested change sees stale values); a value equal to the stored
     * bar count — every value {@link #syncPreRollControls()} sets — writes
     * nothing.
     */
    private void applySpinnerChange(boolean pre) {
        Integer live = (pre ? preRollSpinner : postRollSpinner).getValue();
        int v = (live == null) ? 0 : Math.max(0, Math.min(PreRollPostRoll.MAX_BARS, live));
        PreRollPostRoll current = project.getTransport().getPreRollPostRoll();
        if (v == (pre ? current.preBars() : current.postBars())) {
            return;
        }
        int preBars = pre ? v : current.preBars();
        int postBars = pre ? current.postBars() : v;
        commitPreRollPostRoll(preBars == 0 && postBars == 0
                ? PreRollPostRoll.DISABLED
                : new PreRollPostRoll(preBars, postBars, current.enabled()));
    }

    /**
     * Pushes the current {@link Transport#getPreRollPostRoll()} state onto
     * the toggle buttons and spinners, if mounted: each toggle selected
     * while its side rolls, each spinner showing its stored bar count. Safe
     * to call when controls have not been built — it is a no-op. It never
     * writes the transport: the spinner listener it fires finds the stored
     * bar count and returns.
     */
    void syncPreRollControls() {
        if (preRollToggle == null) {
            return;
        }
        PreRollPostRoll prpr = project.getTransport().getPreRollPostRoll();
        preRollToggle.setSelected(rolls(prpr, true));
        postRollToggle.setSelected(rolls(prpr, false));
        // setValue fires the spinner listener (a no-op for the stored bar
        // count); skip it when the value already matches.
        if (preRollSpinner.getValue() == null
                || preRollSpinner.getValue() != prpr.preBars()) {
            preRollSpinner.getValueFactory().setValue(prpr.preBars());
        }
        if (postRollSpinner.getValue() == null
                || postRollSpinner.getValue() != prpr.postBars()) {
            postRollSpinner.getValueFactory().setValue(prpr.postBars());
        }
    }

    /** Returns the pre-roll toggle button (for tests). May be {@code null}. */
    ToggleButton preRollToggleForTest() { return preRollToggle; }
    /** Returns the post-roll toggle button (for tests). May be {@code null}. */
    ToggleButton postRollToggleForTest() { return postRollToggle; }
    /** Returns the pre-roll spinner (for tests). May be {@code null}. */
    Spinner<Integer> preRollSpinnerForTest() { return preRollSpinner; }
    /** Returns the post-roll spinner (for tests). May be {@code null}. */
    Spinner<Integer> postRollSpinnerForTest() { return postRollSpinner; }

    // ── Status update ────────────────────────────────────────────────────────

    void updateStatus() {
        Transport transport = project.getTransport();
        TransportState state = transport.getState();

        var recordState = recordCoordinator.getState();
        statusLabel.setText(recordState == RecordState.IDLE ? state.name() : recordState.name());
        statusLabel.getStyleClass().removeAll(
                "status-recording", "status-playing", "status-stopped", "status-paused", "status-device-lost");
        if (recordState == RecordState.DEVICE_LOST) {
            // Story 327 (book §6.5): DEVICE_LOST renders the record state, not
            // the stopped transport. Only this label shows the record state's
            // "Device lost"; the status strip's Engine cell shows the
            // engine's loss (story 338, ruling E26).
            statusLabel.setText("Device lost");
            statusLabel.getStyleClass().add("status-device-lost");
            statusLabel.setGraphic(IconNode.of(DawIcon.WARNING, 12));
        } else {
            switch (state) {
                case RECORDING -> {
                    statusLabel.getStyleClass().add("status-recording");
                    statusLabel.setGraphic(IconNode.of(DawIcon.LIVE, 12));
                }
                case PLAYING -> {
                    statusLabel.getStyleClass().add("status-playing");
                    statusLabel.setGraphic(IconNode.of(DawIcon.PLAY, 12));
                }
                case PAUSED -> {
                    statusLabel.getStyleClass().add("status-paused");
                    statusLabel.setGraphic(IconNode.of(DawIcon.PAUSE, 12));
                }
                default -> {
                    statusLabel.getStyleClass().add("status-stopped");
                    statusLabel.setGraphic(IconNode.of(DawIcon.POWER, 12));
                }
            }
        }

        // Smooth fade-in so the status label change feels polished —
        // decorative transitional motion, gated by global Reduce Motion
        // (story 279). With Reduce Motion on the label is shown at once.
        if (MotionManager.getDefault().isAnimationAllowed()) {
            statusLabel.setOpacity(0.0);
            FadeTransition fadeIn = new FadeTransition(Duration.millis(200), statusLabel);
            fadeIn.setFromValue(0.0);
            fadeIn.setToValue(1.0);
            fadeIn.play();
        } else {
            statusLabel.setOpacity(1.0);
        }

        // Play is a toggle (UI Design Book §5.1) — it stays enabled while
        // playing so the user can pause. Record stays enabled during
        // recording so the :active pseudo-class remains visible and a
        // second Record press requests toggle-stop through RecordCoordinator.
        // Story 325's double-press test pins the single-take contract. Stop stays
        // enabled while STOPPED so the double-stop rewind-to-zero gesture
        // remains reachable (story 315). The play/record/loop :active
        // pseudo-classes are the TransportControlBinder's alone — the
        // binder observes TransportVM and is the single writer (§4.4).
        playButton.setDisable(recordCoordinator.isRecordingInFlight() || state == TransportState.RECORDING);
    }

    /**
     * Strips the leading {@link StatusCellLabel#CELL_SEPARATOR} so callers
     * can use {@code startsWith} on the raw cell text (story 274).
     */
    private static String stripCellSeparator(String text) {
        return text.startsWith(StatusCellLabel.CELL_SEPARATOR)
                ? text.substring(StatusCellLabel.CELL_SEPARATOR.length())
                : text;
    }

    RecordCoordinator recordCoordinator() { return recordCoordinator; }
    @Override public void toggleRecord() { recordCoordinator.toggleRecord(); }
    boolean isRecordingInFlight() { return recordCoordinator.isRecordingInFlight(); }
    boolean isPreparingTake() { return recordCoordinator.isPreparingTake(); }
    boolean isCountingIn() { return recordCoordinator.isCountingIn(); }
    boolean isTakeBeingWritten() { return recordCoordinator.isTakeBeingWritten(); }
    ReadOnlyBooleanProperty takeBeingWrittenProperty() { return recordCoordinator.takeBeingWrittenProperty(); }
    long takePublicationsWithClips() { return recordCoordinator.takePublicationsWithClips(); }
    Optional<CapturePeakSnapshot> liveCapturePeaks(String id) { return recordCoordinator.liveCapturePeaks(id); }
    Optional<Thread> pendingSessionInputCheck() { return recordCoordinator.pendingSessionInputCheck(); }
    Optional<Path> activeTakeDirectory() { return recordCoordinator.activeTakeDirectory(); }
    void setTakeCompletionForTest(TakeCompletion value) { recordCoordinator.setTakeCompletionForTest(value); }
    void setStillWritingDelayForTest(FxDelay value) { recordCoordinator.setStillWritingDelayForTest(value); }
    void setStorageExecutorForTest(Executor value) { recordCoordinator.setStorageExecutorForTest(value); }
    void setPipelineSetupForTest(Consumer<RecordingPipeline> value) { recordCoordinator.setPipelineSetupForTest(value); }
    void setEarlySealSignalForTest(EarlySealSignal value) { recordCoordinator.setEarlySealSignalForTest(value); }
    void setStopSealOutcomeForTest(StopSealOutcomeReader value) { recordCoordinator.setStopSealOutcomeForTest(value); }
    void setMidiInputDeviceResolverForTest(Function<String, MidiDevice> value) { recordCoordinator.setMidiInputDeviceResolverForTest(value); }
    static String takeOfAReplacedProjectMessage(String name, Path path) { return RecordCoordinator.takeOfAReplacedProjectMessage(name, path); }
    static String takeSealedEarlyMessage(EarlySeal seal, int count, Path path) { return RecordCoordinator.takeSealedEarlyMessage(seal, count, path); }
    static String stopSealFailedMessage(StopSealFailure failure, int count, Path path) { return RecordCoordinator.stopSealFailedMessage(failure, count, path); }
    static String finalManifestNotWrittenMessage(FinalManifestFailure failure, int count) { return RecordCoordinator.finalManifestNotWrittenMessage(failure, count); }
}
