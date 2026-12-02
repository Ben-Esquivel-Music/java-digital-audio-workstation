package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.transport.TransportState;
import com.benesquivelmusic.daw.sdk.edit.RippleMode;
import javafx.collections.ObservableMap;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * Registers global keyboard shortcuts by mapping {@link DawAction} values to
 * handler callbacks via the {@link KeyBindingManager}.
 *
 * <p>Extracted from {@code MainController} to separate keyboard shortcut
 * registration from the main coordinator.</p>
 */
final class KeyboardShortcutController {

    private static final Logger LOG = Logger.getLogger(KeyboardShortcutController.class.getName());

    private static final Map<KeyCombination, DawAction> ARRANGEMENT_KEYS = Map.of(
            new KeyCodeCombination(KeyCode.PLUS), DawAction.ZOOM_IN,
            new KeyCodeCombination(KeyCode.EQUALS, KeyCombination.SHIFT_DOWN), DawAction.ZOOM_IN,
            new KeyCodeCombination(KeyCode.ADD), DawAction.ZOOM_IN,
            new KeyCodeCombination(KeyCode.MINUS), DawAction.ZOOM_OUT,
            new KeyCodeCombination(KeyCode.SUBTRACT), DawAction.ZOOM_OUT,
            new KeyCodeCombination(KeyCode.HOME), DawAction.ZOOM_TO_FIT);

