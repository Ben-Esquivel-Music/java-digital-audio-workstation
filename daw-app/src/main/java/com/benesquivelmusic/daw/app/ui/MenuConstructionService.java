package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.icons.IconNode;
import com.benesquivelmusic.daw.core.plugin.BuiltInDawPlugin;
import com.benesquivelmusic.daw.core.plugin.BuiltInPluginCategory;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.KeyCombination;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Objects;
import java.util.Optional;
import java.util.ResourceBundle;

/**
 * Builds the JavaFX menu hierarchy (File, Edit, Tracks, Plugins, Window,
 * Help) for the DAW menu bar.
 *
 * <p>Extracted from {@link DawMenuBarController} so menu construction
 * (geometry, ordering, icons, accelerators) is separated from the
 * enable-state synchronization handled by {@link MenuEnablementPolicy}
 * and the action dispatch handled by the
 * {@link DawMenuBarController.MenuActions} callback. This keeps the public
 * {@code DawMenuBarController} below the project's ~200-line soft cap for
 * controller classes.</p>
 *
 * <p>Construction is a one-shot operation: each call to {@link #build}
 * returns a fresh {@link Result} containing the populated menus plus
 * direct references to the items whose enable state depends on project
 * state.</p>
 */
final class MenuConstructionService {

    /** Icon size for menu-item graphics. */
    static final double MENU_ICON_SIZE = DawMenuBarController.MENU_ICON_SIZE;

    /**
     * Chrome strings for the story-301 External submenu (Skill §14) —
     * {@code Locale.ROOT}, the EditorFrameSkin idiom. The legacy menu labels
     * predate the bundle and stay inline; new user-facing strings flow
     * through here.
     */
    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle(
            "com.benesquivelmusic.daw.app.i18n.Messages", Locale.ROOT);

    private final DawMenuBarController.MenuActions host;
    private final KeyBindingManager keyBindingManager;
    private java.util.function.BooleanSupplier projectActionsAllowed = () -> true;

    void setProjectActionsAllowed(java.util.function.BooleanSupplier allowed) {
        projectActionsAllowed = Objects.requireNonNull(allowed);
    }

    MenuConstructionService(DawMenuBarController.MenuActions host,
                            KeyBindingManager keyBindingManager) {
        this.host = Objects.requireNonNull(host, "host must not be null");
        this.keyBindingManager = Objects.requireNonNull(keyBindingManager,
                "keyBindingManager must not be null");
    }

    /**
     * Result of a {@link #build} invocation: the constructed top-level
     * menus, in display order, plus direct references to items that need
     * runtime enable-state synchronization.
     */
    record Result(List<Menu> menus, SyncableItems syncableItems) { }

    /**
     * References to the menu items whose enable state must be
     * synchronized with project state via {@link MenuEnablementPolicy}.
     */
    record SyncableItems(MenuItem saveItem,
                         MenuItem exportSessionItem,
                         MenuItem relinkMissingAssetsItem,
                         MenuItem importAudioFileItem,
                         MenuItem undoItem,
                         MenuItem redoItem,
                         MenuItem copyItem,
                         MenuItem cutItem,
                         MenuItem pasteItem,
                         MenuItem duplicateItem,
                         MenuItem deleteItem,
                         MenuItem closeProjectItem) { }

