package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.plugin.BuiltInDawPlugin;
import com.benesquivelmusic.daw.core.plugin.ExternalPluginEntry;
import javafx.scene.control.MenuBar;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * Builds and manages a traditional DAW menu bar with File, Edit, Tracks,
 * Plugins, Window, and Help menus.
 *
 * <p>Decomposed into three focused collaborators (issue: "Decompose
 * Remaining God-Class Controllers into Focused Services"):</p>
 * <ul>
 *   <li>{@link MenuConstructionService} — builds the menu hierarchy
 *       (geometry, ordering, icons, accelerators).</li>
 *   <li>{@link MenuEnablementPolicy} — pure-logic mapping from project
 *       state to menu item enable/disable flags.</li>
 *   <li>{@link MenuActions} callback — owns action dispatch (menu / click /
 *       key are one intent, CONTROL_SYNCHRONIZATION_DESIGN_BOOK §2.8).</li>
 * </ul>
 *
 * <p>Story 293 — the former {@code Host} interface mixed action dispatch with
 * six cascade-feeding state-query methods. Per
 * CONTROL_SYNCHRONIZATION_DESIGN_BOOK §9 ("Callback-up Host interfaces for
 * cross-surface updates → use publish/subscribe") the state-query half is
 * retired: {@link #syncMenuState()} now reads enablement from live
 * {@link BooleanSupplier}s the controller is constructed with, and the residual
 * action interface is renamed {@link MenuActions} (it is legitimate intent
 * routing, not a cascade Host).</p>
 *
 * <p>This controller is now a thin facade that wires those collaborators
 * together. Dark-theme styling is achieved via the
 * {@code .daw-menu-bar} CSS class and its children.</p>
 */
public final class DawMenuBarController {

    private static final Logger LOG = Logger.getLogger(DawMenuBarController.class.getName());

    /** Icon size for menu-item graphics. */
    static final double MENU_ICON_SIZE = 14;

    /**
     * Callback interface for menu actions — one method per user intent. A
     * transport/edit/view action triggered from a menu, a toolbar click, or a
     * keyboard shortcut all converge on the same method
     * (CONTROL_SYNCHRONIZATION_DESIGN_BOOK §2.8). Story 293 renamed this from
     * {@code Host} and removed the cascade-feeding state-query methods (those
     * are now constructor {@link BooleanSupplier}s read by
     * {@link #syncMenuState()}).
     */
    interface MenuActions {
        // File actions
        void onNewProject();
        void onOpenProject();
        void onSaveProject();
        /**
         * Story 333 — File ▸ Save As… (ruling R5): the open project copied
         * into a new folder, which becomes the open project. Abstract, so no
         * host drops it silently.
         */
        void onSaveProjectAs();
        void onRecentProjects();
        void onImportSession();
        void onExportSession();
        /**
         * Story 186 — Offline Render Queue. Opens the {@code RenderQueueView}
         * which displays every queued / running / completed render job and
         * surfaces per-job pause / resume / cancel controls. Default no-op
         * for tests.
         */
        default void onOpenRenderQueue() { }
        void onImportAudioFile();
        // Story 190 — Snapshot History Browser
        /** Open the snapshot history browser dialog. Default no-op for tests. */
        default void onOpenSnapshots() { }
        /** Capture a durable user-named copy of the current project file. Default no-op for tests. */
        default void onCreateNamedSnapshot() { }
        /** Capture an explicit user checkpoint of the current project. Default no-op for tests. */
        default void onCreateCheckpoint() { }

        // Story 189 — Project Archive (ZIP With Assets)
        /**
         * Bundle the current project plus every referenced asset into a
         * portable {@code .dawz} archive at a user-chosen location.
         * Default no-op for tests.
         */
        default void onArchiveProject() { }
        /**
         * Restore a {@code .dawz} archive into a user-chosen directory and
         * load the restored project. Default no-op for tests.
         */
        default void onRestoreFromArchive() { }
        /**
         * Story 329 — present the open project's missing-assets report
         * again, to relink or skip what the open could not load. Default
         * no-op for tests.
         */
        default void onRelinkMissingAssets() { }
        /**
         * Story 333 — File ▸ Close Project (ruling R10): the open project
         * closes through the exit protocol and a fresh Untitled project
         * takes its place. Abstract, so no host drops it silently.
         */
        void onCloseProject();
        /**
         * Story 333 — File ▸ Exit: the application closes through the exit
         * protocol, as the window's close box does. Abstract, so no host
         * drops it silently.
         */
        void onExit();

        // Edit actions
        void onUndo();
        void onRedo();
        void onCopy();
        void onCut();
        void onPaste();
        void onDuplicate();
        void onDeleteSelection();
        void onToggleSnap();

        // Plugin actions
        void onManagePlugins();
        void onOpenSettings();
        void onOpenAudioSettings();
        /**
         * Story 191 / 308 — Auto-Backup Rotation. Deep-links into the
         * Settings surface focused on the Backups category (retention
         * policy + disk usage); applying still persists and prunes
         * immediately. Default no-op for tests.
         */
        default void onOpenBackupSettings() { }
        void onActivateBuiltInPlugin(Class<? extends BuiltInDawPlugin> pluginClass);

        /**
         * Story 301 §8.2.1 — one entry in the Plugins ▸ External submenu: a
         * loaded third-party plugin the user can activate into the
         * contract-driven editor frame.
         *
         * @param entry       the registry entry identifying the plugin
         * @param displayName the label shown in the menu (the descriptor
         *                    name, or a defensive fallback when the
         *                    descriptor read throws)
         */
        record ExternalPluginMenuItem(ExternalPluginEntry entry, String displayName) {
        }

        /**
         * Story 301 §8.2.1 — the loaded external plugins to list in the
         * Plugins ▸ External submenu, re-read every time the Plugins menu is
         * shown so the list tracks the registry. Default empty for tests /
         * hosts without a plugin registry.
         *
         * @return the current external-plugin menu entries, never {@code null}
         */
        default List<ExternalPluginMenuItem> externalPluginMenuItems() {
            return List.of();
        }

        /**
         * Story 301 §8.2.1 — activate a loaded external plugin and open its
         * contract-driven editor. Default no-op for tests.
         *
         * @param entry the registry entry the user picked
         */
        default void onActivateExternalPlugin(ExternalPluginEntry entry) {
        }

        // Window actions
        void onSwitchView(DawView view);
        void onZoomIn();
        void onZoomOut();
        void onZoomToFit();
        void onToggleBrowser();
        void onToggleHistory();
        void onToggleNotificationHistory();
        void onToggleVisualizations();
        /**
         * Toggles the right-hand Session Manager dock (Project Manager Design
         * Book §4.3). Default no-op so non-window hosts need not implement it.
         */
        default void onToggleSessionManager() { }

        // Track actions (Issue 568 — lane folding)
        void onToggleFoldFocusedTrack();
        void onToggleFoldSelectedTracks();
        void onFoldAllAutomation();
        // Story 100 — track templates and channel-strip presets
        void onAddTrackFromTemplate();
        void onManageTemplates();
        // Story 035 — Track Freeze and Unfreeze for CPU Management
        void onFreezeFocusedTrack();
        void onUnfreezeFocusedTrack();
        void onFreezeSelectedTracks();
        void onUnfreezeSelectedTracks();

        // Clip actions (Story 042 — Time-Stretching and Pitch-Shifting)
        void onTimeStretchClip();
        void onPitchShiftClip();

        // QC actions (Story 175 — Immersive A/B Comparison)
        default void onOpenImmersiveAb() { }

        // Help actions
        void onHelp();
        /**
         * Story 336 — Help ▸ Open Log Folder: opens the folder the log file is
         * written into (Failure Surfacing book §2.8). Default no-op for tests.
         */
        default void onOpenLogFolder() { }
    }

    private final MenuConstructionService constructionService;
    private final MenuBar menuBar;

    /**
     * Story 293 — the cascade-feeding state queries that the former {@code Host}
     * exposed are now live {@link BooleanSupplier}s. {@link #syncMenuState()}
     * reads them straight from the authoritative sources (undo manager,
     * clipboard, selection model, project dirty flag, project track list) so the
     * menu enablement is derived, never poked across surfaces.
     */
    private final BooleanSupplier projectDirty;
    private final BooleanSupplier canUndo;
    private final BooleanSupplier canRedo;
    private final BooleanSupplier hasClipboardContent;
    private final BooleanSupplier hasSelection;
    private final BooleanSupplier hasTracks;
    private final BooleanSupplier hasUnresolvedAssets;
    private final BooleanSupplier closeProjectAvailable;

    private MenuConstructionService.SyncableItems syncableItems;

    /**
     * Creates a new menu bar controller.
     *
     * @param actions             the menu action dispatch callback
     * @param keyBindingManager   the key binding manager for shortcut display
     * @param projectDirty        live "project has unsaved changes" query
     * @param canUndo             live "undo available" query
     * @param canRedo             live "redo available" query
     * @param hasClipboardContent live "clipboard has content" query
     * @param hasSelection        live "a clip selection exists" query
     * @param hasTracks           live "project has at least one track" query
     * @param hasUnresolvedAssets live "the open's missing-assets report has
     *                            rows" query (story 329 — enables
     *                            "Relink Missing Assets…")
     * @param closeProjectAvailable live "Close Project has something to
     *                            close" query (story 333, ruling R10: a
     *                            project folder is open or the in-memory
     *                            project has unsaved changes) — the same
     *                            predicate the Command Palette's entry reads
     */
    public DawMenuBarController(MenuActions actions,
                                KeyBindingManager keyBindingManager,
                                BooleanSupplier projectDirty,
                                BooleanSupplier canUndo,
                                BooleanSupplier canRedo,
                                BooleanSupplier hasClipboardContent,
                                BooleanSupplier hasSelection,
                                BooleanSupplier hasTracks,
                                BooleanSupplier hasUnresolvedAssets,
                                BooleanSupplier closeProjectAvailable) {
        Objects.requireNonNull(actions, "actions must not be null");
        this.constructionService = new MenuConstructionService(actions,
                Objects.requireNonNull(keyBindingManager, "keyBindingManager must not be null"));
        this.projectDirty = Objects.requireNonNull(projectDirty, "projectDirty must not be null");
        this.canUndo = Objects.requireNonNull(canUndo, "canUndo must not be null");
        this.canRedo = Objects.requireNonNull(canRedo, "canRedo must not be null");
        this.hasClipboardContent = Objects.requireNonNull(
                hasClipboardContent, "hasClipboardContent must not be null");
        this.hasSelection = Objects.requireNonNull(hasSelection, "hasSelection must not be null");
        this.hasTracks = Objects.requireNonNull(hasTracks, "hasTracks must not be null");
        this.hasUnresolvedAssets = Objects.requireNonNull(hasUnresolvedAssets,
                "hasUnresolvedAssets must not be null");
        this.closeProjectAvailable = Objects.requireNonNull(closeProjectAvailable,
                "closeProjectAvailable must not be null");
        this.menuBar = new MenuBar();
        this.menuBar.getStyleClass().add("daw-menu-bar");
        this.menuBar.setUseSystemMenuBar(false);
    }

    /**
     * Builds and returns the fully populated {@link MenuBar}.
     *
     * @return the menu bar ready to be added to the scene graph
     */
    public MenuBar build() {
        MenuConstructionService.Result result = constructionService.build();
        this.syncableItems = result.syncableItems();
        menuBar.getMenus().setAll(result.menus());
        syncMenuState();
        LOG.fine("DAW menu bar built with File, Edit, Tracks, Plugins, Window, Help menus");
        return menuBar;
    }

    /**
     * Returns the underlying {@link MenuBar}.
     *
     * @return the menu bar
     */
    public MenuBar getMenuBar() {
        return menuBar;
    }

    void setProjectActionsAllowed(BooleanSupplier allowed) {
        constructionService.setProjectActionsAllowed(allowed);
    }

    /**
     * Synchronizes menu item enabled/disabled states with the current
     * project state. Call this whenever the project state changes
     * (e.g., after undo/redo, save, selection change).
     */
    public void syncMenuState() {
        if (syncableItems == null) {
            return;
        }
        MenuEnablementPolicy.MenuEnablement enablement = MenuEnablementPolicy.compute(
                new MenuEnablementPolicy.MenuState(
                        projectDirty.getAsBoolean(),
                        canUndo.getAsBoolean(),
                        canRedo.getAsBoolean(),
                        hasClipboardContent.getAsBoolean(),
                        hasSelection.getAsBoolean(),
                        hasTracks.getAsBoolean(),
                        hasUnresolvedAssets.getAsBoolean(),
                        closeProjectAvailable.getAsBoolean()));

        syncableItems.saveItem().setDisable(enablement.saveDisabled());
        syncableItems.exportSessionItem().setDisable(enablement.exportSessionDisabled());
        syncableItems.relinkMissingAssetsItem().setDisable(enablement.relinkMissingAssetsDisabled());
        syncableItems.closeProjectItem().setDisable(enablement.closeProjectDisabled());

        syncableItems.undoItem().setDisable(enablement.undoDisabled());
        syncableItems.redoItem().setDisable(enablement.redoDisabled());
        syncableItems.copyItem().setDisable(enablement.copyDisabled());
        syncableItems.cutItem().setDisable(enablement.cutDisabled());
        syncableItems.pasteItem().setDisable(enablement.pasteDisabled());
        syncableItems.duplicateItem().setDisable(enablement.duplicateDisabled());
        syncableItems.deleteItem().setDisable(enablement.deleteDisabled());
    }
}