    interface Host {
        TransportState transportState();
        void onPlay();
        void onStop();
        void onRecord();
        void onSkipBack();
        void onSkipForward();
        void onToggleLoop();
        void onToggleMetronome();
        void onUndo();
        void onRedo();
        void onSaveProject();
        /**
         * Story 333 — Save Project As… (ruling R5; no default shortcut,
         * R12 #5): the palette's and a user binding's way to File ▸ Save As….
         * Abstract, so no host drops it silently.
         */
        void onSaveProjectAs();
        /**
         * Story 333 — Close Project ({@code Shortcut+Shift+W} and the
         * palette; ruling R10): the same intent as File ▸ Close Project.
         * Abstract, so no host drops it silently.
         */
        void onCloseProject();
        /**
         * Story 333 — Exit ({@code Shortcut+Q} and the palette): the same
         * intent as File ▸ Exit and the window's close box. Abstract, so no
         * host drops it silently.
         */
        void onExit();
        void onNewProject();
        void onOpenProject();
        void onImportSession();
        void onExportSession();
        /**
         * Story 186 — Offline Render Queue. Default no-op so existing
         * callers and tests can ignore the new action.
         */
        default void onOpenRenderQueue() { }
        /**
         * Story 189 — Project Archive (ZIP With Assets). Default no-op for
         * tests that do not exercise the archive/restore flow.
         */
        default void onArchiveProject() { }
        /** Story 189 — Restore project from {@code .dawz} archive. */
        default void onRestoreFromArchive() { }
        /**
         * Story 329 — present the open project's missing-assets report
         * again. Default no-op for tests that do not exercise relink.
         */
        default void onRelinkMissingAssets() { }
        void onImportAudioFile();
        void onToggleSnap();
        void onAddAudioTrack();
        void onAddMidiTrack();
        void selectEditTool(EditTool tool);
        void onZoomIn();
        void onZoomOut();
        void onZoomToFit();
        default boolean isArrangementActive() { return false; }
        void switchView(DawView view);
        void onToggleBrowser();
        void onToggleHistory();
        void onToggleNotificationHistory();
        void onToggleVisualizations();
        void onOpenSettings();
        void onCopy();
        void onCut();
        void onPaste();
        void onDuplicate();
        void onDeleteSelection();
        void setRippleMode(RippleMode mode);
        /** Slip the selected clip one grid step to the left (Story 139). */
        void onSlipLeftByGrid();
        /** Slip the selected clip one grid step to the right (Story 139). */
        void onSlipRightByGrid();
        /** Slip the selected clip by the finest quantum to the left (Story 139). */
        void onSlipLeftByFine();
        /** Slip the selected clip by the finest quantum to the right (Story 139). */
        void onSlipRightByFine();
        /** Nudge the selection left by the configured NudgeSettings (Issue 566). */
        void onNudgeLeft();
        /** Nudge the selection right by the configured NudgeSettings (Issue 566). */
        void onNudgeRight();
        /** Nudge the selection left by 10× the configured NudgeSettings (Issue 566). */
        void onNudgeLeftLarge();
        /** Nudge the selection right by 10× the configured NudgeSettings (Issue 566). */
        void onNudgeRightLarge();
        /** Nudge the selection left by a single audio sample (Issue 566). */
        void onNudgeLeftSample();
        /** Nudge the selection right by a single audio sample (Issue 566). */
        void onNudgeRightSample();
        /** Toggle lane fold on the focused track (Issue 568). */
        void onToggleFoldFocusedTrack();
        /** Toggle lane fold on every track containing a selected clip (Issue 568). */
        void onToggleFoldSelectedTracks();
        /** Master "Fold all automation" toggle (Issue 568). */
        void onFoldAllAutomation();
        /** Story 035 — Freeze the focused track. Default no-op. */
        default void onFreezeFocusedTrack() { }
        /** Story 035 — Unfreeze the focused track. Default no-op. */
        default void onUnfreezeFocusedTrack() { }
        /** Story 035 — Freeze every track currently in the selection. Default no-op. */
        default void onFreezeSelectedTracks() { }
        /** Story 035 — Unfreeze every track currently in the selection. Default no-op. */
        default void onUnfreezeSelectedTracks() { }
        /**
         * Toggle the searchable Command Palette. Bound to {@code Ctrl+K} via
         * {@link DawAction#OPEN_COMMAND_PALETTE} and to a fixed
         * {@code Ctrl+Shift+P} accelerator.
         */
        void onToggleCommandPalette();
        /**
         * Switch to the user's workspace at the given 1-based slot
         * (1–{@value WorkspaceManager#MAX_NUMBERED_SLOTS}). No-op if the
         * slot is empty or workspaces have not been initialised.
         */
        default void onSwitchToWorkspaceSlot(int slotIndex) { }
        /**
         * Open the "Save current workspace as…" prompt. Default no-op
         * keeps existing test stubs source-compatible.
         */
        default void onSaveWorkspaceAs() { }
        /**
         * Show or hide the dockable mixer panel ({@code F3}). Default
         * no-op keeps existing host implementations source-compatible
         * for hosts that don't yet own a {@code DockManager}.
         */
        default void onToggleDockMixer() { }
        /** Show or hide the dockable browser panel ({@code F4}). */
        default void onToggleDockBrowser() { }
        /** Show or hide the dockable arrangement panel ({@code F5}). */
        default void onToggleDockArrangement() { }
        /**
         * Story 134 — Play with pre-roll. Seeks the playhead back by the
         * configured pre-roll bar count and begins playback. Default no-op
         * keeps existing test stubs source-compatible.
         */
        default void onPlayWithPreRoll() { }
        /** Story 134 — toggle the pre-roll feature on/off. Default no-op. */
        default void onTogglePreRoll() { }
        /** Story 134 — toggle the post-roll feature on/off. Default no-op. */
        default void onTogglePostRoll() { }
        /** Story 328 — toggle loop-record (book §5.6); optional, no-op by default. */
        default void onToggleLoopRecord() { }
        /** Story 328 — set punch-in at the playhead (book §5.6). Default no-op. */
        default void onSetPunchIn() { }
        /** Story 328 — set punch-out at the playhead (book §5.6). Default no-op. */
        default void onSetPunchOut() { }
        /** Story 328 — flip the punch region's enabled flag (book §5.6). Default no-op. */
        default void onTogglePunch() { }
        /**
         * Toggle the mixer's A/B snapshot slots — Story 103. Default no-op
         * keeps existing test stubs source-compatible.
         */
        default void onMixerToggleAB() { }
        /** Story 042 — open the Time-Stretch dialog for the selected clip(s). */
        default void onTimeStretchClip() { }
        /** Story 042 — open the Pitch-Shift dialog for the selected clip(s). */
        default void onPitchShiftClip() { }
        /** Story 175 — open the Immersive A/B comparison view. */
        default void onOpenImmersiveAb() { }
        /** Story 175 — toggle A/B monitoring between mix and reference. */
        default void onImmersiveAbToggle() { }
        /**
         * Story 190 — Snapshot History Browser. Captures the current
         * project state as an explicit user-checkpoint that appears in
         * the snapshot timeline. Default no-op keeps existing test stubs
         * source-compatible.
         */
        default void onCreateCheckpoint() { }
        /**
         * Story 190 — opens the snapshot history browser. Default no-op
         * keeps existing test stubs source-compatible.
         */
        default void onOpenSnapshots() { }
    }

