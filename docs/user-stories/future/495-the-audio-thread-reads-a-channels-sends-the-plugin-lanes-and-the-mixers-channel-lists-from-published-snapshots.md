---
title: "The Audio Thread Reads a Channel's Sends, the Plugin Lanes and the Mixer's Channel Lists From Published Snapshots"
labels: ["bug", "concurrency", "real-time", "audio-engine", "mixer", "automation"]
---

# The Audio Thread Reads a Channel's Sends, the Plugin Lanes and the Mixer's Channel Lists From Published Snapshots

## Motivation

Story 340 found that the insert chain is published as an immutable snapshot, but three other structures the audio thread reads every block are plain `java.util` collections that other threads change while the engine streams:

- **A channel's sends.** `MixerChannel.sends` is `new ArrayList<>()`, changed by `addSend` and `removeSend` with no lock, from the editing code (`MixerView`, `SetSendRoutingAction`, `RemoveReturnBusAction`, `Mixer.removeReturnBus`, `TrackTemplateService`, `ChannelLinkManager`). The audio thread reads it in `Mixer.channelHasActivePreInsertSend` and `Mixer.routeSends` (`List<Send> sends = channel.getSends();`, then `for (int s = 0, n = sends.size(); s < n; s++)`) and in `MixerChannel.getSendForTarget`, which `RenderPipeline` calls for a `SEND_LEVEL` automation lane. A send removed while that loop runs leaves `n` stale, the block throws `IndexOutOfBoundsException`, and the person hears a one-block dropout. `getSends()` also wraps the list in a new `Collections.unmodifiableList` on every call, on the audio thread.
- **The plugin lanes.** `AutomationData.pluginLanes` is a `LinkedHashMap`, changed by `getOrCreatePluginLane` and `removePluginLane`. `RenderPipeline.applyActivePluginParameterAutomation` reads it on the audio thread through `getPluginLanes()`, which returns a new unmodifiable view on every call, and iterates its `keySet()`.
- **The mixer's channel lists.** `Mixer.channels` and `Mixer.returnBuses` are `ArrayList`s that `addChannel`, `removeChannel`, `moveChannel`, `addReturnBus` and `removeReturnBus` change on the FX thread. The audio thread walks `channels` in `Mixer.drainInsertParameters` and `Mixer.mixDown`. The plugin-fault drain thread's eviction rebuild runs `Mixer.recalculateDelayCompensation`, whose `PluginDelayCompensation.recalculate` copies and streams both lists; an FX-thread channel edit at that moment can make it throw, and the fault is then neither written to the fault log nor shown, and delay compensation is not recomputed after the eviction.

`RealTimeSafeContractTest`'s render-path rule (`RENDER_PATH_INVOKE_OFFENDER`) has no clause for a mutable collection, and its walk follows only same-class callees and `core.metering`, so none of these reads or allocations is seen. The reads are a concurrency defect: an edit has to land inside the block's loop, which is rare, but the person then hears a one-block dropout or automation skipped for a block.

## Goals

- **The audio thread reads only safely published, immutable state** for a channel's sends, the plugin lanes and the mixer's channel and return-bus lists: each is read once per block from one `volatile` reference and replaced whole off the real-time thread.
- **An edit during playback never faults a block.** Adding or removing a send, a plugin lane, a channel or a return bus while the engine streams never makes the audio thread throw, miss a present item or wait.
- **The audio thread allocates nothing for these reads.**
- **The drain thread's delay-compensation recalculation never fails because the FX thread edits the channel lists.**
- **Behaviour is unchanged** for a stable configuration: sends, plugin-lane automation and the mix sound as today.

## Acceptance Criteria

1. No `java.util` collection that another thread changes is read or iterated on the audio thread for a channel's sends, the plugin lanes or the mixer's channel and return-bus lists.
2. Adding and removing sends, plugin lanes, channels and return buses in a loop while the engine streams makes no block throw, and every present send and lane applies.
3. Reading them on the audio thread allocates nothing.
4. An eviction whose rebuild runs while the FX thread adds or removes a channel still recomputes delay compensation, and its fault is written and shown.

## Goals — Tests

These tests are binding acceptance criteria. They run headless, and none of them assumes a Windows or a non-Windows host.

- Through the mock backend (`MockAudioBackend`), as `EffectsChainTest.concurrentWholeChainEditsPublishOnlyCompletePreparedSnapshots` checks the insert chain's snapshots: one thread adds and removes sends, plugin lanes, channels and return buses in a loop while the engine renders; no block throws, and every present send and lane applies.
- An allocation check in the idiom of `EffectsChainTest.preparedRenderAllocatesNothingDuringAddRemoveReorderAndBypass`: the audio thread allocates nothing while it reads the sends and the plugin lanes.
- A bytecode check in `RealTimeSafeContractTest`'s idiom: from the render-path roots, no call on a `java/util/` collection is reachable for these structures.
- An eviction test: a fault whose drain-thread rebuild races a channel add still publishes its fault and recomputes delay compensation.

## Non-Goals

- `ReflectiveParameterBinder.byChannel` and `MidiTrackRenderer.rendererStates`: future story 450.
- The insert chain's own snapshot: stories 318, 320 and 340.
- What happens when a plugin's setter throws: story 340.

## Technical Notes

- daw-core, `core.mixer.MixerChannel`: `sends`, `addSend`, `removeSend`, `getSends`, `getSendForTarget`.
- daw-core, `core.mixer.Mixer`: `channels`, `returnBuses`, `addChannel`, `removeChannel`, `moveChannel`, `addReturnBus`, `removeReturnBus`, `drainInsertParameters`, `mixDown`, `channelHasActivePreInsertSend`, `routeSends`, `recalculateDelayCompensation`.
- daw-core, `core.automation.AutomationData`: `pluginLanes`, `getPluginLanes`, `getOrCreatePluginLane`, `removePluginLane`; `core.audio.RenderPipeline`: `applyActivePluginParameterAutomation` and the aux-bus send lane.
- daw-core, `core.audio.PluginDelayCompensation.recalculate`; `core.plugin.PluginInvocationSupervisor`'s drain loop (its eviction rebuild).
- House shape: a volatile snapshot array read once (`core.concurrent.ChangeNotifier`, `EffectsChain`'s `Snapshot`), never a `get(i)` loop over a mutable list.
- Skills: `research-daw` "Architectural Patterns (5 Key Lessons)", lesson 3; `dawg-annotations-reflection` "Adding a new `@RealTimeSafe` method".
- Cross-refs: story 340 (its Known limits), future story 450, future story 494.

## Status

- Deferred
