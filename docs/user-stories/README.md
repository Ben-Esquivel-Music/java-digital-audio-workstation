# User Stories

Comprehensive user stories for improving the DAW application. Each story includes **Motivation**, **Goals**, and **Non-Goals** sections to enable iterative development.

Stories are organized by priority and functional area. Use the [issue creation script](../scripts/create-github-issues.sh) to create GitHub issues from these files.

---

## Core Audio Engine

| # | Story | Priority | Area |
|---|-------|----------|------|
| 006 | [Real-Time Audio Playback Engine with Track Mixing](006-audio-engine-real-time-playback.md) | 🔴 Critical | Audio Engine |
| 007 | [Complete Recording Workflow with Monitoring and Count-In](007-recording-workflow.md) | 🔴 Critical | Recording |
| 016 | [Metronome with Configurable Sound and Count-In](016-metronome.md) | 🔴 Critical | Transport |
| 019 | [Project Save, Load, and Auto-Save Reliability](019-project-save-load-autosave.md) | 🔴 Critical | Persistence |
| 057 | [Connect Audio Engine Playback Pipeline to Hardware Output](057-audio-engine-hardware-playback-loop.md) | 🔴 Critical | Audio Engine |
| 060 | [Complete Recording Pipeline with Audio Capture and Clip Creation](060-recording-audio-capture-integration.md) | 🔴 Critical | Recording |
| 063 | [Complete Project Serialization Including Clips, Mixer, and Automation](063-project-serialization-full-state.md) | 🔴 Critical | Persistence |
| 067 | [MIDI Track Playback via SoundFont Synthesis in Audio Engine](067-midi-playback-soundfont-synthesis.md) | 🔴 Critical | Audio Engine |
| 074 | [Wire MIDI Recording Pipeline into Transport and Arrangement View](074-midi-recording-pipeline-integration.md) | 🔴 Critical | Recording |
| 086 | [Apply Mixer Channel Insert Effects During Live Audio Playback](086-insert-effects-live-playback.md) | 🔴 Critical | Audio Engine |
| 087 | [Apply Automation Lane Values to Mixer Parameters During Audio Playback](087-automation-playback-engine.md) | 🔴 Critical | Automation |
| 102 | [Playback-Export Parity: Unified Render Pipeline](102-playback-export-parity.md) | 🔴 Critical | Audio Engine |
| 123 | [Buffer-Underrun Detection and Reporting](123-buffer-underrun-detection-and-reporting.md) | 🟠 High | Audio Engine |
| 125 | [Multicore Parallel Graph Processing](125-multicore-parallel-graph-processing.md) | 🟠 High | Audio Engine |
| 126 | [Automatic Sample-Rate Conversion at Bus Boundaries](126-automatic-sample-rate-conversion-bus-boundaries.md) | 🟠 High | Audio Engine |
| 127 | [64-bit Internal Mix Bus](127-64bit-internal-mix-bus.md) | 🟡 Medium | Audio Engine |
| 128 | [Crash-Safe Audio Thread Isolation](128-crash-safe-audio-thread-isolation.md) | 🟠 High | Audio Engine |
| 129 | [Per-Track CPU Budget Enforcement](129-per-track-cpu-budget.md) | 🟡 Medium | Audio Engine |
| 130 | [Audio Backend Selection (ASIO / CoreAudio / WASAPI / JACK)](130-backend-selection-asio-coreaudio-wasapi-jack.md) | 🟠 High | Audio Engine |
| 212 | [Native Driver Control Panel Launch](212-native-driver-control-panel-launch.md) | 🟠 High | Audio Engine |
| 213 | [Driver-Reported Buffer Size and Sample-Rate Enumeration](213-driver-reported-buffer-size-and-rate-enumeration.md) | 🟠 High | Audio Engine |
| 214 | [Audio Device Hot-Plug Detection and Reconnect](214-audio-device-hot-plug-detection-and-reconnect.md) | 🟠 High | Audio Engine |
| 215 | [Driver-Reported Channel Names in Routing UI](215-driver-reported-channel-names-in-routing-ui.md) | 🟠 High | Audio Engine |
| 216 | [Hardware Clock Source Selection](216-hardware-clock-source-selection.md) | 🟡 Medium | Audio Engine |
| 217 | [Driver-Reported Round-Trip Latency Compensation](217-driver-reported-roundtrip-latency-recording-compensation.md) | 🟠 High | Audio Engine |
| 218 | [Driver-Initiated Reset Request Handling](218-driver-initiated-reset-request-handling.md) | 🟠 High | Audio Engine |
| 310 | [ASIO Driver Enumeration and Init/Exit Lifecycle](310-asio-driver-enumeration-and-lifecycle.md) | 🔴 Critical | Audio Engine |
| 311 | [ASIO Real-Time Audio Streaming via bufferSwitch](311-asio-realtime-streaming-bufferswitch.md) | 🔴 Critical | Audio Engine |
| 312 | [ASIOSampleType Conversion at the Buffer-Switch Boundary](312-asio-sample-format-conversion.md) | 🟠 High | Audio Engine |

## Recording & Monitoring

| # | Story | Priority | Area |
|---|-------|----------|------|
| 131 | [Punch-In/Out Recording Regions](131-punch-in-out-recording-regions.md) | 🟠 High | Recording |
| 132 | [Loop Record with Multiple Takes](132-loop-record-multiple-takes.md) | 🟠 High | Recording |
| 133 | [Per-Track Input Monitoring Modes (OFF / AUTO / ALWAYS / TAPE)](133-per-track-input-monitoring-modes.md) | 🟠 High | Monitoring |
| 134 | [Pre-Roll / Post-Roll Configuration](134-pre-roll-post-roll-configuration.md) | 🟡 Medium | Recording |
| 135 | [Headphone Cue Mix Bus](135-headphone-cue-mix-bus.md) | 🟠 High | Monitoring |
| 136 | [Click Track Side-Output for Headphone Cue](136-click-track-side-output.md) | 🟡 Medium | Monitoring |
| 137 | [Input Gain Staging with Clip Indicators](137-input-gain-staging-clip-indicators.md) | 🟠 High | Recording |

## Arrangement View & Editing