    private final KeyBindingManager keyBindingManager;
    private final Host host;
    private final BooleanSupplier projectActionsAllowed;
    private final Map<DawAction, Runnable> actions;

    KeyboardShortcutController(KeyBindingManager keyBindingManager, Host host) {
        this(keyBindingManager, host, () -> true);
    }

    KeyboardShortcutController(KeyBindingManager keyBindingManager, Host host, BooleanSupplier projectActionsAllowed) {
        this.keyBindingManager = keyBindingManager;
        this.host = host;
        this.projectActionsAllowed = Objects.requireNonNull(projectActionsAllowed);
        actions = Map.copyOf(createActionHandlers());
    }

    /**
     * Builds the (action → handler) map used both for accelerator registration
     * and for sourcing {@link CommandPaletteView} entries. Exposed
     * package-private so the {@code MainController} can share the same
     * handlers with the command palette without duplicating the wiring.
     */
    Map<DawAction, Runnable> buildActionHandlers() {
        return actions;
    }

    private Map<DawAction, Runnable> createActionHandlers() {
        Map<DawAction, Runnable> actionHandlers = new EnumMap<>(DawAction.class);
        // Story 262 — Space now toggles pause when playing (matching the
        // Play button's toggle behavior from UI Design Book §5.1). The
        // dedicated Stop action (Escape) is the way to fully stop.
        actionHandlers.put(DawAction.PLAY_STOP, host::onPlay);
        actionHandlers.put(DawAction.STOP, host::onStop);
        actionHandlers.put(DawAction.RECORD, host::onRecord);
        actionHandlers.put(DawAction.PLAY_WITH_PRE_ROLL, host::onPlayWithPreRoll);
        actionHandlers.put(DawAction.TOGGLE_PRE_ROLL, host::onTogglePreRoll);
        actionHandlers.put(DawAction.TOGGLE_POST_ROLL, host::onTogglePostRoll);
        actionHandlers.put(DawAction.SKIP_TO_START, host::onSkipBack);
        actionHandlers.put(DawAction.SKIP_TO_END, host::onSkipForward);
        actionHandlers.put(DawAction.TOGGLE_LOOP, host::onToggleLoop);
        actionHandlers.put(DawAction.TOGGLE_LOOP_RECORD, host::onToggleLoopRecord);
        actionHandlers.put(DawAction.TOGGLE_METRONOME, host::onToggleMetronome);
        // ── Punch creation (story 328, book §5.6) ────────────────────────────
        actionHandlers.put(DawAction.SET_PUNCH_IN, host::onSetPunchIn);
        actionHandlers.put(DawAction.SET_PUNCH_OUT, host::onSetPunchOut);
        actionHandlers.put(DawAction.TOGGLE_PUNCH, host::onTogglePunch);
        actionHandlers.put(DawAction.UNDO, host::onUndo);
        actionHandlers.put(DawAction.REDO, host::onRedo);
        actionHandlers.put(DawAction.SAVE, host::onSaveProject);
        actionHandlers.put(DawAction.SAVE_AS, host::onSaveProjectAs);
        // ── The close protocol's doors (story 333, ruling R12 #5) ─────────────
        actionHandlers.put(DawAction.CLOSE_PROJECT, host::onCloseProject);
        actionHandlers.put(DawAction.EXIT, host::onExit);
        // ── Snapshot history (Story 190) ─────────────────────────────────────
        actionHandlers.put(DawAction.CREATE_CHECKPOINT, host::onCreateCheckpoint);
        actionHandlers.put(DawAction.NEW_PROJECT, host::onNewProject);
        actionHandlers.put(DawAction.OPEN_PROJECT, host::onOpenProject);
        actionHandlers.put(DawAction.IMPORT_SESSION, host::onImportSession);
        actionHandlers.put(DawAction.EXPORT_SESSION, host::onExportSession);
        actionHandlers.put(DawAction.EXPORT_RENDER_QUEUE, host::onOpenRenderQueue);
        // ── Project Archive (Story 189) ──────────────────────────────────────
        actionHandlers.put(DawAction.ARCHIVE_PROJECT, host::onArchiveProject);
        actionHandlers.put(DawAction.RESTORE_FROM_ARCHIVE, host::onRestoreFromArchive);
        // ── Relink missing assets (Story 329) ────────────────────────────────
        actionHandlers.put(DawAction.RELINK_MISSING_ASSETS, host::onRelinkMissingAssets);
        actionHandlers.put(DawAction.IMPORT_AUDIO_FILE, host::onImportAudioFile);
        actionHandlers.put(DawAction.TOGGLE_SNAP, host::onToggleSnap);
        actionHandlers.put(DawAction.ADD_AUDIO_TRACK, host::onAddAudioTrack);
        actionHandlers.put(DawAction.ADD_MIDI_TRACK, host::onAddMidiTrack);
        actionHandlers.put(DawAction.TOOL_POINTER, () -> host.selectEditTool(EditTool.POINTER));
        actionHandlers.put(DawAction.TOOL_PENCIL, () -> host.selectEditTool(EditTool.PENCIL));
        actionHandlers.put(DawAction.TOOL_ERASER, () -> host.selectEditTool(EditTool.ERASER));
        actionHandlers.put(DawAction.TOOL_SCISSORS, () -> host.selectEditTool(EditTool.SCISSORS));
        actionHandlers.put(DawAction.TOOL_GLUE, () -> host.selectEditTool(EditTool.GLUE));
        actionHandlers.put(DawAction.ZOOM_IN, host::onZoomIn);
        actionHandlers.put(DawAction.ZOOM_OUT, host::onZoomOut);
        actionHandlers.put(DawAction.ZOOM_TO_FIT, host::onZoomToFit);
        actionHandlers.put(DawAction.VIEW_ARRANGEMENT, () -> host.switchView(DawView.ARRANGEMENT));
        actionHandlers.put(DawAction.VIEW_MIXER, () -> host.switchView(DawView.MIXER));
        actionHandlers.put(DawAction.VIEW_EDITOR, () -> host.switchView(DawView.EDITOR));
        actionHandlers.put(DawAction.VIEW_MASTERING, () -> host.switchView(DawView.MASTERING));
        // Story 280 — F11 toggles the Performance Stage view. Routed
        // through the same switchView callback as the standard views.
        actionHandlers.put(DawAction.VIEW_PERFORMANCE_STAGE,
                () -> host.switchView(DawView.PERFORMANCE_STAGE));
        // Story 281 — F12 switches to the Workshop view (UI Design Book
        // §4 Concept F). Routed through the same switchView callback as
        // the four standard views — Workshop is a centre-content view,
        // not a chrome replacement like Performance Stage.
        actionHandlers.put(DawAction.VIEW_WORKSHOP,
                () -> host.switchView(DawView.WORKSHOP));
        actionHandlers.put(DawAction.TOGGLE_BROWSER, host::onToggleBrowser);
        actionHandlers.put(DawAction.TOGGLE_HISTORY, host::onToggleHistory);
        actionHandlers.put(DawAction.TOGGLE_NOTIFICATION_HISTORY, host::onToggleNotificationHistory);
        actionHandlers.put(DawAction.TOGGLE_VISUALIZATIONS, host::onToggleVisualizations);
        actionHandlers.put(DawAction.OPEN_SETTINGS, host::onOpenSettings);
        actionHandlers.put(DawAction.COPY, host::onCopy);
        actionHandlers.put(DawAction.CUT, host::onCut);
        actionHandlers.put(DawAction.PASTE, host::onPaste);
        actionHandlers.put(DawAction.DUPLICATE, host::onDuplicate);
        actionHandlers.put(DawAction.DELETE_SELECTION, host::onDeleteSelection);
        actionHandlers.put(DawAction.RIPPLE_MODE_OFF, () -> host.setRippleMode(RippleMode.OFF));
        actionHandlers.put(DawAction.RIPPLE_MODE_PER_TRACK, () -> host.setRippleMode(RippleMode.PER_TRACK));
        actionHandlers.put(DawAction.RIPPLE_MODE_ALL_TRACKS, () -> host.setRippleMode(RippleMode.ALL_TRACKS));
        actionHandlers.put(DawAction.SLIP_LEFT_GRID, host::onSlipLeftByGrid);
        actionHandlers.put(DawAction.SLIP_RIGHT_GRID, host::onSlipRightByGrid);
        actionHandlers.put(DawAction.SLIP_LEFT_FINE, host::onSlipLeftByFine);
        actionHandlers.put(DawAction.SLIP_RIGHT_FINE, host::onSlipRightByFine);
        actionHandlers.put(DawAction.NUDGE_LEFT, host::onNudgeLeft);
        actionHandlers.put(DawAction.NUDGE_RIGHT, host::onNudgeRight);
        actionHandlers.put(DawAction.NUDGE_LEFT_LARGE, host::onNudgeLeftLarge);
        actionHandlers.put(DawAction.NUDGE_RIGHT_LARGE, host::onNudgeRightLarge);
        actionHandlers.put(DawAction.NUDGE_LEFT_SAMPLE, host::onNudgeLeftSample);
        actionHandlers.put(DawAction.NUDGE_RIGHT_SAMPLE, host::onNudgeRightSample);
        actionHandlers.put(DawAction.TOGGLE_FOLD_FOCUSED_TRACK, host::onToggleFoldFocusedTrack);
        actionHandlers.put(DawAction.TOGGLE_FOLD_SELECTED_TRACKS, host::onToggleFoldSelectedTracks);
        actionHandlers.put(DawAction.FOLD_ALL_AUTOMATION, host::onFoldAllAutomation);
        // Story 035 — Track Freeze and Unfreeze for CPU Management
        actionHandlers.put(DawAction.FREEZE_FOCUSED_TRACK, host::onFreezeFocusedTrack);
        actionHandlers.put(DawAction.UNFREEZE_FOCUSED_TRACK, host::onUnfreezeFocusedTrack);
        actionHandlers.put(DawAction.FREEZE_SELECTED_TRACKS, host::onFreezeSelectedTracks);
        actionHandlers.put(DawAction.UNFREEZE_SELECTED_TRACKS, host::onUnfreezeSelectedTracks);
        actionHandlers.put(DawAction.OPEN_COMMAND_PALETTE, host::onToggleCommandPalette);
        // ── Dockable panels (Resizable and Detachable Dockable Panels) ────────
        actionHandlers.put(DawAction.TOGGLE_DOCK_MIXER, host::onToggleDockMixer);
        actionHandlers.put(DawAction.TOGGLE_DOCK_BROWSER, host::onToggleDockBrowser);
        actionHandlers.put(DawAction.TOGGLE_DOCK_ARRANGEMENT, host::onToggleDockArrangement);
        // ── Mixer (Story 103 — Mixer Scene Snapshots and A/B Recall) ──────────
        actionHandlers.put(DawAction.MIXER_TOGGLE_AB, host::onMixerToggleAB);
        // ── Clip operations (Story 042 — Time-Stretch / Pitch-Shift) ─────────
        actionHandlers.put(DawAction.TIME_STRETCH_CLIP, host::onTimeStretchClip);
        actionHandlers.put(DawAction.PITCH_SHIFT_CLIP, host::onPitchShiftClip);
        // ── QC — Immersive A/B (Story 175) ───────────────────────────────────
        actionHandlers.put(DawAction.OPEN_IMMERSIVE_AB, host::onOpenImmersiveAb);
        actionHandlers.put(DawAction.IMMERSIVE_AB_TOGGLE, host::onImmersiveAbToggle);
        // ── Workspaces (Customizable Workspace Layouts) ──────────────────────
        actionHandlers.put(DawAction.WORKSPACE_SAVE_AS, host::onSaveWorkspaceAs);
        java.util.List<DawAction> slotActions = DawAction.workspaceSlotActions();
        for (int i = 0; i < slotActions.size(); i++) {
            int slot = i + 1;
            actionHandlers.put(slotActions.get(i), () -> host.onSwitchToWorkspaceSlot(slot));
        }
        // Stop and Exit are never fenced: Exit is the window's close box by another door (story 333), and the
        // exit protocol decides what an exit during an installation or during a close does (ruling R12 #8).
        actionHandlers.replaceAll((action, handler) -> () -> {
            if (action == DawAction.STOP || action == DawAction.EXIT || projectActionsAllowed.getAsBoolean()) handler.run();
        });
        return actionHandlers;
    }

