package com.benesquivelmusic.daw.app.ui;

import javafx.scene.input.KeyCombination;

import java.util.*;
import java.util.prefs.Preferences;

/**
 * Manages customizable keyboard shortcut bindings for {@link DawAction}s.
 *
 * <p>Each action is mapped to a {@link KeyCombination}. Custom bindings are
 * persisted through the Java {@link Preferences} API. Conflict detection
 * prevents two actions from sharing the same key combination.</p>
 *
 * <p>Usage:</p>
 * <pre>{@code
 *   Preferences prefs = Preferences.userRoot().node("daw/keybindings");
 *   KeyBindingManager mgr = new KeyBindingManager(prefs);
 *   KeyCombination combo = mgr.getBinding(DawAction.PLAY_STOP);
 * }</pre>
 */
public final class KeyBindingManager {

    private static final String PREF_PREFIX = "keybinding.";

    private final Preferences prefs;
    private final EnumMap<DawAction, KeyCombination> bindings;

    /**
     * Creates a new key binding manager backed by the given preferences node.
     *
     * <p>On construction, loads any custom bindings from preferences. Actions
     * without a persisted custom binding retain their factory default.</p>
     *
     * @param prefs the backing preferences node (must not be {@code null})
     */
    public KeyBindingManager(Preferences prefs) {
        this.prefs = Objects.requireNonNull(prefs, "prefs must not be null");
        this.bindings = new EnumMap<>(DawAction.class);
        load();
    }

    /** Sentinel value stored in preferences to indicate an intentionally cleared binding. */
    private static final String CLEARED_SENTINEL = "NONE";

    private void load() {
        for (DawAction action : DawAction.values()) {
            String stored = prefs.get(PREF_PREFIX + action.name(), null);
            if (stored != null) {
                if (stored.equals(CLEARED_SENTINEL)) {
                    // Intentionally cleared — do not fall back to default
                    continue;
                }
                if (!stored.isEmpty()) {
                    bindings.put(action, KeyCombination.valueOf(stored));
                    continue;
                }
            }
            // No stored value — use factory default
            if (action.defaultBinding() != null) {
                bindings.put(action, action.defaultBinding());
            }
        }
    }

    /**
     * Returns the current key combination for the given action,
     * or {@link Optional#empty()} if no binding is set.
     *
     * @param action the action to query (must not be {@code null})
     * @return the current key binding
     */
    public Optional<KeyCombination> getBinding(DawAction action) {
        Objects.requireNonNull(action, "action must not be null");
        return Optional.ofNullable(bindings.get(action));
    }

    /**
     * Returns an unmodifiable snapshot of all current bindings.
     *
     * @return a map from action to key combination
     */
    public Map<DawAction, KeyCombination> getAllBindings() {
        return Collections.unmodifiableMap(new EnumMap<>(bindings));
    }

    /**
     * Sets the key combination for the given action and persists the change.
     *
     * <p>Pass {@code null} to clear the binding for the action.</p>
     *
     * @param action  the action to bind (must not be {@code null})
     * @param binding the new key combination, or {@code null} to clear
     * @throws IllegalArgumentException if the binding conflicts with another action
     */
    public void setBinding(DawAction action, KeyCombination binding) {
        Objects.requireNonNull(action, "action must not be null");
        if (binding != null) {
            Optional<DawAction> conflict = findConflict(action, binding);
            if (conflict.isPresent()) {
                throw new IllegalArgumentException(
                        "Key combination " + binding.getDisplayText()
                                + " is already assigned to " + conflict.get().displayName());
            }
        }
        store(action, binding);
    }

    /**
     * Two actions of a candidate binding set that share one key combination.
     *
     * @param combination the shared combination
     * @param first       the earlier of the two actions in {@link DawAction} order
     * @param second      the later of the two
     */
    public record BindingConflict(KeyCombination combination, DawAction first, DawAction second) {

        public BindingConflict {
            Objects.requireNonNull(combination, "combination must not be null");
            Objects.requireNonNull(first, "first must not be null");
            Objects.requireNonNull(second, "second must not be null");
        }
    }

