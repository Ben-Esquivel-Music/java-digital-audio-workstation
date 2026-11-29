---
title: "An Insert Edit While the Transport Rolls Changes Only the Edited Channel, Without a Click"
labels: ["bug", "mixer", "latency", "real-time", "recording"]
---

# An Insert Edit While the Transport Rolls Changes Only the Edited Channel, Without a Click

## Motivation

Every insert edit rebuilds its channel's chain, and that rebuild restarts delay compensation on every channel. `MixerChannel.rebuildEffectsChain` publishes the new chain in one step (`EffectsChain.replaceAll`), so a block runs either the old chain or the new one, with no crossfade between them. It then runs the channel's `onEffectsChainChanged` callback, which reaches `Mixer.recalculateDelayCompensation`, `PluginDelayCompensation.recalculate` and `rebuildCompensation(false)`: every channel's, return bus's and direct output's `CompensationDelay` is built new, and a new delay outputs silence for its delayed portion until it has filled (`CompensationDelay.process`). The render offset follows the session's largest latency on every block (`RenderPipeline.renderBlock`, `renderOffsetBeats`). So while the transport rolls, an insert added, removed, moved, bypassed or re-enabled makes the edited channel change over with no crossfade, and it can click; every compensated channel drops out for up to its compensation delay; and when the session's largest latency changed, playback jumps by the difference. Alignment is right again after the change-over.

Since story 340 a plugin fault evicts its insert, and a re-enable puts it back, through the same rebuild, so the same change-over now also happens with no gesture. An armed instrument track records its channel after its inserts and its delay compensation (`CaptureCallback` reads `AudioEngine.graphInstrumentRecordingBuffer`, the track's buffer that `Mixer.mixDown` processes in place through the chain and `delayCompensation.applyToChannel`), so any eviction or insert edit during its take leaves a gap of up to that delay in the take. An audio-input take records the raw input and is not affected.

Story 340's studio engineer ruled these out of its scope as this one story (story 340, rulings R2, R9 and the instrument-take limit of R6).

## Goals

- During playback or a take, adding, removing, moving, bypassing or re-enabling an insert, or a fault evicting one, changes the edited channel's sound without a click.
- Every other channel whose compensation delay does not change, and every armed track's take, plays on with no gap, repeat or jump.
- When the edit changes the session's largest latency, all channels move together in one change-over, without a click.

## Constraints

- Delay compensation is correct after every edit: channels aligned at the summing bus, the output aligned with the transport.
- Nothing new allocates, locks or waits on the audio thread.
- An audio-input take's file stays the raw input.
- A manual edit and a fault eviction behave the same way.

## Acceptance Criteria

1. Bypassing a zero-latency insert on one channel during playback leaves every other channel's output sample-identical to an uninterrupted render.
2. The same edit during a take leaves an armed instrument track's take sample-identical to an uninterrupted render.
3. Removing a latency-L insert during playback moves every channel once, together.
4. At every change-over, no channel's sample-to-sample step is larger than the steps in the blocks around it.
5. A fault that evicts an insert during playback meets criteria 1 to 4 as a manual bypass does.

## Goals — Tests

These tests are binding acceptance criteria. They run headless, and none of them assumes a Windows or a non-Windows host.

- Through the mock backend (`MockAudioBackend`), a session with a latency-L insert on one channel and steady signals on the others:
  - bypassing a zero-latency insert on another channel mid-render leaves every other channel's output, and an armed instrument track's take, sample-identical to an uninterrupted render;
  - removing the latency-L insert mid-render moves all channels once;
  - no channel's sample-to-sample step at a change-over is larger than the steps in the blocks around it.
- The same three checks with the edit made by a supervised fault instead of a bypass.
- `RealTimeSafeContractTest` stays green with no new allow-list entry.

## Non-Goals

- What a fault or a re-enable does to the slot, the toasts and the fault log: story 340.
- A fault's bypass in the saved project: story 416.
- The audio thread's reads of a channel's sends, the plugin lanes and the mixer's channel lists: future story 495.

## Technical Notes

- Rulings: story 340's R2 (latency after eviction), R6 (a fault during a take) and R9 (chain edits during playback or a take), each out of story 340's scope; their Known limits are in [story 340's Resolution](../340-insert-chain-concurrency-and-fault-eviction.md#resolution).
- Code locators: `MixerChannel.rebuildEffectsChain` and its `onEffectsChainChanged` callback; `EffectsChain.replaceAll`; `Mixer.recalculateDelayCompensation` and `Mixer.mixDown` (the chain, then `delayCompensation.applyToChannel`); `PluginDelayCompensation` (`recalculate`, `rebuildCompensation`, `reuseDelay`); `CompensationDelay`; `RenderPipeline.renderBlock` (`systemLatency`, `renderOffsetBeats`) and `graphInstrumentRecordingBuffer`; `CaptureCallback`; `PluginInvocationSupervisor` (the drain thread's eviction rebuild, `reenable`).
- Real-time rules: `research-daw` "Architectural Patterns (5 Key Lessons)", lesson 3; `dawg-annotations-reflection` "Adding a new `@RealTimeSafe` method".
- Design references: `studio-signal-flow` "Levels and interfaces" ("Distinguish round-trip latency from one-way monitoring and offset compensation"); `studio-mixing` "Mixing decisions" (latency compensation of parallel paths).
- Cross-refs: story 340; story 416; future story 495.

## Status

- Deferred