| # | Story | Priority | Area |
|---|-------|----------|------|
| 004 | [Timeline Ruler with Bar/Beat Grid and Click-to-Seek Playhead](004-timeline-ruler-and-playhead.md) | 🔴 Critical | Arrangement |
| 052 | [Arrangement View Track Lanes with Clip Rendering](052-arrangement-track-lanes-clip-rendering.md) | 🔴 Critical | Arrangement |
| 055 | [Playhead Visual Rendering and Click-to-Seek in Arrangement View](055-playhead-rendering-and-click-to-seek.md) | 🔴 Critical | Arrangement |
| 002 | [Audio Clip Splitting, Trimming, and Fade Handles](002-clip-splitting-and-trimming.md) | 🟠 High | Editing |
| 038 | [Clip Clipboard Operations (Copy, Cut, Paste, Duplicate)](038-clip-clipboard-operations.md) | 🟠 High | Editing |
| 001 | [Track Drag-and-Drop Reordering](001-track-drag-and-drop-reordering.md) | 🟠 High | Arrangement |
| 008 | [Audio File Import via Drag-and-Drop and File Menu](008-audio-file-import.md) | 🟠 High | File I/O |
| 003 | [Per-Track Automation Lanes with Envelope Editing](003-automation-lanes.md) | 🟠 High | Automation |
| 053 | [Wire Edit Tools to Clip Interactions in Arrangement View](053-edit-tool-clip-interaction.md) | 🟠 High | Editing |
| 054 | [Wire Track Drag-and-Drop Reordering in Track List Panel](054-track-drag-and-drop-ui-wiring.md) | 🟠 High | Arrangement |
| 058 | [Interactive Clip Edge Trim Handles in Arrangement View](058-clip-edge-trim-handles.md) | 🟠 High | Editing |
| 059 | [Automation Lane UI Rendering and Breakpoint Editing](059-automation-lane-ui-rendering.md) | 🟠 High | Automation |
| 061 | [Interactive Clip Fade-In and Fade-Out Handles in Arrangement View](061-clip-fade-handles.md) | 🟠 High | Editing |
| 064 | [Audio File Import with Clip Placement in Arrangement View](064-audio-file-import-to-arrangement.md) | 🟠 High | File I/O |
| 070 | [Implement Clip Paste Over, Trim to Selection, and Crop Operations](070-clip-paste-over-trim-to-selection-crop.md) | 🟠 High | Editing |
| 071 | [Loop Region Visualization and Editing in Arrangement View](071-loop-region-visualization.md) | 🟠 High | Transport |
| 072 | [Time Selection Range Visualization and Interaction](072-time-selection-range-visualization.md) | 🟠 High | Editing |
| 075 | [Rubber-Band Multi-Clip Selection in Arrangement View](075-rubber-band-multi-clip-selection.md) | 🟠 High | Editing |
| 076 | [Multi-Clip Group Move, Delete, and Duplicate](076-multi-clip-group-operations.md) | 🟠 High | Editing |
| 031 | [Clip Crossfade Editing Between Overlapping Clips](031-clip-crossfades.md) | 🟡 Medium | Editing |
| 032 | [Markers and Locators for Session Navigation](032-markers-and-locators.md) | 🟡 Medium | Navigation |
| 021 | [Waveform Zoom and Scroll with Minimap Navigation](021-waveform-zoom-and-minimap.md) | 🟡 Medium | Navigation |
| 040 | [Multi-Take Comping Workflow](040-multi-take-comping.md) | 🟡 Medium | Recording |
| 101 | [Plugin Parameter Automation with Write/Latch/Touch Modes](101-plugin-parameter-automation.md) | 🟠 High | Automation |
| 104 | [Render-in-Place for Tracks with Insert Effects and Virtual Instruments](104-render-in-place.md) | 🟠 High | Editing |
| 138 | [Ripple Edit Mode](138-ripple-edit-mode.md) | 🟡 Medium | Editing |
| 139 | [Slip Edit Within Clip](139-slip-edit-within-clip.md) | 🟡 Medium | Editing |
| 140 | [Per-Clip Gain Envelope](140-per-clip-gain-envelope.md) | 🟠 High | Editing |
| 141 | [Clip Reverse and Normalize (Destructive Operations)](141-clip-reverse-normalize-destructive.md) | 🟡 Medium | Editing |
| 142 | [Nudge by Grid and Sample](142-nudge-by-grid-and-sample.md) | 🟡 Medium | Editing |
| 143 | [Cross-Track Range Selection](143-cross-track-range-selection.md) | 🟡 Medium | Editing |
| 144 | [Lane Folding / Collapse for Track List](144-lane-folding-collapse.md) | 🟡 Medium | Arrangement |
| 145 | [Clip Time-Lock](145-clip-time-lock.md) | 🟢 Low | Editing |

## MIDI

| # | Story | Priority | Area |
|---|-------|----------|------|
| 013 | [MIDI Recording and Piano Roll Note Editing](013-midi-recording-and-editing.md) | 🟠 High | MIDI |
| 043 | [SoundFont Browser and MIDI Instrument Assignment](043-soundfont-browser.md) | 🟡 Medium | MIDI |
| 096 | [Graceful MIDI Playback Degradation with User Notification](096-midi-playback-fallback-notification.md) | 🟠 High | MIDI |
| 146 | [Piano-Roll Velocity and CC Lanes](146-piano-roll-velocity-and-cc-lanes.md) | 🟠 High | MIDI |
| 147 | [MIDI Quantize with Swing and Groove Templates](future/147-midi-quantize-with-swing-and-groove.md) | 🟠 High | MIDI |
| 148 | [MIDI Humanization](future/148-midi-humanization.md) | 🟡 Medium | MIDI |
| 149 | [MIDI Clip Looping](future/149-midi-clip-looping.md) | 🟡 Medium | MIDI |
| 150 | [Drum Grid Editor](future/150-drum-grid-editor.md) | 🟠 High | MIDI |
| 151 | [MIDI Arpeggiator Built-In Plugin](151-midi-arpeggiator-plugin.md) | 🟡 Medium | MIDI |
| 152 | [External MIDI Controller Mapping](future/152-external-midi-controller-mapping.md) | 🟠 High | MIDI |

## Mixer & Effects

| # | Story | Priority | Area |
|---|-------|----------|------|
| 009 | [Per-Channel Insert Effects and EQ in Mixer View](009-mixer-channel-eq-and-inserts.md) | 🟠 High | Mixer |
| 005 | [Mixer Send/Return Bus Routing](005-mixer-send-return-routing.md) | 🟠 High | Mixer |
| 030 | [Plugin Parameter UI with Knobs, Sliders, and Preset Management](030-plugin-parameter-ui.md) | 🟠 High | Plugins |
| 062 | [Wire Mixer Channel Insert Effects Slots to DSP Processors](062-mixer-insert-effects-ui-wiring.md) | 🟠 High | Mixer |
| 065 | [Wire Mixer Send/Return Bus Routing in Mixer View](065-mixer-send-return-ui-wiring.md) | 🟠 High | Mixer |
| 090 | [Plugin Delay Compensation for Insert Effects](090-plugin-delay-compensation.md) | 🟠 High | Audio Engine |
| 091 | [Sidechain Input Routing for Compressor and Dynamics](091-sidechain-input-routing.md) | 🟠 High | Mixer |
| 092 | [Input/Output Audio Device Routing per Track](092-audio-io-routing-per-track.md) | 🟠 High | Mixer |
| 103 | [Mixer Scene Snapshots and A/B Recall](103-mixer-scene-snapshots.md) | 🟡 Medium | Mixing |
| 100 | [Track Templates and Channel Strip Presets](100-track-templates-channel-presets.md) | 🟡 Medium | Mixer |
| 034 | [CLAP Plugin Hosting Integration in Mixer](034-clap-plugin-hosting.md) | 🟡 Medium | Plugins |
| 124 | [Plugin Latency Compensation Telemetry](124-plugin-latency-compensation-telemetry.md) | 🟡 Medium | Mixer |
| 153 | [VCA Groups](153-vca-groups.md) | 🟡 Medium | Mixer |
| 154 | [Per-Send Pre/Post-Fader Toggle](154-per-send-pre-post-fader-toggle.md) | 🟠 High | Mixer |
| 157 | [Mid/Side Processing Wrapper](157-mid-side-processing-wrapper.md) | 🟡 Medium | Mixer |
| 158 | [Solo-Safe / Solo-In-Place / Solo Defeat](158-solo-safe-solo-in-place-defeat.md) | 🟡 Medium | Mixer |
| 159 | [Mixer Channel Link / Stereo Pair](159-mixer-channel-link-stereo-pair.md) | 🟠 High | Mixer |