    /** Builds a fresh top-level menu list. */
    Result build() {
        // File menu items needing state sync
        MenuItem saveItem = menuItem("Save Project", DawIcon.DOWNLOAD,
                DawAction.SAVE, host::onSaveProject);
        MenuItem exportSessionItem = menuItem("Export DAWproject Exchange\u2026", DawIcon.UPLOAD,
                DawAction.EXPORT_SESSION, host::onExportSession);
        // Story 186 — Offline Render Queue. Always-available entry that
        // opens the queue UI even when no project is loaded (the queue is
        // a tool, not a project state).
        MenuItem renderQueueItem = menuItem("Render Queue\u2026", DawIcon.UPLOAD,
                DawAction.EXPORT_RENDER_QUEUE, host::onOpenRenderQueue);
        MenuItem importAudioFileItem = menuItem("Import Audio File\u2026", DawIcon.WAVEFORM,
                DawAction.IMPORT_AUDIO_FILE, host::onImportAudioFile);
        // Story 329 \u2014 re-presents the open's missing-assets report; enabled
        // only while it has rows (MenuEnablementPolicy).
        MenuItem relinkMissingAssetsItem = menuItem("Relink Missing Assets\u2026", DawIcon.FOLDER,
                DawAction.RELINK_MISSING_ASSETS, host::onRelinkMissingAssets);
        // Story 333 — the close protocol's two File-menu doors (rulings R10, R12 #5), labels from the bundle.
        // Close Project is enabled only while there is something to close (MenuEnablementPolicy).
        MenuItem closeProjectItem = menuItem(msg("menu.file.closeProject"), DawIcon.CLOSE,
                DawAction.CLOSE_PROJECT, host::onCloseProject);
        MenuItem exitItem = menuItem(msg("menu.file.exit"), DawIcon.POWER,
                DawAction.EXIT, host::onExit);

        // Edit menu items needing state sync
        MenuItem undoItem = menuItem("Undo", DawIcon.UNDO,
                DawAction.UNDO, host::onUndo);
        MenuItem redoItem = menuItem("Redo", DawIcon.REDO,
                DawAction.REDO, host::onRedo);
        MenuItem copyItem = menuItem("Copy", DawIcon.COPY,
                DawAction.COPY, host::onCopy);
        MenuItem cutItem = menuItem("Cut", DawIcon.CUT,
                DawAction.CUT, host::onCut);
        MenuItem pasteItem = menuItem("Paste", DawIcon.PASTE,
                DawAction.PASTE, host::onPaste);
        MenuItem duplicateItem = menuItem("Duplicate", null,
                DawAction.DUPLICATE, host::onDuplicate);
        MenuItem deleteItem = menuItem("Delete Selection", DawIcon.DELETE,
                DawAction.DELETE_SELECTION, host::onDeleteSelection);

        SyncableItems sync = new SyncableItems(
                saveItem, exportSessionItem, relinkMissingAssetsItem, importAudioFileItem,
                undoItem, redoItem, copyItem, cutItem, pasteItem,
                duplicateItem, deleteItem, closeProjectItem);

        List<Menu> menus = List.of(
                buildFileMenu(saveItem, exportSessionItem, renderQueueItem, importAudioFileItem,
                        relinkMissingAssetsItem, closeProjectItem, exitItem),
                buildEditMenu(undoItem, redoItem, copyItem, cutItem,
                        pasteItem, duplicateItem, deleteItem),
                buildTracksMenu(),
                buildClipMenu(),
                buildPluginsMenu(),
                buildWindowMenu(),
                buildHelpMenu()
        );

        return new Result(menus, sync);
    }

    // ── File Menu ────────────────────────────────────────────────────────────

    private Menu buildFileMenu(MenuItem saveItem,
                               MenuItem exportSessionItem,
                               MenuItem renderQueueItem,
                               MenuItem importAudioFileItem,
                               MenuItem relinkMissingAssetsItem,
                               MenuItem closeProjectItem,
                               MenuItem exitItem) {
        Menu fileMenu = new Menu("File");
        fileMenu.getStyleClass().add("daw-menu");

        MenuItem newProject = menuItem("New Project", DawIcon.FOLDER,
                DawAction.NEW_PROJECT, host::onNewProject);
        MenuItem openProject = menuItem("Open Project\u2026", DawIcon.FOLDER,
                DawAction.OPEN_PROJECT, host::onOpenProject);
        MenuItem recentProjects = menuItem("Recent Projects", DawIcon.HISTORY,
                null, host::onRecentProjects);
        MenuItem importSession = menuItem("Import DAWproject Exchange\u2026", DawIcon.DOWNLOAD,
                DawAction.IMPORT_SESSION, host::onImportSession);

        // Story 190 — Snapshot History Browser
        MenuItem createSnapshot = menuItem("Snapshot\u2026", DawIcon.HISTORY,
                null, host::onCreateNamedSnapshot);
        MenuItem snapshots = menuItem("Snapshots\u2026", DawIcon.HISTORY,
                null, host::onOpenSnapshots);
        MenuItem createCheckpoint = menuItem("Create Checkpoint\u2026", DawIcon.HISTORY,
                DawAction.CREATE_CHECKPOINT, host::onCreateCheckpoint);

        // Story 333 — Save As (ruling R5): a new string, so its label flows through the bundle.
        MenuItem saveAsItem = menuItem(msg("menu.file.saveAs"), DawIcon.DOWNLOAD,
                DawAction.SAVE_AS, host::onSaveProjectAs);

        // Story 189 — Project Archive (ZIP With Assets)
        MenuItem archiveProject = menuItem("Archive Project\u2026", DawIcon.UPLOAD,
                DawAction.ARCHIVE_PROJECT, host::onArchiveProject);
        MenuItem restoreArchive = menuItem("Restore from Archive\u2026", DawIcon.DOWNLOAD,
                DawAction.RESTORE_FROM_ARCHIVE, host::onRestoreFromArchive);

        fileMenu.getItems().addAll(
                // Story 333 — Close Project with New / Open / Recent, as in the DAWs and the Windows File menu, so
                // a slip from it never lands on Exit (the studio engineer's stage-7 S2, ruling 4 Q5 (iii)).
                newProject, openProject, recentProjects, closeProjectItem,
                new SeparatorMenuItem(),
                saveItem, saveAsItem,
                createSnapshot, createCheckpoint, snapshots,
                new SeparatorMenuItem(),
                importSession, exportSessionItem,
                renderQueueItem,
                new SeparatorMenuItem(),
                archiveProject, restoreArchive, relinkMissingAssetsItem,
                new SeparatorMenuItem(),
                importAudioFileItem,
                new SeparatorMenuItem(),
                // Story 333 — Exit is the File menu's last item, alone after a separator.
                exitItem
        );

        return fileMenu;
    }