    void register(Scene scene) {
        if (scene == null) {
            return;
        }
        ObservableMap<KeyCombination, Runnable> accelerators = scene.getAccelerators();

        Map<DawAction, Runnable> actionHandlers = buildActionHandlers();

        // Bubbling from the focused node gives controls first use of their own keys.
        scene.getRoot().removeEventHandler(KeyEvent.KEY_PRESSED, arrangementKeyHandler);
        scene.getRoot().addEventHandler(KeyEvent.KEY_PRESSED, arrangementKeyHandler);

        for (DawAction action : DawAction.values()) {
            Runnable handler = actionHandlers.get(action);
            if (handler == null) {
                continue;
            }
            Optional<KeyCombination> binding = keyBindingManager.getBinding(action);
            binding.ifPresent(kc -> accelerators.put(kc, handler));
        }

        // Register Ctrl+Shift+P as a fixed additional accelerator for the
        // command palette, in addition to the user-rebindable Ctrl+K
        // (DawAction.OPEN_COMMAND_PALETTE). This mirrors VS Code's
        // longstanding muscle-memory binding.
        // Only register if no other DawAction is already bound to that
        // combination — otherwise we would silently override a user-
        // configured binding, violating the KeyBindingManager contract.
        Runnable paletteHandler = actionHandlers.get(DawAction.OPEN_COMMAND_PALETTE);
        if (paletteHandler != null) {
            KeyCombination ctrlShiftP = new javafx.scene.input.KeyCodeCombination(
                    javafx.scene.input.KeyCode.P,
                    KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN);
            Optional<DawAction> conflict = keyBindingManager
                    .getActionForBinding(ctrlShiftP);
            if (conflict.isEmpty() || conflict.get() == DawAction.OPEN_COMMAND_PALETTE) {
                accelerators.put(ctrlShiftP, paletteHandler);
            } else {
                LOG.fine("Skipping fixed Ctrl+Shift+P palette accelerator — "
                        + "already bound to " + conflict.get().displayName());
            }
        }

        LOG.fine("Registered keyboard shortcuts");
    }