## Built-In Plugins

| # | Story | Priority | Area |
|---|-------|----------|------|
| 078 | [BuiltInDawPlugin Sealed Interface for First-Party Plugin Capabilities](078-built-in-daw-plugin-sealed-interface.md) | 🟠 High | Plugins |
| 079 | [Built-In Plugin Discovery and Plugins Menu Integration](079-built-in-plugin-discovery-and-menu-integration.md) | 🟠 High | Plugins |
| 080 | [Virtual Keyboard Built-In Plugin (KeyboardProcessorView)](080-keyboard-processor-view-built-in-plugin.md) | 🟠 High | Plugins |
| 081 | [Spectrum Analyzer Built-In Plugin](081-spectrum-analyzer-built-in-plugin.md) | 🟡 Medium | Plugins |
| 082 | [Chromatic Tuner Built-In Plugin](082-tuner-built-in-plugin.md) | 🟡 Medium | Plugins |
| 083 | [Signal Generator Built-In Plugin](083-signal-generator-built-in-plugin.md) | 🟡 Medium | Plugins |
| 084 | [Metronome Built-In Plugin](084-metronome-built-in-plugin.md) | 🟡 Medium | Plugins |
| 088 | [Bridge Built-In Effect Plugins to Their DSP Processors](088-built-in-effect-plugin-dsp-bridge.md) | 🔴 Critical | Plugins |
| 089 | [DawPlugin Audio Processing Contract for Real-Time Effect Chains](089-plugin-audio-processing-contract.md) | 🟠 High | Plugins |
| 099 | [Graphic Equalizer Built-In Plugin (Octave/Third-Octave)](099-graphic-equalizer-built-in-plugin.md) | 🟡 Medium | Plugins |
| 106 | [Waveshaper and Saturation Built-In Plugin with Oversampling](106-waveshaper-saturation-built-in-plugin.md) | 🟡 Medium | Plugins |
| 155 | [Bus Compressor Built-In Plugin](155-bus-compressor-built-in-plugin.md) | 🟡 Medium | Plugins |
| 156 | [Spectrum-Matched EQ](156-spectrum-matched-eq.md) | 🟢 Low | Plugins |
| 160 | [Multiband Compressor Built-In Plugin](160-multiband-compressor-built-in-plugin.md) | 🟡 Medium | Plugins |
| 161 | [De-Esser Built-In Plugin](161-de-esser-built-in-plugin.md) | 🟡 Medium | Plugins |
| 162 | [True-Peak Brickwall Limiter](162-true-peak-brickwall-limiter.md) | 🟠 High | Plugins |
| 163 | [Transient Shaper Built-In Plugin](163-transient-shaper-built-in-plugin.md) | 🟡 Medium | Plugins |
| 164 | [Noise Gate with Sidechain](164-noise-gate-with-sidechain.md) | 🟡 Medium | Plugins |
| 165 | [Convolution Reverb Built-In Plugin](165-convolution-reverb-built-in-plugin.md) | 🟡 Medium | Plugins |
| 169 | [Harmonic Exciter / Enhancer](169-harmonic-exciter-enhancer.md) | 🟢 Low | Plugins |

## Metering & Analysis

| # | Story | Priority | Area |
|---|-------|----------|------|
| 014 | [LUFS Loudness Metering with Platform Targets](014-lufs-loudness-metering.md) | 🟠 High | Metering |
| 023 | [Spectrum Analyzer with Real-Time FFT Display](023-spectrum-analyzer.md) | 🟡 Medium | Analysis |
| 028 | [Stereo Correlation Meter and Goniometer/Vectorscope](028-goniometer-vectorscope.md) | 🟡 Medium | Metering |
| 037 | [CPU and Audio Performance Monitor](037-cpu-performance-monitor.md) | 🟡 Medium | Performance |
| 166 | [LUFS Short-Term and Momentary Histories](166-lufs-short-term-and-momentary.md) | 🟠 High | Metering |

## Mastering

| # | Story | Priority | Area |
|---|-------|----------|------|
| 015 | [Mastering Chain View with Presets and A/B Comparison](015-mastering-chain-view.md) | 🟡 Medium | Mastering |
| 073 | [Mastering Chain Live Audio Processing and Gain Reduction Metering](073-mastering-chain-live-processing.md) | 🟠 High | Mastering |
| 025 | [Album Sequencing and Assembly View](025-album-sequencing.md) | 🟡 Medium | Mastering |
| 041 | [Reference Track A/B Comparison](041-reference-track-comparison.md) | 🟡 Medium | Mixing |
| 167 | [Dithered Bit-Depth Reduction Stage](167-dithered-bit-depth-reduction-stage.md) | 🟠 High | Mastering |
| 168 | [ISRC and CD-Text Metadata](168-isrc-cd-text-metadata.md) | 🟡 Medium | Mastering |
| 182 | [DDP Image Export for CD Replication](future/182-ddp-image-export-for-cd.md) | 🟡 Medium | Mastering |

## Export & Interoperability

| # | Story | Priority | Area |
|---|-------|----------|------|
| 011 | [Multi-Format Audio Export with Dithering and Sample Rate Conversion](011-multi-format-export.md) | 🟠 High | Export |
| 068 | [Support FLAC, AIFF, OGG, and MP3 Audio File Import](068-non-wav-audio-file-import.md) | 🟠 High | File I/O |
| 069 | [Support OGG, MP3, and AAC Audio Export Formats](069-ogg-mp3-aac-audio-export.md) | 🟠 High | Export |
| 029 | [Track Stem Export (Bounce Individual Tracks)](029-track-stem-export.md) | 🟡 Medium | Export |
| 020 | [DAWproject Format Import/Export for Session Interoperability](020-dawproject-import-export.md) | 🟡 Medium | Interop |
| 026 | [ADM BWF Export for Dolby Atmos Deliverables](026-adm-bwf-atmos-export.md) | 🟢 Low | Immersive |
| 097 | [Native Library Availability Detection and Export Format Validation](097-native-library-detection-export-validation.md) | 🟠 High | Export |
| 181 | [Stem-Plus-Master Bundle Export](181-stem-plus-master-bundle-export.md) | 🟠 High | Export |
| 183 | [Game-Audio Export for Wwise / FMOD](future/183-game-audio-export-wwise-fmod.md) | 🟢 Low | Export |
| 184 | [MusicXML Export from MIDI](future/184-musicxml-export-from-midi.md) | 🟢 Low | Interop |
| 185 | [OMF/AAF Interchange for Film Post](185-omf-aaf-interchange-for-film-post.md) | 🟢 Low | Interop |
| 186 | [Offline Render Queue](186-offline-render-queue.md) | 🟡 Medium | Export |

## Spatial / Immersive Audio

