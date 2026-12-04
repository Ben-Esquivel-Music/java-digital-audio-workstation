package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.controls.InsertSlotModel;
import com.benesquivelmusic.daw.app.ui.display.MiniClipIndicator;
import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.icons.IconNode;
import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.recording.SessionInputSelection;
import com.benesquivelmusic.daw.app.ui.vm.ChannelVM;
import com.benesquivelmusic.daw.app.ui.vm.TrackChannelRegistry;
import com.benesquivelmusic.daw.app.ui.vm.TrackControlBinder;
import com.benesquivelmusic.daw.app.ui.vm.TrackControlWiring;
import com.benesquivelmusic.daw.app.ui.vm.TrackVM;
import com.benesquivelmusic.daw.core.analysis.InputLevelMonitor;
import com.benesquivelmusic.daw.core.analysis.InputLevelMonitorRegistry;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioDeviceManager;
import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.SampleRateConversionCache;
import com.benesquivelmusic.daw.core.audio.SplitClipAction;
import com.benesquivelmusic.daw.core.automation.AutomationParameter;
import com.benesquivelmusic.daw.core.event.EventBusPublisher;
import com.benesquivelmusic.daw.core.export.MidiFileExporter;
import com.benesquivelmusic.daw.core.export.TrackBouncer;
import com.benesquivelmusic.daw.core.export.WavExporter;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.persistence.AtomicFileWriter;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackFoldState;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.CompoundUndoableAction;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.core.undo.UndoableAction;
import com.benesquivelmusic.daw.sdk.audio.AudioDeviceInfo;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.event.MixerEvent;
import com.benesquivelmusic.daw.app.ui.motion.MotionManager;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.TranslateTransition;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Builds and manages individual track strips in the arrangement track list.
 *
 * <p>Extracted from {@link MainController} to isolate track-strip construction,
 * context-menu building, and inline-rename logic into a dedicated, independently
 * testable class. All dependencies are received via constructor injection.</p>
 *
 * <h2>Control truth (story 322)</h2>
 *
 * <p>The strip's volume / pan sliders and mute / solo / arm buttons never
 * write the {@link Track} themselves. Each strip is bound through the live
 * {@link TrackControlWiring} — a {@link TrackControlBinder} over the
 * registry's {@link TrackVM}/{@link ChannelVM} raising {@code TrackCommand}s
 * into the one command sink — so an arrangement gesture drives exactly the
 * intent path the mixer strips drive (Audio Engine Wiring Design Book §2.10,
 * §5.6 "Arrangement strip vol/pan/mute/solo"). Every visual on the strip is a
 * VM subscriber: the {@code :active} pseudo-class of the three buttons, the
 * status-bar messages, the story-137 clip indicator, and the insert
 * indicators (rendered from {@link ChannelVM#insertsProperty()}, the channel's
 * real rack — the hard-coded five-icon chain is gone).</p>
 *
 * <p>Binding follows the strip's presence in the track-list panel: the
 * binder is installed when the strip's {@code parent} becomes the panel and
 * disposed when it leaves (remove, undo-remove, reorder, project rebuild) —
 * so an undo that re-adds a strip after the registry recreated the track's
 * VMs re-binds against the fresh ones. {@link #dispose()} releases every
 * binding of the generation.</p>
 */
final class TrackStripController {

    private static final Logger LOG = Logger.getLogger(TrackStripController.class.getName());

    /**
     * The files a WAV export is writing. Static, because this controller is
     * rebuilt for each project while an export may outlive it. FX thread
     * adds and removes, so two exports to one file are refused deterministically.
     */
    private static final Set<Path> WAV_EXPORTS_IN_FLIGHT = ConcurrentHashMap.newKeySet();

    /** Icon size for track-strip controls (mute, solo, arm). */
    static final double TRACK_CONTROL_ICON_SIZE = 14;
    /** Icon size for track-type indicators. */
    static final double TRACK_TYPE_ICON_SIZE = 18;
    private static final double EXPANDED_TRACK_HEIGHT = 120;
    /** Custom data format for track-ID drag-and-drop payloads. */
    private static final DataFormat TRACK_ID_FORMAT =
            new DataFormat("application/x-daw-track-id");
    /** The {@code :active} pseudo-class the strip toggles share with the binder (UI Design Book §2.1). */
    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");
    /** Node-properties key under which a strip carries its {@link StripControls}. */
    private static final Object STRIP_CONTROLS_KEY = new Object();
    /** Placeholder text rendered when a channel has no inserts. */
    static final String NO_INSERTS_TEXT = "(no inserts)";
    /** Style class of a bypassed insert indicator (consumed by styles.css). */
    static final String BYPASSED_STYLE_CLASS = "bypassed";
    /** Style class of an offline insert indicator (story 334, ruling E22; consumed by styles.css). */
    static final String OFFLINE_STYLE_CLASS = "offline";

    /**
     * The handles of one strip that the VM binding attaches to. Stored on the
     * strip node itself (its {@code properties}) so a strip re-added after an
     * undo can be re-bound without this controller retaining removed strips.
     * Package-visible for tests via {@link #controlsOf(HBox)}.
     */
    record StripControls(Label nameLabel,
                         Slider volumeSlider,
                         Slider panSlider,
                         Button muteBtn,
                         Button soloBtn,
                         Button armBtn,
                         HBox insertChain,
                         HBox clipIndicatorSlot,
                         Label ioLabel) {
    }

    /** One live binding: the VMs a strip observes and the disposers that detach it. */
    private record StripBinding(Track track, TrackVM trackVm, HBox clipIndicatorSlot,
                                List<Runnable> disposers) {
    }

    private final DawProject project;
    private final UndoManager undoManager;
    private final AudioEngine audioEngine;
    private final MixerView mixerView;
    private final NotificationBar notificationBar;
    private final Label statusBarLabel;
    private final VBox trackListPanel;
    private final BorderPane rootPane;
    private final ClipboardManager clipboardManager;
    private final SelectionModel selectionModel;

    /**
     * Story 293 — direct collaborators replacing the retired {@code Host}
     * callback-up interface (CONTROL_SYNCHRONIZATION_DESIGN_BOOK §9). This
     * controller is reconstructed on every project load
     * ({@code MainController.handleProjectRebuild}), so the project / undo
     * manager are passed by value; the action runnables and live-state
     * suppliers below are direct functional seams. {@code syncMenuState} was
     * {@code updateUndoRedoState}; {@code undoLastAction} is wired as the undo
     * callback on "with-undo" notifications. The former
     * {@code updateArrangementPlaceholder()} is dropped (the placeholder now
     * binds {@code ProjectVM.tracks}).
     */
    private final Runnable syncMenuState;
    private final Runnable undoLastAction;
    private final Runnable zoomIn;
    private final Runnable zoomOut;
    private final Runnable toggleSnap;
    private final Runnable skipToStart;
    private final Runnable markDirty;
    private final BooleanSupplier snapEnabled;
    private final Supplier<ZoomLevel> currentZoomLevel;
    private final Supplier<EditorView> editorView;
    /**
     * Story 322 — the live per-project-generation {@link TrackControlWiring}
     * (registry + command sink) the arrangement strips bind their mute / solo /
     * arm / volume / pan through, so they drive the same intent path as the
     * mixer strips (Audio Engine Wiring Design Book §2.10, §5.6). A supplier,
     * not an instance: {@code MainController.rebuildTrackControlWiring()}
     * swaps the generation per project load. Held here for the strip-binding
     * rewire of {@code addTrackToUI}.
     */
    private final Supplier<TrackControlWiring> trackControlWiring;
    /**
     * The persisted session input: only READ here, as the input-port dialog's
     * preselection for a track with no input identity (or legacy row
     * suggestion) of its own. A per-track pick
     * never writes it.
     */
    private final SessionInputSelection sessionInputSelection;
    /** Asks the user for a per-track input; the modal dialog unless a test scripts the answer. */
    private InputPortSelectionDialog.Chooser inputPortChooser = InputPortSelectionDialog.Chooser.MODAL;
    /** Live bindings keyed by strip node — present only while the strip is in the panel. */
    private final Map<HBox, StripBinding> stripBindings = new LinkedHashMap<>();
    /** Set by {@link #dispose()}: a strip re-added afterwards must not re-bind. */
    private boolean disposed;
    private ArrangementCanvas arrangementCanvas;
    // Story 137: when set, armed audio tracks grow a miniature clip
    // indicator in their arrangement-view header that mirrors the mixer's
    // input-meter clip LED.
    private InputLevelMonitorRegistry inputLevelMonitorRegistry;
    /**
     * Optional template controller used by the right-click "Save as
     * Template…" menu item. {@code null} when the controller has not been
     * wired (for example in unit tests that do not exercise the templates
     * UI).
     */
    private TrackTemplateController trackTemplateController;
    /**
     * Story 035 — Track Freeze and Unfreeze for CPU Management. When
     * set, the per-track right-click menu grows "Freeze track" /
     * "Unfreeze track" entries and the ❄ snowflake glyph is shown
     * on frozen tracks. When {@code null}, both the menu items and
     * the indicator are suppressed.
     */
    private TrackFreezeController trackFreezeController;
    /**
     * Per-track ❄ snowflake glyph mounted on each track strip. The
     * label is always present in the strip but its visibility is
     * driven from {@link Track#isFrozen()} <b>and</b> from
     * {@code trackFreezeController != null} — the indicator is hidden
     * whenever the controller is not wired (e.g. in tests).
     *
     * <p>Uses a {@link java.util.WeakHashMap} so entries are
     * automatically collected when a track strip is removed and the
     * {@link Track} instance is no longer strongly referenced
     * elsewhere, preventing memory leaks on long sessions with
     * frequent add/remove-track operations.</p>
     */
    private final java.util.Map<Track, Label> freezeIndicatorByTrack = new java.util.WeakHashMap<>();
    /**
     * Story 329 (decision D19) — whether an "Export as WAV" of these tracks
     * may render now: {@code MainController} wires the open project's
     * {@link RenderReadinessGuard}, which refuses while clip audio is still
     * loading and asks before rendering clips that would be silent.
     * Consulted before the export asks for a file; the pure-unit default
     * never refuses. FX thread.
     */
    private Predicate<List<Track>> renderGuard = _ -> true;
    /**
     * Whether the project may be edited now — the window's edit gate,
     * {@code MainController.projectActionsAllowed()}. Read on the FX thread by
     * every lane handler that edits what the project file stores or starts a
     * project action of its own (phase, remove, fold, rename, the input pick,
     * the context menu's edits and exports), whatever raised it — a click, a
     * key, a focus change or an assistive technology's action. A refused
     * handler changes nothing and the lane shows the model (PR #989 review
     * 5711460812). The pointer-only handlers, such as the drag-and-drop
     * reorder, do not read it: the window's fence consumes their input events
     * while a close waits, and the disabled root blocks them while a project
     * is installed. The mute, solo, arm, volume and pan controls meet the same
     * gate in the wiring's command sink.
     */
    private final BooleanSupplier projectActionsAllowed;

    TrackStripController(DawProject project,
                         UndoManager undoManager,
                         AudioEngine audioEngine,
                         MixerView mixerView,
                         NotificationBar notificationBar,
                         Label statusBarLabel,
                         VBox trackListPanel,
                         BorderPane rootPane,
                         ClipboardManager clipboardManager,
                         SelectionModel selectionModel,
                         Runnable syncMenuState,
                         Runnable undoLastAction,
                         Runnable zoomIn,
                         Runnable zoomOut,
                         Runnable toggleSnap,
                         Runnable skipToStart,
                         Runnable markDirty,
                         BooleanSupplier snapEnabled,
                         Supplier<ZoomLevel> currentZoomLevel,
                         Supplier<EditorView> editorView,
                         Supplier<TrackControlWiring> trackControlWiring,
                         SessionInputSelection sessionInputSelection,
                         BooleanSupplier projectActionsAllowed) {
        this.project = Objects.requireNonNull(project, "project must not be null");
        this.undoManager = Objects.requireNonNull(undoManager, "undoManager must not be null");
        this.audioEngine = Objects.requireNonNull(audioEngine, "audioEngine must not be null");
        this.mixerView = Objects.requireNonNull(mixerView, "mixerView must not be null");
        this.notificationBar = Objects.requireNonNull(notificationBar, "notificationBar must not be null");
        this.statusBarLabel = Objects.requireNonNull(statusBarLabel, "statusBarLabel must not be null");
        this.trackListPanel = Objects.requireNonNull(trackListPanel, "trackListPanel must not be null");
        this.rootPane = Objects.requireNonNull(rootPane, "rootPane must not be null");
        this.clipboardManager = Objects.requireNonNull(clipboardManager, "clipboardManager must not be null");
        this.selectionModel = Objects.requireNonNull(selectionModel, "selectionModel must not be null");
        this.syncMenuState = Objects.requireNonNull(syncMenuState, "syncMenuState must not be null");
        this.undoLastAction = Objects.requireNonNull(undoLastAction, "undoLastAction must not be null");
        this.zoomIn = Objects.requireNonNull(zoomIn, "zoomIn must not be null");
        this.zoomOut = Objects.requireNonNull(zoomOut, "zoomOut must not be null");
        this.toggleSnap = Objects.requireNonNull(toggleSnap, "toggleSnap must not be null");
        this.skipToStart = Objects.requireNonNull(skipToStart, "skipToStart must not be null");
        this.markDirty = Objects.requireNonNull(markDirty, "markDirty must not be null");
        this.snapEnabled = Objects.requireNonNull(snapEnabled, "snapEnabled must not be null");
        this.currentZoomLevel = Objects.requireNonNull(currentZoomLevel, "currentZoomLevel must not be null");
        this.editorView = Objects.requireNonNull(editorView, "editorView must not be null");
        this.trackControlWiring = Objects.requireNonNull(trackControlWiring, "trackControlWiring must not be null");
        this.sessionInputSelection = Objects.requireNonNull(
                sessionInputSelection, "sessionInputSelection must not be null");
        this.projectActionsAllowed = Objects.requireNonNull(
                projectActionsAllowed, "projectActionsAllowed must not be null");
    }

    /**
     * Sets the arrangement canvas reference for automation lane toggles.
     * Called after the canvas is created.
     */
    void setArrangementCanvas(ArrangementCanvas canvas) {
        this.arrangementCanvas = canvas;
    }

    /**
     * Story 137: binds the registry used to drive the miniature clip
     * indicator on each armed track's arrangement-view header. When
     * {@code null}, no indicator is shown.
     */
    void setInputLevelMonitorRegistry(InputLevelMonitorRegistry registry) {
        this.inputLevelMonitorRegistry = registry;
        // Strips bound before the registry arrived (the startup order) show
        // their indicator now rather than on the next arm toggle.
        for (StripBinding binding : stripBindings.values()) {
            refreshClipIndicatorSlot(binding.clipIndicatorSlot(), binding.track(),
                    binding.trackVm().isArmed());
        }
    }

    /**
     * Wires the templates controller used by the right-click
     * "Save as Template…" action. Pass {@code null} to disable the menu
     * item (it will hide itself).
     *
     * @param controller the controller, or {@code null} to disable
     */
    void setTrackTemplateController(TrackTemplateController controller) {
        this.trackTemplateController = controller;
    }

    /**
     * Story 035 — wire the freeze controller used by both the
     * right-click "Freeze track" / "Unfreeze track" menu items and the
     * snowflake-tooltip cache-state lookup. Pass {@code null} to hide
     * the entries and indicators.
     */
    void setTrackFreezeController(TrackFreezeController controller) {
        this.trackFreezeController = controller;
        refreshAllFreezeIndicators();
    }

    /**
     * Story 329 (decision D19) — sets the check "Export as WAV" consults
     * before it renders: the open project's {@link RenderReadinessGuard}.
     *
     * @param renderGuard whether a render of the given tracks may proceed
     */
    void setRenderGuard(Predicate<List<Track>> renderGuard) {
        this.renderGuard = Objects.requireNonNull(renderGuard, "renderGuard must not be null");
    }

    /**
     * Updates the ❄ snowflake glyph on the given track's strip after
     * its frozen state has changed. The indicator is only visible when
     * the track is frozen <b>and</b> the freeze controller is wired.
     * Safe to call when no strip exists for the track.
     */
    void refreshFreezeIndicator(Track track) {
        Label indicator = freezeIndicatorByTrack.get(track);
        if (indicator == null) return;
        boolean show = track.isFrozen() && trackFreezeController != null;
        indicator.setVisible(show);
        indicator.setManaged(show);
        if (show) {
            String tip = trackFreezeController.tooltipFor(track);
            if (!tip.isEmpty()) {
                Tooltip.install(indicator, new Tooltip(tip));
            }
        }
    }

    /** Refreshes every track's snowflake indicator (post-batch-freeze). */
    void refreshAllFreezeIndicators() {
        for (Track t : freezeIndicatorByTrack.keySet()) {
            refreshFreezeIndicator(t);
        }
    }

    HBox addTrackToUI(Track track) {
        return addTrackToUI(track, -1);
    }

    /**
     * Builds a track strip for the given track and inserts it into the
     * track-list panel at the specified UI index.  If {@code uiIndex} is
     * negative or greater than or equal to the panel's current child count,
     * the strip is appended to the end.
     */
    HBox addTrackToUI(Track track, int uiIndex) {
        HBox trackItem = new HBox(8);
        // At minimum track height, controls taller than the row must not
        // intercept the pointer in the neighbouring strip.
        javafx.scene.shape.Rectangle rowClip = new javafx.scene.shape.Rectangle();
        rowClip.widthProperty().bind(trackItem.widthProperty());
        rowClip.heightProperty().bind(trackItem.heightProperty());
        trackItem.setClip(rowClip);
        trackItem.getStyleClass().add("track-item");
        trackItem.setUserData(track);
        trackItem.setPadding(new Insets(6, 8, 6, 8));
        trackItem.setAlignment(Pos.CENTER_LEFT);

        // Track type icon — pulls from Media, Instruments, DAW, and Volume categories
        Node typeIcon = switch (track.getType()) {
            case AUDIO        -> IconNode.of(DawIcon.MICROPHONE, TRACK_TYPE_ICON_SIZE);
            case MIDI         -> IconNode.of(DawIcon.PIANO, TRACK_TYPE_ICON_SIZE);
            case AUX          -> IconNode.of(DawIcon.MIXER, TRACK_TYPE_ICON_SIZE);
            case MASTER       -> IconNode.of(DawIcon.SPEAKER, TRACK_TYPE_ICON_SIZE);
            case FOLDER       -> IconNode.of(DawIcon.FOLDER, TRACK_TYPE_ICON_SIZE);
            case BED_CHANNEL  -> IconNode.of(DawIcon.SURROUND, TRACK_TYPE_ICON_SIZE);
            case AUDIO_OBJECT -> IconNode.of(DawIcon.PAN, TRACK_TYPE_ICON_SIZE);
            case REFERENCE    -> IconNode.of(DawIcon.HEADPHONES, TRACK_TYPE_ICON_SIZE);
        };

        Label nameLabel = new Label(track.getName());
        nameLabel.getStyleClass().add("track-name");

        // Double-click to rename the track
        nameLabel.setOnMouseClicked(event -> {
            if (event.getClickCount() == 2) {
                startTrackRename(track, nameLabel, trackItem);
            }
        });
        nameLabel.setTooltip(new Tooltip("Double-click to rename"));

        // ── ❄ Snowflake "frozen" status indicator (Story 035) ──────────────
        // Mounted on every track strip but only visible when the track
        // is frozen. The tooltip distinguishes story-206 cache-hit
        // freezes ("Loaded from cache") from fresh renders ("Rendered
        // fresh, cached at <ISO timestamp>").
        Label freezeIndicator = new Label("\u2744");
        // Colour/size come from the .track-freeze-indicator rule in styles.css
        // (tokens, no inline hex; story 322).
        freezeIndicator.getStyleClass().add("track-freeze-indicator");
        boolean showFrozen = track.isFrozen() && trackFreezeController != null;
        freezeIndicator.setVisible(showFrozen);
        freezeIndicator.setManaged(showFrozen);
        if (showFrozen) {
            String tip = trackFreezeController.tooltipFor(track);
            if (tip != null && !tip.isEmpty()) {
                Tooltip.install(freezeIndicator, new Tooltip(tip));
            }
        }
        freezeIndicatorByTrack.put(track, freezeIndicator);

        // ── I/O routing indicator (Connectivity category) ───────────────────
        DawIcon ioIcon = switch (track.getType()) {
            case AUDIO        -> DawIcon.XLR;
            case MIDI         -> DawIcon.MIDI_CABLE;
            case AUX, MASTER  -> DawIcon.LINK;
            case FOLDER       -> DawIcon.FOLDER;
            case BED_CHANNEL  -> DawIcon.SPDIF;
            case AUDIO_OBJECT -> DawIcon.HDMI;
            case REFERENCE    -> DawIcon.LINK;
        };
        Label ioLabel = new Label();
        ioLabel.setGraphic(IconNode.of(ioIcon, 10));
        ioLabel.setTooltip(new Tooltip("I/O: " + ioIcon.name().replace('_', ' ')
                + " — Double-click to change input"));
        ioLabel.getStyleClass().add("status-bar-label");

        // Double-click to re-open input port selection dialog
        if (track.getType() == TrackType.AUDIO) {
            ioLabel.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2) {
                    pickTrackInput(track, ioLabel);
                }
            });
        } else if (track.getType() == TrackType.MIDI) {
            ioLabel.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2) {
                    MidiInputPortSelectionDialog dialog = new MidiInputPortSelectionDialog(null);
                    dialog.showAndWait().ifPresent(midiInfo -> {
                        if (!projectActionsAllowed.getAsBoolean()) {
                            return;
                        }
                        ioLabel.setTooltip(new Tooltip("MIDI Input: " + midiInfo.getName()));
                        statusBarLabel.setText("MIDI input changed: " + track.getName()
                                + " ← " + midiInfo.getName());
                        statusBarLabel.setGraphic(IconNode.of(DawIcon.MIDI, 12));
                        markDirty.run();
                    });
                }
            });
        }

        // ── Volume slider with icon decorations (Volume category) ───────────
        // Story 322: the slider is a ChannelVM subscriber — its value is seeded
        // and refreshed by the binder (bindStrip) and a drag raises
        // SetChannelVolumeCommand through the shared sink. No model write here.
        Slider volumeSlider = new Slider(0.0, 1.0, 1.0);
        volumeSlider.getStyleClass().add("track-volume-slider");
        volumeSlider.setPrefWidth(80);
        volumeSlider.setTooltip(new Tooltip("Volume"));
        HBox volRow = new HBox(4,
                IconNode.of(DawIcon.VOLUME_DOWN, TRACK_CONTROL_ICON_SIZE),
                volumeSlider,
                IconNode.of(DawIcon.VOLUME_UP, TRACK_CONTROL_ICON_SIZE));
        volRow.setAlignment(Pos.CENTER_LEFT);

        // ── Pan slider with audio-balance icon (Volume category) ────────────
        Slider panSlider = new Slider(-1.0, 1.0, 0.0);
        panSlider.getStyleClass().add("track-volume-slider");
        panSlider.setPrefWidth(60);
        panSlider.setTooltip(new Tooltip("Pan (L/R)"));
        HBox panRow = new HBox(4,
                IconNode.of(DawIcon.AUDIO_BALANCE, TRACK_CONTROL_ICON_SIZE),
                panSlider);
        panRow.setAlignment(Pos.CENTER_LEFT);

        // ── Insert chain indicators (story 322, §5.6 "Strip insert indicator") ──
        // Rendered from the channel's REAL insert list (ChannelVM.inserts) by
        // bindStrip, for every track type; until bound it shows the empty
        // placeholder. The hard-coded Gain/Gate/Comp/HPF/Limiter fiction and
        // the MIDI instrument-hint icons are gone.
        HBox insertChain = new HBox(2);
        insertChain.getStyleClass().add("track-insert-chain");
        insertChain.setAlignment(Pos.CENTER_LEFT);
        renderInsertIndicators(insertChain, List.of());

        // ── Output assignment indicator (Recording category) ────────────────
        Label outputLabel = new Label();
        outputLabel.setGraphic(IconNode.of(DawIcon.OUTPUT, 10));
        outputLabel.setTooltip(new Tooltip("Output: Master"));
        outputLabel.getStyleClass().add("status-bar-label");

        // ── Mute / Solo buttons (Recording category) ─────────────────────────
        // Story 322: no handler and no inline style here — bindStrip installs
        // the binder, whose :active pseudo-class follows TrackVM.muted/soloed
        // (seeded at bind, so a rebuilt strip over a muted track renders muted
        // without a click) and whose click raises ToggleMute/SoloCommand. The
        // .track-mute-button:active / .track-solo-button:active rules in
        // styles.css render the state from tokens.
        Button muteBtn = new Button();
        muteBtn.setGraphic(IconNode.of(DawIcon.MUTE, TRACK_CONTROL_ICON_SIZE));
        muteBtn.getStyleClass().add("track-mute-button");
        muteBtn.setTooltip(new Tooltip("Mute"));

        Button soloBtn = new Button();
        soloBtn.setGraphic(IconNode.of(DawIcon.SOLO, TRACK_CONTROL_ICON_SIZE));
        soloBtn.getStyleClass().add("track-solo-button");
        soloBtn.setTooltip(new Tooltip("Solo"));

        // ── Miniature input-clip indicator (story 137) ──────────────────
        // Slot in the track item that holds the clip indicator when the
        // track is armed. Wrapped in a container so we can swap the
        // indicator in/out on arm without touching the rest of the strip.
        // Populated by bindStrip from TrackVM.armed (story 322).
        HBox clipIndicatorSlot = new HBox();
        clipIndicatorSlot.setAlignment(Pos.CENTER);
        clipIndicatorSlot.setPrefWidth(12);
        clipIndicatorSlot.setMaxWidth(12);

        // ── Arm button (Recording category) — bound like mute/solo ──────────
        Button armBtn = new Button();
        armBtn.setGraphic(IconNode.of(DawIcon.ARM_TRACK, TRACK_CONTROL_ICON_SIZE));
        armBtn.getStyleClass().add("track-arm-button");
        armBtn.setTooltip(new Tooltip("Arm for Recording"));

        // ── Phase invert toggle (Recording category) ────────────────────────
        // A direct Track write, outside the §5.6 intent path: MixerChannel has
        // its own phaseInverted flag (captured by MixerSnapshot and read by
        // RenderInPlaceService), but neither Mixer nor RenderPipeline reads
        // either flag on the live path and ChannelVM has no phase slice, so
        // this button is not an audible control and its Track/MixerChannel
        // dual-write is a flagged follow-up (story 322 "Known limitations").
        // Its highlight is the token-based :active rule, seeded from the
        // model at build (no inline hex — story 322).
        Button phaseBtn = new Button();
        phaseBtn.setGraphic(IconNode.of(DawIcon.PHASE, TRACK_CONTROL_ICON_SIZE));
        phaseBtn.getStyleClass().addAll("track-mute-button", "track-phase-button");
        phaseBtn.setTooltip(new Tooltip("Phase Invert (Ø)"));
        phaseBtn.pseudoClassStateChanged(ACTIVE, track.isPhaseInverted());
        phaseBtn.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            track.setPhaseInverted(!track.isPhaseInverted());
            phaseBtn.pseudoClassStateChanged(ACTIVE, track.isPhaseInverted());
            statusBarLabel.setText(track.isPhaseInverted()
                    ? "Phase inverted: " + track.getName()
                    : "Phase normal: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.PHASE, 12));
        });

        // ── Remove button (undoable) ────────────────────────────────────────
        Button removeBtn = new Button();
        removeBtn.setGraphic(IconNode.of(DawIcon.DELETE, TRACK_CONTROL_ICON_SIZE));
        removeBtn.getStyleClass().add("track-remove-button");
        removeBtn.setTooltip(new Tooltip("Remove Track"));
        removeBtn.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            int removeUiIndex = trackListPanel.getChildren().indexOf(trackItem);
            int projectIndex = project.getTracks().indexOf(track);
            undoManager.execute(new UndoableAction() {
                @Override public String description() { return "Remove Track: " + track.getName(); }
                @Override public void execute() {
                    project.removeTrack(track);
                    EventBusPublisher.publish(new MixerEvent.ChannelRemoved(
                            channelIdFor(track), Instant.now()));
                    trackListPanel.getChildren().remove(trackItem);
                    // story 293: arrangementPlaceholder binds ProjectVM.tracks
                    mixerView.refresh();
                }
                @Override public void undo() {
                    project.addTrack(track);
                    // Restore original position in the project track list
                    int currentIndex = project.getTracks().size() - 1;
                    if (projectIndex >= 0 && projectIndex < project.getTracks().size()
                            && currentIndex != projectIndex) {
                        project.moveTrack(currentIndex, projectIndex);
                    }
                    EventBusPublisher.publish(new MixerEvent.ChannelAdded(
                            channelIdFor(track), Instant.now()));
                    if (removeUiIndex >= 0 && removeUiIndex < trackListPanel.getChildren().size()) {
                        trackListPanel.getChildren().add(removeUiIndex, trackItem);
                    } else {
                        trackListPanel.getChildren().add(trackItem);
                    }
                    // story 293: arrangementPlaceholder binds ProjectVM.tracks
                    mixerView.refresh();
                }
            });
            syncMenuState.run();
            markDirty.run();
            statusBarLabel.setText("Removed track: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.CUT, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Removed track: " + track.getName(), undoLastAction);
            LOG.fine(() -> "Removed track: " + track.getName());
        });

        // ── Automation lane toggle (DAW category) ───────────────────────────
        Button autoBtn = new Button();
        autoBtn.setGraphic(IconNode.of(DawIcon.AUTOMATION, TRACK_CONTROL_ICON_SIZE));
        autoBtn.getStyleClass().addAll("track-mute-button", "track-automation-button");
        autoBtn.setTooltip(new Tooltip("Toggle Automation Lane"));
        autoBtn.pseudoClassStateChanged(ACTIVE,
                arrangementCanvas != null && arrangementCanvas.isAutomationLaneVisible(track));
        autoBtn.setOnAction(_ -> {
            if (arrangementCanvas != null) {
                arrangementCanvas.toggleAutomationLane(track);
                // Token-based :active rule in styles.css (no inline hex — story 322).
                autoBtn.pseudoClassStateChanged(ACTIVE, arrangementCanvas.isAutomationLaneVisible(track));
                statusBarLabel.setText(arrangementCanvas.isAutomationLaneVisible(track)
                        ? "Automation: " + track.getName()
                        : "Hide automation: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.AUTOMATION, 12));
            }
        });

        // ── Automation fold disclosure triangle (Issue 568) ─────────────────
        // Pro-Tools-style triangle next to the automation toggle: ▼ when
        // expanded, ▶ when folded. Clicking flips the {@code automationFolded}
        // flag for this track only; the envelope collapses to a 3 px summary
        // strip without touching the underlying automation data. The icon
        // is also refreshed on any external fold-state change (keyboard
        // shortcuts, Tracks menu, "Fold all automation") so it never goes
        // stale.
        Button foldBtn = new Button();
        foldBtn.getStyleClass().add("track-mute-button");
        foldBtn.setTooltip(new Tooltip("Fold Automation Lane"));
        Runnable refreshFoldGlyph = () ->
                foldBtn.setText(track.getFoldState().automationFolded() ? "\u25B6" : "\u25BC");
        refreshFoldGlyph.run();
        foldBtn.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return; // the fold state is saved (automation-folded)
            }
            if (arrangementCanvas != null) {
                arrangementCanvas.toggleAutomationFold(track);
                markDirty.run();
                // No need to update the glyph here — the canvas's fold
                // listener fires `refreshFoldGlyph` for us, which keeps a
                // single source of truth for the icon.
            }
        });
        if (arrangementCanvas != null) {
            // Use parentProperty: when the trackItem is removed from the
            // VBox (e.g. track deletion or undo of track creation), the
            // parent transitions to null — that's our cue to release the
            // listener so it doesn't pin the captured `foldBtn` (and the
            // rest of this strip) in memory and inflate work on every
            // future fold change.
            Runnable unsubscribe = arrangementCanvas.addFoldChangeListener(refreshFoldGlyph);
            trackItem.parentProperty().addListener((obs, oldParent, newParent) -> {
                if (newParent == null) {
                    unsubscribe.run();
                }
            });
        }

        // ── Automation parameter selector ───────────────────────────────────
        ComboBox<AutomationParameter> paramSelector = new ComboBox<>();
        paramSelector.getItems().addAll(AutomationParameter.values());
        paramSelector.setValue(AutomationParameter.VOLUME);
        paramSelector.setTooltip(new Tooltip("Automation Parameter"));
        paramSelector.setPrefWidth(90);
        paramSelector.getStyleClass().add("status-bar-label");
        paramSelector.setOnAction(_ -> {
            if (arrangementCanvas != null && arrangementCanvas.isAutomationLaneVisible(track)) {
                arrangementCanvas.setAutomationParameter(track, paramSelector.getValue());
            }
        });

        // Spacer pushes controls to the right
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        // ── Drag-and-drop reordering ────────────────────────────────────────
        attachDragHandlers(track, trackItem, typeIcon, nameLabel);

        // ── Right-click context menu with editing actions (Editing category) ─
        ContextMenu contextMenu = buildTrackContextMenu(track, nameLabel, trackItem);
        trackItem.setOnContextMenuRequested(e ->
                contextMenu.show(trackItem, e.getScreenX(), e.getScreenY()));

        trackItem.getChildren().addAll(
                typeIcon, ioLabel, nameLabel, freezeIndicator, insertChain, volRow, panRow,
                autoBtn, foldBtn, paramSelector, spacer, clipIndicatorSlot,
                outputLabel, phaseBtn, muteBtn, soloBtn, armBtn, removeBtn);

        // ── Story 322: the VM binding follows the strip's presence in the panel ──
        // The handles live on the node so a strip re-added by an undo (after
        // the registry recreated the track's VMs) re-binds against the fresh
        // VMs; leaving the panel (remove / undo-remove / reorder / project
        // rebuild) disposes the binding. Registered BEFORE the add below so
        // that add is the first bind.
        trackItem.getProperties().put(STRIP_CONTROLS_KEY, new StripControls(
                nameLabel, volumeSlider, panSlider, muteBtn, soloBtn, armBtn, insertChain, clipIndicatorSlot,
                ioLabel));
        trackItem.parentProperty().addListener((_, _, parent) -> {
            if (parent == null) {
                unbindStrip(trackItem);
            } else {
                bindStrip(track, trackItem);
            }
        });
        if (uiIndex >= 0 && uiIndex < trackListPanel.getChildren().size()) {
            trackListPanel.getChildren().add(uiIndex, trackItem);
        } else {
            trackListPanel.getChildren().add(trackItem);
        }

        // Slide-fade entry animation — transitional motion, gated by
        // global Reduce Motion (story 279). With Reduce Motion on the
        // strip simply appears at its final position/opacity.
        if (MotionManager.getDefault().isAnimationAllowed()) {
            trackItem.setTranslateX(-24);
            trackItem.setOpacity(0.0);
            TranslateTransition slide = new TranslateTransition(Duration.millis(200), trackItem);
            slide.setToX(0.0);
            slide.setInterpolator(Interpolator.EASE_OUT);
            FadeTransition fade = new FadeTransition(Duration.millis(200), trackItem);
            fade.setToValue(1.0);
            new ParallelTransition(slide, fade).play();
        }

        return trackItem;
    }

    /**
     * Story 137: populates or clears the miniature clip-indicator slot to
     * match the track's current armed state. Also stops the timer on any
     * previously-installed indicator so we don't leak
     * {@link javafx.animation.AnimationTimer} subscriptions when a track
     * is disarmed.
     */
    private void refreshClipIndicatorSlot(HBox slot, Track track, boolean armed) {
        clearClipIndicatorSlot(slot);
        if (armed && inputLevelMonitorRegistry != null) {
            InputLevelMonitor monitor = inputLevelMonitorRegistry.getOrCreate(track);
            MiniClipIndicator indicator = new MiniClipIndicator(monitor, inputLevelMonitorRegistry);
            slot.getChildren().add(indicator);
        }
    }

    /** Drops the slot's indicator (if any), stopping its redraw timer first. */
    private static void clearClipIndicatorSlot(HBox slot) {
        for (Node child : new ArrayList<>(slot.getChildren())) {
            if (child instanceof MiniClipIndicator mci) {
                mci.stop();
            }
        }
        slot.getChildren().clear();
    }

    // ── Story 322: VM binding of one strip ─────────────────────────────────

    /**
     * Binds {@code trackItem}'s controls to the track's VMs through the
     * current {@link TrackControlWiring} generation (idempotent — any earlier
     * binding of the strip is disposed first).
     *
     * <p>The registry normally already holds the track's VM (a
     * {@code DawProject.ChangeKind.TRACKS} signal on the FX thread reconciles
     * inline). If it does not yet — the signal was queued from another thread
     * — {@link TrackChannelRegistry#reconcile()} is run first. A track that
     * still has no VM after that (a non-UUID fixture id), or a context with
     * no wiring at all, leaves the five controls <em>disabled</em>: they are
     * never bound to the model directly (§2.10).</p>
     */
    private void bindStrip(Track track, HBox trackItem) {
        unbindStrip(trackItem);
        if (disposed) {
            return;
        }
        StripControls controls = controlsOf(trackItem);
        if (controls == null) {
            return;
        }
        TrackControlWiring wiring = trackControlWiring.get();
        TrackVM trackVm = null;
        if (wiring != null) {
            trackVm = lookupTrackVm(wiring.registry(), track);
        }
        if (trackVm == null) {
            LOG.fine(() -> "No control wiring / track VM for '" + track.getName()
                    + "' — its strip controls stay inert");
            setControlsDisabled(controls, true);
            return;
        }
        setControlsDisabled(controls, false);
        TrackChannelRegistry registry = wiring.registry();
        ChannelVM channelVm = registry.peerChannelVm(trackVm).orElse(null);
        MixerChannel channel = project.getMixerChannelForTrack(track);
        if (channelVm != null && (channel == null || !channel.getId().equals(channelVm.channelId()))) {
            channelVm = null; // the pairing must be the project's, never a guess
        }

        List<Runnable> disposers = new ArrayList<>();
        // Story 322 fix round 1 (S5): the lane's name label is a TrackVM.name
        // subscriber, so a rename from any surface (the mixer strip's inline
        // editor, undo) updates it. Listener + setText, never bind():
        // startTrackRename swaps the label for an editor and writes its text
        // directly (javafx-application-design §15).
        Label nameLabel = controls.nameLabel();
        var trackName = trackVm.nameProperty();
        nameLabel.setText(trackName.get());
        ChangeListener<String> nameMirror = (_, _, now) -> nameLabel.setText(now == null ? "" : now);
        trackName.addListener(nameMirror);
        disposers.add(() -> trackName.removeListener(nameMirror));

        TrackControlBinder binder = new TrackControlBinder(
                track, trackVm, channelVm == null ? null : channel, channelVm, wiring.commandSink());
        disposers.add(binder::dispose);
        binder.bindMute(controls.muteBtn());
        binder.bindSolo(controls.soloBtn());
        binder.bindArm(controls.armBtn());
        if (channelVm != null) {
            binder.bindFader(controls.volumeSlider());
            binder.bindPan(controls.panSlider());
            disposers.add(bindInsertIndicators(controls.insertChain(), channelVm));
        } else {
            // A track with no paired channel has no audible volume/pan.
            controls.volumeSlider().setDisable(true);
            controls.panSlider().setDisable(true);
            renderInsertIndicators(controls.insertChain(), List.of());
        }

        // Status-bar feedback is a VM subscription: it reports the flag from
        // whichever surface flipped it (§5.6 "mirrored surface").
        disposers.add(onFlagChange(trackVm.mutedProperty(), muted -> {
            statusBarLabel.setText((muted ? "Muted: " : "Unmuted: ") + track.getName());
            statusBarLabel.setGraphic(IconNode.of(
                    muted ? DawIcon.VOLUME_MUTE : DawIcon.VOLUME_SLIDER, 12));
        }));
        disposers.add(onFlagChange(trackVm.soloedProperty(), soloed -> {
            statusBarLabel.setText((soloed ? "Solo: " : "Unsolo: ") + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.SOLO, 12));
        }));
        disposers.add(onFlagChange(trackVm.armedProperty(), armed -> {
            statusBarLabel.setText((armed ? "Armed: " : "Disarmed: ") + track.getName());
            statusBarLabel.setGraphic(IconNode.of(
                    armed ? DawIcon.BELL_RING : DawIcon.ARM_TRACK, 12));
            // Story 137: the mini clip indicator follows the arm state (the
            // redraw timer is stopped on disarm — no animation-timer leak).
            refreshClipIndicatorSlot(controls.clipIndicatorSlot(), track, armed);
        }));
        refreshClipIndicatorSlot(controls.clipIndicatorSlot(), track, trackVm.isArmed());

        stripBindings.put(trackItem, new StripBinding(track, trackVm, controls.clipIndicatorSlot(), disposers));
    }

    /** The registry's VM for {@code track}, reconciling once if it is not there yet. */
    private static TrackVM lookupTrackVm(TrackChannelRegistry registry, Track track) {
        UUID trackId;
        try {
            trackId = UUID.fromString(track.getId());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
        TrackVM vm = registry.trackVm(trackId);
        if (vm == null) {
            registry.reconcile();
            vm = registry.trackVm(trackId);
        }
        return vm;
    }

    private static void setControlsDisabled(StripControls controls, boolean disabled) {
        controls.volumeSlider().setDisable(disabled);
        controls.panSlider().setDisable(disabled);
        controls.muteBtn().setDisable(disabled);
        controls.soloBtn().setDisable(disabled);
        controls.armBtn().setDisable(disabled);
    }

    /** Subscribes {@code onChange} to a VM flag (change only, no seed) and returns the disposer. */
    private static Runnable onFlagChange(ReadOnlyBooleanProperty flag, Consumer<Boolean> onChange) {
        ChangeListener<Boolean> listener = (_, _, now) -> onChange.accept(Boolean.TRUE.equals(now));
        flag.addListener(listener);
        return () -> flag.removeListener(listener);
    }

    /**
     * Disposes the binding of {@code trackItem} (no-op when it has none):
     * every listener the binder and this controller installed is removed and
     * the clip indicator's timer stopped.
     */
    private void unbindStrip(HBox trackItem) {
        StripBinding binding = stripBindings.remove(trackItem);
        if (binding == null) {
            return;
        }
        for (Runnable disposer : binding.disposers()) {
            disposer.run();
        }
        clearClipIndicatorSlot(binding.clipIndicatorSlot());
    }

    /**
     * Releases every strip binding of this generation. Called by
     * {@code MainController} before the controller is replaced on a project
     * rebuild; a strip re-added afterwards (a stale undo) is not re-bound.
     * Idempotent.
     */
    void dispose() {
        disposed = true;
        for (HBox trackItem : new ArrayList<>(stripBindings.keySet())) {
            unbindStrip(trackItem);
        }
    }

    /**
     * The control handles of a strip built by {@link #addTrackToUI}, or
     * {@code null} for any other node. Package-visible for tests.
     */
    static StripControls controlsOf(HBox trackItem) {
        return trackItem.getProperties().get(STRIP_CONTROLS_KEY) instanceof StripControls c ? c : null;
    }

    /** Whether {@code trackItem} currently has a live VM binding. Package-visible for tests. */
    boolean isBound(HBox trackItem) {
        return stripBindings.containsKey(trackItem);
    }

    // ── Story 322: insert indicators rendered from the real rack ───────────

    /**
     * Keeps {@code insertChain} rendered from {@link ChannelVM#insertsProperty()}
     * — seeded now and rebuilt on every list change — and returns the disposer.
     */
    private static Runnable bindInsertIndicators(HBox insertChain, ChannelVM channelVm) {
        renderInsertIndicators(insertChain, channelVm.insertsProperty());
        ListChangeListener<InsertSlotModel> listener =
                _ -> renderInsertIndicators(insertChain, channelVm.insertsProperty());
        channelVm.insertsProperty().addListener(listener);
        return () -> channelVm.insertsProperty().removeListener(listener);
    }

    /**
     * Rebuilds the indicator row: one small badge per real insert slot
     * (abbreviated name, tooltip = full name; a bypassed slot carries the
     * {@value #BYPASSED_STYLE_CLASS} style class the stylesheet dims with the
     * text-mute token; an offline slot — kept at its place, passing audio
     * through, because the open could not load it — carries the
     * {@value #OFFLINE_STYLE_CLASS} style class the stylesheet colours with the
     * warn token, and its tooltip says so, whatever its stored bypass: story
     * 334, ruling E22), or the {@value #NO_INSERTS_TEXT} placeholder when the
     * chain is empty. Package-visible for tests.
     */
    static void renderInsertIndicators(HBox insertChain, List<InsertSlotModel> inserts) {
        insertChain.getChildren().clear();
        if (inserts.isEmpty()) {
            Label none = new Label(NO_INSERTS_TEXT);
            none.getStyleClass().add("track-insert-placeholder");
            insertChain.getChildren().add(none);
            return;
        }
        for (InsertSlotModel insert : inserts) {
            Label badge = new Label(abbreviateInsertName(insert.name()));
            badge.getStyleClass().add("track-insert-indicator");
            // Assistive technology reads the insert's name and state, not the three-letter
            // abbreviation (story 334, ruling R-N1).
            badge.setAccessibleText(insert.accessibleText());
            if (insert.offline()) {
                badge.getStyleClass().add(OFFLINE_STYLE_CLASS);
                badge.setTooltip(new Tooltip(OfflineInsertText.badgeTooltip(insert.name())));
            } else if (insert.bypassed()) {
                badge.getStyleClass().add(BYPASSED_STYLE_CLASS);
                badge.setTooltip(new Tooltip(insert.name() + " (bypassed)"));
            } else {
                badge.setTooltip(new Tooltip(insert.name()));
            }
            insertChain.getChildren().add(badge);
        }
    }

    /** Up to three leading characters of the slot name, upper-cased ("Compressor" → "COM"). */
    static String abbreviateInsertName(String name) {
        String trimmed = name.strip();
        if (trimmed.isEmpty()) {
            return "?";
        }
        return trimmed.substring(0, Math.min(3, trimmed.length())).toUpperCase(Locale.ROOT);
    }

    // ── Per-track input device ─────────────────────────────────────────────

    /** Replaces the modal input-port dialog with a scripted answer (tests only; FX thread). */
    void setInputPortChooserForTest(InputPortSelectionDialog.Chooser chooser) {
        inputPortChooser = Objects.requireNonNull(chooser, "chooser must not be null");
    }

    /**
     * The I/O label's double-click (FX thread): enumerates the devices of the
     * engine's one SDK backend seam (story 316: the open stream's backend,
     * else the provision's requested rung), asks {@link #inputPortChooser} for
     * a pick and applies it as the track's own input. The enumeration is a
     * driver walk — on ASIO it waits on the driver control thread — so it runs
     * only on this deliberate gesture, never from a property listener. One
     * backend reference serves both the listing and the identity stamped on
     * the pick, so the stored {@code DeviceId} names the backend that actually
     * listed the chosen row; an enumeration failure is logged and offers an
     * empty list.
     */
    private void pickTrackInput(Track track, Label ioLabel) {
        AudioDeviceManager.Enumeration enumeration = new AudioDeviceManager(audioEngine).enumerate();
        inputPortChooser.choose(enumeration.devices(),
                        preselectedInputIndex(track, sessionInputSelection, enumeration))
                .ifPresent(device -> {
                    // A pick the edit gate refused leaves the tooltip on
                    // the track's own input (PR #989 review 5711460812).
                    if (!assignTrackInputDevice(track, enumeration, device)) {
                        return;
                    }
                    // qualifiedName(), not name() (story 316 review): the
                    // row the user just picked is labelled with the
                    // host-API-qualified name, so echoing the bare one
                    // here would name a DIFFERENT string than the thing
                    // they clicked whenever two endpoints share a name.
                    ioLabel.setTooltip(new Tooltip("Input: " + device.qualifiedName()));
                });
    }

    /**
     * The row the input-port dialog preselects for {@code track}: the track's
     * own input identity, resolved on the listing backend; for a pre-identity
     * project's track with no identity, the row at its legacy index hint,
     * offered only as a suggestion to confirm (the track records from the
     * session input until the user confirms a pick, which stores an identity
     * and clears the hint); otherwise the session input.
     */
    static int preselectedInputIndex(Track track, SessionInputSelection session,
                                     AudioDeviceManager.Enumeration enumeration) {
        return SessionInputSelection.resolve(track, enumeration)
                .map(AudioDeviceInfo::index)
                .orElseGet(() -> session.selectedIndexIn(enumeration.devices()));
    }

    /**
     * Applies a per-track input-device pick (FX thread). Only the track's own
     * stable identity changes; the session input is never written, so the pick
     * starts no engine reconfiguration that could race the arm guard. Capture
     * resolves the device through the routing union of the armed tracks
     * (story 326): it adds a second input device only when the backend can
     * capture several devices AND reports that device shares the union's first
     * source's hardware clock; otherwise the arm is refused naming the track
     * and the device. The synchronous {@link Track.ChangeKind#INPUT_ROUTING}
     * notification lets the arm guard re-validate an armed track against the
     * provision installed now. Read after the input-port dialog returns, the
     * window's edit gate refuses a pick while it says no: nothing changes and
     * nothing is reported (PR #989 review 5711460812).
     *
     * @return whether the pick was applied
     */
    private boolean assignTrackInputDevice(Track track, AudioDeviceManager.Enumeration enumeration,
                                           AudioDeviceInfo device) {
        if (!projectActionsAllowed.getAsBoolean()) {
            return false;
        }
        track.setInputDevice(Optional.of(enumeration.identityOf(device)));
        statusBarLabel.setText("Input changed: " + track.getName() + " ← " + device.qualifiedName());
        statusBarLabel.setGraphic(IconNode.of(DawIcon.INPUT, 12));
        markDirty.run();
        return true;
    }

    /**
     * Builds a right-click context menu for a track strip, providing editing
     * operations from the <em>Editing</em>, <em>Navigation</em>, <em>Social</em>,
     * <em>General</em>, and <em>File Types</em> icon categories.
     */
    ContextMenu buildTrackContextMenu(Track track, Label nameLabel, HBox trackItem) {
        ContextMenu menu = new ContextMenu();

        // ── Editing operations ──────────────────────────────────────────────
        MenuItem copyItem = new MenuItem("Copy Track");
        copyItem.setGraphic(IconNode.of(DawIcon.COPY, 14));
        copyItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            undoManager.execute(new UndoableAction() {
                private Track copy;
                private HBox copyTrackItem;
                @Override public String description() { return "Copy Track: " + track.getName(); }
                @Override public void execute() {
                    copy = project.duplicateTrack(track);
                    EventBusPublisher.publish(new MixerEvent.ChannelAdded(
                            channelIdFor(copy), Instant.now()));
                    // duplicateTrack inserts at index+1 in the model; place UI strip to match
                    int modelIndex = project.getTracks().indexOf(copy);
                    copyTrackItem = addTrackToUI(copy, modelIndex);
                    // story 293: arrangementPlaceholder binds ProjectVM.tracks
                    mixerView.refresh();
                }
                @Override public void undo() {
                    project.removeTrack(copy);
                    EventBusPublisher.publish(new MixerEvent.ChannelRemoved(
                            channelIdFor(copy), Instant.now()));
                    trackListPanel.getChildren().remove(copyTrackItem);
                    // story 293: arrangementPlaceholder binds ProjectVM.tracks
                    mixerView.refresh();
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Copied: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.COPY, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Copied: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        MenuItem pasteItem = new MenuItem("Paste Over");
        pasteItem.setGraphic(IconNode.of(DawIcon.PASTE, 14));
        boolean clipboardEmpty = !clipboardManager.hasContent();
        pasteItem.setDisable(clipboardEmpty);
        if (clipboardEmpty) {
            pasteItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(pasteItem.getGraphic(), new Tooltip("Nothing copied to clipboard"));
        }
        pasteItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            List<ClipboardEntry> entriesSnapshot = new ArrayList<>(clipboardManager.getEntries());
            if (entriesSnapshot.isEmpty()) {
                statusBarLabel.setText("Nothing to paste");
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            List<AudioClip> clipsToPaste = entriesSnapshot.stream()
                    .map(ClipboardEntry::clip).toList();
            double playhead = project.getTransport().getPositionInBeats();
            undoManager.execute(new UndoableAction() {
                private ClipEditOperations.Result result;
                @Override public String description() { return "Paste Over: " + track.getName(); }
                @Override public void execute() {
                    if (result == null || !result.redo(track)) {
                        result = ClipEditOperations.pasteOver(track, clipsToPaste, playhead);
                    }
                }
                @Override public void undo() {
                    result.undo(track);
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Pasted over: " + track.getName() + " at beat " + String.format("%.1f", playhead));
            statusBarLabel.setGraphic(IconNode.of(DawIcon.PASTE, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Pasted over: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        MenuItem splitItem = new MenuItem("Split at Playhead");
        splitItem.setGraphic(IconNode.of(DawIcon.SPLIT, 14));
        boolean noClipsForSplit = track.getClips().isEmpty();
        if (noClipsForSplit) {
            splitItem.setDisable(true);
            splitItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(splitItem.getGraphic(), new Tooltip("No audio clip on track"));
        }
        splitItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            double playhead = project.getTransport().getPositionInBeats();
            Optional<UndoableAction> split = splitAtPlayheadAction(track, playhead);
            if (split.isEmpty()) {
                statusBarLabel.setText("No clips at playhead to split on: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            undoManager.execute(split.get());
            syncMenuState.run();
            statusBarLabel.setText("Split: " + track.getName() + " at beat " + String.format("%.1f", playhead));
            statusBarLabel.setGraphic(IconNode.of(DawIcon.SPLIT, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Split: " + track.getName() + " at beat " + String.format("%.1f", playhead),
                    undoLastAction);
            markDirty.run();
        });

        MenuItem trimItem = new MenuItem("Trim to Selection");
        trimItem.setGraphic(IconNode.of(DawIcon.TRIM, 14));
        boolean noSelectionForTrim = !selectionModel.hasSelection();
        trimItem.setDisable(noSelectionForTrim);
        if (noSelectionForTrim) {
            trimItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(trimItem.getGraphic(), new Tooltip("No active time selection"));
        }
        trimItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            double selStart = selectionModel.getStartBeat();
            double selEnd = selectionModel.getEndBeat();
            // Pre-check: are there any clips that overlap the selection?
            boolean hasOverlapping = false;
            for (AudioClip clip : track.getClips()) {
                if (clip.getStartBeat() < selEnd && clip.getEndBeat() > selStart) {
                    hasOverlapping = true;
                    break;
                }
            }
            if (!hasOverlapping) {
                statusBarLabel.setText("No clips overlap the selection on: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            undoManager.execute(new UndoableAction() {
                private ClipEditOperations.TrimResult result;
                @Override public String description() { return "Trim to Selection: " + track.getName(); }
                @Override public void execute() {
                    result = ClipEditOperations.trimToSelection(track, selStart, selEnd);
                }
                @Override public void undo() {
                    if (result != null) result.undo();
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Trimmed to selection: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.TRIM, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Trimmed to selection: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        MenuItem cropItem = new MenuItem("Crop");
        cropItem.setGraphic(IconNode.of(DawIcon.CROP, 14));
        boolean noSelectionForCrop = !selectionModel.hasSelection();
        cropItem.setDisable(noSelectionForCrop);
        if (noSelectionForCrop) {
            cropItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(cropItem.getGraphic(), new Tooltip("No active time selection"));
        }
        cropItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            double selStart = selectionModel.getStartBeat();
            double selEnd = selectionModel.getEndBeat();
            if (track.getClips().isEmpty()) {
                statusBarLabel.setText("No clips to crop on: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            undoManager.execute(new UndoableAction() {
                private ClipEditOperations.Result result;
                @Override public String description() { return "Crop: " + track.getName(); }
                @Override public void execute() {
                    if (result == null || !result.redo(track)) {
                        result = ClipEditOperations.crop(track, selStart, selEnd);
                    }
                }
                @Override public void undo() {
                    result.undo(track);
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Cropped: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.CROP, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Cropped: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        MenuItem moveItem = new MenuItem("Move");
        moveItem.setGraphic(IconNode.of(DawIcon.MOVE, 14));
        moveItem.setDisable(true);
        moveItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(moveItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem reverseItem = new MenuItem("Reverse");
        reverseItem.setGraphic(IconNode.of(DawIcon.REVERSE, 14));
        boolean isMidiTrack = track.getType() == TrackType.MIDI;
        boolean noAudioClipsForReverse = isMidiTrack || track.getClips().isEmpty();
        if (noAudioClipsForReverse) {
            reverseItem.setDisable(true);
            reverseItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(reverseItem.getGraphic(), new Tooltip(
                    isMidiTrack ? "Reverse is not available for MIDI tracks" : "No audio clip on track"));
        }
        reverseItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            List<AudioClip> clips = track.getClips();
            if (clips.isEmpty()) {
                statusBarLabel.setText("No clips to reverse on: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            undoManager.execute(new UndoableAction() {
                @Override public String description() { return "Reverse: " + track.getName(); }
                @Override public void execute() {
                    for (AudioClip clip : clips) {
                        clip.setReversed(!clip.isReversed());
                    }
                }
                @Override public void undo() {
                    for (AudioClip clip : clips) {
                        clip.setReversed(!clip.isReversed());
                    }
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Reversed: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.REVERSE, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Reversed: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        MenuItem selectAllItem = new MenuItem("Select All");
        selectAllItem.setGraphic(IconNode.of(DawIcon.SELECT_ALL, 14));
        selectAllItem.setDisable(true);
        selectAllItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(selectAllItem.getGraphic(), new Tooltip("Coming soon"));

        // ── Fade operations (Editing category) ──────────────────────────────
        MenuItem fadeInItem = new MenuItem("Fade In");
        fadeInItem.setGraphic(IconNode.of(DawIcon.FADE_IN, 14));
        boolean noAudioClipsForFadeIn = isMidiTrack || track.getClips().isEmpty();
        if (noAudioClipsForFadeIn) {
            fadeInItem.setDisable(true);
            fadeInItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(fadeInItem.getGraphic(), new Tooltip(
                    isMidiTrack ? "Fade In is not available for MIDI tracks" : "No audio clip on track"));
        }
        fadeInItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            List<AudioClip> clips = track.getClips();
            if (clips.isEmpty()) {
                statusBarLabel.setText("No clips for fade in on: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            undoManager.execute(new UndoableAction() {
                private final double defaultFadeBeats = 2.0;
                private final List<double[]> savedFades = new ArrayList<>();
                {
                    for (AudioClip clip : clips) {
                        savedFades.add(new double[]{clip.getFadeInBeats()});
                    }
                }
                @Override public String description() { return "Fade In: " + track.getName(); }
                @Override public void execute() {
                    for (AudioClip clip : clips) {
                        clip.setFadeInBeats(defaultFadeBeats);
                    }
                }
                @Override public void undo() {
                    for (int i = 0; i < clips.size(); i++) {
                        clips.get(i).setFadeInBeats(savedFades.get(i)[0]);
                    }
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Fade in applied: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.FADE_IN, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Fade in applied: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        MenuItem fadeOutItem = new MenuItem("Fade Out");
        fadeOutItem.setGraphic(IconNode.of(DawIcon.FADE_OUT, 14));
        boolean noAudioClipsForFadeOut = isMidiTrack || track.getClips().isEmpty();
        if (noAudioClipsForFadeOut) {
            fadeOutItem.setDisable(true);
            fadeOutItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(fadeOutItem.getGraphic(), new Tooltip(
                    isMidiTrack ? "Fade Out is not available for MIDI tracks" : "No audio clip on track"));
        }
        fadeOutItem.setOnAction(_ -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            List<AudioClip> clips = track.getClips();
            if (clips.isEmpty()) {
                statusBarLabel.setText("No clips for fade out on: " + track.getName());
                statusBarLabel.setGraphic(IconNode.of(DawIcon.INFO_CIRCLE, 12));
                return;
            }
            undoManager.execute(new UndoableAction() {
                private final double defaultFadeBeats = 2.0;
                private final List<double[]> savedFades = new ArrayList<>();
                {
                    for (AudioClip clip : clips) {
                        savedFades.add(new double[]{clip.getFadeOutBeats()});
                    }
                }
                @Override public String description() { return "Fade Out: " + track.getName(); }
                @Override public void execute() {
                    for (AudioClip clip : clips) {
                        clip.setFadeOutBeats(defaultFadeBeats);
                    }
                }
                @Override public void undo() {
                    for (int i = 0; i < clips.size(); i++) {
                        clips.get(i).setFadeOutBeats(savedFades.get(i)[0]);
                    }
                }
            });
            syncMenuState.run();
            statusBarLabel.setText("Fade out applied: " + track.getName());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.FADE_OUT, 12));
            notificationBar.showWithUndo(NotificationLevel.SUCCESS,
                    "Fade out applied: " + track.getName(), undoLastAction);
            markDirty.run();
        });

        // ── Zoom controls (Editing category) ────────────────────────────────
        ZoomLevel currentZoom = currentZoomLevel.get();

        MenuItem zoomInItem = new MenuItem("Zoom In");
        zoomInItem.setGraphic(IconNode.of(DawIcon.ZOOM_IN, 14));
        if (!currentZoom.canZoomIn()) {
            zoomInItem.setDisable(true);
            zoomInItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(zoomInItem.getGraphic(), new Tooltip("Already at maximum zoom level"));
        }
        zoomInItem.setOnAction(_ -> zoomIn.run());

        MenuItem zoomOutItem = new MenuItem("Zoom Out");
        zoomOutItem.setGraphic(IconNode.of(DawIcon.ZOOM_OUT, 14));
        if (!currentZoom.canZoomOut()) {
            zoomOutItem.setDisable(true);
            zoomOutItem.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(zoomOutItem.getGraphic(), new Tooltip("Already at minimum zoom level"));
        }
        zoomOutItem.setOnAction(_ -> zoomOut.run());

        // ── Snap toggle (Editing category) ──────────────────────────────────
        MenuItem snapItem = new MenuItem(snapEnabled.getAsBoolean() ? "Snap: ON" : "Snap: OFF");
        snapItem.setGraphic(IconNode.of(DawIcon.SNAP, 14));
        snapItem.setOnAction(_ -> {
            toggleSnap.run();
            snapItem.setText(snapEnabled.getAsBoolean() ? "Snap: ON" : "Snap: OFF");
            statusBarLabel.setText(snapEnabled.getAsBoolean() ? "Snap to grid enabled" : "Snap to grid disabled");
            statusBarLabel.setGraphic(IconNode.of(DawIcon.SNAP, 12));
        });

        // ── Alignment (Editing category) ────────────────────────────────────
        MenuItem alignItem = new MenuItem("Align to Grid");
        alignItem.setGraphic(IconNode.of(DawIcon.ALIGN_CENTER, 14));
        alignItem.setDisable(true);
        alignItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(alignItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem alignLeftItem = new MenuItem("Align Left");
        alignLeftItem.setGraphic(IconNode.of(DawIcon.ALIGN_LEFT, 14));
        alignLeftItem.setDisable(true);
        alignLeftItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(alignLeftItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem alignRightItem = new MenuItem("Align Right");
        alignRightItem.setGraphic(IconNode.of(DawIcon.ALIGN_RIGHT, 14));
        alignRightItem.setDisable(true);
        alignRightItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(alignRightItem.getGraphic(), new Tooltip("Coming soon"));

        // ── View controls (Navigation category) ─────────────────────────────
        MenuItem expandItem = new MenuItem("Expand Track");
        expandItem.setGraphic(IconNode.of(DawIcon.EXPAND, 14));
        expandItem.setOnAction(_ -> setTrackExpanded(track, true));

        MenuItem collapseItem = new MenuItem("Collapse Track");
        collapseItem.setGraphic(IconNode.of(DawIcon.COLLAPSE, 14));
        collapseItem.setOnAction(_ -> setTrackExpanded(track, false));

        MenuItem fullscreenItem = new MenuItem("Fullscreen Editor");
        fullscreenItem.setGraphic(IconNode.of(DawIcon.FULLSCREEN, 14));
        fullscreenItem.setDisable(true);
        fullscreenItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(fullscreenItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem minimizeItem = new MenuItem("Minimize");
        minimizeItem.setGraphic(IconNode.of(DawIcon.MINIMIZE, 14));
        minimizeItem.setDisable(true);
        minimizeItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(minimizeItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem homeItem = new MenuItem("Go to Start");
        homeItem.setGraphic(IconNode.of(DawIcon.HOME, 14));
        homeItem.setOnAction(_ -> { skipToStart.run();
            statusBarLabel.setGraphic(IconNode.of(DawIcon.HOME, 12)); });

        MenuItem pipItem = new MenuItem("Picture-in-Picture");
        pipItem.setGraphic(IconNode.of(DawIcon.PIP, 14));
        pipItem.setDisable(true);
        pipItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(pipItem.getGraphic(), new Tooltip("Coming soon"));

        // ── Social/sharing (Social category) — disabled, future epic ────────
        MenuItem shareItem = new MenuItem("Share Track");
        shareItem.setGraphic(IconNode.of(DawIcon.SHARE, 14));
        shareItem.setDisable(true);
        shareItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(shareItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        MenuItem broadcastItem = new MenuItem("Broadcast");
        broadcastItem.setGraphic(IconNode.of(DawIcon.BROADCAST, 14));
        broadcastItem.setDisable(true);
        broadcastItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(broadcastItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        MenuItem streamItem = new MenuItem("Stream");
        streamItem.setGraphic(IconNode.of(DawIcon.STREAM, 14));
        streamItem.setDisable(true);
        streamItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(streamItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        MenuItem rateItem = new MenuItem("Rate Track");
        rateItem.setGraphic(IconNode.of(DawIcon.RATE, 14));
        rateItem.setDisable(true);
        rateItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(rateItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        MenuItem dislikeItem = new MenuItem("Dislike Track");
        dislikeItem.setGraphic(IconNode.of(DawIcon.DISLIKE, 14));
        dislikeItem.setDisable(true);
        dislikeItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(dislikeItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        MenuItem commentItem = new MenuItem("Add Comment");
        commentItem.setGraphic(IconNode.of(DawIcon.COMMENT, 14));
        commentItem.setDisable(true);
        commentItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(commentItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        MenuItem followItem = new MenuItem("Follow Track");
        followItem.setGraphic(IconNode.of(DawIcon.FOLLOW, 14));
        followItem.setDisable(true);
        followItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(followItem.getGraphic(), new Tooltip("Coming soon — social features planned for future release"));

        // ── Export sub-options (File Types category) ─────────────────────────
        boolean noAudioData = track.getClips().isEmpty();
        boolean isNotMidiTrack = track.getType() != TrackType.MIDI;

        MenuItem exportWav = new MenuItem("Export as WAV");
        exportWav.setGraphic(IconNode.of(DawIcon.WAV, 14));
        if (noAudioData) {
            exportWav.setDisable(true);
            exportWav.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(exportWav.getGraphic(), new Tooltip("No audio data to export"));
        }
        exportWav.setOnAction(_ -> {
            // An export is a project action: refused before any dialog while
            // the project cannot be edited (PR #989 review 5711460812).
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            // Story 329 (D19) — no file is asked for, and nothing rendered,
            // while clip audio loads or without consent to silent clips.
            if (!renderGuard.test(List.of(track))) {
                return;
            }
            // Read again: the render check may have asked while a close began.
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            FileChooser fileChooser = new FileChooser();
            fileChooser.setTitle("Export Track as WAV");
            fileChooser.setInitialFileName(track.getName() + ".wav");
            fileChooser.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter("WAV Audio", "*.wav"));
            Stage stage = (Stage) rootPane.getScene().getWindow();
            java.io.File file = fileChooser.showSaveDialog(stage);
            if (file != null) {
                exportTrackAsWav(track, file);
            }
        });

        MenuItem exportMp3 = new MenuItem("Export as MP3");
        exportMp3.setGraphic(IconNode.of(DawIcon.MP3, 14));
        exportMp3.setDisable(true);
        exportMp3.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(exportMp3.getGraphic(), new Tooltip(
                noAudioData ? "No audio data to export" : "Format not yet supported — export as WAV and convert externally"));

        MenuItem exportAac = new MenuItem("Export as AAC");
        exportAac.setGraphic(IconNode.of(DawIcon.AAC, 14));
        exportAac.setDisable(true);
        exportAac.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(exportAac.getGraphic(), new Tooltip(
                noAudioData ? "No audio data to export" : "Format not yet supported — export as WAV and convert externally"));

        MenuItem exportMidi = new MenuItem("Export as MIDI");
        exportMidi.setGraphic(IconNode.of(DawIcon.MIDI_FILE, 14));
        if (isNotMidiTrack) {
            exportMidi.setDisable(true);
            exportMidi.setStyle("-fx-opacity: 0.5;");
            Tooltip.install(exportMidi.getGraphic(), new Tooltip("Track is not a MIDI track"));
        }
        exportMidi.setOnAction(_ -> {
            // Refused before the notes check, so a refusal shows no warning
            // (PR #989 review 5711460812).
            if (!projectActionsAllowed.getAsBoolean()) {
                return;
            }
            EditorView ev = editorView.get();
            List<MidiNote> notes = ev != null ? ev.getNotes() : List.of();
            if (notes.isEmpty()) {
                notificationBar.show(NotificationLevel.WARNING,
                        "No MIDI notes to export for track: " + track.getName());
                return;
            }
            FileChooser fileChooser = new FileChooser();
            fileChooser.setTitle("Export Track as MIDI");
            fileChooser.setInitialFileName(track.getName() + ".mid");
            fileChooser.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter("MIDI File", "*.mid"));
            Stage stage = (Stage) rootPane.getScene().getWindow();
            java.io.File file = fileChooser.showSaveDialog(stage);
            if (file != null) {
                exportTrackAsMidi(track, notes, file);
            }
        });

        MenuItem exportWma = new MenuItem("Export as WMA");
        exportWma.setGraphic(IconNode.of(DawIcon.WMA, 14));
        exportWma.setDisable(true);
        exportWma.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(exportWma.getGraphic(), new Tooltip(
                noAudioData ? "No audio data to export" : "Format not yet supported — export as WAV and convert externally"));

        // ── General category items ──────────────────────────────────────────
        MenuItem favoriteItem = new MenuItem("Add to Favorites");
        favoriteItem.setGraphic(IconNode.of(DawIcon.FAVORITE, 14));
        favoriteItem.setDisable(true);
        favoriteItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(favoriteItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem playlistItem = new MenuItem("Add to Playlist");
        playlistItem.setGraphic(IconNode.of(DawIcon.PLAYLIST, 14));
        playlistItem.setDisable(true);
        playlistItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(playlistItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem filmScoreItem = new MenuItem("Film Score Mode");
        filmScoreItem.setGraphic(IconNode.of(DawIcon.FILM, 14));
        filmScoreItem.setDisable(true);
        filmScoreItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(filmScoreItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem notifyItem = new MenuItem("Set Alert");
        notifyItem.setGraphic(IconNode.of(DawIcon.BELL, 14));
        notifyItem.setDisable(true);
        notifyItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(notifyItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem repeatOneItem = new MenuItem("Repeat Once");
        repeatOneItem.setGraphic(IconNode.of(DawIcon.REPEAT_ONE, 14));
        repeatOneItem.setDisable(true);
        repeatOneItem.setStyle("-fx-opacity: 0.5;");
        Tooltip.install(repeatOneItem.getGraphic(), new Tooltip("Coming soon"));

        MenuItem renameItem = new MenuItem("Rename");
        renameItem.setGraphic(IconNode.of(DawIcon.BOOKMARK, 14));
        renameItem.setOnAction(_ -> startTrackRename(track, nameLabel, trackItem));

        // ── Track Templates (Story 100) ─────────────────────────────────────
        // "Save as Template…" captures the current track configuration —
        // type, color, name pattern, default inserts, and default sends —
        // via TrackTemplateService.captureTrack and persists it through the
        // injected TrackTemplateController so the user can spawn identical
        // tracks later from the Tracks → "Add Track from Template…" menu.
        MenuItem saveAsTemplateItem = new MenuItem("Save as Template\u2026");
        saveAsTemplateItem.setGraphic(IconNode.of(DawIcon.DOWNLOAD, 14));
        saveAsTemplateItem.setOnAction(_ -> {
            if (trackTemplateController != null) {
                trackTemplateController.saveTrackAsTemplate(track);
            }
        });

        // ── Story 035: Freeze / Unfreeze entries on the track context menu ──
        // Both items use a Unicode snowflake glyph because the icon
        // pack does not yet have a dedicated snowflake SVG. The items
        // delegate to TrackFreezeController which is responsible for
        // running the offline render on a virtual thread, surfacing a
        // modeless TaskProgressIndicator, and wrapping the freeze in
        // a single undo step.
        MenuItem freezeItem = new MenuItem("\u2744 Freeze track");
        freezeItem.setOnAction(_ -> {
            if (trackFreezeController != null) {
                trackFreezeController.freezeTrack(track);
            }
        });
        MenuItem unfreezeItem = new MenuItem("\u2744 Unfreeze track");
        unfreezeItem.setOnAction(_ -> {
            if (trackFreezeController != null) {
                trackFreezeController.unfreezeTrack(track);
            }
        });

        menu.getItems().addAll(
                copyItem, pasteItem, new SeparatorMenuItem(),
                splitItem, trimItem, cropItem, moveItem, reverseItem, new SeparatorMenuItem(),
                fadeInItem, fadeOutItem, new SeparatorMenuItem(),
                selectAllItem, alignItem, alignLeftItem, alignRightItem, snapItem, new SeparatorMenuItem(),
                zoomInItem, zoomOutItem, new SeparatorMenuItem(),
                expandItem, collapseItem, fullscreenItem, minimizeItem, pipItem, homeItem, new SeparatorMenuItem(),
                exportWav, exportMp3, exportAac, exportMidi, exportWma, new SeparatorMenuItem(),
                shareItem, broadcastItem, streamItem, rateItem, dislikeItem, commentItem, followItem, new SeparatorMenuItem(),
                favoriteItem, playlistItem, filmScoreItem, notifyItem, repeatOneItem, renameItem);
        if (trackTemplateController != null) {
            menu.getItems().addAll(new SeparatorMenuItem(), saveAsTemplateItem);
        }
        // Story 035 — append Freeze / Unfreeze (always available when
        // the freeze controller is wired). The items toggle their
        // disabled state based on the track's current frozen flag so
        // the user is never offered a no-op action.
        if (trackFreezeController != null) {
            menu.getItems().addAll(new SeparatorMenuItem(), freezeItem, unfreezeItem);
        }

        // Recalculate dynamic enabled/disabled states each time the menu is shown
        // so items reflect the current clipboard, selection, clip, and zoom state.
        menu.setOnShowing(_ -> {
            boolean cbEmpty = !clipboardManager.hasContent();
            pasteItem.setDisable(cbEmpty);
            pasteItem.setStyle(cbEmpty ? "-fx-opacity: 0.5;" : "");

            boolean noClips = track.getClips().isEmpty();
            boolean midi = track.getType() == TrackType.MIDI;
            boolean noAudio = midi || noClips;

            splitItem.setDisable(noClips);
            splitItem.setStyle(noClips ? "-fx-opacity: 0.5;" : "");

            boolean noSel = !selectionModel.hasSelection();
            trimItem.setDisable(noSel);
            trimItem.setStyle(noSel ? "-fx-opacity: 0.5;" : "");
            cropItem.setDisable(noSel);
            cropItem.setStyle(noSel ? "-fx-opacity: 0.5;" : "");

            reverseItem.setDisable(noAudio);
            reverseItem.setStyle(noAudio ? "-fx-opacity: 0.5;" : "");
            fadeInItem.setDisable(noAudio);
            fadeInItem.setStyle(noAudio ? "-fx-opacity: 0.5;" : "");
            fadeOutItem.setDisable(noAudio);
            fadeOutItem.setStyle(noAudio ? "-fx-opacity: 0.5;" : "");

            ZoomLevel zoom = currentZoomLevel.get();
            zoomInItem.setDisable(!zoom.canZoomIn());
            zoomInItem.setStyle(!zoom.canZoomIn() ? "-fx-opacity: 0.5;" : "");
            zoomOutItem.setDisable(!zoom.canZoomOut());
            zoomOutItem.setStyle(!zoom.canZoomOut() ? "-fx-opacity: 0.5;" : "");

            snapItem.setText(snapEnabled.getAsBoolean() ? "Snap: ON" : "Snap: OFF");

            exportWav.setDisable(noClips);
            exportWav.setStyle(noClips ? "-fx-opacity: 0.5;" : "");

            // Story 035 — freeze and unfreeze are mutually exclusive.
            boolean isFrozen = track.isFrozen();
            freezeItem.setDisable(isFrozen);
            freezeItem.setStyle(isFrozen ? "-fx-opacity: 0.5;" : "");
            unfreezeItem.setDisable(!isFrozen);
            unfreezeItem.setStyle(!isFrozen ? "-fx-opacity: 0.5;" : "");
        });

        return menu;
    }

    private void setTrackExpanded(Track track, boolean expanded) {
        if (!projectActionsAllowed.getAsBoolean()) {
            return;
        }
        if (arrangementCanvas == null) {
            return;
        }
        TrackFoldState state = track.getFoldState();
        double expandedHeight = EXPANDED_TRACK_HEIGHT * Math.max(1,
                arrangementCanvas.getTrackHeight() / TrackHeightZoom.DEFAULT_TRACK_HEIGHT);
        double override = expanded ? Math.max(state.headerHeightOverride(), expandedHeight) : 0;
        if (state.headerHeightOverride() != override) {
            track.setFoldState(state.withHeaderHeightOverride(override));
            arrangementCanvas.refresh();
            markDirty.run();
        }
        statusBarLabel.setText((expanded ? "Expanded: " : "Collapsed: ") + track.getName());
        statusBarLabel.setGraphic(IconNode.of(expanded ? DawIcon.EXPAND : DawIcon.COLLAPSE, 12));
    }

    /**
     * The track menu's "Export as WAV" once the user named {@code file}:
     * snapshots {@code track} on the FX thread and bounces and writes it on
     * a worker, behind a modeless progress window, so the person keeps
     * editing and playing (342-R62 to R68). The file is the track as it was
     * at the call; an admitted export runs to its end whatever the gate or
     * the project does meanwhile. Read again after the save chooser
     * returns, the window's edit gate refuses the export while it says no:
     * nothing is bounced or written, nothing is shown, and that is logged at
     * INFO, because nothing in the window can show that the export the user
     * asked for was not written (PR #989 review 5711460812). A second export
     * to a file one is still writing is refused with a status-bar reason.
     *
     * @param track the track to export
     * @param file  the file the user named
     * @return completes once the export's outcome is shown; already complete
     *         for a refused export
     */
    CompletableFuture<Void> exportTrackAsWav(Track track, java.io.File file) {
        if (!projectActionsAllowed.getAsBoolean()) {
            LOG.info(() -> "The WAV export of “" + track.getName() + "” to “" + file.getAbsolutePath()
                    + "” was not written: the project could not be edited.");
            return CompletableFuture.completedFuture(null);
        }
        Path target = file.toPath().toAbsolutePath().normalize();
        if (!WAV_EXPORTS_IN_FLIGHT.add(target)) {
            statusBarLabel.setText("Already exporting to " + file.getName() + " — not exported again");
            statusBarLabel.setGraphic(IconNode.of(DawIcon.WARNING, 12));
            return CompletableFuture.completedFuture(null);
        }
        TaskProgressIndicator openedProgress = null;
        try {
            List<TrackBouncer.ClipSnapshot> clips = TrackBouncer.snapshot(track);
            WavExportJob job = new WavExportJob(track.getName(), target, clips,
                    (int) project.getFormat().sampleRate(), project.getFormat().bitDepth(),
                    project.getFormat().channels(), project.getTransport().getTempo(),
                    audioEngine.getSampleRateConversionCache(), audioEngine.getSrcQualityTier());
            TaskProgressIndicator progress = new TaskProgressIndicator(
                    rootPane.getScene() != null ? rootPane.getScene().getWindow() : null,
                    "Exporting WAV: " + job.trackName() + "…", FxDispatcher.getDefault());
            openedProgress = progress;
            progress.hideCancelButton();
            progress.show();
            progress.update(-1.0, "“" + job.trackName() + "” → " + target);
            statusBarLabel.setText("Exporting WAV: " + job.trackName() + "…");
            statusBarLabel.setGraphic(IconNode.of(DawIcon.WAV, 12));

            CompletableFuture<Void> shown = new CompletableFuture<>();
            Thread.ofPlatform().daemon(true).name("daw-wav-export").start(() -> {
                WavExportOutcome outcome = runWavExport(job);
                FxDispatcher.runOnFx(() -> {
                    try {
                        progress.close();
                        showWavExportOutcome(job, outcome);
                    } finally {
                        WAV_EXPORTS_IN_FLIGHT.remove(target);
                        shown.complete(null);
                    }
                });
            });
            return shown;
        } catch (RuntimeException | Error failure) {
            // No worker will post back for this export: release its file and say it was not written.
            WAV_EXPORTS_IN_FLIGHT.remove(target);
            try {
                if (openedProgress != null) {
                    openedProgress.close();
                }
            } finally {
                showWavExportFailure(track.getName(), target, failure);
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    /** What an export's worker reads: a detached copy of the track and the project's format, taken at the click. */
    private record WavExportJob(String trackName, Path target, List<TrackBouncer.ClipSnapshot> clips,
                                int sampleRate, int bitDepth, int channels, double tempo,
                                SampleRateConversionCache conversionCache, QualityTier tier) {
    }

    /**
     * How an export's worker ended.
     *
     * @param written whether the file was written; {@code false} with no
     *                failure when the track had no audio
     * @param failure the reason the export failed, or {@code null}
     */
    private record WavExportOutcome(boolean written, Throwable failure) {
    }

    /**
     * Bounces the snapshot and writes it through the atomic writer, whose
     * fresh temp per write keeps two exports reaching one file by two
     * spellings from writing into one staging file, and whose failed write
     * leaves the file that was there untouched.
     * Worker thread: touches no track, clip, project or JavaFX object.
     */
    private static WavExportOutcome runWavExport(WavExportJob job) {
        try {
            float[][] audioData = TrackBouncer.bounce(job.clips(), job.sampleRate(), job.tempo(), job.channels(),
                    job.conversionCache(), job.tier());
            if (audioData == null) {
                return new WavExportOutcome(false, null);
            }
            new AtomicFileWriter().write(job.target(), out -> WavExporter.write(audioData, job.sampleRate(),
                    job.bitDepth(), com.benesquivelmusic.daw.sdk.export.DitherType.TPDF,
                    com.benesquivelmusic.daw.sdk.export.AudioMetadata.EMPTY, out));
            return new WavExportOutcome(true, null);
        } catch (IOException | RuntimeException | Error failure) {
            // Whatever the worker throws, the post-back must run: an uncaught Error would leave the
            // progress window open and the target marked as being exported. This export alone failed.
            return new WavExportOutcome(false, failure);
        }
    }

    /** The export's outcome in the status bar and the notifications. FX thread. */
    private void showWavExportOutcome(WavExportJob job, WavExportOutcome outcome) {
        Path target = job.target();
        if (outcome.failure() != null) {
            showWavExportFailure(job.trackName(), target, outcome.failure());
        } else if (!outcome.written()) {
            statusBarLabel.setText("No audio data to export for track: " + job.trackName());
            notificationBar.show(NotificationLevel.WARNING,
                    "No audio data to export for track: " + job.trackName());
        } else {
            statusBarLabel.setText("Exported WAV: " + job.trackName() + " → " + target.getFileName());
            notificationBar.show(NotificationLevel.SUCCESS,
                    "Exported WAV: " + job.trackName() + " → " + target);
            LOG.info(() -> "Exported track " + job.trackName() + " as WAV to " + target);
        }
    }

    /** A failed export in the status bar and the notifications. FX thread. */
    private void showWavExportFailure(String trackName, Path target, Throwable failure) {
        String reason = failure instanceof OutOfMemoryError
                ? "not enough memory"
                : Objects.requireNonNullElse(failure.getMessage(), failure.getClass().getSimpleName());
        statusBarLabel.setText("WAV export failed: " + trackName + " → " + target.getFileName());
        statusBarLabel.setGraphic(IconNode.of(DawIcon.WARNING, 12));
        notificationBar.show(NotificationLevel.ERROR,
                "WAV export of " + trackName + " to " + target + " failed: " + reason);
        LOG.log(Level.WARNING, failure, () -> "WAV export failed for track " + trackName + " to " + target);
    }

    /**
     * The track menu's "Export as MIDI" once the user named {@code file}:
     * writes {@code notes} there as a MIDI file, on the FX thread. Refused
     * as {@link #exportTrackAsWav} is while the window's edit gate says no,
     * with the INFO line naming the MIDI export (PR #989 review 5711460812).
     *
     * @param track the track to export
     * @param notes the track's notes
     * @param file  the file the user named
     * @return whether the export was admitted
     */
    boolean exportTrackAsMidi(Track track, List<MidiNote> notes, java.io.File file) {
        if (!projectActionsAllowed.getAsBoolean()) {
            LOG.info(() -> "The MIDI export of “" + track.getName() + "” to “" + file.getAbsolutePath()
                    + "” was not written: the project could not be edited.");
            return false;
        }
        double tempo = project.getTransport().getTempo();
        List<MidiFileExporter.NoteDescriptor> descriptors = new java.util.ArrayList<>();
        for (MidiNote note : notes) {
            int midiNoteNumber = MidiNote.MAX_NOTE - note.note();
            descriptors.add(new MidiFileExporter.NoteDescriptor(
                    midiNoteNumber, note.startColumn(),
                    note.durationColumns(), note.velocity(), 0));
        }
        statusBarLabel.setText("Exporting MIDI: " + track.getName() + "…");
        statusBarLabel.setGraphic(IconNode.of(DawIcon.MIDI_FILE, 12));
        try {
            MidiFileExporter.write(descriptors, tempo, file.toPath());
            statusBarLabel.setText("Exported MIDI: " + track.getName() + " → " + file.getName());
            notificationBar.show(NotificationLevel.SUCCESS,
                    "Exported MIDI: " + track.getName() + " → " + file.getAbsolutePath());
            LOG.info(() -> "Exported track " + track.getName() + " as MIDI to " + file.getAbsolutePath());
        } catch (IOException ex) {
            statusBarLabel.setText("MIDI export failed: " + ex.getMessage());
            statusBarLabel.setGraphic(IconNode.of(DawIcon.WARNING, 12));
            notificationBar.show(NotificationLevel.ERROR,
                    "MIDI export failed: " + ex.getMessage());
            LOG.log(Level.WARNING, "MIDI export failed for track " + track.getName(), ex);
        }
        return true;
    }

    /**
     * Builds the track menu's "Split at Playhead" action: one
     * {@link SplitClipAction} per clip of {@code track} that straddles
     * {@code playhead} (start &lt; playhead &lt; end). Both halves keep a comp
     * clip's owner, and a redo of a split whose clip a recompile has since
     * replaced does nothing instead of adding a stray half.
     *
     * @param track    the track whose clips to split
     * @param playhead the beat to split at
     * @return the action, described {@code "Split at Playhead: <track>"}, or
     *         empty when no clip straddles the playhead
     */
    static Optional<UndoableAction> splitAtPlayheadAction(Track track, double playhead) {
        List<UndoableAction> splits = new ArrayList<>();
        for (AudioClip clip : track.getClips()) {
            if (playhead > clip.getStartBeat() && playhead < clip.getEndBeat()) {
                splits.add(new SplitClipAction(track, clip, playhead));
            }
        }
        if (splits.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new CompoundUndoableAction("Split at Playhead: " + track.getName(), splits));
    }

    // ── Drag-and-drop reordering ────────────────────────────────────────────

    /**
     * Computes the model-level target index for a track move operation given
     * the source index, the drop-target track's model index, and whether the
     * cursor landed in the top half of the target strip (insert above) or the
     * bottom half (insert below).
     *
     * <p>The result accounts for the remove-then-insert semantics of
     * {@link DawProject#moveTrack(int, int)}: when the source precedes the
     * target, removing it shifts the target index down by one.</p>
     *
     * @param fromIndex        the current model index of the dragged track
     * @param targetModelIndex the model index of the track the cursor is over
     * @param dropAbove        {@code true} if the cursor is in the top half
     * @return the target index to pass to {@code moveTrack}, or {@code -1}
     *         if no move is needed (same position)
     */
    static int computeDropTargetIndex(int fromIndex, int targetModelIndex, boolean dropAbove) {
        int insertPos = dropAbove ? targetModelIndex : targetModelIndex + 1;
        int toIndex = fromIndex < insertPos ? insertPos - 1 : insertPos;
        return fromIndex == toIndex ? -1 : toIndex;
    }

    /**
     * Attaches JavaFX drag-and-drop event handlers to the given track strip.
     *
     * <p>The drag gesture is initiated only from the header region (type icon
     * and name label) so that interactive controls (Sliders, Buttons) are not
     * affected. Drop-over, drop, and drag-done handlers are attached to the
     * entire strip so it acts as a valid drop target.</p>
     */
    private void attachDragHandlers(Track track, HBox trackItem,
                                    Node typeIcon, Label nameLabel) {
        // Initiate drag only from header elements to avoid conflicts with
        // interactive controls (volume/pan Sliders, buttons, etc.)
        Runnable initiateDrag = () -> {
            Dragboard db = trackItem.startDragAndDrop(TransferMode.MOVE);
            ClipboardContent content = new ClipboardContent();
            content.put(TRACK_ID_FORMAT, track.getId());
            db.setContent(content);
            db.setDragView(trackItem.snapshot(null, null));
            trackItem.setOpacity(0.4);
        };
        typeIcon.setOnDragDetected(event -> {
            initiateDrag.run();
            event.consume();
        });
        nameLabel.setOnDragDetected(event -> {
            initiateDrag.run();
            event.consume();
        });

        trackItem.setOnDragOver(event -> {
            if (event.getGestureSource() != trackItem
                    && event.getDragboard().hasContent(TRACK_ID_FORMAT)) {
                event.acceptTransferModes(TransferMode.MOVE);
                boolean topHalf = event.getY() < trackItem.getHeight() / 2;
                trackItem.getStyleClass().removeAll("track-drop-above", "track-drop-below");
                trackItem.getStyleClass().add(topHalf ? "track-drop-above" : "track-drop-below");
            }
            event.consume();
        });

        trackItem.setOnDragExited(event -> {
            trackItem.getStyleClass().removeAll("track-drop-above", "track-drop-below");
            event.consume();
        });

        trackItem.setOnDragDropped(event -> {
            Dragboard db = event.getDragboard();
            boolean success = false;
            if (db.hasContent(TRACK_ID_FORMAT)) {
                String sourceTrackId = (String) db.getContent(TRACK_ID_FORMAT);
                Track sourceTrack = findTrackById(sourceTrackId);
                if (sourceTrack != null && sourceTrack != track) {
                    int fromIndex = project.getTracks().indexOf(sourceTrack);
                    int targetModelIndex = project.getTracks().indexOf(track);
                    boolean topHalf = event.getY() < trackItem.getHeight() / 2;
                    int toIndex = computeDropTargetIndex(fromIndex, targetModelIndex, topHalf);

                    if (toIndex >= 0 && fromIndex >= 0
                            && toIndex < project.getTracks().size()) {
                        int finalFrom = fromIndex;
                        int finalTo = toIndex;
                        undoManager.execute(new UndoableAction() {
                            @Override public String description() { return "Move Track"; }
                            @Override public void execute() {
                                project.moveTrack(finalFrom, finalTo);
                                reorderTrackStrip(finalFrom, finalTo);
                                mixerView.refresh();
                            }
                            @Override public void undo() {
                                project.moveTrack(finalTo, finalFrom);
                                reorderTrackStrip(finalTo, finalFrom);
                                mixerView.refresh();
                            }
                        });
                        animateDrop(trackListPanel.getChildren().get(finalTo));
                        syncMenuState.run();
                        markDirty.run();
                        statusBarLabel.setText("Moved track: " + sourceTrack.getName());
                        statusBarLabel.setGraphic(IconNode.of(DawIcon.MOVE, 12));
                        success = true;
                    }
                }
            }
            trackItem.getStyleClass().removeAll("track-drop-above", "track-drop-below");
            event.setDropCompleted(success);
            event.consume();
        });

        trackItem.setOnDragDone(event -> {
            // Only reset opacity when the gesture was cancelled/unsuccessful;
            // successful drops let animateDrop() control the fade-in.
            if (event.getTransferMode() == null) {
                trackItem.setOpacity(1.0);
            }
            for (Node child : trackListPanel.getChildren()) {
                child.getStyleClass().removeAll("track-drop-above", "track-drop-below");
            }
            event.consume();
        });
    }

    /**
     * Reorders the track strip nodes in the {@code trackListPanel} to match a
     * model-level move. The fixed header is outside the scrolling rows.
     */
    private void reorderTrackStrip(int fromModelIndex, int toModelIndex) {
        Node node = trackListPanel.getChildren().remove(fromModelIndex);
        trackListPanel.getChildren().add(toModelIndex, node);
    }

    private Track findTrackById(String trackId) {
        for (Track t : project.getTracks()) {
            if (t.getId().equals(trackId)) {
                return t;
            }
        }
        return null;
    }

    /**
     * Plays a brief translate/fade animation on a dropped track strip,
     * consistent with the existing track-strip entry animation style.
     */
    private void animateDrop(Node trackItem) {
        // Drop animation — transitional motion, gated by global Reduce
        // Motion (story 279). With Reduce Motion on the strip settles at
        // its final position/opacity at once.
        if (!MotionManager.getDefault().isAnimationAllowed()) {
            trackItem.setTranslateY(0.0);
            trackItem.setOpacity(1.0);
            return;
        }
        trackItem.setTranslateY(-8);
        trackItem.setOpacity(0.6);
        TranslateTransition slide = new TranslateTransition(Duration.millis(200), trackItem);
        slide.setToY(0.0);
        slide.setInterpolator(Interpolator.EASE_OUT);
        FadeTransition fade = new FadeTransition(Duration.millis(200), trackItem);
        fade.setToValue(1.0);
        new ParallelTransition(slide, fade).play();
    }

    /**
     * Replaces the track name label with a text field for inline renaming.
     * Its commit — Enter or the focus leaving the field — is refused while
     * the window's edit gate says no: the label, still showing the track's
     * name, takes the field's place again (PR #989 review 5711460812).
     */
    void startTrackRename(Track track, Label nameLabel, HBox trackItem) {
        int labelIndex = trackItem.getChildren().indexOf(nameLabel);
        if (labelIndex < 0) {
            return;
        }

        TextField editor = new TextField(track.getName());
        editor.getStyleClass().add("tempo-editor");
        editor.setPrefWidth(120);

        Runnable commit = () -> {
            if (!projectActionsAllowed.getAsBoolean()) {
                trackItem.getChildren().set(labelIndex, nameLabel);
                return;
            }
            String newName = editor.getText().strip();
            if (!newName.isEmpty() && !newName.equals(track.getName())) {
                String oldName = track.getName();
                undoManager.execute(new UndoableAction() {
                    @Override public String description() {
                        return "Rename Track: " + oldName + " → " + newName;
                    }
                    @Override public void execute() {
                        track.setName(newName);
                        nameLabel.setText(newName);
                    }
                    @Override public void undo() {
                        track.setName(oldName);
                        nameLabel.setText(oldName);
                    }
                });
                syncMenuState.run();
                markDirty.run();
                statusBarLabel.setText("Renamed track: " + oldName + " → " + newName);
                statusBarLabel.setGraphic(IconNode.of(DawIcon.BOOKMARK, 12));
            }
            trackItem.getChildren().set(labelIndex, nameLabel);
        };

        editor.setOnAction(_ -> commit.run());
        editor.focusedProperty().addListener((_, _, focused) -> {
            if (!focused) {
                commit.run();
            }
        });

        trackItem.getChildren().set(labelIndex, editor);
        editor.requestFocus();
        editor.selectAll();
    }

    private UUID channelIdFor(Track track) {
        try {
            return UUID.fromString(track.getId());
        } catch (IllegalArgumentException e) {
            var channel = project.getMixerChannelForTrack(track);
            return channel != null ? channel.getId() : UUID.randomUUID();
        }
    }
}