    private final EventHandler<KeyEvent> arrangementKeyHandler = this::handleArrangementKey;

    private void handleArrangementKey(KeyEvent event) {
        if (editingText(event)) return;
        DawAction action = arrangementAlias(event, host::isArrangementActive);
        if (action != null) {
            actions.get(action).run();
            event.consume();
        }
    }

    /** The detached arrangement has its own focus and its own zoom target. */
    void registerFloatingArrangement(Scene scene, Map<DawAction, Runnable> zoomCommands) {
        scene.getRoot().addEventHandler(KeyEvent.KEY_PRESSED, event -> {
            if (editingText(event)) return;
            DawAction action = arrangementAlias(event, () -> true);
            if (action == null) {
                for (DawAction zoom : zoomCommands.keySet()) {
                    if (keyBindingManager.getBinding(zoom).filter(binding -> binding.match(event)).isPresent()) {
                        action = zoom;
                        break;
                    }
                }
            }
            if (action != null) {
                if (projectActionsAllowed.getAsBoolean()) zoomCommands.get(action).run();
                event.consume();
            }
        });
    }

    private DawAction arrangementAlias(KeyEvent event, BooleanSupplier arrangementActive) {
        for (Map.Entry<KeyCombination, DawAction> alias : ARRANGEMENT_KEYS.entrySet()) {
            if (!alias.getKey().match(event)) continue;
            if (keyBindingManager.getActionForBinding(alias.getKey()).isPresent()) return null;
            DawAction action = alias.getValue();
            if (!arrangementActive.getAsBoolean()) {
                if (event.getCode() != KeyCode.HOME) return null;
                action = DawAction.SKIP_TO_START;
            }
            return keyBindingManager.isCustomized(action) ? null : action;
        }
        return null;
    }

    private static boolean editingText(KeyEvent event) {
        return !(event.getTarget() instanceof Node target) || editingText(target)
                || editingText(target.getScene().getFocusOwner());
    }

    private static boolean editingText(Node node) {
        for (Node parent = node; parent != null; parent = parent.getParent()) {
            if (parent instanceof TextInputControl || parent instanceof Spinner<?> spinner && spinner.isEditable()
                    || parent instanceof ComboBox<?> combo && combo.isEditable()) {
                return true;
            }
        }
        return false;
    }
}