| # | Story | Priority | Area |
|---|-------|----------|------|
| 017 | [3D Spatial Panner UI for Immersive Audio Positioning](017-spatial-panner-ui.md) | 🟡 Medium | Spatial |
| 018 | [Binaural Monitoring with HRTF Profile Selection](018-binaural-monitoring.md) | 🟡 Medium | Monitoring |
| 039 | [Fold-Down Monitoring Preview (Immersive to Stereo to Mono)](039-folddown-monitoring.md) | 🟡 Medium | Monitoring |
| 045 | [Room Acoustic Simulation Parameter Controls in Telemetry View](045-room-simulation-controls.md) | 🟡 Medium | Spatial |
| 066 | [Sound Wave Telemetry Visualization Enhancements](066-telemetry-visualization-enhancements.md) | 🟡 Medium | Telemetry |
| 105 | [Integrate daw-acoustics Module into Core Audio Pipeline](105-daw-acoustics-integration.md) | 🟡 Medium | Spatial |
| 170 | [ADM BWF Import with Object Round-Trip](170-adm-bwf-import-with-object-round-trip.md) | 🟢 Low | Immersive |
| 171 | [7.1.4 Bed Mixing Workflow](171-7-1-4-bed-mixing-workflow.md) | 🟡 Medium | Immersive |
| 172 | [Object Panner Automation](172-object-panner-automation.md) | 🟡 Medium | Immersive |
| 173 | [Ambisonic Decoder Routing](173-ambisonic-decoder-routing.md) | 🟢 Low | Immersive |
| 174 | [Personalized HRTF SOFA Import](174-personalized-hrtf-sofa-import.md) | 🟡 Medium | Monitoring |
| 175 | [Atmos Renderer A/B Comparison](175-atmos-renderer-ab-comparison.md) | 🟡 Medium | Immersive |

## Telemetry & Acoustics

| # | Story | Priority | Area |
|---|-------|----------|------|
| 120 | [Telemetry Auto-Configure from Armed Tracks](120-telemetry-auto-configure-from-armed-tracks.md) | 🟡 Medium | Telemetry |
| 121 | [Telemetry Auto-Detect Room Dimensions from Mic Distance](121-telemetry-auto-room-dimensions-from-mic-distance.md) | 🟢 Low | Telemetry |
| 122 | [Telemetry Support for Complex (Non-Shoebox) Room Shapes](122-telemetry-complex-room-shapes.md) | 🟢 Low | Telemetry |
| 176 | [Per-Surface Material Map](176-per-surface-material-map.md) | 🟢 Low | Acoustics |
| 177 | [Absorber/Diffuser Placement Hints](177-absorber-diffuser-placement-hints.md) | 🟢 Low | Acoustics |
| 178 | [Speaker Boundary Interference Response](178-speaker-boundary-interference-response.md) | 🟢 Low | Acoustics |
| 179 | [Room Mode Schroeder Frequency Calculator](179-room-mode-schroeder-frequency.md) | 🟡 Medium | Acoustics |
| 180 | [Critical Distance Visualization](180-critical-distance-visualization.md) | 🟡 Medium | Acoustics |

## Project & Persistence

| # | Story | Priority | Area |
|---|-------|----------|------|
| 187 | [File Locking on Shared Network Volumes](187-file-locking-shared-network-volumes.md) | 🟡 Medium | Persistence |
| 188 | [Project Version Migration Registry](188-project-version-migration-registry.md) | 🟠 High | Persistence |
| 189 | [Project Archive (ZIP With Assets)](189-project-archive-zip-with-assets.md) | 🟠 High | Persistence |
| 190 | [Snapshot History Browser](190-snapshot-history-browser.md) | 🟡 Medium | Persistence |
| 191 | [Auto-Backup Rotation and Retention Policy](191-auto-backup-rotation-retention-policy.md) | 🟠 High | Persistence |

## UI / UX & Usability

| # | Story | Priority | Area |
|---|-------|----------|------|
| 010 | [Comprehensive Keyboard Shortcuts and Customizable Key Bindings](010-keyboard-shortcuts.md) | 🟠 High | Usability |
| 022 | [Track Color Coding and Custom Naming](022-track-color-and-naming.md) | 🟠 High | Usability |
| 024 | [Undo/Redo UI Integration with History Panel](024-undo-redo-history-panel.md) | 🟠 High | Usability |
| 056 | [Metronome UI Toggle and Configuration in Transport Bar](056-metronome-ui-transport-integration.md) | 🟠 High | Transport |
| 033 | [Dark Theme Polish and UI Consistency Pass](033-dark-theme-polish.md) | 🟡 Medium | Design |
| 027 | [Browser Panel Sample Preview and Waveform Thumbnails](027-browser-sample-preview.md) | 🟡 Medium | Browser |
| 044 | [Notification System with Contextual Feedback](044-notification-system.md) | 🟡 Medium | Usability |
| 098 | [Audio Engine Configuration UI (Buffer Size, Sample Rate, Backend)](098-audio-engine-configuration-ui.md) | 🟠 High | Usability |
| 192 | [Command Palette (Ctrl+K)](192-command-palette-ctrl-k.md) | 🟠 High | Usability |
| 193 | [Customizable Workspace Layouts](193-customizable-workspace-layouts.md) | 🟡 Medium | Usability |
| 194 | [WCAG-Accessible Color Themes](194-wcag-accessible-color-themes.md) | 🟠 High | Accessibility |
| 195 | [Resizable, Detachable, Dockable Panels](195-resizable-detachable-dockable-panels.md) | 🟠 High | Usability |
| 196 | [Contextual Help Overlay](196-contextual-help-overlay.md) | 🟡 Medium | Usability |
| 197 | [Drag-and-Drop Target Visual Feedback](197-drag-and-drop-target-visual-feedback.md) | 🟡 Medium | Usability |
| 483 | [State-Carrying Text Meets Small-Text Contrast in Every Theme](future/483-state-carrying-text-meets-small-text-contrast-in-every-theme.md) | 🟡 Medium | Accessibility |

## UI Overhaul (Design Book)

Operationalises the canonical UI vision in [`docs/design/UI_DESIGN_BOOK.md`](../design/UI_DESIGN_BOOK.md). Stories are organised into the four phases from §6 (migration roadmap). Phase 1 is the foundation (tokens + grid); Phase 2 builds the Control/Skin component library; Phase 3 ships themability and accessibility settings; Phase 4 is long-horizon view flexibility.

### Phase 1 — Tokens and Grid

| # | Story | Priority | Area |
|---|-------|----------|------|
| 260 | [Introduce Semantic Color Tokens (Onyx Refined) in styles.css](260-introduce-semantic-color-tokens-onyx-refined.md) | 🟠 High | Design System |
| 261 | [Standardize Spacing, Row Heights, and Corner Radii to the 4 px Grid](261-standardize-spacing-grid-and-radii-to-4-px.md) | 🟠 High | Design System |
| 262 | [De-Rainbow the Transport Bar and Drop the Pause Button](262-de-rainbow-transport-bar-and-drop-pause.md) | 🟠 High | Transport |
| 263 | [Replace Universal Drop-Shadow and Purple Borders with the Elevation System](263-replace-universal-dropshadow-with-elevation-system.md) | 🟠 High | Design System |
| 264 | [Unify the Three Button Systems Into One With Size Variants](264-unify-three-button-systems-into-one.md) | 🟠 High | Design System |

### Phase 2 — Component Library