    // ── Edit Menu ────────────────────────────────────────────────────────────

    private Menu buildEditMenu(MenuItem undoItem, MenuItem redoItem,
                               MenuItem copyItem, MenuItem cutItem,
                               MenuItem pasteItem, MenuItem duplicateItem,
                               MenuItem deleteItem) {
        Menu editMenu = new Menu("Edit");
        editMenu.getStyleClass().add("daw-menu");

        MenuItem toggleSnap = menuItem("Toggle Snap", DawIcon.SNAP,
                DawAction.TOGGLE_SNAP, host::onToggleSnap);
        MenuItem settings = menuItem("Settings\u2026", DawIcon.SETTINGS,
                DawAction.OPEN_SETTINGS, host::onOpenSettings);
        MenuItem audioSettings = menuItem("Audio Settings\u2026", DawIcon.HEADPHONES,
                null, host::onOpenAudioSettings);
        // Story 191 / 308 / 335 — "Checkpoint Retention…" deep-links into Settings ▸ Backups; on Apply the policy is saved to ~/.daw/backup-retention.json and delivered to the CheckpointManager, which applies it to the open project's checkpoints/ after its next checkpoint.
        MenuItem backupSettings = menuItem("Checkpoint Retention\u2026", DawIcon.FOLDER,
                null, host::onOpenBackupSettings);

        editMenu.getItems().addAll(
                undoItem, redoItem,
                new SeparatorMenuItem(),
                copyItem, cutItem, pasteItem, duplicateItem,
                new SeparatorMenuItem(),
                deleteItem,
                new SeparatorMenuItem(),
                toggleSnap,
                new SeparatorMenuItem(),
                settings,
                audioSettings,
                backupSettings
        );

        return editMenu;
    }

    // ── Tracks Menu ──────────────────────────────────────────────────────────

