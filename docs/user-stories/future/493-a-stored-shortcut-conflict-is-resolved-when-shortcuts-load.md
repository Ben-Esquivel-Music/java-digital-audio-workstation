---
title: "A Stored Shortcut Conflict Is Resolved When Shortcuts Load"
labels: ["bug", "shortcuts", "settings", "usability"]
---

# A Stored Shortcut Conflict Is Resolved When Shortcuts Load

## Motivation

`KeyBindingManager.load` gives every action its stored shortcut, or its default when nothing is stored, and checks nothing. When an upgrade adds an action whose default key the person had already stored on another action, or a preferences value written outside the application puts two actions on one key, two actions share that key from the first start. Only one of them runs on it: the scene's accelerator map keeps one handler per key combination (`KeyboardShortcutController.register`).

Since story 339 Settings refuses to write such a set. Every Apply rejects both rows of the pair ("`<key>` is already assigned to `<action>`. Change or clear one of the two shortcuts."), writes no shortcut and opens the shortcuts page; OK does not close the dialog, and an edit of any other shortcut is not applied until the person changes or clears one of the two. The first-run wizard's Finish applies through the same path and says nothing about it (story 339, Known limits).

## Goals

- When shortcuts load, no two actions share a key combination.
- The person's stored binding keeps its key; an action that held the key only by its default loses it.
- The person is told once, on the notification bar, which action lost its shortcut and which key it was.

## Constraints

- When both actions of a pair hold a stored binding (a preferences value written outside the application), the earlier action in `DawAction` order keeps the key, the order in which `KeyBindingManager.BindingConflict` names a pair.
- Only the action that lost its key gets a stored entry, so the next start loads the same set and tells nothing; nothing is written as cleared for any other action.
- Settings then opens with no rejected row, and its next Apply writes the set through `KeyBindingManager.replaceAllBindings` (story 339).
- Every `KeyBindingManager` that loads the same preferences node resolves the pair the same way, as long as there are two of them (story 344).
- The notice names the action by its display name and the key by its display text.

## Acceptance Criteria

1. Preferences seeded with one action stored on another action's default key load with no two actions on one key: the stored binding keeps the key, and the other action has no shortcut.
2. Preferences seeded with two actions stored on one key load with the earlier action in `DawAction` order keeping it.
3. One notice names the action that lost its shortcut and the key; a second load of the same preferences gives none.
4. A Settings Apply after such a load rejects no row and writes the set.

## Goals — Tests

These tests are binding acceptance criteria. They run headless, and none of them assumes a Windows or a non-Windows host.

- A `KeyBindingManager` test over seeded preferences for criteria 1 and 2, and for the entries written: the losing action's only.
- A test that the notice is given once over the same seeded preferences (criterion 3).
- A Settings Apply test over seeded preferences, in the shape of `KeyBindingConflictOnApplyTest` (criterion 4).

## Non-Goals

- Live re-registration of accelerators and a single `KeyBindingManager`: story 344.
- The Settings rows' refusal of a conflicting key as it is typed, which stays.

## Technical Notes

- daw-app: `KeyBindingManager` (`load`, `replaceAllBindings`, `BindingConflict`), `SettingsModel.getKeyBindingManager`, `MainController` (its own `KeyBindingManager` and the window's `NotificationBarSink`), `SettingsDialog.applyKeyBindings`, `KeyboardShortcutController.register`.
- `KeyBindingConflictOnApplyTest` and `ProfileImportOverAStoredShortcutConflictTest` seed a stored conflict (Toggle Post-Roll stored on Toggle Loop Record's default, Shift+L) and change with this story, since a load then resolves it.
- Cross-refs: story 339 (the atomic apply and the row rejection), story 344 (one manager, live rebinding).

## Status

- Deferred
