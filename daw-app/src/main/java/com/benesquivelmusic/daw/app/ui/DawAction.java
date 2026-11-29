package com.benesquivelmusic.daw.app.ui;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;

/**
 * Enumerates every bindable user action in the DAW application.
 *
 * <p>Each constant carries a human-readable display name, a category for
 * grouping in the Key Bindings settings UI, and a default {@link KeyCombination}
 * shortcut. The default can be {@code null} for actions that have no factory
 * shortcut.</p>
 */
public enum DawAction {

    // ── Transport ────────────────────────────────────────────────────────────
    PLAY_STOP("Play / Pause", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.SPACE)),
    STOP("Stop", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.ESCAPE)),
    RECORD("Record", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.R)),
    SKIP_TO_START("Skip to Start", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.HOME, KeyCombination.SHORTCUT_DOWN)),
    SKIP_TO_END("Skip to End", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.END)),
    TOGGLE_LOOP("Toggle Loop", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.L)),
    /**
     * Story 328 (book §5.6) — toggle loop-record: a take recorded over an
     * enabled loop stacks each lap as a take lane. {@code Shift+L}, beside
     * the loop toggle's {@code L}.
     */
    TOGGLE_LOOP_RECORD("Toggle Loop Record", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.L, KeyCombination.SHIFT_DOWN)),
    TOGGLE_METRONOME("Toggle Metronome", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.M)),
    SET_PUNCH_IN("Set Punch In", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.I)),
    SET_PUNCH_OUT("Set Punch Out", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.O)),
    TOGGLE_PUNCH("Toggle Punch", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.P, KeyCombination.SHIFT_DOWN)),
    /**
     * Story 134 — Play with pre-roll. Seeks the playhead back by
     * {@code preBars × beatsPerBar} (clamped to 0) and starts playback,
     * letting the performer hear context before a punch-in. Bound to
     * {@code Shift+Space}; regular {@code Space} (PLAY_STOP) is unchanged.
     */
    PLAY_WITH_PRE_ROLL("Play with Pre-Roll", Category.TRANSPORT,
            new KeyCodeCombination(KeyCode.SPACE, KeyCombination.SHIFT_DOWN)),
    /** Story 134 — toggle the pre-roll feature on/off (no default shortcut). */
    TOGGLE_PRE_ROLL("Toggle Pre-Roll", Category.TRANSPORT, null),
    /** Story 134 — toggle the post-roll feature on/off (no default shortcut). */
    TOGGLE_POST_ROLL("Toggle Post-Roll", Category.TRANSPORT, null),

    // ── Editing ──────────────────────────────────────────────────────────────
    UNDO("Undo", Category.EDITING,
            new KeyCodeCombination(KeyCode.Z, KeyCombination.SHORTCUT_DOWN)),
    REDO("Redo", Category.EDITING,
            new KeyCodeCombination(KeyCode.Z, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    SAVE("Save", Category.EDITING,
            new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN)),
    /**
     * Story 333 — File ▸ Save As… (ruling R5): the open project copied into
     * a new folder, which becomes the open project. No default shortcut
     * (ruling R12 #5: Shortcut+Shift+S is {@link #TOGGLE_SNAP}); named so the
     * palette and the key bindings never confuse it with
     * {@link #WORKSPACE_SAVE_AS} (ENG-N8).
     */
    SAVE_AS("Save Project As\u2026", Category.EDITING, null),
    /**
     * Snapshot history browser — explicit checkpoint creation.
     * Bound to {@code Ctrl+Alt+S} per the issue
     * <em>Snapshot History Browser with Visual Diff Preview</em>.
     */
    CREATE_CHECKPOINT("Create Checkpoint", Category.EDITING,
            new KeyCodeCombination(KeyCode.S,
                    KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    NEW_PROJECT("New Project", Category.EDITING,
            new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN)),
    OPEN_PROJECT("Open Project", Category.EDITING,
            new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN)),
    /**
     * Story 333 — File ▸ Close Project (ruling R10): the open project closes
     * through the exit protocol, without its window's end, and a fresh
     * Untitled project takes its place. {@code Shortcut+Shift+W} (ruling
     * R12 #5).
     */
    CLOSE_PROJECT("Close Project", Category.EDITING,
            new KeyCodeCombination(KeyCode.W, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    TOGGLE_SNAP("Toggle Snap", Category.EDITING,
            new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    COPY("Copy", Category.EDITING,
            new KeyCodeCombination(KeyCode.C, KeyCombination.SHORTCUT_DOWN)),
    CUT("Cut", Category.EDITING,
            new KeyCodeCombination(KeyCode.X, KeyCombination.SHORTCUT_DOWN)),
    PASTE("Paste", Category.EDITING,
            new KeyCodeCombination(KeyCode.V, KeyCombination.SHORTCUT_DOWN)),
    DUPLICATE("Duplicate", Category.EDITING,
            new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN)),
    DELETE_SELECTION("Delete Selection", Category.EDITING,
            new KeyCodeCombination(KeyCode.DELETE)),
    RIPPLE_MODE_OFF("Ripple Off", Category.EDITING,
            new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHIFT_DOWN)),
    RIPPLE_MODE_PER_TRACK("Ripple Per Track", Category.EDITING,
            new KeyCodeCombination(KeyCode.DIGIT2, KeyCombination.SHIFT_DOWN)),
    RIPPLE_MODE_ALL_TRACKS("Ripple All Tracks", Category.EDITING,
            new KeyCodeCombination(KeyCode.DIGIT3, KeyCombination.SHIFT_DOWN)),
    // Story 139 — slip the selected clip's content by the current grid step.
    SLIP_LEFT_GRID("Slip Left (Grid)", Category.EDITING,
            new KeyCodeCombination(KeyCode.LEFT, KeyCombination.SHIFT_DOWN)),
    SLIP_RIGHT_GRID("Slip Right (Grid)", Category.EDITING,
            new KeyCodeCombination(KeyCode.RIGHT, KeyCombination.SHIFT_DOWN)),
    // Story 139 — sample-level slip nudge (Ctrl+Shift+Arrow).
    SLIP_LEFT_FINE("Slip Left (Sample)", Category.EDITING,
            new KeyCodeCombination(KeyCode.LEFT, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    SLIP_RIGHT_FINE("Slip Right (Sample)", Category.EDITING,
            new KeyCodeCombination(KeyCode.RIGHT, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    // Issue 566 — nudge the selected clips on the timeline by the configured
    // NudgeSettings. Ctrl+Arrow nudges by 1×; Ctrl+Alt+Arrow nudges by 10×
    // (the issue's suggested Ctrl+Shift+Arrow is already taken by slip-fine);
    // Alt+Arrow nudges by exactly one audio sample.
    NUDGE_LEFT("Nudge Left", Category.EDITING,
            new KeyCodeCombination(KeyCode.LEFT, KeyCombination.SHORTCUT_DOWN)),
    NUDGE_RIGHT("Nudge Right", Category.EDITING,
            new KeyCodeCombination(KeyCode.RIGHT, KeyCombination.SHORTCUT_DOWN)),
    NUDGE_LEFT_LARGE("Nudge Left (10×)", Category.EDITING,
            new KeyCodeCombination(KeyCode.LEFT, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    NUDGE_RIGHT_LARGE("Nudge Right (10×)", Category.EDITING,
            new KeyCodeCombination(KeyCode.RIGHT, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    NUDGE_LEFT_SAMPLE("Nudge Left (Sample)", Category.EDITING,
            new KeyCodeCombination(KeyCode.LEFT, KeyCombination.ALT_DOWN)),
    NUDGE_RIGHT_SAMPLE("Nudge Right (Sample)", Category.EDITING,
            new KeyCodeCombination(KeyCode.RIGHT, KeyCombination.ALT_DOWN)),

    // ── DAWproject Exchange (interchange) ───────────────────────────────────
    IMPORT_SESSION("Import DAWproject Exchange", Category.EDITING,
            new KeyCodeCombination(KeyCode.I, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    EXPORT_SESSION("Export DAWproject Exchange", Category.EDITING,
            new KeyCodeCombination(KeyCode.E, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    // Story 186 — Offline Render Queue. Opens the dockable RenderQueueView
    // which lists every queued / running / completed offline render job
    // and surfaces per-job pause / resume / cancel controls.
    EXPORT_RENDER_QUEUE("Render Queue\u2026", Category.EDITING, null),

    // ── Project archive (Story 189 — Project Archive (ZIP With Assets)) ─────
    /**
     * Open a save-file dialog and bundle the current project together with
     * every referenced asset into a portable {@code .dawz} archive. No
     * default shortcut — surfaced via the File menu and the Command Palette.
     */
    ARCHIVE_PROJECT("Archive Project\u2026", Category.EDITING, null),
    /**
     * Open a {@code .dawz} archive and restore it into a chosen destination
     * directory, then load the restored project. No default shortcut —
     * surfaced via the File menu and the Command Palette.
     */
    RESTORE_FROM_ARCHIVE("Restore from Archive\u2026", Category.EDITING, null),
    /**
     * Story 329 (Persistence Integrity book \u00a74.3, decision D15) \u2014 present
     * the open project's missing-assets report again, to relink or skip what
     * the open could not load. Enabled only while the report has rows. No
     * default shortcut \u2014 surfaced beside the archive actions in the File
     * menu and in the Command Palette.
     */
    RELINK_MISSING_ASSETS("Relink Missing Assets\u2026", Category.EDITING, null),

    // ── Audio file import ───────────────────────────────────────────────────
    IMPORT_AUDIO_FILE("Import Audio File", Category.EDITING,
            new KeyCodeCombination(KeyCode.I, KeyCombination.SHORTCUT_DOWN)),

    // ── Track operations ─────────────────────────────────────────────────────
    ADD_AUDIO_TRACK("Add Audio Track", Category.TRACKS,
            new KeyCodeCombination(KeyCode.A, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    ADD_MIDI_TRACK("Add MIDI Track", Category.TRACKS,
            new KeyCodeCombination(KeyCode.M, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    // Issue 568 — fold/unfold automation, take, and MIDI lane groups on
    // the focused track (Shift+F) or every track that contains a
    // selected clip (Alt+Shift+F).
    TOGGLE_FOLD_FOCUSED_TRACK("Toggle Lane Fold (Focused Track)", Category.TRACKS,
            new KeyCodeCombination(KeyCode.F, KeyCombination.SHIFT_DOWN)),
    TOGGLE_FOLD_SELECTED_TRACKS("Toggle Lane Fold (Selected Tracks)", Category.TRACKS,
            new KeyCodeCombination(KeyCode.F, KeyCombination.SHIFT_DOWN, KeyCombination.ALT_DOWN)),
    FOLD_ALL_AUTOMATION("Toggle Fold All Automation Lanes", Category.TRACKS,
            new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    // ── Track Freeze and Unfreeze (Story 035) ───────────────────────────────
    // Per-track and batch freeze/unfreeze, accessible via the Tracks menu,
    // the Track List right-click menu, and the mixer channel context menu.
    // Shortcut+Alt+F freezes the focused track; add Shift to operate on
    // every selected track. Substituting U for F gives the symmetric
    // unfreeze actions. Users may rebind in Settings → Key Bindings.
    FREEZE_FOCUSED_TRACK("Freeze Focused Track", Category.TRACKS,
            new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    UNFREEZE_FOCUSED_TRACK("Unfreeze Focused Track", Category.TRACKS,
            new KeyCodeCombination(KeyCode.U, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    FREEZE_SELECTED_TRACKS("Freeze All Selected Tracks", Category.TRACKS,
            new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN, KeyCombination.SHIFT_DOWN)),
    UNFREEZE_SELECTED_TRACKS("Unfreeze All Selected Tracks", Category.TRACKS,
            new KeyCodeCombination(KeyCode.U, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN, KeyCombination.SHIFT_DOWN)),

    // ── Edit Tools ───────────────────────────────────────────────────────────
    TOOL_POINTER("Pointer Tool", Category.TOOLS,
            new KeyCodeCombination(KeyCode.V)),
    TOOL_PENCIL("Pencil Tool", Category.TOOLS,
            new KeyCodeCombination(KeyCode.P)),
    TOOL_ERASER("Eraser Tool", Category.TOOLS,
            new KeyCodeCombination(KeyCode.E)),
    TOOL_SCISSORS("Scissors Tool", Category.TOOLS,
            new KeyCodeCombination(KeyCode.C)),
    TOOL_GLUE("Glue Tool", Category.TOOLS,
            new KeyCodeCombination(KeyCode.G)),

    // ── Navigation / Zoom ────────────────────────────────────────────────────
    ZOOM_IN("Zoom In", Category.NAVIGATION,
            new KeyCodeCombination(KeyCode.EQUALS, KeyCombination.SHORTCUT_DOWN)),
    ZOOM_OUT("Zoom Out", Category.NAVIGATION,
            new KeyCodeCombination(KeyCode.MINUS, KeyCombination.SHORTCUT_DOWN)),
    ZOOM_TO_FIT("Zoom to Fit", Category.NAVIGATION,
            new KeyCodeCombination(KeyCode.DIGIT0, KeyCombination.SHORTCUT_DOWN)),

    // ── View switching ───────────────────────────────────────────────────────
    VIEW_ARRANGEMENT("Arrangement View", Category.VIEWS,
            new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN)),
    VIEW_MIXER("Mixer View", Category.VIEWS,
            new KeyCodeCombination(KeyCode.DIGIT2, KeyCombination.SHORTCUT_DOWN)),
    VIEW_EDITOR("Editor View", Category.VIEWS,
            new KeyCodeCombination(KeyCode.DIGIT3, KeyCombination.SHORTCUT_DOWN)),
    VIEW_MASTERING("Mastering View", Category.VIEWS,
            new KeyCodeCombination(KeyCode.DIGIT4, KeyCombination.SHORTCUT_DOWN)),
    /**
     * Story 280 — toggle the Performance Stage view (UI Design Book §4
     * Concept E). Bound to {@code F11}: the story names F11 as the
     * preferred shortcut "unless it collides with full-screen". There is
     * no full-screen {@link DawAction} in this DAW (the JavaFX
     * {@code Stage} full-screen toggle is not wired to a bindable
     * action), and F11 is not used by any other binding — F3/F4/F5 are
     * the only function keys taken ({@link #TOGGLE_DOCK_MIXER} etc.) — so
     * F11 is collision-free and is used as specified.
     */
    VIEW_PERFORMANCE_STAGE("Performance Stage View", Category.VIEWS,
            new KeyCodeCombination(KeyCode.F11)),
    /**
     * Story 281 — switch to the Workshop view (UI Design Book §4 Concept
     * F): a 60/40 arrangement + focused plugin layout for sound-design
     * sessions. Bound to {@code F12}, the next free function key after
     * {@code F11} ({@link #VIEW_PERFORMANCE_STAGE}). {@code F12} is not
     * used by any other DawAction binding today and is the shortcut the
     * story specifies ("or non-colliding"). Users may rebind in
     * {@code Settings → Key Bindings}.
     */
    VIEW_WORKSHOP("Workshop View", Category.VIEWS,
            new KeyCodeCombination(KeyCode.F12)),
    TOGGLE_BROWSER("Toggle Browser", Category.VIEWS,
            new KeyCodeCombination(KeyCode.B, KeyCombination.SHORTCUT_DOWN)),
    TOGGLE_HISTORY("Toggle Undo History", Category.VIEWS,
            new KeyCodeCombination(KeyCode.H, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    TOGGLE_NOTIFICATION_HISTORY("Toggle Notification History", Category.VIEWS,
            new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    TOGGLE_VISUALIZATIONS("Toggle Visualizations", Category.VIEWS,
            new KeyCodeCombination(KeyCode.V, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN)),
    TOGGLE_SESSION_MANAGER("Toggle Session Manager", Category.VIEWS, null),

    // ── Dockable panels (Issue: Resizable and Detachable Dockable Panels) ──
    // Cubase-consistent function-key shortcuts: F3 mixer, F4 browser,
    // F5 arrangement. These show/hide the corresponding dockable panel.
    TOGGLE_DOCK_MIXER("Show / Hide Mixer Panel", Category.VIEWS,
            new KeyCodeCombination(KeyCode.F3)),
    TOGGLE_DOCK_BROWSER("Show / Hide Browser Panel", Category.VIEWS,
            new KeyCodeCombination(KeyCode.F4)),
    TOGGLE_DOCK_ARRANGEMENT("Show / Hide Arrangement Panel", Category.VIEWS,
            new KeyCodeCombination(KeyCode.F5)),

    // ── Application ──────────────────────────────────────────────────────────
    OPEN_SETTINGS("Settings", Category.APPLICATION,
            new KeyCodeCombination(KeyCode.COMMA, KeyCombination.SHORTCUT_DOWN)),
    /**
     * Toggle the searchable Command Palette. Bound to {@code Ctrl+K} by
     * default; {@code Ctrl+Shift+P} is registered as an additional, fixed
     * accelerator by {@code KeyboardShortcutController}.
     */
    OPEN_COMMAND_PALETTE("Command Palette", Category.APPLICATION,
            new KeyCodeCombination(KeyCode.K, KeyCombination.SHORTCUT_DOWN)),
    /**
     * Story 333 — File ▸ Exit: the application closes through the exit
     * protocol, as the window's close box does. {@code Shortcut+Q} (ruling
     * R12 #5). Like {@link #STOP}, its handler passes the project-action
     * fence, so Ctrl+Q works while a project is being installed; while a
     * close makes the window input-inert its keys are consumed, so
     * Shortcut+Q does nothing then; an Exit that still reaches the exit
     * protocol — the window's close box, or File ▸ Exit activated by an
     * assistive technology — is merged into the running close (PR #989
     * review 5711460812).
     */
    EXIT("Exit", Category.APPLICATION,
            new KeyCodeCombination(KeyCode.Q, KeyCombination.SHORTCUT_DOWN)),

    // ── Workspaces (Issue: Customizable Workspace Layouts) ──────────────────
    // The issue spec calls for Ctrl+1..Ctrl+9, but those shortcuts are
    // already bound to view switching (VIEW_ARRANGEMENT…VIEW_MASTERING).
    // To preserve backwards-compatible view shortcuts we use Ctrl+Alt+1..9
    // for the nine numbered workspace slots. Users who prefer the original
    // bindings can rebind them in Settings → Key Bindings.
    WORKSPACE_SAVE_AS("Save Current Workspace As\u2026", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.S,
                    KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_1("Switch to Workspace 1", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_2("Switch to Workspace 2", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT2, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_3("Switch to Workspace 3", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT3, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_4("Switch to Workspace 4", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT4, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_5("Switch to Workspace 5", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT5, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_6("Switch to Workspace 6", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT6, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_7("Switch to Workspace 7", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT7, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_8("Switch to Workspace 8", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT8, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),
    WORKSPACE_9("Switch to Workspace 9", Category.WORKSPACES,
            new KeyCodeCombination(KeyCode.DIGIT9, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN)),

    // ── Mixer (Story 103 — Mixer Scene Snapshots and A/B Recall) ─────────────
    /**
     * Toggle the mixer's two A/B snapshot slots, applying the newly-active
     * slot's mixer state for instant mix comparison. Default {@code Shift+A}
     * matches the story specification; users can rebind in
     * Settings → Key Bindings.
     */
    MIXER_TOGGLE_AB("Toggle Mixer A/B Snapshot", Category.MIXER,
            new KeyCodeCombination(KeyCode.A, KeyCombination.SHIFT_DOWN)),

    // ── Clip operations (Story 042 — Audio Time-Stretching and Pitch-Shifting) ─
    /**
     * Open the Time-Stretch dialog for the currently-selected audio clip(s).
     * No default shortcut — surfaced via the Clip menu and the clip
     * right-click context menu. Story 042.
     */
    TIME_STRETCH_CLIP("Time-Stretch Clip\u2026", Category.EDITING, null),
    /**
     * Open the Pitch-Shift dialog for the currently-selected audio clip(s).
     * No default shortcut — surfaced via the Clip menu and the clip
     * right-click context menu. Story 042.
     */
    PITCH_SHIFT_CLIP("Pitch-Shift Clip\u2026", Category.EDITING, null),

    // ── QC — Immersive A/B (Story 175) ──────────────────────────────────────
    /**
     * Open the Immersive A/B comparison view. No default shortcut —
     * surfaced via the Window menu's QC sub-menu. Story 175.
     */
    OPEN_IMMERSIVE_AB("Immersive A/B\u2026", Category.VIEWS, null),
    /**
     * Toggle the A/B monitoring between the DAW's render and the reference
     * playback with level-matched output. Default backtick ({@code `});
     * configurable via {@link KeyBindingManager}. Story 175.
     */
    IMMERSIVE_AB_TOGGLE("Toggle Immersive A/B", Category.VIEWS,
            new KeyCodeCombination(KeyCode.BACK_QUOTE));

    /**
     * Returns the nine numbered workspace-switch actions in slot order
     * ({@link #WORKSPACE_1} first). Used by menus and keyboard wiring.
     */
    public static java.util.List<DawAction> workspaceSlotActions() {
        return java.util.List.of(
                WORKSPACE_1, WORKSPACE_2, WORKSPACE_3,
                WORKSPACE_4, WORKSPACE_5, WORKSPACE_6,
                WORKSPACE_7, WORKSPACE_8, WORKSPACE_9);
    }

    /**
     * Logical grouping for the settings UI.
     */
    public enum Category {
        TRANSPORT("Transport"),
        EDITING("Editing"),
        TRACKS("Tracks"),
        TOOLS("Tools"),
        NAVIGATION("Navigation"),
        VIEWS("Views"),
        WORKSPACES("Workspaces"),
        MIXER("Mixer"),
        APPLICATION("Application");

        private final String displayName;

        Category(String displayName) {
            this.displayName = displayName;
        }

        /** Returns a human-readable name for this category. */
        public String displayName() {
            return displayName;
        }
    }

    private final String displayName;
    private final Category category;
    private final KeyCombination defaultBinding;

    DawAction(String displayName, Category category, KeyCombination defaultBinding) {
        this.displayName = displayName;
        this.category = category;
        this.defaultBinding = defaultBinding;
    }

    /** Returns a human-readable name suitable for display in menus and settings. */
    public String displayName() {
        return displayName;
    }

    /** Returns the category this action belongs to. */
    public Category category() {
        return category;
    }

    /**
     * Returns the default (factory) key combination for this action,
     * or {@code null} if no default is defined.
     */
    public KeyCombination defaultBinding() {
        return defaultBinding;
    }
}