    private Menu buildTracksMenu() {
        Menu tracksMenu = new Menu("Tracks");
        tracksMenu.getStyleClass().add("daw-menu");

        MenuItem foldFocused = menuItem("Toggle Lane Fold (Focused Track)", DawIcon.AUTOMATION,
                DawAction.TOGGLE_FOLD_FOCUSED_TRACK, host::onToggleFoldFocusedTrack);
        MenuItem foldSelected = menuItem("Toggle Lane Fold (Selected Tracks)", DawIcon.AUTOMATION,
                DawAction.TOGGLE_FOLD_SELECTED_TRACKS, host::onToggleFoldSelectedTracks);
        MenuItem foldAllAutomation = menuItem("Toggle Fold All Automation Lanes", DawIcon.AUTOMATION,
                DawAction.FOLD_ALL_AUTOMATION, host::onFoldAllAutomation);

        // Story 100 — Track Templates and Channel-Strip Presets
        MenuItem addFromTemplate = menuItem("Add Track from Template\u2026", DawIcon.DOWNLOAD,
                null, host::onAddTrackFromTemplate);
        MenuItem manageTemplates = menuItem("Manage Templates\u2026", DawIcon.LIBRARY,
                null, host::onManageTemplates);

        // Story 035 — Track Freeze and Unfreeze for CPU Management.
        // Operates on the focused track (single-track variants) or every
        // currently-selected track (batch variants). Batch freeze invokes
        // BatchFreezeTracksAction so the entire batch is one undo step.
        MenuItem freezeItem = menuItem("Freeze Focused Track", null,
                DawAction.FREEZE_FOCUSED_TRACK, host::onFreezeFocusedTrack);
        MenuItem unfreezeItem = menuItem("Unfreeze Focused Track", null,
                DawAction.UNFREEZE_FOCUSED_TRACK, host::onUnfreezeFocusedTrack);
        MenuItem freezeAllSel = menuItem("Freeze All Selected", null,
                DawAction.FREEZE_SELECTED_TRACKS, host::onFreezeSelectedTracks);
        MenuItem unfreezeAllSel = menuItem("Unfreeze All Selected", null,
                DawAction.UNFREEZE_SELECTED_TRACKS, host::onUnfreezeSelectedTracks);

        tracksMenu.getItems().addAll(foldFocused, foldSelected,
                new SeparatorMenuItem(), foldAllAutomation,
                new SeparatorMenuItem(), addFromTemplate, manageTemplates,
                new SeparatorMenuItem(),
                freezeItem, unfreezeItem, freezeAllSel, unfreezeAllSel);

        return tracksMenu;
    }

    // ── Clip Menu (Story 042 — Time-Stretching and Pitch-Shifting) ──────────

    /**
     * Builds the top-level <strong>Clip</strong> menu, which surfaces
     * non-destructive operations on the currently-selected audio clip(s).
     * Items are always enabled — the controller shows an info notification
     * when nothing audio-shaped is selected.
     */
    private Menu buildClipMenu() {
        Menu clipMenu = new Menu("Clip");
        clipMenu.getStyleClass().add("daw-menu");

        MenuItem timeStretch = menuItem("Time-Stretch\u2026", null,
                DawAction.TIME_STRETCH_CLIP, host::onTimeStretchClip);
        MenuItem pitchShift = menuItem("Pitch-Shift\u2026", null,
                DawAction.PITCH_SHIFT_CLIP, host::onPitchShiftClip);

        clipMenu.getItems().addAll(timeStretch, pitchShift);
        return clipMenu;
    }

    // ── Plugins Menu ─────────────────────────────────────────────────────────

    private Menu buildPluginsMenu() {
        Menu pluginsMenu = new Menu("Plugins");
        pluginsMenu.getStyleClass().add("daw-menu");

        // Discover built-in plugin metadata and group by category (preserving enum order)
        List<BuiltInDawPlugin.MenuEntry> entries = BuiltInDawPlugin.menuEntries();
        Map<BuiltInPluginCategory, List<BuiltInDawPlugin.MenuEntry>> grouped = new LinkedHashMap<>();
        for (BuiltInPluginCategory cat : BuiltInPluginCategory.values()) {
            List<BuiltInDawPlugin.MenuEntry> inCategory = entries.stream()
                    .filter(e -> e.category() == cat)
                    .toList();
            if (!inCategory.isEmpty()) {
                grouped.put(cat, inCategory);
            }
        }

        boolean firstGroup = true;
        for (var entry : grouped.entrySet()) {
            if (!firstGroup) {
                pluginsMenu.getItems().add(new SeparatorMenuItem());
            }
            firstGroup = false;
            for (BuiltInDawPlugin.MenuEntry menuEntry : entry.getValue()) {
                DawIcon icon = DawIcon.fromFileName(menuEntry.icon()).orElse(null);
                MenuItem item = menuItem(menuEntry.label(), icon,
                        null, () -> host.onActivateBuiltInPlugin(menuEntry.pluginClass()));
                pluginsMenu.getItems().add(item);
            }
        }

        if (!entries.isEmpty()) {
            pluginsMenu.getItems().add(new SeparatorMenuItem());
        }

        // Story 301 \u00a78.2.1 \u2014 External submenu: the user-visible activation
        // path for loaded third-party plugins (routed to editorFactory() and
        // the contract-driven editor frame). The registry contents change at
        // runtime (Plugin Manager loads/unloads JARs), so this one submenu
        // repopulates on every Plugins-menu showing; everything else in the
        // menu stays one-shot construction.
        Menu externalMenu = new Menu(msg("menu.plugins.external"));
        externalMenu.getStyleClass().add("daw-menu");
        externalMenu.setGraphic(IconNode.of(DawIcon.KNOB, MENU_ICON_SIZE));
        populateExternalPluginsMenu(externalMenu);
        pluginsMenu.setOnShowing(_ -> populateExternalPluginsMenu(externalMenu));
        // No extra separator: External shares the trailing plugin-management
        // block with Plugin Manager\u2026, preserving the documented separator
        // structure (one per category group + one before this block).
        pluginsMenu.getItems().add(externalMenu);

        MenuItem managePlugins = menuItem("Plugin Manager\u2026", DawIcon.EQ,
                null, host::onManagePlugins);
        pluginsMenu.getItems().add(managePlugins);

        return pluginsMenu;
    }

