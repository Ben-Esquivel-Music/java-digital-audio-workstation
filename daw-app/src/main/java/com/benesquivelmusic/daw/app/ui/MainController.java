package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.diagnostics.AudioHealthDrain;
import com.benesquivelmusic.daw.app.diagnostics.FailureFunnel;
import com.benesquivelmusic.daw.app.diagnostics.HaltContext;
import com.benesquivelmusic.daw.app.logging.ExitHoldingLogManager;
import com.benesquivelmusic.daw.app.ui.display.LevelMeterDisplay;
import com.benesquivelmusic.daw.app.ui.display.SpectrumDisplay;
import com.benesquivelmusic.daw.app.ui.metering.MeterFeed;
import com.benesquivelmusic.daw.app.ui.metering.VisibleMeterBinding;
import com.benesquivelmusic.daw.app.ui.metering.MeterSinks;
import com.benesquivelmusic.daw.core.metering.MeterTapPoint;
import com.benesquivelmusic.daw.app.ui.help.HelpControls;
import com.benesquivelmusic.daw.app.ui.help.HelpKeyHandler;
import com.benesquivelmusic.daw.app.ui.help.HelpOverlay;
import com.benesquivelmusic.daw.app.ui.help.HelpRegistry;
import com.benesquivelmusic.daw.app.ui.help.OnboardingState;
import com.benesquivelmusic.daw.app.ui.help.OnboardingTour;
import com.benesquivelmusic.daw.app.ui.help.QuickHelpBar;
import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.icons.IconNode;
import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.app.ui.vm.HistoryControlBinder;
import com.benesquivelmusic.daw.app.ui.vm.HistoryVM;
import com.benesquivelmusic.daw.app.ui.vm.ProjectVM;
import com.benesquivelmusic.daw.app.ui.recording.SessionInputSelection;
import com.benesquivelmusic.daw.app.ui.recording.SettingsBackedSessionInputSelection;
import com.benesquivelmusic.daw.app.ui.vm.TrackControlWiring;
import com.benesquivelmusic.daw.app.ui.vm.TransportControlBinder;
import com.benesquivelmusic.daw.app.ui.vm.TransportVM;
import com.benesquivelmusic.daw.app.ui.vm.UndoHistoryDirtyBinder;
import com.benesquivelmusic.daw.app.ui.vm.command.HistoryCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.PlayWithPreRollCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.RedoCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.SetPunchInCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.SetPunchOutCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.SkipBackCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.SkipForwardCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.StopTransportCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.ToggleLoopCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.ToggleLoopRecordCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.TogglePlayPauseCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.TogglePunchCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.ToggleRecordCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.TransportCommand;
import com.benesquivelmusic.daw.app.ui.vm.command.UndoCommand;
import com.benesquivelmusic.daw.app.ui.theme.ThemeManager;
import com.benesquivelmusic.daw.app.ui.theme.UiScale;
import com.benesquivelmusic.daw.core.analysis.InputLevelMonitorRegistry;
import com.benesquivelmusic.daw.core.audio.AudioDeviceManager;
import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.audio.EngineBinder;
import com.benesquivelmusic.daw.core.export.RenderQueue;
import com.benesquivelmusic.daw.core.persistence.AutoSaveConfig;
import com.benesquivelmusic.daw.core.persistence.ChannelNameSnapshotReconciler;
import com.benesquivelmusic.daw.core.persistence.CheckpointManager;
import com.benesquivelmusic.daw.core.persistence.InstalledPluginStore;
import com.benesquivelmusic.daw.core.persistence.ProjectManager;
import com.benesquivelmusic.daw.core.persistence.RecentProjectsStore;
import com.benesquivelmusic.daw.core.persistence.archive.ProjectArchiver;
import com.benesquivelmusic.daw.core.persistence.backup.BackupRetentionPolicyStore;
import com.benesquivelmusic.daw.core.plugin.BuiltInDawPlugin;
import com.benesquivelmusic.daw.core.plugin.BuiltInPluginGraph;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.app.ui.inspector.InspectorSelection;
import com.benesquivelmusic.daw.app.ui.plugin.PluginText;
import com.benesquivelmusic.daw.core.plugin.MetronomePlugin;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.plugin.PluginRegistry;
import com.benesquivelmusic.daw.core.plugin.RestoreReport;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.recording.CountInMode;
import com.benesquivelmusic.daw.core.recording.Metronome;
import com.benesquivelmusic.daw.core.recording.MetronomeSettingsStore;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.core.transport.TransportState;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.audio.AudioBackend;
import com.benesquivelmusic.daw.sdk.audio.AudioChannelInfo;
import com.benesquivelmusic.daw.sdk.audio.DeviceId;
import com.benesquivelmusic.daw.app.ui.dock.DockEntry;
import com.benesquivelmusic.daw.app.ui.dock.DockLayout;
import com.benesquivelmusic.daw.app.ui.dock.DockManager;
import com.benesquivelmusic.daw.app.ui.dock.DockZone;
import com.benesquivelmusic.daw.app.ui.dock.Dockable;
import com.benesquivelmusic.daw.app.ui.layout.BuiltInLayouts;
import com.benesquivelmusic.daw.app.ui.motion.MotionManager;
import com.benesquivelmusic.daw.app.ui.settings.BackupSettingsAccess;
import com.benesquivelmusic.daw.app.ui.settings.FirstRunWizard;
import com.benesquivelmusic.daw.app.ui.settings.FirstRunWizardHost;
import com.benesquivelmusic.daw.app.ui.settings.SettingsCatalogue;

import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.InstantSource;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

/**
 * Thin coordinator for the main DAW window.
 *
 * <p>Initializes the layout, creates sub-controllers, and wires top-level
 * event handlers. All substantial logic is delegated to specialized
 * controllers created during {@link #initialize()}.</p>
 */
public final class MainController {

    private static final Logger LOG = Logger.getLogger(MainController.class.getName());

    /** Resource bundle for status-bar chrome strings (story 274 / Skill
     *  §14) — Locale.ROOT, mirroring NotificationPill / InspectorDrawer. */
    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle(
            "com.benesquivelmusic.daw.app.i18n.Messages", Locale.ROOT);

    @FXML private BorderPane rootPane;
    @FXML private Button skipBackButton;
    @FXML private Button skipForwardButton;
    @FXML private Button loopButton;
    /** Story 328 — the loop-record toggle, bound like {@link #loopButton} (book §5.6). */
    @FXML private Button loopRecordButton;
    @FXML private Button playButton;
    @FXML private Button stopButton;
    @FXML private Button recordButton;
    @FXML private Button addAudioTrackButton;
    @FXML private Button addMidiTrackButton;
    @FXML private Button undoButton;
    @FXML private Button redoButton;
    @FXML private Button snapButton;
    @FXML private Button saveButton;
    @FXML private Button pluginsButton;
    @FXML private Button metronomeButton;
    @FXML private Button rippleModeButton;
    @FXML private Label rippleBannerLabel;
    @FXML private Label statusLabel;
    @FXML private Label tempoLabel;
    @FXML private Label timeDisplay;
    @FXML private Label projectInfoLabel;
    @FXML private Label monitoringLabel;
    @FXML private Label statusBarLabel;
    @FXML private Label arrangementPlaceholder;
    @FXML private Label arrangementPanelHeader;
    /** Story 288 — timeline-header HBox that hosts the arrangement dock grip. */
    @FXML private HBox arrangementTimelineHeader;
    @FXML private StackPane arrangementContentPane;
    @FXML private VBox arrangementRulerHost;
    @FXML private StackPane trackListHeading;
    @FXML private ArrangementMinimap arrangementMinimap;
    @FXML private javafx.scene.control.ScrollBar arrangementHorizontalScroll;
    @FXML private javafx.scene.control.ScrollBar arrangementVerticalScroll;
    @FXML private Label tracksPanelHeader;
    @FXML private Label ioRoutingLabel;
    // Story 274 — status-bar cells. cpuLabel/memLabel/dskLabel are STATIC
    // PLACEHOLDER cells: no system CPU/memory/disk telemetry source exists
    // in this codebase (PerformanceMonitor tracks only audio-DSP-thread
    // load). Their text comes from Messages.properties (Skill §14).
    // TODO story-274 follow-on: wire cpu/mem/dsk to a real telemetry
    // source (out of scope per story Non-Goals — no polling Service /
    // OperatingSystemMXBean / Runtime probe is introduced here).
    @FXML private Label cpuLabel;
    @FXML private Label memLabel;
    @FXML private Label dskLabel;
    @FXML private Label recIndicator;
    @FXML private HBox notificationBarContainer;
    /** Story 295 — bottom container that hosts the notification bar, the legacy
     *  status bar, and (mounted by {@link #createSessionStatusStrip()}) the
     *  Session Status Strip. */
    @FXML private VBox bottomBar;
    /** Story 335 — the transport bar scrolls horizontally when it does not fit (studio ruling R6). */
    @FXML private ScrollPane transportBarScroller;
    @FXML private HBox transportBar;
    @FXML private HBox transportGroup;
    @FXML private HBox trackGroup;
    @FXML private HBox undoRedoGroup;
    @FXML private HBox utilityGroup;
    @FXML private ArrangementTrackRows trackListPanel;
    /** Story 272 — unified Inspector drawer on the right edge of the centre BorderPane. */
    @FXML private com.benesquivelmusic.daw.app.ui.inspector.InspectorDrawer inspectorDrawer;

    private final Button browserButton = new Button("Library");
    private final Button historyButton = new Button("History");

    /**
     * The in-memory project. {@code volatile} because it is reassigned on the FX
     * thread (init / open / restore) yet read off the FX thread by the §1.8
     * disk-scan {@code audioFormat} supplier on the scan virtual thread (story
     * 295); the {@code volatile} gives that background read a happens-before view
     * of each reassignment so a project switch is reflected on the next scan.
     */
    private volatile DawProject project;
    /** Where the installed-plugin registry persists (story 334); built once in {@link #initialize()}. */
    private InstalledPluginStore installedPluginStore;
    private PluginRegistry pluginRegistry;
    private ProjectManager projectManager;
    private UndoManager undoManager;
    private AudioEngine audioEngine;
    /** Story 314 — the one binding point handing the engine the live project. */
    private EngineBinder engineBinder;
    /**
     * Story 318 — the {@code MeterFeed} pulse drain over
     * {@code audioEngine.meteringTapBus()}; see {@link #meterFeed()}.
     */
    private MeterFeed meterFeed;
    private VisualizationPreferences visualizationPreferences;
    private com.benesquivelmusic.daw.app.ui.metering.AnalyzerFeeds analyzerFeeds;
    private VisibleMeterBinding levelMeterBinding;
    // Story 137: registry of per-track input-level monitors used by the
    // mixer's input-meter column and the arrangement-view clip indicator.
    private final InputLevelMonitorRegistry inputLevelMonitorRegistry = new InputLevelMonitorRegistry();
    private DefaultAudioEngineController audioEngineController;
    /**
     * Story 327 — the one subscription to
     * {@code audioEngineController.engineStateEvents()}, feeding the current
     * {@link #transportController}'s {@link TransportController#onEngineState}
     * on the FX thread ({@link EngineStateBridge}) with each
     * {@link EngineStateChange} as published — the state and the device the
     * controller watched at that transition; the bridge looks nothing up at
     * delivery. Story 338: in the same FX turn and first, the
     * {@link #deviceLossReactions} and then the {@link #engineHealthStatus}
     * get the change too. Built and subscribed in {@link #initialize()} right after
     * the controller is built, over the {@link #dispatcher()} of that
     * moment; cancelled by the window's disposal
     * ({@link #disposeWindowLifetime()}).
     */
    private EngineStateBridge engineStateBridge;
    /**
     * Story 338 — the {@link #engineStateBridge}'s first listener: what the
     * window does on the FX thread at a device loss, and the answer to
     * whether that loss rescued a take. Built with the bridge.
     */
    private DeviceLossReactions deviceLossReactions;
    /**
     * Story 338 — the engine's health as the status strip and the xrun log
     * show it: fed the engine-state changes by the {@link #engineStateBridge}
     * after the {@link #deviceLossReactions}, the latched engine fault by the
     * audio health drain ({@link #attachAudioHealthDrain}), and the xrun log
     * and the take's dropouts by the {@link #engineHealthFeed}. A field
     * initializer, so every window has one, built or reflected.
     */
    private final com.benesquivelmusic.daw.app.ui.status.EngineHealthStatus engineHealthStatus =
            new com.benesquivelmusic.daw.app.ui.status.EngineHealthStatus();
    /** Story 338 — the pulse participant that feeds {@link #engineHealthStatus} the xrun log. */
    private EngineHealthFeed engineHealthFeed;
    /** Removes {@link #engineHealthFeed}'s pulse participant; run by the window's disposal. */
    private Runnable engineHealthFeedRemoval;
    /** Story 338 — the xrun log, built when the Xruns cell first opens it. */
    private XrunLogDialog xrunLogDialog;
    /** Story 338 — the clock badge beside the transport status, built once in {@link #initialize()}. */
    private ClockStatusIndicator clockStatusIndicator;
    /** Undoes {@link #installClockStatusIndicator}; run by the window's disposal. */
    private Runnable clockStatusIndicatorDisposal;
    /** Per-track CPU budget enforcer wired into the engine (story 129 UI). */
    private com.benesquivelmusic.daw.core.audio.performance.TrackCpuBudgetEnforcer cpuBudgetEnforcer;
    /** UI binding that subscribes to enforcer events and surfaces badges/notifications. */
    private TrackBudgetUiBinding trackBudgetUiBinding;
    /**
     * Story 338, ruling E197 — {@link #cpuBudgetEnforcer}'s xrun log listener, which
     * {@link #engineHealthFeed}'s read asks for a due count; handed to the
     * {@link #cpuBudgetEnforcerRetirer} with its enforcer.
     */
    private ShedLogSubscriber cpuBudgetLogListener;
    /**
     * Story 338, ruling E203 — closes each replaced {@link #cpuBudgetEnforcer}
     * once the render thread can no longer be using it. Built in
     * {@link #initialize()} over the window's engine; its waiting enforcers are
     * closed by the window's disposal.
     */
    private CpuBudgetEnforcerRetirer cpuBudgetEnforcerRetirer;
    /** Removes {@link #cpuBudgetEnforcerRetirer}'s pulse participant; run by the window's disposal. */
    private Runnable cpuBudgetEnforcerRetirerRemoval;
    /** Cached settings model for transport-controller access to latency compensation toggle. */
    private SettingsModel settingsModel;
    private NotificationBar notificationBar;
    /**
     * The window's one {@link NotificationManager}, over {@link #notificationBar}:
     * built in {@link #initialize()} before the engine controller, and given to
     * every surface that takes a notification sink.
     */
    private NotificationBarSink windowNotifications;
    /**
     * Story 322 — the ONE session-level input device (§5.6 "Per-track input
     * device"), built by {@link #createSessionInputSelection()} over the
     * app-scoped settings and shared by the track-strip and track-creation
     * controllers (the input dialogs' preselection fallback) across project
     * rebuilds.
     */
    private SessionInputSelection sessionInputSelection;
    private Metronome metronome;
    private PluginInvocationSupervisor pluginSupervisor;
    private PluginFaultUiController pluginFaultUiController;

    /**
     * Story 187 — title-bar lock state badge mounted next to the project
     * name. Created in {@link #initialize()} and inserted into the status
     * bar HBox immediately after {@link #projectInfoLabel}; refreshed via
     * a {@link #lockIndicatorTimeline 5 s timer} and after every project
     * open / save so the user always sees lock state at a glance.
     */
    private LockStatusIndicator lockStatusIndicator;
    /** Periodic refresher for {@link #lockStatusIndicator} (5 s, per spec). */
    private Timeline lockIndicatorTimeline;

    private final ClipboardManager clipboardManager = new ClipboardManager();
    private final SelectionModel selectionModel = new SelectionModel();
    private final SessionInterchangeController sessionInterchangeController =
            new SessionInterchangeController();
    private final NotificationHistoryService notificationHistoryService =
            new NotificationHistoryService();

    private DawView activeView = DawView.ARRANGEMENT;
    private EditTool activeEditTool = EditTool.POINTER;
    private boolean snapEnabled = true;
    private GridResolution gridResolution = GridResolution.QUARTER;

    private TransportController transportController;
    private MetronomeController metronomeController;
    private ProjectLifecycleController projectLifecycleController;
    private ViewNavigationController viewNavigationController;
    private BrowserPanelController browserPanelController;
    private ToolbarAppearanceController toolbarAppearanceController;
    private TrackStripController trackStripController;
    private AnimationController animationController;
    private DawMenuBarController menuBarController;
    private PluginViewController pluginViewController;
    private final BuiltInPluginGraph builtInPluginGraph = new BuiltInPluginGraph(
            new com.benesquivelmusic.daw.core.mixer.ProcessorRegistry());
    private ClipEditController clipEditController;
    private RippleModeController rippleModeController;
    private TrackCreationController trackCreationController;
    private KeyboardShortcutController keyboardShortcutController;
    private HistoryPanelController historyPanelController;
    private AudioImportController audioImportController;
    private TempoEditController tempoEditController;

    // ── Story 293: view-model layer (Control Synchronization Design Book §4.3/§4.4) ──
    // The VMs make the controls reactive subscribers to the core model's neutral
    // change signals (stories 290-292), retiring the imperative update*/refresh*/sync*
    // methods. Rebuilt per project load by rebuildViewModels(); disposed by the window's disposal.
    private HistoryVM historyVM;
    private HistoryControlBinder historyBinder;
    private TransportVM transportVM;
    private ProjectVM projectVM;

    // ── Story 295: Session Status Strip + the ProjectOperationProgress model ──
    /** The single §5.5 source of project-status truth the strip binds to. */
    private com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress projectOperationProgress;
    /** The §4.4 status strip, mounted into {@link #bottomBar}. */
    private com.benesquivelmusic.daw.app.ui.status.SessionStatusStrip sessionStatusStrip;
    /** The §1.8 disk-space scan (30 s, virtual thread) feeding the model. */
    private com.benesquivelmusic.daw.app.ui.status.SessionStatusDiskScanner diskScanner;
    /** Story 331 — turns checkpoint outcomes and re-arms into the strip's checkpoint state. */
    private com.benesquivelmusic.daw.app.ui.status.CheckpointStatusListener checkpointStatus;
    /** Story 331 — detaches {@link #checkpointStatus} from the checkpoint manager; run by the window's disposal. */
    private Runnable checkpointStatusRemoval;
    /** Start of the current working session (since project open/new); §3.3, drives the Session cell elapsed. */
    private java.time.Instant sessionStartInstant;
    /** Disposers for the current VM generation (binders + VM unregistration); run on rebuild + hide. */
    private final java.util.List<Runnable> vmDisposers = new java.util.ArrayList<>();

    // ── Story 322: mixer control truth — the one intent path both surfaces bind through ──
    /**
     * The current per-project-generation {@link TrackControlWiring} (the live
     * {@code TrackChannelRegistry} + the {@code LinkedTrackCommandDispatcher}
     * sink over a {@code CoreTrackIntentHandler}) — Audio Engine Wiring Design
     * Book §2.10 / §5.6. Built by {@link #rebuildTrackControlWiring()} BEFORE the
     * strips of either surface exist (the init path and
     * {@link #handleProjectRebuild}); deliberately <em>not</em> in
     * {@link #vmDisposers}, because {@link #rebuildViewModels()} runs AFTER the
     * strips are built. Both surfaces hold {@code this::trackControlWiring}, a
     * live supplier, never the instance.
     */
    private TrackControlWiring trackControlWiring;
    private ToolbarStateStore toolbarStateStore;
    private KeyBindingManager keyBindingManager;
    private CommandPaletteView commandPaletteView;
    private WorkspaceManager workspaceManager;
    private DockManager dockManager;
    /**
     * Story 282 — Mission Control named-layout façade. Instantiated in
     * {@link #installLayoutManager()} after the dock manager is live so
     * the {@link com.benesquivelmusic.daw.app.ui.layout.LayoutManager.Host}
     * bridge can read / write {@link DockManager#captureJson()}.
     */
    private com.benesquivelmusic.daw.app.ui.layout.LayoutManager layoutManager;
    /**
     * Story 282 — observable manifest of every registered dockable panel,
     * rendered as the bottom-of-window manifest bar.
     */
    private com.benesquivelmusic.daw.app.ui.layout.DockManifestModel dockManifestModel;
    /** Floating windows currently owned by the dock host, keyed by panel id. */
    private final java.util.Map<String, Stage> floatingStages = new java.util.LinkedHashMap<>();

    /**
     * Panel ids that compete for the CENTER dock zone. Treated as a
     * single-selection slot by {@link #toggleCenterDockPanel(String)} —
     * only one is visible at a time while tabbed CENTER targets are
     * deferred.
     */
    private static final java.util.List<String> CENTER_ZONE_PANELS = java.util.List.of(
            DefaultWorkspaces.PANEL_ARRANGEMENT, DefaultWorkspaces.PANEL_MIXER,
            DefaultWorkspaces.PANEL_EDITOR, DefaultWorkspaces.PANEL_MASTERING);
    /**
     * Suppresses {@code DockManager.Host.onLayoutChanged} side-effects while
     * the dock manager is being seeded. Without this flag the initial
     * {@code register(mixer)} would fire a layout snapshot saying
     * "mixer visible in BOTTOM" and the host would call
     * {@code viewNavigationController.switchView(MIXER)} at startup —
     * stealing the centre slot from the arrangement view the user persisted.
     */
    private boolean dockHostReconciliationSuppressed = true;
    /**
     * Story 287 — {@code true} while a saved / built-in dock layout is being
     * applied via {@link DockManager#applyJson(String)}. The RIGHT-zone
     * telemetry panels float only on an <em>explicit</em> user action (the
     * Sound Wave Telemetry menu item or a manifest-bar click), never as a
     * side effect of {@code applyLayout} force-showing the panels an incoming
     * layout never mentioned — otherwise a floating telemetry window would
     * pop on every File → New / Open and built-in-layout load (the shipped
     * built-in layouts predate these panels).
     */
    private boolean applyingDockLayout = false;
    /**
     * Story 190 — Snapshot History Browser. Owns the data-only
     * SnapshotBrowserService and the lazy SnapshotBrowser dialog;
     * surfaces "File → Snapshots…" and "File → Create Checkpoint"
     * (Ctrl+Alt+S) into the application.
     */
    private SnapshotsController snapshotsController;
    /**
     * Story 100 — Track Templates and Channel-Strip Presets. Owns the
     * {@code TrackTemplateStore} (under {@code ~/.daw/templates} and
     * {@code .../presets}) and routes Save/Apply/Manage menu actions
     * through the undo manager so user-facing workflows are reversible.
     */
    private TrackTemplateController trackTemplateController;
    /**
     * Story 035 — Track Freeze and Unfreeze for CPU Management. Wires
     * the per-track ❄ snowflake glyph, the Tracks menu freeze entries,
     * the right-click context menus, and the modeless task-progress
     * indicator that appears during the offline render.
     */
    private TrackFreezeController trackFreezeController;
    /**
     * Story 191 / 308 / 335 — Checkpoint retention. Delivers the persisted
     * retention policy to the CheckpointManager at startup and on the
     * Settings ▸ Backups Apply (applied to the open project's checkpoints/
     * after its next checkpoint) and saves it to
     * {@code ~/.daw/backup-retention.json}. The Edit-menu entry deep-links
     * into Settings ▸ Backups.
     */
    private BackupRetentionController backupRetentionController;
    /**
     * Story 175 — Atmos A/B comparison view. Created on demand when the
     * user opens "QC → Immersive A/B…" and disposed when the window is
     * closed.
     */
    private com.benesquivelmusic.daw.app.ui.spatial.AtmosAbView atmosAbView;
    /** The floating window hosting {@link #atmosAbView}. */
    private Stage atmosAbStage;

    /**
     * Story 186 — Offline Render Queue (singleton, scoped to the app
     * lifetime — the queue is a tool, not a project state, so it
     * survives project changes). Lazily composed on first use; persisted
     * on shutdown via {@code RenderQueuePersistence}.
     */
    private RenderQueue renderQueue;
    /** Floating window hosting the {@link com.benesquivelmusic.daw.app.ui.export.RenderQueueView}. */
    private Stage renderQueueStage;
    /** The current view (re-created if the user closes its window). */
    private com.benesquivelmusic.daw.app.ui.export.RenderQueueView renderQueueView;

    private ArrangementCanvas arrangementCanvas;
    /**
     * The window's one store of clip waveform peaks (342-R21), shared by the
     * arrangement and the Editor; created on first use by {@link #peakCache()}.
     */
    private PeakCache peakCache;
    /** Feeds the Editor's Audio Waveform panel from the focused clip (342-R7). */
    private EditorWaveformFeed editorWaveformFeed;
    private ClipInteractionController clipInteractionController;
    private TimelineRuler timelineRuler;
    // ── Story 287 — dockable analyzer displays ──────────────────────────────
    // MASTER_CHAIN feeds spectrum, waveform, loudness and correlation; tuner follows
    // an armed channel. Peak/RMS remains MASTER_OUT. Dock visibility owns attachments.
    private SpectrumDisplay spectrumDisplay;
    private LevelMeterDisplay levelMeterDisplay;
    private com.benesquivelmusic.daw.app.ui.display.WaveformDisplay waveformDisplay;
    private com.benesquivelmusic.daw.app.ui.display.LoudnessDisplay loudnessDisplay;
    private com.benesquivelmusic.daw.app.ui.display.CorrelationDisplay correlationDisplay;
    private com.benesquivelmusic.daw.app.ui.display.TunerDisplay tunerDisplay;
    /** The six BOTTOM-zone analyzer adapters, keyed by dock id (story 287). */
    private final java.util.Map<String, com.benesquivelmusic.daw.app.ui.display.DockableVisualizationPanel>
            vizDockables = new java.util.LinkedHashMap<>();
    /**
     * Session Manager dock (Project Manager Design Book §4.3) — the durable,
     * named session history surfaced on the RIGHT edge. Populated on project
     * open from {@link com.benesquivelmusic.daw.core.session.SessionManager}.
     */
    private SessionManagerDock sessionManagerDock;
    /**
     * Single shared {@link com.benesquivelmusic.daw.core.session.SessionManager}
     * instance — reused across project opens to avoid constructing a new store on
     * every history refresh.
     */
    private final com.benesquivelmusic.daw.core.session.SessionManager sessionManager;

    public MainController() {
        this(new com.benesquivelmusic.daw.core.session.SessionManager());
    }

    MainController(com.benesquivelmusic.daw.core.session.SessionManager sessionManager) {
        this.sessionManager = java.util.Objects.requireNonNull(sessionManager);
    }

    /**
     * The currently open {@link com.benesquivelmusic.daw.core.session.WorkingSession};
     * {@code null} until the first project with an on-disk directory is loaded.
     * Written and read on the FX thread only (set inside {@code postFx}).
     */
    private com.benesquivelmusic.daw.core.session.WorkingSession activeSession;
    /**
     * The project directory that owns {@link #activeSession}.
     * Written and read on the FX thread only (set inside {@code postFx}).
     */
    private java.nio.file.Path activeSessionProjectDir;
    /**
     * Story 298 — owns the per-project write-ahead-journal lifecycle (writer +
     * event recorder + checkpoint rotation listener + telemetry → status model).
     * Constructed in {@link #createSessionStatusStrip()} (where the checkpoint
     * manager and status model are reachable), reads the live {@link #activeSession}
     * to seal it, and is reachable from {@link ProjectLifecycleController} via the
     * journal-open hook.
     */
    private com.benesquivelmusic.daw.app.ui.status.ProjectJournalCoordinator projectJournalCoordinator;
    /**
     * Story 333 — the working session {@link #refreshSessionManager} is opening
     * off the FX thread, or {@code null}: recorded before its worker starts,
     * completed once the session is open, so a journal end prepared before
     * the open reached the FX thread still folds the segments into it. FX
     * thread.
     */
    private SessionJournalEnding.SessionOpening sessionOpening;
    /**
     * Story 333 — the shared tail of every close of the open folder: the
     * closing checkpoint, the journal's end and the release
     * ({@link #createSaveAsFlow()}); Save As closes the folder it copied
     * through it.
     */
    private ProjectFolderCloser projectFolderCloser;
    /**
     * Story 333 — File ▸ Save As… ({@link #createSaveAsFlow()}), installed on
     * the lifecycle controller.
     */
    private SaveAsFlow saveAsFlow;
    /**
     * Story 333 — the App-Exit Protocol (Persistence Integrity book §4.8,
     * §5.4): every close of the open project goes through it — the window's
     * close box, File ▸ Exit and File ▸ Close Project, from the menu, their
     * shortcuts or the palette (Control Synchronization book §2.8). Built by
     * {@link #createExitCoordinator()}; installed on the window by
     * {@link #installPrimaryStage}. FX thread.
     */
    private ExitCoordinator exitCoordinator;
    /** Story 333 — the primary stage, remembered by {@link #installPrimaryStage}. FX thread. */
    private Stage primaryStage;
    /**
     * Story 333 — the hand-off of the window's disposal
     * ({@link #disposeWindowLifetime()}) once it started: the disposal runs
     * once. FX thread.
     */
    private java.util.concurrent.CompletionStage<Void> windowLifetimeDisposal;
    /**
     * Story 333 — whether the window's lifetime has begun ending: set by
     * {@link #disposeWindowLifetime()} before any of its steps runs, and
     * never cleared. Read by the autosave's capture gate
     * ({@link #autosaveCaptureAllowed()}). FX thread.
     */
    private boolean windowLifetimeEnding;
    /**
     * Story 287 — single eager {@link TelemetryView}. Its
     * {@code getSetupPanel()} is registered as {@code PANEL_TELEMETRY} and
     * the whole view is the mounted node for both {@code PANEL_TELEMETRY}
     * and {@code PANEL_ROOM_3D} (they are the two faces of one plugin
     * view; see {@code resolveNode}). Constructed in {@link #installDockManager()}.
     */
    private TelemetryView telemetryView;
    /** Bottom dock strip hosting visible BOTTOM-zone analyzer panels (story 287). */
    private javafx.scene.layout.HBox vizBottomStrip;
    /** RIGHT-zone dock host for the telemetry view, alongside the inspector (story 287). */
    private javafx.scene.layout.HBox rightDockHost;

    /** Contextual help registry — loads markdown topics from {@code resources/help/}. */
    private final HelpRegistry helpRegistry = HelpRegistry.loadDefault();
    private static final String HELP_WINDOW_LISTENER_KEY = "help.windowListenerInstalled";
    /** Right-side overlay displaying the active help topic; lazily created with the scene. */
    private HelpOverlay helpOverlay;
    /** Bottom Quick Help bar — toggled with {@code Shift+F1}. */
    private QuickHelpBar quickHelpBar;
    /** F1 / Shift+F1 key handler installed on the primary scene. */
    private HelpKeyHandler helpKeyHandler;

    /**
     * Story 289 — the single FX-thread marshalling seam (Control
     * Synchronization Design Book §4.5). Injected by {@code DawApplication}
     * via {@link #setFxDispatcher(FxDispatcher)} immediately after
     * {@code FXMLLoader.load()} returns, because the {@code fx:controller} is
     * instantiated by FXML through a no-arg constructor and so cannot be
     * constructor-injected. {@code DawApplication} installs the same instance
     * as the {@link FxDispatcher#getDefault() app-scoped default} before the
     * FXML loads, so {@link #dispatcher()} resolves it even for the brief
     * window during {@link #initialize()} before the setter has run.
     */
    private FxDispatcher fxDispatcher;

    /**
     * Story 336 — the failure funnel, injected by {@code DawApplication} through
     * {@link #attachFailureFunnel(FailureFunnel)} right after the dispatcher:
     * Help ▸ Open Log Folder opens its log folder. {@code null} until then,
     * and in a pure-unit context.
     */
    private FailureFunnel failureFunnel;

    /**
     * Story 337 (ruling E42) — the audio health drain over the window engine's
     * health record, a pulse participant of the window's dispatcher: built by
     * {@link #attachFailureFunnel(FailureFunnel)} once the toasts are armed,
     * removed by the window's disposal ({@link #disposeWindowLifetime()}).
     * {@code null} before, after, and in a context with no engine. FX thread.
     */
    private AudioHealthDrain audioHealthDrain;
    /** Story 337 — removes {@link #audioHealthDrain}'s pulse participant; {@code null} while none is registered. */
    private Runnable audioHealthDrainRemoval;

    /**
     * The thread {@link #restartAudioEngine(SettingsModel, AudioEngineController, BooleanSupplier, Runnable)}
     * restarts on.
     */
    static final String RESTART_AUDIO_ENGINE_THREAD = "daw-audio-engine-restart";

    /**
     * Injects the application's {@link FxDispatcher}. Set once at app init by
     * the composition root (see {@link #fxDispatcher}); never reassigned at
     * runtime.
     *
     * @param dispatcher the marshalling seam; must not be {@code null}
     */
    public void setFxDispatcher(FxDispatcher dispatcher) {
        this.fxDispatcher = java.util.Objects.requireNonNull(dispatcher, "dispatcher");
        // Story 334 (studio-engineer rulings E9, G4, G19) — the one startup
        // notification of the installed-plugin registry, shown once its restore
        // (started in initialize()) has checked every entry. Null only in a
        // pure-unit context that never ran initialize().
        if (pluginRegistry != null) {
            pluginRegistry.restore().thenAccept(report -> FxDispatcher.runOnFx(fxDispatcher,
                    () -> announceRegistryRestore(report)));
        }
    }

    /**
     * Story 336 (Failure Surfacing book §6.4) — injects the failure funnel and arms its toasts: a
     * failure the funnel surfaces is from now on a toast (ERROR, or since
     * story 337 WARNING for a first real-time or isolated-consumer notice) in this
     * window's notification bar, with its entry in the inspector's
     * Notifications history, and what failed before is shown once, now. Set
     * once at app init by the composition root, right after
     * {@link #setFxDispatcher(FxDispatcher)} and before the window shows. With
     * no notification bar or dispatcher — a context that never ran
     * {@link #initialize()} — the toasts stay off and failures are logged
     * only, and one WARNING says so. FX thread.
     *
     * <p>Story 337 (ruling E42): once the toasts are armed, the window's
     * audio health drain joins the dispatcher's pulse
     * ({@link #attachAudioHealthDrain}), so what the engine's real-time
     * threads record reaches this window's notifications.</p>
     *
     * <p>Set once: a second call is refused before anything is touched, so
     * the window keeps its one drain and the engine's history is reported
     * once (story 337, ruling E73).</p>
     *
     * @param funnel the installed failure funnel; must not be {@code null}
     * @throws IllegalStateException if a funnel is already attached
     */
    public void attachFailureFunnel(FailureFunnel funnel) {
        Objects.requireNonNull(funnel, "funnel must not be null");
        if (failureFunnel != null) {
            throw new IllegalStateException("The failure funnel is already attached to this window: one audio health"
                    + " drain reports the engine's record once, for the window's life");
        }
        this.failureFunnel = funnel;
        if (notificationBar == null || fxDispatcher == null) {
            LOG.warning("The window has no notification bar or FX dispatcher yet, so failure toasts stay off;"
                    + " failures are logged only");
            return;
        }
        funnel.armToasts(fxDispatcher, notificationBar);
        attachAudioHealthDrain(funnel);
    }

    /**
     * Story 337 (ruling E42) — registers the audio health drain over the
     * window engine's health record as a pulse participant of the window's
     * dispatcher; its baselines start at zero, so what the engine recorded
     * before is reported on the first frame. The drain is built once and
     * lives until the window's disposal ({@link #attachFailureFunnel} is
     * set-once), which is why its zero baselines report the record's history
     * exactly once (story 337, rulings E42 and E73). A context with no engine
     * — one that never ran {@link #initialize()} — has nothing to drain. FX
     * thread.
     *
     * @param funnel the armed failure funnel
     */
    private void attachAudioHealthDrain(FailureFunnel funnel) {
        if (audioEngine == null) {
            return;
        }
        audioHealthDrain = new AudioHealthDrain(new AudioHealthDrain.Collaborators(audioEngine.audioHealth(),
                funnel, System::nanoTime, InstantSource.system(), this::audioDeviceDisplayName,
                () -> restartAudioEngine(), new AudioHealthDrain.HaltResponse() {
                    @Override
                    public HaltContext stopTransportForHalt() {
                        return stopTransportForEngineHalt();
                    }

                    @Override
                    public boolean closeStreamForHalt() {
                        return closeStreamForEngineHalt();
                    }

                    @Override
                    public boolean retryCloseStreamForHalt() {
                        return retryCloseStreamForEngineHalt();
                    }
                }));
        engineHealthStatus.bindEngineFault(audioHealthDrain.engineFaultProperty());
        audioHealthDrainRemoval = fxDispatcher.addPulseParticipant(audioHealthDrain::pulse);
    }

    /**
     * Story 337 — the window's audio health drain, for story 338's engine
     * state cell ({@link AudioHealthDrain#engineFaultProperty()}).
     *
     * @return the drain, while one is attached
     */
    Optional<AudioHealthDrain> audioHealthDrain() {
        return Optional.ofNullable(audioHealthDrain);
    }

    /**
     * Story 338 — the window's engine-health model, which the status strip's
     * Engine and Xruns cells and the xrun log show.
     *
     * @return the model
     */
    com.benesquivelmusic.daw.app.ui.status.EngineHealthStatus engineHealthStatus() {
        return engineHealthStatus;
    }

    /**
     * The device an audio notice names (story 337, ruling E45 {@code {device}}):
     * the open stream's device, else its backend, else the installed
     * provision's first backend — read from the engine, which takes no lock
     * for any of them, so the drain's frame never waits on the controller's
     * monitor while a restart reconfigures. A device with no name to show is
     * passed over as a blank one is ({@link DeviceNames#audioNoticeDevice},
     * ruling E128). FX thread.
     */
    private String audioDeviceDisplayName() {
        AudioEngine engine = audioEngine;
        if (engine == null) {
            return "";
        }
        com.benesquivelmusic.daw.core.audio.StreamingProvision provision = engine.getStreamingProvision();
        return DeviceNames.audioNoticeDevice(engine.openStreamDevice(), engine.openStreamBackendName(),
                Optional.ofNullable(provision).map(installed -> installed.firstRung().backend().name()));
    }

    /**
     * Story 337, ruling E11 step 1 — after the render drive halted: the
     * transport's normal Stop when it is rolling or a take is in flight, so
     * the take ends through its normal finalization and keeps what it
     * captured; it also ends a post-roll at once
     * ({@link TransportController#stopForEngineHalt()}, story 337, ruling
     * E67), because no tail can play on a dead drive. The Stop closes no
     * stream; the halt's own close follows. The transport answers what its
     * Stop did, which picks the notice's context sentence (story 337, ruling
     * E101). FX thread.
     *
     * <p>Only while the open stream's render drive is the drive that halted
     * itself ({@link AudioEngine#isRenderDriveHalted()}): a halt whose stream
     * was already reaped and reopened by Play, replaced by a restart or a
     * reopen, paused, closed, or is being reopened on another thread, stops
     * nothing, touches no take, and answers
     * {@link HaltContext#STREAM_REPLACED} (story 337, rulings E69, E70 and
     * E72).</p>
     *
     * @return what the halt's Stop did, or {@link HaltContext#STREAM_REPLACED}
     */
    private HaltContext stopTransportForEngineHalt() {
        AudioEngine engine = audioEngine;
        if (engine == null || !engine.isRenderDriveHalted()) {
            return HaltContext.STREAM_REPLACED;
        }
        TransportController transport = transportController;
        if (transport == null || project == null) {
            return HaltContext.IDLE;
        }
        return transport.stopForEngineHalt();
    }

    /**
     * Story 337, ruling E11 step 2 — closes the halted stream once the take
     * allows it ({@link TransportController#closeStreamAfterEngineHalt()}),
     * only while the open stream's render drive is the drive that halted
     * itself ({@link AudioEngine#isRenderDriveHalted()}): a stream reaped and
     * reopened by Play (story 337, ruling E10), replaced by a restart or a
     * reopen, paused or closed since the halt is left alone, and nothing more
     * is owed (story 337, ruling E69). FX thread; never waits for the
     * engine's lifecycle lock.
     *
     * @return {@code true} when nothing more is owed
     */
    private boolean closeStreamForEngineHalt() {
        AudioEngine engine = audioEngine;
        if (engine == null || !engine.isRenderDriveHalted()) {
            return true;
        }
        TransportController transport = transportController;
        return transport == null || transport.closeStreamAfterEngineHalt();
    }

    /**
     * Story 337, ruling E66 — a later frame's retry of the halted stream's
     * close ({@link TransportController#retryCloseStreamAfterEngineHalt()}),
     * which only asks whether the take still defers it, so a retry never
     * restarts a failed input cleanup or repeats its toast. Only while the
     * open stream's render drive is still the drive that halted itself, as in
     * {@link #closeStreamForEngineHalt()} (story 337, ruling E69). FX thread;
     * never waits for the engine's lifecycle lock.
     *
     * @return {@code true} when nothing more is owed
     */
    private boolean retryCloseStreamForEngineHalt() {
        AudioEngine engine = audioEngine;
        if (engine == null || !engine.isRenderDriveHalted()) {
            return true;
        }
        TransportController transport = transportController;
        return transport == null || transport.retryCloseStreamAfterEngineHalt();
    }

    /**
     * Shows what the installed-plugin registry's startup restore has to tell
     * the engineer — at most one WARNING per startup, with a
     * {@code Manage Plugins…} action (studio-engineer rulings E9 and G4).
     */
    private void announceRegistryRestore(RestoreReport report) {
        if (notificationBar == null) {
            return;
        }
        missingPluginsMessage(report).ifPresent(message -> notificationBar.show(NotificationLevel.WARNING, message,
                PluginText.text("pluginRegistry.startupMissing.action"), this::onManagePlugins));
    }

    /**
     * The words of the installed-plugin registry's one startup notification
     * (studio-engineer rulings E9 and G4): the applicable sentences in this
     * order, joined by one space — the list could not be read (which always
     * stands alone: such a list has no entries), entries could not be read and
     * were removed, entries did not load and stay listed as Missing. When the
     * read could not keep the copy of the list it owed, the first two say so
     * and that the list is left as it is, never that a copy was kept
     * ({@code .notCopied}; ruling-3 Q2, finding A2). Package-private +
     * {@code static} for tests.
     *
     * @param report what the startup restore found
     * @return the notification's text; empty when there is nothing to tell
     */
    static Optional<String> missingPluginsMessage(RestoreReport report) {
        Objects.requireNonNull(report, "report must not be null");
        List<String> sentences = new ArrayList<>(3);
        boolean copyKept = !report.listCopyOwed();
        if (report.listUnreadable()) {
            sentences.add(PluginText.text(copyKept ? "pluginRegistry.startupUnreadable"
                    : "pluginRegistry.startupUnreadable.notCopied"));
        }
        if (report.removedEntries() > 0) {
            sentences.add(PluginText.text(copyKept ? "pluginRegistry.startupRemoved"
                    : "pluginRegistry.startupRemoved.notCopied", report.removedEntries(),
                    Integer.toString(report.removedEntries())));
        }
        int missing = report.missing().size();
        if (missing > 0) {
            sentences.add(PluginText.text("pluginRegistry.startupMissing", missing, Integer.toString(missing)));
        }
        return sentences.isEmpty() ? Optional.empty() : Optional.of(String.join(" ", sentences));
    }

    /**
     * Shows that the list of installed plugins could not be saved (studio
     * ruling G5) — once per session, which the store guarantees, with no
     * action.
     */
    private void announceRegistrySaveFailure() {
        if (notificationBar != null) {
            notificationBar.show(NotificationLevel.WARNING, PluginText.text("pluginRegistry.saveFailed"));
        }
    }

    /**
     * Resolves the marshalling seam: the injected instance if present,
     * otherwise the {@link FxDispatcher#getDefault() app-scoped default}. The
     * fallback keeps the few listeners wired in {@link #initialize()} (which
     * runs <em>during</em> {@code FXMLLoader.load()}, before the setter) safe
     * even if they were ever to fire before injection — the production default
     * is installed before the FXML loads. Returns {@code null} only in a
     * pure-unit context that installed no dispatcher.
     *
     * @return the seam, or {@code null} if none is available
     */
    private FxDispatcher dispatcher() {
        return fxDispatcher != null ? fxDispatcher : FxDispatcher.getDefault();
    }

    /**
     * Story 318 — the FX-pulse drain every level meter subscribes through
     * (Audio Engine Wiring Design Book §4.3). Created beside the engine and
     * binder in {@link #initialize()}; the view wiring ({@code MixerView.
     * setMeterFeed}, {@code PerformanceStageView.bindMeters}) reads it from
     * here. {@code null} only in a pure-unit context with no dispatcher.
     *
     * @return the feed, or {@code null}
     */
    MeterFeed meterFeed() {
        return meterFeed;
    }

    /**
     * Posts {@code work} to the FX thread through the {@link #fxDispatcher
     * injected seam} when present, else the {@link FxDispatcher#getDefault()
     * app-scoped default} (and a bare {@code runLater} when neither is
     * installed). This is the same null-tolerant hop the other UI controllers
     * use via {@code FxDispatcher.runOnFx(...)}; a listener wired in
     * {@link #initialize()} that fired before {@link #setFxDispatcher} (or in a
     * pure-unit context with no dispatcher at all) therefore never dereferences
     * a null seam, where {@code dispatcher().onFx(...)} would have thrown.
     */
    private void postFx(Runnable work) {
        FxDispatcher.runOnFx(fxDispatcher, work);
    }

    /**
     * Story 322 — (re)builds the mixer-control wiring for the current project
     * generation: a live {@code TrackChannelRegistry} over {@link #project}
     * (with the app's {@link #dispatcher()} and {@link #meterFeed()}), a
     * {@code CoreTrackIntentHandler} and the {@code LinkedTrackCommandDispatcher}
     * sink behind {@link #projectActionsAllowed()}, so a track or mixer intent
     * raised while it says no changes nothing, whatever raised it
     * (PR #989 review 5711460812). The previous generation is disposed first (its own lifecycle,
     * separate from {@link #vmDisposers} — see {@link #trackControlWiring}).
     * Must run BEFORE {@link #createViewNavigationController()} /
     * {@link #createTrackStripController()} on the init path and as the FIRST
     * statement of {@link #handleProjectRebuild()}, so every strip of
     * both surfaces binds through the fresh generation. A pure-unit context
     * with no dispatcher leaves it {@code null}; the {@code MixerView} then owns
     * a standalone wiring.
     */
    private void rebuildTrackControlWiring() {
        if (trackControlWiring != null) {
            trackControlWiring.dispose();
            trackControlWiring = null;
        }
        FxDispatcher disp = dispatcher();
        if (disp != null) {
            trackControlWiring = TrackControlWiring.standalone(project, disp, meterFeed(), audioEngine,
                    message -> notificationBar.show(NotificationLevel.ERROR, message), this::projectActionsAllowed);
        }
    }

    /**
     * The live accessor both surfaces receive as a {@code Supplier}
     * ({@code this::trackControlWiring}) — resolves the CURRENT generation on
     * every call.
     *
     * @return the current wiring, or {@code null} in a pure-unit context
     */
    TrackControlWiring trackControlWiring() {
        return trackControlWiring;
    }

    /**
     * Story 293 — (re)builds the view-model layer and binds the controls to it,
     * retiring the imperative {@code update*}/{@code refresh*}/{@code sync*}
     * methods (Control Synchronization Design Book §4.3/§4.4, §5.7). Invoked at
     * startup and after every project load / new — the project, transport and
     * undo manager are all swapped then — so the controls always observe the live
     * model. The previous generation of VMs and binders is disposed first, so
     * nothing leaks across loads (javafx-application-design §3/§4/§11).
     */
    private void rebuildViewModels() {
        for (Runnable disposer : vmDisposers) {
            disposer.run();
        }
        vmDisposers.clear();

        // Story 314 — the engine binds the live project here, between epochs:
        // epoch-N consumers are disposed above, the VMs below are re-created
        // against the same live references the engine now renders.
        engineBinder.bind(project);

        // Story 315 — the ruler is built once (createArrangementCanvas) but the
        // project's Transport is swapped every load; rebind so its loop
        // gestures and tempo display target the LIVE transport, not the dead
        // project's (the story-314 epoch rule applied to the ruler).
        if (timelineRuler != null) {
            timelineRuler.rebind(project.getTransport());
            // Story 328 — the punch region is PROJECT-rate frames (the rate the
            // capture gate and CoreTransportIntentHandler.beatsToFrames use), so
            // the ruler's frames→beats conversion follows the NEW project's
            // format — never audioEngine.getFormat() (book §5.6).
            timelineRuler.setSampleRate(project.getFormat().sampleRate());
        }

        // Story 315 — seed the fresh project's transport from the story-305
        // settings catalogue preference: a new Transport defaults to true, so
        // a persisted "off" would silently revert on every project load.
        if (settingsModel != null) {
            project.getTransport().setReturnToStartOnStop(
                    settingsModel.isReturnToStartOnStop());
        }

        FxDispatcher disp = dispatcher();

        // Project — the name cells track ProjectVM.name; the arrangement placeholder +
        // canvas track ProjectVM.tracks (§4.3, replacing updateProjectInfo() and
        // updateArrangementPlaceholder()). Format/lock/checkpoint are not ProjectVM
        // facts (no producer; a Non-Goal to add) and stay imperative.
        projectVM = new ProjectVM(project, disp);
        vmDisposers.add(projectVM::dispose);
        applyProjectInfoLabels();
        javafx.beans.value.ChangeListener<String> projectNameListener =
                (obs, was, now) -> applyProjectInfoLabels();
        projectVM.nameProperty().addListener(projectNameListener);
        vmDisposers.add(() -> projectVM.nameProperty().removeListener(projectNameListener));
        // Seed + bind together: the placeholder visibility AND the arrangement
        // canvas both follow ProjectVM.tracks. A freshly built VM seeds its backing
        // list *before* this listener is attached, so the listener does NOT fire on
        // a project load — apply once explicitly here, or the canvas keeps rendering
        // the previous project's tracks after File→Open / snapshot-restore (story
        // 293 review #1). Seed and listener share one Runnable so they can't drift.
        Runnable applyTracksToCanvas = () -> {
            if (arrangementPlaceholder != null) {
                arrangementPlaceholder.setVisible(projectVM.getTracks().isEmpty());
            }
            repaintArrangementCanvas();
        };
        applyTracksToCanvas.run();
        bindArrangementViewport();
        javafx.beans.InvalidationListener projectTracksListener = obs -> applyTracksToCanvas.run();
        projectVM.getTracks().addListener(projectTracksListener);
        vmDisposers.add(() -> projectVM.getTracks().removeListener(projectTracksListener));

        // Dirty — the single dirty bit (§1.2, §7). ProjectVM.dirty mirrors
        // DawProject.isDirty(), now the one source: every former projectDirty=true
        // poke routes through DawProject.markDirty(), and New/Open/Save clear it via
        // markClean(). The Save action derives its enablement from it (§6.9
        // "derive, don't poke"); re-sync the menu when dirty flips so Save
        // enables/disables reactively rather than on the next unrelated sync.
        // The mirror updates synchronously for FX-thread edits (ProjectVM's inline
        // fast-path), so an explicit syncMenuStateIfPresent() right after markDirty()
        // already reads the new value, and a Save read stays consistent with the
        // project-close gate's dirty read within the same pulse.
        javafx.beans.value.ChangeListener<Boolean> projectDirtyListener =
                (obs, was, now) -> syncMenuStateIfPresent();
        projectVM.dirtyProperty().addListener(projectDirtyListener);
        vmDisposers.add(() -> projectVM.dirtyProperty().removeListener(projectDirtyListener));

        // Transport (story 315 — the command layer is ADOPTED, per the book's
        // Stage-2 adopt-or-retire decision): the four transport buttons bind
        // through the canonical TransportControlBinder and raise story-290
        // TransportCommands into dispatchTransportCommand(), which executes them
        // against the production handler (the current TransportController). Their
        // :active pseudo-classes are pure functions of TransportVM — no
        // imperative sync (syncLoopButtonState is gone), so a loop defined from
        // the ruler lights the Loop button through the same binding. The tempo
        // label binds TransportVM.tempo (§4.3) and the time display binds the
        // beats→time projection of TransportVM.playhead (one clock — §2.3;
        // TimeTickerAnimator is deleted). The playhead/loop/ruler overlays are
        // read from the VM by the per-frame tickArrangementOverlays() (the ruler
        // grid has no discrete trigger).
        transportVM = new TransportVM(project.getTransport(), disp);
        if (transportController != null) {
            transportVM.bindRecordState(transportController.recordCoordinator().stateProperty(),
                    transportController.recordCoordinator().recordAvailableProperty());
        }
        vmDisposers.add(transportVM::dispose);
        TransportControlBinder transportBinder =
                new TransportControlBinder(transportVM, this::dispatchTransportCommand);
        transportBinder.bindPlay(playButton);
        transportBinder.bindStop(stopButton);
        transportBinder.bindRecord(recordButton);
        transportBinder.bindLoop(loopButton);
        transportBinder.bindLoopRecord(loopRecordButton);
        transportBinder.bindTempoLabel(tempoLabel);
        transportBinder.bindTimeDisplay(timeDisplay);
        vmDisposers.add(transportBinder::dispose);
        // Story 342 (342-R1) — the arrangement reads the tempo at paint; a tempo
        // change re-windows every waveform and envelope even with no other repaint.
        TransportVM tempoSource = transportVM;
        javafx.beans.value.ChangeListener<Number> tempoRepaint = (_, _, _) -> repaintArrangementCanvas();
        tempoSource.tempoProperty().addListener(tempoRepaint);
        vmDisposers.add(() -> tempoSource.tempoProperty().removeListener(tempoRepaint));
        // 342-R7 — change-driven, so the Editor's cursor survives the per-frame tick's retirement (story 347).
        javafx.beans.value.ChangeListener<Number> editorCursor = (_, _, _) -> {
            if (editorWaveformFeed != null) editorWaveformFeed.syncCursor();
        };
        tempoSource.playheadProperty().addListener(editorCursor);
        vmDisposers.add(() -> tempoSource.playheadProperty().removeListener(editorCursor));

        // History (undo/redo) — §6.9; replaces updateUndoRedoState()'s button poke.
        // HistoryVM re-registers on the (swapped) undo manager, so the buttons stay
        // correct across project loads — the binder owns disable + tooltip + action.
        historyVM = new HistoryVM(undoManager, disp);
        vmDisposers.add(historyVM::dispose);
        historyBinder = new HistoryControlBinder(historyVM, this::dispatchHistoryCommand);
        historyBinder.bindUndoButton(undoButton);
        historyBinder.bindRedoButton(redoButton);
        vmDisposers.add(historyBinder::dispose);

        // One dirty path for every undoable edit (PR #984 review): an execute,
        // undo, redo or history jump on this generation's manager marks this
        // generation's project dirty, whichever surface ran it (canvas, mixer,
        // history panel, menu). MIDI editor edits are not yet undo-tracked,
        // dirty-marking or persisted (stories 330 and 355). Only a clear of
        // either stack (UndoManager.clear / clearRedoStack) does not. A trim at the history
        // cap happens only inside execute(), redo() or a forward history jump,
        // each of which reports a mutating change (EXECUTED, REDONE, JUMPED)
        // and so marks dirty.
        // Attached here, beside HistoryVM, so every generation (startup, New,
        // Open, import, recovery, archive open, snapshot restore — each installs
        // a FRESH manager and then rebuilds) re-attaches it to the fresh manager
        // and project, and the old manager is released.
        UndoHistoryDirtyBinder dirtyBinder = new UndoHistoryDirtyBinder(undoManager, project);
        vmDisposers.add(dirtyBinder::dispose);
        // Menu enablement + arrangement repaint on every history change — the
        // ONE owner per generation (PR #984 review). It used to be split: a
        // listener initialize() registered covered the first generation (and
        // stayed registered on that discarded manager after the first Open /
        // New — a leak, not a dead sync), and HistoryPanelController.rebuild()
        // covered every later generation. Adding this copy beside the latter
        // ran the sync twice per history change from the first Open / New on,
        // so both older registrations are gone. Registered after the dirty
        // binder so a menu sync reads the bit it just set; the manager is
        // captured so the disposer detaches from this generation's.
        UndoManager syncedUndoManager = undoManager;
        com.benesquivelmusic.daw.core.undo.UndoHistoryListener menuAndCanvasSync = (_, _) -> {
            if (javafx.application.Platform.isFxApplicationThread()) {
                syncMenuStateIfPresent();
                repaintArrangementCanvas();
            } else {
                postFx(() -> {
                    syncMenuStateIfPresent();
                    repaintArrangementCanvas();
                });
            }
        };
        syncedUndoManager.addHistoryListener(menuAndCanvasSync);
        vmDisposers.add(() -> syncedUndoManager.removeHistoryListener(menuAndCanvasSync));

        // Menu enablement (§6.9) — sync once here, AFTER the VMs are (re)built, so
        // the Save action's `projectVM.isDirty()` supplier reads the FRESH VM. The
        // dirty listener above only fires on a later flip, never on the seeded
        // value (the same reason applyTracksToCanvas.run() seeds the canvas
        // explicitly above). Both callers previously synced the menu BEFORE this
        // rebuild — against the stale outgoing VM — which left Save enablement one
        // project-load behind after Open / New / snapshot-restore.
        syncMenuStateIfPresent();

        // Story 295 — (re)publish the facts the Session Status Strip binds to for
        // this VM generation: bind the model's dirty bit to the FRESH ProjectVM,
        // start a new working session, and seed schema / lock / session /
        // next-checkpoint. Done AFTER the VMs are rebuilt so the dirty bind
        // targets the live ProjectVM (mirrors syncMenuStateIfPresent above).
        sessionStartInstant = java.time.Instant.now();
        publishProjectStatusToModel();
    }

    /** Routes an undo/redo intent (button, menu, or shortcut) to the existing handlers (§2.8). */
    private void dispatchHistoryCommand(HistoryCommand command) {
        if (!projectActionsAllowed()) return;
        switch (command) {
            case UndoCommand _ -> onUndo();
            case RedoCommand _ -> onRedo();
        }
    }

    /**
     * Story 315 — the single transport-gesture path (§2.8): toolbar buttons
     * (via the binder), keyboard shortcuts, and the Performance Stage all
     * raise story-290 {@link TransportCommand}s here, executed against the
     * production handler. The {@code transportController} field is read at
     * dispatch time — it is rebuilt on every project load, so a command
     * always reaches the CURRENT epoch's handler.
     */
    private void dispatchTransportCommand(TransportCommand command) {
        if (!(command instanceof StopTransportCommand) && !projectActionsAllowed()) return;
        command.execute(transportController);
    }

    /**
     * Whether no project is being installed now: the correctness gate of
     * what must not read a project the window is replacing. Its consumers
     * are the autosave's capture gate ({@link #autosaveCaptureAllowed()}),
     * which also says no once the window's lifetime began ending, and
     * {@link #projectActionsAllowed()}, whose first half it is. FX thread.
     */
    private boolean noProjectInstallationPending() {
        return projectLifecycleController == null || !projectLifecycleController.isProjectInstallationPending();
    }

    /**
     * Story 333 — the autosave's capture gate; its one consumer is the
     * scheduled checkpoint ({@link #wireTheWindowsAutosave()}): a tick may
     * capture the open project unless a project is being installed
     * ({@link #noProjectInstallationPending()}) or the window's lifetime has
     * begun ending ({@link #windowLifetimeEnding}). It is not an input gate:
     * while a close waits on disk work and the window is input-inert, ticks
     * keep capturing — a tick is not user input, and it is the only
     * state-bearing recovery point of unsaved edits while a take or a save
     * is waited for (ruling 4 Q4). From DISPOSE on it says no, for good:
     * DISPOSE retires the open project's plug-ins and empties its insert
     * lists without an edit, and after a Quit anyway nothing ends the
     * checkpoint generation, so a capture after it would write the newest
     * checkpoint of the project with every insert gone (the app-fix-2
     * review S1). FX thread.
     *
     * @return whether a scheduled checkpoint may capture the project now
     */
    private boolean autosaveCaptureAllowed() {
        return !windowLifetimeEnding && noProjectInstallationPending();
    }

    /**
     * Whether a project action may run now: not while a project is being
     * installed ({@link #noProjectInstallationPending()}), and not while the
     * window is input-inert because a close of the open project waits on disk
     * work (story 333, design §1.5) — which also fences a programmatic
     * transport command. An input gate, and the edit gate of every intent the
     * windows raise: its consumers are the menus, the accelerators, the
     * palette, the transport commands, the snapshot actions, the track and
     * mixer intents (through the sink {@link #rebuildTrackControlWiring()}
     * builds), the control handlers of the views that edit what the project
     * file stores or start a project action of their own, such as an export or
     * an archive, and the work those started that lands while it says no, which
     * read it when they act, whatever raised the act — a click, a key, a focus
     * change or an assistive technology's action (PR #989 review 5711460812);
     * Stop and Exit pass whatever it says. A plug-in editor body's writes
     * answer to it too: the editor session installs it as a UI-write gate on
     * the slot's parameter store, so the store refuses a body's write while it
     * says no, and the built-in bodies that write their plug-in directly read
     * that gate, a Stop-like act that only ends work already running excepted;
     * a third-party body's write around its store is outside what
     * the host can refuse. The autosave's capture gate ({@link #autosaveCaptureAllowed()}) is not among
     * them (ruling 4 Q4). FX thread.
     */
    private boolean projectActionsAllowed() {
        return noProjectInstallationPending() && (exitCoordinator == null || !exitCoordinator.isWindowInert());
    }

    /** Floating content keeps its own disable state while the installation fence disables its parent. */
    javafx.scene.Parent createFloatingProjectRoot(Node content) {
        javafx.scene.layout.StackPane container = new javafx.scene.layout.StackPane(content);
        if (projectLifecycleController != null) {
            container.disableProperty().bind(projectLifecycleController.projectInstallationPendingProperty());
        }
        return container;
    }

    javafx.scene.Scene createFloatingDockScene(String panelId, Node content) {
        javafx.scene.Scene scene = new javafx.scene.Scene(createFloatingProjectRoot(content));
        if (DefaultWorkspaces.PANEL_ARRANGEMENT.equals(panelId)) {
            keyboardShortcutController.registerFloatingArrangement(scene, java.util.Map.of(
                    DawAction.ZOOM_IN, () -> viewNavigationController.zoomArrangement(1),
                    DawAction.ZOOM_OUT, () -> viewNavigationController.zoomArrangement(-1),
                    DawAction.ZOOM_TO_FIT, viewNavigationController::fitArrangement));
        }
        return scene;
    }

    /**
     * Story 293 — the menu-enablement poke that outlives the deleted
     * {@code updateUndoRedoState()}: the undo/redo <em>buttons</em> now bind
     * {@link HistoryVM}, but the Edit-menu items still recompute through
     * {@link MenuEnablementPolicy} until the §6.9 VM-driven menu capstone.
     */
    private void syncMenuStateIfPresent() {
        if (menuBarController != null) {
            menuBarController.syncMenuState();
        }
    }

    // ── Story 295: Session Status Strip wiring ───────────────────────────────

    /**
     * Story 331 — wires the autosave (Persistence Integrity book §2.3, §4.2;
     * rulings F4, F6, G3, G13 #2): {@code checkpoints} captures the live
     * project — read through {@code project} each time — on {@code fxOwner},
     * the FX thread's un-keyed dispatcher post, and renders and writes the
     * capture on its own writer, never reading the model there: the
     * capture source's revision is the project's edit revision, its clean
     * flag the project's, and its capture the project manager's capture of
     * the open project ({@link ProjectManager#captureOpenProject}: with a
     * Save As copy's former roots, story 333) handing over the document's
     * renderer. {@code status} receives every checkpoint outcome and re-arm.
     * Package-private so a test wires a real checkpoint manager exactly as
     * {@code createSessionStatusStrip} does.
     *
     * @param projectManager the project manager, whose checkpoints are wired
     * @param fxOwner        runs each capture on the FX thread
     * @param project        the live project, read on the FX thread
     * @param status         the strip's checkpoint-status listener
     * @param captureAllowed whether a capture may run now: not while a project is installed, nor once the
     *                       window's lifetime began ending (the application's {@link #autosaveCaptureAllowed()})
     * @return removes {@code status} again (run when the window is torn down)
     */
    static Runnable wireAutosave(ProjectManager projectManager, java.util.concurrent.Executor fxOwner,
                                 java.util.function.Supplier<DawProject> project,
                                 com.benesquivelmusic.daw.app.ui.status.CheckpointStatusListener status,
                                 java.util.function.BooleanSupplier captureAllowed) {
        CheckpointManager checkpoints = projectManager.getCheckpointManager();
        checkpoints.setCaptureSource(fxOwner, new com.benesquivelmusic.daw.core.persistence.CheckpointSource() {
            @Override
            public boolean isAvailable() {
                return captureAllowed.getAsBoolean();
            }

            @Override
            public long revision() {
                return project.get().getEditRevision();
            }

            @Override
            public boolean isClean() {
                return !project.get().isDirty();
            }

            @Override
            public Renderer capture() throws java.io.IOException {
                return projectManager.captureOpenProject(project.get())::toXml;
            }
        });
        return checkpoints.addEventListener(status);
    }

    /**
     * Story 333 (ruling 4 Q4, the app-fix-2 review S1) — wires the window's
     * autosave ({@link #wireAutosave}) over the live project and the strip's
     * checkpoint-status listener, its capture gate
     * {@link #autosaveCaptureAllowed()}: a close's input-inert window
     * pauses no scheduled checkpoint, and from DISPOSE on none captures.
     * Package-private so a partial controller's test reads the gate the
     * application installs. FX thread.
     *
     * @return removes the strip's listener again (run when the window is disposed)
     */
    Runnable wireTheWindowsAutosave() {
        return wireAutosave(projectManager, this::postFx, () -> project, checkpointStatus,
                this::autosaveCaptureAllowed);
    }

    /**
     * Story 338 (rulings E6 and E27, amendment A13) — the Engine cell's
     * action while the device is lost: whether the loss rescued a take is
     * read on the FX thread when the person activates the cell, then the
     * engine controller reconnects the lost device, as the loss notice's
     * Reconnect does.
     *
     * @param takeRescued whether the loss rescued a take, read on the FX thread
     * @param controller  the window's engine controller
     * @return the Reconnect action
     */
    static Runnable reconnectTheLostDevice(java.util.function.BooleanSupplier takeRescued,
                                           DefaultAudioEngineController controller) {
        Objects.requireNonNull(takeRescued, "takeRescued must not be null");
        Objects.requireNonNull(controller, "controller must not be null");
        return () -> controller.reconnectLostDevice(takeRescued.getAsBoolean());
    }

    /**
     * Story 338 — the window's xrun log, built on its first open; its Clear
     * is the engine-health feed's. FX thread.
     *
     * @return the window's one xrun log
     */
    XrunLogDialog xrunLogDialog() {
        if (xrunLogDialog == null) {
            xrunLogDialog = new XrunLogDialog(mainWindow().orElse(null), engineHealthStatus, () -> {
                if (engineHealthFeed != null) {
                    engineHealthFeed.clearXrunLog();
                }
            });
        }
        return xrunLogDialog;
    }

    /**
     * Builds the {@link com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress}
     * model, the {@link com.benesquivelmusic.daw.app.ui.status.SessionStatusStrip}
     * (mounted into {@link #bottomBar}), the §1.8 disk scan, and the checkpoint
     * listener that surfaces every autosave on the model. Called once in
     * {@link #initialize()} after the {@link ProjectManager} exists and before
     * the lifecycle controller (which now reports save status through the model).
     */
    private void createSessionStatusStrip() {
        projectOperationProgress =
                new com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress(dispatcher());
        // §3.1 default workspace name; the switchable Project Hub is story 296.
        projectOperationProgress.setWorkspaceName("Personal");
        sessionStatusStrip = new com.benesquivelmusic.daw.app.ui.status.SessionStatusStrip(
                projectOperationProgress, MotionManager.getDefault(), engineHealthStatus);
        sessionStatusStrip.setOnSchemaAction(() -> {
            if (projectLifecycleController != null) {
                projectLifecycleController.showMigrationHistoryForCurrentProject();
            }
        });
        // Story 338 — the Engine cell's Reconnect, the Xruns cell's log, and
        // the feed of the log and the take's dropouts.
        if (audioEngineController != null && deviceLossReactions != null) {
            sessionStatusStrip.setOnReconnectAction(
                    reconnectTheLostDevice(deviceLossReactions::takeRescued, audioEngineController));
            engineHealthFeed = EngineHealthFeed.forWindow(engineHealthStatus, audioEngineController,
                    () -> transportController, () -> transportVM, this::existingTrackName,
                    () -> cpuBudgetLogListener, cpuBudgetEnforcerRetirer::handOverAtTheRead);
            engineHealthFeedRemoval = dispatcher().addPulseParticipant(engineHealthFeed::pulse);
        }
        sessionStatusStrip.setOnXrunLogAction(() -> xrunLogDialog().present());
        if (bottomBar != null) {
            bottomBar.getChildren().add(sessionStatusStrip);
        }

        // §1.8 disk-space contract — scan every 30 s on a virtual thread; the FX
        // thread never touches FileStore. The project dir / format are read live
        // so a project open / close is reflected on the next scan.
        diskScanner = new com.benesquivelmusic.daw.app.ui.status.SessionStatusDiskScanner(
                projectOperationProgress,
                () -> {
                    // Read the current project ONCE: this supplier runs on the
                    // scan virtual thread, and a concurrent FX-thread
                    // close/abandon could otherwise null currentProject between a
                    // two-call check and dereference (TOCTOU NPE).
                    if (projectManager == null) {
                        return null;
                    }
                    var meta = projectManager.getCurrentProject();
                    return meta != null ? meta.projectPath() : null;
                },
                () -> {
                    // Read the volatile project reference ONCE on the scan
                    // virtual thread: a concurrent FX-thread open/new/restore
                    // could otherwise reassign (or, defensively, null) it
                    // between the check and the deref (the same TOCTOU the
                    // projectPath supplier above guards against).
                    var current = project;
                    return current != null ? current.getFormat() : null;
                });
        diskScanner.start();

        // §1.2 checkpoint visibility (story 331) — the checkpoints capture the
        // live project on the FX thread, and every checkpoint outcome and
        // countdown re-arm reaches the strip through the status listener; a
        // checkpoint never changes the Saved cell's head state (ruling G4).
        checkpointStatus = new com.benesquivelmusic.daw.app.ui.status.CheckpointStatusListener(
                projectOperationProgress, projectManager.getCheckpointManager(), notificationBar,
                dispatcher(), java.time.InstantSource.system(), java.time.ZoneId.systemDefault());
        checkpointStatusRemoval = wireTheWindowsAutosave();
        if (snapshotsController != null) {
            snapshotsController.setCheckpointStatus(checkpointStatus);
        }

        // Story 298 — the write-ahead-journal coordinator. Reads the "Use
        // journaled persistence" preference at open time (default ON), the live
        // EventBus as the change source, registers its checkpoint-rotation
        // listener, and seals the journal segments into the manifest on close
        // (the session to seal is captured on the FX thread and handed to the
        // coordinator — see the journal-open hook below, and the exit
        // protocol's SEAL through the session journal ending). Telemetry
        // (queued count + back-pressure) flows onto the status model the Journal
        // cell binds to.
        projectJournalCoordinator =
                new com.benesquivelmusic.daw.app.ui.status.ProjectJournalCoordinator(
                        projectOperationProgress,
                        notificationBar,
                        dispatcher(),
                        () -> settingsModel != null && settingsModel.isUseJournaledPersistence(),
                        com.benesquivelmusic.daw.core.event.EventBusPublisher::getDefault,
                        projectManager.getCheckpointManager(),
                        sessionManager,
                        java.time.InstantSource.system());
        projectJournalCoordinator.setSessionSealedSink((dir, sealed) -> postFx(() -> {
            // Keep the controller's session reference current after a seal so a
            // later shutdown does not re-seal a stale snapshot.
            if (java.util.Objects.equals(dir, activeSessionProjectDir)) {
                activeSession = sealed;
            }
        }));
    }

    /**
     * Publishes the project-status facts the strip binds to after a project
     * load / new (called from {@link #rebuildViewModels()}): binds the model's
     * dirty bit to the live {@link ProjectVM}, seeds the schema versions from the
     * last migration report, and refreshes the session / lock facts. It writes
     * no checkpoint countdown (story 331, ruling M4): only the checkpoints'
     * re-arms do ({@code CheckpointStatusListener}, ruling G13 #2) — an open
     * or a new project shows none until its checkpoints armed their first
     * tick, and a snapshot restore keeps the running one.
     */
    private void publishProjectStatusToModel() {
        if (projectOperationProgress == null) {
            return;
        }
        if (projectVM != null) {
            projectOperationProgress.bindDirtyTo(projectVM.dirtyProperty());
        }
        // Schema (§1.6): current registry version + the pre-migration backup
        // version when the just-loaded project was migrated.
        int current = com.benesquivelmusic.daw.core.persistence.migration.MigrationRegistry.CURRENT_VERSION;
        int backup = com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress.UNKNOWN_VERSION;
        if (projectManager != null) {
            var report = projectManager.getLastMigrationReport();
            if (report != null && report.wasMigrated()) {
                backup = report.fromVersion();
            }
        }
        projectOperationProgress.setSchema(current, backup);
        refreshStripDynamicState();
    }

    /**
     * Refreshes the time-varying strip facts (session elapsed, lock freshness,
     * today's date) that have no push source. Called from
     * {@link #publishProjectStatusToModel()} and the 5 s lock timeline. Story
     * 331 (ruling L1): today's date is the system clock's in the JVM's
     * default time zone, sent on every tick — the model posts it only when
     * the day changed — so a time of the day before carries its date within
     * a tick of midnight, a wake from sleep or a clock step.
     */
    private void refreshStripDynamicState() {
        if (projectOperationProgress == null) {
            return;
        }
        String name = project != null ? project.getName() : "";
        java.time.Duration elapsed = sessionStartInstant != null
                ? java.time.Duration.between(sessionStartInstant, java.time.Instant.now())
                : java.time.Duration.ZERO;
        projectOperationProgress.setSession(name, elapsed);
        projectOperationProgress.setToday(java.time.LocalDate.now(java.time.ZoneId.systemDefault()));
        publishLockToModel();
    }

    /** Publishes the §1.3 lock holder + freshness onto the model. */
    private void publishLockToModel() {
        if (projectOperationProgress == null || projectManager == null) {
            return;
        }
        com.benesquivelmusic.daw.core.persistence.LockStatus status =
                projectManager.getLockManager().status();
        if (status == com.benesquivelmusic.daw.core.persistence.LockStatus.HELD) {
            var lock = projectManager.getLockManager().currentLock();
            String holder = lock.map(l -> "you @ " + l.hostname()).orElse("you");
            boolean fresh = lock
                    .map(l -> !com.benesquivelmusic.daw.core.persistence.ProjectLockManager
                            .isStale(l, java.time.Instant.now()))
                    .orElse(true);
            projectOperationProgress.setLock(holder, fresh);
        } else if (status == com.benesquivelmusic.daw.core.persistence.LockStatus.READ_ONLY) {
            projectOperationProgress.setLock("read-only", true);
        } else if (status == com.benesquivelmusic.daw.core.persistence.LockStatus.STOLEN) {
            projectOperationProgress.setLock("taken over", false);
        } else {
            projectOperationProgress.setLock("", true);
        }
    }

    @FXML
    private void initialize() {
        project = new DawProject("Untitled Project", AudioFormat.STUDIO_QUALITY);
        // Story 334 (studio-engineer rulings E9, E20, G5) — the installed
        // plugins persist in ~/.daw/plugin-registry.json, their JARs copied
        // under ~/.daw/plugins. The restore starts now, off the FX thread (it
        // constructs third-party classes), and the first project open waits
        // for it. A failed write of the list is shown once per session; the
        // hop runs after initialize() has built the notification bar (postFx
        // always posts).
        installedPluginStore = new InstalledPluginStore();
        installedPluginStore.setSaveFailureListener(_ -> postFx(this::announceRegistrySaveFailure));
        pluginRegistry = new PluginRegistry(installedPluginStore);
        pluginRegistry.restore();
        undoManager = new UndoManager();
        // The undo-history listeners (dirty bit, menu sync + repaint) are
        // per-generation: rebuildViewModels() attaches them to this manager and
        // to every fresh manager a later generation (New, Open, import,
        // recovery, archive open, snapshot restore) installs.

        SettingsModel startupSettings = new SettingsModel(
                Preferences.userNodeForPackage(SettingsModel.class));
        this.settingsModel = startupSettings;
        // Story 335 (studio ruling R6) — the persisted UI scale applies at
        // launch, next to Theme/Density: DawApplication applies the theme
        // manager's ordered list (which then ends with the scale sheet) to
        // the primary scene before show().
        applyStartupUiScale(startupSettings, ThemeManager.getDefault());
        // Story 335 (studio ruling R4.1) — the startup Untitled project takes
        // the persisted default tempo as its beat-0 BPM: no history exists yet
        // and the transport's write marks nothing dirty, so it stays clean.
        project.getTransport().setTempo(startupSettings.getDefaultTempo());
        audioEngine = new AudioEngine(project.getFormat());
        engineBinder = new EngineBinder(audioEngine);
        // Story 318 — the FX-pulse drain of the engine's metering tap bus
        // (book §4.3): every output level meter subscribes through this one
        // feed. Created right after the engine/binder so the displays built
        // below can subscribe; disposed by the window's disposal. Null only in a
        // pure-unit context with no dispatcher installed.
        FxDispatcher feedDispatcher = dispatcher();
        meterFeed = feedDispatcher == null ? null
                : new MeterFeed(audioEngine.meteringTapBus(), feedDispatcher);
        // Story 338 (ruling E203) — a pulse participant ahead of the
        // engine-health feed, which reads the log after it.
        cpuBudgetEnforcerRetirer = CpuBudgetEnforcerRetirer.forEngine(audioEngine, feedDispatcher != null);
        cpuBudgetEnforcerRetirerRemoval = feedDispatcher == null ? null
                : feedDispatcher.addPulseParticipant(cpuBudgetEnforcerRetirer::pulse);
        // Story 137: bind the input-level-monitor registry so the engine
        // taps the raw input signal per armed track before any processing.
        audioEngine.setInputLevelMonitorRegistry(inputLevelMonitorRegistry);
        metronome = new Metronome(project.getFormat().sampleRate(), project.getFormat().channels());
        // The window's one notification sink (Recording Reliability book
        // §6.3; Failure Surfacing book §4.5): the engine controller, the clock
        // badge, the CPU budget binding and every mixer view are given this
        // object, never a no-op default. Notices come from whichever thread
        // acted — a device event, a driver's reset, the engine-health
        // monitor's stall verdict, a Reconnect — so the sink posts each to the
        // FX thread and reads the bar THERE: postFx always ends in a
        // Platform.runLater (FxDispatcher: unconditional, never run inline),
        // and this is initialize() on the FX thread, so no posted runnable can
        // run before initialize() has returned — by which time
        // initializeNotificationBar() below has built the bar. A null check
        // on the calling thread would instead have dropped the startup
        // apply's messages, which can arrive before the bar exists.
        windowNotifications = new NotificationBarSink(() -> notificationBar, this::postFx,
                this::onOpenAudioSettings, System::nanoTime, InstantSource.system());
        audioEngineController = new DefaultAudioEngineController(audioEngine, () ->
                postFx(() -> {
                    applyProjectInfoLabels();
                    // Story 129 (UI): reinstall the per-track CPU budget enforcer
                    // whenever the engine is reconfigured (sample rate / buffer size
                    // change in SettingsDialog → applyConfiguration) so the
                    // enforcer's blockBudgetNanos stays in sync with the live format.
                    installTrackCpuBudgetEnforcer();
                    // The device may have changed: the cue-bus check and the
                    // output pickers read the new device's outputs.
                    MixerView currentMixer = viewNavigationController == null ? null
                            : viewNavigationController.getMixerView();
                    if (currentMixer != null) {
                        currentMixer.refresh();
                    }
                    // Story 314 review: the PerformanceMonitor's per-block budget is
                    // fixed at construction, so a mid-session format apply must
                    // replace the binder-wired monitor too or CPU% and underrun
                    // warnings go permanently stale. This callback fires from BOTH
                    // DefaultAudioEngineController.applyConfiguration() (user-driven
                    // Settings apply) and performFormatChangeReopen() (driver-
                    // originated format/buffer change), so the refresh covers every
                    // path that mutates the engine format.
                    // Story 342 (342-R1, R15) — waveforms, envelopes and the SRC
                    // badge follow the engine rate, read at paint.
                    repaintArrangementCanvas();
                    engineBinder.refreshPerformanceMonitor();
                    // Story 338 — the device, the rate or the clock source may have changed.
                    if (clockStatusIndicator != null) {
                        clockStatusIndicator.refresh();
                    }
                }), windowNotifications);
        // Story 327 — the DEVICE_LOST / reconnect bridge (Recording
        // Reliability book §6.5): subscribed once, here, before the default
        // provision below can open the first stream — the controller's
        // constructor publishes no state, so nothing is missed. Every
        // EngineStateChange — state plus the device watched at that
        // transition, captured by the controller — is posted as-is to
        // whatever transport controller is current when it is delivered;
        // the subscriber never blocks (setEngineState offers with a drop
        // handler). Cancelled by the window's disposal (disposeWindowLifetime).
        // Story 338 — the loss's FX reactions (the input meters, muted
        // through the lost drive until the engine builds a newer one; the
        // health drain's lost drive) run first in each delivery's FX turn,
        // then the engine-health model, so the Engine cell never shows a
        // fault the loss cleared; the Reconnect action reads from the
        // reactions whether the loss rescued a take.
        deviceLossReactions = new DeviceLossReactions(() -> transportController,
                audioEngineController::lostDriveEpoch, this::audioHealthDrain, inputLevelMonitorRegistry);
        audioEngineController.setTakeRescuedQuery(deviceLossReactions::takeRescued);
        engineStateBridge = new EngineStateBridge(deviceLossReactions.andThen(engineHealthStatus::onEngineStateChange),
                () -> transportController, dispatcher());
        engineStateBridge.subscribeTo(audioEngineController);
        // Story 338 — the engine-health monitor (heartbeat watchdog and xrun
        // feed) starts once its DEVICE_LOST has a subscriber; stopped by the
        // window's disposal before the bridge is cancelled.
        audioEngineController.startEngineHealthMonitor();
        // Story 338 — the clock badge, mounted and following the engine before
        // the default provision below can open the first stream.
        clockStatusIndicator = new ClockStatusIndicator(windowNotifications,
                TakeClockMarks.of(() -> transportController),
                ClockStatusIndicator.engineClock(audioEngine, audioEngineController), dispatcher());
        clockStatusIndicatorDisposal = installClockStatusIndicator(clockStatusIndicator, audioEngineController,
                dispatcher());
        mountClockStatusIndicator(transportBar, statusLabel, clockStatusIndicator);
        // Story 316: install the blank-name default streaming provision
        // (PortAudio first, then Java Sound as the final attempted rung) so
        // the engine has an open ladder before the persisted settings refine
        // it below. Neither rung is assumed to be available; Play refuses
        // visibly if both fail to open.
        try {
            audioEngineController.installDefaultProvision();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING,
                    "Failed to install the default audio backend provision;"
                            + " audio output stays unavailable until configured in Settings", e);
        }
        applyStartupAudioSettings(
                startupSettings,
                audioEngineController,
                (level, message, actionLabel, action) -> postFx(() ->
                        notificationBar.show(level, message, actionLabel, action)),
                this::onOpenAudioSettings);

        // Apply the persisted mix precision from user preferences to the
        // project's mixer so that a previously-saved FLOAT_32 choice is
        // honoured on restart rather than silently reverting to the default.
        project.getMixer().setMixPrecision(startupSettings.getMixPrecision());

        // Story 331 — the checkpoints capture the live project on the FX thread
        // and write on their own writer; the capture source and the strip's
        // status listener are wired in createSessionStatusStrip() (wireAutosave).
        // Story 335 — constructed from the persisted interval, so the cadence
        // and the strip's countdown follow it from the first generation.
        CheckpointManager checkpointManager = new CheckpointManager(startupAutoSaveConfig(startupSettings));
        // Story 335 (studio ruling R1.4) — the stored retention policy is
        // delivered before any generation starts, so the first write of the
        // first project already prunes by it. A stored policy that cannot be
        // read deletes nothing until one is applied, and the user is warned:
        // the warning is posted, so it shows once initialize() has built the
        // notification bar (as for windowNotifications above).
        backupRetentionController = new BackupRetentionController(new BackupRetentionPolicyStore(), checkpointManager);
        deliverStoredRetention(backupRetentionController, message -> postFx(() -> {
            if (notificationBar != null) {
                notificationBar.show(NotificationLevel.WARNING, message);
            }
        }));
        Preferences prefs = Preferences.userNodeForPackage(MainController.class);
        RecentProjectsStore recentProjectsStore = new RecentProjectsStore(prefs);
        projectManager = new ProjectManager(checkpointManager, recentProjectsStore);
        // Story 331 (ruling M1) — the save writer and the checkpoint writer are
        // daemon virtual threads, which the JVM ends mid-write at exit: the one
        // shutdown hook waits for them, off the FX thread and at most 30 s.
        registerExitWriteWait(projectManager);
        // Story 334 (studio-engineer ruling E9) — an install that reported
        // success survives an immediate quit: the list's write joins that one
        // wait, within its deadline. And a project open resolves its plugin
        // inserts through the registry, on its parse worker, waiting for the
        // startup restore.
        projectManager.alsoAwaitBeforeExit(installedPluginStore);
        projectManager.setPluginResolver(pluginRegistry);
        // Story 335 — a retention change saved on Apply survives an immediate
        // quit: its save joins the same wait, within its deadline.
        projectManager.alsoAwaitBeforeExit(backupRetentionController);
        // Story 187 — install the JavaFX lock-conflict dialog so opening a
        // project that is already locked by another session prompts the
        // user with Open Read-Only / Take Over / Cancel rather than
        // throwing ProjectLockedException unconditionally. While a close runs it
        // shows nothing and takes its Cancel (ruling R-1.6; PR #989 review
        // 5711460812): each time the dialog would show, it reads the closing
        // door of the lifecycle controller, which this method builds later.
        projectManager.setLockConflictHandler(new LockConflictDialog(java.time.Instant::now,
                () -> projectLifecycleController == null ? Optional.empty()
                        : projectLifecycleController.closingDoor()));
        // Story 190 — Snapshot History Browser. The data-only service
        // and the (lazy) browser dialog are owned by SnapshotsController,
        // which is composed here once for the lifetime of the session
        // and reused after every project open / new.
        snapshotsController = new SnapshotsController(
                new com.benesquivelmusic.daw.core.snapshot.SnapshotBrowserService(),
                checkpointManager,
                projectManager,
                // Story 294 — direct functional deps replace SnapshotsController.Host (§4.2/§9).
                new SnapshotsController.Deps(
                        () -> rootPane.getScene() != null
                                ? (Stage) rootPane.getScene().getWindow() : null,
                        () -> project,
                        this::whenProjectMayCloseForSnapshotRestore,
                        this::applySnapshotRestoredProject),
                dispatcher());
        snapshotsController.setProjectActionsAllowed(this::projectActionsAllowed);
        // Story 334 (studio-engineer ruling R1) — a snapshot's read runs on the
        // FX thread, so it looks plugins up and never loads one: an installed
        // JAR plugin restores offline until the project is saved and reopened.
        snapshotsController.setPluginResolver(pluginRegistry.withoutLoading());
        toolbarStateStore = new ToolbarStateStore(prefs);
        keyBindingManager = new KeyBindingManager(prefs.node("keybindings"));

        activeView = toolbarStateStore.loadActiveView();
        activeEditTool = toolbarStateStore.loadEditTool();
        snapEnabled = toolbarStateStore.loadSnapEnabled();
        gridResolution = toolbarStateStore.loadGridResolution();

        createToolbarAppearanceController();
        toolbarAppearanceController.apply();
        installTransportBarScroll(transportBarScroller, transportBar);
        // Story 287 — construct the analyzer displays directly (the fixed
        // vizTileRow + VisualizationTileBuilder/VisualizationPanelController
        // are retired). They are wrapped + registered in installDockManager().
        // Story 318: levelMeterDisplay (dock panel PANEL_LEVELS, "Peak / RMS")
        // is a real MASTER_OUT consumer of the metering tap bus below;
        spectrumDisplay = new SpectrumDisplay();
        levelMeterDisplay = new LevelMeterDisplay();
        if (meterFeed != null) {
            levelMeterBinding = new VisibleMeterBinding(meterFeed, MeterTapPoint.MASTER_OUT,
                    levelMeterDisplay, MeterSinks.levelMeterDisplay(levelMeterDisplay));
        }
        waveformDisplay = new com.benesquivelmusic.daw.app.ui.display.WaveformDisplay();
        loudnessDisplay = new com.benesquivelmusic.daw.app.ui.display.LoudnessDisplay();
        correlationDisplay = new com.benesquivelmusic.daw.app.ui.display.CorrelationDisplay();
        tunerDisplay = new com.benesquivelmusic.daw.app.ui.display.TunerDisplay();
        if (feedDispatcher != null) {
            analyzerFeeds = new com.benesquivelmusic.daw.app.ui.metering.AnalyzerFeeds(
                    audioEngine.meteringTapBus(), feedDispatcher, () -> project);
            bindAnalyzerDisplays();
        }
        buildBrowserPanel(toolbarStateStore.loadBrowserVisible());
        initializeNotificationBar();
        // Story 322 — the session input selection must exist before the
        // track-strip and track-creation controllers whose input dialogs read it.
        createSessionInputSelection();
        createTempoEditController();
        initializePluginFaultIsolation();
        createTransportController();
        mountPreRollPostRollControls();
        createMetronomeController(prefs);
        // Story 295 — build the ProjectOperationProgress model + Session Status
        // Strip + disk scan + checkpoint listener BEFORE the lifecycle
        // controller, which now reports save status through the model.
        createSessionStatusStrip();
        audioEngine.setPlaybackPreparationListener(PlaybackPreparationStatus.of(
                audioEngine.getPlaybackConversionPreparer(), dispatcher(), projectOperationProgress,
                statusBarLabel::setText, statusBarLabel::getText, windowNotifications::notify));
        createProjectLifecycleController();
        createExitCoordinator();
        createAnimationController();
        // Story 322 — the control wiring must exist BEFORE either surface builds
        // its strips (the MixerView below, the TrackStripController after it).
        rebuildTrackControlWiring();
        createViewNavigationController();
        // initializeViewNavigation() constructs the MixerView; it must run before
        // createTrackStripController() because TrackStripController requires a
        // non-null MixerView in its constructor.
        viewNavigationController.initializeViewNavigation();
        createTrackStripController();
        createPluginViewController();
        createRippleModeController();
        createClipEditController();
        createTrackCreationController();
        createAudioImportController();
        createHistoryPanelController();
        createKeyboardShortcutController();
        animationController.applyButtonPressAnimations();
        transportController.updateStatus();
        // Story 315 — no syncLoopButtonState(): the Loop button's :active state
        // is a pure function of TransportVM via bindLoop (rebuildViewModels).
        applyProjectInfoLabels();
        mountLockStatusIndicator();
        // Story 295 — the old static "Auto-save: ON" checkpointLabel was retired;
        // autosave / last-save / next-checkpoint are now live cells of the
        // Session Status Strip (bound to ProjectOperationProgress).
        ioRoutingLabel.setText(MESSAGES.getString("statusbar.io.initializing"));
        initializeStatusBarPlaceholders();
        rebuildViewModels();
        installIoLatencyClickHandler();
        animationController.start();
        viewNavigationController.getMixerView().setPluginRegistry(pluginRegistry);
        // Story 197 — share the single DragVisualAdvisor / AnimationProfile
        // with the mixer so plugin reorder-drag gestures use the unified
        // visual feedback layer.
        viewNavigationController.getMixerView()
                .setDragVisualAdvisor(animationController.dragVisualAdvisor());
        // Story 197 — share the single advisor with the browser panel so
        // sample-drag gestures use the unified visual feedback layer.
        browserPanelController.getBrowserPanel()
                .setDragVisualAdvisor(animationController.dragVisualAdvisor());
        // Story 137: bind the input-level-monitor registry into the mixer
        // so armed-track strips grow a second meter column with a latching
        // clip LED, and into the track-strip controller so armed tracks
        // also show the miniature clip indicator in the arrangement view.
        viewNavigationController.getMixerView()
                .setInputLevelMonitorRegistry(inputLevelMonitorRegistry);
        // Story 318: subscribe every mixer strip's output meter to the engine's
        // metering tap bus (track → CHANNEL_POST, return → RETURN_POST, master
        // → MASTER_OUT). ViewNavigationController already applied the feed when
        // it built the view; re-applying is idempotent and keeps the wiring
        // visible beside the other post-construction mixer wiring.
        viewNavigationController.getMixerView().setMeterFeed(meterFeed());
        wirePluginRackEditors(viewNavigationController.getMixerView());
        // Story 215: wire driver-reported input/output channel-info
        // suppliers into the mixer so per-track routing dropdowns render
        // "Mic/Line 1" / "S/PDIF L" / "Phones 1 L" rather than the
        // generic "Input N" labels. Each supplier reads the live SDK
        // backend so a future driver-side rename is reflected on the
        // next dropdown rebuild without restarting the DAW.
        installChannelInfoSuppliers(viewNavigationController.getMixerView());
        if (trackStripController != null) {
            trackStripController.setInputLevelMonitorRegistry(inputLevelMonitorRegistry);
        }
        // Story 100: wire the templates controller into the track-list
        // right-click menu and the mixer per-channel right-click menu.
        // Both views check for a null controller and hide the items, so
        // tests and non-UI callers continue to work unchanged.
        createTrackTemplateController();
        if (trackStripController != null) {
            trackStripController.setTrackTemplateController(trackTemplateController);
        }
        viewNavigationController.getMixerView()
                .setTrackTemplateController(trackTemplateController);
        // Story 035 — wire the per-track freeze workflow into the track
        // strip context menu, the mixer channel context menu, and the
        // Tracks menu before the menu bar is constructed below.
        createTrackFreezeController();
        if (trackStripController != null) {
            trackStripController.setTrackFreezeController(trackFreezeController);
        }
        viewNavigationController.getMixerView()
                .setTrackFreezeController(trackFreezeController);
        // Story 129 (UI): construct the per-track CPU budget enforcer
        // and wire it into the engine + the mixer view so a track it
        // marks over budget gets a "⚠" badge on its strip; the engine
        // applies no policy yet. Composed here (after the MixerView is alive but
        // before transport/menu wiring) so every later refresh sees
        // the binding.
        installTrackCpuBudgetEnforcer();
        createArrangementCanvas();
        viewNavigationController.setOnEditToolChanged(() -> {
            if (clipInteractionController != null) clipInteractionController.updateCursor();
        });
        viewNavigationController.initializeEditTools();
        viewNavigationController.initializeSnapControls();
        viewNavigationController.initializeZoomControls();
        createMenuBar();
        // Story 285 — instantiate the single application-wide DockManager
        // and register every top-level Dockable. Must run after both
        // viewNavigationController.initializeViewNavigation() (mixer/editor/
        // mastering views exist) and buildBrowserPanel(...) (browser panel
        // exists), and after createMenuBar() so workspaceManager is live and
        // captureDockLayoutJson()/applyDockLayoutJson() flow through this
        // manager.
        installDockManager();
        // Story 282 — Mission Control named layouts and the persistent
        // bottom-of-window dock manifest bar. Must run after
        // installDockManager() so the LayoutManager.Host bridge has a
        // live DockManager to query / mutate.
        installLayoutManager();
        EditorView sessionEditor = viewNavigationController.getEditorView();
        if (sessionEditor != null && projectLifecycleController != null) {
            editorWaveformFeed = new EditorWaveformFeed(new EditorWaveformFeed.Sources(
                    sessionEditor, selectionModel::getClipFocus,
                    () -> projectVM != null ? projectVM.getTracks() : List.of(), peakCache(),
                    () -> arrangementCanvas != null ? arrangementCanvas.playbackRateHz() : 0.0,
                    () -> arrangementCanvas != null ? arrangementCanvas.tempoBpm() : 0.0,
                    () -> transportVM != null ? transportVM.getPlayhead() : 0.0,
                    projectLifecycleController.openProjectAudio()::stateOf));
        }
        selectionModel.setSelectionChangeListener(() -> {
            if (menuBarController != null) menuBarController.syncMenuState();
            if (editorWaveformFeed != null) editorWaveformFeed.refresh();
        });
        // The scene's accelerators and contextual help. This listener fires
        // when DawApplication builds the scene, before the stage shows it, so
        // the scene has no window yet: the primary stage — its close request,
        // the palette's owner — is installed by DawApplication through
        // installPrimaryStage (story 333; the stage branch that stood here
        // never ran).
        playButton.sceneProperty().addListener((_, _, scene) -> {
            if (scene != null) {
                keyboardShortcutController.register(scene);
                installContextualHelp(scene);
            }
        });
        LOG.info("DAW initialized with studio quality format");

        // Story 272 — wire source-side typed selection events
        // (TrackSelectionEvent / InsertSelectedEvent / SendSelectedEvent)
        // into the unified Inspector drawer's selection model. The
        // drawer fires InspectorSelectionEvent.SELECTION_CHANGED on the
        // standard event dispatch chain in response.
        if (inspectorDrawer != null && rootPane != null) {
            inspectorDrawer.installSourceEventForwarding(rootPane);
        }
    }

    // ── Story 333: the App-Exit Protocol's wiring ────────────────────────────

    /**
     * Story 333 — installs the primary stage, once, before it shows: its
     * close box — and Alt+F4, and the system's Quit on macOS, which reach the
     * stage as a close request — becomes the exit protocol's window door, the
     * coordinator's event filter consuming every close request until the
     * protocol decides (Persistence Integrity book §5.4), and the command
     * palette is owned by it. Called by {@code DawApplication.start} after
     * the FXML load, before the stage shows. The stage gets no hidden
     * handler: its lifetime is disposed by the protocol, after RELEASE
     * ({@link #disposeWindowLifetime()}). FX thread.
     *
     * @param stage the primary stage
     * @throws IllegalStateException when another stage was installed before
     */
    public void installPrimaryStage(Stage stage) {
        Objects.requireNonNull(stage, "stage must not be null");
        if (primaryStage == stage) {
            return;
        }
        if (primaryStage != null) {
            throw new IllegalStateException("The primary stage is installed once");
        }
        primaryStage = stage;
        if (exitCoordinator != null) {
            exitCoordinator.installOn(stage);
        }
        if (commandPaletteView != null) {
            commandPaletteView.setOwner(stage);
        }
    }

    /**
     * Story 333 — the application stops ({@code DawApplication.stop()}, the
     * toolkit's end of the application, on the FX thread): the exit
     * protocol's application-stop fallback when the protocol has not run, or,
     * after it ran, the bounded wait for the audio engine's stop
     * ({@link ExitCoordinator#applicationStopping()}; ruling R4, ruling 2
     * OQ-3). Its waits are nested event loops, each bounded. Called once,
     * before the event bus and the FX dispatcher are torn down.
     */
    public void applicationStopping() {
        if (exitCoordinator != null) {
            exitCoordinator.applicationStopping();
        }
    }

    /**
     * Story 333 — builds the exit protocol over the lifecycle controller, the
     * open folder's closer and Save As ({@link #createSaveAsFlow()}): the
     * close's transport stop and its take facts read the transport controller
     * that is current at each call; DISPOSE is {@link #disposeWindowLifetime()},
     * whose only caller it is; the terminal exit ends the toolkit after HIDE.
     * After Close Project the Welcome window opens over the fresh Untitled
     * project as at launch ({@link #showWelcomeIfNoProjectOpen()}, ruling
     * R10). Called once, from {@link #initialize()}, right after the
     * lifecycle controller, which builds the closer and Save As: a missing
     * one fails the window's start here rather than leaving every door
     * without its protocol (the stage-7 review N10).
     */
    private void createExitCoordinator() {
        Objects.requireNonNull(projectLifecycleController, "the lifecycle controller is built first");
        Objects.requireNonNull(projectFolderCloser, "the open folder's closer is built with the lifecycle controller");
        Objects.requireNonNull(saveAsFlow, "Save As is built with the lifecycle controller");
        ProjectClosePrompts prompts = projectLifecycleController.closePrompts();
        exitCoordinator = new ExitCoordinator(new ExitCoordinator.Deps(projectLifecycleController, projectManager,
                projectFolderCloser, saveAsFlow, ExitCoordinator.TakeFacts.of(() -> transportController),
                () -> transportController != null && transportController.stopForClose(),
                this::disposeWindowLifetime, javafx.application.Platform::exit, prompts, prompts,
                () -> new ClosingProgressDialog(mainWindow()), projectOperationProgress, notificationBar,
                new WindowInputFence(), CloseTimers.onFx(dispatcher()), System::nanoTime, dispatcher(),
                ExitCoordinator.NestedLoops.PLATFORM, _ -> { }));
        projectLifecycleController.setWelcomeAfterClose(this::showWelcomeIfNoProjectOpen);
    }

    /**
     * Story 333 (ruling R10) — whether File ▸ Close Project has anything to
     * close: a project folder is open, writable or read-only, or the
     * in-memory project has unsaved changes. The one predicate the menu item
     * and the palette's entry read, each time the menu syncs or the palette
     * opens, so they are enabled together (Control Synchronization book
     * §2.8). FX thread.
     */
    private boolean closeProjectAvailable() {
        return exitCoordinator != null && exitCoordinator.closeProjectAvailable();
    }

    /**
     * Story 333 — DISPOSE (Persistence Integrity book §5.4, step 6; design
     * §1.7): the window's lifetime disposed — what the story calls the
     * "{@code setOnHidden} disposal". No hidden handler ran it before this
     * story (the primary-stage branch that would have installed one ran
     * before the scene had a window), and none runs it now: its only caller
     * is the exit protocol's coordinator — after RELEASE, or, when the
     * toolkit ended without the protocol, in the application-stop fallback
     * after its release or the steps it skipped. It runs once; a second call
     * returns the first one's hand-off.
     *
     * <p>First, before any step and whatever a step then does, the autosave's
     * capture gate shuts for good ({@link #windowLifetimeEnding}): no
     * scheduled checkpoint captures the project these steps take apart — the
     * plug-in step empties its insert lists without an edit, and after a
     * Quit anyway the checkpoint generation runs on (the app-fix-2 review
     * S1). A checkpoint captured before DISPOSE is written as usual.</p>
     *
     * <p>Its FX part, in this order: the open project's audio retired, the
     * view models and the mixer-control wiring released, the device-state
     * bridge cancelled, the audio health drain removed (story 337) and the
     * engine-health model let go of its fault, the engine-health feed removed
     * and the clock badge's wiring undone (story 338), the
     * meter consumers detached, the engine unbound
     * from the project, the render queue's window closed, the plug-in views
     * and the closed project's plug-ins retired, the plug-in fault UI, the
     * view navigation, the lock indicator's timer, the strip's checkpoint
     * listener, the dock manifest and the analyzer displays disposed — each
     * run whatever the one before did — and last every other window hidden
     * ({@link #hideEveryOtherWindow()}). The journal's end and the session
     * manifest are not here: they are the protocol's SEAL.</p>
     *
     * <p>Then the hand-off, started also when the FX part failed: the render
     * queue's persistence — first, so it never waits behind a driver's stop
     * — the audio engine's stop, the end of the render queue's workers, the
     * plug-in supervisor, the backup retention scheduler and the disk
     * scanner, in that order, on the daemon
     * {@code daw-engine-shutdown} thread
     * ({@link ExitCoordinator#onTheEngineShutdownThread}), so a driver's slow
     * stop never freezes the progress surface, which shows "Stopping audio…"
     * meanwhile (ruling 2 OQ-3). What it stops is read here, on the FX
     * thread. FX thread.</p>
     *
     * @return completes when the hand-off ended; HIDE waits for it at most
     *         {@link ExitCoordinator#ENGINE_STOP_BOUND}, and the application's stop
     *         at most {@link ExitCoordinator#ENGINE_STOP_AFTER_HIDE_BOUND} from its start
     * @throws RuntimeException the FX part's first failure, after every other cleanup ran and the hand-off started
     */
    java.util.concurrent.CompletionStage<Void> disposeWindowLifetime() {
        if (windowLifetimeDisposal != null) {
            return windowLifetimeDisposal;
        }
        // The app-fix-2 review S1: no scheduled checkpoint captures the project the steps below take apart.
        windowLifetimeEnding = true;
        RenderQueue queueToPersist = renderQueue;
        try {
            runWindowTeardown(() -> {
                // Story 329 (D21) — retire the open project's audio:
                // cancel its decodes and fence off anything in flight.
                if (projectLifecycleController != null) {
                    projectLifecycleController.dispose();
                }
            }, () -> {
                // Story 293 — release the view-model layer (binders + VM
                // listeners + continuous channels) so nothing leaks on close.
                for (Runnable disposer : vmDisposers) { disposer.run(); }
                vmDisposers.clear();
                // Story 322 — and the mixer-control wiring generation.
                if (trackControlWiring != null) {
                    trackControlWiring.dispose();
                    trackControlWiring = null;
                }
            }, () -> {
                // Story 338 — stop the engine-health monitor before the
                // bridge its verdicts reach is cancelled.
                if (audioEngineController != null) {
                    audioEngineController.stopEngineHealthMonitor();
                }
            }, () -> {
                // Story 327 — end the DEVICE_LOST / reconnect bridge
                // before the engine is torn down.
                if (engineStateBridge != null) {
                    engineStateBridge.cancel();
                }
            }, () -> {
                // Story 337 (ruling E42) — remove the audio health
                // drain's pulse participant, next to the meters'.
                if (audioHealthDrainRemoval != null) {
                    audioHealthDrainRemoval.run();
                    audioHealthDrainRemoval = null;
                }
                audioHealthDrain = null;
                engineHealthStatus.unbindEngineFault();
            }, () -> {
                // Story 338 — remove the engine-health feed's pulse participant.
                if (engineHealthFeedRemoval != null) {
                    engineHealthFeedRemoval.run();
                    engineHealthFeedRemoval = null;
                }
            }, () -> {
                // Story 338 — the clock badge stops following the engine.
                if (clockStatusIndicatorDisposal != null) {
                    clockStatusIndicatorDisposal.run();
                    clockStatusIndicatorDisposal = null;
                }
            }, () -> {
                // Story 338 (ruling E203) — no pulse waits for a replaced
                // CPU budget enforcer's block in flight after this.
                if (cpuBudgetEnforcerRetirerRemoval != null) {
                    cpuBudgetEnforcerRetirerRemoval.run();
                    cpuBudgetEnforcerRetirerRemoval = null;
                }
                if (cpuBudgetEnforcerRetirer != null) {
                    cpuBudgetEnforcerRetirer.closeAll();
                }
            }, () -> {
                // Story 318 — detach every meter consumer (and the
                // feed's pulse participant) before the engine unbinds
                // the tap bus.
                if (meterFeed != null) {
                    meterFeed.dispose();
                }
            }, () -> {
                // Story 314 — detach the engine from the project
                // (transport nulled first, killing playbackActive)
                // before the engine's stop, which the hand-off runs.
                if (engineBinder != null) {
                    engineBinder.unbind();
                }
            }, this::closeRenderQueueWindow, () -> {
                if (pluginViewController != null) {
                    pluginViewController.dispose();
                    if (inspectorDrawer != null) inspectorDrawer.disposeInsertBinding();
                    retirePluginProject(project);
                }
            }, () -> {
                if (pluginFaultUiController != null) {
                    pluginFaultUiController.dispose();
                }
            }, () -> {
                // Story 281 (review N5) — release the
                // selection-model listener wired by Workshop's
                // host controller, alongside the other lifetime-
                // scoped disposables.
                if (viewNavigationController != null) {
                    viewNavigationController.dispose();
                }
            }, () -> {
                if (lockIndicatorTimeline != null) {
                    lockIndicatorTimeline.stop();
                    lockIndicatorTimeline = null;
                }
            }, () -> {
                // Story 331 — detach the strip's checkpoint-status listener.
                if (checkpointStatusRemoval != null) {
                    checkpointStatusRemoval.run();
                    checkpointStatusRemoval = null;
                }
            }, () -> {
                if (dockManifestModel != null) {
                    dockManifestModel.dispose();
                }
            }, () -> {
                // Story 287 — stop AnimationTimers and free the
                // off-heap GpuCanvas surfaces of the analyzer
                // displays + telemetry view we now own (FX thread;
                // GpuCanvasView.dispose() is idempotent).
                disposeVisualizationDisplays();
            }, this::hideEveryOtherWindow);
        } finally {
            renderQueue = null;
            windowLifetimeDisposal = ExitCoordinator.onTheEngineShutdownThread(new EngineShutdown(audioEngine,
                    queueToPersist, pluginSupervisor, diskScanner));
        }
        return windowLifetimeDisposal;
    }

    /**
     * Story 333 — DISPOSE's hand-off ({@link #disposeWindowLifetime()}): what
     * stops off the FX thread, read on it. Each stop runs whatever the one
     * before did; the first failure is rethrown, later ones suppressed
     * ({@link #runWindowTeardown}). On {@code daw-engine-shutdown}.
     *
     * @param audioEngine               the audio engine
     * @param renderQueue               the render queue, or {@code null} when none was ever used
     * @param pluginSupervisor          the plug-in invocation supervisor
     * @param diskScanner               the strip's disk-space scanner
     */
    private record EngineShutdown(AudioEngine audioEngine, RenderQueue renderQueue,
                                  PluginInvocationSupervisor pluginSupervisor,
                                  com.benesquivelmusic.daw.app.ui.status.SessionStatusDiskScanner diskScanner)
            implements Runnable {

        @Override
        public void run() {
            runWindowTeardown(() -> {
                // Story 186 — persist the render queue first, so its state survives a restart even when the
                // audio driver's stop below never returns (story 333, the studio engineer's stage-7 N2).
                if (renderQueue != null) {
                    try {
                        renderQueue.persist();
                    } catch (java.io.IOException e) {
                        LOG.log(Level.WARNING, "Failed to persist render queue on shutdown", e);
                    }
                }
            }, () -> {
                // Story 318 — end of the engine's life: stop it if it
                // is still running and CLOSE the metering tap bus.
                // unbind() only disposes the subscriptions and
                // publishes the empty snapshot; without this the
                // "daw-metering-analysis" thread is never joined and
                // outlives the window (story 319 attaches the first
                // analysis consumers that make it wake at 100 Hz).
                if (audioEngine != null) {
                    audioEngine.shutdown();
                }
            }, () -> {
                // Story 186 — then end the queue's workers (waited for up to 5 s).
                if (renderQueue != null) {
                    renderQueue.shutdown();
                }
            }, () -> {
                if (pluginSupervisor != null) {
                    pluginSupervisor.close();
                }
            }, () -> {
                // Story 295 — release the disk-scan scheduler thread.
                if (diskScanner != null) {
                    diskScanner.stop();
                }
            });
        }
    }

    /**
     * Story 333 (ruling R12 #14) — the last of the window's disposal: every
     * window still showing is hidden but the primary stage, which HIDE
     * hides, and the close's own progress surface, which keeps painting
     * until HIDE — the floating dock panels, the plug-in and insert editors,
     * the Hub and Welcome windows, popups, the command palette, and the
     * unowned plug-in fault log, render statistics and panner windows, which
     * would otherwise keep the toolkit alive. A hide fires no close request, so no
     * secondary window's own handler can hold up or veto the exit; a window
     * whose own hidden handler throws is logged, and the windows after it
     * are hidden still. FX thread.
     */
    private void hideEveryOtherWindow() {
        javafx.stage.Window main = primaryStage != null ? primaryStage : mainWindow().orElse(null);
        for (javafx.stage.Window window : List.copyOf(javafx.stage.Window.getWindows())) {
            if (window == main || !window.isShowing()
                    || (exitCoordinator != null && exitCoordinator.ownsWindow(window))) {
                continue;
            }
            try {
                window.hide();
            } catch (RuntimeException failed) {
                LOG.log(Level.WARNING, failed, () -> "A window's own handler failed while the application closed it;"
                        + " the other windows close still");
            }
        }
    }

    /**
     * Story 331 (ruling M1) — registers the one JVM shutdown hook of the
     * application: a platform thread, {@code daw-exit-write-wait}, that only
     * calls {@link ProjectManager#awaitWritesBeforeExit()}, which waits at
     * most 30 s for the saves and every checkpoint job already handed to the
     * writers — not only those the user asked for. It runs on every orderly
     * exit — the last window closed, {@code System.exit}, Ctrl+C, SIGTERM —
     * whether or not the JavaFX toolkit is still running: after the last
     * window closed it has gone, while on Ctrl+C, SIGTERM and a
     * {@code System.exit} called from another thread the window is still up
     * and the FX thread runs on; a {@code System.exit} called on the FX
     * thread blocks that thread until this hook returns. So it never waits
     * on, or posts to, the FX thread: a post is dropped, without an error,
     * where the toolkit has gone, never runs where the FX thread is blocked
     * in {@code System.exit}, and races the JVM's end where that thread runs
     * on; and a wait for one would stall the exit in the first case and
     * deadlock it in the second. Called once, from {@link #initialize()},
     * right after the project manager is built; a JVM already shutting down
     * refuses it, which is logged at FINE.
     *
     * <p>Story 336 (Goals bullet 9; story 331, ruling N1): the registered hook
     * is handed to the application's log manager, which holds the JDK's
     * shutdown reset of the log sink until this hook returns, at most 35 s
     * ({@link ProjectManager#EXIT_WRITE_WAIT} plus
     * {@link ExitHoldingLogManager#HOLD_MARGIN}), so the wait's own lines reach
     * the log file. A refused registration registers no hold, and the log
     * then resets at once.</p>
     *
     * @param manager the project manager whose writers the hook waits for
     */
    static void registerExitWriteWait(ProjectManager manager) {
        Thread hook = Thread.ofPlatform().name("daw-exit-write-wait").unstarted(manager::awaitWritesBeforeExit);
        try {
            Runtime.getRuntime().addShutdownHook(hook);
            ExitHoldingLogManager.holdShutdownResetFor(hook, ProjectManager.EXIT_WRITE_WAIT);
        } catch (IllegalStateException shuttingDown) {
            LOG.log(Level.FINE, "The JVM is already shutting down; no wait for the writes before the exit was"
                    + " registered", shuttingDown);
        }
    }

    /** Runs every lifetime cleanup before propagating the first teardown failure. */
    static void runWindowTeardown(Runnable first, Runnable... remaining) {
        Throwable failure = null;
        try {
            first.run();
        } catch (RuntimeException | Error e) {
            failure = e;
        } finally {
            for (Runnable cleanup : remaining) {
                try {
                    cleanup.run();
                } catch (RuntimeException | Error e) {
                    if (failure == null) {
                        failure = e;
                    } else if (failure != e) {
                        failure.addSuppressed(e);
                    }
                }
            }
        }
        if (failure instanceof RuntimeException exception) {
            throw exception;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }

    /** Captures the complete actionable toast contract without a JavaFX dependency. */
    @FunctionalInterface
    interface ActionNotificationSink {
        void show(NotificationLevel level,
                  String message,
                  String actionLabel,
                  Runnable action);
    }

    /**
     * Story 335 — the checkpoint configuration the window's one
     * {@link CheckpointManager} is constructed with: the persisted autosave
     * interval, with {@link AutoSaveConfig#DEFAULT}'s cap and enablement. The
     * Settings Apply reconfigures the interval later
     * ({@link LiveSettingsApplier}).
     *
     * @param settings the persisted settings
     * @return the startup checkpoint configuration
     */
    static AutoSaveConfig startupAutoSaveConfig(SettingsModel settings) {
        return new AutoSaveConfig(java.time.Duration.ofSeconds(settings.getAutoSaveIntervalSeconds()),
                AutoSaveConfig.DEFAULT.maxCheckpoints(), AutoSaveConfig.DEFAULT.enabled());
    }

    /**
     * Story 335 (studio ruling R6) — applies the persisted UI scale at launch.
     * The model has already snapped an off-step value to the nearest step, so
     * the theme manager receives an exact step; {@code DawApplication} then
     * applies the manager's ordered list (ending with the scale sheet) to the
     * primary scene before {@code show()}.
     *
     * @param settings   the persisted settings
     * @param appearance the theme manager that styles every window
     */
    static void applyStartupUiScale(SettingsModel settings, ThemeManager appearance) {
        appearance.setUiScale(UiScale.ofFactor(settings.getUiScale()));
    }

    /**
     * Story 335 (studio ruling R6) — "content that does not fit scrolls": the
     * transport bar sits in a horizontal {@link ScrollPane}.
     * Its minimum width follows the viewport, so when it fits it fills the
     * window exactly as before (the spacer pushes the status label right), and
     * when it does not it scrolls from x&nbsp;=&nbsp;0 — Play, Stop and Record,
     * the first group, are visible at the scroll origin. While it overflows,
     * the scroller reserves its scroll bar's height so the bar never covers
     * the buttons.
     *
     * <p>The scroller never takes the keyboard focus (review 2b-java B1).
     * {@code ScrollPaneBehavior} requests focus for its {@code ScrollPane} on
     * every press that reaches it and, while the pane is focused, consumes
     * Space, Home, End, the arrows and Page Up/Down, so the window's
     * Play/Pause and Skip to Start/End accelerators (which run only for an
     * unconsumed key) would stop firing. A press that the bar's children
     * leave unconsumed (a label, the spacer, the bar's own background) ends
     * at the bar, so the focus stays where it was, as when the bar was a
     * plain {@code HBox}. A press on the scroller's own scroll bar does not
     * focus the scroller either, for two reasons in JavaFX itself: the scroll
     * bar's skin keeps {@code SkinBase}'s default of consuming every mouse
     * event that reaches its control, so no press on the thumb, the track or
     * an arrow bubbles up to {@code ScrollPaneBehavior}; and
     * {@code ScrollPaneSkin}'s own press filter on its scroll bars requests
     * focus only for a focus-traversable {@code ScrollPane}, which the FXML's
     * {@code focusTraversable="false"} rules out. Making the scroller
     * focus-traversable, or giving its scroll bars a skin that lets presses
     * through, would let a press there take the focus again.
     * {@code UiScaleLayoutTest} pins both presses.</p>
     *
     * <p>Package-private so the layout test drives the production wiring on
     * the loaded FXML.</p>
     *
     * @param scroller     the {@code transport-bar-scroller}
     * @param transportBar the {@code transport-bar} it scrolls
     */
    static void installTransportBarScroll(ScrollPane scroller, Region transportBar) {
        if (scroller == null || transportBar == null) {
            return;
        }
        transportBar.addEventHandler(MouseEvent.MOUSE_PRESSED, MouseEvent::consume);
        transportBar.minWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                () -> scroller.getViewportBounds().getWidth(), scroller.viewportBoundsProperty()));
        javafx.beans.InvalidationListener reserveScrollBar = _ -> {
            boolean overflows = transportBar.getWidth() > scroller.getViewportBounds().getWidth() + 0.5;
            // A positive minimum viewport height makes an AS_NEEDED scroller
            // count its horizontal bar in its preferred height
            // (ScrollPaneSkin.computeHsbSizeHint); at zero, the bar's height is
            // not reserved, exactly as before the bar could scroll.
            double minViewportHeight = overflows ? 1 : 0;
            if (scroller.getMinViewportHeight() != minViewportHeight) {
                scroller.setMinViewportHeight(minViewportHeight);
            }
        };
        transportBar.widthProperty().addListener(reserveScrollBar);
        scroller.viewportBoundsProperty().addListener(reserveScrollBar);
    }

    /**
     * Applies persisted audio preferences and exposes any failure through the
     * injected actionable-notification seam. Production marshals that seam
     * through {@link FxDispatcher}; this worker never touches JavaFX itself.
     */
    static Thread applyStartupAudioSettings(
            SettingsModel settings,
            AudioEngineController controller,
            ActionNotificationSink notificationSink,
            Runnable openAudioSettings) {
        Objects.requireNonNull(settings, "settings must not be null");
        Objects.requireNonNull(controller, "controller must not be null");
        Objects.requireNonNull(notificationSink, "notificationSink must not be null");
        Objects.requireNonNull(openAudioSettings, "openAudioSettings must not be null");
        Thread worker = Thread.ofVirtual().name("daw-startup-audio-configuration").unstarted(() -> {
            String backend = "<configured backend>";
            String inputDevice = "";
            String outputDevice = "";
            try {
                backend = configuredAudioBackend(settings, controller);
                inputDevice = settings.getAudioInputDevice();
                outputDevice = settings.getAudioOutputDevice();
                controller.applyConfiguration(audioConfigurationRequest(settings, backend));
                if (settings.getAudioBackend().isBlank()) {
                    // The blank reached the controller as the provisioned name, so only this caller knows.
                    controller.onSettingsAppliedWithoutABackend();
                }
                controller.applySrcQuality(settings.getSrcQuality());
            } catch (RuntimeException failure) {
                LOG.log(Level.WARNING,
                        "Failed to apply persisted audio configuration at startup", failure);
                String displayInput = configuredValue(inputDevice);
                String displayOutput = configuredValue(outputDevice);
                String endpoint = displayInput.equals(displayOutput)
                        ? "backend '" + backend + "' device '" + displayOutput + "'"
                        : "backend '" + backend + "' input device '" + displayInput
                                + "' / output device '" + displayOutput + "'";
                String reason = failure.getMessage() == null
                        || failure.getMessage().isBlank()
                        ? "the saved configuration was rejected"
                        : failure.getMessage();
                notificationSink.show(
                        NotificationLevel.ERROR,
                        "Startup audio configuration failed for " + endpoint + ": " + reason
                                + ". Reconnect the device or choose another in Audio Settings.",
                        NotificationBarSink.OPEN_AUDIO_SETTINGS,
                        openAudioSettings);
            }
        });
        worker.start();
        return worker;
    }

    private static String configuredValue(String value) {
        return value == null || value.isBlank() ? "<default>" : value;
    }

    /**
     * The audio configuration the persisted settings ask for — what startup
     * applies and what Restart Audio Engine re-applies (story 337, ruling E12).
     *
     * @param settings   the persisted settings
     * @param controller the controller, which names the provisioned backend for a blank persisted one
     * @return the request
     */
    static AudioEngineController.Request audioConfigurationRequest(SettingsModel settings,
                                                                   AudioEngineController controller) {
        return audioConfigurationRequest(settings, configuredAudioBackend(settings, controller));
    }

    private static AudioEngineController.Request audioConfigurationRequest(SettingsModel settings, String backend) {
        return new AudioEngineController.Request(
                backend,
                settings.getAudioInputDevice(),
                settings.getAudioOutputDevice(),
                com.benesquivelmusic.daw.sdk.audio.SampleRate.fromHz((int) settings.getSampleRate()),
                settings.getBufferSize(),
                settings.getBitDepth(),
                settings.getWorkerPoolSize());
    }

    /**
     * The backend the persisted settings name. Story 316 review: a blank
     * persisted backend means "keep what is provisioned" — the backend the
     * next open will try. Not {@code getActiveBackendName()}: nothing is
     * streaming at startup, so that honestly answers {@code BACKEND_NONE}.
     */
    private static String configuredAudioBackend(SettingsModel settings, AudioEngineController controller) {
        String persistedBackend = settings.getAudioBackend();
        return persistedBackend.isBlank() ? controller.getProvisionedBackendName() : persistedBackend;
    }

    /**
     * Restart Audio Engine (story 337, rulings E12 and E13): the Settings ▸
     * Apply path, {@link AudioEngineController#applyConfiguration}, with the
     * configuration the persisted settings ask for, on the window's controller
     * — which takes the configuration lease and the record guard (it asks
     * before ending a take in flight), stops and quiesces the stream, restarts
     * the engine, and reopens only a stream that was open. When it succeeded —
     * it returned normally and, if a stream was open when it began, one is
     * open again (story 337, ruling E62) — the window's engine fault clears.
     * A stream a driver's reset stopped counts as open while its reopen
     * waits for a driver's control panel (ruling E288): the restart ends
     * that wait, and while the panel refuses its open it has not succeeded.
     * FX thread; the restart itself runs on its own virtual thread.
     *
     * @return the restart's thread, already started
     * @throws IllegalStateException in a window that never ran {@link #initialize()}
     */
    public Thread restartAudioEngine() {
        if (settingsModel == null || audioEngineController == null) {
            throw new IllegalStateException("the window has no audio engine controller to restart");
        }
        return restartAudioEngine(settingsModel, audioEngineController, () -> {
            AudioEngine engine = audioEngine;
            return (engine != null && engine.isStreamOpen()) || audioEngineController.isAStreamAwaitingItsReopen();
        }, () -> FxDispatcher.runOnFx(fxDispatcher,
                () -> audioHealthDrain().ifPresent(AudioHealthDrain::clearEngineFault)));
    }

    /**
     * Restarts the audio engine on a virtual thread named
     * {@value #RESTART_AUDIO_ENGINE_THREAD} (story 337, ruling E12): applies
     * {@link #audioConfigurationRequest(SettingsModel, AudioEngineController)}
     * through {@code controller} and then, when the restart succeeded, runs
     * {@code onRestarted}. Never on the FX thread or the render drive; it
     * never moves the transport and never starts playback or recording. A
     * declined record guard keeps the take: no restart, nothing more shown. A
     * failed restart runs nothing more — the controller has already logged and
     * shown its own failure — and is logged once more here; a request the
     * settings cannot build is not caught, so it reaches the thread's
     * uncaught-exception handler. A restart that returned normally but left
     * closed a stream that was open when it began did not succeed either —
     * the controller swallowed a failed reopen after logging and showing it,
     * or the record guard's Stop closed the stream and the controller, finding
     * none open, reopened nothing — so nothing more runs (story 337, ruling
     * E62).
     *
     * @param settings    the persisted settings
     * @param controller  the audio engine controller
     * @param streamOpen  whether the engine's stream is open, read on the restart's thread before the restart
     *                    and after it
     * @param onRestarted what runs when the restart succeeded — it returned normally and, if a stream was open
     *                    when it began, one is open again — on the restart's thread
     * @return the restart's thread, already started
     */
    static Thread restartAudioEngine(SettingsModel settings, AudioEngineController controller,
                                     BooleanSupplier streamOpen, Runnable onRestarted) {
        Objects.requireNonNull(settings, "settings must not be null");
        Objects.requireNonNull(controller, "controller must not be null");
        Objects.requireNonNull(streamOpen, "streamOpen must not be null");
        Objects.requireNonNull(onRestarted, "onRestarted must not be null");
        Thread worker = Thread.ofVirtual().name(RESTART_AUDIO_ENGINE_THREAD).unstarted(() -> {
            AudioEngineController.Request request = audioConfigurationRequest(settings, controller);
            boolean wasOpen = streamOpen.getAsBoolean();
            try {
                controller.applyConfiguration(request);
            } catch (AudioConfigurationDeclinedException declined) {
                // Story 337, ruling E12: the take was kept — no restart, and no toast of its own.
                LOG.log(Level.FINE, "Restart Audio Engine was declined: the take is still recording", declined);
                return;
            } catch (RuntimeException failure) {
                LOG.log(Level.WARNING, "Restart Audio Engine failed", failure);
                return;
            }
            if (wasOpen && !streamOpen.getAsBoolean()) {
                // The stream that was open is closed: the controller swallowed a failed reopen after logging and
                // showing it, or the record guard's Stop closed the stream and nothing reopened it. Not a successful
                // restart (story 337, ruling E62).
                return;
            }
            onRestarted.run();
        });
        worker.start();
        return worker;
    }

    private void createToolbarAppearanceController() {
        toolbarAppearanceController = new ToolbarAppearanceController(
                new ToolbarAppearanceController.TransportButtons(
                        skipBackButton, playButton, stopButton,
                        recordButton, skipForwardButton, loopButton, loopRecordButton, metronomeButton),
                new ToolbarAppearanceController.ToolbarButtons(
                        addAudioTrackButton, addMidiTrackButton, undoButton,
                        redoButton, snapButton, saveButton, pluginsButton),
                new ToolbarAppearanceController.AppearanceLabels(
                        statusLabel, timeDisplay, tracksPanelHeader,
                        arrangementPanelHeader, arrangementPlaceholder,
                        monitoringLabel, statusBarLabel,
                        ioRoutingLabel, recIndicator),
                new ToolbarAppearanceController.OverflowGroups(
                        utilityGroup, undoRedoGroup),
                rootPane, keyBindingManager, ThemeManager.getDefault().uiScaleProperty());
    }

    /**
     * Story 134 — Pre-Roll / Post-Roll transport bar controls. Builds the
     * toggle buttons + bar-count spinners and inserts them into
     * {@link #transportGroup}, immediately after the existing transport
     * buttons (skip / play / pause / stop / record / loop). On subsequent
     * project rebuilds the previous controls are replaced so the new
     * {@link TransportController} owns the listener wiring.
     */
    private HBox preRollPostRollControlsContainer;

    /**
     * Story 338 (ruling E32) — puts the clock badge in the
     * transport bar immediately before the transport status label, so the
     * device and clock facts read together. Once per window; also called by
     * {@code UiScaleLayoutTest}. FX thread.
     *
     * @param transportBar the transport bar
     * @param statusLabel  its transport status label
     * @param indicator    the badge
     */
    static void mountClockStatusIndicator(HBox transportBar, Node statusLabel, ClockStatusIndicator indicator) {
        if (transportBar == null || indicator == null) {
            return;
        }
        int at = transportBar.getChildren().indexOf(statusLabel);
        transportBar.getChildren().add(at < 0 ? transportBar.getChildren().size() : at, indicator);
    }

    /**
     * Makes the clock badge follow the window's engine: a pulse participant
     * that derives what it shows, the device loss included, from the
     * engine's and the controller's levels on every pulse, the stream-opened
     * callback that starts a new stream for it, and a source read after
     * every clock-source selection. The badge follows neither the window's
     * engine state, which can report a loss after a Reconnect reopened the
     * stream, nor the controller's clock-lock events. FX thread.
     *
     * @param indicator  the badge
     * @param controller the window's engine controller
     * @param dispatcher the window's dispatcher
     * @return what undoes it, for the window's disposal: both callbacks and
     *         the pulse participant removed, the badge disposed
     */
    static Runnable installClockStatusIndicator(ClockStatusIndicator indicator,
                                                DefaultAudioEngineController controller,
                                                FxDispatcher dispatcher) {
        Runnable pulseRemoval = dispatcher.addPulseParticipant(indicator::pulse);
        controller.setStreamOpenedCallback(indicator::streamOpened);
        controller.setClockSourceSelectedCallback(indicator::refresh);
        return () -> {
            controller.setStreamOpenedCallback(null);
            controller.setClockSourceSelectedCallback(null);
            pulseRemoval.run();
            indicator.dispose();
        };
    }

    private void mountPreRollPostRollControls() {
        if (transportGroup == null || transportController == null) {
            return;
        }
        Node parent = transportGroup.getParent();
        if (!(parent instanceof HBox transportBar)) {
            return;
        }
        if (preRollPostRollControlsContainer != null) {
            transportBar.getChildren().remove(preRollPostRollControlsContainer);
        }
        preRollPostRollControlsContainer =
                transportController.createPreRollPostRollControls();
        int idx = transportBar.getChildren().indexOf(transportGroup);
        transportBar.getChildren().add(idx + 1, preRollPostRollControlsContainer);
    }

    private void createTransportController() {
        // Story 293 — direct functional dependencies replace the retired Host.
        // These read live collaborators (view-nav, metronome, audio-engine,
        // settings) that may be null at construction or change over the
        // controller's life, so each is a Supplier/functional seam — mirroring
        // what the former Host closed over lazily. The dead metronome() method
        // is dropped (it was never invoked). flashMidiActivity is called from
        // the MIDI receiver thread; the controller marshals it via the
        // dispatcher.
        // Story 315 — the time-ticker runnables are gone (the time display is
        // bound to the beats→time projection by the binder) and the Stop/Loop
        // buttons are binder-owned, so the controller no longer receives them.
        // Story 323 review — the controller being replaced belongs to the
        // project being replaced; it is retired below.
        TransportController previous = transportController;
        transportController = new TransportController(
                project, audioEngine, undoManager, notificationBar,
                statusLabel, statusBarLabel, recIndicator,
                playButton, recordButton,
                () -> viewNavigationController != null
                        ? viewNavigationController.isSnapEnabled() : snapEnabled,
                () -> viewNavigationController != null
                        ? viewNavigationController.getGridResolution() : gridResolution,
                () -> metronomeController != null
                        ? metronomeController.getCountInMode() : CountInMode.OFF,
                this::flashTrackArmButton,
                () -> settingsModel.isApplyLatencyCompensation(),
                () -> audioEngineController != null
                        ? audioEngineController.reportedLatency()
                        : com.benesquivelmusic.daw.sdk.audio.RoundTripLatency.UNKNOWN,
                this::onOpenAudioSettings,
                dispatcher());
        transportController.setProjectActionsAllowed(this::projectActionsAllowed);
        if (audioEngineController instanceof DefaultAudioEngineController controller) {
            transportController.recordCoordinator().setLatencyCalibrationSupplier(controller::recordingLatencyCalibration);
            transportController.recordCoordinator().setResyncDatesOwed(controller.xrunJournal()::resyncDatesOwed);
            controller.setRecordConfigurationGuard(() -> transportController.recordCoordinator().requestConfigurationChange());
            controller.setConfigurationActivityCallback(() -> {
                if (transportController != null) transportController.recordCoordinator().refreshRecordAvailability();
            });
            transportController.recordCoordinator().setConfigurationInProgressCheck(controller::isConfigurationChangeInProgress);
        }
        if (transportVM != null) {
            transportVM.bindRecordState(transportController.recordCoordinator().stateProperty(),
                    transportController.recordCoordinator().recordAvailableProperty());
        }
        // A take the previous controller is still writing must not be
        // published into the replaced project when it finishes
        // (TransportController#retire).
        if (previous != null) {
            previous.retire();
        }
    }

    /**
     * Story 323 review — whether the CURRENT transport controller still has a
     * take being written to disk; read by {@link ProjectLifecycleController}
     * at every in-app door that replaces the open project, which it refuses
     * while this is {@code true} (Recording Reliability book §5.2). The exit
     * protocol reads the same controller's answer
     * ({@code ExitCoordinator.TakeFacts.of}) and waits for the take before it
     * saves, seals or releases anything (story 333, ruling R1). FX thread.
     */
    private boolean isTakeBeingWritten() {
        return transportController != null && transportController.isTakeBeingWritten();
    }

    /**
     * Story 323 review — whether the CURRENT transport controller has a
     * recording in flight; read by {@link ProjectLifecycleController} at the
     * same doors as {@link #isTakeBeingWritten()}, which it refuses while
     * this is {@code true} (Recording Reliability book §5.2). The exit
     * protocol reads the same controller's answer, a count-in included, and
     * asks first whether to stop the take (story 333, ruling R1). FX thread.
     */
    private boolean isRecordingInFlight() {
        return transportController != null && transportController.isRecordingInFlight();
    }

    /**
     * Story 322 — builds the ONE session-level input selection (Audio Engine
     * Wiring Design Book §5.6 "Per-track input device"): a read-only view of
     * the persisted session input in the app-scoped settings, which the input
     * dialogs use as their preselection fallback. App-scoped like its
     * collaborators: it survives project rebuilds and is handed to the
     * track-strip and track-creation controllers on every (re)construction.
     */
    private void createSessionInputSelection() {
        sessionInputSelection = new SettingsBackedSessionInputSelection(settingsModel);
    }

    private void status(String text, DawIcon icon) {
        statusBarLabel.setText(text);
        if (icon != null) { statusBarLabel.setGraphic(IconNode.of(icon, 12)); }
    }

    private void flashTrackArmButton(Track track) {
        for (Node child : trackListPanel.getChildren()) {
            if (child.getUserData() == track) {
                Node armBtn = child.lookup(".track-arm-button");
                if (armBtn != null
                        && MotionManager.getDefault().isAnimationAllowed()) {
                    // Decorative arm-button flash — transitional motion,
                    // gated by global Reduce Motion (story 279).
                    FadeTransition flash = new FadeTransition(Duration.millis(120), armBtn);
                    flash.setFromValue(0.4);
                    flash.setToValue(1.0);
                    flash.play();
                }
                break;
            }
        }
    }

    /**
     * Binds every {@link MetronomePlugin} insert of {@code project} to
     * {@code engineMetronome} (story 334, critique J3): a project read binds
     * a first-party Metronome plugin to the project's own metronome only so
     * its slot can be built, but the engine renders the application's — the
     * one an insert made in session is bound to. Its stored bypass is then
     * applied to the engine's metronome, through the slot, as at insert.
     * Every door that installs a project reaches it, a snapshot restore too:
     * each rebuilds the UI through {@link #handleProjectRebuild()}.
     * Package-private + {@code static} for tests.
     *
     * @param project         the project just installed
     * @param engineMetronome the metronome the audio engine renders
     */
    static void bindMetronomePlugins(DawProject project, Metronome engineMetronome) {
        Objects.requireNonNull(engineMetronome, "engineMetronome must not be null");
        List<MixerChannel> channels = new ArrayList<>(project.getMixer().getChannels());
        channels.addAll(project.getMixer().getReturnBuses());
        channels.add(project.getMixer().getMasterChannel());
        for (MixerChannel channel : channels) {
            for (InsertSlot slot : channel.getInsertSlots()) {
                if (slot.getPlugin() instanceof MetronomePlugin plugin && plugin.getMetronome() != engineMetronome) {
                    Metronome bound = plugin.getMetronome();
                    if (bound != null) {
                        bound.releasePluginBypass(slot);
                    }
                    plugin.bindMetronome(engineMetronome);
                    slot.setBypassed(slot.isBypassed());
                }
            }
        }
    }

    private void createMetronomeController(Preferences prefs) {
        // Story 135 — share a single MetronomeSideOutputRouter across the app
        // so the click-to-cue routing chosen in the Recording settings
        // category survives project reloads and is observable by the audio
        // engine through the same instance.
        if (metronomeSideOutputRouter == null) {
            metronomeSideOutputRouter =
                    new com.benesquivelmusic.daw.core.recording.MetronomeSideOutputRouter();
        }
        // Story 136 — wire the metronome, the side-output router, and the
        // project's cue bus manager into the audio engine so its
        // per-buffer render path invokes router.route(...) on every
        // scheduled beat. The MetronomeController and the engine now
        // share the same router instance, so dialog edits take effect
        // on the next audio block without restart.
        if (audioEngine != null) {
            audioEngine.setMetronome(metronome);
            audioEngine.setMetronomeSideOutputRouter(metronomeSideOutputRouter);
            audioEngine.setCueBusManager(
                    project == null ? null : project.getCueBusManager());
        }
        metronomeController = new MetronomeController(
                metronome, metronomeButton, notificationBar,
                statusBarLabel, prefs.node("metronome"),
                new MetronomeSettingsStore(),
                () -> project == null ? null : project.getCueBusManager(),
                () -> metronomeSideOutputRouter);
        // Story 308 §7 Stage 4 — "Click Routing…" deep-links into the
        // Settings surface's Recording category (dialog absorbed).
        metronomeController.setClickRoutingSettingsOpener(this::onOpenRecordingSettings);
    }

    /**
     * Opens Settings at its Recording category, for whichever surface offers
     * it, such as the metronome menu's Click Routing item. Refused as
     * {@link #onOpenSettings()} is, whichever asked (PR #989 review
     * 5711460812).
     */
    void onOpenRecordingSettings() {
        if (!projectActionsAllowed()) return;
        status("Opening recording settings...", DawIcon.METRONOME);
        SettingsDialog dialog = createSettingsDialog();
        dialog.selectCategory("recording");
        dialog.showAndWait();
        status("Recording settings closed", DawIcon.STATUS);
    }

    /** Story 135 — shared side-output router; lazily created in
     *  {@link #createMetronomeController(Preferences)}. */
    private com.benesquivelmusic.daw.core.recording.MetronomeSideOutputRouter
            metronomeSideOutputRouter;

    private void createAnimationController() {
        animationController = new AnimationController(
                playButton, recordButton,
                new Button[]{
                        skipBackButton, playButton, stopButton, recordButton,
                        skipForwardButton, loopButton, loopRecordButton, metronomeButton,
                        addAudioTrackButton, addMidiTrackButton,
                        undoButton, redoButton, snapButton, saveButton, pluginsButton},
                () -> project.getTransport().getState());
    }

    private void createProjectLifecycleController() {
        projectLifecycleController = new ProjectLifecycleController(
                projectManager, sessionInterchangeController, notificationBar,
                projectOperationProgress, rootPane, trackListPanel,
                // Story 294 — direct functional deps replace the callback-up
                // ProjectLifecycleController.Host (§4.2/§9). The swappable
                // project / undo manager are live Suppliers (a load is reflected
                // without rebuilding this controller); dirty is no longer a poke
                // — the controller calls DawProject.markDirty()/markClean()
                // through the project supplier (§1.2 "one dirty bit").
                new ProjectLifecycleController.Deps(
                        () -> project,
                        this::replacePluginProject,
                        () -> undoManager,
                        um -> undoManager = um,
                        () -> trackCreationController.resetCounters(),
                        () -> historyPanelController.rebuild(),
                        this::handleProjectRebuild,
                        this::captureLayoutJsonForSave,
                        json -> { if (layoutManager != null) { layoutManager.fromJson(json); } },
                        // Story 329 — the arrangement repaint the open project's
                        // audio runs once per drain of loaded clip audio.
                        this::repaintArrangementCanvas),
                new ProjectArchiver(),
                dispatcher());
        // Story 323 review — no in-app door replaces the open project while a
        // recording is in flight or a take is still being written to disk.
        // Method references, so every check reads the transport controller
        // that is current at that moment.
        projectLifecycleController.setTakeBeingWrittenCheck(this::isTakeBeingWritten);
        projectLifecycleController.setRecordingInFlightCheck(this::isRecordingInFlight);
        // PR #989 review 5711460812 — the missing-assets relink edits the
        // project, so it reads the window's edit gate.
        projectLifecycleController.setProjectActionsAllowed(this::projectActionsAllowed);
        // Story 335 (studio ruling R4.1) — a new empty project takes the
        // persisted default tempo, read when the project is built.
        projectLifecycleController.setNewProjectTempo(settingsModel::getDefaultTempo);
        // Story 333 — New creates its project's folder off the FX thread, after the UI was rebuilt for the
        // new project: the folder-dependent part of that rebuild follows once the folder exists.
        projectLifecycleController.setProjectFolderChangedHook(this::projectFolderChanged);
        // A relink landing prepares its new audio once, after every clip of the source holds it
        // (342-R109, 342-R115). The engine is built once, so it is captured once.
        if (audioEngine != null) {
            projectLifecycleController.setRelinkedAudioPreparer(audioEngine::preparePlaybackConversions);
        }
        // Story 329 (D15) — "Relink Missing Assets…" follows the open's report.
        // The owner lives as long as this controller: the listener is never removed.
        projectLifecycleController.openProjectAudio().addChangeListener(this::syncMenuStateIfPresent);
        // Story 298 — the journal-open hook: on every open / new, atomically
        // close the prior project's journal (sealing its segments into the
        // outgoing session) then open the new one — all off the FX thread on a
        // single virtual thread, with the coordinator serialising the
        // close-then-open so fast successive opens cannot interleave. The
        // outgoing session is captured HERE, synchronously on the FX thread,
        // because the hook fires at the end of the project load BEFORE
        // refreshSessionManager's queued postFx swaps activeSession to the new
        // project; passing the captured value avoids reading activeSession from
        // a background thread. A no-op when journaled persistence is disabled.
        if (projectJournalCoordinator != null && projectLifecycleController != null) {
            projectLifecycleController.enableRecoveryGate(
                    () -> settingsModel != null && settingsModel.isUseJournaledPersistence(),
                    this::prepareDoorJournalClose, projectJournalCoordinator::openForRequired);
            projectLifecycleController.setJournalOpenHook(projectDir -> {
                com.benesquivelmusic.daw.core.session.WorkingSession outgoing = activeSession;
                Thread.ofVirtual().name("daw-journal-reopen")
                        .start(() -> projectJournalCoordinator.reopenFor(projectDir, outgoing));
            });
        }
        if (snapshotsController != null && projectLifecycleController != null) {
            projectLifecycleController.setNamedSnapshotCreatedHook(() -> {
                snapshotsController.refreshBrowser();
                refreshSessionManager(false);
            });
        }
        createSaveAsFlow();
    }

    /**
     * Story 333 — File ▸ Save As…: the journal ending over this controller's
     * live session facts, the closer of the open folder, and the Save As
     * flow over the lifecycle controller, installed on it. Nothing here
     * opens a journal for a copy opened after Save As's Continue (ruling 2
     * OQ-1, constraint 1): the flow opens the copy's journal itself, once,
     * and only when it may.
     */
    private void createSaveAsFlow() {
        if (projectJournalCoordinator == null || projectLifecycleController == null) {
            return;
        }
        SessionJournalEnding journalEnding = new SessionJournalEnding(projectJournalCoordinator, sessionManager,
                () -> activeSession, () -> activeSessionProjectDir, () -> sessionOpening,
                this::currentProjectFolder, java.time.InstantSource.system());
        projectFolderCloser = new ProjectFolderCloser(projectManager, projectJournalCoordinator, journalEnding,
                () -> project, dispatcher());
        java.util.function.Supplier<java.util.Optional<javafx.stage.Window>> owner = this::mainWindow;
        saveAsFlow = new SaveAsFlow(new SaveAsFlow.Deps(projectManager,
                projectLifecycleController.saveAsLifecycle(), projectFolderCloser,
                projectLifecycleController.closePrompts(), SaveAsTargetPrompt.saveDialog(owner), notificationBar,
                dispatcher(), () -> project, this::captureLayoutJsonForSave, CloseTimers.onFx(dispatcher()),
                java.time.InstantSource.system(), java.time.ZoneId.systemDefault(), owner,
                ProjectLifecycleController::workspaceRoot));
        projectLifecycleController.setSaveAsFlow(saveAsFlow);
    }

    /**
     * The doors' journal close (story 298; story 333, ruling 2 OQ-1,
     * constraint 2), prepared on the FX thread when a door is about to
     * replace the open project — the recorder detached from the bus, the
     * outgoing session captured — and run where the door's worker runs the
     * returned close. It ends the coordinator's journal only when that
     * journal is the project manager's open folder's, the folder the door
     * closes: another folder's journal is not this door's to seal (after Save
     * As's Continue the coordinator may still hold the original's), so the
     * close then does nothing — {@code closeCurrentFor(null, …)} returns at
     * once, before the coordinator's lock. Package-private: a test runs it
     * over a partial controller. FX thread.
     *
     * @return the journal close, to run off the FX thread
     */
    Runnable prepareDoorJournalClose() {
        Path closingFolder = currentProjectFolder();
        Path journalDirectory = projectJournalCoordinator.currentProjectDirectory();
        Path journalOfTheFolder = closingFolder != null && closingFolder.equals(journalDirectory)
                ? journalDirectory : null;
        com.benesquivelmusic.daw.core.session.WorkingSession outgoing =
                journalOfTheFolder != null && journalOfTheFolder.equals(activeSessionProjectDir) ? activeSession : null;
        projectJournalCoordinator.detachFromBus();
        return () -> projectJournalCoordinator.closeCurrentFor(journalOfTheFolder, outgoing);
    }

    /** The project manager's open folder, or {@code null}. */
    private java.nio.file.Path currentProjectFolder() {
        com.benesquivelmusic.daw.core.persistence.ProjectMetadata open =
                projectManager == null ? null : projectManager.getCurrentProject();
        return open == null ? null : open.projectPath();
    }

    /** The main window, when the UI is shown. */
    private java.util.Optional<javafx.stage.Window> mainWindow() {
        return java.util.Optional.ofNullable(rootPane == null || rootPane.getScene() == null ? null
                : rootPane.getScene().getWindow());
    }

    /**
     * Story 296 — shows the §4.1 Welcome screen on launch when no project is
     * open on disk ({@code projectManager.getCurrentProject() == null}, which is
     * true at a fresh start: the in-memory Untitled project is not yet an
     * on-disk project). Called by {@code DawApplication} right after the primary
     * stage is shown, so the Welcome opens as an owned window over the main
     * scene. Recover lists projects whose lock shows an unclean exit; Continue
     * lists recent projects; Start offers New / Open / Restore / Import.
     */
    public void showWelcomeIfNoProjectOpen() {
        // Story 309 §4.D — the first-run wizard auto-shows exactly once,
        // before the Welcome flow (its showAndWait completes first).
        maybeShowFirstRunWizard();
        if (projectManager != null
                && projectManager.getCurrentProject() == null
                && projectLifecycleController != null) {
            projectLifecycleController.showWelcome();
        }
    }

    /**
     * Story 309 §4.D — auto-shows the first-run wizard when the
     * {@link SettingsModel} first-run flag is unset (the pure
     * {@link FirstRunWizard#shouldAutoShow} seam decides). Completing or
     * skipping sets the flag, so this fires at most once per install.
     */
    private void maybeShowFirstRunWizard() {
        if (settingsModel != null && FirstRunWizard.shouldAutoShow(settingsModel)) {
            showSetupWizard();
        }
    }

    /**
     * Story 309 §4.D — shows the first-run wizard (auto-show at startup,
     * and re-openable from Settings ▸ General ▸ Startup via the
     * {@code setOnRunSetupWizard} seam). The wizard is a thin linear
     * sequencer over the catalogue descriptors; Finish routes the
     * collected values through {@link #applyWizardEdits} — the settings
     * dialog's existing Apply path — while Skip applies nothing.
     */
    void showSetupWizard() {
        FirstRunWizard wizard = new FirstRunWizard(
                SettingsCatalogue.create(), settingsModel, audioEngineController);
        FirstRunWizardHost host = new FirstRunWizardHost(
                wizard, this::applyWizardEdits, this::showWizardRestartNotice);
        if (rootPane != null && rootPane.getScene() != null) {
            Window owner = rootPane.getScene().getWindow();
            if (owner != null) {
                host.initOwner(owner);
            }
        }
        host.showAndWait();
    }

    /**
     * Story 309 §4.D — bulk-applies the wizard's collected values through
     * the SAME Apply path as manual edits: seed a fully wired settings
     * dialog's shell rows as pending edits, then {@code applySettings()}
     * (persistence + the SettingsApplied publish + engine-reconfigure +
     * {@link LiveSettingsApplier} all ride along; values identical to the
     * persisted ones stay non-pending and write nothing). The dialog is
     * never shown. Its backup and audio authorities remain attached until the
     * returned per-apply completion settles, then disk-usage and device
     * discovery are detached on the same FX-thread continuation.
     */
    private CompletionStage<Optional<String>> applyWizardEdits(
            java.util.Map<String, Object> edits) {
        return applyWizardEdits(createSettingsDialog(), edits);
    }

    static CompletionStage<Optional<String>> applyWizardEdits(
            SettingsDialog dialog, java.util.Map<String, Object> edits) {
        Objects.requireNonNull(dialog, "dialog must not be null");
        Objects.requireNonNull(edits, "edits must not be null");
        try {
            var shell = dialog.getShell();
            edits.forEach((id, value) ->
                    shell.settingRow(id).ifPresent(row -> row.setValue(value)));
            Optional<String> restartNotice = shell.isRestartBannerVisible()
                    ? Optional.of(shell.restartBannerText()) : Optional.empty();
            // Story 335 (studio ruling-2) — Finish stages and commits in one
            // action: a bulk Apply, which never writes a non-pristine project's tempo.
            return dialog.applyBulkSettingsAsync()
                    .thenApply(_ -> restartNotice)
                    .whenComplete((_, _) -> detachWizardSettingsDialog(dialog));
        } catch (RuntimeException | Error failure) {
            detachWizardSettingsDialog(dialog);
            throw failure;
        }
    }

    private static void detachWizardSettingsDialog(SettingsDialog dialog) {
        try {
            dialog.setBackupSettingsAccess(null);
        } finally {
            dialog.setAudioEngineController(null);
        }
    }

    private void showWizardRestartNotice(String message) {
        notificationBar.show(NotificationLevel.WARNING, message);
    }

    /**
     * Story 282 — captures the live Mission-Control layout JSON to embed in the
     * project file before save (the {@code ProjectLifecycleController.Deps}
     * {@code captureLayoutJson} supplier). Returns {@code null} when the layout
     * manager is not installed or is still in the implicit Default state, so
     * legacy projects round-trip unchanged.
     */
    private String captureLayoutJsonForSave() {
        if (layoutManager == null) {
            return null;
        }
        boolean isDefault = BuiltInLayouts.DEFAULT.equals(layoutManager.currentLayout())
                && layoutManager.savedLayouts().stream().noneMatch(l -> !l.builtIn());
        return isDefault ? null : layoutManager.toJson();
    }

    /**
     * Rebuilds every project-scoped surface after a project load / new
     * ({@code ProjectLifecycleController.rebuildUI}) or a snapshot restore.
     * The control-wiring generation is rebuilt FIRST and the fresh
     * {@link MixerView} is constructed over it, and over the window's
     * notification sink, through the hosted constructor (story 322 fix
     * round, N1), so the view's first
     * {@code refresh()} binds through the new generation and never builds a
     * standalone wiring — constructing the view before the rebuild would bind
     * its strips through the previous project's registry.
     */
    private void handleProjectRebuild() {
        // Story 322 — FIRST: a fresh registry + intent path over the new
        // project, before any strip of either surface is (re)built below.
        rebuildTrackControlWiring();
        MixerView newMixerView = new MixerView(project, undoManager, dispatcher(), this::trackControlWiring,
                this::projectActionsAllowed, windowNotifications);
        newMixerView.setPluginRegistry(pluginRegistry);
        wirePluginRackEditors(newMixerView);
        if (pluginViewController != null) pluginViewController.reconcileGraph();
        // Story 100: re-attach the templates controller so the freshly
        // built MixerView's per-channel right-click menu still exposes
        // "Save channel strip\u2026" and "Apply channel strip\u2026".
        newMixerView.setTrackTemplateController(trackTemplateController);
        // Story 035: re-attach the one freeze controller (it reads the live
        // project and undo manager per gesture) so the fresh MixerView keeps
        // its per-channel "Freeze track" / "Unfreeze track" entries.
        newMixerView.setTrackFreezeController(trackFreezeController);
        // Story 137: a fresh project means fresh tracks — drop the old
        // per-track input monitors and let the engine/UI recreate them
        // lazily as tracks are armed.
        inputLevelMonitorRegistry.clear();
        newMixerView.setInputLevelMonitorRegistry(inputLevelMonitorRegistry);
        // Story 318: the freshly built MixerView starts with no meter feed —
        // subscribe its strip meters to the (unchanged, app-scoped) tap-bus
        // drain. The outgoing view's subscriptions are released by its own
        // scene-detach listener when it leaves the scene graph.
        newMixerView.setMeterFeed(meterFeed());
        // Story 215: the freshly-built MixerView starts with the default
        // empty supplier — re-wire the live driver-channel suppliers so
        // routing dropdowns show driver-reported names.
        installChannelInfoSuppliers(newMixerView);
        // Story 215: a project loaded from disk carries channelNameSnapshot
        // values in its track / mixer-channel routing display names.
        // Compare against what the live driver reports right now and
        // surface a single notification per project load if any name has
        // drifted (e.g., the user renamed "Mic 3" to "Hi-Z Inst 3" in
        // the driver since saving).
        notifyChannelNameMismatchOnce();
        viewNavigationController.setMixerView(newMixerView);
        viewNavigationController.onProjectChanged();
        // Story 129 (UI): a fresh project means a fresh set of tracks
        // and possibly a different sample-rate / buffer-size — rewire
        // the per-track CPU budget enforcer and its UI binding.
        installTrackCpuBudgetEnforcer();
        // The constructor's refresh() built the strips before the template
        // and freeze controllers, the input-monitor registry, the
        // channel-info suppliers, the degraded predicate and the "CPU
        // Budget…" handler were set, and none of those setters refreshes —
        // rebuild once now so every strip carries their menu entries,
        // armed-track input meters, driver-named routing options and
        // badges.
        newMixerView.refresh();
        // Story 287 — the shared telemetry view (formerly owned by the
        // plugin controller's standalone window) now follows the project.
        if (telemetryView != null) {
            telemetryView.setProject(project);
        }
        metronome = new Metronome(project.getFormat().sampleRate(), project.getFormat().channels());
        createTransportController();
        mountPreRollPostRollControls();
        createMetronomeController(Preferences.userNodeForPackage(MainController.class));
        // Story 334 (critique J3) — a reopened Metronome plugin insert was bound
        // by the read to the project's own metronome, which the engine never
        // renders: bind it to the engine's, as an insert made in session is.
        bindMetronomePlugins(project, audioEngine.getMetronome());
        transportController.updateStatus();
        createTrackStripController();
        if (trackStripController != null) {
            trackStripController.setInputLevelMonitorRegistry(inputLevelMonitorRegistry);
            // Story 035: the rebuilt strip controller keeps the freeze
            // entries of the track-list context menu.
            trackStripController.setTrackFreezeController(trackFreezeController);
            trackStripController.setArrangementCanvas(arrangementCanvas);
            project.getTracks().forEach(trackStripController::addTrackToUI);
        }
        applyProjectInfoLabels();
        rebuildViewModels();
        if (rippleModeController != null) {
            rippleModeController.onProjectChanged();
        }
        if (viewNavigationController.getActiveView() == DawView.MIXER) {
            rootPane.setCenter(newMixerView);
        }
        // Story 190 — re-register the freshly-loaded project's
        // checkpoints/ directory with the snapshot service so its
        // history shows up immediately in the browser.
        if (snapshotsController != null) {
            snapshotsController.registerCurrentProjectDirectory();
        }
        refreshSessionManager(true);
    }

    /**
     * Story 333 — the open project's folder changed without a rebuild after it
     * ({@code ProjectLifecycleController.setProjectFolderChangedHook}): New
     * rebuilt the UI for its project, then created the project's folder off
     * the FX thread. The folder-dependent part of {@link #handleProjectRebuild()}
     * follows now that it exists: its {@code checkpoints/} and
     * {@code snapshots/} are registered with the snapshot browser, a session
     * of another folder is no longer this one's, its session manifest opens,
     * and the labels, the lock indicator and the menus show the new folder's
     * state. Save As's adoption of its copy runs it too. It opens no journal
     * (story 333, ruling 2 OQ-1, constraint 1). FX thread.
     */
    private void projectFolderChanged() {
        if (snapshotsController != null) {
            snapshotsController.registerCurrentProjectDirectory();
        }
        clearSessionIfNotTheOpenFolder();
        refreshSessionManager(true);
        if (projectInfoLabel != null) {
            applyProjectInfoLabels();
        } else {
            repaintLockIndicator();
        }
        syncMenuStateIfPresent();
    }

    /**
     * Forgets {@link #activeSession} when it is no longer the open folder's
     * (story 333, SKL-O1): a journal end of the open folder must never fold
     * its segments into, or close, another folder's session. FX thread.
     */
    private void clearSessionIfNotTheOpenFolder() {
        java.nio.file.Path open = currentProjectFolder();
        if (activeSessionProjectDir != null && !activeSessionProjectDir.equals(open)) {
            activeSession = null;
            activeSessionProjectDir = null;
        }
    }

    /**
     * Project Manager Design Book §3.3/§4.3 — optionally opens (or continues)
     * the working session for the just-loaded project, then repopulates the
     * Session Manager dock with its history. The manifest read/write is I/O, so
     * it runs on a virtual thread (JEP 444) and marshals the result back to the
     * FX thread through {@link #postFx(Runnable)}. No-ops for unsaved
     * (in-memory) projects that have no on-disk directory yet.
     *
     * @param openSession {@code true} when called from a project-load path —
     *                    causes {@link com.benesquivelmusic.daw.core.session.SessionManager#openSession}
     *                    to be invoked so a manifest is written; {@code false}
     *                    for display-only refreshes (e.g. toggling the dock)
     *                    that must not mutate session state.
     */
    private volatile long sessionRefreshGeneration;

    private void refreshSessionManager(boolean openSession) {
        long sessionGeneration = openSession ? ++sessionRefreshGeneration : sessionRefreshGeneration;
        if (sessionManagerDock == null) {
            return;
        }
        com.benesquivelmusic.daw.core.persistence.ProjectMetadata current =
                projectManager == null ? null : projectManager.getCurrentProject();
        String projectName = project == null ? null : project.getName();
        if (current == null || current.projectPath() == null) {
            sessionManagerDock.setProjectName(projectName);
            sessionManagerDock.setSessions(java.util.List.of());
            sessionManagerDock.setNamedSnapshots(java.util.List.of());
            return;
        }
        java.nio.file.Path projectDir = current.projectPath();
        boolean writableSession = openSession && !projectManager.isReadOnly();
        com.benesquivelmusic.daw.core.persistence.ProjectLockManager sessionLease = projectManager.getLockManager();
        com.benesquivelmusic.daw.core.persistence.ProjectLock sessionLock = sessionLease.currentLock().orElse(null);
        if (openSession && !writableSession) {
            activeSession = null;
            activeSessionProjectDir = null;
        }
        // Story 333 (FEAS-S11) — a journal end prepared before this open reached the FX thread waits for it.
        java.util.concurrent.CompletableFuture<java.util.Optional<com.benesquivelmusic.daw.core.session.WorkingSession>>
                opening = new java.util.concurrent.CompletableFuture<>();
        if (writableSession) {
            sessionOpening = new SessionJournalEnding.SessionOpening(projectDir, sessionGeneration, opening);
        } else {
            opening.complete(java.util.Optional.empty());
        }
        Thread.ofVirtual().name("daw-session-manager").start(() -> {
            com.benesquivelmusic.daw.core.session.WorkingSession opened = null;
            java.util.List<com.benesquivelmusic.daw.core.session.WorkingSession> history;
            java.util.List<com.benesquivelmusic.daw.core.snapshot.SnapshotEntry> snapshots;
            try {
                if (writableSession && sessionLock != null && sessionGeneration == sessionRefreshGeneration
                        && projectManager.getCurrentProject() != null
                        && projectDir.equals(projectManager.getCurrentProject().projectPath())
                        && !projectManager.isReadOnly()) {
                    com.benesquivelmusic.daw.core.session.SessionManager.SessionOpenResult result =
                            sessionLease.withHeldLease(sessionLock,
                                    () -> sessionManager.openSession(projectDir, java.time.Instant.now()));
                    opened = result.current();
                }
                history = sessionManager.history(projectDir);
            } catch (java.io.IOException e) {
                LOG.log(Level.WARNING, "Failed to load session history for " + projectDir, e);
                history = java.util.List.of();
            } finally {
                opening.complete(java.util.Optional.ofNullable(opened));
            }
            try {
                snapshots = snapshotsController == null
                        ? java.util.List.of()
                        : snapshotsController.service().getEntries().stream()
                        .filter(entry -> entry.kind()
                                == com.benesquivelmusic.daw.core.snapshot.SnapshotKind.NAMED_SNAPSHOT)
                        .toList();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Failed to load named snapshots for " + projectDir, e);
                snapshots = java.util.List.of();
            }
            final com.benesquivelmusic.daw.core.session.WorkingSession newActiveSession = opened;
            java.util.List<com.benesquivelmusic.daw.core.session.WorkingSession> result = history;
            java.util.List<com.benesquivelmusic.daw.core.snapshot.SnapshotEntry> snapshotResult = snapshots;
            postFx(() -> {
                if (sessionOpening != null && sessionOpening.opened() == opening) {
                    sessionOpening = null;
                }
                if (sessionGeneration != sessionRefreshGeneration || projectManager.getCurrentProject() == null
                        || !projectDir.equals(projectManager.getCurrentProject().projectPath())) return;
                if (newActiveSession != null) {
                    activeSession = newActiveSession;
                    activeSessionProjectDir = projectDir;
                }
                sessionManagerDock.setProjectName(projectName);
                sessionManagerDock.setSessions(result);
                sessionManagerDock.setNamedSnapshots(snapshotResult);
            });
        });
    }

    /**
     * Story 190 — applies a project restored from the snapshot browser.
     * Mirrors {@link ProjectLifecycleController#loadProjectFromPath} but
     * skips the on-disk read because the {@link DawProject} has already
     * been deserialized from the snapshot's stored XML. Story 329 (D21):
     * the install lives in {@link ProjectLifecycleController#installRestoredSnapshot},
     * the one owner of the open project's audio — it retires the previous
     * run, loads the restored clips' audio, and qualifies the restore's
     * announcement by what they could not find and (story 330) by the saved
     * items the snapshot's deserialization could not honour as written.
     */
    private void applySnapshotRestoredProject(DawProject restored, String label,
                                              com.benesquivelmusic.daw.core.persistence.MissingAssetsReport missingAssets,
                                              List<com.benesquivelmusic.daw.core.persistence.UnreadProjectItem> unreadItems) {
        if (restored == null || projectLifecycleController == null) return;
        projectLifecycleController.installRestoredSnapshot(restored, label, missingAssets, unreadItems);
    }

    /**
     * The gate a snapshot restore passes before it replaces the open project
     * (the {@code SnapshotsController.Deps} gate): the lifecycle
     * controller's project-close gate, which refuses while a recording is in
     * flight or a take is being written, waits for a save still being
     * written and asks about unsaved changes (story 331, ruling G1), and runs
     * {@code restore} only if the project may close. With no lifecycle
     * controller (before it is built) the restore proceeds.
     */
    private void whenProjectMayCloseForSnapshotRestore(Runnable restore) {
        if (projectLifecycleController == null) {
            restore.run();
            return;
        }
        projectLifecycleController.whenProjectMayClose(ProjectLifecycleController.RESTORE_SNAPSHOT_DOOR, restore);
    }

    /**
     * Wires the {@link MixerView}'s driver-reported input/output
     * channel-info suppliers (story 215) to the live SDK
     * {@link AudioBackend} on the audio engine. Each supplier is a
     * closure over {@code audioEngine}, so a future driver-side rename
     * is reflected on the next dropdown rebuild without restarting the
     * DAW. When no SDK backend is wired (e.g., the user is on legacy
     * PortAudio / Java Sound), the suppliers return an empty list and
     * the dropdown falls back to its legacy "Input N" labels.
     */
    private void installChannelInfoSuppliers(MixerView mixerView) {
        mixerView.setInputChannelInfoSupplier(
                () -> liveChannelInfo(/*input*/ true));
        mixerView.setOutputChannelInfoSupplier(
                () -> liveChannelInfo(/*input*/ false));
    }

    private List<AudioChannelInfo> liveChannelInfo(boolean isInput) {
        AudioBackend backend = audioEngine == null ? null : audioEngine.getBackend();
        if (backend == null) {
            return List.of();
        }
        DeviceId device = audioEngineController != null
                ? audioEngineController.getWatchedDevice().orElse(null)
                : null;
        if (device == null) {
            // No device watched yet — use a placeholder that
            // satisfies the non-null contract; ASIO's implementation
            // enumerates the currently-open device regardless of the id.
            device = DeviceId.defaultFor(backend.name());
        }
        try {
            return isInput
                    ? backend.inputChannels(device)
                    : backend.outputChannels(device);
        } catch (RuntimeException e) {
            // Never let a transient backend / FFM glitch crash the UI —
            // fall back to the empty list which keeps the routing
            // dropdown on its legacy labels.
            LOG.log(Level.FINE, "Live channel-info lookup failed", e);
            return List.of();
        }
    }

    /**
     * Reconciles each track's saved {@code inputRoutingDisplayName} (and
     * each mixer channel's saved {@code outputRoutingDisplayName})
     * against the live driver-reported names using the existing
     * {@link ChannelNameSnapshotReconciler}, and surfaces at most one
     * warning notification per project load (story 215).
     *
     * <p>The reconciler also rewrites snapshots to the live names as a
     * side-effect, so the next save carries the up-to-date names and a
     * subsequent load will not warn again.</p>
     */
    private void notifyChannelNameMismatchOnce() {
        if (project == null || notificationBar == null) {
            return;
        }
        List<AudioChannelInfo> liveInputs = liveChannelInfo(true);
        List<AudioChannelInfo> liveOutputs = liveChannelInfo(false);
        if (liveInputs.isEmpty() && liveOutputs.isEmpty()) {
            return;
        }
        ChannelNameSnapshotReconciler.reconcile(project, liveInputs, liveOutputs)
                .warning()
                .ifPresent(msg -> notificationBar.show(NotificationLevel.WARNING, msg));
    }

    private void createViewNavigationController() {
        viewNavigationController = new ViewNavigationController(
                rootPane, statusBarLabel, toolbarStateStore, snapButton,
                activeView, activeEditTool, snapEnabled, gridResolution,
                new ViewNavigationController.Host() {
                    @Override public DawProject project() { return project; }
                    @Override public UndoManager undoManager() { return undoManager; }
                    @Override public void onEditorTrim() { clipEditController.onEditorTrim(); }
                    @Override public void onEditorFadeIn() { clipEditController.onEditorFadeIn(); }
                    @Override public void onEditorFadeOut() { clipEditController.onEditorFadeOut(); }
                    @Override public void markProjectDirty() { project.markDirty(); }
                    // Story 318 — the app-scoped FX-pulse meter drain the
                    // MixerView and Performance Stage subscribe through.
                    @Override public MeterFeed meterFeed() { return MainController.this.meterFeed(); }
                    // Story 322 — the live per-generation control wiring the
                    // MixerView's strips bind through (resolved on every call).
                    @Override public TrackControlWiring trackControlWiring() {
                        return MainController.this.trackControlWiring();
                    }
                    // The window's edit gate the MixerView reads where its intents are handled,
                    // and the arrangement navigator before each user navigation.
                    @Override public boolean projectActionsAllowed() { return MainController.this.projectActionsAllowed(); }
                    @Override public NotificationManager notifications() { return windowNotifications; }
                    @Override public com.benesquivelmusic.daw.core.mastering.MasteringChain masteringChain() {
                        return audioEngine.getMasteringChain();
                    }
                    @Override public AudioFormat engineFormat() {
                        return audioEngine.getFormat();
                    }
                    @Override public com.benesquivelmusic.daw.core.metering.MeteringTapBus meteringTapBus() {
                        return audioEngine.meteringTapBus();
                    }
                    // ── Performance Stage (story 280) ─────────────────────────
                    // Story 315 — stage transport gestures ride the SAME
                    // command path as the toolbar and keyboard (§2.8).
                    @Override public ResourceBundle messages() { return MESSAGES; }
                    @Override public Label timeDisplay() { return timeDisplay; }
                    @Override public void onPlay() { dispatchTransportCommand(new TogglePlayPauseCommand()); }
                    @Override public void onStop() { dispatchTransportCommand(new StopTransportCommand()); }
                    @Override public void onRecord() { dispatchTransportCommand(new ToggleRecordCommand()); }
                    @Override public void onToggleLoop() { dispatchTransportCommand(new ToggleLoopCommand()); }
                    @Override public void onOpenAudioSettings() { MainController.this.onOpenAudioSettings(); }
                    @Override public void onNewProject() { projectLifecycleController.onNewProject(); }
                    @Override public void onOpenProject() { projectLifecycleController.onOpenProject(); }
                    @Override public void onSaveProject() { projectLifecycleController.onSaveProject(); }
                    @Override public void onRecentProjects() { projectLifecycleController.onRecentProjects(); }
                    // ── Workshop (story 281) ──────────────────────────────
                    @Override
                    public com.benesquivelmusic.daw.app.ui.inspector.InspectorSelectionModel
                            inspectorSelectionModel() {
                        return inspectorDrawer == null ? null
                                : inspectorDrawer.getSelectionModel();
                    }
                },
                dispatcher());
    }

    private void createTrackStripController() {
        // Story 293 — direct functional dependencies replace the retired Host.
        // This controller is reconstructed on every project load
        // (handleProjectRebuild), so project/undoManager are passed by value;
        // the action runnables and live-state suppliers route to the
        // view-navigation / transport controllers. updateArrangementPlaceholder
        // was a no-op (the placeholder binds ProjectVM.tracks) and is dropped.
        // Story 322 — release the outgoing generation's strip bindings first.
        if (trackStripController != null) {
            trackStripController.dispose();
        }
        trackStripController = new TrackStripController(
                project, undoManager, audioEngine, viewNavigationController.getMixerView(),
                notificationBar, statusBarLabel, trackListPanel, rootPane,
                clipboardManager, selectionModel,
                this::syncMenuStateIfPresent,
                this::onUndo,
                () -> viewNavigationController.zoomArrangement(1),
                () -> viewNavigationController.zoomArrangement(-1),
                () -> viewNavigationController.onToggleSnap(),
                () -> dispatchTransportCommand(new SkipBackCommand()),
                () -> project.markDirty(),
                () -> viewNavigationController.isSnapEnabled(),
                () -> viewNavigationController.arrangementNavigator().getHorizontalZoom(),
                () -> viewNavigationController.getEditorView(),
                // Story 322 — the live control wiring the arrangement strips bind through,
                // and the session input the per-track input dialog preselects as a fallback.
                this::trackControlWiring,
                sessionInputSelection,
                // The window's edit gate the lane's own handlers read (PR #989 review 5711460812).
                this::projectActionsAllowed);
        // Story 329 (D19, D28) — "Export as WAV" asks the open's audio first, in export words.
        trackStripController.setRenderGuard(
                tracks -> mayRenderClipAudio(RenderReadinessGuard.RenderPath.EXPORT, tracks));
    }

    /**
     * Story 329 (decisions D19, D28) — whether a render of {@code tracks} into a
     * file through {@code path} (export, freeze) may proceed: the lifecycle
     * controller's {@link RenderReadinessGuard} refuses while a clip of
     * {@code tracks} loads and asks, in the path's words, before rendering
     * clips that would be silent.
     */
    private boolean mayRenderClipAudio(RenderReadinessGuard.RenderPath path, List<Track> tracks) {
        return projectLifecycleController == null
                || projectLifecycleController.renderGuard().mayRender(path, tracks);
    }

    private void createPluginViewController() {
        // Story 294 — direct functional deps replace PluginViewController.Host (§4.2/§9).
        // project/sampleRate/bufferSize read the swappable project field live; dirty
        // routes through DawProject.markDirty() (the §1.2 "one dirty bit").
        // Story 301 — the three contract-editor services: the Workshop pane
        // host, a live supervisor read (pluginSupervisor is constructed after
        // this controller in initializePluginFaultIsolation), and the fault-log
        // opener behind the §6.6 banner's [ⓘ] action.
        pluginViewController = new PluginViewController(new PluginViewController.Deps(
                () -> project.getFormat().sampleRate(),
                () -> project.getFormat().bufferSize(),
                () -> project,
                () -> project.markDirty(),
                this::status,
                (level, message) -> notificationBar.show(level, message),
                (segments, node) -> viewNavigationController.showEditorInWorkshopPane(segments, node),
                () -> pluginSupervisor,
                () -> {
                    if (pluginFaultUiController != null) {
                        pluginFaultUiController.openFaultLog();
                    }
                },
                this::projectActionsAllowed));
        pluginViewController.setAnalyzerFeeds(analyzerFeeds);
        pluginViewController.setMeterFeed(meterFeed);
        // Virtual threads (JEP 444, final since Java 21) isolate plugin loading from FX.
        pluginViewController.setActivationWorker(work -> Thread.ofVirtual().name("plugin-activate").start(work));
        pluginViewController.setExternalSlotLoader(this::prepareExternalPluginLoad);
        pluginViewController.setRouting(new PluginViewController.Routing(
                this::selectedPluginChannel, this::choosePluginChannel,
                this::createBuiltInPluginSlot, this::pluginGraphChanged), dispatcher());
        if (inspectorDrawer != null) {
            inspectorDrawer.bindInserts(this::selectedPluginChannel,
                    pluginViewController::openSlotEditor, this::showInspectorInsertPicker, dispatcher());
        }
    }

    private void replacePluginProject(DawProject next) {
        DawProject previous = project;
        if (previous != next && atmosAbStage != null) atmosAbStage.close();
        project = next;
        if (previous != next) {
            // The replaced project keeps its supervisor: its last blocks stay supervised.
            superviseProjectPlugins(next, pluginSupervisor);
            // Ruling R10, for every door that replaces the project: the selection names the replaced project's
            // clips, tracks and time range, so it never carries into the next one (the studio engineer's
            // app-fix-2 review S2).
            selectionModel.clearClipSelection();
            selectionModel.clearSelection();
            if (audioImportController != null) audioImportController.abandonImportsOfReplacedProject();
        }
        if (pluginViewController != null) pluginViewController.reconcileGraph();
        if (inspectorDrawer != null) inspectorDrawer.refreshInserts();
        if (previous != null && previous != next) retirePluginProject(previous);
    }

    private void retirePluginProject(DawProject previous) {
        if (previous == null) return;
        previous.disposeInsertsWhenQuiescent().exceptionally(failure -> {
            LOG.log(Level.WARNING, "Could not dispose retired plugin resources", failure);
            return null;
        });
    }

    private java.util.function.Supplier<InsertSlot> prepareExternalPluginLoad(
            com.benesquivelmusic.daw.sdk.plugin.DawPlugin template) {
        var entry = pluginRegistry.getLoadedPlugins().entrySet().stream()
                .filter(candidate -> candidate.getValue() == template)
                .map(java.util.Map.Entry::getKey).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The plugin is no longer installed"));
        var format = project.getFormat();
        return () -> com.benesquivelmusic.daw.app.ui.plugin.PluginSlotLoader.load(entry, format);
    }

    private void wirePluginRackEditors(MixerView mixerView) {
        if (pluginViewController == null || mixerView == null) return;
        mixerView.setOnOpenInsertEditor(pluginViewController::openSlotEditor);
        mixerView.setOnChannelSelected(this::selectPluginChannel);
    }

    private List<MixerChannel> pluginChannels() {
        var channels = new ArrayList<>(project.getMixer().getChannels());
        channels.addAll(project.getMixer().getReturnBuses());
        return channels;
    }

    private MixerChannel selectedPluginChannel() {
        if (inspectorDrawer == null) return null;
        InspectorSelection selection = inspectorDrawer.getSelectionModel().getSelection();
        // Pattern matching for switch (JEP 441, final since Java 21).
        java.util.UUID id = switch (selection) {
            case InspectorSelection.TrackSelection track -> track.trackId();
            case InspectorSelection.InsertSelection insert -> insert.trackId();
            case InspectorSelection.SendSelection send -> send.trackId();
            case InspectorSelection.BusSelection bus -> bus.busId();
            case InspectorSelection.ClipSelection clip -> project.getTracks().stream()
                    .filter(track -> track.getClips().stream()
                            .anyMatch(audioClip -> audioClip.getId().equals(clip.clipId().toString())))
                    .map(track -> java.util.UUID.fromString(track.getId())).findFirst().orElse(null);
            case InspectorSelection.Empty ignored -> null;
        };
        return pluginChannels().stream().filter(channel -> channel.getId().equals(id)).findFirst().orElse(null);
    }

    private void selectPluginChannel(MixerChannel channel) {
        if (inspectorDrawer == null || channel == null) return;
        InspectorSelection selection = project.getMixer().getReturnBuses().contains(channel)
                ? new InspectorSelection.BusSelection(channel.getId())
                : new InspectorSelection.TrackSelection(channel.getId());
        inspectorDrawer.selectFromExternal(selection);
        inspectorDrawer.setHeaderText(channel.getName());
        inspectorDrawer.refreshInserts();
    }

    private record PluginChannelChoice(MixerChannel channel) {
        @Override public String toString() { return channel.getName(); }
    }

    private MixerChannel choosePluginChannel() {
        var choices = pluginChannels().stream().map(PluginChannelChoice::new).toList();
        if (choices.isEmpty()) {
            notificationBar.show(NotificationLevel.INFO, "Create a track before inserting a plugin.");
            return null;
        }
        var dialog = new javafx.scene.control.ChoiceDialog<>(choices.getFirst(), choices);
        dialog.setTitle("Insert plugin");
        dialog.setHeaderText("Choose a channel for this plugin");
        dialog.setContentText("Channel");
        if (rootPane != null && rootPane.getScene() != null) dialog.initOwner(rootPane.getScene().getWindow());
        ThemeManager.getDefault().applyTo(dialog.getDialogPane());
        MixerChannel selected = dialog.showAndWait().map(PluginChannelChoice::channel).orElse(null);
        selectPluginChannel(selected);
        return selected;
    }

    private InsertSlot createBuiltInPluginSlot(Class<? extends BuiltInDawPlugin> type) {
        BuiltInDawPlugin plugin;
        try {
            plugin = type.getConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot create " + type.getSimpleName(), failure);
        }
        try {
            return builtInPluginGraph.createSlot(plugin, new com.benesquivelmusic.daw.sdk.plugin.PluginContext() {
                @Override public double getSampleRate() { return project.getFormat().sampleRate(); }
                @Override public int getBufferSize() { return project.getFormat().bufferSize(); }
                @Override public int getAudioChannels() { return project.getFormat().channels(); }
                @Override public void log(String message) { LOG.info(message); }
            }, audioEngine.getMetronome());
        } catch (RuntimeException failure) {
            throw failure;
        }
    }

    private void pluginGraphChanged(MixerChannel channel) {
        MixerView mixerView = viewNavigationController.getMixerView();
        if (mixerView != null) mixerView.refreshInsertRack(channel);
        if (inspectorDrawer != null) inspectorDrawer.refreshInserts();
        if (channel.getInsertSlots().stream().anyMatch(InsertSlot::isInstrument)) {
            // Virtual threads (JEP 444, final since Java 21) keep device I/O off FX.
            Thread.ofVirtual().name("plugin-audio-output").start(() -> {
                try {
                    audioEngine.startAudioOutput();
                } catch (RuntimeException failure) {
                    LOG.log(Level.WARNING, "Could not start plugin audio output", failure);
                    FxDispatcher.runOnFx(dispatcher(), () -> notificationBar.show(NotificationLevel.ERROR,
                            "Plugin audio output could not start: " + failure.getMessage()));
                }
            });
        }
    }

    private void showInspectorInsertPicker(MixerChannel selected) {
        if (!projectActionsAllowed()) return;
        MixerChannel channel = selected == null ? choosePluginChannel() : selected;
        if (channel == null) return;
        MixerView mixerView = viewNavigationController.getMixerView();
        if (mixerView != null) mixerView.showInsertPicker(channel);
    }

    /**
     * Project Manager Design Book §4.3 — toggles the right-hand Session Manager
     * dock. Showing it refreshes the session history so the dock always
     * reflects the project's latest manifests.
     */
    private void toggleSessionManager() {
        if (dockManager == null) {
            return;
        }
        dockManager.toggleVisible(DefaultWorkspaces.PANEL_SESSION_MANAGER);
        boolean visible = dockManager.layout()
                .entry(DefaultWorkspaces.PANEL_SESSION_MANAGER)
                .map(DockEntry::visible)
                .orElse(false);
        if (visible) {
            if (dockManifestModel != null) {
                dockManifestModel.focusPanel(DefaultWorkspaces.PANEL_SESSION_MANAGER);
            }
            refreshSessionManager(false);
        }
    }

    private void createClipEditController() {
        // Story 293 — direct functional dependencies replace the retired Host.
        // This controller is init-only (not rebuilt on project load), so the
        // swappable project/undoManager are suppliers read live; the stable
        // clipboard/selection models are passed by value. editorView /
        // rippleMode / gridStepBeats read live state, so they are suppliers too.
        clipEditController = new ClipEditController(new ClipEditController.Deps(
                () -> project,
                () -> undoManager,
                clipboardManager,
                selectionModel,
                this::repaintArrangementCanvas,
                this::syncMenuStateIfPresent,
                () -> project.markDirty(),
                this::status,
                (level, msg, undo) -> notificationBar.showWithUndo(level, msg, undo),
                (level, message) -> notificationBar.show(level, message),
                () -> viewNavigationController.getEditorView(),
                () -> project.getRippleMode(),
                () -> {
                    GridResolution res = viewNavigationController != null
                            ? viewNavigationController.getGridResolution() : gridResolution;
                    int beatsPerBar = project.getTransport().getTimeSignatureNumerator();
                    return res.beatsPerGrid(beatsPerBar);
                },
                // PR #989 review 5711460812 — the pills' Undo goes through the
                // gated history door, and every clip edit reads the edit gate.
                this::onUndo,
                this::projectActionsAllowed,
                () -> arrangementCanvas != null
                        ? arrangementCanvas.playbackRateHz() : project.getFormat().sampleRate()));
    }

    private void createRippleModeController() {
        // Story 293 — direct dependencies replace the retired Host. The project
        // supplier reads the swappable field live so a project load is reflected
        // without reconstructing the controller (it is init-only, not rebuilt in
        // handleProjectRebuild).
        rippleModeController = new RippleModeController(
                () -> project,
                () -> project.markDirty(),
                notificationBar,
                toolbarStateStore, rippleModeButton, rippleBannerLabel,
                this::projectActionsAllowed);
    }

    private void createTrackCreationController() {
        AudioDeviceManager deviceManager = new AudioDeviceManager(audioEngine);
        // Story 294 — direct functional deps replace TrackCreationController.Host (§4.2/§9).
        // The swappable project / undo manager / track-strip controller / mixer view are
        // live Suppliers; dirty routes through DawProject.markDirty(); the old
        // updateArrangementPlaceholder poke is gone (the placeholder binds ProjectVM.tracks).
        trackCreationController = new TrackCreationController(
                new TrackCreationController.Deps(
                        () -> project,
                        () -> undoManager,
                        () -> trackStripController,
                        () -> viewNavigationController.getMixerView(),
                        () -> trackListPanel,
                        this::syncMenuStateIfPresent,
                        () -> project.markDirty(),
                        this::status,
                        (level, message) -> notificationBar.show(level, message),
                        // Story 322 — the session input the new-track dialog preselects (read-only).
                        sessionInputSelection,
                        this::projectActionsAllowed),
                deviceManager);
    }

    private void createAudioImportController() {
        // Story 294 — direct functional deps replace AudioImportController.Host (§4.2/§9).
        // refreshArrangementCanvas is kept (an import adds a clip to an existing track,
        // which does not fire ChangeKind.TRACKS, so the reactive ProjectVM.tracks binding
        // does not repaint it); the no-op updateArrangementPlaceholder poke is gone.
        audioImportController = new AudioImportController(new AudioImportController.Deps(
                () -> project,
                () -> undoManager,
                () -> trackStripController,
                () -> trackCreationController,
                () -> viewNavigationController.getMixerView(),
                () -> trackListPanel,
                () -> (Stage) rootPane.getScene().getWindow(),
                this::repaintArrangementCanvas,
                this::syncMenuStateIfPresent,
                () -> project.markDirty(),
                this::status,
                (level, message) -> notificationBar.show(level, message),
                this::projectActionsAllowed,
                projectOperationProgress,
                dispatcher()));
    }

    /**
     * Story 100 — Track Templates and Channel-Strip Presets.
     *
     * <p>Constructs the application-wide {@link TrackTemplateController}
     * that orchestrates the Save / Apply / Add-from / Manage workflows.
     * The controller is constructor-injected with a {@link TrackTemplateController.Deps}
     * record (story 294, replacing the callback-up {@code Host}) whose live
     * {@code Supplier}s read the current project, undo manager, and primary
     * window so the templates and presets feature stays decoupled from this
     * top-level controller.</p>
     */
    private void createTrackTemplateController() {
        trackTemplateController = new TrackTemplateController(
                new TrackTemplateController.Deps(
                        () -> project,
                        () -> undoManager,
                        () -> rootPane.getScene() != null
                                ? rootPane.getScene().getWindow() : null,
                        (level, message) -> notificationBar.show(level, message),
                        () -> viewNavigationController.getMixerView().refresh(),
                        this::projectActionsAllowed));
    }

    /**
     * Story 035 — Track Freeze and Unfreeze for CPU Management.
     *
     * <p>Builds the {@link TrackFreezeController} that backs every
     * freeze/unfreeze entry-point in the application: the Tracks menu,
     * the Track List right-click menu, and the mixer channel context
     * menu. Refresh callbacks rebuild the affected track strip and
     * mixer channel so the ❄ snowflake glyph reflects the current
     * frozen state of every track.</p>
     *
     * <p>Built once, at init: the project and undo manager are live
     * suppliers (the {@link #createHistoryPanelController()} convention),
     * read once per gesture, so the controller follows every Open, New,
     * import, recovery and snapshot restore, and {@link #handleProjectRebuild()}
     * re-attaches it to the rebuilt mixer and track strip. The callbacks
     * only refresh: every freeze and unfreeze runs through the generation's
     * {@code UndoManager.execute}, so that generation's
     * {@code UndoHistoryDirtyBinder} marks the project dirty.</p>
     */
    private void createTrackFreezeController() {
        trackFreezeController = new TrackFreezeController(
                () -> project,
                () -> undoManager,
                rootPane.getScene() != null ? rootPane.getScene().getWindow() : null,
                track -> {
                    // Single-track callback: refresh the affected strip
                    // and the corresponding mixer channel so the ❄
                    // glyph appears/disappears immediately.
                    if (trackStripController != null) {
                        trackStripController.refreshFreezeIndicator(track);
                    }
                    if (viewNavigationController != null) {
                        viewNavigationController.getMixerView().refresh();
                    }
                },
                () -> {
                    // Batch callback: refresh every strip plus the mixer.
                    if (trackStripController != null) {
                        trackStripController.refreshAllFreezeIndicators();
                    }
                    if (viewNavigationController != null) {
                        viewNavigationController.getMixerView().refresh();
                    }
                },
                this::status,
                dispatcher());
        // Story 329 (D19, D28) — a freeze asks the open's audio before it renders, in freeze words.
        trackFreezeController.setRenderGuard(
                tracks -> mayRenderClipAudio(RenderReadinessGuard.RenderPath.FREEZE, tracks));
        // PR #989 review 5711460812 — a freeze edits the project: it reads the edit gate.
        trackFreezeController.setProjectActionsAllowed(this::projectActionsAllowed);
    }

    private void createHistoryPanelController() {
        // Story 293 — direct dependencies replace the retired Host. The undo
        // supplier reads the swappable field live (init-only controller, not
        // rebuilt on project load; a snapshot restore swaps in a new
        // UndoManager via applySnapshotRestoredProject).
        historyPanelController = new HistoryPanelController(
                rootPane, historyButton,
                () -> undoManager,
                () -> browserPanelController.isPanelVisible(),
                () -> browserPanelController.toggleBrowserPanel(),
                this::status,
                dispatcher());
        historyPanelController.build();
    }

    private void createKeyboardShortcutController() {
        keyboardShortcutController = new KeyboardShortcutController(keyBindingManager,
                new KeyboardShortcutController.Host() {
                    @Override public boolean isArrangementActive() {
                        return viewNavigationController.isArrangementActive();
                    }
                    // Story 315 — keyboard transport gestures ride the same
                    // command path as the toolbar buttons (§2.8).
                    @Override public TransportState transportState() { return project.getTransport().getState(); }
                    @Override public void onPlay() { dispatchTransportCommand(new TogglePlayPauseCommand()); }
                    @Override public void onStop() { dispatchTransportCommand(new StopTransportCommand()); }
                    @Override public void onRecord() { dispatchTransportCommand(new ToggleRecordCommand()); }
                    @Override public void onPlayWithPreRoll() { dispatchTransportCommand(new PlayWithPreRollCommand()); }
                    @Override public void onTogglePreRoll() { transportController.onTogglePreRoll(); }
                    @Override public void onTogglePostRoll() { transportController.onTogglePostRoll(); }
                    @Override public void onSkipBack() { dispatchTransportCommand(new SkipBackCommand()); }
                    @Override public void onSkipForward() { dispatchTransportCommand(new SkipForwardCommand()); }
                    @Override public void onToggleLoop() { dispatchTransportCommand(new ToggleLoopCommand()); }
                    // Story 328 — loop-record and punch creation ride the same command path (book §5.6).
                    @Override public void onToggleLoopRecord() { dispatchTransportCommand(new ToggleLoopRecordCommand()); }
                    @Override public void onSetPunchIn() { dispatchTransportCommand(new SetPunchInCommand()); }
                    @Override public void onSetPunchOut() { dispatchTransportCommand(new SetPunchOutCommand()); }
                    @Override public void onTogglePunch() { dispatchTransportCommand(new TogglePunchCommand()); }
                    @Override public void onToggleMetronome() { metronomeController.onToggleMetronome(); }
                    @Override public void onUndo() { MainController.this.onUndo(); }
                    @Override public void onRedo() { MainController.this.onRedo(); }
                    @Override public void onSaveProject() { projectLifecycleController.onSaveProject(); }
                    @Override public void onSaveProjectAs() { projectLifecycleController.onSaveProjectAs(); }
                    // Story 333 — the close protocol's doors: one intent with the window's close box (CS book §2.8).
                    @Override public void onCloseProject() { exitCoordinator.request(new ExitCoordinator.CloseDoor.CloseProject()); }
                    @Override public void onExit() { exitCoordinator.request(new ExitCoordinator.CloseDoor.FileExit()); }
                    @Override public void onNewProject() { projectLifecycleController.onNewProject(); }
                    @Override public void onOpenProject() { projectLifecycleController.onOpenProject(); }
                    @Override public void onImportSession() { projectLifecycleController.onImportSession(); }
                    @Override public void onExportSession() { projectLifecycleController.onExportSession(); }
                    @Override public void onArchiveProject() { projectLifecycleController.onArchiveProject(); }
                    @Override public void onRestoreFromArchive() { projectLifecycleController.onRestoreFromArchive(); }
                    @Override public void onRelinkMissingAssets() { projectLifecycleController.onRelinkMissingAssets(); }
                    @Override public void onOpenRenderQueue() { MainController.this.onOpenRenderQueue(); }
                    @Override public void onImportAudioFile() { audioImportController.onImportAudioFile(); }
                    @Override public void onToggleSnap() { viewNavigationController.onToggleSnap(); }
                    @Override public void onAddAudioTrack() { trackCreationController.onAddAudioTrack(); }
                    @Override public void onAddMidiTrack() { trackCreationController.onAddMidiTrack(); }
                    @Override public void selectEditTool(EditTool tool) { viewNavigationController.selectEditTool(tool); }
                    @Override public void onZoomIn() { viewNavigationController.onZoomIn(); }
                    @Override public void onZoomOut() { viewNavigationController.onZoomOut(); }
                    @Override public void onZoomToFit() { viewNavigationController.onZoomToFit(); }
                    @Override public void switchView(DawView view) { viewNavigationController.switchView(view); }
                    @Override public void onToggleBrowser() {
                        if (historyPanelController.isHistoryPanelVisible()) { historyPanelController.toggleHistoryPanel(); }
                        browserPanelController.toggleBrowserPanel();
                    }
                    @Override public void onToggleHistory() { historyPanelController.toggleHistoryPanel(); }
                    @Override public void onToggleNotificationHistory() { toggleNotificationHistory(); }
                    @Override public void onToggleVisualizations() { toggleBottomVizGroup(); }
                    @Override public void onOpenSettings() { MainController.this.onOpenSettings(); }
                    @Override public void onCopy() { clipEditController.onCopy(); }
                    @Override public void onCut() { clipEditController.onCut(); }
                    @Override public void onPaste() { clipEditController.onPaste(); }
                    @Override public void onDuplicate() { clipEditController.onDuplicate(); }
                    @Override public void onDeleteSelection() { clipEditController.onDeleteSelection(); }
                    @Override public void setRippleMode(com.benesquivelmusic.daw.sdk.edit.RippleMode mode) {
                        if (rippleModeController != null) { rippleModeController.setMode(mode); }
                    }
                    @Override public void onSlipLeftByGrid() { clipEditController.onSlipLeftByGrid(); }
                    @Override public void onSlipRightByGrid() { clipEditController.onSlipRightByGrid(); }
                    @Override public void onSlipLeftByFine() { clipEditController.onSlipLeftByFine(); }
                    @Override public void onSlipRightByFine() { clipEditController.onSlipRightByFine(); }
                    @Override public void onNudgeLeft() { clipEditController.onNudgeLeft(); }
                    @Override public void onNudgeRight() { clipEditController.onNudgeRight(); }
                    @Override public void onNudgeLeftLarge() { clipEditController.onNudgeLeftLarge(); }
                    @Override public void onNudgeRightLarge() { clipEditController.onNudgeRightLarge(); }
                    @Override public void onNudgeLeftSample() { clipEditController.onNudgeLeftSample(); }
                    @Override public void onNudgeRightSample() { clipEditController.onNudgeRightSample(); }
                    @Override public void onToggleFoldFocusedTrack() { MainController.this.onToggleFoldFocusedTrack(); }
                    @Override public void onToggleFoldSelectedTracks() { MainController.this.onToggleFoldSelectedTracks(); }
                    @Override public void onFoldAllAutomation() { MainController.this.onFoldAllAutomation(); }
                    @Override public void onFreezeFocusedTrack() { MainController.this.onFreezeFocusedTrack(); }
                    @Override public void onUnfreezeFocusedTrack() { MainController.this.onUnfreezeFocusedTrack(); }
                    @Override public void onFreezeSelectedTracks() { MainController.this.onFreezeSelectedTracks(); }
                    @Override public void onUnfreezeSelectedTracks() { MainController.this.onUnfreezeSelectedTracks(); }
                    @Override public void onTimeStretchClip() { MainController.this.onTimeStretchClip(); }
                    @Override public void onPitchShiftClip() { MainController.this.onPitchShiftClip(); }
                    @Override public void onOpenImmersiveAb() { MainController.this.onOpenImmersiveAb(); }
                    @Override public void onImmersiveAbToggle() { MainController.this.onImmersiveAbToggle(); }
                    @Override public void onToggleCommandPalette() {
                        if (commandPaletteView != null) commandPaletteView.toggle();
                    }
                    @Override public void onSwitchToWorkspaceSlot(int slotIndex) {
                        if (workspaceManager != null) workspaceManager.switchToSlot(slotIndex);
                    }
                    @Override public void onSaveWorkspaceAs() {
                        if (workspaceManager == null) return;
                        String name = promptWorkspaceName();
                        if (name != null && !name.isBlank()) {
                            workspaceManager.saveCurrentAs(name.trim());
                        }
                    }
                    // ── Dockable panels (F3 / F4 / F5) ────────────────────
                    // Story 285 — the dock manager is the single entry point;
                    // its Host then calls into the legacy
                    // viewNavigationController / browserPanelController as the
                    // underlying mechanism (not a parallel one).
                    @Override public void onToggleDockMixer() {
                        toggleCenterDockPanel(DefaultWorkspaces.PANEL_MIXER);
                    }
                    @Override public void onToggleDockBrowser() {
                        if (dockManager != null) dockManager.toggleVisible(DefaultWorkspaces.PANEL_BROWSER);
                    }
                    @Override public void onToggleDockArrangement() {
                        toggleCenterDockPanel(DefaultWorkspaces.PANEL_ARRANGEMENT);
                    }
                    @Override public void onMixerToggleAB() {
                        if (viewNavigationController != null
                                && viewNavigationController.getMixerView() != null) {
                            viewNavigationController.getMixerView().toggleAB();
                        }
                    }
                    @Override public void onCreateCheckpoint() {
                        if (snapshotsController != null) snapshotsController.createCheckpoint();
                    }
                    @Override public void onOpenSnapshots() {
                        if (snapshotsController != null) snapshotsController.openBrowser();
                    }
                }, this::projectActionsAllowed);
        createCommandPaletteView();
    }

    /**
     * Builds the {@link CommandPaletteView} using the same action-handler
     * map as {@link KeyboardShortcutController}. The entry supplier
     * re-evaluates the {@link KeyBindingManager} display text on each
     * invocation, so rebound shortcuts are reflected when the palette opens.
     */
    private void createCommandPaletteView() {
        if (keyboardShortcutController == null) {
            return;
        }
        java.util.Map<DawAction, Runnable> handlers = keyboardShortcutController.buildActionHandlers();
        CommandPaletteRecentsStore recentsStore = new CommandPaletteRecentsStore();
        commandPaletteView = new CommandPaletteView(
                () -> commandPaletteEntries(handlers, keyBindingManager, this::closeProjectAvailable),
                recentsStore);
    }

    /**
     * The Command Palette's entries, built each time it opens: one per action
     * with a handler but the palette itself, its shortcut as the key bindings
     * show it now. Close Project's entry is enabled exactly while the File
     * menu's item is — the same {@code closeProjectAvailable} predicate — and
     * only a disabled one carries its reason (story 333, ruling 2 OQ-2;
     * Control Synchronization book §2.8). Package-private and static, so a
     * test builds the entries the application builds. FX thread.
     *
     * @param handlers              the keyboard controller's handlers, the palette's actions
     * @param keyBindingManager     the shortcuts shown, or {@code null} for none
     * @param closeProjectAvailable whether Close Project has anything to close
     * @return the entries
     */
    static java.util.List<CommandPaletteEntry> commandPaletteEntries(java.util.Map<DawAction, Runnable> handlers,
            KeyBindingManager keyBindingManager, java.util.function.BooleanSupplier closeProjectAvailable) {
        java.util.List<CommandPaletteEntry> entries = new java.util.ArrayList<>();
        for (DawAction action : DawAction.values()) {
            if (action == DawAction.OPEN_COMMAND_PALETTE) {
                // Don't list the palette itself.
                continue;
            }
            Runnable h = handlers.get(action);
            if (h == null) continue;
            String shortcut = keyBindingManager == null ? ""
                    : keyBindingManager.getDisplayText(action);
            if (action == DawAction.CLOSE_PROJECT) {
                boolean available = closeProjectAvailable.getAsBoolean();
                entries.add(new CommandPaletteEntry(
                        action.name(),
                        action.displayName(),
                        shortcut,
                        action.category().displayName(),
                        available,
                        available ? "" : ProjectCloseText.text("close.palette.unavailable"),
                        null,
                        h));
                continue;
            }
            entries.add(CommandPaletteEntry.of(
                    action.name(),
                    action.displayName(),
                    shortcut,
                    action.category().displayName(),
                    null,
                    h));
        }
        return entries;
    }

    private void initializeNotificationBar() {
        notificationBar = new NotificationBar();
        notificationBar.setHistoryService(notificationHistoryService);
        notificationBarContainer.getChildren().add(notificationBar);
        HBox.setHgrow(notificationBar, Priority.ALWAYS);
        // Story 273 — the transient toast and the inspector Notifications
        // section share the one notification log so there is exactly one
        // notification stream feeding both surfaces (§7.8).
        if (inspectorDrawer != null) {
            inspectorDrawer.setNotificationHistoryService(notificationHistoryService);
        }
    }

    /**
     * Reveals (or, when already shown, collapses) the inspector
     * Notifications section — story 273 replaces the former standalone
     * notification-history panel toggle.
     */
    private void toggleNotificationHistory() {
        if (inspectorDrawer == null) {
            return;
        }
        if (isNotificationHistoryVisible()) {
            revealNotifications(false);
            status("Notifications collapsed", DawIcon.BELL_RING);
        } else {
            revealNotifications(true);
            status("Notifications opened", DawIcon.BELL_RING);
        }
    }

    /**
     * @return whether the inspector Notifications section is currently
     *         revealed (drawer expanded and the section expanded).
     */
    private boolean isNotificationHistoryVisible() {
        return inspectorDrawer != null
                && inspectorDrawer.isExpanded()
                && inspectorDrawer.getNotificationsSection().isExpanded();
    }

    /** Expands or collapses the inspector Notifications section. */
    private void setNotificationHistoryVisible(boolean visible) {
        revealNotifications(visible);
    }

    /**
     * Single source of truth for revealing/hiding the inspector
     * Notifications section, shared by the toggle command and
     * workspace-restore so the two cannot drift. Expanding also expands
     * the drawer; collapsing leaves the drawer itself untouched.
     */
    private void revealNotifications(boolean visible) {
        if (inspectorDrawer == null) {
            return;
        }
        if (visible) {
            inspectorDrawer.setExpanded(true);
            inspectorDrawer.getNotificationsSection().setExpanded(true);
        } else {
            inspectorDrawer.getNotificationsSection().setExpanded(false);
        }
    }

    /**
     * Story 129 (UI) — Composes a {@link com.benesquivelmusic.daw.core.audio.performance.TrackCpuBudgetEnforcer
     * TrackCpuBudgetEnforcer} for the current project, registers every
     * mixer channel with its persisted budget, attaches a
     * {@link TrackBudgetUiBinding} that surfaces toast notifications and
     * "⚠" badges, and installs the enforcer on the live audio engine.
     *
     * <p>Re-entrant: when a project is reloaded or the engine reconfigured,
     * the previous binding is closed and the previous enforcer, with its
     * xrun log listener, is handed to the {@link #cpuBudgetEnforcerRetirer},
     * which detaches it and closes it once the block in flight has ended
     * (story 338, ruling E203), before fresh ones are constructed.</p>
     */
    private void installTrackCpuBudgetEnforcer() {
        try {
            // Tear down any pre-existing enforcer / binding so a project
            // reload does not leak subscribers.
            if (trackBudgetUiBinding != null) {
                trackBudgetUiBinding.close();
                trackBudgetUiBinding = null;
            }
            if (cpuBudgetEnforcer != null) {
                // Story 338, ruling E203 — the xrun log's listener is not cancelled: it stays subscribed until
                // the retirer's close, which delivers what it had queued, then its completion. The fields are
                // cleared first, so a retirement that throws leaves neither naming the enforcer it closed.
                com.benesquivelmusic.daw.core.audio.performance.TrackCpuBudgetEnforcer replaced =
                        cpuBudgetEnforcer;
                ShedLogSubscriber replacedListener = cpuBudgetLogListener;
                cpuBudgetEnforcer = null;
                cpuBudgetLogListener = null;
                cpuBudgetEnforcerRetirer.retire(replaced, replacedListener);
            }

            // Story 338, ruling E204 — one read, so the enforcer's block time is one format's.
            AudioFormat format = audioEngine.getFormat();
            double masterFraction = settingsModel != null
                    ? settingsModel.getMasterCpuBudgetFraction()
                    : SettingsModel.DEFAULT_MASTER_CPU_BUDGET_FRACTION;
            // Clamp defensively to the enforcer's legal interval —
            // zero / NaN / >1 would throw and crash startup.
            if (Double.isNaN(masterFraction) || masterFraction <= 0.0 || masterFraction > 1.0) {
                masterFraction = 1.0;
            }
            cpuBudgetEnforcer = new com.benesquivelmusic.daw.core.audio.performance.TrackCpuBudgetEnforcer(
                    format.sampleRate(), format.bufferSize(), masterFraction, System::nanoTime);

            // Register every existing mixer channel with its persisted
            // budget. Channels created later (new tracks) get registered
            // through the same call site after creation.
            registerAllChannelsWithEnforcer();

            // Subscribe a UI binding that throttles toast notifications
            // (one per track per 30 s) and refreshes the mixer view's
            // degraded badge set on the JavaFX thread.
            trackBudgetUiBinding = new TrackBudgetUiBinding(
                    windowNotifications,
                    this::trackNameFor,
                    _ -> {
                        MixerView mv = viewNavigationController != null
                                ? viewNavigationController.getMixerView()
                                : null;
                        if (mv != null) {
                            mv.refresh();
                        }
                    },
                    this::postFx,
                    System::nanoTime);
            cpuBudgetEnforcer.performanceEvents().subscribe(trackBudgetUiBinding);
            // Story 338 (rulings E181, E199 and E200) — and a track's markings, as one Budget entry per run in the xrun log.
            if (audioEngineController != null) {
                ShedLogSubscriber budgetLog = new ShedLogSubscriber(audioEngineController.xrunJournal());
                cpuBudgetEnforcer.performanceEvents().subscribe(budgetLog);
                cpuBudgetLogListener = budgetLog;
            }

            // Wire the predicate and the "CPU Budget…" menu handler
            // into the mixer view so degraded strips render the badge
            // and the user can edit per-channel budgets.
            MixerView mv = viewNavigationController != null
                    ? viewNavigationController.getMixerView()
                    : null;
            if (mv != null) {
                final TrackBudgetUiBinding binding = trackBudgetUiBinding;
                mv.setDegradedTrackPredicate(binding::isDegraded);
                mv.setOnConfigureCpuBudget(this::openChannelCpuBudgetDialog);
            }

            audioEngine.setCpuBudgetEnforcer(cpuBudgetEnforcer);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to install per-track CPU budget enforcer", e);
        }
    }

    /** Re-registers every mixer channel with the live enforcer. */
    private void registerAllChannelsWithEnforcer() {
        if (cpuBudgetEnforcer == null || project == null) {
            return;
        }
        // Use the track id as the enforcer's track id so the binding's
        // notification text and the strip badge line up with the mixer.
        for (Track track : project.getTracks()) {
            com.benesquivelmusic.daw.core.mixer.MixerChannel ch =
                    project.getMixerChannelForTrack(track);
            if (ch != null) {
                cpuBudgetEnforcer.registerTrack(track.getId(), ch.getCpuBudget());
            }
        }
    }

    /** Story 338 — the name of the open project's track {@code trackId}; empty when it has no such track. FX. */
    private Optional<String> existingTrackName(String trackId) {
        if (project == null || trackId == null) {
            return Optional.empty();
        }
        return project.getTracks().stream().filter(track -> trackId.equals(track.getId())).findFirst()
                .map(Track::getName);
    }

    /** Returns the human display name for the given track id, or the id itself if unknown. */
    private String trackNameFor(String trackId) {
        if (project == null || trackId == null) {
            return trackId;
        }
        for (Track track : project.getTracks()) {
            if (trackId.equals(track.getId())) {
                return track.getName();
            }
        }
        return trackId;
    }

    /**
     * Opens the per-channel CPU-budget dialog. Re-registers the channel on
     * Apply. Refused before the dialog opens, and its Apply refused, while
     * the window's edit gate says no (PR #989 review 5711460812).
     */
    private void openChannelCpuBudgetDialog(com.benesquivelmusic.daw.core.mixer.MixerChannel channel) {
        if (!projectActionsAllowed()) return;
        if (channel == null) {
            return;
        }
        ChannelCpuBudgetDialog dialog = new ChannelCpuBudgetDialog(channel, () -> {
            if (cpuBudgetEnforcer == null || project == null) {
                return;
            }
            // Find the matching track id so the enforcer key stays
            // aligned with the mixer/binding.
            for (Track track : project.getTracks()) {
                if (project.getMixerChannelForTrack(track) == channel) {
                    cpuBudgetEnforcer.registerTrack(track.getId(), channel.getCpuBudget());
                    return;
                }
            }
        }, this::projectActionsAllowed);
        dialog.showAndWait();
    }

    /**
     * Installs a {@link PluginInvocationSupervisor} on every mixer channel so
     * that an exception thrown by a plugin on the audio thread bypasses the
     * slot and surfaces as a toast/fault-log entry rather than crashing the
     * session. Wrapped in a try/catch so a wiring glitch cannot prevent the
     * main window from opening.
     */
    private void initializePluginFaultIsolation() {
        try {
            pluginSupervisor = new PluginInvocationSupervisor();
            pluginFaultUiController = new PluginFaultUiController(pluginSupervisor, notificationBar, dispatcher(),
                    this::projectActionsAllowed);
            superviseProjectPlugins(project, pluginSupervisor);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Failed to initialize plugin fault supervisor", e);
        }
    }

    /**
     * Installs the window's plugin supervisor on {@code project}'s mixer: the
     * startup project, and every project a door installs through
     * {@code replacePluginProject} — New, Close, Open, recovery, import,
     * snapshot restore and roll-back — so a plugin that throws on the audio
     * thread in any project is bypassed and reported instead of stopping the
     * stream. {@link com.benesquivelmusic.daw.core.mixer.Mixer#setPluginSupervisor}
     * installs it on every current channel, return bus and the master, and
     * channels added later inherit it. A {@code null} supervisor — fault
     * isolation failed to start — leaves the mixer as it is.
     * Package-private + {@code static} for tests.
     *
     * @param project    the project the window installs
     * @param supervisor the window's supervisor, or {@code null}
     */
    static void superviseProjectPlugins(DawProject project, PluginInvocationSupervisor supervisor) {
        if (supervisor != null) {
            project.getMixer().setPluginSupervisor(supervisor);
        }
    }

    /**
     * Returns the plugin fault UI controller, for menu-bar wiring that opens
     * the fault log dialog. May be {@code null} if initialization failed.
     */
    PluginFaultUiController getPluginFaultUiController() {
        return pluginFaultUiController;
    }

    private void buildBrowserPanel(boolean initiallyVisible) {
        BrowserPanel browserPanel = new BrowserPanel(dispatcher());
        // Per-row audition wiring (story 275) — single-channel preview
        // engine from daw.core (com.benesquivelmusic.daw.core.browser).
        browserPanel.setSampleAuditioner(new SamplePreviewAuditioner());
        browserPanelController = new BrowserPanelController(browserPanel, browserButton, rootPane);
        browserPanelController.setOnVisibilityChanged(() -> {
            toolbarStateStore.saveBrowserVisible(browserPanelController.isPanelVisible());
            if (browserPanelController.isPanelVisible() && historyPanelController != null) {
                if (historyPanelController.isHistoryPanelVisible()) {
                    historyPanelController.setHistoryPanelVisible(false);
                }
            }
        });
        browserPanelController.initialize();
        if (initiallyVisible) {
            browserPanelController.toggleBrowserPanel();
        }
    }

    private void createTempoEditController() {
        // Story 293 — direct dependencies replace the retired Host. Project/undo
        // suppliers read the swappable fields live (init-only controller, not
        // rebuilt on project load); updateTempoDisplay was a no-op (tempo label
        // binds TransportVM.tempo) and is dropped.
        tempoEditController = new TempoEditController(
                tempoLabel,
                () -> project,
                () -> undoManager,
                this::syncMenuStateIfPresent,
                this::status,
                notificationBar,
                this::projectActionsAllowed);
        tempoEditController.install();
    }

    private PeakCache peakCache() {
        if (peakCache == null) {
            peakCache = PeakCache.onVirtualThreads(dispatcher());
        }
        return peakCache;
    }

    private void createArrangementCanvas() {
        ArrangementCanvasFactory.Result result = ArrangementCanvasFactory.create(
                arrangementContentPane,
                new ArrangementCanvasFactory.Host() {
                    @Override public DawProject project() { return project; }
                    @Override public UndoManager undoManager() { return undoManager; }
                    @Override public SelectionModel selectionModel() { return selectionModel; }
                    @Override public EditTool activeEditTool() { return viewNavigationController.getActiveEditTool(); }
                    @Override public boolean isSnapEnabled() { return viewNavigationController.isSnapEnabled(); }
                    @Override public GridResolution gridResolution() { return viewNavigationController.getGridResolution(); }
                    @Override public void refreshCanvas() { repaintArrangementCanvas(); }
                    @Override public void seekToPosition(double beat) { MainController.this.seekToPosition(beat); }
                    @Override public void updateStatusBar(String text) { statusBarLabel.setText(text); }
                    @Override public com.benesquivelmusic.daw.sdk.edit.RippleMode rippleMode() {
                        return project.getRippleMode();
                    }
                    @Override public void showNotification(NotificationLevel level, String message) {
                        notificationBar.show(level, message);
                    }
                    @Override public void onTimeStretchClip() { MainController.this.onTimeStretchClip(); }
                    @Override public void onPitchShiftClip() { MainController.this.onPitchShiftClip(); }
                    @Override public boolean projectActionsAllowed() { return MainController.this.projectActionsAllowed(); }
                    @Override public double playbackRateHz() {
                        AudioFormat engineFormat = audioEngine != null ? audioEngine.getFormat() : null;
                        return (engineFormat != null ? engineFormat : project.getFormat()).sampleRate();
                    }
                },
                this::seekToPosition, viewNavigationController.arrangementNavigator(), peakCache());
        arrangementCanvas = result.canvas();
        // Story 329 (D18) — each clip's body: its waveform, or Loading… while
        // the open's run still owes its source, or Offline.
        if (projectLifecycleController != null) {
            arrangementCanvas.setClipAudioStates(projectLifecycleController.openProjectAudio()::stateOf);
        }
        timelineRuler = result.ruler();
        arrangementRulerHost.getChildren().add(timelineRuler);
        timelineRuler.maxWidthProperty().bind(arrangementContentPane.widthProperty());
        arrangementMinimap.maxWidthProperty().bind(arrangementContentPane.widthProperty());
        // Both tile borders share the same inset. Include the live heights of
        // every fixed row above the lanes, including the UI-scaled ruler.
        trackListHeading.prefHeightProperty().bind(arrangementTimelineHeader.heightProperty()
                .add(arrangementMinimap.heightProperty()).add(arrangementRulerHost.heightProperty()));
        trackListHeading.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        trackListHeading.setMaxHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        new ArrangementViewportControls(viewNavigationController.arrangementNavigator(),
                arrangementCanvas, timelineRuler, trackListPanel, arrangementMinimap,
                arrangementHorizontalScroll, arrangementVerticalScroll, viewNavigationController::zoomArrangementAt,
                viewNavigationController::reportArrangementZoom);
        clipInteractionController = result.clipInteraction();
        if (animationController != null) {
            // Story 197 — install the shared advisor so clip-drag gestures
            // emit ghost previews, drop-zone highlights, snap indicators
            // and modifier-cursor changes via the unified visual layer.
            clipInteractionController.setDragVisualAdvisor(
                    animationController.dragVisualAdvisor());
        }
        repaintArrangementCanvas();
        bindArrangementViewport();
        trackStripController.setArrangementCanvas(arrangementCanvas);
        animationController.setPlayheadUpdateCallback(this::tickArrangementOverlays);
        new ArrangementFileDropTarget(arrangementCanvas, result.dragLayer(),
                animationController != null ? animationController.dragVisualAdvisor() : null,
                () -> project.getTracks(),
                () -> new DragSnap(viewNavigationController.isSnapEnabled(), viewNavigationController.getGridResolution(),
                        project.getTransport().getTimeSignatureNumerator()),
                audioImportController::importAudioFiles).install();
    }

    private void createMenuBar() {
        // Story 293 — the menu controller's former Host mixed action dispatch
        // with six cascade-feeding state queries. The state half is now passed
        // as live BooleanSuppliers (read straight from the authoritative
        // sources); the action half is the renamed MenuActions interface. The
        // dead activeView() query is dropped.
        menuBarController = new DawMenuBarController(
                new DawMenuBarController.MenuActions() {
                    @Override public void onZoomIn() { viewNavigationController.onZoomIn(); }
                    @Override public void onZoomOut() { viewNavigationController.onZoomOut(); }
                    @Override public void onZoomToFit() { viewNavigationController.onZoomToFit(); }
                    @Override public void onNewProject() { projectLifecycleController.onNewProject(); }
                    @Override public void onOpenProject() { projectLifecycleController.onOpenProject(); }
                    @Override public void onSaveProject() { projectLifecycleController.onSaveProject(); }
                    @Override public void onSaveProjectAs() { projectLifecycleController.onSaveProjectAs(); }
                    // Story 333 — the close protocol's doors: one intent with the window's close box (CS book §2.8).
                    @Override public void onCloseProject() { exitCoordinator.request(new ExitCoordinator.CloseDoor.CloseProject()); }
                    @Override public void onExit() { exitCoordinator.request(new ExitCoordinator.CloseDoor.FileExit()); }
                    @Override public void onRecentProjects() { projectLifecycleController.onRecentProjects(); }
                    @Override public void onImportSession() { projectLifecycleController.onImportSession(); }
                    @Override public void onExportSession() { projectLifecycleController.onExportSession(); }
                    @Override public void onOpenRenderQueue() { MainController.this.onOpenRenderQueue(); }
                    @Override public void onImportAudioFile() { audioImportController.onImportAudioFile(); }
                    @Override public void onOpenSnapshots() {
                        if (snapshotsController != null) snapshotsController.openBrowser();
                    }
                    @Override public void onCreateNamedSnapshot() {
                        projectLifecycleController.onCreateNamedSnapshot();
                    }
                    @Override public void onCreateCheckpoint() {
                        if (snapshotsController != null) snapshotsController.createCheckpoint();
                    }
                    @Override public void onArchiveProject() { projectLifecycleController.onArchiveProject(); }
                    @Override public void onRestoreFromArchive() { projectLifecycleController.onRestoreFromArchive(); }
                    @Override public void onRelinkMissingAssets() { projectLifecycleController.onRelinkMissingAssets(); }
                    @Override public void onUndo() { MainController.this.onUndo(); }
                    @Override public void onRedo() { MainController.this.onRedo(); }
                    @Override public void onCopy() { clipEditController.onCopy(); }
                    @Override public void onCut() { clipEditController.onCut(); }
                    @Override public void onPaste() { clipEditController.onPaste(); }
                    @Override public void onDuplicate() { clipEditController.onDuplicate(); }
                    @Override public void onDeleteSelection() { clipEditController.onDeleteSelection(); }
                    @Override public void onToggleSnap() { viewNavigationController.onToggleSnap(); }
                    @Override public void onManagePlugins() { pluginViewController.onManagePlugins(pluginRegistry); }
                    @Override public void onOpenSettings() { MainController.this.onOpenSettings(); }
                    @Override public void onOpenAudioSettings() { MainController.this.onOpenAudioSettings(); }
                    @Override public void onOpenBackupSettings() { MainController.this.onOpenBackupSettings(); }
                    @Override public void onActivateBuiltInPlugin(Class<? extends BuiltInDawPlugin> pluginClass) {
                        pluginViewController.onActivateBuiltInPlugin(pluginClass);
                    }
                    // Story 301 §8.2.1 — Plugins ▸ External submenu: list the
                    // registry's loaded third-party plugins and route an
                    // activation into the contract-driven editor path.
                    @Override public List<ExternalPluginMenuItem> externalPluginMenuItems() {
                        var items = new java.util.ArrayList<ExternalPluginMenuItem>();
                        for (var loaded : pluginRegistry.getLoadedPlugins().entrySet()) {
                            String displayName;
                            try {
                                displayName = loaded.getValue().getDescriptor().name();
                            } catch (RuntimeException e) {
                                // Defensive — a third-party descriptor read can
                                // throw; the menu must still build.
                                displayName = loaded.getKey().className();
                            }
                            items.add(new ExternalPluginMenuItem(loaded.getKey(), displayName));
                        }
                        return items;
                    }
                    @Override public void onActivateExternalPlugin(
                            com.benesquivelmusic.daw.core.plugin.ExternalPluginEntry entry) {
                        com.benesquivelmusic.daw.sdk.plugin.DawPlugin plugin =
                                pluginRegistry.getPlugin(entry);
                        if (plugin == null) {
                            notificationBar.show(NotificationLevel.ERROR,
                                    "Plugin is not loaded: " + entry.className());
                            return;
                        }
                        pluginViewController.onActivateExternalPlugin(plugin);
                    }
                    @Override public void onSwitchView(DawView view) { viewNavigationController.switchView(view); }
                    @Override public void onToggleBrowser() {
                        if (historyPanelController.isHistoryPanelVisible()) { historyPanelController.toggleHistoryPanel(); }
                        browserPanelController.toggleBrowserPanel();
                    }
                    @Override public void onToggleHistory() { historyPanelController.toggleHistoryPanel(); }
                    @Override public void onToggleNotificationHistory() { toggleNotificationHistory(); }
                    @Override public void onToggleVisualizations() { toggleBottomVizGroup(); }
                    @Override public void onToggleSessionManager() { toggleSessionManager(); }
                    @Override public void onToggleFoldFocusedTrack() { MainController.this.onToggleFoldFocusedTrack(); }
                    @Override public void onToggleFoldSelectedTracks() { MainController.this.onToggleFoldSelectedTracks(); }
                    @Override public void onFoldAllAutomation() { MainController.this.onFoldAllAutomation(); }
                    @Override public void onAddTrackFromTemplate() {
                        if (trackTemplateController != null) {
                            trackTemplateController.addTrackFromTemplate();
                        }
                    }
                    @Override public void onManageTemplates() {
                        if (trackTemplateController != null) {
                            trackTemplateController.openManager();
                        }
                    }
                    @Override public void onFreezeFocusedTrack() { MainController.this.onFreezeFocusedTrack(); }
                    @Override public void onUnfreezeFocusedTrack() { MainController.this.onUnfreezeFocusedTrack(); }
                    @Override public void onFreezeSelectedTracks() { MainController.this.onFreezeSelectedTracks(); }
                    @Override public void onUnfreezeSelectedTracks() { MainController.this.onUnfreezeSelectedTracks(); }
                    @Override public void onTimeStretchClip() { MainController.this.onTimeStretchClip(); }
                    @Override public void onPitchShiftClip() { MainController.this.onPitchShiftClip(); }
                    @Override public void onOpenImmersiveAb() { MainController.this.onOpenImmersiveAb(); }
                    @Override public void onHelp() { MainController.this.onHelp(); }
                    @Override public void onOpenLogFolder() { MainController.this.onOpenLogFolder(); }
                },
                keyBindingManager,
                // Story 294 — Save-enabled derives from ProjectVM.dirty, the §1.2
                // "one dirty bit". rebuildViewModels() re-syncs the menu when dirty
                // flips, so Save enables/disables reactively (§6.9 derive-don't-poke).
                () -> projectVM != null && projectVM.isDirty(),
                () -> undoManager.canUndo(),
                () -> undoManager.canRedo(),
                () -> clipboardManager.hasContent(),
                () -> selectionModel.hasClipSelection(),
                () -> !project.getTracks().isEmpty(),
                // Story 329 (D15) — "Relink Missing Assets…" is enabled while the
                // open's report has rows; the owner's change listener re-syncs it.
                () -> projectLifecycleController != null && projectLifecycleController.hasUnresolvedAssets(),
                // Story 333 (ruling R10) — Close Project is enabled while there is
                // something to close; the dirty listener, every rebuild and every
                // folder change re-sync it, and the palette reads the same predicate.
                this::closeProjectAvailable);
        menuBarController.setProjectActionsAllowed(this::projectActionsAllowed);
        javafx.scene.control.MenuBar bar = menuBarController.build();
        // Wire the per-user Workspaces menu (Save Current as… / Switch to…).
        // The WorkspaceManager seeds the six default workspaces on first run
        // (Tracking, Editing, Mixing, Mastering, Spatial, Minimal).
        installWorkspacesMenu(bar);
        Node topNode = rootPane.getTop();
        if (topNode instanceof VBox topVBox) { topVBox.getChildren().addFirst(bar); }
    }

    private void installWorkspacesMenu(javafx.scene.control.MenuBar bar) {
        workspaceManager = new WorkspaceManager(buildWorkspaceHost());
        WorkspacesMenu menuBuilder = new WorkspacesMenu(
                workspaceManager,
                keyBindingManager,
                this::promptWorkspaceName,
                this::exportWorkspaceWithChooser,
                this::importWorkspaceWithChooser);
        menuBuilder.setActionsAllowed(this::projectActionsAllowed);
        javafx.scene.control.Menu workspacesMenu = menuBuilder.build();
        // Insert before the last (Help) menu so Help stays right-most.
        var menus = bar.getMenus();
        int insertIndex = Math.max(0, menus.size() - 1);
        menus.add(insertIndex, workspacesMenu);
    }

    private WorkspaceManager.Host buildWorkspaceHost() {
        return new WorkspaceManager.Host() {
            @Override public java.util.List<String> knownPanelIds() {
                return DefaultWorkspaces.panelIds();
            }
            @Override public boolean isPanelVisible(String panelId) {
                return switch (panelId) {
                    case DefaultWorkspaces.PANEL_BROWSER ->
                            browserPanelController != null && browserPanelController.isPanelVisible();
                    case DefaultWorkspaces.PANEL_HISTORY ->
                            historyPanelController != null && historyPanelController.isHistoryPanelVisible();
                    case DefaultWorkspaces.PANEL_NOTIFICATIONS ->
                            isNotificationHistoryVisible();
                    case DefaultWorkspaces.PANEL_VISUALIZATIONS ->
                            isAnyBottomVizVisible();
                    case DefaultWorkspaces.PANEL_ARRANGEMENT ->
                            viewNavigationController != null
                                    && viewNavigationController.getActiveView() == DawView.ARRANGEMENT;
                    case DefaultWorkspaces.PANEL_MIXER ->
                            viewNavigationController != null
                                    && viewNavigationController.getActiveView() == DawView.MIXER;
                    case DefaultWorkspaces.PANEL_EDITOR ->
                            viewNavigationController != null
                                    && viewNavigationController.getActiveView() == DawView.EDITOR;
                    case DefaultWorkspaces.PANEL_MASTERING ->
                            viewNavigationController != null
                                    && viewNavigationController.getActiveView() == DawView.MASTERING;
                    default -> false;
                };
            }
            @Override public void setPanelVisible(String panelId, boolean visible) {
                switch (panelId) {
                    case DefaultWorkspaces.PANEL_BROWSER -> {
                        if (browserPanelController != null
                                && browserPanelController.isPanelVisible() != visible) {
                            browserPanelController.toggleBrowserPanel();
                        }
                    }
                    case DefaultWorkspaces.PANEL_HISTORY -> {
                        if (historyPanelController != null
                                && historyPanelController.isHistoryPanelVisible() != visible) {
                            historyPanelController.toggleHistoryPanel();
                        }
                    }
                    case DefaultWorkspaces.PANEL_NOTIFICATIONS -> {
                        if (isNotificationHistoryVisible() != visible) {
                            setNotificationHistoryVisible(visible);
                        }
                    }
                    case DefaultWorkspaces.PANEL_VISUALIZATIONS -> {
                        if (isAnyBottomVizVisible() != visible) {
                            setBottomVizGroupVisible(visible);
                        }
                    }
                    case DefaultWorkspaces.PANEL_ARRANGEMENT -> {
                        if (visible && viewNavigationController != null) {
                            viewNavigationController.switchView(DawView.ARRANGEMENT);
                        }
                    }
                    case DefaultWorkspaces.PANEL_MIXER -> {
                        if (visible && viewNavigationController != null) {
                            viewNavigationController.switchView(DawView.MIXER);
                        }
                    }
                    case DefaultWorkspaces.PANEL_EDITOR -> {
                        if (visible && viewNavigationController != null) {
                            viewNavigationController.switchView(DawView.EDITOR);
                        }
                    }
                    case DefaultWorkspaces.PANEL_MASTERING -> {
                        if (visible && viewNavigationController != null) {
                            viewNavigationController.switchView(DawView.MASTERING);
                        }
                    }
                    default -> { /* unknown panel id — forward compatible */ }
                }
            }
            // ── Dock layout integration ─────────────────────────────────
            @Override public String captureDockLayoutJson() {
                return dockManager == null ? "" : dockManager.captureJson();
            }
            @Override public void applyDockLayoutJson(String dockLayoutJson) {
                applyDockLayoutJsonGuarded(dockLayoutJson);
            }
        };
    }

    /**
     * Adapter Dockable for the arrangement view — the cached arrangement
     * node is owned by {@link ViewNavigationController}'s {@code viewCache}
     * (a {@code Node}, not a class that can implement {@link Dockable}), so
     * the contract is supplied here.
     */
    private record ArrangementDockable() implements Dockable {
        @Override public String dockId()          { return DefaultWorkspaces.PANEL_ARRANGEMENT; }
        @Override public String displayName()     { return "Arrangement"; }
        @Override public String iconName()        { return "TIMELINE"; }
        @Override public DockZone preferredZone() { return DockZone.CENTER; }
    }

    /**
     * Story 287 — metadata-only {@link Dockable} for the Room-3D telemetry
     * display. Its mounted node is the shared {@link #telemetryView} (the
     * Room-3D display and the telemetry setup form are the two faces of one
     * plugin view), so there is no second {@code RoomTelemetryDisplay}.
     */
    private record RoomTelemetryDockable() implements Dockable {
        @Override public String dockId()          { return DefaultWorkspaces.PANEL_ROOM_3D; }
        @Override public String displayName()     { return "Room 3D"; }
        @Override public String iconName()        { return "SURROUND"; }
        @Override public DockZone preferredZone() { return DockZone.RIGHT; }
    }

    /**
     * Story 285 — instantiates the single application-wide {@link DockManager}
     * and registers every top-level panel. Called once from
     * {@link #initialize()} after the menu bar / workspace manager are wired.
     */
    private void installDockManager() {
        dockManager = new DockManager(new MainControllerDockHost());
        dockManager.register(new ArrangementDockable());
        if (viewNavigationController != null) {
            MixerView mixer = viewNavigationController.getMixerView();
            if (mixer != null) dockManager.register(mixer);
            EditorView editor = viewNavigationController.getEditorView();
            if (editor != null) dockManager.register(editor);
            MasteringView mastering = viewNavigationController.getMasteringView();
            if (mastering != null) dockManager.register(mastering);
        }
        if (browserPanelController != null && browserPanelController.getBrowserPanel() != null) {
            dockManager.register(browserPanelController.getBrowserPanel());
        }
        // §4.3 — Session Manager dock. Registered on the RIGHT edge; starts
        // hidden and is populated on project open (refreshSessionManager()).
        sessionManagerDock = new SessionManagerDock();
        sessionManagerDock.addEventHandler(
                SessionManagerDock.SnapshotDockEvent.CREATE_REQUESTED,
                _ -> projectLifecycleController.onCreateNamedSnapshot());
        sessionManagerDock.addEventHandler(
                SessionManagerDock.SnapshotDockEvent.RESTORE_REQUESTED,
                event -> {
                    if (snapshotsController != null) {
                        snapshotsController.restoreEntry(event.getEntry());
                    }
                });
        sessionManagerDock.addEventHandler(
                SessionManagerDock.SnapshotDockEvent.COMPARE_REQUESTED,
                event -> {
                    if (snapshotsController != null) {
                        snapshotsController.compareEntry(event.getEntry());
                    }
                });
        dockManager.register(sessionManagerDock);
        // Story 287 — register the eight visualization dockables.
        registerVisualizationDockables();
        // Align initial dock visibility with the live chrome before
        // releasing the host's reconciliation guard, so the first
        // toggleVisible() the user invokes reflects the actual seam (e.g.
        // F3 from a hidden mixer flips visible=false → true).
        DawView active = viewNavigationController == null
                ? DawView.ARRANGEMENT
                : viewNavigationController.getActiveView();
        dockManager.setVisible(DefaultWorkspaces.PANEL_ARRANGEMENT, active == DawView.ARRANGEMENT);
        dockManager.setVisible(DefaultWorkspaces.PANEL_MIXER, active == DawView.MIXER);
        dockManager.setVisible(DefaultWorkspaces.PANEL_EDITOR, active == DawView.EDITOR);
        dockManager.setVisible(DefaultWorkspaces.PANEL_MASTERING, active == DawView.MASTERING);
        dockManager.setVisible(DefaultWorkspaces.PANEL_BROWSER,
                browserPanelController != null && browserPanelController.isPanelVisible());
        dockManager.setVisible(DefaultWorkspaces.PANEL_SESSION_MANAGER, false);
        // Restore persisted independent analyzer visibility; Telemetry / Room-3D start hidden.
        seedVisualizationVisibility();
        dockHostReconciliationSuppressed = false;
    }

    /**
     * Story 287 — wraps each analyzer display in a
     * {@link com.benesquivelmusic.daw.app.ui.display.DockableVisualizationPanel}
     * adapter (BOTTOM zone, kept in {@link #vizDockables} so the host can
     * mount them), constructs the single eager {@link #telemetryView}, and
     * registers its {@code getSetupPanel()} as {@code PANEL_TELEMETRY} plus
     * a {@link RoomTelemetryDockable} for {@code PANEL_ROOM_3D}.
     */
    private void registerVisualizationDockables() {
        createTelemetryView();
        registerVisualizationDockables(dockManager, vizDockables,
                spectrumDisplay, levelMeterDisplay, waveformDisplay,
                correlationDisplay, loudnessDisplay, tunerDisplay, telemetryView);
    }

    /**
     * Story 287 — the canonical registration of the six BOTTOM analyzer
     * dockables plus the shared telemetry / Room-3D dockables. Extracted as a
     * package-private seam so {@code VisualizationDockablesRegisteredTest} can
     * assert against the real production registration list (ids, zones,
     * adapter count) without FXML-loading {@code MainController}. The caller
     * supplies the six analyzer display regions and the shared
     * {@link TelemetryView}; the populated adapters are stored in
     * {@code vizDockables} so the host can later mount them.
     */
    static void registerVisualizationDockables(
            DockManager dockManager,
            java.util.Map<String, com.benesquivelmusic.daw.app.ui.display.DockableVisualizationPanel> vizDockables,
            javafx.scene.layout.Region spectrumDisplay,
            javafx.scene.layout.Region levelMeterDisplay,
            javafx.scene.layout.Region waveformDisplay,
            javafx.scene.layout.Region correlationDisplay,
            javafx.scene.layout.Region loudnessDisplay,
            javafx.scene.layout.Region tunerDisplay,
            TelemetryView telemetryView) {
        registerVizPanel(dockManager, vizDockables, DefaultWorkspaces.PANEL_SPECTRUM, "Spectrum",
                "SPECTRUM", DawIcon.SPECTRUM, "tile-header-accent-green", spectrumDisplay);
        registerVizPanel(dockManager, vizDockables, DefaultWorkspaces.PANEL_LEVELS, "Peak / RMS",
                "PEAK", DawIcon.PEAK, "tile-header-accent-orange", levelMeterDisplay);
        registerVizPanel(dockManager, vizDockables, DefaultWorkspaces.PANEL_WAVEFORM, "Oscilloscope",
                "OSCILLOSCOPE", DawIcon.OSCILLOSCOPE, "tile-header-accent-cyan", waveformDisplay);
        registerVizPanel(dockManager, vizDockables, DefaultWorkspaces.PANEL_CORRELATION, "Correlation",
                "PHASE_METER", DawIcon.PHASE_METER, "tile-header-accent-red", correlationDisplay);
        registerVizPanel(dockManager, vizDockables, DefaultWorkspaces.PANEL_LOUDNESS, "Loudness",
                "LOUDNESS_METER", DawIcon.LOUDNESS_METER, "tile-header-accent-purple", loudnessDisplay);
        // No dedicated tuner glyph in DawIcon (story 265 Lucide set) — MUSIC_NOTE
        // is the closest pitch-related metering glyph.
        registerVizPanel(dockManager, vizDockables, DefaultWorkspaces.PANEL_TUNER, "Tuner",
                "MUSIC_NOTE", DawIcon.MUSIC_NOTE, "tile-header-accent-green", tunerDisplay);

        // Telemetry / Room-3D share one eager TelemetryView (story 287
        // Decision 1). The registered Dockable for PANEL_TELEMETRY is the
        // setup-panel instance (for identity / anti-duplication); the
        // mounted node for BOTH ids is the parent telemetryView (resolveNode).
        dockManager.register(telemetryView.getSetupPanel());
        dockManager.register(new RoomTelemetryDockable());
    }

    private static void registerVizPanel(
            DockManager dockManager,
            java.util.Map<String, com.benesquivelmusic.daw.app.ui.display.DockableVisualizationPanel> vizDockables,
            String dockId, String displayName, String iconName,
            DawIcon icon, String accentStyleClass,
            javafx.scene.layout.Region display) {
        var panel = new com.benesquivelmusic.daw.app.ui.display.DockableVisualizationPanel(
                dockId, displayName, iconName, DockZone.BOTTOM, icon, accentStyleClass, display);
        vizDockables.put(dockId, panel);
        dockManager.register(panel);
    }

    /**
     * Story 287 — constructs the single application-wide {@link TelemetryView}
     * if not already created, wiring it to the current project and the
     * dirty-flag callback (the lifecycle the old standalone telemetry
     * window used to own in {@code PluginViewController}).
     */
    private void createTelemetryView() {
        if (telemetryView != null) return;
        telemetryView = new TelemetryView();
        telemetryView.setProject(project);
        telemetryView.setOnDirtyChanged(this::setProjectDirtyFromTelemetry);
        // PR #989 review 5711460812 — its saves write the project: they read the edit gate.
        telemetryView.setProjectActionsAllowed(this::projectActionsAllowed);
    }

    private void setProjectDirtyFromTelemetry() {
        if (!projectActionsAllowed()) return;
        project.markDirty();
        if (menuBarController != null) menuBarController.syncMenuState();
    }

    /**
     * Restores six independently persisted analyzer panels, migrating the legacy row gate.
     * Tuner is hidden by default; subsequent toggles restore its saved value.
     */
    private void seedVisualizationVisibility() {
        VisualizationPreferences prefs = new VisualizationPreferences(
                Preferences.userNodeForPackage(VisualizationPreferences.class));
        prefs.restore(dockManager);
        visualizationPreferences = prefs;
        dockManager.setVisible(DefaultWorkspaces.PANEL_ROOM_3D, false);
        dockManager.setVisible(DefaultWorkspaces.PANEL_TELEMETRY, false);
    }

    /**
     * Story 287 — disposes the analyzer GpuCanvas displays and the shared
     * telemetry view on app shutdown (FX thread). {@code GpuCanvasView.dispose()}
     * is idempotent, so a display also disposed elsewhere is safe.
     */
    private void disposeVisualizationDisplays() {
        if (analyzerFeeds != null) analyzerFeeds.close();
        if (levelMeterBinding != null) levelMeterBinding.close();
        if (spectrumDisplay != null) spectrumDisplay.dispose();
        if (levelMeterDisplay != null) levelMeterDisplay.dispose();
        if (waveformDisplay != null) waveformDisplay.dispose();
        if (loudnessDisplay != null) loudnessDisplay.dispose();
        if (correlationDisplay != null) correlationDisplay.dispose();
        if (tunerDisplay != null) tunerDisplay.dispose();
        if (telemetryView != null) telemetryView.dispose();
    }

    private void bindAnalyzerDisplays() {
        analyzerFeeds.bindDisplay(spectrumDisplay, com.benesquivelmusic.daw.core.analysis.AnalyzerProcessor.Kind.SPECTRUM,
                snapshot -> spectrumDisplay.updateSpectrum(snapshot instanceof
                        com.benesquivelmusic.daw.core.analysis.AnalyzerSnapshot.Spectrum value ? value.data() : null));
        analyzerFeeds.bindDisplay(waveformDisplay, com.benesquivelmusic.daw.core.analysis.AnalyzerProcessor.Kind.WAVEFORM,
                snapshot -> waveformDisplay.setWaveformData(snapshot instanceof
                        com.benesquivelmusic.daw.core.analysis.AnalyzerSnapshot.Waveform value ? value.data() : null));
        analyzerFeeds.bindDisplay(correlationDisplay, com.benesquivelmusic.daw.core.analysis.AnalyzerProcessor.Kind.CORRELATION,
                snapshot -> correlationDisplay.update(snapshot instanceof
                        com.benesquivelmusic.daw.core.analysis.AnalyzerSnapshot.Correlation value ? value.data() : null));
        analyzerFeeds.bindDisplay(loudnessDisplay, com.benesquivelmusic.daw.core.analysis.AnalyzerProcessor.Kind.LOUDNESS,
                snapshot -> loudnessDisplay.update(snapshot instanceof
                        com.benesquivelmusic.daw.core.analysis.AnalyzerSnapshot.Loudness value ? value.data() : null));
        analyzerFeeds.bindDisplay(tunerDisplay, com.benesquivelmusic.daw.core.analysis.AnalyzerProcessor.Kind.PITCH,
                snapshot -> tunerDisplay.update(snapshot instanceof
                        com.benesquivelmusic.daw.core.analysis.AnalyzerSnapshot.Pitch value ? value.data() : null));
    }

    // ── Story 287 — bottom-analyzer group toggle (replaces the retired
    //    VisualizationPanelController row-visibility toggle). The six BOTTOM
    //    analyzer panels are treated as a group: "Toggle Visualizations" and
    //    the Mixing/Mastering workspace presets show/hide them together.

    /**
     * Returns {@code true} if the given analyzer panel currently lives in its
     * own floating window (zone {@code FLOATING}) rather than the bottom strip.
     * Floated analyzers are independent of the strip group toggle.
     */
    private boolean isVizPanelFloating(String panelId) {
        return dockManager != null && dockManager.layout().entry(panelId)
                .map(e -> e.zone() == DockZone.FLOATING).orElse(false);
    }

    /**
     * Returns {@code true} if any analyzer panel is visible <em>in the bottom
     * strip</em>. A panel the user has floated into its own window is excluded:
     * floating detaches it from the strip group, so it neither counts toward
     * nor is touched by the group toggle (see {@link #setBottomVizGroupVisible}).
     */
    private boolean isAnyBottomVizVisible() {
        if (dockManager == null) return false;
        for (String id : vizDockables.keySet()) {
            if (isVizPanelFloating(id)) continue;
            if (dockManager.layout().entry(id).map(DockEntry::visible).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Sets the analyzer panels visible / hidden as a group. The model updates
     * are batched under the reconciliation guard (so no per-panel reconcile
     * passes fire); the strip is then mounted/unmounted directly. Mounting
     * directly — rather than relying on a final firing {@code setVisible} — is
     * robust even when the last panel's visibility was already at the target
     * (in which case {@code setVisible} is a no-op and would fire nothing).
     *
     * <p>Panels the user has floated into their own windows are skipped
     * entirely: a floated analyzer is independent of the strip group, so the
     * group toggle must neither flip its visibility flag nor yank its node back
     * into the strip (which would strand an empty floating window).</p>
     */
    private void setBottomVizGroupVisible(boolean visible) {
        if (dockManager == null || vizDockables.isEmpty()) return;
        boolean prior = dockHostReconciliationSuppressed;
        dockHostReconciliationSuppressed = true;
        try {
            for (String id : vizDockables.keySet()) {
                if (isVizPanelFloating(id)) continue;
                dockManager.setVisible(id, visible);
            }
        } finally {
            dockHostReconciliationSuppressed = prior;
        }
        for (String id : vizDockables.keySet()) {
            if (isVizPanelFloating(id)) continue;
            mountBottomVizPanel(id, visible);
        }
        if (visualizationPreferences != null) visualizationPreferences.saveLayout(dockManager.layout());
    }

    /** Toggles the BOTTOM analyzer group: any visible → hide all; else show all. */
    private void toggleBottomVizGroup() {
        setBottomVizGroupVisible(!isAnyBottomVizVisible());
    }

    /**
     * Story 282 — instantiates the application-wide
     * {@link com.benesquivelmusic.daw.app.ui.layout.LayoutManager} with a
     * {@link com.benesquivelmusic.daw.app.ui.layout.LayoutManager.Host}
     * bridge to the production {@link DockManager}, wires the View →
     * Layout menu, mounts the persistent bottom-of-window dock manifest
     * bar, and installs scene-root handlers for
     * {@link com.benesquivelmusic.daw.app.ui.layout.PanelDetachRequestedEvent}
     * and {@link com.benesquivelmusic.daw.app.ui.layout.PanelDockRequestedEvent}
     * so panels published from {@code LayoutManager}-aware code flow
     * through the dock manager's float / re-dock API.
     */
    /**
     * Story 287 — applies dock-layout JSON with {@link #applyingDockLayout}
     * set, so {@code reconcileTelemetry} does not auto-float the RIGHT-zone
     * telemetry panels that {@code applyLayout} force-shows for ids the
     * incoming layout never mentioned. Both the LayoutManager and
     * WorkspaceManager dock-restore hosts route through here.
     */
    private void applyDockLayoutJsonGuarded(String json) {
        if (dockManager == null || json == null || json.isEmpty()) return;
        boolean prior = applyingDockLayout;
        applyingDockLayout = true;
        try {
            dockManager.applyJson(json);
        } finally {
            applyingDockLayout = prior;
        }
    }

    private void installLayoutManager() {
        if (dockManager == null) return;
        com.benesquivelmusic.daw.app.ui.layout.LayoutManager.Host host =
                new com.benesquivelmusic.daw.app.ui.layout.LayoutManager.Host() {
                    @Override public String captureDockLayoutJson() {
                        return dockManager.captureJson();
                    }
                    @Override public void applyDockLayoutJson(String json) {
                        if (json != null && !json.isBlank()) {
                            try {
                                applyDockLayoutJsonGuarded(json);
                            } catch (Exception e) {
                                LOG.log(Level.WARNING,
                                        "Failed to apply dock layout JSON; keeping current layout", e);
                            }
                        }
                    }
                };
        layoutManager = new com.benesquivelmusic.daw.app.ui.layout.LayoutManager(host);
        dockManifestModel =
                new com.benesquivelmusic.daw.app.ui.layout.DockManifestModel(dockManager);

        // ── View → Layout menu (alongside Workspaces). ──────────────
        if (menuBarController != null) {
            javafx.scene.control.MenuBar bar = menuBarController.getMenuBar();
            if (bar != null) {
                LayoutsMenu builder = new LayoutsMenu(
                        layoutManager,
                        this::promptLayoutName,
                        this::reportLayoutError,
                        this::openManageLayoutsDialog);
                javafx.scene.control.Menu layoutMenu = builder.build();
                var menus = bar.getMenus();
                // Keep Help right-most; place Layout adjacent to Workspaces.
                int insertIndex = Math.max(0, menus.size() - 1);
                menus.add(insertIndex, layoutMenu);
            }
        }

        // ── PanelDetach / PanelDock event bridges. ──────────────────
        rootPane.addEventHandler(
                com.benesquivelmusic.daw.app.ui.layout.PanelDetachRequestedEvent.PANEL_DETACH_REQUESTED,
                e -> {
                    if (dockManager != null) {
                        // Story 288 — honour the grip-gesture drop point when
                        // present; a null bounds preserves the prior
                        // remembered/default placement behaviour.
                        dockManager.float_(e.getPanelId(), e.getBounds());
                    }
                });
        rootPane.addEventHandler(
                com.benesquivelmusic.daw.app.ui.layout.PanelDockRequestedEvent.PANEL_DOCK_REQUESTED,
                e -> {
                    if (dockManager != null) {
                        // Story 288 review — reconcile() is the authority on
                        // each canonical panel's docked home: it re-derives
                        // placement from the panel id and ignores the recorded
                        // zone. Recording the geometric drop zone would persist
                        // a zone the reconciler never honours (and the manifest
                        // bar, which renders DockEntry.zone, would show it),
                        // while the panel snaps back to its real home. Coerce
                        // the re-dock to that home so model and view agree.
                        DockZone home = dockHomeZone(
                                e.getPanelId(),
                                vizDockables.containsKey(e.getPanelId()),
                                e.getTargetZone());
                        dockManager.moveToEnd(e.getPanelId(), home);
                    }
                });

        // ── Story 288 — drop-zone highlight + re-dock gesture. ───────
        // Bind the dock drop behaviour for TOP/LEFT/RIGHT/CENTER to the
        // BorderPane slot PROPERTIES (not fixed nodes): CENTER is swapped per
        // view, LEFT is null while the browser is hidden, and the Performance
        // Stage save/restore replaces whole slots — binding to the property
        // lets the drop zone follow the live content. The BOTTOM slot is the
        // bottom VBox chrome stack (notification bar, analyzer strip, manifest
        // bar, status bar), so it is bound to the analyzer strip node below
        // instead of the whole slot, keeping the status/manifest chrome out of
        // the BOTTOM hit-region. Handlers are additive (addEventHandler), so
        // the existing clip/sample DnD keeps working.
        com.benesquivelmusic.daw.app.ui.dock.DockDropZones dropZones =
                new com.benesquivelmusic.daw.app.ui.dock.DockDropZones(rootPane);
        dropZones.bindSlot(rootPane.topProperty(), DockZone.TOP);
        dropZones.bindSlot(rootPane.leftProperty(), DockZone.LEFT);
        dropZones.bindSlot(rootPane.rightProperty(), DockZone.RIGHT);
        dropZones.bindSlot(rootPane.centerProperty(), DockZone.CENTER);

        // ── Story 288 — mount the arrangement grip in the timeline header.
        // The arrangement panel lives in FXML (timeline-header HBox); its
        // grip detaches/re-docks the PANEL_ARRANGEMENT dockable. Size the
        // floating window from the cached arrangement node when available.
        if (arrangementTimelineHeader != null) {
            Region arrangementBounds = viewNavigationController != null
                    && viewNavigationController.getCachedArrangementNode() instanceof Region r
                    ? r
                    : rootPane;
            arrangementTimelineHeader.getChildren().add(0,
                    new com.benesquivelmusic.daw.app.ui.dock.PanelGripHandle(
                            DefaultWorkspaces.PANEL_ARRANGEMENT, arrangementBounds));
        }

        // ── Story 287 — bottom analyzer strip (above the manifest bar). ──
        mountVisualizationDockStrip();
        // ── Story 288 — scope the BOTTOM drop zone to the analyzer strip
        // (the BOTTOM-dock content node), not the whole bottom slot, so the
        // status bar and dock manifest bar are not dock drop targets.
        if (vizBottomStrip != null) {
            dropZones.bindNode(vizBottomStrip, DockZone.BOTTOM);
        }
        // ── Bottom manifest bar (above the status bar). ─────────────
        mountDockManifestBar();
        // Story 287 — mount the BOTTOM-zone analyzer panels that are
        // initially visible. The FXML-pre-mounted panels reconcile lazily
        // on the first toggle, but these adapters are not in the scene yet,
        // so seed them from the live layout now (reconciliation guard was
        // already lifted by installDockManager()).
        for (var id : vizDockables.keySet()) {
            DockEntry e = dockManager.layout().entry(id).orElse(null);
            if (e != null && e.zone() != DockZone.FLOATING) {
                mountBottomVizPanel(id, e.visible());
            }
        }
    }

    /**
     * Resolves the docked home zone for a panel id, mirroring the authority
     * encoded in {@code MainControllerDockHost.reconcile(...)} — which
     * re-derives each canonical panel's placement from its id and ignores
     * the recorded zone.
     * The drop-zone re-dock gesture (story 288) coerces to this so the
     * persisted zone, and the manifest bar that renders {@code
     * DockEntry.zone}, match where the panel actually lands instead of the
     * arbitrary geometric zone the user happened to release over.
     *
     * <p>Telemetry panels home to {@code RIGHT} even though {@code
     * reconcileTelemetry} ultimately floats them: {@code RIGHT} is still
     * their nominal/recorded zone, so this keeps the model self-consistent.
     * Kept in lock-step with {@code reconcile(...)}; pinned by
     * {@code DockHomeZoneTest}.</p>
     *
     * @param panelId         the dragged panel id
     * @param isVisualization whether {@code panelId} is one of the BOTTOM
     *                        analyzer adapters ({@code vizDockables})
     * @param fallback        zone for an unrecognised id (forward-compatible)
     */
    static DockZone dockHomeZone(String panelId, boolean isVisualization, DockZone fallback) {
        if (DefaultWorkspaces.PANEL_BROWSER.equals(panelId)) {
            return DockZone.LEFT;
        }
        if (CENTER_ZONE_PANELS.contains(panelId)) {
            return DockZone.CENTER;
        }
        if (DefaultWorkspaces.PANEL_TELEMETRY.equals(panelId)
                || DefaultWorkspaces.PANEL_ROOM_3D.equals(panelId)) {
            return DockZone.RIGHT;
        }
        if (isVisualization) {
            return DockZone.BOTTOM;
        }
        return fallback;
    }

    /**
     * Inserts {@code child} into the bottom-region {@code VBox} immediately
     * above the status bar (its last child), so the bottom region stacks
     * analyzer-strip → manifest-bar → status-bar from top to bottom. The
     * bottom region is the {@code <bottom><VBox>} declared by
     * {@code main-view.fxml}, so it is always present and a {@code VBox}; if
     * that invariant ever changes the child is skipped rather than mounted in
     * the wrong place.
     */
    private void insertAboveStatusBar(Node child) {
        if (rootPane.getBottom() instanceof VBox bottomBox) {
            int idx = Math.max(0, bottomBox.getChildren().size() - 1);
            bottomBox.getChildren().add(idx, child);
        }
    }

    /**
     * Story 287 — creates the bottom analyzer strip and inserts it into the
     * bottom {@code VBox} directly above the dock manifest bar (top-to-bottom
     * in the bottom region: analyzer strip, manifest bar, status bar). The
     * strip stays {@code managed=false} while empty so it takes no vertical
     * space until at least one analyzer is visible.
     */
    private void mountVisualizationDockStrip() {
        vizBottomStrip = new javafx.scene.layout.HBox(8);
        vizBottomStrip.getStyleClass().add("dock-viz-strip");
        vizBottomStrip.setId("vizBottomStrip");
        vizBottomStrip.setPrefHeight(120);
        vizBottomStrip.setMinHeight(0);
        syncVizStripVisibility();
        // The manifest bar is not yet mounted, so the strip lands directly
        // above the status bar; mountDockManifestBar() then inserts the
        // manifest bar between this strip and the status bar.
        insertAboveStatusBar(vizBottomStrip);
    }

    /**
     * Story 287 — mounts or unmounts a BOTTOM-zone analyzer adapter into
     * the bottom strip. Idempotent: a panel already in the desired state
     * is left alone. Preserves left-to-right order by the panel's dock
     * tab-index when (re-)inserting. The strip's own visibility tracks
     * whether it has any children so an empty strip takes no space.
     */
    private void mountBottomVizPanel(String panelId, boolean wantVisible) {
        if (vizBottomStrip == null) return;
        var panel = vizDockables.get(panelId);
        if (panel == null) return;
        boolean present = vizBottomStrip.getChildren().contains(panel);
        if (wantVisible && !present) {
            int insertAt = bottomVizInsertIndex(panelId);
            vizBottomStrip.getChildren().add(insertAt, panel);
            javafx.scene.layout.HBox.setHgrow(panel, javafx.scene.layout.Priority.ALWAYS);
        } else if (!wantVisible && present) {
            vizBottomStrip.getChildren().remove(panel);
        }
        syncVizStripVisibility();
    }

    /**
     * Computes the insertion index for a BOTTOM analyzer adapter so the
     * strip stays ordered by dock tab-index (matching {@code move()} /
     * named-layout ordering) regardless of show/hide order.
     */
    private int bottomVizInsertIndex(String panelId) {
        int myTab = dockManager.layout().entry(panelId)
                .map(DockEntry::tabIndex).orElse(Integer.MAX_VALUE);
        int idx = 0;
        for (Node child : vizBottomStrip.getChildren()) {
            String childId = child instanceof Dockable d ? d.dockId() : null;
            int childTab = childId == null ? Integer.MAX_VALUE
                    : dockManager.layout().entry(childId)
                            .map(DockEntry::tabIndex).orElse(Integer.MAX_VALUE);
            if (childTab <= myTab) idx++;
            else break;
        }
        return idx;
    }

    /** Story 287 — an empty analyzer strip is hidden + unmanaged (no space). */
    private void syncVizStripVisibility() {
        if (vizBottomStrip == null) return;
        boolean hasChildren = !vizBottomStrip.getChildren().isEmpty();
        vizBottomStrip.setVisible(hasChildren);
        vizBottomStrip.setManaged(hasChildren);
    }

    /**
     * Mounts the manifest bar — a horizontal strip of {@code dawg-button}s,
     * one per registered dockable panel — at the bottom of the main
     * window, immediately above the status bar. Each button focuses /
     * unhides its panel via {@link DockManager#toggleVisible(String)}.
     */
    private void mountDockManifestBar() {
        if (dockManifestModel == null) return;
        javafx.scene.layout.HBox bar = new javafx.scene.layout.HBox(4);
        bar.getStyleClass().add("dock-manifest-bar");
        bar.setId("dockManifestBar");
        rebuildManifestBar(bar);
        dockManifestModel.entries().addListener(
                (javafx.collections.ListChangeListener<
                        com.benesquivelmusic.daw.app.ui.layout.DockManifestModel.Entry>) _ ->
                        rebuildManifestBar(bar));
        insertAboveStatusBar(bar);
    }

    private void rebuildManifestBar(javafx.scene.layout.HBox bar) {
        bar.getChildren().clear();
        for (var entry : dockManifestModel.entries()) {
            String panelId = entry.panelId();
            Button btn = new Button(entry.displayName());
            btn.getStyleClass().addAll("dawg-button", "size-default", "dock-manifest-tab");
            btn.setUserData(panelId);
            btn.setOnAction(_ -> dockManifestModel.focusPanel(panelId));
            bar.getChildren().add(btn);
        }
    }

    /**
     * Story 282 — Mission Control "Save Layout As…" prompt. Uses a
     * {@code TextInputDialog} for now; will be migrated to {@code
     * DawgDialog} (story 276 chrome) in a follow-up.
     */
    private String promptLayoutName() {
        var dialog = new javafx.scene.control.TextInputDialog("My Layout");
        dialog.setTitle("Save Layout As");
        dialog.setHeaderText("Save current dock arrangement");
        dialog.setContentText("Layout name:");
        return dialog.showAndWait().orElse(null);
    }

    private void reportLayoutError(String message) {
        if (notificationBar != null) {
            notificationBar.show(NotificationLevel.WARNING, message);
        } else {
            LOG.warning(message);
        }
    }

    private void openManageLayoutsDialog() {
        // Lightweight in-line manager: lists user-saved layouts and lets
        // the user delete them. Built-ins are read-only and absent here.
        var dialog = new javafx.scene.control.Dialog<Void>();
        dialog.setTitle("Manage Layouts");
        dialog.setHeaderText("User-saved layouts (built-ins are read-only)");
        javafx.scene.control.ListView<String> list = new javafx.scene.control.ListView<>();
        for (var l : layoutManager.savedLayouts()) {
            if (!l.builtIn()) list.getItems().add(l.name());
        }
        Button deleteBtn = new Button("Delete");
        Button renameBtn = new Button("Rename\u2026");
        deleteBtn.setOnAction(_ -> {
            String sel = list.getSelectionModel().getSelectedItem();
            if (sel != null && layoutManager.delete(sel)) {
                list.getItems().remove(sel);
            }
        });
        renameBtn.setOnAction(_ -> {
            String sel = list.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            var prompt = new javafx.scene.control.TextInputDialog(sel);
            prompt.setTitle("Rename Layout");
            prompt.setContentText("New name:");
            String newName = prompt.showAndWait().orElse(null);
            if (newName != null && !newName.isBlank()
                    && layoutManager.rename(sel, newName.strip())) {
                int idx = list.getItems().indexOf(sel);
                list.getItems().set(idx, newName.strip());
            }
        });
        javafx.scene.layout.HBox buttons = new javafx.scene.layout.HBox(8, renameBtn, deleteBtn);
        VBox content = new VBox(8, list, buttons);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes()
                .add(javafx.scene.control.ButtonType.CLOSE);
        dialog.showAndWait();
    }

    /**
     * Returns the application-wide {@link com.benesquivelmusic.daw.app.ui.layout.LayoutManager},
     * or {@code null} if it has not been instantiated yet (e.g. during
     * very early startup or in headless tests that did not call
     * {@code initialize()}). Exposed for the story 282 acceptance tests
     * and for {@link ProjectLifecycleController}'s per-project
     * persistence hook.
     */
    com.benesquivelmusic.daw.app.ui.layout.LayoutManager getLayoutManager() {
        return layoutManager;
    }

    /**
     * Returns the {@link com.benesquivelmusic.daw.app.ui.layout.DockManifestModel}
     * driving the bottom-of-window manifest bar, or {@code null} if the
     * dock manager has not been installed yet.
     */
    com.benesquivelmusic.daw.app.ui.layout.DockManifestModel getDockManifestModel() {
        return dockManifestModel;
    }


    /**
     * CENTER zone is a single-selection slot — only one of
     * {@link DefaultWorkspaces#PANEL_ARRANGEMENT},
     * {@link DefaultWorkspaces#PANEL_MIXER},
     * {@link DefaultWorkspaces#PANEL_EDITOR}, or
     * {@link DefaultWorkspaces#PANEL_MASTERING} can be visible at a time.
     * Wraps {@link DockManager#toggleVisible(String)} so that toggling a
     * CENTER panel ON automatically hides any other CENTER panel that was
     * visible (avoiding order-dependent "last entry wins" reconciliation).
     * Toggling the active CENTER panel OFF is a no-op (radio-button
     * behaviour) — the slot has to hold something while the story defers
     * tabbed CENTER targets.
     */
    private void toggleCenterDockPanel(String panelId) {
        if (dockManager == null) return;
        DockEntry entry = dockManager.layout().entry(panelId).orElse(null);
        if (entry == null) return;
        if (entry.visible()) {
            // Active panel — radio-button behaviour: no-op.
            return;
        }
        // Suppress reconciliation while hiding siblings so we don't fire
        // N × N reconcile passes. Only the final setVisible (which shows
        // the requested panel) fires onLayoutChanged — a single pass that
        // reconciles the entire batch atomically.
        dockHostReconciliationSuppressed = true;
        try {
            for (String other : CENTER_ZONE_PANELS) {
                if (!other.equals(panelId)) dockManager.setVisible(other, false);
            }
        } finally {
            dockHostReconciliationSuppressed = false;
        }
        dockManager.setVisible(panelId, true);
    }

    /**
     * {@link DockManager.Host} that reconciles dock layout snapshots back
     * into the existing controllers ({@link BrowserPanelController},
     * {@link ViewNavigationController}) and a per-panel floating {@link Stage}
     * registry. Idempotent: an {@code onLayoutChanged} that matches the
     * current actual state of the chrome is a no-op, so the first fire after
     * register/applyLayout cannot clobber the FXML-mounted view.
     */
    private final class MainControllerDockHost implements DockManager.Host {

        @Override public void onLayoutChanged(DockLayout newLayout) {
            if (dockHostReconciliationSuppressed) return;
            if (visualizationPreferences != null) visualizationPreferences.saveLayout(newLayout);
            for (DockEntry entry : newLayout.entries().values()) {
                reconcile(entry);
            }
        }

        @Override public boolean isScreenAvailableFor(
                com.benesquivelmusic.daw.sdk.ui.Rectangle2D bounds) {
            if (bounds == null) return false;
            javafx.geometry.Rectangle2D fxBounds = new javafx.geometry.Rectangle2D(
                    bounds.x(), bounds.y(),
                    Math.max(1, bounds.width()), Math.max(1, bounds.height()));
            for (Screen screen : Screen.getScreens()) {
                if (screen.getBounds().intersects(fxBounds)) return true;
            }
            return false;
        }

        private void reconcile(DockEntry entry) {
            String id = entry.panelId();
            if (entry.zone() == DockZone.FLOATING) {
                ensureFloating(id, entry);
                return;
            }
            // If a Stage was previously open for this panel, close it now
            // (panel was re-docked).
            Stage existing = floatingStages.remove(id);
            boolean wasFloating = existing != null;
            if (existing != null) existing.close();
            if (wasFloating) {
                // The panel node is still parented inside the closed stage's
                // scene. Detach it so it can be re-parented into the main
                // chrome by the reconcile helpers below.
                detachFromParent(resolveNode(id));
                // Force the controller's internal state to diverge from the
                // desired state so the standard show paths fire. The
                // controllers' flags (panelVisible / activeView) were never
                // updated when the panel was floated — they're stale.
                if (id.equals(DefaultWorkspaces.PANEL_BROWSER)) {
                    if (browserPanelController != null
                            && browserPanelController.isPanelVisible()) {
                        browserPanelController.toggleBrowserPanel();
                    }
                } else if (CENTER_ZONE_PANELS.contains(id)
                        && viewNavigationController != null) {
                    viewNavigationController.invalidateActiveViewCache();
                }
            }
            switch (id) {
                case DefaultWorkspaces.PANEL_BROWSER -> reconcileBrowser(entry.visible());
                case DefaultWorkspaces.PANEL_ARRANGEMENT -> reconcileCenterView(
                        entry.visible(), DawView.ARRANGEMENT);
                case DefaultWorkspaces.PANEL_MIXER -> reconcileCenterView(
                        entry.visible(), DawView.MIXER);
                case DefaultWorkspaces.PANEL_EDITOR -> reconcileCenterView(
                        entry.visible(), DawView.EDITOR);
                case DefaultWorkspaces.PANEL_MASTERING -> reconcileCenterView(
                        entry.visible(), DawView.MASTERING);
                case DefaultWorkspaces.PANEL_TELEMETRY,
                     DefaultWorkspaces.PANEL_ROOM_3D -> reconcileTelemetry(id, entry.visible());
                default -> {
                    // Story 287 — the six BOTTOM-zone analyzer panels are
                    // additive (independent show/hide), mounted into the
                    // bottom strip regardless of which edge zone they land
                    // in (built-in layouts may place them in RIGHT; the
                    // analyzer strip is their canonical home).
                    if (vizDockables.containsKey(id)) {
                        mountBottomVizPanel(id, entry.visible());
                    }
                    // else: unknown id — forward compatible.
                }
            }
        }

        private void detachFromParent(Node content) {
            if (content == null) return;
            javafx.scene.Parent parent = content.getParent();
            if (parent instanceof javafx.scene.layout.BorderPane bp) {
                if (bp.getCenter() == content) bp.setCenter(null);
                else if (bp.getLeft() == content) bp.setLeft(null);
                else if (bp.getRight() == content) bp.setRight(null);
                else if (bp.getTop() == content) bp.setTop(null);
                else if (bp.getBottom() == content) bp.setBottom(null);
            } else if (parent instanceof Pane pane) {
                pane.getChildren().remove(content);
                // Story 287 — floating a BOTTOM analyzer detaches it from the
                // analyzer strip; collapse the strip when it becomes empty so
                // the 120px band doesn't linger with no children.
                if (pane == vizBottomStrip) syncVizStripVisibility();
            } else if (parent == null && content instanceof javafx.scene.Parent p
                    && p.getScene() != null) {
                // The node is a Scene root (getParent() == null but still held
                // by Scene.setRoot). Replace it with an empty Group so the node
                // can be re-parented into the main BorderPane without JavaFX
                // throwing "already set as root of another scene".
                p.getScene().setRoot(new javafx.scene.Group());
            }
        }

        private void reconcileBrowser(boolean wantVisible) {
            if (browserPanelController == null) return;
            if (browserPanelController.isPanelVisible() != wantVisible) {
                browserPanelController.toggleBrowserPanel();
            }
        }

        private void reconcileCenterView(boolean wantVisible, DawView view) {
            if (viewNavigationController == null) return;
            DawView active = viewNavigationController.getActiveView();
            if (wantVisible && active != view) {
                viewNavigationController.switchView(view);
            }
            // No hide-fallback: CENTER is a single-selection slot (see
            // {@link MainController#toggleCenterDockPanel}). Hiding a panel
            // that isn't the active CENTER view is already consistent with
            // the live chrome; hiding the active one is a no-op (the slot
            // has to hold something while the story defers tabbed CENTER
            // targets, so a sibling becoming visible is what changes it).
        }

        /**
         * Story 287 — reconciles a RIGHT-zone telemetry panel
         * ({@code PANEL_TELEMETRY} / {@code PANEL_ROOM_3D}). The main
         * window's RIGHT slot is a single contended slot already swapped
         * between inspector / browser / history (and snapshotted by the
         * Performance Stage), so docking a panel <em>inline</em> alongside
         * the inspector would break those {@code getRight()==X} identity
         * checks. Instead, an explicitly-shown RIGHT telemetry panel is floated
         * into its own {@code Stage} via the standard {@code float_} path
         * (story Non-Goal #2 explicitly allows floating via the API), but never
         * while a layout is being applied ({@code applyingDockLayout}) — so a
         * built-in / restored layout that force-shows the panel never pops a
         * window on File → New / Open. Hiding it hides that window. Both ids resolve to the shared
         * {@link #telemetryView}, so whichever is shown brings up the same
         * view (its internal setup⇄display swap decides the face).
         */
        private void reconcileTelemetry(String id, boolean wantVisible) {
            if (dockManager == null) return;
            // Float only on an explicit user action — never while a layout is
            // being applied. applyLayout force-shows registered panels the
            // incoming layout never mentioned (the built-in layouts predate
            // these panels), which would otherwise pop the telemetry window on
            // File → New / Open / built-in-layout load. A user-saved *floating*
            // telemetry restores via the FLOATING short-circuit in reconcile()
            // (ensureFloating), not this arm, so guarding here doesn't lose it.
            if (wantVisible && !applyingDockLayout) {
                // Both telemetry ids share ONE TelemetryView node, so they
                // are mutually exclusive — showing one hides the other (and
                // its now-empty stage) so the single node is never fought
                // over by two stages. Done under the reconciliation guard so
                // hiding the sibling doesn't trigger an extra reconcile pass.
                String sibling = id.equals(DefaultWorkspaces.PANEL_TELEMETRY)
                        ? DefaultWorkspaces.PANEL_ROOM_3D
                        : DefaultWorkspaces.PANEL_TELEMETRY;
                DockEntry sib = dockManager.layout().entry(sibling).orElse(null);
                if (sib != null && sib.visible()) {
                    boolean prior = dockHostReconciliationSuppressed;
                    dockHostReconciliationSuppressed = true;
                    try {
                        dockManager.setVisible(sibling, false);
                    } finally {
                        dockHostReconciliationSuppressed = prior;
                    }
                    // Close + REMOVE (not just hide) the sibling's stage so the
                    // shared TelemetryView node re-attaches to a fresh stage the
                    // next time the sibling is shown — a hidden-but-retained
                    // stage would re-show empty once the node has moved into our
                    // stage (ensureFloating only re-parents when creating anew).
                    Stage sibStage = floatingStages.remove(sibling);
                    if (sibStage != null) sibStage.close();
                }
                // Float it (idempotent — float_ on an already-floating panel
                // just refreshes bounds). ensureFloating then shows the Stage.
                dockManager.float_(id, null);
            } else {
                // Story 287 — a restored / built-in layout may mark a
                // telemetry panel visible in its preferred RIGHT zone.
                // reconcile() only short-circuits FLOATING-zoned entries to
                // ensureFloating, so this arm always runs for a non-FLOATING
                // zone. Telemetry panels only ever live floating-or-hidden and
                // must not auto-pop their window during layout application
                // (the applyingDockLayout guard above), so coerce the model's
                // visible flag to false to keep the manifest chrome consistent
                // with the hidden rendering instead of silently leaving a
                // "visible" entry that is mounted nowhere.
                if (wantVisible && applyingDockLayout) {
                    boolean prior = dockHostReconciliationSuppressed;
                    dockHostReconciliationSuppressed = true;
                    try {
                        dockManager.setVisible(id, false);
                    } finally {
                        dockHostReconciliationSuppressed = prior;
                    }
                }
                Stage stage = floatingStages.get(id);
                if (stage != null && stage.isShowing()) stage.hide();
            }
        }

        private boolean isTelemetryPanel(String panelId) {
            return DefaultWorkspaces.PANEL_TELEMETRY.equals(panelId)
                    || DefaultWorkspaces.PANEL_ROOM_3D.equals(panelId);
        }

        private void ensureFloating(String panelId, DockEntry entry) {
            Node content = resolveNode(panelId);
            if (content == null) return;
            com.benesquivelmusic.daw.sdk.ui.Rectangle2D b = entry.floatingBounds();
            if (b == null) return;
            Stage stage = floatingStages.get(panelId);
            if (stage == null) {
                stage = new Stage();
                stage.setTitle(displayNameFor(panelId));
                // Own the floating window to the primary stage, which it
                // stays above; the window's disposal hides it when the app
                // exits (story 333, disposeWindowLifetime).
                if (rootPane.getScene() != null && rootPane.getScene().getWindow() != null) {
                    stage.initOwner(rootPane.getScene().getWindow());
                }
                detachFromParent(content);
                javafx.scene.Scene scene = createFloatingDockScene(panelId, content);
                // Apply the active theme + register for live re-theming so
                // the floating panel inherits root-pane styling instead of
                // showing the default JavaFX white background.
                com.benesquivelmusic.daw.app.ui.theme.ThemeManager.getDefault().applyTo(scene);
                stage.setScene(scene);
                // When the user dismisses the floating window via the OS
                // close button, move the panel back to its preferred dock
                // zone so it isn't trapped in a hidden-floating state.
                final String idForHandler = panelId;
                stage.setOnCloseRequest(e -> {
                    if (dockManager == null) return;
                    // Story 287 — telemetry panels live only as floating-or-
                    // hidden (the RIGHT slot is contended; see
                    // reconcileTelemetry). Re-docking would immediately
                    // re-float them, so a close just hides them instead.
                    if (isTelemetryPanel(idForHandler)) {
                        dockManager.setVisible(idForHandler, false);
                        return;
                    }
                    DockZone preferred = dockManager.panel(idForHandler)
                            .map(Dockable::preferredZone)
                            .orElse(DockZone.CENTER);
                    dockManager.move(idForHandler, preferred, 0);
                });
                // Propagate user-driven position/size changes back to the
                // DockManager so workspace captures reflect the actual
                // window placement (not just the launch bounds).
                final Stage stageRef = stage;
                javafx.beans.value.ChangeListener<Number> boundsListener = (obs, oldVal, newVal) -> {
                    if (dockManager == null) return;
                    var currentEntry = dockManager.layout().entry(idForHandler).orElse(null);
                    if (currentEntry == null || currentEntry.zone() != DockZone.FLOATING) return;
                    com.benesquivelmusic.daw.sdk.ui.Rectangle2D actual =
                            new com.benesquivelmusic.daw.sdk.ui.Rectangle2D(
                                    stageRef.getX(), stageRef.getY(),
                                    stageRef.getWidth(), stageRef.getHeight());
                    if (!actual.equals(currentEntry.floatingBounds())) {
                        dockManager.updateFloatingBounds(idForHandler, actual);
                    }
                };
                stage.xProperty().addListener(boundsListener);
                stage.yProperty().addListener(boundsListener);
                stage.widthProperty().addListener(boundsListener);
                stage.heightProperty().addListener(boundsListener);
                // Story 287 — gate the shared TelemetryView's GpuCanvas
                // animation to this window's visibility. GpuCanvas only
                // auto-stops its AnimationTimer when getScene() == null, but a
                // hidden Stage keeps its node's Scene attached — so without this
                // the RoomTelemetryDisplay render loop would keep spinning
                // (CPU/GPU) while the telemetry window is hidden. startAnimation()
                // is a no-op unless the view is in display state, so this is safe
                // in setup state too. (The six BOTTOM analyzers never reach this
                // hidden-but-retained state — they are docked or visibly
                // floating — so the gating is scoped to the telemetry ids.)
                if (isTelemetryPanel(panelId) && telemetryView != null) {
                    final TelemetryView tvRef = telemetryView;
                    stage.showingProperty().addListener((obs, wasShowing, showing) -> {
                        if (showing) tvRef.startAnimation();
                        else tvRef.stopAnimation();
                    });
                }
                floatingStages.put(panelId, stage);
            }
            stage.setX(b.x());
            stage.setY(b.y());
            stage.setWidth(b.width());
            stage.setHeight(b.height());
            if (entry.visible() && !stage.isShowing()) stage.show();
            else if (!entry.visible() && stage.isShowing()) stage.hide();
        }

        private Node resolveNode(String panelId) {
            return switch (panelId) {
                case DefaultWorkspaces.PANEL_BROWSER ->
                        browserPanelController == null ? null
                                : browserPanelController.getBrowserPanel();
                case DefaultWorkspaces.PANEL_MIXER ->
                        viewNavigationController == null ? null
                                : viewNavigationController.getMixerView();
                case DefaultWorkspaces.PANEL_EDITOR ->
                        viewNavigationController == null ? null
                                : viewNavigationController.getEditorView();
                case DefaultWorkspaces.PANEL_MASTERING ->
                        viewNavigationController == null ? null
                                : viewNavigationController.getMasteringView();
                case DefaultWorkspaces.PANEL_ARRANGEMENT ->
                        viewNavigationController == null ? null
                                : viewNavigationController.getCachedArrangementNode();
                // Story 287 — both telemetry ids resolve to the SAME shared
                // TelemetryView: the Room-3D display and the setup form are
                // its two faces, so the whole functional view (Generate /
                // Reconfigure chrome + current face) floats as one unit.
                // (The registered Dockable for PANEL_TELEMETRY is the
                // setup-panel instance for identity; the mounted/floated
                // node is the parent view — intentional, not a bug.)
                case DefaultWorkspaces.PANEL_TELEMETRY,
                     DefaultWorkspaces.PANEL_ROOM_3D -> telemetryView;
                case DefaultWorkspaces.PANEL_SESSION_MANAGER -> sessionManagerDock;
                default ->
                        // Story 287 — the six BOTTOM analyzer adapters resolve
                        // to themselves (used when floating one out).
                        vizDockables.get(panelId);
            };
        }

        private String displayNameFor(String panelId) {
            Dockable d = dockManager == null ? null
                    : dockManager.panel(panelId).orElse(null);
            return d == null ? panelId : d.displayName();
        }
    }

    private String promptWorkspaceName() {
        var dialog = new javafx.scene.control.TextInputDialog("My Workspace");
        dialog.setTitle("Save Workspace");
        dialog.setHeaderText("Save current panel arrangement");
        dialog.setContentText("Workspace name:");
        return dialog.showAndWait().orElse(null);
    }

    private void exportWorkspaceWithChooser(String workspaceName) {
        var chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Export Workspace");
        chooser.setInitialFileName(workspaceName + ".json");
        chooser.getExtensionFilters().add(
                new javafx.stage.FileChooser.ExtensionFilter("JSON", "*.json"));
        java.io.File file = chooser.showSaveDialog(rootPane.getScene() != null
                ? rootPane.getScene().getWindow() : null);
        if (file == null) return;
        try {
            workspaceManager.exportTo(workspaceName, file.toPath());
        } catch (java.io.IOException e) {
            LOG.log(Level.WARNING, "Failed to export workspace " + workspaceName, e);
        }
    }

    private void importWorkspaceWithChooser() {
        var chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Import Workspace");
        chooser.getExtensionFilters().add(
                new javafx.stage.FileChooser.ExtensionFilter("JSON", "*.json"));
        java.io.File file = chooser.showOpenDialog(rootPane.getScene() != null
                ? rootPane.getScene().getWindow() : null);
        if (file == null) return;
        try {
            workspaceManager.importFrom(file.toPath());
        } catch (java.io.IOException e) {
            LOG.log(Level.WARNING, "Failed to import workspace from " + file, e);
        }
    }

    // Story 315 — the Play/Stop/Record/Loop FXML handlers are gone: those
    // buttons are bound by TransportControlBinder in rebuildViewModels() and
    // raise TransportCommands into dispatchTransportCommand() (§2.8 one path).
    // Skip Back/Forward and pre-roll play now ALSO ride the command path
    // (story 315 review follow-up — the last transport gestures that bypassed
    // it); only the FXML method names survive, because the FXML references
    // them. The metronome toggle and the pre/post-roll TOGGLES stay
    // imperative: they are configuration gestures, not transport-state
    // transitions. The loop repaint the old onToggleLoop handler forced is
    // covered by the per-frame tickArrangementOverlays() →
    // applyLoopAndRulerGrid().
    @FXML private void onSkipBack() { dispatchTransportCommand(new SkipBackCommand()); }
    @FXML private void onSkipForward() { dispatchTransportCommand(new SkipForwardCommand()); }
    @FXML private void onToggleMetronome() { if (projectActionsAllowed()) metronomeController.onToggleMetronome(); }
    @FXML private void onAddAudioTrack() { if (projectActionsAllowed()) trackCreationController.onAddAudioTrack(); }
    @FXML private void onAddMidiTrack() { if (projectActionsAllowed()) trackCreationController.onAddMidiTrack(); }

    // ── Lane folding (Issue 568) ────────────────────────────────────────────
    private void onToggleFoldFocusedTrack() {
        if (!projectActionsAllowed()) return;
        if (arrangementCanvas == null) {
            return;
        }
        Track focused = selectionModel.getFocusedTrack();
        if (focused == null) {
            status("No focused track to fold", DawIcon.INFO_CIRCLE);
            return;
        }
        arrangementCanvas.toggleAllFoldsForTrack(focused);
        status((focused.getFoldState().isFullyFolded() ? "Folded: " : "Unfolded: ")
                + focused.getName(), DawIcon.AUTOMATION);
        project.markDirty();
    }

    private void onToggleFoldSelectedTracks() {
        if (!projectActionsAllowed()) return;
        if (arrangementCanvas == null) {
            return;
        }
        var tracks = selectionModel.getTracksInClipSelection();
        if (tracks.isEmpty()) {
            status("No selected tracks to fold", DawIcon.INFO_CIRCLE);
            return;
        }
        // Route through the canvas API so lane-Y caches are invalidated
        // alongside the fold-state mutations — keeps multi-track folds
        // consistent with single-track toggles.
        boolean targetFolded = arrangementCanvas.toggleAllFoldsForTracks(tracks);
        status((targetFolded ? "Folded " : "Unfolded ")
                + tracks.size() + " selected track(s)", DawIcon.AUTOMATION);
        project.markDirty();
    }

    private void onFoldAllAutomation() {
        if (!projectActionsAllowed()) return;
        if (arrangementCanvas == null) {
            return;
        }
        arrangementCanvas.toggleFoldAllAutomation();
        status("Toggled fold for all automation lanes", DawIcon.AUTOMATION);
        project.markDirty();
    }

    // ── Track Freeze and Unfreeze (Story 035) ──────────────────────────────
    // Per-track and batch entry-points wired to the Tracks menu, the
    // Track List right-click menu, and the mixer channel context menu.
    // Each routes through TrackFreezeController which performs the
    // offline render on a virtual thread, surfaces a modeless
    // TaskProgressIndicator, and registers a single undo step.

    private void onFreezeFocusedTrack() {
        if (trackFreezeController == null) return;
        trackFreezeController.freezeTrack(selectionModel.getFocusedTrack());
    }

    private void onUnfreezeFocusedTrack() {
        if (trackFreezeController == null) return;
        trackFreezeController.unfreezeTrack(selectionModel.getFocusedTrack());
    }

    private void onFreezeSelectedTracks() {
        if (trackFreezeController == null) return;
        var tracks = selectionModel.getTracksInClipSelection();
        if (tracks.isEmpty()) {
            // Fall back to the focused track if there is no multi-track
            // selection so the menu entry is never silently a no-op.
            Track focused = selectionModel.getFocusedTrack();
            if (focused != null) {
                trackFreezeController.freezeTrack(focused);
                return;
            }
        }
        trackFreezeController.freezeTracks(tracks);
    }

    private void onUnfreezeSelectedTracks() {
        if (trackFreezeController == null) return;
        var tracks = selectionModel.getTracksInClipSelection();
        if (tracks.isEmpty()) {
            Track focused = selectionModel.getFocusedTrack();
            if (focused != null) {
                trackFreezeController.unfreezeTrack(focused);
                return;
            }
        }
        trackFreezeController.unfreezeTracks(tracks);
    }

    @FXML private void onSaveProject() {
        projectLifecycleController.onSaveProject();
        if (menuBarController != null) menuBarController.syncMenuState();
    }

    @FXML private void onNewProject() {
        projectLifecycleController.onNewProject();
        if (menuBarController != null) menuBarController.syncMenuState();
    }

    @FXML private void onOpenProject() {
        projectLifecycleController.onOpenProject();
        if (menuBarController != null) menuBarController.syncMenuState();
    }

    @FXML private void onRecentProjects() { projectLifecycleController.onRecentProjects(); }
    @FXML private void onImportSession() { projectLifecycleController.onImportSession(); }
    @FXML private void onExportSession() { projectLifecycleController.onExportSession(); }
    @FXML private void onManagePlugins() {
        if (!projectActionsAllowed()) return;
        pluginViewController.onManagePlugins(pluginRegistry);
    }

    @FXML private void onUndo() {
        if (!projectActionsAllowed()) return;
        if (undoManager.undo()) {
            // The project is marked dirty by the per-generation
            // UndoHistoryDirtyBinder (rebuildViewModels) on the UNDONE change.
            status("Undo: " + undoManager.redoDescription(), DawIcon.UNDO);
        } else {
            status("Nothing to undo", DawIcon.INFO_CIRCLE);
        }
        syncMenuStateIfPresent();
    }

    @FXML private void onRedo() {
        if (!projectActionsAllowed()) return;
        if (undoManager.redo()) {
            // Dirty via UndoHistoryDirtyBinder on the REDONE change.
            status("Redo: " + undoManager.undoDescription(), DawIcon.REDO);
        } else {
            status("Nothing to redo", DawIcon.INFO_CIRCLE);
        }
        syncMenuStateIfPresent();
    }

    /**
     * Opens Settings. Refused while {@link #projectActionsAllowed()} says no,
     * whatever asked: its apply writes the open project's tempo, and no
     * dialog opens while the window is inert (PR #989 review 5711460812).
     */
    @FXML private void onOpenSettings() {
        if (!projectActionsAllowed()) return;
        status("Opening settings...", DawIcon.SETTINGS);
        SettingsDialog dialog = createSettingsDialog();
        dialog.showAndWait();
        status("Settings closed", DawIcon.STATUS);
    }

    /**
     * Opens Settings at its Audio category, for whichever surface offers it,
     * such as the menu's Audio Settings item, the Performance Stage's overlay
     * and the notification of an audio failure. Refused as
     * {@link #onOpenSettings()} is, whichever asked (PR #989 review
     * 5711460812).
     */
    void onOpenAudioSettings() {
        if (!projectActionsAllowed()) return;
        status("Opening audio settings...", DawIcon.HEADPHONES);
        SettingsDialog dialog = createSettingsDialog();
        dialog.selectCategory("audio");
        dialog.showAndWait();
        status("Audio settings closed", DawIcon.STATUS);
    }

    /**
     * Builds Settings over the one model shared by live runtime consumers,
     * wiring every category's live seam (audio engine controller, the
     * story-308 Recording and Backups access) so the absorbed categories
     * are live from EVERY entry point, not just their deep links.
     */
    SettingsDialog createSettingsDialog() {
        String previousPluginPaths = settingsModel.getPluginScanPaths();
        SettingsDialog dialog = new SettingsDialog(settingsModel);
        dialog.setAudioEngineController(audioEngineController);
        if (metronomeController != null) {
            dialog.setRecordingSettingsAccess(metronomeController.recordingSettingsAccess());
        }
        BackupSettingsAccess backupAccess = buildBackupSettingsAccess();
        if (backupAccess != null) {
            dialog.setBackupSettingsAccess(backupAccess);
        }
        dialog.setSettingsChangeListener(model -> applyLiveSettings(model, previousPluginPaths));
        // Story 335 (studio rulings R4, ruling-2) — an Apply that carried an
        // edited default tempo hands it here, with the Apply's origin.
        dialog.setDefaultTempoEditListener(this::onDefaultTempoEdited);
        // Story 309 §4.D — General ▸ Startup's "Run setup wizard…" re-opens
        // the first-run wizard on demand.
        dialog.setOnRunSetupWizard(this::showSetupWizard);
        return dialog;
    }

    /** Story 335 — what an Apply that carried an edited default tempo did to the open project. */
    enum DefaultTempoOutcome {
        /** The window's edit gate said no: nothing was written. */
        GATE_CLOSED,
        /** A pristine Untitled project took the tempo as its template: no history entry, still clean. */
        TEMPLATE,
        /** A bulk Apply (wizard, profile import, Restore All Defaults): the open project was not written. */
        BULK_NOT_WRITTEN,
        /** The open project has tempo changes: it was not written. */
        TEMPO_CHANGES,
        /** The open project's tempo already was the edited one: nothing was written. */
        UNCHANGED,
        /** One undoable "Set Tempo" step was written. */
        WRITTEN
    }

    /**
     * Story 335 (studio rulings R4 and ruling-2, engineer critique S1) — what
     * an edited default tempo does to the open project, in this order: the
     * window's edit gate; a pristine Untitled project takes it as its template
     * (no history entry, still clean), whatever the Apply's origin; a bulk
     * Apply writes nothing; a project with tempo changes is not written; an
     * equal tempo writes nothing; otherwise one undoable "Set Tempo" step
     * ({@link TempoEditController#setTempo}).
     *
     * @param project               the open project
     * @param history               the open project's undo history
     * @param projectActionsAllowed the window's edit gate
     * @param pristine              whether the open project is an untouched Untitled one
     * @param bulk                  whether the Apply was a bulk one
     * @param bpm                   the edited default tempo
     * @return what was done
     */
    static DefaultTempoOutcome applyEditedDefaultTempo(DawProject project, UndoManager history,
                                                       BooleanSupplier projectActionsAllowed,
                                                       boolean pristine, boolean bulk, double bpm) {
        if (!projectActionsAllowed.getAsBoolean()) {
            return DefaultTempoOutcome.GATE_CLOSED;
        }
        boolean constantTempo = project.getTransport().getTempoMap().getTempoChangeCount() == 1;
        if (pristine && constantTempo) {
            project.getTransport().setTempo(bpm);
            return DefaultTempoOutcome.TEMPLATE;
        }
        if (bulk) {
            return DefaultTempoOutcome.BULK_NOT_WRITTEN;
        }
        if (!constantTempo) {
            return DefaultTempoOutcome.TEMPO_CHANGES;
        }
        return TempoEditController.setTempo(project, history, projectActionsAllowed, bpm)
                ? DefaultTempoOutcome.WRITTEN : DefaultTempoOutcome.UNCHANGED;
    }

    /**
     * Story 335 — the Settings dialog's edited default tempo, applied to the
     * open project by {@link #applyEditedDefaultTempo} and reported: an INFO
     * notice when the project was not written for the gate, a bulk Apply or
     * its tempo changes (studio ruling R4.4, verbatim), the status line when
     * the undoable step was written. FX thread.
     */
    private void onDefaultTempoEdited(SettingsDialog.DefaultTempoEdit edit) {
        UndoManager history = undoManager;
        boolean pristine = (projectManager == null || projectManager.getCurrentProject() == null)
                && !project.isDirty() && history.undoSize() == 0 && history.redoSize() == 0;
        double bpm = edit.bpm();
        switch (applyEditedDefaultTempo(project, history, this::projectActionsAllowed, pristine, edit.bulk(), bpm)) {
            case GATE_CLOSED, BULK_NOT_WRITTEN -> notificationBar.show(NotificationLevel.INFO,
                    "Default tempo saved for new projects. The open project's tempo was not changed.");
            case TEMPO_CHANGES -> notificationBar.show(NotificationLevel.INFO,
                    "Default tempo saved for new projects. The open project has tempo changes,"
                            + " so its tempo was not changed.");
            case WRITTEN -> {
                syncMenuStateIfPresent();
                status(String.format("Tempo set to %.1f BPM", bpm), DawIcon.METRONOME);
            }
            case TEMPLATE, UNCHANGED -> {
                // Nothing to report: a template is no edit, an equal tempo writes nothing.
            }
        }
    }

    /**
     * Story 308 / 335 — the Backups access seam over the retention
     * controller: the rows read the policy the CheckpointManager enforces,
     * Apply delivers it now and saves it off the FX thread (a failed save
     * shows a WARNING), and the open project's folder feeds the §5.8
     * disk-usage readout. {@code null} when no controller exists (a
     * controller never initialized).
     */
    private BackupSettingsAccess buildBackupSettingsAccess() {
        BackupRetentionController controller = backupRetentionController;
        if (controller == null) {
            return null;
        }
        return controller.settingsAccess(this::currentProjectDirectory,
                () -> postFx(() -> notificationBar.show(NotificationLevel.WARNING, RETENTION_NOT_SAVED)));
    }

    /** Story 335 (studio ruling R1.4) — the WARNING a failed retention save shows, verbatim. */
    static final String RETENTION_NOT_SAVED = "Checkpoint retention could not be saved; it applies until you quit.";

    /**
     * Story 335 (studio-engineer ruling on an unreadable retention file) — the
     * WARNING shown when the stored retention policy exists but cannot be
     * read, verbatim.
     */
    static final String RETENTION_NOT_READ =
            "Checkpoint retention could not be read, so no checkpoints are deleted. Apply it again in Settings ▸ Backups.";

    /**
     * Story 335 — startup's retention delivery ({@code initialize()}):
     * delivers the stored policy, or the default when none is stored; a
     * stored policy that cannot be read is never replaced by the default —
     * nothing is deleted until a policy is applied in Settings — and
     * {@code warning} receives {@link #RETENTION_NOT_READ}.
     *
     * @param controller the window's retention controller
     * @param warning    shows a WARNING notification
     */
    static void deliverStoredRetention(BackupRetentionController controller, Consumer<String> warning) {
        if (controller.deliverStored().isEmpty()) {
            warning.accept(RETENTION_NOT_READ);
        }
    }

    /** The open project's folder, or empty when no saved project is open. */
    private Optional<Path> currentProjectDirectory() {
        if (projectManager == null || projectManager.getCurrentProject() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(projectManager.getCurrentProject().projectPath());
    }

    /**
     * Story 191 / 308 / 335 — "Checkpoint Retention…" deep-links into
     * Settings ▸ Backups; Apply delivers the policy to the CheckpointManager
     * (applied to the open project's checkpoints/ after its next checkpoint)
     * and saves it to {@code ~/.daw/backup-retention.json}.
     */
    void onOpenBackupSettings() {
        status("Opening backup settings...", DawIcon.FOLDER);
        SettingsDialog dialog = createSettingsDialog();
        dialog.selectCategory("backups");
        dialog.showAndWait();
        status("Backup settings closed", DawIcon.STATUS);
    }

    // ── Story 042 — Time-Stretch / Pitch-Shift dispatch ─────────────────────

    /**
     * Surfaces {@link TimeStretchClipDialog} for the current selection and
     * delegates the actual application of the chosen settings to
     * {@link ClipEditController#onTimeStretchSelected}. The compound undo
     * step is built by the controller. Story 042.
     */
    void onTimeStretchClip() {
        var owner = rootPane != null && rootPane.getScene() != null
                ? rootPane.getScene().getWindow() : null;
        clipEditController.onTimeStretchSelected(sourceSeconds ->
                TimeStretchClipDialog.showAndWait(owner,
                        TimeStretchClipDialog.Result.defaults(), sourceSeconds));
    }

    /**
     * Surfaces {@link PitchShiftClipDialog} for the current selection and
     * delegates the actual application of the chosen settings to
     * {@link ClipEditController#onPitchShiftSelected}. Story 042.
     */
    void onPitchShiftClip() {
        var owner = rootPane != null && rootPane.getScene() != null
                ? rootPane.getScene().getWindow() : null;
        clipEditController.onPitchShiftSelected(() ->
                PitchShiftClipDialog.showAndWait(owner,
                        PitchShiftClipDialog.Result.defaults()));
    }

    // ── Story 175 — Immersive A/B Comparison ────────────────────────────────

    /**
     * Opens the {@link com.benesquivelmusic.daw.app.ui.spatial.AtmosAbView}
     * in a separate utility window. The view is constructed on demand and
     * disposed when the window is closed. Using a separate {@link Stage}
     * avoids conflicts with the main view-navigation center pane.
     */
    void onOpenImmersiveAb() {
        if (!projectActionsAllowed()) return;
        if (atmosAbStage != null) {
            atmosAbStage.toFront();
            atmosAbStage.requestFocus();
            return;
        }
        atmosAbView = new com.benesquivelmusic.daw.app.ui.spatial.AtmosAbView(
                project.getReferenceTrackManager(), this::projectActionsAllowed);
        atmosAbStage = new Stage(javafx.stage.StageStyle.UTILITY);
        atmosAbStage.setTitle("Immersive A/B — QC");
        javafx.scene.Scene scene = new javafx.scene.Scene(createFloatingProjectRoot(atmosAbView));
        ThemeManager.getDefault().applyTo(scene);
        atmosAbStage.setScene(scene);
        atmosAbStage.setMinWidth(600);
        atmosAbStage.setMinHeight(320);
        atmosAbStage.setOnHidden(_ -> {
            atmosAbView = null;
            atmosAbStage = null;
        });
        atmosAbStage.show();
        atmosAbStage.toFront();
    }

    // ── Story 186 — Offline Render Queue ────────────────────────────────

    /**
     * Lazily compose the singleton {@link RenderQueue}. The queue is
     * scoped to the application lifetime — it survives project changes
     * because batch renders are a tool, not project state. When it is
     * composed (the first time the Render Queue window opens) it loads any
     * persisted snapshots and, if one is unfinished, deletes them and says
     * so ({@link SavedRenderQueuePrompt}).
     */
    private RenderQueue ensureRenderQueue() {
        if (renderQueue != null) return renderQueue;
        // Default worker count = 1 to prevent disk contention. A future
        // Settings → Performance → "Render queue parallelism" knob can
        // re-create the queue at a different worker count.
        renderQueue = new RenderQueue(
                new com.benesquivelmusic.daw.app.ui.export.DefaultRenderJobRunner(), 1);
        // Per-job completion notification through NotificationBar
        // (the project's notification surface). Failures must never
        // break the queue, so we route every outcome through Platform.
        renderQueue.setCompletionNotifier(outcome -> {
            String msg = switch (outcome.phase()) {
                case COMPLETED -> "Render completed: " + outcome.job().displayName();
                case FAILED    -> {
                    String detail = "";
                    if (outcome.error() != null) {
                        String emsg = outcome.error().getMessage();
                        detail = " (" + (emsg != null && !emsg.isBlank()
                                ? emsg : outcome.error().getClass().getSimpleName()) + ")";
                    }
                    yield "Render failed: " + outcome.job().displayName() + detail;
                }
                case CANCELLED -> "Render cancelled: " + outcome.job().displayName();
                default        -> "Render: " + outcome.job().displayName();
            };
            NotificationLevel level = switch (outcome.phase()) {
                case COMPLETED -> NotificationLevel.SUCCESS;
                case FAILED    -> NotificationLevel.ERROR;
                case CANCELLED -> NotificationLevel.WARNING;
                default        -> NotificationLevel.INFO;
            };
            postFx(() -> {
                if (notificationBar != null) {
                    notificationBar.show(level, msg);
                }
                // Optional OS-level audio cue. Runs off-thread because
                // AWT Toolkit initialization can be heavy on first call.
                Thread.ofVirtual().name("render-queue-beep").start(() -> {
                    try {
                        java.awt.Toolkit.getDefaultToolkit().beep();
                    } catch (RuntimeException ignored) {
                        // Best-effort — headless or audio-disabled environments.
                    }
                });
            });
        });
        // A prior session left an unfinished job: the render configs are
        // not persisted, so it cannot be resumed, and keeping the list would
        // not keep it either — the next normal exit persists the in-memory
        // queue over it (ruling R14).
        try {
            var snapshots = renderQueue.loadPersisted();
            boolean hasUnfinished = snapshots.stream()
                    .anyMatch(s -> !s.phase().isTerminal()
                            || s.phase() == com.benesquivelmusic.daw.sdk.export.JobProgress.Phase.FAILED);
            if (hasUnfinished) {
                clearSavedRenderJobsAndSaySo(snapshots.size());
            }
        } catch (java.io.IOException e) {
            LOG.log(Level.WARNING, "Failed to load persisted render queue", e);
        }
        return renderQueue;
    }

    private void clearSavedRenderJobsAndSaySo(int jobCount) {
        // The notice is shown even when the delete fails: the next normal exit overwrites the file anyway.
        try {
            renderQueue.clearPersisted();
        } catch (java.io.IOException e) {
            LOG.log(Level.WARNING, "Failed to clear persisted render queue", e);
        }
        javafx.scene.control.Alert notice = SavedRenderQueuePrompt.build(jobCount);
        if (rootPane.getScene() != null && rootPane.getScene().getWindow() != null) {
            notice.initOwner(rootPane.getScene().getWindow());
        }
        ThemeManager.getDefault().applyTo(notice.getDialogPane());
        notice.showAndWait();
    }

    /**
     * Open (or focus) the {@link com.benesquivelmusic.daw.app.ui.export.RenderQueueView}
     * in a UTILITY-style floating window. The view subscribes to the
     * singleton {@link RenderQueue}'s progress publisher so per-job
     * progress bars update live.
     */
    void onOpenRenderQueue() {
        if (renderQueueStage != null) {
            renderQueueStage.toFront();
            renderQueueStage.requestFocus();
            return;
        }
        RenderQueue queue = ensureRenderQueue();
        renderQueueView = new com.benesquivelmusic.daw.app.ui.export.RenderQueueView(queue);
        renderQueueStage = new Stage(javafx.stage.StageStyle.UTILITY);
        renderQueueStage.setTitle("Render Queue");
        if (rootPane.getScene() != null && rootPane.getScene().getWindow() != null) {
            renderQueueStage.initOwner(rootPane.getScene().getWindow());
        }
        javafx.scene.Scene scene = new javafx.scene.Scene(renderQueueView);
        ThemeManager.getDefault().applyTo(scene);
        renderQueueStage.setScene(scene);
        renderQueueStage.setMinWidth(560);
        renderQueueStage.setMinHeight(320);
        renderQueueStage.setOnHidden(_ -> {
            if (renderQueueView != null) renderQueueView.dispose();
            renderQueueView = null;
            renderQueueStage = null;
        });
        renderQueueStage.show();
        renderQueueStage.toFront();
    }

    /**
     * Closes the queue view window, so the user cannot interact with a
     * shutting-down queue. Run by the window's disposal
     * ({@link #disposeWindowLifetime()}), whose hand-off then persists the
     * queue — so its state survives an app restart — and shuts its workers
     * down, off the FX thread (story 333: the shutdown waits up to 5 s for
     * them). FX thread.
     */
    private void closeRenderQueueWindow() {
        if (renderQueueStage != null) {
            renderQueueStage.close();
        }
    }

    /**
     * Toggles A/B monitoring between the DAW's render and the reference
     * playback. Delegates to the {@link com.benesquivelmusic.daw.app.ui.spatial.AtmosAbView}
     * when it exists, otherwise directly toggles via the
     * {@link com.benesquivelmusic.daw.core.reference.ReferenceTrackManager}.
     */
    void onImmersiveAbToggle() {
        if (!projectActionsAllowed()) return;
        if (atmosAbView != null) {
            atmosAbView.toggleAb();
        } else {
            project.getReferenceTrackManager().toggleAB();
        }
    }

    /**
     * Installs the click handler on the transport-bar I/O latency
     * indicator (story 217). A primary-button click opens an
     * {@link IoLatencyDetailsPopup} surfacing the three driver-reported
     * components and an embedded "Calibrate&hellip;" button that opens
     * a {@link LatencyCalibrationDialog} on the same input device list.
     *
     * <p>The label retains its existing tooltip and styling — only its
     * cursor and on-click behaviour are augmented.</p>
     */
    private void installIoLatencyClickHandler() {
        if (ioRoutingLabel == null) {
            return;
        }
        ioRoutingLabel.setCursor(javafx.scene.Cursor.HAND);
        ioRoutingLabel.setOnMouseClicked(event -> {
            if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                openIoLatencyDetailsPopup();
            }
        });
    }

    /**
     * Composes and shows the I/O latency details popup. Reads the
     * driver-reported latency and any active per-device override from
     * the {@link AudioEngineController}, and wires the embedded
     * "Calibrate&hellip;" button to {@link #openLatencyCalibrationDialog()}.
     */
    void openIoLatencyDetailsPopup() {
        com.benesquivelmusic.daw.sdk.audio.RoundTripLatency driver =
                audioEngineController != null
                        ? audioEngineController.driverReportedLatency()
                        : com.benesquivelmusic.daw.sdk.audio.RoundTripLatency.UNKNOWN;
        Integer override = audioEngineController != null
                ? audioEngineController.latencyOverrideFrames().orElse(null)
                : null;
        double sampleRate = project.getFormat().sampleRate();
        IoLatencyDetailsPopup popup = new IoLatencyDetailsPopup(
                driver, override, sampleRate, this::openLatencyCalibrationDialog);
        popup.showAndWait();
    }

    /**
     * Composes and shows the latency calibration dialog. Hooks the
     * dialog's {@link LatencyCalibrationDialog.CalibrationRunner} to
     * the live audio engine and persists any accepted override via
     * {@link AudioEngineController#setLatencyOverrideFrames(java.util.Optional)}.
     *
     * <p>The default runner used by production wiring plays a
     * single-sample impulse via {@link com.benesquivelmusic.daw.sdk.audio.LatencyCalibration#generateImpulse(int)}
     * and captures it back through the active audio engine. When no
     * audio backend is bound (test stubs) the runner reports an
     * inconclusive result rather than throwing.</p>
     */
    void openLatencyCalibrationDialog() {
        if (audioEngineController == null) {
            return;
        }
        java.util.List<com.benesquivelmusic.daw.sdk.audio.AudioChannelInfo> inputs =
                listInputChannelsForCalibration();
        double sampleRate = project.getFormat().sampleRate();
        com.benesquivelmusic.daw.sdk.audio.RoundTripLatency driver =
                audioEngineController.driverReportedLatency();
        LatencyCalibrationDialog.CalibrationRunner runner = input -> {
            // Production stub: return an inconclusive result (no impulse
            // detected) until the end-to-end audio loopback capture is
            // wired in a follow-up story. This keeps the dialog functional
            // and surfaces a graceful "no impulse detected" result panel.
            return new com.benesquivelmusic.daw.sdk.audio.LatencyCalibration.CalibrationResult(
                    0, driver.totalFrames(), false);
        };
        LatencyCalibrationDialog dialog = new LatencyCalibrationDialog(inputs, sampleRate, runner);
        java.util.Optional<LatencyCalibrationDialog.Result> result = dialog.showAndWait();
        if (result.isPresent()) {
            switch (result.get()) {
                case LatencyCalibrationDialog.Result.AcceptOverride accept ->
                        audioEngineController.setLatencyOverrideFrames(
                                java.util.Optional.of(accept.frames()));
                case LatencyCalibrationDialog.Result.ClearOverride _ ->
                        audioEngineController.setLatencyOverrideFrames(
                                java.util.Optional.empty());
                case LatencyCalibrationDialog.Result.Cancelled _ -> { /* no-op */ }
            }
        }
    }

    /**
     * Returns the input channels the calibration dialog offers in its
     * source combo. Queries the engine's backend for the input channels of
     * the currently WATCHED device (story 215 / 223). Falls back to a single
     * synthetic "Loopback / measurement input" entry when no real
     * channel info is available, so the dialog is always usable.
     */
    private java.util.List<com.benesquivelmusic.daw.sdk.audio.AudioChannelInfo>
            listInputChannelsForCalibration() {
        // Try to query the real backend's input channels for the watched
        // device — calibration runs with the transport stopped, so there is
        // deliberately no open stream to read an "active" device from.
        if (audioEngineController != null) {
            com.benesquivelmusic.daw.core.audio.AudioEngine engine = audioEngine;
            com.benesquivelmusic.daw.sdk.audio.AudioBackend backend = engine.getBackend();
            if (backend != null) {
                com.benesquivelmusic.daw.sdk.audio.DeviceId device =
                        audioEngineController.getWatchedDevice().orElse(null);
                if (device != null) {
                    java.util.List<com.benesquivelmusic.daw.sdk.audio.AudioChannelInfo> channels =
                            backend.inputChannels(device);
                    if (!channels.isEmpty()) {
                        return channels;
                    }
                }
            }
        }
        // Fallback: synthetic pseudo-channel so the dialog is usable.
        return java.util.List.of(new com.benesquivelmusic.daw.sdk.audio.AudioChannelInfo(
                0, "Loopback / measurement input"));
    }

    void onHome() {
        viewNavigationController.switchView(DawView.ARRANGEMENT);
        selectionModel.clearSelection();
        viewNavigationController.onZoomToFit();
    }

    void onSearch() {
        if (!browserPanelController.isPanelVisible()) { browserPanelController.toggleBrowserPanel(); }
        browserPanelController.getBrowserPanel().getSearchField().requestFocus();
        status("Search \u2014 browser panel opened", DawIcon.SEARCH);
    }

    void onHelp() {
        status("Opening help...", DawIcon.INFO);
        new HelpDialog().showAndWait();
        status("Help closed", DawIcon.STATUS);
    }

    /**
     * Story 336 — Help ▸ Open Log Folder (Failure Surfacing book §2.8): opens
     * the folder the log file is written into, the one every
     * failure toast's action opens, off the FX thread.
     */
    void onOpenLogFolder() {
        if (failureFunnel != null) {
            failureFunnel.openLogFolder();
        }
    }

    /**
     * Installs contextual help on {@code scene} the first time the play
     * button enters the scene graph: lazy-initialises the {@link HelpOverlay}
     * + {@link QuickHelpBar}, registers the F1 / Shift+F1 key handler, and
     * tags transport / arrangement / mixer controls with help topics.
     *
     * <p>This is a single, idempotent entry-point — calling it twice (e.g.
     * if the rootPane briefly leaves and re-enters its scene) is safe.</p>
     */
    private void installContextualHelp(javafx.scene.Scene scene) {
        if (helpOverlay == null) {
            helpOverlay = new HelpOverlay(helpRegistry);
            quickHelpBar = new QuickHelpBar(helpRegistry);
            helpKeyHandler = new HelpKeyHandler(helpRegistry, helpOverlay, quickHelpBar);

            // Mount the Quick Help bar into the bottom VBox so it is visible.
            Node bottom = rootPane.getBottom();
            if (bottom instanceof VBox bottomBox) {
                bottomBox.getChildren().addFirst(quickHelpBar);
            }
        }
        helpKeyHandler.installOn(scene);
        quickHelpBar.attachTo(scene);

        // Tag the most prominent controls so F1 lands on a useful topic.
        tagHelpTopic(playButton, "transport");
        tagHelpTopic(stopButton, "transport");
        tagHelpTopic(recordButton, "transport");
        tagHelpTopic(loopButton, "transport");
        tagHelpTopic(loopRecordButton, "transport");
        tagHelpTopic(metronomeButton, "transport");
        tagHelpTopic(skipBackButton, "transport");
        tagHelpTopic(skipForwardButton, "transport");
        tagHelpTopic(snapButton, "arrangement");
        tagHelpTopic(addAudioTrackButton, "arrangement");
        tagHelpTopic(addMidiTrackButton, "arrangement");

        // Register control IDs in the registry so other code can resolve
        // controls by ID (e.g. the command palette → "Help on…" entries).
        registerHelpControl(playButton, "transport");
        registerHelpControl(stopButton, "transport");
        registerHelpControl(recordButton, "transport");
        registerHelpControl(loopButton, "transport");
        registerHelpControl(loopRecordButton, "transport");
        registerHelpControl(metronomeButton, "transport");
        registerHelpControl(skipBackButton, "transport");
        registerHelpControl(skipForwardButton, "transport");
        registerHelpControl(snapButton, "arrangement");
        registerHelpControl(addAudioTrackButton, "arrangement");
        registerHelpControl(addMidiTrackButton, "arrangement");

        // Anchor overlay and start the onboarding tour once the window is
        // available.  Use a scene property key to prevent duplicate listeners
        // if installContextualHelp is called again for the same scene.
        String listenerKey = HELP_WINDOW_LISTENER_KEY;
        if (scene.getProperties().containsKey(listenerKey)) {
            return;
        }
        scene.getProperties().put(listenerKey, Boolean.TRUE);

        Runnable onWindowReady = () -> {
            Window window = scene.getWindow();
            helpOverlay.anchorTo(window);

            // First-launch onboarding tour — highlights the main controls
            // and opens the help topic for each in sequence.
            var onboardingState = OnboardingState.defaultLocation();
            if (onboardingState.shouldRunTour()) {
                var tour = new OnboardingTour(helpOverlay, onboardingState)
                        .addStep("transport", playButton)
                        .addStep("arrangement", snapButton)
                        .addStep("mixer", null)
                        .addStep("browser", null);
                tour.start(false);
            }
        };

        if (scene.getWindow() != null) {
            onWindowReady.run();
        } else {
            scene.windowProperty().addListener((_, _, w) -> {
                if (w != null) { onWindowReady.run(); }
            });
        }
    }

    private void registerHelpControl(Node node, String slug) {
        if (node != null && node.getId() != null) {
            helpRegistry.registerControl(node.getId(), slug);
        }
    }

    private void tagHelpTopic(Node node, String slug) {
        if (node != null) {
            HelpControls.setHelpTopic(node, slug);
        }
    }

    public DawView getActiveView() { return viewNavigationController.getActiveView(); }
    public EditTool getActiveEditTool() { return viewNavigationController.getActiveEditTool(); }
    public boolean isSnapEnabled() { return viewNavigationController.isSnapEnabled(); }
    public GridResolution getGridResolution() { return viewNavigationController.getGridResolution(); }
    public ZoomLevel getZoomLevel(DawView view) { return viewNavigationController.getZoomLevel(view); }
    public ClipboardManager getClipboardManager() { return clipboardManager; }
    public SelectionModel getSelectionModel() { return selectionModel; }


    /**
     * Story 293 — repaints the project-identity status cells. Renamed from the
     * deleted {@code updateProjectInfo()}; driven reactively by a
     * {@link ProjectVM#nameProperty()} subscriber (§4.3) and by the engine-reconfig
     * callback. The audio format (kHz/bit/ch) and lock badge are not ProjectVM facts
     * (no producer; adding one is a Non-Goal), so they are read live here.
     */
    private void applyProjectInfoLabels() {
        AudioFormat fmt = project.getFormat();
        // Story 274 \u2014 projectInfoLabel is the FIRST status-bar cell, so it
        // carries NO leading "\u00b7 " dot (JavaFX CSS has no :first-child, \u00a76).
        // Later non-first cells carry it: monitoring chrome words come from
        // the bundle (Skill \u00a714) already dot-prefixed; the kHz I/O figure is
        // a dynamic numeric value (\u00a75.11) so it stays a code-formatted
        // string with its own dot.
        projectInfoLabel.setText(String.format(Locale.ROOT, "%s  \u00b7  %.0f kHz / %d-bit / %dch",
                project.getName(), fmt.sampleRate() / 1000.0, fmt.bitDepth(), fmt.channels()));
        monitoringLabel.setText(switch (fmt.channels()) {
            case 1 -> MESSAGES.getString("statusbar.monitoring.mono");
            case 2 -> MESSAGES.getString("statusbar.monitoring.stereo");
            default -> new MessageFormat(
                    MESSAGES.getString("statusbar.monitoring.surround"), Locale.ROOT)
                    .format(new Object[]{fmt.channels()});
        });
        ioRoutingLabel.setText(String.format(Locale.ROOT,
                StatusCellLabel.CELL_SEPARATOR + "%.0f kHz I/O", fmt.sampleRate() / 1000.0));
        repaintLockIndicator();
    }

    /**
     * Story 274 \u2014 fills the static placeholder status-bar cells
     * (CPU / MEM / DSK) from {@link #MESSAGES}. These are
     * design-time placeholders only; the bundle value is the runtime
     * authoritative text (Skill \u00a714). Each carries its own leading "\u00b7 "
     * dot in the bundle string because every cell after projectInfoLabel
     * is dot-prefixed (the dot is part of the text \u2014 \u00a76).
     *
     * <p><b>TODO story-274 follow-on:</b> CPU / MEM / DSK have no live
     * telemetry source today (PerformanceMonitor tracks only audio-DSP
     * load; there is no system mem/disk probe and one is explicitly out
     * of scope per the story Non-Goals). Wiring them to a real source is
     * a tracked follow-on.
     */
    private void initializeStatusBarPlaceholders() {
        cpuLabel.setText(MESSAGES.getString("statusbar.cpu"));
        memLabel.setText(MESSAGES.getString("statusbar.mem"));
        dskLabel.setText(MESSAGES.getString("statusbar.dsk"));
    }

    /**
     * Story 187 — inserts the {@link LockStatusIndicator} into the status
     * bar HBox immediately after {@link #projectInfoLabel} (the project-name
     * label) and starts a 5 s refresh timeline so the badge stays in sync
     * with {@link com.benesquivelmusic.daw.core.persistence.ProjectLockManager}.
     */
    private void mountLockStatusIndicator() {
        if (lockStatusIndicator != null || projectInfoLabel == null) {
            return;
        }
        Node parent = projectInfoLabel.getParent();
        if (!(parent instanceof HBox bar)) {
            return;
        }
        lockStatusIndicator = new LockStatusIndicator(dispatcher());
        int idx = bar.getChildren().indexOf(projectInfoLabel);
        bar.getChildren().add(idx + 1, lockStatusIndicator);
        repaintLockIndicator();

        // Periodic refresh — ProjectLockManager has no Flow.Publisher today,
        // so a low-frequency 5 s poll is the cheapest way to surface a
        // stolen lock or a take-over without changing the core API.
        lockIndicatorTimeline = new Timeline(
                new KeyFrame(Duration.seconds(5), _ -> {
                    repaintLockIndicator();
                    // Story 295 — piggyback the strip's time-varying facts
                    // (session elapsed, lock freshness) on the same 5 s poll.
                    refreshStripDynamicState();
                }));
        lockIndicatorTimeline.setCycleCount(Timeline.INDEFINITE);
        lockIndicatorTimeline.play();
    }

    /**
     * Story 293 — repaints the lock badge (renamed from the deleted
     * {@code refreshLockStatusIndicator()}). Kept poll-based: {@code ProjectLockManager}
     * has no push API and lock state is not a ProjectVM fact, so a pure binding is not
     * possible; the 5 s timeline + project-info refresh drive it.
     */
    private void repaintLockIndicator() {
        if (lockStatusIndicator == null || projectManager == null) {
            return;
        }
        lockStatusIndicator.refresh(projectManager.getLockManager());
    }

    /**
     * Story 293 — the central arrangement repaint (renamed from the deleted
     * {@code refreshArrangementCanvas()}). Track add/remove now reaches it reactively
     * through a {@link ProjectVM#getTracks()} subscriber (§4.3); the remaining callers
     * (clip edits, undo, selection) still invoke it directly until a full
     * canvas-subscribes-to-ClipEvent pass (follow-on).
     *
     * <p>The canvas is driven from the FX-owned {@link ProjectVM#getTracks()} list,
     * <em>not</em> the live {@link DawProject#getTracks()} view. {@code ProjectVM}
     * snapshots the project's tracks onto the FX thread (story 292), whereas
     * {@link ArrangementCanvas#setTracks} stores the reference and re-iterates it on
     * every {@code redraw()}. Handing it the live core view would let a background
     * loader thread mutate the list mid-redraw — a {@code ConcurrentModificationException}
     * during File→Open / snapshot-restore. {@code projectVM} is built before the
     * canvas exists (see {@code rebuildViewModels()} vs {@code createArrangementCanvas()}),
     * so the added null-guard only short-circuits the pre-init window.</p>
     */
    private void repaintArrangementCanvas() {
        // Every way audio reaches a track passes here; the sweep is cheap and returns at once.
        if (audioEngine != null) audioEngine.preparePlaybackConversions();
        if (editorWaveformFeed != null) editorWaveformFeed.refresh();
        if (arrangementCanvas == null || projectVM == null) return;
        arrangementCanvas.setTracks(projectVM.getTracks());
        arrangementMinimap.setTracks(projectVM.getTracks());
        applyLoopAndRulerGrid();
        paintCanvasSelection();
    }

    private void bindArrangementViewport() {
        if (arrangementCanvas == null) return;
        ArrangementNavigator navigator = viewNavigationController.arrangementNavigator();
        // Seed the playhead before restoring the saved pan. An idle transport's
        // first pulse must not move a freshly reopened view back to beat zero.
        double beat = project.getTransport().getPositionInBeats();
        arrangementCanvas.setPlayheadBeat(beat);
        navigator.restoreState(project.getViewportState(), beat);
        DawProject currentProject = project;
        Runnable remember = () -> currentProject.setViewportState(navigator.captureState());
        navigator.addChangeListener(remember);
        navigator.setOnUserNavigation(() -> {
            // Redundant at run time: the navigator read the gate before the gesture ran.
            // ProjectActionGateScanTest requires the read in the lambda that holds the dirty mark
            // (INTERACTION_COMPLETENESS §2.8).
            if (!projectActionsAllowed()) {
                return;
            }
            if (!projectManager.isReadOnly()) currentProject.markDirty();
        });
        vmDisposers.add(() -> {
            navigator.removeChangeListener(remember);
            navigator.setOnUserNavigation(null);
        });
    }

    /**
     * Seeks the transport to {@code beat} (snapped when snap is on) and stops
     * there — no imperative playhead paint (story 315 review).
     *
     * <p>The overlays are painted by {@link #tickArrangementOverlays()} from
     * {@link TransportVM#getPlayhead()}, the story's single source of truth for
     * the playhead. Painting the requested beat here as well made the two
     * writers fight: while the RT clock owns the transport the seek is queued
     * and lands only at the next block boundary, so the very next frame's tick
     * repainted the still-old VM playhead. At a small buffer the seek lands
     * first and nothing shows; at a large one (2048 frames &asymp; 46 ms) the
     * playhead visibly snaps back for a frame or two before jumping forward.
     * Letting the tick own the paint means the playhead moves exactly when the
     * position it reflects actually moves.</p>
     *
     * <p>{@code TimelineRuler}'s own click handler still paints itself locally
     * on the gesture — that is the ruler's business, not this seam's.</p>
     */
    private void seekToPosition(double beat) {
        // Story 328 review: no seek while a take counts in — the ruler's
        // click and the clip gestures all land here.
        if (transportController != null && transportController.refuseSeekWhileCountingIn()) {
            return;
        }
        double position = Math.max(0.0, beat);
        boolean snap = viewNavigationController != null ? viewNavigationController.isSnapEnabled() : snapEnabled;
        if (snap) {
            GridResolution res = viewNavigationController != null ? viewNavigationController.getGridResolution() : gridResolution;
            position = SnapQuantizer.quantize(position, res, project.getTransport().getTimeSignatureNumerator());
        }
        project.getTransport().setPositionInBeats(position);
    }

    /**
     * Story 293 — the per-frame arrangement-overlay tick (renamed from the deleted
     * {@code updatePlayheadFromTransport()}). The playhead position is read from the
     * single source of truth ({@link TransportVM#getPlayhead()}, fed once per frame by
     * the §4.5 dispatcher drain). The loop overlay and ruler grid are refreshed
     * alongside it because the ruler's snap/grid display has no discrete change trigger
     * today (it was repainted every frame); making that event-driven is a follow-on.
     */
    private void tickArrangementOverlays() {
        double beat = transportVM != null
                ? transportVM.getPlayhead()
                : project.getTransport().getPositionInBeats();
        if (timelineRuler != null) timelineRuler.setPlayheadPositionBeats(beat);
        if (arrangementCanvas != null) {
            TransportState state = project.getTransport().getState();
            arrangementCanvas.setTransportPlayhead(beat, state == TransportState.PLAYING || state == TransportState.RECORDING);
        }
        applyLoopAndRulerGrid();
    }

    /**
     * Story 293 — paints the canvas loop overlay and the ruler snap/grid (renamed from
     * the deleted {@code syncLoopRegionToCanvas()}). Called on the per-frame tick, on a
     * canvas rebuild, and on a loop toggle.
     *
     * <p>The loop trio is read as ONE {@link Transport#getLoopWindow()} snapshot
     * (story 315 review): three separate getters could observe halves of two
     * different windows if a control write landed between them, painting an
     * overlay that never existed.</p>
     */
    private void applyLoopAndRulerGrid() {
        Transport transport = project.getTransport();
        if (arrangementCanvas != null) {
            Transport.LoopWindow loop = transport.getLoopWindow();
            arrangementCanvas.setLoopRegion(loop.enabled(), loop.startInBeats(), loop.endInBeats());
        }
        if (timelineRuler != null) {
            boolean snap = viewNavigationController != null ? viewNavigationController.isSnapEnabled() : snapEnabled;
            GridResolution res = viewNavigationController != null ? viewNavigationController.getGridResolution() : gridResolution;
            timelineRuler.setSnapEnabled(snap);
            timelineRuler.setGridResolution(res);
            timelineRuler.redraw();
        }
    }

    /**
     * Story 293 — paints the canvas time-range selection (renamed from the deleted
     * {@code syncSelectionToCanvas()}). The range lives on {@code SelectionModel};
     * {@code SelectionVM} carries only the track/clip/device selection, so there is no
     * VM fact to bind — it stays an imperative paint invoked from the selection paths.
     */
    private void paintCanvasSelection() {
        if (arrangementCanvas != null) {
            arrangementCanvas.setSelectionRange(selectionModel.hasSelection(), selectionModel.getStartBeat(), selectionModel.getEndBeat());
        }
    }

    private void applyLiveSettings(SettingsModel model, String previousPluginPaths) {
        LiveSettingsApplier.apply(model, previousPluginPaths, ThemeManager.getDefault(),
                projectManager, project, pluginRegistry);
    }
}
