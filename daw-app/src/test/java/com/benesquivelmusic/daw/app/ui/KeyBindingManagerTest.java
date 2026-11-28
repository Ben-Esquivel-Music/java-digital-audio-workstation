package com.benesquivelmusic.daw.app.ui;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.prefs.Preferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeyBindingManagerTest {

    /**
     * A {@link KeyCode} that has no default {@link DawAction} binding —
     * used as the canonical "unused key" sentinel for conflict-detection
     * tests. Originally this was {@code F12}; story 281 introduced
     * {@code F12 = VIEW_WORKSHOP}, so the sentinel moved to {@code F10}.
     * If a future story binds {@code F10}, update this constant — the
     * value just needs to be a key with no default {@code DawAction}.
     */
    private static final KeyCode UNUSED_KEY = KeyCode.F10;

    private Preferences prefs;
    private KeyBindingManager manager;

    @BeforeEach
    void setUp() {
        prefs = Preferences.userRoot().node("keyBindingManagerTest_" + System.nanoTime());
        manager = new KeyBindingManager(prefs);
    }

    // ── Constructor ──────────────────────────────────────────────────────────

    @Test
    void shouldRejectNullPreferences() {
        assertThatThrownBy(() -> new KeyBindingManager(null))
                .isInstanceOf(NullPointerException.class);
    }

    // ── Default bindings ─────────────────────────────────────────────────────

    @Test
    void shouldLoadDefaultBindingsOnConstruction() {
        for (DawAction action : DawAction.values()) {
            if (action.defaultBinding() != null) {
                Optional<KeyCombination> binding = manager.getBinding(action);
                assertThat(binding)
                        .as("binding for %s", action.name())
                        .isPresent();
                assertThat(binding.get().getName())
                        .isEqualTo(action.defaultBinding().getName());
            }
        }
    }

    @Test
    void getAllBindingsShouldReturnAllDefaults() {
        Map<DawAction, KeyCombination> all = manager.getAllBindings();
        for (DawAction action : DawAction.values()) {
            if (action.defaultBinding() != null) {
                assertThat(all).containsKey(action);
            }
        }
    }

    @Test
    void getAllBindingsShouldReturnUnmodifiableMap() {
        Map<DawAction, KeyCombination> all = manager.getAllBindings();
        assertThatThrownBy(() -> all.put(DawAction.PLAY_STOP, null))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * Story 134 — Shift+Space must trigger {@code playWithPreRoll()},
     * leaving plain Space ({@link DawAction#PLAY_STOP}) unaffected.
     */
    @Test
    void playWithPreRollShouldDefaultToShiftSpace() {
        KeyCombination expected = new KeyCodeCombination(
                KeyCode.SPACE, KeyCombination.SHIFT_DOWN);
        Optional<KeyCombination> binding = manager.getBinding(DawAction.PLAY_WITH_PRE_ROLL);
        assertThat(binding).isPresent();
        assertThat(binding.get().getName()).isEqualTo(expected.getName());

        // PLAY_STOP must remain plain SPACE — Shift+Space must NOT collide.
        Optional<KeyCombination> playStop = manager.getBinding(DawAction.PLAY_STOP);
        assertThat(playStop).isPresent();
        assertThat(playStop.get().getName())
                .isEqualTo(new KeyCodeCombination(KeyCode.SPACE).getName());
    }

    // ── Set binding ──────────────────────────────────────────────────────────

    @Test
    void shouldSetCustomBinding() {
        KeyCombination custom = new KeyCodeCombination(UNUSED_KEY);
        manager.setBinding(DawAction.PLAY_STOP, custom);

        Optional<KeyCombination> result = manager.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName()).isEqualTo(custom.getName());
    }

    @Test
    void shouldClearBindingWithNull() {
        manager.setBinding(DawAction.PLAY_STOP, null);

        Optional<KeyCombination> result = manager.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isEmpty();
    }

    @Test
    void shouldRejectNullAction() {
        assertThatThrownBy(() -> manager.getBinding(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void setBindingShouldRejectNullAction() {
        KeyCombination combo = new KeyCodeCombination(UNUSED_KEY);
        assertThatThrownBy(() -> manager.setBinding(null, combo))
                .isInstanceOf(NullPointerException.class);
    }

    // ── Persistence ──────────────────────────────────────────────────────────

    @Test
    void shouldPersistCustomBinding() {
        KeyCombination custom = new KeyCodeCombination(UNUSED_KEY);
        manager.setBinding(DawAction.PLAY_STOP, custom);

        KeyBindingManager reloaded = new KeyBindingManager(prefs);
        Optional<KeyCombination> result = reloaded.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName()).isEqualTo(custom.getName());
    }

    @Test
    void shouldPersistClearedBinding() {
        manager.setBinding(DawAction.PLAY_STOP, null);

        KeyBindingManager reloaded = new KeyBindingManager(prefs);
        Optional<KeyCombination> result = reloaded.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isEmpty();
    }

    // ── Conflict detection ───────────────────────────────────────────────────

    @Test
    void shouldDetectConflictWithExistingBinding() {
        // STOP's default is Escape. Try to assign Escape to PLAY_STOP.
        KeyCombination escapeBinding = DawAction.STOP.defaultBinding();

        assertThatThrownBy(() -> manager.setBinding(DawAction.PLAY_STOP, escapeBinding))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(DawAction.STOP.displayName());
    }

    @Test
    void shouldAllowSameBindingForSameAction() {
        // Re-assigning the same binding should not throw
        KeyCombination existing = DawAction.PLAY_STOP.defaultBinding();
        manager.setBinding(DawAction.PLAY_STOP, existing);

        Optional<KeyCombination> result = manager.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName()).isEqualTo(existing.getName());
    }

    @Test
    void findConflictShouldReturnEmptyForUnusedBinding() {
        KeyCombination unused = new KeyCodeCombination(UNUSED_KEY);
        Optional<DawAction> conflict = manager.findConflict(DawAction.PLAY_STOP, unused);
        assertThat(conflict).isEmpty();
    }

    @Test
    void findConflictShouldReturnConflictingAction() {
        KeyCombination escapeBinding = DawAction.STOP.defaultBinding();
        Optional<DawAction> conflict = manager.findConflict(DawAction.PLAY_STOP, escapeBinding);
        assertThat(conflict).isPresent();
        assertThat(conflict.get()).isEqualTo(DawAction.STOP);
    }

    @Test
    void findConflictShouldExcludeSelf() {
        KeyCombination binding = DawAction.STOP.defaultBinding();
        Optional<DawAction> conflict = manager.findConflict(DawAction.STOP, binding);
        assertThat(conflict).isEmpty();
    }

    // ── getActionForBinding ──────────────────────────────────────────────────

    @Test
    void shouldFindActionForBinding() {
        KeyCombination spaceBinding = DawAction.PLAY_STOP.defaultBinding();
        Optional<DawAction> action = manager.getActionForBinding(spaceBinding);
        assertThat(action).isPresent();
        assertThat(action.get()).isEqualTo(DawAction.PLAY_STOP);
    }

    @Test
    void shouldReturnEmptyForUnboundCombination() {
        KeyCombination unused = new KeyCodeCombination(UNUSED_KEY);
        Optional<DawAction> action = manager.getActionForBinding(unused);
        assertThat(action).isEmpty();
    }

    // ── Reset to defaults ────────────────────────────────────────────────────

    @Test
    void resetShouldRestoreAllDefaults() {
        // Customize a binding
        manager.setBinding(DawAction.PLAY_STOP, null);
        assertThat(manager.getBinding(DawAction.PLAY_STOP)).isEmpty();

        // Reset
        manager.resetToDefaults();

        // Verify default restored
        Optional<KeyCombination> result = manager.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName())
                .isEqualTo(DawAction.PLAY_STOP.defaultBinding().getName());
    }

    @Test
    void resetShouldPersistDefaults() {
        manager.setBinding(DawAction.PLAY_STOP, null);
        manager.resetToDefaults();

        KeyBindingManager reloaded = new KeyBindingManager(prefs);
        Optional<KeyCombination> result = reloaded.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName())
                .isEqualTo(DawAction.PLAY_STOP.defaultBinding().getName());
    }

    // ── Display text ─────────────────────────────────────────────────────────

    @Test
    void getDisplayTextShouldReturnNonEmptyForBoundAction() {
        String display = manager.getDisplayText(DawAction.PLAY_STOP);
        assertThat(display).isNotEmpty();
    }

    @Test
    void getDisplayTextShouldReturnEmptyForUnboundAction() {
        manager.setBinding(DawAction.PLAY_STOP, null);
        String display = manager.getDisplayText(DawAction.PLAY_STOP);
        assertThat(display).isEmpty();
    }

    @Test
    void getDisplayTextShouldRejectNullAction() {
        assertThatThrownBy(() -> manager.getDisplayText(null))
                .isInstanceOf(NullPointerException.class);
    }

    // ── isCustomized ─────────────────────────────────────────────────────────

    @Test
    void isCustomizedShouldReturnFalseForDefaultBinding() {
        assertThat(manager.isCustomized(DawAction.PLAY_STOP)).isFalse();
    }

    @Test
    void isCustomizedShouldReturnTrueForChangedBinding() {
        manager.setBinding(DawAction.PLAY_STOP,
                new KeyCodeCombination(UNUSED_KEY));
        assertThat(manager.isCustomized(DawAction.PLAY_STOP)).isTrue();
    }

    @Test
    void isCustomizedShouldReturnTrueForClearedBinding() {
        manager.setBinding(DawAction.PLAY_STOP, null);
        assertThat(manager.isCustomized(DawAction.PLAY_STOP)).isTrue();
    }

    @Test
    void isCustomizedShouldRejectNullAction() {
        assertThatThrownBy(() -> manager.isCustomized(null))
                .isInstanceOf(NullPointerException.class);
    }

    // ── Corrupted preferences ────────────────────────────────────────────────

    @Test
    void shouldLoadStoredValidBinding() {
        // Store a valid binding in preferences
        KeyCombination custom = new KeyCodeCombination(UNUSED_KEY);
        prefs.put("keybinding.PLAY_STOP", custom.getName());

        KeyBindingManager reloaded = new KeyBindingManager(prefs);
        Optional<KeyCombination> result = reloaded.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName()).isEqualTo(custom.getName());
    }

    // ── Replacing the whole set ──────────────────────────────────────────────

    @Test
    void aReplacementThatSwapsTwoShortcutsBindsBothAndPersistsThem() {
        KeyCombination play = DawAction.PLAY_STOP.defaultBinding();
        KeyCombination stop = DawAction.STOP.defaultBinding();
        Map<DawAction, KeyCombination> swapped = new EnumMap<>(manager.getAllBindings());
        swapped.put(DawAction.PLAY_STOP, stop);
        swapped.put(DawAction.STOP, play);

        List<KeyBindingManager.BindingConflict> conflicts = manager.replaceAllBindings(swapped);

        assertThat(conflicts).isEmpty();
        assertThat(manager.getBinding(DawAction.PLAY_STOP).map(KeyCombination::getName)).contains(stop.getName());
        assertThat(manager.getBinding(DawAction.STOP).map(KeyCombination::getName)).contains(play.getName());
        assertThat(names(new KeyBindingManager(prefs).getAllBindings())).isEqualTo(names(swapped));
    }

    @Test
    void aReplacementHoldingAConflictNamesThePairAndChangesNothing() {
        Map<DawAction, KeyCombination> before = manager.getAllBindings();
        KeyCombination shared = DawAction.TOGGLE_LOOP_RECORD.defaultBinding();
        Map<DawAction, KeyCombination> clashing = new EnumMap<>(before);
        clashing.put(DawAction.TOGGLE_POST_ROLL, shared);
        clashing.remove(DawAction.PLAY_STOP);

        List<KeyBindingManager.BindingConflict> conflicts = manager.replaceAllBindings(clashing);

        assertThat(conflicts).singleElement().satisfies(conflict -> {
            assertThat(conflict.first()).isEqualTo(DawAction.TOGGLE_LOOP_RECORD);
            assertThat(conflict.second()).isEqualTo(DawAction.TOGGLE_POST_ROLL);
            assertThat(conflict.combination().getName()).isEqualTo(shared.getName());
        });
        assertThat(names(manager.getAllBindings())).isEqualTo(names(before));
        assertThat(names(new KeyBindingManager(prefs).getAllBindings()))
                .as("nothing was stored, so nothing loads as cleared")
                .isEqualTo(names(before));
    }

    private static Map<DawAction, String> names(Map<DawAction, KeyCombination> bindings) {
        Map<DawAction, String> names = new EnumMap<>(DawAction.class);
        bindings.forEach((action, binding) -> names.put(action, binding.getName()));
        return names;
    }

    @Test
    void shouldTreatEmptyStringAsNoStoredPreference() {
        // An empty string in the preference should fall back to default
        prefs.put("keybinding.PLAY_STOP", "");

        KeyBindingManager reloaded = new KeyBindingManager(prefs);
        Optional<KeyCombination> result = reloaded.getBinding(DawAction.PLAY_STOP);
        assertThat(result).isPresent();
        assertThat(result.get().getName())
                .isEqualTo(DawAction.PLAY_STOP.defaultBinding().getName());
    }
}