    /**
     * (Re)populates the Plugins \u25b8 External submenu from
     * {@link DawMenuBarController.MenuActions#externalPluginMenuItems()} \u2014
     * one item per loaded third-party plugin, or a single disabled
     * placeholder when none are installed (story 301 \u00a78.2.1).
     */
    private void populateExternalPluginsMenu(Menu externalMenu) {
        externalMenu.getItems().clear();
        List<DawMenuBarController.MenuActions.ExternalPluginMenuItem> items =
                host.externalPluginMenuItems();
        if (items.isEmpty()) {
            MenuItem none = new MenuItem(msg("menu.plugins.external.none"));
            none.setDisable(true);
            externalMenu.getItems().add(none);
            return;
        }
        for (var item : items) {
            externalMenu.getItems().add(menuItem(item.displayName(), null,
                    null, () -> host.onActivateExternalPlugin(item.entry())));
        }
    }

    /**
     * Resolves a chrome string from the shared bundle, falling back to the
     * raw key if absent (mirrors {@code EditorFrameSkin#msg(String)}).
     */
    private static String msg(String key) {
        try {
            return MESSAGES.getString(key);
        } catch (MissingResourceException e) {
            return key;
        }
    }

    // ── Window Menu ──────────────────────────────────────────────────────────

    private Menu buildWindowMenu() {
        Menu windowMenu = new Menu("Window");
        windowMenu.getStyleClass().add("daw-menu");

        MenuItem arrangement = menuItem("Arrangement", DawIcon.TIMELINE,
                DawAction.VIEW_ARRANGEMENT, () -> host.onSwitchView(DawView.ARRANGEMENT));
        MenuItem mixer = menuItem("Mixer", DawIcon.MIXER,
                DawAction.VIEW_MIXER, () -> host.onSwitchView(DawView.MIXER));
        MenuItem editor = menuItem("Editor", DawIcon.WAVEFORM,
                DawAction.VIEW_EDITOR, () -> host.onSwitchView(DawView.EDITOR));
        MenuItem mastering = menuItem("Mastering", DawIcon.LIMITER,
                DawAction.VIEW_MASTERING, () -> host.onSwitchView(DawView.MASTERING));
        // Story 280 — Performance Stage. Routes through the same
        // onSwitchView(DawView) callback as the four standard views;
        // ViewNavigationController detects PERFORMANCE_STAGE and runs the
        // dedicated activate path that swaps the whole standard chrome.
        MenuItem performanceStage = menuItem("Performance Stage", DawIcon.TIMELINE,
                DawAction.VIEW_PERFORMANCE_STAGE,
                () -> host.onSwitchView(DawView.PERFORMANCE_STAGE));
        // Story 281 — Workshop. A centre-content view (like Editor /
        // Mixer / Mastering) that pairs the existing arrangement panel
        // with a focused plugin pane in a 60/40 SplitPane.
        // Menu-convention note: the story 281 spec calls this the
        // "View menu", but the established convention since story 280
        // (Performance Stage) lives under "Window" — Arrangement /
        // Mixer / Editor / Mastering / Performance Stage / Workshop
        // are all sibling Window-menu entries. Keeping Workshop here
        // mirrors that sibling set; the story doc lags the convention.
        MenuItem workshop = menuItem("Workshop", DawIcon.WAVEFORM,
                DawAction.VIEW_WORKSHOP,
                () -> host.onSwitchView(DawView.WORKSHOP));

        MenuItem toggleBrowser = menuItem("Toggle Browser", DawIcon.LIBRARY,
                DawAction.TOGGLE_BROWSER, host::onToggleBrowser);
        MenuItem toggleHistory = menuItem("Toggle Undo History", DawIcon.HISTORY,
                DawAction.TOGGLE_HISTORY, host::onToggleHistory);
        MenuItem toggleNotifications = menuItem("Toggle Notifications", DawIcon.BELL_RING,
                DawAction.TOGGLE_NOTIFICATION_HISTORY, host::onToggleNotificationHistory);
        MenuItem toggleViz = menuItem("Toggle Visualizations", DawIcon.SPECTRUM,
                DawAction.TOGGLE_VISUALIZATIONS, host::onToggleVisualizations);
        MenuItem toggleSessionManager = menuItem("Toggle Session Manager", DawIcon.HISTORY,
                DawAction.TOGGLE_SESSION_MANAGER, host::onToggleSessionManager);

        windowMenu.getItems().addAll(
                arrangement, mixer, editor, mastering, performanceStage, workshop,
                new SeparatorMenuItem(),
                menuItem(DawAction.ZOOM_IN.displayName(), DawIcon.ZOOM_IN, DawAction.ZOOM_IN, host::onZoomIn),
                menuItem(DawAction.ZOOM_OUT.displayName(), DawIcon.ZOOM_OUT, DawAction.ZOOM_OUT, host::onZoomOut),
                menuItem(DawAction.ZOOM_TO_FIT.displayName(), DawIcon.FULLSCREEN, DawAction.ZOOM_TO_FIT, host::onZoomToFit),
                new SeparatorMenuItem(),
                toggleBrowser, toggleHistory, toggleNotifications, toggleViz,
                toggleSessionManager,
                new SeparatorMenuItem(),
                buildQcMenu()
        );

        return windowMenu;
    }