| # | Story | Priority | Area |
|---|-------|----------|------|
| 265 | [Adopt Lucide as the Single Iconography Family](265-adopt-lucide-icon-set-as-single-iconography.md) | 🟠 High | Iconography |
| 266 | [Monospaced Numerics for Time, BPM, Fader, and Meter Readouts](266-monospaced-numerics-for-time-bpm-and-meter-readouts.md) | 🟠 High | Typography |
| 267 | [LevelMeter Control + Skin with Discrete LED-Style Segments](267-level-meter-control-skin-with-discrete-segments.md) | 🟠 High | Metering |
| 268 | [Knob Control + Skin with Bipolar Centre Detent and Keyboard Parity](268-knob-control-skin-with-bipolar-centre-detent.md) | 🟠 High | Controls |
| 269 | [Fader Control + Skin with Integrated Meter Column and Wide Rectangular Cap](269-fader-control-skin-with-integrated-meter-column.md) | 🟠 High | Mixer |
| 270 | [TrackStrip Control + Skin with Outlined-Default / Filled-Active M/S/R](270-track-strip-control-skin-with-outlined-default-filled-active-msr.md) | 🟠 High | Arrangement |
| 271 | [MixerChannelStrip Control + Skin with Inserts, Sends, Pan, and Fader](271-mixer-channel-strip-control-skin.md) | 🟠 High | Mixer |
| 272 | [Unified Inspector Drawer with Track, Inserts, Sends, Routing, Notes](272-unified-inspector-drawer.md) | 🟠 High | Inspector |
| 273 | [Notification Toast Pill With Left-Bar Accent and History Tab in Inspector](273-notification-toast-pill-and-history-into-inspector.md) | 🟠 High | Notifications |
| 274 | [Status Bar as a Single Row of Dot-Separated Cells, No Separator Nodes](274-status-bar-single-row-dot-separated-cells.md) | 🟠 High | Status Bar |
| 275 | [Browser Panel: Accent-Bar Tabs, Persistent Search, and Audition Button Per Row](275-browser-panel-accent-bar-search-and-row-audition.md) | 🟠 High | Browser |
| 276 | [Dialog and Modal Chrome: Flat Header, Accent Primary Button, Tokenized Section Headers](276-dialog-and-modal-chrome-flat-header-accent-primary.md) | 🟠 High | Dialogs |
| 392 | [The Browser's Home-Folder Scan Runs Off the FX Thread](392-the-browser-home-folder-scan-runs-off-the-fx-thread.md) | 🟠 High | Browser |

### Phase 3 — Theming, Density, and Motion

| # | Story | Priority | Area |
|---|-------|----------|------|
| 277 | [Theme Setting: Onyx Refined, Studio Slate, and Atelier](277-theme-setting-onyx-studio-slate-atelier.md) | 🟡 Medium | Theme |
| 278 | [Density Setting: Compact, Comfortable, Touch](278-density-setting-compact-comfortable-touch.md) | 🟡 Medium | Design System |
| 279 | [Reduce Motion Setting: Cut Transitions to Zero, Preserve Real-Time Meters](279-reduce-motion-setting.md) | 🟡 Medium | Accessibility |

### Phase 4 — Layout Flexibility (Long Horizon)

| # | Story | Priority | Area |
|---|-------|----------|------|
| 280 | [Performance Stage View: Oversized Skinned Controls for Live Use](280-performance-stage-view.md) | 🟢 Low | Performance Stage |
| 281 | [Workshop View: 60/40 Arrangement + Focused Plugin GUI Side-by-Side](281-workshop-view-arrangement-plus-plugin-focus.md) | 🟢 Low | Workshop View |
| 282 | [Mission Control: Dock-and-Float Layout with Per-Project Persistence](282-mission-control-dock-and-float-layout.md) | 🟢 Low | Docking |
| 287 | [Make Visualization Analyzers + Telemetry Setup Panel First-Class Dockable Panels](287-make-visualization-analyzers-first-class-dockable-panels.md) | 🟢 Low | Docking |
| 288 | [Panel Grip-Handle Drag-to-Detach and Dock Drop-Zone Highlight](288-panel-grip-handle-drag-to-detach-and-dock-drop-zone-highlight.md) | 🟢 Low | Docking |

## Reliability & Surface Overhaul (Companion Design Books)

Operationalises the four **companion** design books in [`docs/design/`](../design/) that the visual overhaul (260–288) did not cover. Where the UI Design Book made the DAW *look* right, these make it *behave* right — they target the **behavioural flakiness** the user called out: control synchronisation, project-lifecycle visibility, the plugin surface, and settings. Each book ships a staged migration path; one story per stage, authored **Control-Synchronisation-first** because the other three books bind to its view-model / event layer.

### Control Synchronisation (the wiring layer)

Operationalises [`CONTROL_SYNCHRONIZATION_DESIGN_BOOK.md`](../design/CONTROL_SYNCHRONIZATION_DESIGN_BOOK.md) §8 — the book's own diagnosed root cause of the "flaky" feeling. Replaces the 3.7 k-line god controller's manual refresh cascades with a one-directional Model → ViewModel → View loop over the existing typed `EventBus`, on a single `FxDispatcher` marshalling seam.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 289 | [FxDispatcher Marshalling Seam + EventBus Routing (No Behaviour Change)](289-introduce-fxdispatcher-marshalling-seam-route-cross-surface-updates-through-eventbus.md) | 🟠 High | Control Sync |
| 290 | [TransportVM Slice + Toolkit-Neutral Core Notification Seam](290-transportvm-view-model-slice-and-toolkit-neutral-core-notification-seam.md) | 🟠 High | Control Sync |
| 291 | [TrackVM / ChannelVM and the Cascade Contract](291-trackvm-channelvm-and-the-cascade-contract-one-mute-solo-flag-both-surfaces-bind.md) | 🟠 High | Control Sync |
| 292 | [SelectionVM, HistoryVM, ProjectVM and the Full-Load Cascade](292-selectionvm-historyvm-projectvm-and-the-ordered-full-load-cascade.md) | 🟠 High | Control Sync |
| 293 | [Retire the God Controller: Bindings Replace update*/refresh*/sync*](293-retire-the-god-controller-replace-update-refresh-sync-methods-and-host-callbacks-with-bindings.md) | 🟠 High | Control Sync |
| 294 | [Migrate Plugin, Settings, and Project Surfaces Onto the Shared Wiring](294-migrate-the-plugin-settings-and-project-surfaces-onto-the-shared-wiring.md) | 🟡 Medium | Control Sync |

### Project Manager (lifecycle visibility & crash-safety)

Operationalises [`PROJECT_MANAGER_DESIGN_BOOK.md`](../design/PROJECT_MANAGER_DESIGN_BOOK.md) §7 — surfaces the invisible save / checkpoint / lock state `daw-core` already maintains, and adds journal-based crash recovery.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 295 | [Session Status Strip + ProjectOperationProgress Model](295-session-status-strip-and-project-operation-progress-model.md) | 🟠 High | Project Manager |
| 296 | [Project Hub and Welcome Screen with a ProjectCard Control](296-project-hub-welcome-screen-with-project-card-control.md) | 🟡 Medium | Project Manager |
| 297 | [Sessions as a First-Class Object with the Session Manager Dock](297-sessions-as-a-first-class-object-with-session-manager-dock.md) | 🟡 Medium | Project Manager |
| 298 | [Write-Ahead Journal and the Crash Recovery Dialog](298-write-ahead-journal-and-crash-recovery-dialog.md) | 🟠 High | Project Manager |
| 299 | [Named Snapshots, Migration History Log, and Per-Asset Archive](299-named-snapshots-migration-history-log-and-per-asset-archive-decisions.md) | 🟡 Medium | Project Manager |

### Plugin View (editor surface + SDK contract)

Operationalises [`PLUGIN_VIEW_DESIGN_BOOK.md`](../design/PLUGIN_VIEW_DESIGN_BOOK.md) §8 — one SDK editor contract (declarative / panel / canvas) with host-owned chrome, replacing the hard-coded `switch` over built-in plugin ids and the "type a class name" install field.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 300 | [PluginEditorFactory SDK Contract, PluginManifest, Deprecate PluginUI](300-plugineditorfactory-sdk-contract-pluginmanifest-and-deprecation-of-orphaned-pluginui.md) | 🟠 High | Plugin View |
| 301 | [Host Honours the Editor Contract: Standard Chrome Around Editors](301-host-honours-the-editor-contract-standard-chrome-around-declarative-panel-canvas-editors.md) | 🟠 High | Plugin View |
| 302 | [Migrate Built-In Plugin Views to the Contract, Delete the Switch](302-migrate-built-in-plugin-views-onto-the-editor-contract-and-delete-the-pluginviewcontroller-switch.md) | 🟡 Medium | Plugin View |
| 303 | [Plugin Browser and Drag-a-JAR Install Flow](303-plugin-browser-and-drag-a-jar-install-flow-retire-the-type-a-class-name-field.md) | 🟡 Medium | Plugin View |
| 304 | [Remove the Deprecated PluginUI and Class-Name Install Fallback](304-remove-the-deprecated-pluginui-and-the-legacy-class-name-install-fallback.md) | 🟢 Low | Plugin View |

### Settings View (one searchable surface)

Operationalises [`SETTINGS_VIEW_DESIGN_BOOK.md`](../design/SETTINGS_VIEW_DESIGN_BOOK.md) §7 — collapses four scattered dialogs into one searchable Rail & Pane surface over a uniform setting descriptor, with honest apply-class badges and scope labels.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 305 | [Setting Descriptor Model Backing the Existing SettingsDialog](305-setting-descriptor-model-backing-the-existing-settings-dialog.md) | 🟠 High | Settings |
| 306 | [Rail & Pane Settings Shell with Search and Per-Setting Reset](306-rail-and-pane-settings-shell-with-search-and-per-setting-reset.md) | 🟠 High | Settings |
| 307 | [Absorb the Audio Device Dialog into the Audio Category](307-absorb-the-audio-device-dialog-into-the-audio-category.md) | 🟡 Medium | Settings |
| 308 | [Absorb the Metronome and Backup Dialogs into Categories](308-absorb-metronome-recording-and-backup-dialogs-into-settings-categories.md) | 🟡 Medium | Settings |
| 309 | [Scope Labels, Import / Export Profiles, and First-Run Wizard](309-setting-scope-labels-import-export-profiles-and-first-run-wizard.md) | 🟡 Medium | Settings |

## Functional Completion (Session Reliability Design Books)

Operationalises the five **session reliability** design books distilled from a 10-area code audit of the shipping tree: [`AUDIO_ENGINE_WIRING_DESIGN_BOOK.md`](../design/AUDIO_ENGINE_WIRING_DESIGN_BOOK.md), [`RECORDING_RELIABILITY_DESIGN_BOOK.md`](../design/RECORDING_RELIABILITY_DESIGN_BOOK.md), [`PERSISTENCE_INTEGRITY_DESIGN_BOOK.md`](../design/PERSISTENCE_INTEGRITY_DESIGN_BOOK.md), [`FAILURE_SURFACING_DESIGN_BOOK.md`](../design/FAILURE_SURFACING_DESIGN_BOOK.md), and [`INTERACTION_COMPLETENESS_DESIGN_BOOK.md`](../design/INTERACTION_COMPLETENESS_DESIGN_BOOK.md). Where the UI overhaul (260–288) made the DAW *look* right and the companion books (289–309) made its surfaces *behave* right, these make it *function*: the audit found a chrome-complete app whose engine never receives the project, whose recordings never reach disk, whose reopened projects come back silent, and whose failures are invisible. Each book divides the work by guarantee, not by surface, and ships a staged migration path; one story per stage.

### Audio Engine Wiring (the audible core)

Operationalises [`AUDIO_ENGINE_WIRING_DESIGN_BOOK.md`](../design/AUDIO_ENGINE_WIRING_DESIGN_BOOK.md) §8 — every sound-making promise of the UI is honoured by the engine: engine ⇄ project wiring, transport truth, backend truth, one RT-safe metering tap bus feeding every meter and analyzer, one plugin world, the live mastering chain, and mixer control truth.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 314 | [Wire the Audio Engine to the Live Project: Transport, Mixer, and Tracks](314-wire-the-audio-engine-to-the-live-project.md) | 🔴 Critical | Engine Wiring |
| 315 | [Transport Truth: Engine-Driven Clock, Loop Precision, and Stop Semantics](315-transport-truth-engine-clock-loop-and-stop-semantics.md) | 🟠 High | Engine Wiring |
| 316 | [ASIO as the Production Streaming Path](316-asio-as-the-production-streaming-path.md) | 🟠 High | Engine Wiring |
| 317 | [Fallback Backend Correctness and Honest Engine State](317-fallback-backend-correctness-and-honest-engine-state.md) | 🟠 High | Engine Wiring |
| 318 | [RT-Safe Metering Tap Bus Feeding Every Meter](318-rt-safe-metering-tap-bus.md) | 🟠 High | Engine Wiring |
| 319 | [Live Analyzer and Display Feeds: Retire the Synthetic Idle Animation](319-live-analyzer-and-display-feeds.md) | 🟠 High | Engine Wiring |
| 320 | [One Plugin World: Editors Join the Signal Path](320-one-plugin-world-editors-join-the-signal-path.md) | 🟠 High | Engine Wiring |
| 321 | [Master-Bus Inserts and the Live Mastering Chain](321-master-bus-inserts-and-live-mastering-chain.md) | 🟠 High | Engine Wiring |
| 322 | [Mixer Control Truth: One Model, Both Surfaces, Nothing Dead](322-mixer-control-truth-one-model-both-surfaces.md) | 🟠 High | Engine Wiring |

### Recording Reliability (capture to disk)

Operationalises [`RECORDING_RELIABILITY_DESIGN_BOOK.md`](../design/RECORDING_RELIABILITY_DESIGN_BOOK.md) §8 — a 2-hour session ends with all audio on disk: the capture-to-disk pipeline, RT-safety of the capture path, record-state integrity, multi-channel routing, device-loss rescue, and the capture workflows.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 323 | [Recorded Audio Reaches Disk: Segment Flush and Project-Relative Storage](323-recorded-audio-reaches-disk.md) | 🔴 Critical | Recording |
| 324 | [RT-Safe Capture Path](324-rt-safe-capture-path.md) | 🟠 High | Recording |
| 325 | [Record-State Integrity: Guards Against Lying States](325-record-state-integrity.md) | 🟠 High | Recording |
| 326 | [Multi-Channel Input Capture Routing](326-multichannel-input-capture-routing.md) | 🟠 High | Recording |
| 327 | [Device-Loss Detection and Take Rescue, Live](327-device-loss-detection-and-take-rescue.md) | 🟠 High | Recording |
| 328 | [Capture Workflows: Count-In, Punch, Loop Takes, Comping](328-capture-workflows-count-in-punch-loop-takes.md) | 🟠 High | Recording |
| 350 | [Take Directory Ownership for Reused Recording Pipelines](350-take-directory-ownership-for-reused-recording-pipelines.md) | 🟡 Medium | Recording |
| 352 | [Stable Audio Device Identity for Hot-Plug Matching](352-stable-audio-device-identity.md) | 🟡 Medium | Recording |
| 481 | [PortAudio's Own Status Flags Reach the Take's Dropouts and the Xruns Count](future/481-portaudio-status-flags-reach-the-takes-dropouts-and-the-xruns-count.md) | 🟡 Medium | Recording |
| 482 | [A Clock Event Inside a Take Is Marked Even When Seen After the Stop](future/482-a-clock-event-inside-a-take-is-marked-even-when-seen-after-the-stop.md) | 🟡 Medium | Recording |
| 486 | [An Input Beside the Stream Stalled Inside a Delivery Still Gets Its Input-Stopped Line](future/486-an-input-beside-the-stream-stalled-inside-a-delivery-still-gets-its-input-stopped-line.md) | 🟡 Medium | Recording |
| 488 | [An Error From the Capture Thread's Warning Sink Never Skips the Take's Seal](future/488-an-error-from-the-capture-threads-warning-sink-never-skips-the-takes-seal.md) | 🟢 Low | Recording |

### Persistence Integrity (round-trip fidelity)

Operationalises [`PERSISTENCE_INTEGRITY_DESIGN_BOOK.md`](../design/PERSISTENCE_INTEGRITY_DESIGN_BOOK.md) §8 — save it, reopen it, it's still there: audio and MIDI round-trip, atomic writes and autosave snapshot isolation, journal-on-by-default recovery, the app-exit protocol, and settings truth. Extends [`PROJECT_MANAGER_DESIGN_BOOK.md`](../design/PROJECT_MANAGER_DESIGN_BOOK.md).

| # | Story | Priority | Area |
|---|-------|----------|------|
| 329 | [Audio Reloads on Project Open](329-audio-reloads-on-project-open.md) | 🔴 Critical | Persistence |
| 330 | [MIDI and Transport Settings Round-Trip](330-midi-and-transport-settings-round-trip.md) | 🟠 High | Persistence |
| 331 | [Atomic Saves and Autosave Snapshot Isolation](331-atomic-saves-and-autosave-isolation.md) | 🟠 High | Persistence |
| 332 | [Journaled Persistence On by Default, Recovery on Every Open Path](332-journaled-persistence-on-by-default.md) | 🟠 High | Persistence |
| 333 | [The App-Exit Protocol: Close Guard, Save As, Lock Lifecycle](333-app-exit-protocol-and-save-as.md) | 🟠 High | Persistence |
| 334 | [Full-State Persistence: Plugin Inserts, Take Stacks, Tempo Map](334-full-state-persistence-inserts-takes-tempo-map.md) | 🟠 High | Persistence |
| 335 | [Settings Truth: Every Setting Read by the Thing It Claims to Control](335-settings-truth-cleanup.md) | 🟡 Medium | Persistence |
| 490 | [The Save Checkpoint Tests Hold on a Loaded Machine](future/490-the-save-checkpoint-tests-hold-on-a-loaded-machine.md) | 🟡 Medium | Persistence |

### Failure Surfacing (no silent failures)

Operationalises [`FAILURE_SURFACING_DESIGN_BOOK.md`](../design/FAILURE_SURFACING_DESIGN_BOOK.md) §8 — no silent failures, no button does nothing: global exception visibility, the RT-safe error channel, engine health surfaces, production notification injection, the dialog-dismissibility contract, and insert-chain fault eviction.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 313 | [Unbrick First-Time Setup: Dismissible Wizard Host, Outcome Ordering, and Apply Error Containment](313-unbrick-first-time-setup-dismissible-wizard-host-and-outcome-ordering.md) | 🔴 Critical | Failure Surfacing |
| 336 | [Global Exception Visibility: Handlers, Log Sink, Notification Bridge](336-global-exception-visibility.md) | 🔴 Critical | Failure Surfacing |
| 337 | [RT-Safe Error Channel and Callback Guards](337-rt-error-channel-and-callback-guards.md) | 🔴 Critical | Failure Surfacing |
| 338 | [Engine Health: Watchdog, Xrun Counter, Clock and State Surfaces](338-engine-health-watchdog-and-status-surfaces.md) | 🟠 High | Failure Surfacing |
| 339 | [Production Notification Injection and Dialog-Dismissibility Conformance](339-production-notification-injection-and-dialog-conformance.md) | 🟠 High | Failure Surfacing |
| 340 | [Insert-Chain Concurrency and Fault Eviction](340-insert-chain-concurrency-and-fault-eviction.md) | 🟠 High | Failure Surfacing |
| 487 | [A Play During a Device-Loss Declaration Never Ends the Loss With No Stream Open](future/487-a-play-during-a-device-loss-declaration-never-ends-the-loss-with-no-stream-open.md) | 🟡 Medium | Failure Surfacing |
| 494 | [An Insert Edit While the Transport Rolls Changes Only the Edited Channel, Without a Click](future/494-an-insert-edit-while-the-transport-rolls-changes-only-the-edited-channel-without-a-click.md) | 🟠 High | Failure Surfacing |
| 495 | [The Audio Thread Reads a Channel's Sends, the Plugin Lanes and the Mixer's Channel Lists From Published Snapshots](future/495-the-audio-thread-reads-a-channels-sends-the-plugin-lanes-and-the-mixers-channel-lists-from-published-snapshots.md) | 🟡 Medium | Failure Surfacing |

### Interaction Completeness (every control real)

Operationalises [`INTERACTION_COMPLETENESS_DESIGN_BOOK.md`](../design/INTERACTION_COMPLETENESS_DESIGN_BOOK.md) §8 — every control does something real and every visual tells the truth: arrangement navigation, waveform and clip visual truth, drag-drop feedback, shortcut safety, menu truth, MIDI editing parity, and render economy.

| # | Story | Priority | Area |
|---|-------|----------|------|
| 341 | [Arrangement Navigation: Zoom That Zooms, Scrolling, Minimap](341-arrangement-navigation-zoom-scroll-minimap.md) | 🟠 High | Interaction |
| 342 | [Waveform and Clip Visual Truth](342-waveform-and-clip-visual-truth.md) | 🟡 Medium | Interaction |
| 343 | [Drag-and-Drop Feedback Rendered, Import Off the FX Thread](343-drag-drop-feedback-rendered-and-async-import.md) | 🟠 High | Interaction |
| 344 | [Shortcut Safety and Live Rebinding](344-shortcut-safety-and-live-rebinding.md) | 🟠 High | Interaction |
| 345 | [Menu Truth and Export Reachability](345-menu-truth-and-export-reachability.md) | 🟡 Medium | Interaction |
| 346 | [MIDI Clip Editing Parity in the Arrangement](346-midi-clip-editing-parity.md) | 🟡 Medium | Interaction |
| 347 | [Render Economy and Motion Conformance](347-render-economy-and-motion-conformance.md) | 🟡 Medium | Interaction |
| 493 | [A Stored Shortcut Conflict Is Resolved When Shortcuts Load](future/493-a-stored-shortcut-conflict-is-resolved-when-shortcuts-load.md) | 🟡 Medium | Interaction |

## Code Quality & Refactoring

| # | Story | Priority | Area |
|---|-------|----------|------|
| 093 | [Extract Remaining Responsibilities from MainController](093-extract-remaining-main-controller.md) | 🟠 High | Refactoring |
| 094 | [Split EditorView into MIDI and Audio Editor Components](094-split-editor-view.md) | 🟠 High | Refactoring |
| 095 | [Extract Clip and Waveform Rendering from ArrangementCanvas](095-extract-arrangement-canvas-renderers.md) | 🟡 Medium | Refactoring |
| 198 | [Decompose God-Class Controllers](198-decompose-god-class-controllers.md) | 🟠 High | Refactoring |
| 199 | [Replace Static Singletons with Dependency Injection](199-replace-static-singletons-with-di.md) | 🟠 High | Refactoring |
| 200 | [Tighten module-info Exports](200-tighten-module-info-exports.md) | 🟡 Medium | Refactoring |
| 201 | [Immutable Record Domain Models](201-immutable-record-domain-models.md) | 🟡 Medium | Refactoring |
| 202 | [Sealed Event Hierarchy](202-sealed-event-hierarchy.md) | 🟡 Medium | Refactoring |
| 203 | [Central Typed Event Bus](203-central-typed-event-bus.md) | 🟠 High | Refactoring |
| 283 | [Wire EventBus Publishers in Core Action Classes](283-wire-eventbus-publishers-in-core-actions.md) | 🟠 High | Events |
| 284 | [Extract GpuCanvasView Base from Display Region-Shell Boilerplate](284-gpu-canvas-view-extract-display-shell.md) | 🟢 Low | Refactoring |

## Performance

| # | Story | Priority | Area |
|---|-------|----------|------|
| 035 | [Track Freeze and Unfreeze for CPU Management](035-track-freeze.md) | 🟡 Medium | Performance |
| 204 | [ZGC Tuning and Buffer-Pool Recycling](204-zgc-tuning-buffer-pool-recycling.md) | 🟡 Medium | Performance |
| 205 | [Virtual Threads for Non-Realtime Workloads](205-virtual-threads-for-non-realtime.md) | 🟡 Medium | Performance |
| 206 | [Rendered-Track Cache (Persistent Frozen-Track Audio)](206-rendered-track-cache.md) | 🟡 Medium | Performance |
| 250 | [Migrate SoundWaveTelemetry RoomTelemetryDisplay to GpuCanvas (First daw-fx Consumer)](250-migrate-room-telemetry-display-to-gpu-canvas.md) | 🟠 High | GPU |
| 251 | [Migrate Real-Time Level / Loudness / Input Meters to GpuCanvas](251-migrate-realtime-meters-to-gpu-canvas.md) | 🟡 Medium | GPU |
| 252 | [Migrate Real-Time Spectrum / Correlation / Tuner Analyzers to GpuCanvas](252-migrate-realtime-analyzers-to-gpu-canvas.md) | 🟡 Medium | GPU |
| 253 | [Migrate WaveformDisplay and Browser Sample Thumbnails to GpuCanvas](253-migrate-waveform-displays-to-gpu-canvas.md) | 🟡 Medium | GPU |
| 254 | [Migrate SpatialPannerDisplay (3D Object Position View) to GpuCanvas](254-migrate-spatial-panner-display-to-gpu-canvas.md) | 🟡 Medium | GPU |

## Testing & CI

| # | Story | Priority | Area |
|---|-------|----------|------|
| 207 | [Headless Audio Test Harness for Deterministic CI Runs](207-headless-audio-test-harness.md) | 🟠 High | Testing |
| 208 | [JavaFX Snapshot / Visual Regression Testing](208-javafx-snapshot-visual-regression-testing.md) | 🟡 Medium | Testing |
| 209 | [Long-Running Render Test Profile for End-to-End Exports](209-long-running-render-test-profile.md) | 🟡 Medium | Testing |
| 210 | [Plugin DSP Regression Test Framework (Golden-File Audio)](210-plugin-dsp-regression-test-framework.md) | 🟠 High | Testing |
| 492 | [Slow Test Classes Run on CI, Not in the Default Local Build](492-slow-test-classes-run-on-ci-not-in-the-default-local-build.md) | 🟠 High | Testing |

## Audio Processing

| # | Story | Priority | Area |
|---|-------|----------|------|
| 042 | [Audio Time-Stretching and Pitch-Shifting](042-time-stretch-pitch-shift.md) | 🟡 Medium | DSP |
| 036 | [Tempo and Time Signature Changes Along the Timeline](036-tempo-changes.md) | 🟡 Medium | Transport |
| 012 | [Track Grouping and Folder Tracks](012-track-grouping-and-folders.md) | 🟡 Medium | Arrangement |

## Reflection & Annotations

| # | Story | Priority | Area |
|---|-------|----------|------|
| 107 | [Annotation-Driven Processor Parameter Discovery](107-annotation-driven-processor-parameter-discovery.md) | 🟠 High | Plugins |
| 108 | [Reflective Processor Registry and Insert Factory](108-reflective-processor-registry-insert-factory.md) | 🟠 High | Plugins |
| 109 | [Reflection-Based Real-Time Safety Verification](109-reflection-real-time-safety-verification.md) | 🟠 High | Audio Engine |
| 110 | [Reflective Preset Serializer for Processors](110-reflective-preset-serializer-for-processors.md) | 🟡 Medium | Plugins |
| 111 | [Dynamic Plugin Capability Introspection](111-dynamic-plugin-capability-introspection.md) | 🟡 Medium | Plugins |
| 112 | [Annotation-Driven Built-In Plugin Metadata](112-annotation-driven-built-in-plugin-metadata.md) | 🟡 Medium | Plugins |
| 113 | [Reflective Parameter Binding for Automation](113-reflective-parameter-binding-for-automation.md) | 🟡 Medium | Automation |
| 114 | [Reflection-Powered Processor Test Harness](114-reflection-powered-processor-test-harness.md) | 🟡 Medium | Testing |

## Native Libraries / FFM

| # | Story | Priority | Area |
|---|-------|----------|------|
| 115 | [Integrate libogg/libvorbis Native Build](115-integrate-libogg-libvorbis-native-build.md) | 🟡 Medium | FFM |
| 116 | [Portable FFM Bindings for libvorbis](116-portable-ffm-bindings-for-libvorbis.md) | 🟡 Medium | FFM |
| 117 | [OGG Vorbis Import via FFM](117-ogg-vorbis-import-via-ffm.md) | 🟡 Medium | FFM |
| 118 | [Bundle libogg/libvorbis with Distribution](118-bundle-libogg-libvorbis-with-distribution.md) | 🟡 Medium | FFM |
| 119 | [Remove Vendored RoomAcousticPP Source](119-remove-vendored-roomacousticpp-source.md) | 🟡 Medium | FFM |
| 224 | [Build and Bundle the asioshim.dll Native Library with the Distribution](224-build-and-bundle-asioshim-native-library.md) | 🟠 High | FFM |
| 256 | [Build asioshim.dll in CI and Bundle it into the Windows Distribution](256-bundle-asioshim-dll-into-windows-distribution.md) | 🟠 High | FFM |
| 348 | [PortAudio Never Loads on Windows: DLL Name Mismatch and NativeLibraryLoader Adoption](348-portaudio-dll-name-mismatch-and-loader-adoption.md) | 🟠 High | FFM |
| 349 | [PortAudio Rung Lifecycle Ownership and Bounded Control Thread](349-portaudio-rung-lifecycle-ownership-and-bounded-control-thread.md) | 🟠 High | FFM |
| 491 | [The Launched Application Loads Its Bundled Native Libraries](future/491-the-launched-application-loads-its-bundled-native-libraries.md) | 🟠 High | FFM |
