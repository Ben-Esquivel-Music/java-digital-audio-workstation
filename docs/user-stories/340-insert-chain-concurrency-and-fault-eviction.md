---
title: "Insert-Chain Concurrency and Fault Eviction"
labels: ["bug", "error-handling", "mixer", "plugins", "real-time", "reliability"]
---

# Insert-Chain Concurrency and Fault Eviction

## Motivation

The one place where plugins actually process audio — the mixer insert chain — has three compounding faults on the hot path:

- **UI edits race the audio thread.** `EffectsChain` stores its processors in a plain `ArrayList` (`EffectsChain.java:21`); `process()` iterates it with `size()`/`get(i)` on the audio thread and falls back to **allocating a temp buffer on the RT thread** when the chain grew past its pre-allocated intermediates (`:139-152`, allocation at `:147`). Meanwhile `MixerChannel.rebuildEffectsChain()` (`MixerChannel.java:574-594`) **empties and re-adds the whole chain in place**, called synchronously from FX-thread handlers for add/remove/reorder/bypass (`InsertEffectRack.java:510-536`, `MixerChannel.java:535-538`). A callback landing mid-rebuild sees a partially built chain or an inconsistent `ArrayList` — during recording.
- **A faulting plugin never leaves the live chain, and the UI says otherwise.** `PluginInvocationSupervisor.handleFault` flips the slot's bypass flag and enqueues a fault event — nothing rebuilds the chain (`PluginInvocationSupervisor.java:445-457`; the flag is a bare field write with no listener) — so the supervised wrapper keeps invoking the throwing delegate every block, constructing and swallowing an exception per buffer on the RT thread. The fault toast then claims "Plugin X was bypassed due to an error" (`PluginFaultUiController.java:97-101`) — untrue of the running chain. "Clear quarantine" calls the by-id `reenable(String)` overload that clears the quarantine map and, by documented design, un-bypasses **no slot** (`:186-190`; the slot-specific overload at `:167` has no UI caller), then disables itself (`PluginFaultLogDialog.java:156-161`) — acknowledgement theatre.
- **Refresh disposes plugins the audio thread still runs.** `MixerView.refresh()` disposes every `InsertEffectRack` to prevent listener leaks (`MixerView.java:812-815`), and `InsertEffectRack.dispose()` disposes all tracked external-plugin resources — calling the plugin's own `dispose()` and **closing its `URLClassLoader`** (`InsertEffectRack.java:234-243`, `:694-700`) — while the channel's live `EffectsChain` still references that plugin's processor. The audio thread goes on invoking a disposed plugin whose classloader is closed. Relatedly, plugin install loads and constructs arbitrary third-party classes **on the FX thread** (`PluginInstallPanel.java:166-174` → `ExternalPluginLoader.java:105`); only the inspection scan was moved off-thread (`PluginJarScanner.java:146`).

For a studio engineer: editing an insert during a take is an audible gamble on `ArrayList` timing, any mixer refresh can pull a live external plugin out from under the render thread mid-recording, and after a plugin fault the DAW tells a comforting lie while burning an exception per buffer on the RT thread. No one should track a session with a third-party insert in the chain until this lands.

## Goals