    // ── QC Sub-Menu (Story 175 — Immersive A/B Comparison) ──────────────────

    private Menu buildQcMenu() {
        Menu qcMenu = new Menu("QC");
        qcMenu.getStyleClass().add("daw-menu");

        MenuItem immersiveAb = menuItem("Immersive A/B\u2026", DawIcon.SURROUND,
                DawAction.OPEN_IMMERSIVE_AB, host::onOpenImmersiveAb);

        qcMenu.getItems().addAll(immersiveAb);
        return qcMenu;
    }

    // ── Help Menu ────────────────────────────────────────────────────────────

    private Menu buildHelpMenu() {
        Menu helpMenu = new Menu("Help");
        helpMenu.getStyleClass().add("daw-menu");

        MenuItem helpItem = menuItem("Help\u2026", DawIcon.INFO,
                null, host::onHelp);
        // Story 336 (Failure Surfacing book \u00a72.8) \u2014 the log file made discoverable: the same words
        // as every failure toast's action, no shortcut, and fenced like Help\u2026
        // while a project installs (the toast's and the history's actions are not).
        MenuItem openLogFolderItem = menuItem(msg("menu.help.openLogFolder"), DawIcon.FOLDER,
                null, host::onOpenLogFolder);

        helpMenu.getItems().addAll(helpItem, openLogFolderItem);

        return helpMenu;
    }

    // ── Menu item factory ────────────────────────────────────────────────────

    private MenuItem menuItem(String text, DawIcon icon,
                              DawAction action, Runnable handler) {
        MenuItem item = new MenuItem(text);
        if (icon != null) {
            item.setGraphic(IconNode.of(icon, MENU_ICON_SIZE));
        }
        if (action != null) {
            Optional<KeyCombination> binding = keyBindingManager.getBinding(action);
            binding.ifPresent(item::setAccelerator);
        }
        // Stop and Exit are never fenced: Exit is the window's close box by another door (story 333).
        item.setOnAction(_ -> {
            if (action == DawAction.STOP || action == DawAction.EXIT || projectActionsAllowed.getAsBoolean()) {
                handler.run();
            }
        });
        return item;
    }
}
