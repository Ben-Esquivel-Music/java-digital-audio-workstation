---
title: "Production Notification Injection and Dialog-Dismissibility Conformance"
labels: ["bug", "error-handling", "notifications", "audio-engine", "mixer", "dialogs"]
---

# Production Notification Injection and Dialog-Dismissibility Conformance

## Motivation

`DefaultAudioEngineController` contains a complete, well-written device-failure vocabulary — "Audio device disconnected — playback paused" (`:705`), reopen failed (`:735`), reconnected (`:744`), reconfiguration failed (`:820`), "Reconfiguring audio engine…" (`:842`), sample-rate fallback (`:969`), "Audio engine reconfigured" (`:979`), backend fallback (`:1225`). **All eight flow into `NotificationManager.noop()`**: production constructs the controller through the 2-arg convenience constructor (`MainController.java:806`), which delegates with the noop sink and an `IncompleteTakeStore` rooted in the OS temp directory (`DefaultAudioEngineController.java:148-152`); `noop()` discards every message (`NotificationManager.java:30-32`), and the field is final with no later setter. The correct sink shape already exists in the same file — the toast-backed `NotificationManager` lambda `MainController` builds for the track-budget binding (`MainController.java:2208-2215`). An interface unplug mid-session runs a correct, tested reaction chain whose every word is discarded: the engineer sees a stopped transport and nothing else.

> **As landed by story 327:** the 2-arg constructor and the OS-temp `IncompleteTakeStore` are gone — `DefaultAudioEngineController` is now constructed with an explicit `NotificationManager` (`MainController` passes a toast-backed sink of the `toastSink` shape, posting every message to the notification bar at WARNING level), and `IncompleteTakeStore` is the project-rooted rescued-take registry (`docs/user-stories/327-device-loss-detection-and-take-rescue.md`). The eight messages are therefore visible today through that sink; this story keeps dialog conformance, the no-noop gate, notification discipline (levels, rate limiting, actions) and the app-wide injection the sink stands in for.