- **Copy-on-write chain.** `EffectsChain` publishes an immutable processor-array snapshot through a volatile reference; the audio thread reads the reference **once per block** and iterates the captured array (the repo's established RT observer pattern — snapshot array read once, never collection iteration). Mutations build the next array *off* the RT path — with its intermediate buffers fully pre-allocated — and swap atomically. The `:147` on-RT allocation fallback is deleted; a snapshot is never published without its buffers. `rebuildEffectsChain()`'s rebuild-in-place becomes build-then-swap.
- **Dispose after quiesce.** Retiring a snapshot (chain edit, mixer refresh, plugin eviction) does not dispose the outgoing processors immediately. The RT side publishes the generation of the snapshot it last processed (one atomic store per block, piggybacked on the story-337 health record); disposal of a retired snapshot's resources — including external-plugin `dispose()` and classloader close — waits on a background thread until the RT generation has passed it. `MixerView.refresh()` stops disposing rack resources the live chain still references; rack UI teardown and processor teardown become separate lifecycles.
- **Real eviction, truthful copy.** A supervised fault routes through the owning channel: bypass flag set *and* a new snapshot built without the faulted slot and swapped off-RT, so the throwing delegate genuinely stops being invoked. The fault event carries the slot identity; "Clear quarantine" uses the slot-specific reenable (`PluginInvocationSupervisor.java:167`) and rebuilds, so re-enable is real. Toast copy tells the truth in both directions (book §5.5): "bypassed" only once the swap happened, "re-enabled" only when it did; the id-only reenable route is retired (the UI always has the slot).
- **Plugin install off the FX thread.** Class loading and third-party construction move onto the existing off-FX scan thread (`PluginJarScanner.java:146` is the precedent), marshalling only the finished registration back to FX.

## Goals — Tests

- **Concurrency stress test:** chain edits (add/remove/reorder/bypass) hammered during active mock streaming complete with zero exceptions and zero RT allocations (sentinel-checked); the audio thread only ever observes complete snapshots — never a partially built chain.
- **RT purity sentinel:** the snapshot read path takes no lock, allocates nothing, and never iterates a mutable collection; the `:147` allocation fallback no longer exists (every published snapshot carries pre-allocated intermediates for its size).
- **Quiesce test:** an external plugin's `dispose()` and classloader close run only after the RT generation passes the snapshot's retirement; a `MixerView.refresh()` during streaming never disposes an in-graph processor, and the audio thread never invokes a disposed plugin.
- **Eviction test:** after a supervised fault, the faulted delegate is invoked **zero** times on subsequent blocks; after a slot-specific re-enable, it is invoked again; the id-only reenable overload has no remaining UI caller.
- **Truthful-copy test:** the "bypassed" toast fires only after the eviction swap is live, and "re-enabled" only after the rebuild swap — asserted against chain reality per book §5.5, in both transitions.
- **Install-threading test:** installing a plugin performs class loading and construction off the FX thread (FX thread receives only the marshalled registration); a plugin whose constructor blocks or throws never freezes or kills the UI.

## Non-Goals

- The RT health record itself — **story 337** (prerequisite; the RT-generation store piggybacks on it).
- One plugin world — menu editors joining the insert graph, editor Bypass toggling the live chain, `PluginParameterStore.drainToAudio`'s production caller — **story 320** (`AUDIO_ENGINE_WIRING_DESIGN_BOOK.md`); this story is its precondition, since live editors multiply chain-edit frequency.
- Insert persistence round-trip (third-party/CLAP inserts surviving project reload) — **story 334** (`PERSISTENCE_INTEGRITY_DESIGN_BOOK.md`).
- The master-bus insert chain and its surface — **story 321**.
- Mixer strip visual truth (snapshot-recall stale strips, mute/arm seeding, fake insert icons) — **story 322**.
- Editor-side fault badges and bypass/fault display — `PLUGIN_VIEW_DESIGN_BOOK.md` (its surfaces bind to the snapshot truth this story creates, not the flag).
- The plugin-fault *supervision* machinery (catch-classify-publish, quarantine counting, fault log) — landed in existing story **128**; this story delivers only the eviction half it left fictional.

## Technical Notes

- Implements **Stage 6 — Insert-Chain Concurrency and Fault Eviction** of `docs/design/FAILURE_SURFACING_DESIGN_BOOK.md` (§4.7 architecture, §5.5 fault-eviction truth table, §6.1 threading rules). Final stage of Book 4's dependency order (313, 336, 337, 339, 338, **340**).
- Files: `daw-core/.../core/audio/EffectsChain.java` (`:21`, `:139-152`, `:147`), `daw-core/.../core/mixer/MixerChannel.java` (`:574-594` build-then-swap; `:535-538` edit entry), `daw-app/.../ui/InsertEffectRack.java` (`:510-536` handlers; `:234-243`, `:694-700` disposal split), `daw-app/.../ui/MixerView.java` (`:812-815`), `daw-core/.../core/plugin/PluginInvocationSupervisor.java` (`:445-457` fault routing, `:167` slot reenable, `:186-190` retired id route), `daw-app/.../ui/PluginFaultUiController.java` (`:97-101` copy), `daw-app/.../ui/PluginFaultLogDialog.java` (`:156-161`), `daw-app/.../ui/plugin/PluginInstallPanel.java` (`:166-174`), `daw-core/.../core/plugin/ExternalPluginLoader.java` (`:105`), `daw-app/.../ui/plugin/PluginJarScanner.java` (`:146` threading precedent).
- Why COW and not a lock (book §4.7): the audio thread may never block on a UI edit — a held lock during rebuild is a guaranteed dropout — and the UI must never fail an edit because audio is running. The volatile-snapshot read is wait-free, costs one load per block, and makes "what the audio thread sees" a single well-defined object.
- Completes the eviction half of existing story **128 — Crash-Safe Audio Thread Isolation** (the supervision half landed). Cross-references: **337** (health record / RT generation), **320** (unblocked by this story), **322** (mixer surface truth), **334** (insert persistence), **313**/**339** (the install panel's dialog dismissibility and the conformance gate are owned there — this story only re-threads its load path).
- Research backing: `research-daw` §3 (real-time audio — lock-free hand-off, snapshot iteration, dispose-after-quiesce discipline); SKILL `dawg-annotations-reflection` (`@RealTimeSafe` sentinel enforcement on the snapshot path).

## Note from Story 334

In the application, only the startup project's mixer is supervised. `MainController.initializePluginFaultIsolation` calls `project.getMixer().setPluginSupervisor(pluginSupervisor)` once. `MainController.replacePluginProject` installs every project opened or created later, and it does not install the supervisor, so that project's new `Mixer` never gets one. Every plugin insert of such a project runs unsupervised, whether it was reopened or added from the browser: a throw from its `process()` is not bypassed, not logged in the fault log and not notified. This was already so before story 334, but story 334 makes it common, because every reopened third-party insert is now a working plugin. Story 128's supervision and this story's eviction reach a real session only once every project the window installs is supervised. Test: after the window installs an opened project, a plugin in it whose `process()` throws is bypassed and evicted, and its fault is published once, as in the startup project. Future stories 416 and 432 rely on it.

On the audio thread, `InsertSlot.drainParametersToAudio` passes changed parameters to a plugin's own `setAutomatableParameter` and faults the slot only in `catch (RuntimeException | Error failure)`. Each render block drains the mixer's inserts through `Mixer.drainInsertParameters` before it mixes, and no caller between that drain and the engine's render pump catches anything: `MixerChannel.drainInsertParameters` and `AudioEngine.processBlock` have only `finally` blocks, and `Mixer.drainInsertParameters` and `RenderPipeline.renderBlock` add no guard. Any `Throwable` that is neither a `RuntimeException` nor an `Error` — a checked exception, which `setAutomatableParameter` does not declare — escapes: the insert is not bypassed, no fault is published, so this story's eviction never sees it, and the throw leaves the render block (a throw from `EffectsChain`'s own drain of its slots, when the mixer runs that chain as an `AudioWorkerPool` task, is swallowed by the pool instead). The engine's render pump catches only `RuntimeException`, so the throw ends the pump's thread, and audio output stays dead until the stream is stopped and reopened. The offline renderer drains through the same method, so there the throw leaves `RenderPipeline`'s offline block loop. The supervised `process()` has a narrower form of the same hole: wherever `PluginInvocationSupervisor`'s wrapper catches a plugin's throw (`process`, `processDouble`, `processSidechain`, `reset`), it catches only `Exception` and `Error`, so a `Throwable` that is neither (`new Throwable()`, for one) escapes it unfaulted. Widening these catches is plugin-fault supervision (catch-classify-publish), which this story's Non-Goals leave to story 128; story 128 has landed, and this story's eviction acts only on faults these catches report, so this story owns it. This was already so before story 334. A fix keeps the drain and the wrapper free of allocation and locks while nothing throws (the drain is `@RealTimeSafe`); on a fault, a supervised slot's drain reports through `supervisor.reportAudioFault`, as it does a `RuntimeException` today, and that report allocates and takes the fault queue's lock (`faultQueue.offer(new PendingFault(...))`) once per fault, as the wrapper's report of a `process()` fault does. Test: in a supervised mixer, a plugin whose `setAutomatableParameter` throws a `Throwable` that is neither a `RuntimeException` nor an `Error` (tested with a checked `Exception` and with a direct subclass of `Throwable`) while the slot drains its parameters on the audio thread, and a plugin whose `process()` throws a `Throwable` that is neither an `Exception` nor an `Error`, are each faulted (bypassed and evicted, the fault published once) as a `RuntimeException` from the same method is, and the render pump keeps running.

`PluginEditorSession.faultBanner` fills the editor's fault banner (`%s threw %s in %s().`) and `postFault` its posted fault text (`%s (%s)`) with `getClass().getSimpleName()` of the plugin's exception. That name is empty for an anonymous exception class, so neither text tells the engineer what the plugin threw, and reading it can throw, because a nested class's simple name loads the class that encloses it, which can fail once the plugin's class loader is closed. This was already so before story 334. Story 334 names an exception's class by one rule, `PluginResolution.FailedToLoad`'s private `className` (public through `FailedToLoad.of`, which first unwraps a `PluginLoadException`'s cause and an `InvocationTargetException`'s target): the simple name, or the full name when that is empty or cannot be read. The error texts story 334 builds through `PluginText.failureName` show the exception's message when it has one that is not blank and can be read, and use that rule otherwise; the editor's texts name the class, as the banner in `PLUGIN_VIEW_DESIGN_BOOK.md` §6.6 does, so they take the class rule alone. The editor's fault display stays with `PLUGIN_VIEW_DESIGN_BOOK.md` (Non-Goals); this story owns only the class name it shows, as part of truthful copy. Test: a plugin's exception whose class is anonymous, or whose simple name cannot be read, is named by its full class name in the editor's fault banner and posted fault text, and any other by its simple name, as `PluginResolution.FailedToLoad` names a class.

## Note from Story 337

- **The RT-generation slot goes on the render drive's lane.** Story 337 adds no generation field, because it would have no producer yet (its ruling E24). The slot is one more single-writer `volatile long` on the render drive's `AudioHealthLane`, the lane `EngineStreamPump` claims with `LaneRole.RENDER_DRIVE` from `AudioEngine.audioHealth()`, stored once per completed block by the pump after `processBlock` returns `true`. By then `AudioWorkerPool.invokeAll` has returned, so the store also covers the chains the workers ran. The record lives as long as the engine, while a lane is claimed each time a render pump starts (a stream open or a resume) and retired into the record when its pump stops (`AudioHealthRecord.retireLane`), so a reader that must stay monotonic across streams reads through the record, the way `renderDriveBeats()` folds retired lanes in.
- **CLAP faults bypass supervision.** `ClapPluginHost.process` records a caught throwable, or the plugin's own `CLAP_PROCESS_ERROR` report, as `audio.plugin` into the render thread's lane and passes the input through; `ClapInsertEffect.process` records and sets its own `faulted` flag. Neither reaches `PluginInvocationSupervisor`, so this story's eviction never sees a CLAP fault. Routing them into supervision is future story 451.
- **A failure notice names an effect from its declaration first.** Since story 337's code review round the drain names a failing effect in one order (`FailureComponentName`, its ruling E89): a plugin host's descriptor name, then the processor class's `@InsertEffect(displayName)` through `ProcessorRegistry.declaredDisplayName`, as the insert list shows it, then the class name in words, then the unnamed sentence. This story should prefer the slot's own name once a failure's subject can be mapped to its slot.
- **A supervised plugin's `Error` is logged on the drain thread.** `PluginInvocationSupervisor` logs a JVM-level `Error` at SEVERE on `plugin-fault-drain` when it drains the `PendingFault`, no longer on the render thread that caught it, with the same message (ruling E26). Supervised plugin faults stay on this story's channel and are not recorded in the audio health record.
- **The pump now survives the checked-throwable hole.** The Note from Story 334 describes a throwable that is neither a `RuntimeException` nor an `Error` escaping `InsertSlot.drainParametersToAudio` and the supervised wrapper and ending the render pump's thread. `EngineStreamPump.renderOneBlock` now catches `Throwable` and counts it as `audio.render` (ruling E9), pinned by `EngineStreamPumpTest.aSmuggledCheckedThrowableIsARenderFaultNotADeath`, and a throw on every block ends the drive honestly after one second instead of killing it. Only the slot-faulting half is left to this story: the insert is still not bypassed and no fault is published, and the offline block loop still sees the throw.

## Note from Story 338

Story 338 was built before story 339, by its manager's decision, so Book 4's order became 313, 336, 337, 338, 339, 340 rather than the one this story's Technical Notes give. Nothing in this story's scope changed: story 338 added no RT-generation slot, and the Failure Surfacing book's §5.3 RT-generation row still has no producer.

## Resolution

**What the owner can now do.** In any project, a third-party insert that throws on the audio thread no longer stops playback or recording, and a freeze whose insert throws during its render fails and names it. The repository ships no plugin that throws; build one against `daw-sdk` whose `process()` throws.

By-hand check (owner-only: it starts the application):
1. `mvn clean package -DskipTests`, then `& ".\daw-app\target\daw-runtime\bin\daw.bat"`.
2. Open or create a project, install the plugin (Plugins > Plugin Manager…), add it as a track's second insert, press Play: after at most one silent block the channel sounds on without it, and an ERROR toast reads `<plugin> (<channel> / Insert 2) was bypassed after an error.`
3. Its Open Fault Log, then Re-enable plugin: the next throw toasts `… — 2 errors from this plugin this session.`
4. Without the plugin, in an opened project: bypassing, un-bypassing, undoing and redoing a built-in insert and Tracks > Freeze Focused Track behave as before, with no toast.

**What was built.**
- *Supervision:* `MainController.superviseProjectPlugins` gives the startup project and every project `replacePluginProject` installs the window's supervisor.
- *Any `Throwable`:* caught by `InsertSlot.drainParametersToAudio`, the supervisor's wrapper and the `plugin-fault-drain` loop.
- *One state:* `InsertSlot` keeps bypass and fault as one enum `BypassState`; `setBypassed(false)` clears a fault. The parameter drain, `ReflectiveParameterBinder.apply` and `RenderPipeline`'s plugin-lane loop skip a faulted slot.
- *Re-enable:* `PluginInvocationSupervisor.reenable(InsertSlot)` resets a faulted slot's processor, then un-bypasses, rebuilds and publishes `PluginReenabled`; a throwing reset queues a `RESTART` fault instead. `MixerChannel.setInsertBypassed(i, false)` on a supervised faulted slot calls only `reenable`.
- *Naming:* `InsertLocation` (`InsertSlot.location()`) labels `<slot> (<channel> / Insert <n>)`, counting all inserts from 1. `PluginFault` gains `location`, `source` and `fatal`; `~/.daw/plugin-faults.log` lines gain `"slot"`, `"channel"`, `"insert"`, `"source"`.
- *Toasts and log:* `PluginFaultUiController` toasts an audio fault only while its slot is in its channel and faulted, a re-enable only while the slot is back, an editor's fault always (WARNING); `PluginFaultLogDialog` draws each row's button from the slot.
- *Freeze:* `EffectsChain.processOffline` and `InsertSlot.prepareParametersForOfflineRendering` rethrow anything as `InsertRenderException`; `TrackFreezeController` names the insert.
- *Editor texts and lock:* `PluginEditorSession` names classes by the now public `PluginResolution.FailedToLoad.className(Class<?>)`; the key `editor.frame.fault.bannerFormat.kept` serves the phases whose body is kept. `MixerChannel.prepareEffectsChain` is `synchronized`.

**What differs from the story text.**
- Stories 318, 320, 321 and 334 built the copy-on-write chain, build-then-swap, dispose-after-quiesce, the `MixerView.refresh()` split and the off-FX install load; existing tests cover their Goals — Tests: `EffectsChainTest`, `RealTimeSafeContractTest` (no mutable-collection clause, story 495), `PluginRetirementTest`, `AutomationRetirementTest`, `SidechainGraphContractTest`, `MixerRetiredChannelLifetimeTest`, `PluginGraphResourceLifecycleTest`, `PluginInstallThreadingTest`, `PluginInstallPanelHostTest`.
- No RT generation on the health record (M1); no quarantine (M3); "Clear quarantine" is Re-enable plugin (R4a, R4c).
- Added: R5's failing freeze, the toasts' Open Fault Log, the kept-body banner text, automation skipping a faulted slot.
- The Notes' tests: `InstalledProjectPluginsAreSupervisedTest`, `FaultedInsertTest` (through the mixer, not the pump), `EditorFaultHarnessShowsBannerTest`; an unreadable simple name is untested.

**Rulings** (R: studio engineer; M: manager).
- R1: `process` fault: one silent block, then dry; parameter-drain fault: dry from that block.
- R3: toast names slot, channel, insert, not plugin id or exception class; ERROR after eviction.
- R4a: re-enable resets first, no render inside; failed reset: still bypassed, counted, row, toast.
- R4b: a re-enable is announced at INFO, whatever the route, after the rebuild swap.
- R4c: rack, editor, undo, redo, recall and log un-bypasses re-enable faulted slots; user bypass unchanged.
- R4d: nothing refuses a re-enable at any count; re-enabling never resets the count.
- R4e: a re-enable during a take needs no confirmation and is never refused.
- R5: a freeze's plugin fault fails it: nothing frozen or written, live session untouched.
- R7: audio and restart faults whose slot left the graph get no toast or row.
- R12a: while faulted, no audio-thread process, parameter or automation call; one toast, row, count each.
- R12b: log rows name the insert, offering Re-enable plugin only while the slot is faulted.
- M1: per-chain quiesce generation, no lane field: offline consumers and abandoned pumps have no lane.
- M2: bypass and fault share one volatile field, one store per writer.
- M3: quarantine deleted in core too; fault count per plugin id per session, never reset.

**Known limits.**
- Insert edits, evictions and re-enables while rolling: clicks, every compensated channel briefly drops out, playback jumps, gaps in instrument takes (story 494).
- An armed instrument track records post-insert: a fault is in the take from its block on, unmarked (silence if the instrument faulted).
- An unsupervised mixer (tests, headless tools): a process() throw fails the block (audio.render); a parameter throw bypasses silently.
- The rack shows faults as bypasses; Re-enable un-bypasses an already-bypassed insert whose parameter failed (story 416).
- A removed insert's plugin stays loaded, for undo, until its project closes.
- Constrain Delay Compensation's restore un-bypasses an insert parameter-faulted meanwhile, with no reset or notice, back at its channel's next insert edit.
- A throwing eviction rebuild passes the insert through with no toast, row, fault-log line or count (story 432).
- No menu entry opens the Plugin Fault Log, only fault toasts and editor fault banners.
- Freezing while streaming runs the live chain on FX and audio threads at once (story 356); freezes omit faulted inserts (story 454).
- A batch freeze stops at a failing track: earlier tracks stay frozen without undo, later ones skipped (story 356).
- Log-row buttons redraw only on a fault, re-enable or click; a deleted track's row still offers Re-enable plugin, whose click announces re-enabled.
- Re-enable runs `reset()` on the FX thread: a slow or hung reset stalls the window; audio plays on.
- A reset's JVM error toasts "could not be re-enabled" without save-and-restart advice; a failed rack re-enable's undo entry does nothing.
- After re-enable, the parameter whose setter threw keeps its old value; its control shows the rejected one until moved.
- Plugin-lane automation's setter has no fault catch (no producer); `getDescriptor` runs on the FX thread; blocking constructors disable the rack uncancellably.
- The audio thread reads sends, plugin lanes and the mixer's channel lists from mutable collections (story 495; binder's map: story 450).

## Verification

Both pairs ran after the last code or test change (19:20:26, 2026-11-28), ending 19:22:10, 19:23:40, 20:03:38, 20:04:26.
- `mvn -B -o -pl daw-core -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=FaultedInsertTest,EffectsChainTest,PluginRetirementTest,AutomationRetirementTest,MixerRetiredChannelLifetimeTest,SidechainGraphContractTest,RealTimeSafeContractTest,MixerChannelFaultIntegrationTest,PluginInvocationSupervisorTest,PluginInvocationSupervisorUiFaultTest,PluginFaultTest,InsertSlotTest,MixerChannelTest,MixerTest,MasteringLatencyCompensationTest,TrackFreezeServiceTest,FreezeTrackActionTest,PreparedPluginSignalPathTest,ReflectiveParameterBinderTest,LivePluginDelayCompensationTest,OfflineParameterPreparationTest,StemExporterTest,AnalyzerInsertPersistenceTest,MixedInsertChainPersistenceTest,OfflineInsertPersistenceTest,PluginInsertDescriptorPersistenceTest,ProjectRoundTripInventoryTest,ProjectSerializationRoundTripTest,MetronomePluginTest,PluginGraphLivenessTest"`: exit 0, 59.997 s; daw-core 675 tests, 0 failures, 0 errors, 0 skipped; daw-sdk 4, 0 failures.
- `mvn -B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=InstalledProjectPluginsAreSupervisedTest,PluginFaultToastAndLogTest,PluginEditsAreRefusedWhileProjectActionsAreNotAllowedTest,ExitWiringSourceTest,CloseProjectResetsToUntitledTest,SourcePinnedWiringTest,EditorFaultHarnessShowsBannerTest,PluginInstallThreadingTest,PluginInstallPanelHostTest,PluginGraphResourceLifecycleTest,InsertEffectRackTest,TrackFreezeControllerTest,NotificationBarSinkTest,ReopenedMetronomePluginTest"`: exit 0, 1:05 min; daw-app 100 tests, 0 failures, 0 errors, 0 skipped.
- Slow Windows-only-path classes:
  - `mvn -B -o -pl daw-core -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=AtomicFileWriterTest,OwnRetiringLockReopenTest,ProjectFileSymbolicLinkTest,ProjectRelativePersistenceContractTest,SaveAsCopiesTheProjectTest,JournalSessionRecoveryTest,TakeRecoveryAfterJvmKillContractTest,TakeRecoveryTest,AsioFormatChangeShimTest"`: exit 0, 49.906 s; daw-core 176 tests, 0 failures, 0 errors, 10 skipped (9 assume POSIX permissions, 1 Windows-disabled); daw-sdk 21, 0 failures, 0 errors, 2 skipped (no `asioshim.dll`).
  - `mvn -B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=ActiveProjectAliasTest,EveryOpenDoorRunsRecoveryFirstTest"`: exit 0, 23.143 s; daw-app 39 tests, 0 failures, 0 errors, 0 skipped.
- New classes, each under 1.5 s: `FaultedInsertTest` 8 tests in 0.083 s, `PluginFaultToastAndLogTest` 5 in 0.254 s, `InstalledProjectPluginsAreSupervisedTest` 1 in 0.022 s.
- Deleted: quarantine and id-only re-enable tests (`PluginInvocationSupervisorTest`, `PluginInvocationSupervisorUiFaultTest`) and one `quarantined()` assertion.
- No full local run, WSL run or owner-only test.
- Not verified: fault/un-bypass races, drain-thread survival of a throwing throwable, the rack toggle's flip-back without an undo manager.

Left for the owner: the commit, push, CI run on `ubuntu-latest` and by-hand check.