    /**
     * Replaces the whole binding set with {@code candidate} and persists it,
     * or changes nothing at all.
     *
     * <p>An action absent from {@code candidate}, or mapped to {@code null},
     * is cleared. When two actions of the candidate share a combination (equal
     * {@link KeyCombination#getName()}, as {@link #findConflict} compares)
     * neither the bindings nor the preferences change, and every such pair is
     * returned. Otherwise every action gets a stored entry, its combination or
     * the cleared marker, as {@link #setBinding} stores one.</p>
     *
     * @param candidate the complete new binding set (must not be {@code null})
     * @return every conflicting pair, ordered by its earlier action, then its
     *         later one, in {@link DawAction} order; empty when the set was written
     */
    public List<BindingConflict> replaceAllBindings(Map<DawAction, KeyCombination> candidate) {
        Objects.requireNonNull(candidate, "candidate must not be null");
        EnumMap<DawAction, KeyCombination> replacement = new EnumMap<>(DawAction.class);
        for (DawAction action : DawAction.values()) {
            KeyCombination binding = candidate.get(action);
            if (binding != null) {
                replacement.put(action, binding);
            }
        }
        List<BindingConflict> conflicts = conflictsIn(replacement);
        if (!conflicts.isEmpty()) {
            return conflicts;
        }
        for (DawAction action : DawAction.values()) {
            store(action, replacement.get(action));
        }
        return List.of();
    }

    private static List<BindingConflict> conflictsIn(EnumMap<DawAction, KeyCombination> replacement) {
        List<DawAction> bound = new ArrayList<>(replacement.keySet());
        List<BindingConflict> conflicts = new ArrayList<>();
        for (int earlier = 0; earlier < bound.size(); earlier++) {
            KeyCombination combination = replacement.get(bound.get(earlier));
            for (int later = earlier + 1; later < bound.size(); later++) {
                if (replacement.get(bound.get(later)).getName().equals(combination.getName())) {
                    conflicts.add(new BindingConflict(combination, bound.get(earlier), bound.get(later)));
                }
            }
        }
        return List.copyOf(conflicts);
    }

    private void store(DawAction action, KeyCombination binding) {
        if (binding != null) {
            bindings.put(action, binding);
            prefs.put(PREF_PREFIX + action.name(), binding.getName());
        } else {
            bindings.remove(action);
            prefs.put(PREF_PREFIX + action.name(), CLEARED_SENTINEL);
        }
    }

    /**
     * Finds the action (if any) that already uses the given key combination,
     * excluding the specified action itself.
     *
     * @param excluding the action to exclude from the search
     * @param binding   the key combination to check
     * @return the conflicting action, or empty if no conflict
     */
    public Optional<DawAction> findConflict(DawAction excluding, KeyCombination binding) {
        Objects.requireNonNull(binding, "binding must not be null");
        String bindingName = binding.getName();
        for (Map.Entry<DawAction, KeyCombination> entry : bindings.entrySet()) {
            if (entry.getKey() != excluding
                    && entry.getValue().getName().equals(bindingName)) {
                return Optional.of(entry.getKey());
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the action bound to the given key combination, if any.
     *
     * @param binding the key combination to look up
     * @return the bound action, or empty
     */
    public Optional<DawAction> getActionForBinding(KeyCombination binding) {
        Objects.requireNonNull(binding, "binding must not be null");
        String bindingName = binding.getName();
        for (Map.Entry<DawAction, KeyCombination> entry : bindings.entrySet()) {
            if (entry.getValue().getName().equals(bindingName)) {
                return Optional.of(entry.getKey());
            }
        }
        return Optional.empty();
    }

    /**
     * Resets all bindings to their factory defaults and clears persisted
     * customizations.
     */
    public void resetToDefaults() {
        bindings.clear();
        for (DawAction action : DawAction.values()) {
            prefs.remove(PREF_PREFIX + action.name());
            if (action.defaultBinding() != null) {
                bindings.put(action, action.defaultBinding());
            }
        }
    }

    /**
     * Returns a display string for the given action's current binding,
     * suitable for showing in tooltips and menus.
     *
     * @param action the action to query
     * @return the display text, or an empty string if unbound
     */
    public String getDisplayText(DawAction action) {
        Objects.requireNonNull(action, "action must not be null");
        KeyCombination binding = bindings.get(action);
        if (binding == null) {
            return "";
        }
        return binding.getDisplayText();
    }

    /**
     * Returns whether the given action has been customized (differs from
     * the factory default).
     *
     * @param action the action to check
     * @return {@code true} if the binding differs from the default
     */
    public boolean isCustomized(DawAction action) {
        Objects.requireNonNull(action, "action must not be null");
        KeyCombination current = bindings.get(action);
        KeyCombination defaultBinding = action.defaultBinding();
        if (current == null && defaultBinding == null) {
            return false;
        }
        if (current == null || defaultBinding == null) {
            return true;
        }
        return !current.getName().equals(defaultBinding.getName());
    }
}