The same wire-up gap, independently: `MixerView.setNotificationManager` has zero production callers (`MixerView.java:784`), and `refresh()` guards the story-215 cue-bus-versus-device validation behind a null check (`:898-899`) — so cue buses whose hardware output pair no longer exists are never flagged, and the headphone mix silently routes nowhere. (The audit's `cue-device-validation-never-runs` and `cue-bus-validation-dead` findings are this one gap.)

Two swallowed-validation cases complete the set (book §1.2): `SettingsDialog.applyKeyBindings` (`SettingsDialog.java:2163-2192`) first **clears every binding** (`:2181-2184`), then re-applies; a conflicting pending pair makes `KeyBindingManager.setBinding` throw (`KeyBindingManager.java:96-103` — with a perfectly good message) mid-loop on the FX thread, uncaught by the caller (`:1520`) — bindings are left partially cleared, the remaining apply steps are skipped, and the message evaporates (worse than a silent revert). And a command-palette handler failure is invisible because the palette has already hidden (`CommandPaletteView.java:292-308`); story 336's spine makes it *visible*, but the copy should name the failed command.

Finally, the story-313 bug class — the zero-button `DawgDialog<Void>` host — shipped **twice** through review (the wizard and `PluginInstallPanel.java:108-115`), because the only dialog conformance gate in the tree (`EveryDialogConformsTest.java:43-50`, story 276) checks that dialogs *extend* `DawgDialog`, not that they can be *dismissed*. Nothing prevents a third instance next month.

## Goals

- Constructor-inject the real toast-backed sink (the `MainController.java:2208-2215` shape) into `DefaultAudioEngineController`: the 2-arg convenience constructor is removed or demoted to test scope; production passes the sink **and** a project-scoped `IncompleteTakeStore` directory (the OS-temp default at `DefaultAudioEngineController.java:148-152` dies with it). All eight device/format messages become visible with no other change (book §4.5, §2.7). *(As landed by story 327, per the note above: the 2-arg constructor is gone, production passes the sink, and the controller holds no `IncompleteTakeStore` — the registry is project-rooted in `RecordCoordinator`; what remains here is the sink's discipline and the app-wide injection.)*
- `MixerView` receives the sink at construction **and again on project rebuild**, so the story-215 cue-bus validation (`MixerView.java:898-899`) finally runs on load and device change and surfaces its warning.
- Keybinding-conflict rollback-and-surface in `applyKeyBindings`: validate the pending set against a snapshot before mutating (never clear-all-then-throw-midway — book §9.13); on conflict, prior bindings are fully restored, the remaining settings apply steps still run, and `KeyBindingManager`'s own message is surfaced naming the conflicting keys.
- Palette-failure copy names the failed command (the generic spine from story 336 already catches it; this story supplies the specific surface).
- **Conformance gate 1 — dialog dismissibility** (book §6.3): a test in the `EveryDialogConformsTest` idiom discovers every concrete `DawgDialog` subclass and every zero-argument host construction site, and asserts each constructed pane carries at least one cancel-data `ButtonType` (hidden allowed) *or* sits on an explicit, justified allowlist that must stay empty of `Void`-result hosts. The gate fails on the *construction*, so the next zero-button `Dialog<Void>` cannot pass CI regardless of which surface hosts it — the story-313 bug class becomes structurally extinct.
- **Conformance gate 2 — no noop in production** (book §6.3): a source/bytecode scan of `daw-app` main asserting `NotificationManager.noop()` is referenced only from test scope and explicit headless composition roots; with the defaulting constructor gone, the §1.5 class becomes unrepresentable.
- Notification discipline per book §5.4: levels fit severity, fingerprint rate limiting (≤1 toast per ~30 s window, count carried on re-show), history completeness, messages name the device/bus/setting — never a bare exception class — and actions (Restart engine / Open Audio Settings / Open Log Folder) attach where possible.
- **Sequencing is deliberate and load-bearing**: this story lands **before** story 338 (Engine Health). 338's watchdog drives the controller's `notify()` calls — noop until this story lands — so injecting first means the first DEVICE_LOST the watchdog ever raises is visible (book §8 stage order: 313, 336, 337, **339**, 338, 340).

## Goals — Tests

- Gate 1 (dismissibility) passes on the current tree and **fails under mutation**: reintroducing a zero-button `DawgDialog<Void>` host anywhere in main source fails the test.
- Gate 1 covers every `Alert` that daw-app main constructs as well (story 333's known limit on its close prompts): story 333's close prompts, reached through `ProjectClosePrompts` (the unsaved-changes prompt is built in `ProjectLifecycleController.askAboutUnsavedChanges`) — the recording confirmation, the unsaved-changes prompt and the “Project Taken Over” dialog — pass it because each closes by Escape and by its window's close box with its safe answer, under JavaFX's dialog closing rules (one button, or a button with cancel data), and removing that answer from any of them fails the gate.
- Gate 2 (no-noop) passes and fails under mutation: a production-scope `NotificationManager.noop()` reference fails the scan.
- An end-to-end device-loss test: a simulated unplug via the mock backend produces the visible device-lost toast through the injected sink — the message text is the controller's existing copy, now surfaced.
- A take-store scoping test — *as landed by story 327 the controller holds no `IncompleteTakeStore`; the equivalent pins are `IncompleteTakeStoreTest.aTakeOutsideTheProjectsTakesDirectoryIsRefused` (over `IncompleteTakeStore.requireUnderTakes`) and `RescuedTakeRegistryRoleScanTest.theEngineControllerDoesNotReferenceTheStore`; nothing remains for this story to write here.*
- A cue-validation test: after injection, a cue bus targeting a missing hardware output pair produces the story-215 warning on refresh/load; with a valid pair, no warning.
- A keybinding-conflict test: applying a conflicting pending pair leaves every prior binding intact (nothing partially cleared), completes the remaining apply steps, and surfaces the conflict message naming the keys.
- A palette-failure test: a throwing palette handler yields a visible failure naming the command.

## Non-Goals

- **The exception spine and log sink** — story 336 (Stage 2, prerequisite): this story's surfaces assume the funnel and file log exist.
- **RT callback guards, the health record, and pulse isolation** — story 337 (Stage 3).
- **The watchdog, xrun counter, engine-state cell, and clock surfaces** — story 338 (Stage 5), which is deliberately sequenced *after* this story so its first warnings arrive through a provably non-noop sink.
- **The wizard and install-panel fixes themselves** — story 313 (Stage 1) owns the pattern and the host-driving wizard test; this story's gate 1 generalises it so the class can never return.
- **Live keybinding re-registration** (rebinds applying without restart, the two-`KeyBindingManager` split) and **palette coverage of menu-only commands** — story 344 (`INTERACTION_COMPLETENESS_DESIGN_BOOK.md`); this story owns only the conflict rollback-and-surface.
- **Feeding `IncompleteTakeStore` and device-loss detection** — story 327 (`RECORDING_RELIABILITY_DESIGN_BOOK.md`); story 327 re-rooted the registry and wired the toast sink that makes the reaction chain's messages visible; this story gives those messages levels, rate limiting and actions through the injected manager, and does not produce device events or captured audio.
- **Cue buses actually carrying audio** — existing story 135 (`AUDIO_ENGINE_WIRING_DESIGN_BOOK.md` territory); this story wires only the routing-validity warning.
- **The startup audio-config failure surface** (book §5.1 row 14) — story 317 (`AUDIO_ENGINE_WIRING_DESIGN_BOOK.md`) owns honest engine state on stream-open failure; once the sink is injected, its ERROR toast rides the channel this story provides.

## Technical Notes

- Implements **Stage 4 — Production Notification Injection and Dialog-Dismissibility Conformance** of `docs/design/FAILURE_SURFACING_DESIGN_BOOK.md` (§8). The behavioural contracts bound here: §4.5 (injection), §6.3 gates 1-2, §5.4 (notification discipline), §2.7 (sinks are injected, never defaulted), §5.1 row 9 (the eight messages), row 13 (keybinding conflict).
- Files to touch: `DefaultAudioEngineController.java` (`:148-152` constructor surgery; the eight notify sites at `:705/:735/:744/:820/:842/:969/:979/:1225` are unchanged — they start working), `MainController.java` (`:806` construction site passes the real sink; `:2208-2215` is the sink shape to reuse), `NotificationManager.java` (`:30-32` `noop()` stays, test/headless-scope only), `MixerView.java` (`:784` injection, `:898-899` null guard becomes unreachable-dead and is simplified), `SettingsDialog.java` (`:2163-2192` snapshot-validate-rollback; caller `:1520`), `KeyBindingManager.java` (`:96-103` message reused), `CommandPaletteView.java` (`:292-308` named copy), new conformance tests beside `EveryDialogConformsTest`.
- Injection style follows the repo's established seam conventions: required constructor dependencies and live suppliers over ambient singletons/service locators — the noop bug survived precisely because a silent default meant nothing forced the composition root to decide (book §4.5).
- The two gates extend proven in-tree idioms: `EveryDialogConformsTest` (story 276) for dialog discovery, and the ASIO bytecode/source-scan sentinel style (`RealTimeSafeContractTest`) for the no-noop scan (book §6.3).
- Rate limiting reuses the track-budget ~30 s precedent (book §5.4); every rate-limited toast still enters the story-273 history.
- Cross-refs: story **313** (Stage 1 pattern this gate generalises), **336** (Stage 2 spine), **337** (Stage 3), **338** (Stage 5 — depends on this story's sink), **327** (take-store feeding + device-event production), **344** (live rebinding, palette coverage), **215** (cue validation origin), **214** (the hot-plug reaction chain whose messages are among the eight), **276** (conformance idiom), **273** (notification history), **044** (the notification surface itself).

## Note from Story 337

- **`RecordingPipeline`'s warning sink is the capture path's surface, not story 337's channel.** Story 337 left the capture ring's overflow and truncation counts and the flush thread's write failures where they were (its ruling E47): `CaptureRing`'s producer-only counters are read by the `capture-flush` thread, which reports through `RecordingPipeline.setWarningSink`, and copying them into the audio health record would give one gap two channels and two surfaces. Making that sink's warnings visible is this story's injection.
- **What that sink shows today.** `RecordCoordinator` sets it to a WARNING on the notification bar that shows only while that take is still current and its state is `PREPARING`, `COUNT_IN` or `RECORDING` (`pipeline.setWarningSink(message -> postFx(() -> { … notificationBar.show(NotificationLevel.WARNING, message); }))`). A warning the flush thread raises in any other state, `FINALIZING` included, is neither shown nor logged: the lambda does nothing, and `CaptureFlushService.warn` logs a warning only when the sink itself throws.
- **A required sink with an explicit log-only constant is now in the tree.** `DefaultEventBus` requires a `SubscriberFailureSink` at build time (`DefaultEventBus.builder(SubscriberFailureSink)`, `new DefaultEventBus(SubscriberFailureSink)`); `DawApplication` passes `FailureFunnel.busFailureSink()`, and tests and headless tools pass `SubscriberFailureSink.LOG_ONLY` explicitly (ruling E37; book §2.7). The production `FxDispatcher` is built on `FailureFunnel.pulseFailureSink()`; its no-argument constructor rethrows the frame's first failure after the whole frame instead of swallowing it (ruling E32).
- **A source that dies mid-take is warned with a routing mismatch's sentence.** Since story 337's code review round an input halt fails the stream's input publisher (its rulings E83 and E84), so story 326's terminal-input path flags each armed track of that source in the take manifest (`TakeManifest.RoutingFlag`) and warns once through `CaptureFlushService.flagUnavailable`, whose sentence "Track '…', device '…': … exceeds 0 opened input channels; this track captures silence" was written for a routing mismatch at open. For a source that died mid-take, the warning this story makes visible should say that the input stopped delivering audio (story 337, ruling E85).
- **The funnel's vocabulary for this story's surfaces.** `FailureFact.Severity.WARNING` maps to a WARNING toast and a WARNING log record, and a notice can carry a caller-supplied action (`NoticeAction`; `FailureFunnel.openLogFolderNotice()` is the Open Log Folder one) (ruling E43).

## Note from Story 338

- **Story 338 was built before this story**, by its manager's decision, the reverse of the order this story's last Goal sets: since story 327 the engine controller's notices reach the window's notification bar through `MainController`'s sink, so the first DEVICE_LOST the watchdog raises is visible without this story. That sink is now an object that shows a notice at WARNING, with an action when it has one, and at INFO for `notifyInformation`. Levels, rate limiting and the app-wide injection stay this story's.
- **`NotificationManager` has two new default methods**: `notify(String message, String actionLabel, Runnable action)`, which the controller uses for the Reconnect of a device loss, and `notifyInformation(String message)`, used for an external clock that locked again (story 338, rulings E6 and E110). Both fall back to `notify(message)`.
- **The controller's device messages this story's Motivation quotes have changed**: the removal reads "Audio device disconnected — playback stopped" (ruling E67); "Audio device reconnected but reopen failed: …" is now "`<name>` was reconnected but could not be reopened: `<reason>`. Choose Reconnect, or choose another device in Audio Settings.", with one of four fixed reasons and the engine's message in the log only (rulings E112 and E129); and a stall and a failed reset reopen have notices of their own, with Reconnect (rulings E4 and E113).
- **The per-track warning that story 337 handed to this story is done.** An input that stops delivering, or never delivers, is warned "Track 'T': input from 'D' stopped delivering audio at m:ss.s into the take; the track records silence from there." or "… delivered no audio; the track records silence."; `CaptureFlushService.flagUnavailable`'s routing-mismatch sentence is now used only for a route that is too narrow (rulings E14 and E54). The warning sink's visibility stays this story's, apart from one change in PR #994's second review of story 338: a warning the capture thread gives once its take has stopped recording or counting in, from its final sweep and its seal, is no longer dropped but held for the take's report and shown on the notification bar after it, or kept in the Notifications history only after an error report or a device loss that ended the take, so the note from story 337 above on what that sink shows no longer holds for those warnings (story 338, rulings E284 and E299).
- **Notices that still put an engine message or the placeholder device name in front of the person** are listed in future story [471](future/471-no-notice-shows-an-engine-message-a-class-name-or-the-placeholder-device.md); this story's rule that messages name the device and never a bare exception class covers them.

## Resolution

**What the owner can now do, and how to check it by hand** (owner-only: each starts the application; 1 to 3 need ASIO):
1. Engine notices come at a level that fits, with an action (R1). Play through the interface and unplug it: an ERROR
   "<Interface> stopped responding — audio stopped. Check that it is connected and powered, then choose Reconnect."
   with Reconnect (a driver that reports the unplug as a reset gives "<Interface> asked to be reset and could not be
   reopened — audio stopped. …", also with Reconnect). Plug it in, choose Reconnect: a SUCCESS "<Interface> is
   responding again. Press Play to continue." (The removal and return notices need device reports: Known limits.)
2. A repeat is held back (R3, R4). Change the buffer size in the ASIO driver's control panel and close it, three times,
   the second within 30 s of the first and the third over 30 s after the first: "Audio engine reconfigured" shows once,
   the second only in the log, the third as "Audio engine reconfigured. It has happened 3 times since HH:MM:SS." Another
   notice in between restarts the count.
3. Cue buses are checked (R8 to R10). With the Mixer open, apply an ASIO device that lacks a cue bus's output pair: one
   WARNING "Cue bus '<name>' was on output pair N; current device has M pairs — bus disabled", the strip greyed, its
   master fader disabled, a tooltip saying why. Apply a device that has the pair: the strip is normal and its output
   picker lists that device's pairs. Apply the smaller device again: the warning comes back.
4. Settings no longer wipes the shortcuts. To store a conflict as an upgrade can, close the application and, with Toggle
   Loop Record on its default Shift+L, add the string value `keybinding./T/O/G/G/L/E_/P/O/S/T_/R/O/L/L` = `/Shift+/L`
   under `HKEY_CURRENT_USER\Software\JavaSoft\Prefs\com\benesquivelmusic\daw\app\ui\keybindings` (the registry form
   of `keybinding.TOGGLE_POST_ROLL=Shift+L`). Change another setting and Apply: it applies, no shortcut changes, and
   both rows turn red, Toggle Post-Roll's with "Shift+L is already assigned to Toggle Loop Record. Change or clear one
   of the two shortcuts." A profile import (General > Reset & profiles > Settings profile…) ends with "N settings were
   read from the file, but not all could be applied. Close this sheet: the settings marked in red say why." Clear one
   of the two shortcuts and Apply: the set is written.
5. A command-palette command that fails gives "“<Command>” stopped because of an internal error: <reason>. Check
   whether it took effect." and is not added to Recent (no command fails on purpose; a test covers it).
6. Every dialog can be closed. The Render Queue's saved-jobs prompt (no Escape, no close box; all three buttons deleted
   the list its text said two kept) is a notice with OK. No window adds a job yet, so write the file
   `%USERPROFILE%\.daw\render-queue.json` as `{"version": 1, "jobs": [{"jobId": "a", "phase": "QUEUED"}]}`, start,
   and choose File > Render Queue…: "Found 1 job(s) from previous session", "These jobs could not be resumed: a job's
   render settings are not saved with the queue. They have been removed from the list." Escape, Enter and the close
   box close it; the file is gone.

**What was built.**
- *Notifications.* `NotificationBarSink` (new) is the window's one `NotificationManager`: `MainController` builds it
  once (`windowNotifications`) and passes it by constructor to `DefaultAudioEngineController`, `ClockStatusIndicator`,
  `TrackBudgetUiBinding` and both `MixerView` constructions (`ViewNavigationController.Host.notifications()`). It
  posts each notice to the FX thread, reads the bar there, shows the level and action it is given and holds repeats
  back (R3, R4). `NotificationManager` gained three defaults (`notify` with a level, with a level and an action, and
  `notifyWithAudioSettings`). The controller's notices follow R1, R2, R6 and R16a. The two-argument
  `MainController.applyStartupAudioSettings`, which dropped every message, is deleted. `RecordCoordinator` logs the
  capture warnings it dropped (R11), and its `lossEndedOnAnotherDeviceMessage` follows R16b.
- *Mixer.* `MixerView`'s hosted constructor takes the sink and `setNotificationManager` is gone; the shorter,
  test-only constructors pass a log-only sink. `refresh()` always runs `validateCueBusesAgainstDevice` (R9, R10), and
  `MainController`'s post-reconfigure callback refreshes the mixer (R8).
- *Shortcuts.* `KeyBindingManager.replaceAllBindings` and its record `BindingConflict` check the whole set and write
  nothing on a conflict; `SettingsDialog.applyKeyBindings` rejects both rows of each pair (bundle key
  `settings.reject.keybinding.conflict`); `SettingsProfileSheet` shows `settings.profile.importedNotAllApplied`.
- *Palette.* `DeclaredSubject.paletteCommand` and `runGuarded`, on which `guard` is built; `CommandPaletteView`'s
  `executeSelected` reports once through the funnel and drops its WARNING (story 336's limit "Palette double logging").
- *Dialogs.* `DialogDismissibility.isDismissible` (JavaFX's closing rule); `DawgDialog` adds a hidden Cancel when it
  shows if that rule says no, and logs a WARNING naming the dialog; `SavedRenderQueuePrompt` (new) and
  `MainController.clearSavedRenderJobsAndSaySo` replace `promptResumeRetryClear` (R14).
- *Tests.* Gates: the source scans `NoNoopNotificationManagerInProductionTest` and `EveryRawDialogCanBeClosedTest`
  (`CLOSES_UNSEEN` empty), and a button-less `DawgDialog<Void>` in `DialogDismissibilityTest`. New:
  `NotificationBarSinkTest`, `DeviceLossNoticeReachesTheBarTest`, `KeyBindingConflictOnApplyTest` (tagged slow),
  `ProfileImportOverAStoredShortcutConflictTest`, `SavedRenderQueuePromptTest`; cases added to `KeyBindingManagerTest`,
  `DefaultAudioEngineControllerTest`, `MixerViewCueBusOutputPickerTest`; `CommandPaletteFailureIsVisibleTest` rewritten.

**What differs from the story text.**
- The lead goal had landed with stories 327 and 338; this story put one class in place of `MainController`'s two
  ad-hoc sinks and gave it levels, actions and the repeat rule. The sequencing goal is moot: story 338 landed first.
- Gate 1 does not fail CI on a zero-button `DawgDialog` host: the base class makes it closable when it shows; raw
  dialogs, story 333's close prompts among them, are held by a source scan, and no new test drives those prompts.
  "Fails under mutation" is met by fixture checks inside both scan tests.
- The conflict that can occur is a stored one, as a row refuses a conflicting key when it is typed. Nothing is written
  on a conflict, so nothing is restored; the rows show the dialog's own sentence, not `KeyBindingManager`'s.
- Rate limiting follows R3 and R4, not one toast per 30 s per fingerprint with every repeat in the history. The goal
  "messages name the device/bus/setting" stays with future story 471. The cue check needs a channel list (ASIO only).
- Beyond the story: the render-queue prompt is replaced (the one dialog that could not be closed, its text false); the
  coordinator's "did not return" sentence is corrected (R16b); the profile sheet no longer says "imported and applied"
  over a rejected setting; the capture warnings the coordinator dropped go to the log (story 337's note).

**Rulings** (studio engineer; R12 withdrawn, replaced by R14). R1, with the ruling's numbers (13 is the reset's
failed reopen; "Audio Settings" is the Open Audio Settings action; texts unchanged but 7 and 12; no Restart on a loss):

| Level, action | Notices |
|---|---|
| ERROR, Audio Settings | 1 output not started; 2 config not applied; 3 disconnected; 11 reconfig failed; 16 refused |
| ERROR, Reconnect | 4 stopped responding; 6 back, not reopened; 8 Reconnect not started; 10, 13 not reopened |
| WARNING, Audio Settings | 5 another device arrived; 14 driver moved to N kHz, SRC inserted; 17 backend fallback |
| WARNING, no action | 18 PortAudio unavailable; clock unlocked; track CPU budget; cue bus (R7) |
| SUCCESS, no action | 7 lost device returned (R6); 9 responding again |
| INFO, no action | 15 audio engine reconfigured; clock locked again |

- R2: "Reconfiguring audio engine…" is a log line at INFO, never a notice or a history entry.
- R3: a repeat is held back only while it is the bar's last notice (any producer) and under 30 s old; an ERROR never.
- R4: a held-back repeat goes to the log, not the history; the re-show counts every occurrence since its first showing.
- R5: a flapping interface or clock shows every change; repeated driver resets show one notice, then the count.
- R6: a return with nothing rescued: "<Device> reconnected. Press Play to continue." (SUCCESS); after a rescue the
  controller says nothing and the coordinator's "<Device> reconnected. Tracks are still armed; press Record to
  continue." stands.
- R7: the cue-bus warning and its tooltip stay, at WARNING with no action.
- R8: the cue check runs again on the post-reconfigure refresh.
- R9: with no device open or no channel list, no bus is disabled, and the buses already warned stay warned.
- R10: no warning without a channel list, no startup mechanism; a bus valid again and then stale warns again.
- R11: a capture warning of a retired coordinator or of an abandoned or cancelled start goes to the log at WARNING,
  naming the track and the take directory (as built: see Known limits).
- R13: a notice raised before the bar exists is logged only, as long as no notice the person sees today is lost.
- R14: the saved render list is deleted before its notice shows (check 6); one OK.
- R15: a return before the loss's FX turn may give the controller's and the coordinator's sentence: a Known limit.
- R16a: no rescue, other device: "Audio is now on <current>; <lost> could not be reopened. …" (WARNING, Audio Settings).
- R16b: a rescue, other device: "Audio is now on <current>, not on <lost>. Tracks are still armed; …" (INFO).
- Manager: one sink class for the window, passed by constructor, with no setter and no default.
- Manager: the repeat rule is keyed on what the bar last showed, not on a window per text.
- Manager: `MixerView`'s shorter constructors write the cue-bus warning to the log instead of dropping it.
- Manager: `DawgDialog` repairs an unclosable dialog when it shows, with a WARNING, instead of a test failing on it.
- Manager: a raw dialog that sets its own buttons, or starts with none, names a cancel-capable one; no allowlist entry.
- Manager: a stored conflict rejects both rows and blocks only the shortcut write; the rest of the Apply runs.

**Known limits.**
- *Notifications.* Escape does not reach a dialog whose Cancel is hidden (future story 414); notices that show an engine
  message or do not name the device remain (471); notices 3, 5, 6 and 7 wait for device reports (461); until then an
  unplug whose reset reopens on another backend's default output shows only "Audio engine reconfigured", with the audio
  on that output (461). A notice raised before the bar exists is logged only; of two notices within milliseconds the
  first shows briefly; the history can fill up while an interface or a clock flaps (R5, R13). An ERROR with Reconnect
  fades after the 5 s of any notice; the Engine cell keeps the loss and offers Reconnect. The CPU budget notice keeps
  its own 30 s throttle, dropping repeats uncounted; direct bar notices are not held back. A held-back repeat that never
  comes back is in the log only; a repeat the person causes within 30 s (a second Apply that falls back again) gets no
  notice; the clock's "lost and locked again" with the same count is held back too. Capture warnings get no levels and
  no rate limit; a dropped one's log line names its take directory when it is known, and its track only if the warning's
  text does. A device back before the loss's FX turn ran gives "… Press Play to continue." beside "… press Record to
  continue." (R15); the take is rescued as usual. The take-rescued query is read on the device-event thread at the
  return. `RecordCoordinator.onLostDeviceReturned` still logs that the lost device "did not return" in R16b's case. Only
  source-text pins (`FailureSpineWiringSourceTest`, `ExitWiringSourceTest`) show `MainController` passes the sink.
- *Mixer.* Every backend but ASIO reports no output channel list, so a stranded cue bus is not flagged there; the check
  trusts the list and judges "no device" by it; a device that opens after the mixer is built, with no refresh after it,
  is checked at the next refresh (R10). No cue bus carries audio to hardware yet (story 135): the check flags the
  routing only. The post-reconfigure refresh rebuilds every strip, cutting off a fader drag or an open mixer menu.
- *Shortcuts.* While a stored conflict stands, OK does not close Settings (Cancel does), every Apply opens the
  shortcuts page, and an edit of another shortcut is not applied; with three actions on one key a row names one other.
- A stored conflict is not resolved when shortcuts load, its key runs only one of the two actions, and the first-run
  wizard's Finish says nothing of it (future story 493).
- A profile import that permutes the current bindings is reverted row by row and still says "imported and applied".
- *Dialogs.* A repaired `DawgDialog` hands `ButtonType.CANCEL` to its result converter (with a typed result and no
  converter the caller gets a `ClassCastException`) and loses hand-set default and cancel flags; none reaches it yet.
  The scan reads source text: it misses a button list built in another member or file, passes a cancel name not in the
  list, and flags a one-button list a site sets itself (its class comment lists the rest). No test presses Escape on the
  unsaved-changes prompt or the "Project Taken Over" dialog, only their close box; the recording confirmation is driven
  by Enter, Escape and the close box. A failed delete of the saved render list is logged; the notice still shows (R14).

## Verification

On this Windows machine, unpiped, one process at a time, after the last code change:
- Run A: `mvn -B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false
  -Dtest=<66 classes>`, the 26 test classes the story adds or changes and 40 unchanged neighbours of the touched
  classes. Exit 0, BUILD SUCCESS, 02:40 min, finished 2026-11-27 22:07:25: daw-app 809 tests in 66 classes,
  0 failures, 0 errors, 0 skipped; no other module had a matching class.
- Run B (the story changes `RecordCoordinator.java`, `TransportController.java` and daw-core's recording package,
  which `CONTRIBUTING.md` lists): the same command over the 11 slow classes the project's `git grep` lists for a
  Windows-only path. Exit 0, BUILD SUCCESS, 01:10 min, finished 22:08:55: daw-sdk 21 tests (2 skipped, the
  `AsioFormatChangeShimTest` cases that need `asioshim.dll`), daw-core 176 (10 skipped), daw-app 39; 0 failures and
  0 errors in each.
- Times: the new test classes took 0.004 to 0.824 s in Run A; `KeyBindingConflictOnApplyTest` took 0.51 s there and
  2.64 s in a check run at 22:03, so it carries `@Tag("slow")`. No new class comes near 5 s.

Not run: a local full run, as the story changes no pom, CMake, surefire setup or shared test helper and CI runs the
suite; a WSL run, as no new or changed test branches on the OS; an owner-only test: nothing started the application,
used an ASIO driver or device, or rewrote a golden (the ASIO integration tests skipped without `asioshim.dll`).

Not verified: whether SRC is really inserted when "Driver moved to <N>kHz — SRC inserted at device boundary." says so;
whether a Settings Apply while the device is lost works, which the Open Audio Settings of notices 3 and 5 relies on;
what a real driver does at an unplug (a stalled callback or a reset request) and at the device's return.

Left for the owner: the one commit; the push and the CI run on the PR (`ci.yml` on `ubuntu-latest`; the
windows-asioshim lane skips without its secret); the by-hand checks 1 to 6 above.
