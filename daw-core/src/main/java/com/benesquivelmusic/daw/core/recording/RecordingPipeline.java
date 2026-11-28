package com.benesquivelmusic.daw.core.recording;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.audio.CountInSchedule;
import com.benesquivelmusic.daw.core.audio.InputRouting;
import com.benesquivelmusic.daw.core.comping.CompRegion;
import com.benesquivelmusic.daw.core.comping.CompileCompAction;
import com.benesquivelmusic.daw.core.comping.TakeComping;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.core.transport.TransportState;
import com.benesquivelmusic.daw.sdk.audio.RoundTripLatency;
import com.benesquivelmusic.daw.sdk.audio.DeviceId;
import com.benesquivelmusic.daw.sdk.transport.PunchRegion;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Orchestrates the recording pipeline by connecting the {@link AudioEngine},
 * {@link Transport}, and a per-track {@link RecordingSession} streaming real
 * WAV segments to disk (Recording Reliability book §4.1, Appendix A; story 323).
 *
 * <p><strong>Topology (book §2.3 — one writer per byte).</strong></p>
 * <pre>
 *   audio callback ──► CaptureRing (SPSC, preallocated) ──► "capture-flush" thread
 *   (claim, copy,       one slot per block, header stamped   (CaptureFlushService: route, gate,
 *    stamp, publish)    with frame/beat/punch/loop)           TrackCapture → RecordingSession →
 *                                                             SegmentWriter → segment-NNN.wav + take.manifest)
 * </pre>
 * The callback writes ring slots only. The flush thread creates, writes and
 * deletes the take's segment files and its manifest, and writes the
 * sessions' staging blocks and the ring's read index; no thread keeps a copy
 * of the captured audio in memory. The caller thread (FX in the app) runs
 * the take's lifecycle — {@link #prepare(long)}, {@link #beginCapture()} or
 * {@link #cancelStart()}, then {@link #requestStop()} and
 * {@link #completeStop()} — and none of those touches storage or waits for
 * the flush thread: what that thread does is reported through signals a
 * holder cannot complete (the take's readiness, the thread's termination,
 * {@link #earlySeal()}). {@code completeStop()} reads what the flush thread
 * wrote, and adds clips and take lanes to {@link Track}s ({@code addClip},
 * {@code getTakeComping().addTakeLane}), only once the flush thread has terminated; until
 * then the pipeline stays
 * {@linkplain #isFinalizationPending() finalization pending}. When the flush
 * thread seals the take on its own — disk exhaustion, a write failure — it
 * completes {@link #earlySeal()} and does nothing more: the callback stays
 * installed, the transport keeps its state and every later block is
 * discarded until the caller's {@code requestStop()}.</p>
 *
 * <p>The pipeline supports:</p>
 * <ul>
 *   <li><strong>Count-in</strong> — A {@link CountInSchedule} handed to
 *       {@link #beginCapture(Runnable, CountInSchedule)}: the render thread
 *       plays its clicks on the engine's frame clock while the playhead holds
 *       at the record position, and at the count-in's end the render thread
 *       itself puts the transport in recording and opens the capture start
 *       gate (story 328, Recording Reliability book §5.6). The configured
 *       {@link CountInMode} is the caller's to turn into a schedule.</li>
 *   <li><strong>Input monitoring</strong> — Routes the audio input through the
 *       track's mixer channel so the performer can hear themselves in real time
 *       (see {@link InputMonitoringMode}).</li>
 *   <li><strong>Punch-in/punch-out</strong> — Records only within a specified
 *       beat range on the timeline (see {@link PunchRange}), or sample-accurately
 *       within the transport's frame-based {@link PunchRegion}. The gating math
 *       runs on the flush thread from each block's header snapshot.</li>
 *   <li><strong>Loop-record</strong> — Each loop lap becomes a {@link TakeLane}
 *       of the armed track's {@link TakeComping} (the one take model, book
 *       §3.5); wrap detection and lap finalisation run on the flush thread,
 *       the lanes are ingested by {@link #completeStop()}.</li>
 * </ul>
 *
 * <p>Usage:</p>
 * <ol>
 *   <li>Call {@link #prepare(long)} to read the take's anchor, flag the armed
 *       tracks, create the ring and the per-track captures, and start the
 *       flush thread, which creates the take's files — the take directory,
 *       each armed track's first segment, the initial manifest — and then
 *       completes the readiness stage {@code prepare(long)} returned. Nothing is
 *       captured yet: capture must not begin before the files exist, because
 *       by default the ring holds only the blocks that cover
 *       {@link CaptureRing#DEFAULT_HANDOFF_TOLERANCE} (250 ms) of audio,
 *       rounded up to a power-of-two slot count of at least
 *       {@link CaptureRing#MIN_SLOTS} (with 256-frame blocks at 48 kHz: 47
 *       blocks, rounded up to 64 slots, about 341 ms), and a slow disk would
 *       overflow it while the files were still being created.</li>
 *   <li>Once readiness has completed normally, call {@link #beginCapture()}
 *       to wire the audio engine's recording callback, start the engine and
 *       put the transport in recording. Otherwise — readiness failed, or the
 *       user cancelled meanwhile — call {@link #cancelStart()}: the flush
 *       thread deletes the segment and manifest files it created for the
 *       take, and each track directory it created, if that leaves it empty
 *       (best-effort: what an I/O error keeps from being deleted is left and
 *       the error logged);
 *       the take directory — even one it had to create — is left for its
 *       caller. A start is all-or-nothing: a {@code beginCapture()} that
 *       fails is rolled back the same way, and rethrows. (If a throwable
 *       that escaped that thread's drain loop had already sealed the take
 *       early and ended the thread, either discard deletes nothing and that
 *       take stays as it was sealed: {@link #cancelStart()}.) Either way the
 *       next {@link #prepare(long)} of the same pipeline is refused until that
 *       thread has marked itself terminated
 *       ({@link CaptureFlushService#isTerminated()}; {@link #termination()}
 *       completes right after).</li>
 *   <li>Audio data flows from {@link AudioEngine#processBlock} through the
 *       recording callback into the ring, and from there through the flush
 *       thread into each track's session.</li>
 *   <li>Call {@link #requestStop()} to remove the callback, clear the
 *       recording flags, stop the transport and ask the flush thread to seal
 *       every segment and the manifest; it returns the flush thread's
 *       termination signal at once. Once that signal has completed, call
 *       {@link #completeStop()}, which creates {@link AudioClip}s
 *       referencing <em>every</em> sealed segment of the take in manifest
 *       order.</li>
 * </ol>
 *
 * <p>The {@code outputDirectory} passed to the constructor is the take
 * directory (in the app: {@code <project>/audio/takes/<stamp>_take-NNNN},
 * allocated by {@link TakeDirectories}); segments land under
 * {@code <take>/<trackId>/}, the manifest at {@code <take>/take.manifest}.</p>
 */
public final class RecordingPipeline {

    private final AudioEngine audioEngine;
    private final Transport transport;
    private final AudioFormat format;
    /** Rate of the project timeline's frame-based punch coordinates. */
    private final double projectSampleRate;
    private final Path outputDirectory;
    private final List<Track> armedTracks;
    private final CountInMode countInMode;
    private final InputMonitoringMode monitoringMode;
    private final PunchRange punchRange;
    private final Map<Track, TrackCapture> captures = new LinkedHashMap<>();
    private final Map<Track, AudioClip> recordedClips = new LinkedHashMap<>();
    /** The take lanes a loop-record take's {@link #completeStop()} added, per track (book §3.5). */
    private final Map<Track, List<TakeLane>> recordedTakeLanes = new LinkedHashMap<>();
    /**
     * Each track's comp selection as it was immediately before this take's
     * laps were ingested (story 328 review): what the caller's undo of the
     * take restores, since ingesting the take's default region deselects
     * whatever earlier regions it overlaps.
     */
    private final Map<Track, List<CompRegion>> compSelectionBeforeIngestion = new LinkedHashMap<>();

    /**
     * The current take's ring and flush service, or the last take's until
     * the next {@link #prepare(long)}. Written on the caller thread; volatile
     * for the getters any thread may call. The audio thread reads neither:
     * each take's {@link CaptureCallback} carries its own.
     */
    private volatile CaptureRing ring;
    private volatile CaptureRing[] inputRings = new CaptureRing[0];
    private final java.util.Map<Track, Integer> captureWidths = new java.util.HashMap<>();
    private volatile CaptureFlushService flush;
    /**
     * Armed tracks recording their graph instrument; ring source
     * {@code i + 1}. Caller thread only: {@link #beginCapture()} hands the
     * take's {@link CaptureCallback} a copy.
     */
    private Track[] instrumentTracks = new Track[0];
    /**
     * The tempo read when {@link #prepare(long)} ran — the one the take's anchor
     * frame is computed at, and the one the take's {@link CaptureCallback}
     * converts each block's beat position to a start frame with.
     */
    private double takeTempoBpm;
    private boolean loopRecord;
    /**
     * A take is being prepared: set by {@link #prepare(long)}, cleared by
     * {@link #beginCapture()}, {@link #cancelStart()} and the rollback of a
     * failed start.
     */
    private volatile boolean preparing;
    private volatile boolean active;
    /**
     * A {@link #requestStop()} has begun and {@link #completeStop()} has not
     * yet returned the take's clips: set before the stop's one-shot side
     * effects, cleared when the clips are built.
     */
    private volatile boolean finalizationPending;
    /**
     * The tempo the take's clips are built at: read by the
     * {@link #requestStop()} that began the finalisation, so the
     * {@link #completeStop()} that completes it builds the clips of the take
     * as it was stopped, even if the tempo has changed since.
     */
    private double clipTempoBpm;
    /** The lookup of {@link #completeStop()}: no clip has audio that was read back. */
    private static final Function<List<String>, float[][]> NO_RECORDED_AUDIO = segmentPaths -> null;
    private boolean allInputsMuted;
    private double recordingStartBeat;
    private long recordingStartFrame;
    private boolean recordingStartIsAPunchIn;
    /**
     * The transport's position when {@link #prepare(long)} read the anchor;
     * {@link #beginCapture()} puts the transport back there if it moved while
     * the take was being prepared and the transport is not rolling — stopped
     * or paused — when capture begins.
     */
    private double preparedPositionBeats;
    /**
     * The take's baseline of the engine's
     * {@linkplain AudioEngine#getCaptureHaltGeneration() capture-halt
     * generation}, read by the caller and handed to
     * {@link #prepare(long)}. A {@link #beginCapture()} that
     * reads another value overlapped a device-loss halt and is rejected.
     * Caller thread only.
     */
    private long preparedCaptureHaltGeneration;
    /**
     * The count-in {@link #beginCapture(Runnable, CountInSchedule)} hands to
     * the one start body, {@link #beginCapture(Runnable)}, which consumes it
     * at once. Caller thread only. (The contract test pins that body's
     * instruction orders by descriptor and counts its callback installation
     * across every {@code beginCapture}, so the start sequence exists once
     * and the overload passes its schedule here rather than duplicating it.)
     */
    private CountInSchedule startCountIn;
    /**
     * The current take's count-in, from its installation until the take ends;
     * {@code null} for a take that began capture at once. Cancelled by the
     * start's rollback and by {@link #requestStop(TakeManifest.SealedBy)}.
     */
    private volatile CountInSchedule countInSchedule;

    /** What a start rejected by a device-loss halt rethrows: the user reads it in the abort report. */
    static final String DEVICE_LOST_DURING_START_MESSAGE =
            "the audio device was lost while the take was starting";

    private Duration maxSegmentDuration = RecordingSession.DEFAULT_MAX_SEGMENT_DURATION;
    private long maxSegmentBytes = RecordingSession.DEFAULT_MAX_SEGMENT_BYTES;
    private Duration forceCadence = SegmentWriter.DEFAULT_FORCE_CADENCE;
    private LongSupplier nanoClock = System::nanoTime;
    private Consumer<String> warningSink;
    /** Where the lanes' peak snapshots go; {@code null} until one is set — no snapshot is built then. */
    private Consumer<CapturePeakSnapshot> peakSnapshotSink;
    private DiskHeadroomWatch diskHeadroomWatch;
    private int ringSlots;
    private SegmentWriter.ChannelOpener channelOpener = SegmentWriter.CREATE_NEW_CHANNEL;
    private TrackCapture.SessionFactory sessionFactory = this::newSession;
    /** Test seam ({@link #setRollbackFault}); run inside the start rollback. */
    private Runnable rollbackFault;

    /**
     * Driver round-trip latency to compensate for when finalizing recorded
     * clips — typically populated from {@code AudioBackend.reportedLatency()}
     * once per opened stream by the application layer. Defaults to
     * {@link RoundTripLatency#UNKNOWN} (zero compensation).
     */
    private RoundTripLatency reportedLatency = RoundTripLatency.UNKNOWN;
    private boolean reportedLatencyConfigured;
    private DeviceId reportedLatencyDevice;
    /**
     * Whether the pipeline applies driver round-trip compensation. Mirrors
     * the "Apply latency compensation to recorded takes" toggle in the
     * Audio Settings dialog. Default is {@code true} — Pro Tools / Logic /
     * Cubase / Reaper all default to compensating.
     */
    private boolean applyLatencyCompensation = true;
    /**
     * Resolved compensation frames captured at {@link #prepare(long)} so the
     * value cannot drift mid-session if the user toggles the dialog or
     * the device re-reports its latency. {@code 0} means no compensation
     * is applied to recorded clip start positions.
     */
    private long resolvedCompensationFrames;

    /**
     * Creates a new recording pipeline with default settings (no count-in,
     * monitoring off, no punch range).
     * The project's punch coordinates are assumed to use the stream rate;
     * use the overload accepting {@code projectSampleRate} when they differ.
     *
     * @param audioEngine     the audio engine providing input audio
     * @param transport       the transport controlling playback/recording state
     * @param format          the format the engine is streaming — the stream's,
     *                        not the project's, where the two differ. The
     *                        take is built from it: each ring slot holds its
     *                        {@code bufferSize} frames, so a delivered block
     *                        that is longer is truncated to that (counted,
     *                        and recorded in the manifest); the segment
     *                        headers, the rate each clip declares, the clip
     *                        lengths and every frame position are computed
     *                        at its sample rate
     * @param outputDirectory the take directory for recording segment files
     * @param armedTracks     the tracks armed for recording (must not be empty)
     */
    public RecordingPipeline(AudioEngine audioEngine, Transport transport,
                             AudioFormat format, Path outputDirectory,
                             List<Track> armedTracks) {
        this(audioEngine, transport, format, outputDirectory, armedTracks,
                CountInMode.OFF, InputMonitoringMode.OFF, null);
    }

    /**
     * Creates a new recording pipeline with full configuration.
     * The project's punch coordinates are assumed to use the stream rate;
     * use the overload accepting {@code projectSampleRate} when they differ.
     *
     * @param audioEngine     the audio engine providing input audio
     * @param transport       the transport controlling playback/recording state
     * @param format          the format the engine is streaming — the stream's,
     *                        not the project's, where the two differ. The
     *                        take is built from it: each ring slot holds its
     *                        {@code bufferSize} frames, so a delivered block
     *                        that is longer is truncated to that (counted,
     *                        and recorded in the manifest); the segment
     *                        headers, the rate each clip declares, the clip
     *                        lengths and every frame position are computed
     *                        at its sample rate
     * @param outputDirectory the take directory for recording segment files
     * @param armedTracks     the tracks armed for recording (must not be empty)
     * @param countInMode     the count-in mode (number of bars before recording)
     * @param monitoringMode  the input monitoring mode
     * @param punchRange      the punch-in/punch-out range, or {@code null} for no punch recording
     */
    public RecordingPipeline(AudioEngine audioEngine, Transport transport,
                             AudioFormat format, Path outputDirectory,
                             List<Track> armedTracks,
                             CountInMode countInMode,
                             InputMonitoringMode monitoringMode,
                             PunchRange punchRange) {
        this(audioEngine, transport, format,
                Objects.requireNonNull(format, "format must not be null").sampleRate(),
                outputDirectory, armedTracks, countInMode, monitoringMode, punchRange);
    }

    /**
     * Creates a pipeline with default settings and an explicit project rate.
     *
     * @param audioEngine     the audio engine providing input audio
     * @param transport       the transport controlling playback/recording state
     * @param format          the live stream format used for ring slots, segments and clip metadata
     * @param projectSampleRate the project timeline rate at which transport punch frames are expressed
     * @param outputDirectory the take directory for recording segment files
     * @param armedTracks     the tracks armed for recording (must not be empty)
     */
    public RecordingPipeline(AudioEngine audioEngine, Transport transport,
                             AudioFormat format, double projectSampleRate, Path outputDirectory,
                             List<Track> armedTracks) {
        this(audioEngine, transport, format, projectSampleRate, outputDirectory, armedTracks,
                CountInMode.OFF, InputMonitoringMode.OFF, null);
    }

    /**
     * Creates a pipeline with full configuration and an explicit project rate.
     * The take's frame positions use the stream's rate; transport punch bounds
     * are converted from the project's rate when preparing the anchor and
     * stamping each block, so live punch edits keep their timeline times.
     *
     * @param audioEngine     the audio engine providing input audio
     * @param transport       the transport controlling playback/recording state
     * @param format          the live stream format used for ring slots, segments and clip metadata
     * @param projectSampleRate the project timeline rate at which transport punch frames are expressed;
     *                          finite and positive
     * @param outputDirectory the take directory for recording segment files
     * @param armedTracks     the tracks armed for recording (must not be empty)
     * @param countInMode     the count-in mode
     * @param monitoringMode  the input monitoring mode
     * @param punchRange      the beat-based punch range, or {@code null}
     */
    public RecordingPipeline(AudioEngine audioEngine, Transport transport,
                             AudioFormat format, double projectSampleRate, Path outputDirectory,
                             List<Track> armedTracks,
                             CountInMode countInMode,
                             InputMonitoringMode monitoringMode,
                             PunchRange punchRange) {
        this.audioEngine = Objects.requireNonNull(audioEngine, "audioEngine must not be null");
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
        this.format = Objects.requireNonNull(format, "format must not be null");
        if (!(projectSampleRate > 0) || !Double.isFinite(projectSampleRate)) {
            throw new IllegalArgumentException("projectSampleRate must be finite and positive: " + projectSampleRate);
        }
        this.projectSampleRate = projectSampleRate;
        this.outputDirectory = Objects.requireNonNull(outputDirectory, "outputDirectory must not be null");
        Objects.requireNonNull(armedTracks, "armedTracks must not be null");
        if (armedTracks.isEmpty()) {
            throw new IllegalArgumentException("At least one track must be armed for recording");
        }
        this.armedTracks = List.copyOf(armedTracks);
        this.countInMode = Objects.requireNonNull(countInMode, "countInMode must not be null");
        this.monitoringMode = Objects.requireNonNull(monitoringMode, "monitoringMode must not be null");
        this.punchRange = punchRange;
    }

    /**
     * Prepares a take — the first half of a start. Caller thread (FX in the
     * app); no storage I/O and no waiting. In order: capture the anchor
     * position, flag the armed tracks, resolve latency compensation,
     * allocate the {@link CaptureRing}, snapshot each track's routing into a
     * {@link TrackCapture} (with an unstarted lane-0 session), and construct
     * and start the take's {@link CaptureFlushService}. The
     * {@code capture-flush} thread then creates the take's files on its own —
     * the take directory, each armed track's {@code segment-000.wav.part},
     * the initial manifest — and the returned stage reports the outcome.
     * Meanwhile the pipeline is {@linkplain #isPreparing() preparing}: the
     * recording callback is not installed, and neither the engine nor the
     * transport has been touched.
     *
     * <p>The caller then does one of two things: once the stage has
     * completed normally, {@link #beginCapture()}; otherwise — the stage
     * failed, or the start is abandoned before capture began —
     * {@link #cancelStart()}.</p>
     *
     * <p><strong>The anchor.</strong> The take's anchor beat and frame are
     * read here, because the flush thread writes them into the initial
     * manifest and each capture carries them: the transport's punch region's
     * start when it has an enabled one, else this pipeline's punch range's
     * punch-in, else the transport's position. The transport's position is
     * remembered as well: when the transport is stopped or paused at
     * {@link #beginCapture()}, that call puts the transport back there if it
     * has moved, so a seek while the take is being prepared cannot separate
     * the take from where recording begins. A transport that is rolling at
     * {@code beginCapture()} is not put back, so an anchor read here from
     * the transport's position then differs from where capture begins by
     * about the time the preparation took (see {@code beginCapture()}).</p>
     *
     * <p><strong>The device-loss fence</strong> (story 327, PR #982 review
     * r4297840180). The take keeps a baseline of the engine's
     * {@linkplain AudioEngine#getCaptureHaltGeneration() capture-halt
     * generation}, and its {@link #beginCapture()} rejects the start if the
     * generation has moved since: a device-loss halt
     * ({@link AudioEngine#haltRecordingCapture()}) ran after the baseline
     * was read. The caller reads the baseline and hands it in: a caller
     * that opens the take's stream before it prepares the take reads it
     * before that open, so that a halt of that stream between the open and
     * this call rejects the start as well — the record coordinator reads it
     * when Record is pressed; a caller that opens no stream for the take
     * reads it just before this call. A halt before the baseline was read is
     * not fenced.</p>
     *
     * <p>A failure here — a ring size the ring refuses, a session factory
     * that throws, a flush thread that cannot be started — rolls back what
     * this call did: the take's flush service, if one was created, is asked
     * to discard the take ({@link CaptureFlushService#requestAbort()},
     * without waiting; a flush thread that could not be started created
     * nothing, and its service is terminated already), the recording flags
     * are cleared and the pipeline is idle again; the failure is rethrown,
     * carrying anything the rollback threw as suppressed. A file that cannot
     * be created is not thrown here: the stage completes exceptionally with
     * it, once the flush thread has deleted the segment and manifest files
     * it created for the take, and each track directory it created, if that
     * leaves it empty (best-effort: what an I/O error keeps from being
     * deleted is left and the error logged); the take directory — even one
     * it had to create — is left for its caller. The rollback reaches only
     * what this call created, except that, when the take's first manifest
     * write fails before its rename lands, it also deletes whatever is at
     * {@code take.manifest} — such as a manifest an earlier take left in the
     * take directory — and at {@code take.manifest.tmp}, an empty directory
     * included (story 350).</p>
     *
     * <p>Refused, touching nothing, while a take is being prepared, while one
     * is recording, and while the previous take's
     * {@linkplain #isFinalizationPending() finalisation is pending}: the reset
     * at the top of a prepare would drop the captures, ring and flush service
     * that {@link #completeStop()} builds that take's clips from, while the
     * flush thread may still be writing them. Refused the same way after a
     * {@link #cancelStart()}, or after a {@link #beginCapture()} that failed
     * and was rolled back, until that take's {@code capture-flush} thread
     * has marked itself terminated ({@link CaptureFlushService#isTerminated()};
     * {@link #termination()} completes right after): that thread may
     * still be creating or deleting that take's files in the same take
     * directory. A second thread there could collide with them — a
     * {@code CREATE_NEW} of the same
     * {@code segment-000.wav.part} — or lose the new take's
     * {@code take.manifest} to the old thread's deletion (book §2.3: one
     * writer per byte). A failed {@code prepare(long)} leaves no such thread.</p>
     *
     * @param captureHaltGenerationBaseline the take's baseline of the
     *                                      engine's capture-halt generation,
     *                                      read by the caller (see "The
     *                                      device-loss fence")
     * @return the take's readiness ({@link CaptureFlushService#readiness()}):
     *         it completes normally on the {@code capture-flush} thread once
     *         every file exists and the thread is draining; or exceptionally,
     *         only once that thread has rolled back this take's files —
     *         deleting the segment and manifest files this take created, and
     *         each track directory it created, if that leaves it empty
     *         (best-effort: what an I/O error keeps from being deleted is
     *         left and the error logged); the take directory is left for
     *         the caller — and has terminated, with a
     *         {@link java.io.UncheckedIOException} (the take directory, a
     *         track directory, a segment or the manifest could not be
     *         created), an {@link IllegalArgumentException} (a bit depth other
     *         than 16, 24 or 32), another unchecked throwable as thrown, or a
     *         {@link java.util.concurrent.CancellationException} (the
     *         initialisation saw the start cancelled; a cancel it no longer
     *         sees leaves the stage completed normally and the take is
     *         discarded all the same). A holder cannot complete it. A
     *         dependent registered with a non-async method runs on the
     *         {@code capture-flush} thread, or on the registering thread if
     *         the stage has completed already: one that touches FX state only
     *         posts to the FX thread
     * @throws IllegalStateException if a take is being prepared, the pipeline is
     *                               active, its previous take's finalisation
     *                               is pending, or the flush thread of a take
     *                               that was cancelled, or whose failed
     *                               {@code beginCapture()} was rolled back,
     *                               has not terminated yet
     * @throws IllegalArgumentException if {@code captureHaltGenerationBaseline}
     *                                  is greater than the engine's
     *                                  capture-halt generation now — a value
     *                                  the engine has not reached (touching
     *                                  nothing)
     */
    public CompletionStage<Void> prepare(long captureHaltGenerationBaseline) {
        long generationNow = audioEngine.getCaptureHaltGeneration();
        if (captureHaltGenerationBaseline > generationNow) {
            throw new IllegalArgumentException("captureHaltGenerationBaseline " + captureHaltGenerationBaseline
                    + " is ahead of the engine's capture-halt generation " + generationNow);
        }
        if (finalizationPending) {
            throw new IllegalStateException("Recording pipeline is still finalising its previous take under "
                    + outputDirectory + "; call completeStop() once that take's finalisation has completed");
        }
        if (active) {
            throw new IllegalStateException("Recording pipeline is already active");
        }
        if (preparing) {
            throw new IllegalStateException("Recording pipeline is already preparing a take under " + outputDirectory);
        }
        CaptureFlushService previous = flush;
        if (previous != null && !previous.isTerminated()) {
            throw new IllegalStateException("The capture-flush thread of the previous take under " + outputDirectory
                    + " has not terminated yet: it was asked to discard that take's files; prepare again once"
                    + " termination() has completed");
        }
        // A device-loss halt after the baseline was read is one this take's
        // beginCapture() must not survive.
        preparedCaptureHaltGeneration = captureHaltGenerationBaseline;
        preparing = true;
        try {
            doPrepare();
        } catch (RuntimeException | Error e) {
            releaseFailedStart(e);
            throw e;
        }
        return flush.readiness();
    }

    private void doPrepare() {
        // Everything per-take is reset before anything is allocated, so a
        // failure further down can only ever roll back what THIS start
        // created — never the previous take's service, ring or files.
        flush = null;
        ring = null;
        inputRings = new CaptureRing[0];
        instrumentTracks = new Track[0];
        recordedClips.clear();
        recordedTakeLanes.clear();
        compSelectionBeforeIngestion.clear();
        captures.clear();

        // Capture the recording start position before any transport changes.
        // When the transport has an enabled (frame-based) punch region, prefer
        // its start position as the take's anchor (the manifest's start beat)
        // even when playback began earlier (e.g. pre-roll). The clips are not
        // placed from it: each starts at its first written frame
        // (TrackCapture.noteWrittenSlice).
        // The transport's own position is kept for beginCapture(), which
        // restores it if it moved while the take was being prepared — only
        // over a transport that is stopped or paused then; a rolling one is
        // left where it has rolled to.
        // The tempo is read once: the anchor frame, the captures, the take's
        // configuration and the callback's start frames all use this value.
        double tempo = transport.getTempo();
        takeTempoBpm = tempo;
        preparedPositionBeats = transport.getPositionInBeats();
        PunchRegion transportPunch = transport.isPunchEnabled()
                ? transport.getPunchRegion()
                : null;
        recordingStartIsAPunchIn = transportPunch != null || punchRange != null;
        if (transportPunch != null) {
            double startSeconds = transportPunch.startFrames() / projectSampleRate;
            recordingStartBeat = startSeconds * (tempo / 60.0);
            double punchFrameScale = format.sampleRate() / projectSampleRate;
            recordingStartFrame = punchFrameScale == 1.0 ? transportPunch.startFrames()
                    : Math.round(transportPunch.startFrames() * punchFrameScale);
        } else if (punchRange != null) {
            recordingStartBeat = punchRange.punchInBeat();
            recordingStartFrame = beatsToFrames(recordingStartBeat, tempo);
        } else {
            recordingStartBeat = preparedPositionBeats;
            recordingStartFrame = beatsToFrames(recordingStartBeat, tempo);
        }

        // Set recording indicator on armed tracks, and apply the
        // pipeline-level monitoring mode as the default for any armed
        // track still at the sentinel OFF default. Tracks that have
        // already configured their own per-track mode are left alone.
        for (Track track : armedTracks) {
            track.setRecording(true);
            if (monitoringMode != InputMonitoringMode.OFF
                    && track.getInputMonitoring() == InputMonitoringMode.OFF) {
                track.setInputMonitoring(monitoringMode);
            }
        }

        // Resolve driver-reported latency compensation once per opened
        // stream, so the value cannot drift mid-session. This is the
        // round-trip caused by the driver's own input/output buffer
        // pipelines — separate from PDC (story 124) which handles
        // plugin latency inside the graph.
        resolvedCompensationFrames = applyLatencyCompensation
                ? Math.max(0, reportedLatency.totalFrames())
                : 0L;

        // Each producer copies its actual raw input width; graph buffers retain their render width.
        com.benesquivelmusic.daw.core.audio.CaptureRoutingPlan plan = audioEngine.getCaptureRoutingPlan();
        List<Track> instruments = new ArrayList<>();
        int sourceRows = plan == null || plan.sources().isEmpty() ? 0 : audioEngine.captureInputChannels(0);
        for (Track track : armedTracks) {
            InputRouting routing = track.getInputRouting();
            if (routing.isNone()) {
                instruments.add(track);
                sourceRows = Math.max(sourceRows, format.channels());
            } else if (plan == null) {
                sourceRows = Math.max(sourceRows, Math.addExact(routing.firstChannel(), routing.channelCount()));
            }
        }
        sourceRows = Math.max(1, sourceRows);
        instrumentTracks = instruments.toArray(new Track[0]);
        int slots = ringSlots > 0
                ? ringSlots
                : CaptureRing.slotCountFor(format.sampleRate(), format.bufferSize(),
                        CaptureRing.DEFAULT_HANDOFF_TOLERANCE);
        ring = new CaptureRing(format.bufferSize(), sourceRows, 1 + instrumentTracks.length, slots);
        int inputs = plan == null ? 1 : Math.max(1, plan.sources().size());
        inputRings = new CaptureRing[inputs];
        inputRings[0] = ring;
        for (int i = 1; i < inputs; i++) inputRings[i] = new CaptureRing(format.bufferSize(),
                Math.max(1, audioEngine.captureInputChannels(i)), 1, slots);

        // One TrackCapture per armed track: routing snapshot, routed scratch,
        // compensation, and an unstarted lane-0 session.
        captureWidths.clear();
        for (Track track : armedTracks) captureWidths.put(track, track.getInputRouting().isNone()
                ? format.channels() : track.getInputRouting().channelCount());
        int instrumentIndex = 0;
        for (Track track : armedTracks) {
            InputRouting routing = track.getInputRouting();
            boolean instrument = routing.isNone();
            // Graph instruments are captured at their internal render timestamp,
            // before hardware output. Neither input nor output-cue latency has
            // elapsed in these buffers; physical capture retains round-trip alignment.
            long compensation = instrument && audioEngine.hasGraphInstrument(track)
                    ? 0L : resolvedCompensationFrames;
            if (!instrument && plan != null && applyLatencyCompensation) {
                int inputSource = plan.sourceFor(track);
                RoundTripLatency latency = audioEngine.captureInputLatency(inputSource);
                if (reportedLatencyConfigured && (reportedLatencyDevice == null ? inputSource == 0
                        : calibrationMatches(plan.sources().get(inputSource)))) {
                    latency = reportedLatency;
                }
                compensation = Math.max(0, latency.totalFrames());
            }
            int source = instrument ? 1 + instrumentIndex++ : -1;
            int routedChannels = instrument ? format.channels() : routing.channelCount();
            captures.put(track, new TrackCapture(track, routing, source, routedChannels,
                    format.bufferSize(), compensation,
                    format.sampleRate(), tempo, outputDirectory.resolve(track.getId()), sessionFactory));
            if (!instrument && plan != null) {
                int ordinal = plan.sourceFor(track);
                captures.get(track).setInputSource(ordinal, plan.sources().get(ordinal).device().name());
            }
        }

        DiskHeadroomWatch watch = diskHeadroomWatch != null
                ? diskHeadroomWatch
                : DiskHeadroomWatch.forDirectory(outputDirectory, warningSink);
        // Loop-record stacks LAPS, and a lap is a loop pass: with loop
        // playback off there is no wrap to seal one, so the take is a plain
        // session (story 328 review) — not a one-lane stack with a comp clip.
        boolean loopRecordTake = loopRecord && transport.isLoopEnabled();
        CaptureFlushService.TakeConfig config = new CaptureFlushService.TakeConfig(
                outputDirectory, format, tempo, recordingStartBeat, recordingStartFrame,
                punchRange, loopRecordTake, forceCadence, Instant.now());
        flush = new CaptureFlushService(ring, config, List.copyOf(captures.values()), watch,
                warningSink, peakSnapshotSink, nanoClock);
        // Starts the thread only: the take's files are its first act.
        flush.setInputRings(inputRings);
        if (plan != null && !plan.sources().isEmpty()) {
            int[] widths = new int[inputRings.length];
            for (int i = 0; i < widths.length; i++) widths[i] = audioEngine.captureInputChannels(i);
            flush.setOpenedInputWidths(widths);
        }
        flush.start();
    }

    /**
     * Begins capture — the second half of a start, once the stage
     * {@link #prepare(long)} returned has completed normally. Caller thread (FX
     * in the app); no storage I/O, and it never waits for the flush thread
     * (what the engine start and the transport do is theirs). In order: if
     * the transport is not rolling, put it back at the position
     * {@code prepare(long)} read, if it has moved since — only the transport's
     * position: a take anchored at a punch region or range keeps that
     * anchor — then create the take's {@link CaptureCallback} and wire it as
     * the engine's recording callback, start the audio engine if it is not
     * running, and transition the transport to recording. Every callback
     * remains gated until that transition and prepared-input activation both
     * succeed; a common initial frame origin is then published to the callbacks.
     * The pipeline is then {@linkplain #isActive() active}.
     *
     * <p>The restore is a {@link Transport#setPositionInBeats(double)}, made
     * only on a transport that is stopped or paused — Record from idle —
     * where it is stored at once, before the callback is wired, so the first
     * block captured carries the anchor. A transport that is rolling
     * (playing or recording) is never sought here: on one a real-time clock
     * drives, {@code Transport} would defer the seek to the clock's next
     * block boundary, after {@link Transport#record()} had anchored the
     * record start at the position the transport had rolled to, and playback
     * would jump back by the time the take took to prepare. So a take
     * anchored at the transport's position and started over a rolling
     * transport — Record pressed during playback — keeps the anchor
     * {@code prepare(long)} read, while capture begins here, where the transport
     * has rolled to: its clips are placed at, and its manifest anchored to, a
     * position about the preparation time (from {@code prepare(long)} to this
     * call) earlier than the transport's when the first block was captured,
     * and the stop {@link #requestStop()} makes returns the playhead, with
     * {@link Transport#isReturnToStartOnStop()} set, to where
     * {@code Transport.record()} anchored it, not to the take's anchor. The
     * synchronous start this two-step start replaced had the same kind of
     * difference, sized mostly by the file creation it ran on the caller
     * thread between reading the anchor and {@code Transport.record()}.
     * The capture gate prevents pre-transition publication, but does not
     * re-anchor the prepared manifest or clips for preparation time.</p>
     *
     * <p>All or nothing: if a step fails, the take's producer gate is closed
     * ({@link CaptureRing#closeProducer()} — a callback entering afterwards
     * claims nothing; an in-flight callback follows {@link CaptureCallback}'s
     * final gate read), the callback is removed, a
     * transport that the failed step left recording is stopped, the take's
     * flush service is asked to discard the take
     * ({@link CaptureFlushService#requestAbort()} — without waiting: the
     * {@code capture-flush} thread deletes the segment and manifest files it
     * created for the take, and each track directory it created, if that
     * leaves it empty (best-effort: what an I/O error keeps from being
     * deleted is left and the error logged), and then terminates, unless a
     * throwable that escaped its drain loop had already sealed the take
     * early and ended it, when nothing is deleted ({@link #termination()});
     * the take directory is left for the caller), the recording flags are
     * cleared, the pipeline is idle again, and the failure is rethrown,
     * carrying anything the rollback threw as suppressed; the next
     * {@link #prepare(long)} is refused until that thread has marked itself
     * terminated ({@link CaptureFlushService#isTerminated()};
     * {@link #termination()} completes right after). An engine this call
     * started is left running, and a restored position stays restored.</p>
     *
     * <p><strong>The device-loss fence</strong> (story 327, PR #982 review
     * r4297840180). A start that overlaps the engine's capture halt
     * ({@link AudioEngine#haltRecordingCapture()}, run on the thread that
     * declares a device loss) fails that same way, with an
     * {@link IllegalStateException} whose message — "the audio device was
     * lost while the take was starting" — the caller can show as it is:
     * the halt reaches only the callbacks it reads, and a stream reopened
     * before the loss reaches the caller would otherwise feed callbacks this
     * call installed after that read. "Overlaps" is any halt that begins
     * after the take's baseline of the engine's
     * {@linkplain AudioEngine#getCaptureHaltGeneration() capture-halt
     * generation} was read (by the caller of {@link #prepare(long)}, which
     * is handed it): one before this call (refused
     * before the engine is started or the transport touched), one during it
     * before the callbacks are installed, one between their installation
     * and the final check — such as one run from {@code captureActivation}
     * — and one whose own slot-read-to-store window the installation falls
     * into. A halt the final check misses read both installed callbacks and
     * closed their producer gates (the ordering argument is on
     * {@code haltRecordingCapture()}): the start succeeds with those gates
     * closed or about to be, and the caller's handling of the loss stops
     * the take.</p>
     *
     * <p>Refused, touching nothing, when no take is being prepared — never
     * prepared, already begun, cancelled, or rolled back — and while the
     * take's readiness has not completed normally (still pending, or
     * failed: such a take can only be cancelled).</p>
     *
     * @throws IllegalStateException if no take is being prepared, or the take's
     *                               readiness has not completed normally
     *                               (touching nothing); or, after the
     *                               rollback, if the engine's capture halt
     *                               ran since the take's baseline was read —
     *                               the device-loss fence above
     */
    public void beginCapture() {
        beginCapture(() -> { });
    }

    /**
     * Begins capture and activates other prepared inputs after the transport's
     * record transition succeeds. Activation runs once on the caller thread,
     * must perform no storage or provider I/O, and participates in the same
     * complete start rollback if it throws a runtime exception or error.
     *
     * @param captureActivation the activation of the take's other prepared inputs
     * @throws IllegalStateException if this take is not ready to begin; or,
     *                               after the rollback, if the engine's
     *                               capture halt ran since the take's
     *                               baseline was read — a halt run by
     *                               {@code captureActivation} included
     *                               ({@link #beginCapture()}'s device-loss fence)
     */
    public void beginCapture(Runnable captureActivation) {
        Objects.requireNonNull(captureActivation, "captureActivation must not be null");
        CountInSchedule countIn = startCountIn;
        startCountIn = null;
        if (!preparing) {
            throw new IllegalStateException("Recording pipeline has no take being prepared; call prepare(long) first");
        }
        CaptureRing takeRing = ring;
        CaptureFlushService service = flush;
        if (!hasViableCaptureService()) {
            throw new IllegalStateException("The take under " + outputDirectory + " is not ready: capture begins"
                    + " only once prepare(long) has completed normally and its flush service is still running"
                    + " without having sealed or terminated");
        }
        preparing = false;
        active = true;
        // Remembered before anything can fail, so the rollback cancels it.
        countInSchedule = countIn;
        CaptureCallback.StartGate startGate = new CaptureCallback.StartGate();
        try {
            // A halt since the baseline is refused before the engine is
            // started or the transport touched; the check after the
            // installation below is the fence itself.
            requireNoCaptureHaltSinceBaseline();
            TransportState state = transport.getState();
            boolean rolling = state == TransportState.PLAYING || state == TransportState.RECORDING;
            if (!rolling && transport.getPositionInBeats() != preparedPositionBeats) {
                transport.setPositionInBeats(preparedPositionBeats);
            }
            if (countIn != null && rolling) {
                throw new IllegalStateException("The transport is already rolling: a count-in holds at the record"
                        + " position, so a rolling transport records at once — begin without a schedule");
            }

            // Wire the take's own recording callback on the audio engine: it
            // carries the take's ring, flush service and tempo in final
            // fields, so the audio thread reads nothing of this pipeline.
            // With a count-in it carries the schedule too, for the halt's
            // onCaptureHalted to cancel.
            audioEngine.setRecordingCallback(new CaptureCallback(takeRing, service, instrumentTracks,
                    transport, audioEngine, format.sampleRate(), projectSampleRate, takeTempoBpm, startGate, countIn));

            AudioEngine.RecordingCallback[] extraCallbacks = new AudioEngine.RecordingCallback[Math.max(0, inputRings.length - 1)];
            for (int i = 1; i < inputRings.length; i++) {
                CaptureCallback callback = new CaptureCallback(inputRings[i], flush, new Track[0], transport,
                        audioEngine, format.sampleRate(), projectSampleRate, takeTempoBpm, startGate);
                callback.useIndependentFrameCursor();
                extraCallbacks[i - 1] = callback;
            }
            audioEngine.setAdditionalRecordingCallbacks(extraCallbacks);

            // Start the audio engine if it is not already running
            audioEngine.start();

            if (countIn == null) {
                // Transition transport to recording
                transport.record();
                captureActivation.run();
            } else {
                // Story 328: the record transition and the gate's opening are
                // the render thread's, at the count-in's end — no FX hop
                // between the last count-in bar and bar 1. The stamps are the
                // @RealTimeSafe transport getters; record() is two stores and
                // an RT-safe change notification.
                countIn.setRecordStart(() -> {
                    transport.record();
                    startGate.positionSeek = transport.getPositionSeek();
                    startGate.seekPending = transport.hasPendingPositionSeek();
                    startGate.beat = transport.getPositionInBeats();
                    startGate.active = true;
                });
                audioEngine.scheduleCountIn(countIn);
            }
            // The device-loss fence: after both installing stores, before the
            // start gate opens (see requireNoCaptureHaltSinceBaseline).
            requireNoCaptureHaltSinceBaseline();
            if (countIn != null) {
                if (!active || countIn.isCancelled() || !hasViableCaptureService()) {
                    throw new IllegalStateException("Recording start was cancelled during its count-in");
                }
                return;
            }
            if (!active || transport.getState() != TransportState.RECORDING || !hasViableCaptureService()) {
                throw new IllegalStateException("Recording start was cancelled before capture activation");
            }
            startGate.positionSeek = transport.getPositionSeek();
            startGate.seekPending = transport.hasPendingPositionSeek();
            startGate.beat = transport.getPositionInBeats();
            startGate.active = true;
        } catch (RuntimeException | Error e) {
            // The count-in first, so a render thread reaching its end during
            // the rollback runs no record start over a closed take; then the
            // gate: later entries claim nothing, and a callback already
            // inside drops its block if its final read sees the close.
            rollbackStep(e, this::cancelPendingCountIn);
            rollbackStep(e, () -> takeRing.closeProducer());
            rollbackStep(e, this::closeInputProducers);
            rollbackStep(e, () -> audioEngine.setRecordingCallback(null));
            rollbackStep(e, () -> {
                if (transport.getState() == TransportState.RECORDING) {
                    transport.stop();
                }
            });
            releaseFailedStart(e);
            throw e;
        }
    }

    /**
     * Begins capture after a count-in (story 328, Recording Reliability book
     * §5.6). Everything {@link #beginCapture(Runnable)} does up to and
     * including the engine's start, the two callback installations and the
     * halt-fence checks happens here too, on the caller thread; but instead
     * of the transport's record transition and the gate's opening, the
     * caller thread installs {@code countIn} on the engine
     * ({@link AudioEngine#scheduleCountIn(CountInSchedule)}) with a record
     * start that the <em>render thread</em> runs at the count-in's last
     * block boundary: {@code transport.record()}, the start gate's origin
     * stamps from the {@code @RealTimeSafe} transport getters, and the gate's
     * opening — so the first captured block is the first one rendered from
     * the record position, and nothing of the count-in is in the take. The
     * playhead holds at the record position meanwhile; the count-in's clicks
     * sound through the metronome voice in the main mix whether or not the
     * running click is enabled.
     *
     * <p>{@code captureActivation} — the take's MIDI activation — is
     * <strong>not</strong> run by the render thread and not run here: the
     * caller runs it itself once it observes the schedule
     * {@linkplain CountInSchedule#isFired() fired} (its MIDI window is
     * anchored to the origin it read before this call, with
     * {@link CountInSchedule#countInDurationMicros()} as the count-in).</p>
     *
     * <p><strong>The device-loss fence with a deferred activation.</strong>
     * The final {@code requireNoCaptureHaltSinceBaseline} check runs after
     * both callbacks and the schedule are installed and before this method
     * returns, and it still guarantees what it did: a halt whose slot loads
     * preceded the installations advanced the generation first, so the check
     * rejects the start and the rollback cancels the schedule, closes the
     * gates and removes the callbacks — no reopened stream feeds this take's
     * callbacks and no record start ever runs for it. What the check cannot
     * see is a halt <em>after</em> it, during the count-in, which previously
     * could not matter (the gate was already open and the take recording)
     * but now would let the record start run on a halted take. Cancel-on-halt
     * closes that: such a halt read the installed callbacks, and the take's
     * {@link CaptureCallback#onCaptureHalted()} cancels the schedule before
     * closing the ring's producer gate, so the render thread renders no
     * further click and never runs the record start — unless it had already
     * passed the schedule's cancel check, in which case the transport goes to
     * recording over a closed producer gate and the loss's handling stops the
     * take through the ordinary path. A stop or abort during the count-in
     * ({@link #requestStop()}) cancels the schedule the same way; its
     * {@link CountInSchedule#cancel()} verdict says whether the take ever
     * recorded.</p>
     *
     * @param captureActivation the activation of the take's other prepared
     *                          inputs — run by the caller after the schedule
     *                          fires, never by this method or the render thread
     * @param countIn           the count-in to play first; still pending, its
     *                          record start unset
     * @throws IllegalStateException if this take is not ready to begin; if
     *                               the transport is already rolling (a
     *                               count-in holds at the record position —
     *                               begin without one to punch on the fly);
     *                               or, after the rollback, if the engine's
     *                               capture halt ran since the take's baseline
     *                               was read, or the count-in was cancelled
     *                               before this method returned
     */
    public void beginCapture(Runnable captureActivation, CountInSchedule countIn) {
        Objects.requireNonNull(captureActivation, "captureActivation must not be null");
        Objects.requireNonNull(countIn, "countIn must not be null");
        if (!countIn.isPending()) {
            throw new IllegalArgumentException("the count-in is " + countIn.phase() + "; a take counts in with a pending schedule");
        }
        if (countIn.hasRecordStart()) {
            throw new IllegalArgumentException("the count-in's record start is the pipeline's to set");
        }
        startCountIn = countIn;
        beginCapture(captureActivation);
    }

    /**
     * Cancels the take being prepared — before capture began, whether or not
     * its readiness has completed, and the only way out once it has failed.
     * Caller thread (FX in the app); no storage I/O and no waiting. The take's
     * flush service is asked to discard the take
     * ({@link CaptureFlushService#requestAbort()}): the {@code capture-flush}
     * thread deletes the segment and manifest files it created for the take
     * — and, if the take's first manifest write failed before its rename,
     * any manifest an earlier take of the same pipeline left in the take
     * directory (story 350) — and each track directory it created, if that
     * leaves it empty (best-effort: what an I/O error keeps from being
     * deleted is left and the error logged), and then terminates; the take
     * directory — even one it had to create — is left for its caller. An
     * abort that the take's initialisation sees fails the readiness; one
     * that comes later — after the initialisation's last look, or once
     * readiness has completed normally — ends the drain loop instead, and
     * the take is discarded the same way. If the flush thread had already
     * ended on its own before the abort — a throwable that escaped its drain
     * loop sealed the take early — the abort deletes nothing: the take stays
     * as it was sealed early, and the termination has already completed. The
     * recording flags are cleared, the take's captures are dropped and the
     * pipeline is idle again; its flush service stays reachable until the
     * next {@link #prepare(long)}, which is refused until that thread has marked
     * itself terminated ({@link CaptureFlushService#isTerminated()};
     * {@link #termination()} completes right after). Nothing was captured,
     * and the engine and the transport were never touched.
     *
     * @return the flush thread's termination ({@link CaptureFlushService#termination()}):
     *         it completes once the thread has deleted what it deletes for
     *         the take, so cleanup that must follow the thread — removing the
     *         take directory — is scheduled on it. A dependent
     *         registered with a non-async method runs on the
     *         {@code capture-flush} thread, or on the registering thread if
     *         the thread has terminated already: storage work belongs in an
     *         async variant with an executor of its own, never on the FX
     *         thread
     * @throws IllegalStateException if no take is being prepared
     */
    public CompletionStage<Void> cancelStart() {
        if (!preparing) {
            throw new IllegalStateException("Recording pipeline has no take being prepared");
        }
        CaptureFlushService service = flush;
        // No callback was installed for this take; the gate is closed all
        // the same, so the take's ring can never be published to.
        closeInputProducers();
        service.requestAbort();
        captures.clear();
        for (Track track : armedTracks) {
            track.setRecording(false);
        }
        preparing = false;
        return service.termination();
    }

    /**
     * Seals a ready preparation without beginning capture, preserving its captures and files
     * for {@link #completeStop()} once termination settles. Used when a ready take has already
     * sealed, or another readiness precondition disappears. Unlike {@link #cancelStart()},
     * this does not discard the take. It installs no engine callback, starts no engine and
     * never changes the transport. Caller thread; no storage work or waiting.
     *
     * @return the flush thread's termination, including an already completed termination
     * @throws IllegalStateException if the take is not a ready preparation
     */
    public CompletionStage<Void> requestStopBeforeCapture() {
        CaptureFlushService service = flush;
        if (!preparing || service == null || !service.isReady()) {
            throw new IllegalStateException("The take must be a ready preparation to seal before capture");
        }
        preparing = false;
        finalizationPending = true;
        clipTempoBpm = takeTempoBpm;
        try {
            closeInputProducers();
            for (Track track : armedTracks) track.setRecording(false);
        } finally {
            service.requestStop(TakeManifest.SealedBy.STOP);
        }
        return service.termination();
    }

    /** Current flush viability, rather than the historical completion of readiness. */
    public boolean hasViableCaptureService() {
        CaptureFlushService service = flush;
        return service != null && service.isReady() && service.isRunning()
                && !service.isSealed() && !service.isTerminated()
                && !service.earlySeal().toCompletableFuture().isDone();
    }

    /**
     * The common tail of a failed {@link #prepare(long)} or
     * {@link #beginCapture()}: the rollback fault seam, the take's flush
     * service — if this start created one — asked to discard the take
     * without waiting, the captures dropped, the recording flags cleared.
     * Every step runs even if an earlier one throws; whatever the steps
     * throw is attached to {@code cause} as suppressed, so the caller sees
     * the failure that ended the start, and the pipeline always ends idle.
     * The take's ring, if this start allocated one, has its producer gate
     * closed (a {@code beginCapture()} that failed closed it before it
     * removed the callback; closing it again changes nothing): a callback
     * the audio thread loaded before it was removed carries that ring and
     * may still run, and then finds the gate closed and publishes nothing.
     * The ring and the flush service stay reachable through
     * {@link #getCaptureRing()} and {@link #getCaptureFlushService()} so a
     * caller can follow the thread; the next start replaces them.
     */
    private void releaseFailedStart(Throwable cause) {
        try {
            Runnable fault = rollbackFault;
            if (fault != null) {
                rollbackStep(cause, fault);
            }
            rollbackStep(cause, this::cancelPendingCountIn);
            rollbackStep(cause, () -> {
                CaptureRing takeRing = ring;
                if (takeRing != null) {
                    takeRing.closeProducer();
                    closeInputProducers();
                }
                CaptureFlushService service = flush;
                if (service != null) {
                    service.requestAbort();
                }
            });
            rollbackStep(cause, captures::clear);
            for (Track track : armedTracks) {
                rollbackStep(cause, () -> track.setRecording(false));
            }
        } finally {
            preparing = false;
            active = false;
        }
    }

    /**
     * Refuses the start being begun if the engine's capture halt has run
     * since the take's baseline of its generation
     * ({@link AudioEngine#getCaptureHaltGeneration()}) was read: the audio
     * device was lost while the take was starting.
     * {@link #beginCapture(Runnable)} calls it twice inside its rollback
     * scope. The first call, before the engine is started or the transport
     * touched, spares both when the halt came before the start. The second,
     * after both callbacks are installed and before the start gate opens, is
     * the fence: its read of the generation follows the two installing
     * stores (the argument is on {@link AudioEngine#haltRecordingCapture()}).
     * Caller thread.
     *
     * @throws IllegalStateException carrying
     *                               {@link #DEVICE_LOST_DURING_START_MESSAGE}
     *                               if a halt has run since the baseline was read
     */
    private void cancelPendingCountIn() {
        CountInSchedule schedule = countInSchedule;
        if (schedule != null) {
            audioEngine.cancelCountIn(schedule);
        }
    }

    private void requireNoCaptureHaltSinceBaseline() {
        if (audioEngine.getCaptureHaltGeneration() != preparedCaptureHaltGeneration) {
            throw new IllegalStateException(DEVICE_LOST_DURING_START_MESSAGE);
        }
    }

    private static void rollbackStep(Throwable cause, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | Error stepFailure) {
            if (stepFailure != cause) {
                cause.addSuppressed(stepFailure);
            }
        }
    }

    /**
     * The default session factory: every lane's session carries the
     * pipeline's segment limits, force cadence, clock and channel opener to
     * its writers.
     */
    private void closeInputProducers() {
        for (CaptureRing input : inputRings) input.closeProducer();
        audioEngine.setAdditionalRecordingCallbacks(new AudioEngine.RecordingCallback[0]);
    }

    private RecordingSession newSession(Track track, Path trackDirectory) {
        RecordingSession session = new RecordingSession(new AudioFormat(format.sampleRate(), captureWidths.get(track), format.bitDepth(), format.bufferSize()), trackDirectory, maxSegmentDuration,
                maxSegmentBytes, forceCadence, nanoClock);
        session.setChannelOpener(channelOpener);
        return session;
    }

    /**
     * Stops the take — the first half of a stop. Caller thread (FX in the
     * app); no storage I/O, and it never waits for the flush thread (what the
     * transport's stop does is the transport's). It closes the take's
     * producer gate ({@link CaptureRing#closeProducer()}), removes the
     * recording callback, clears the recording flags and stops the transport
     * (story 315: that returns the playhead to the record-start anchor, per
     * {@link Transport#isReturnToStartOnStop()}), then asks the flush thread
     * to seal the take ({@link CaptureFlushService#requestStop(TakeManifest.SealedBy)}):
     * it waits, bounded, for a callback in flight to leave the gate, its
     * final sweep drains the ring, every lane is sealed — in loop-record
     * the lap in flight becomes the last take — and the final manifest is
     * written, and then the thread terminates. The seal is requested even if
     * one of the steps before it throws; that throwable then propagates. From
     * here until {@link #completeStop()} returns the clips the pipeline is
     * {@linkplain #isFinalizationPending() finalization pending}.
     *
     * <p>The closing of the gate, the removal of the callback, the clearing
     * of the flags and the transport stop happen once: a further call while
     * the finalisation is pending repeats none of them — by then the
     * callback slot, the flags and the transport may belong to whatever the
     * user did next — and only returns the same termination signal. On a
     * pipeline that is neither active nor finalising — never started,
     * cancelled, or whose clips were returned — it does nothing and returns
     * a completed stage.</p>
     *
     * <p><strong>The fence</strong> (book §5.2 FINALIZING: deregister →
     * drain → seal). Removing the callback does not wait for the audio
     * thread, and neither does this method: the gate does the work. It is
     * closed first, so the take ends at a block boundary — the last block
     * whose callback read the gate open right before it published. A
     * callback that was inside when the gate closed and reads it closed
     * drops its block whole; one that enters later claims nothing. Every
     * block that is published is in the sealed take, because the flush
     * thread makes its final sweep only once the callback in flight has left
     * the gate ({@link CaptureRing#awaitProducerQuiescent(long)}, bounded by
     * {@link CaptureFlushService#PRODUCER_QUIESCENCE_BOUND}), and each was
     * stamped before the transport stop here moved the playhead. If the
     * callback has not left when that bound elapses — an audio thread that
     * died or hangs inside it — the flush thread warns, sweeps and seals
     * all the same, and a block published behind that sweep that carried
     * audio a track records is recorded in the manifest as a gap if it is in
     * the ring once the lanes have been sealed, and counted in the take's
     * dropouts, in a punch take only when its gap reaches into the punch
     * region (ruling E256); one dropped behind it is recorded and counted
     * the same way, an input-starved one only where an applied starved block
     * would count, and the silence after an input's declared stop is
     * neither (rulings E275, E277 and E281). In a take the flush thread had
     * already sealed early, nothing behind the final sweep is recorded or
     * counted: the take ended at that seal (rulings E263 and E274).</p>
     *
     * <p>On a device loss the gate is already closed and the callback
     * already removed when this runs: the engine controller's loss path
     * calls {@link AudioEngine#haltRecordingCapture()} on the thread that
     * declares the loss, before it publishes the loss — for a removal or a
     * stall also before it closes the lost stream (story 327, PR #982
     * review), so that a stream reopened before this FX turn cannot publish
     * into the take; for a driver reset whose reopen failed (story 338),
     * after the reset had closed it. The closing of the gate and the removal
     * of the callback here are then idempotent repeats —
     * {@link CaptureRing#closeProducer()} twice is
     * one more volatile store of {@code true}, {@code setRecordingCallback(null)}
     * twice one more store of {@code null} — and no step here presumes the
     * callback is still installed; the flags, the transport stop and the
     * seal request are this method's alone, as before. A block published or
     * dropped behind the final sweep of a device-loss seal is part of the
     * loss: nothing records or counts it (ruling E264).</p>
     *
     * @return the flush thread's termination ({@link CaptureFlushService#termination()}):
     *         once it has completed, {@link #completeStop()} builds the
     *         clips. A holder cannot complete it. A dependent registered with
     *         a non-async method runs on the {@code capture-flush} thread as
     *         its last act, or on the registering thread if the thread has
     *         terminated already: one that touches FX state only posts to the
     *         FX thread
     * @throws IllegalStateException if a take is being prepared — that take is
     *                               cancelled with {@link #cancelStart()}
     */
    public CompletionStage<Void> requestStop() {
        return requestStop(TakeManifest.SealedBy.STOP);
    }

    /**
     * {@link #requestStop()} with the reason the seal records: the same
     * one-shot steps — gate closed, callback removed, flags cleared,
     * transport stopped — and the same seal, whose manifest then reads
     * {@code sealed}/{@code stop} for {@link TakeManifest.SealedBy#STOP}
     * and {@code aborted}/{@code device-loss} for
     * {@link TakeManifest.SealedBy#DEVICE_LOSS} — the take rescue of story
     * 327 (book §5.5 step 2): the ordinary seal applied early, with
     * everything captured up to the dropout intact. A lane that throws in
     * either seal is reported by {@link #stopSealFailure()} the same way, a
     * final manifest write that fails on every attempt by
     * {@link #finalManifestFailure()}, and {@link #earlySeal()} completes
     * for neither. Caller thread (FX in the app); runs nothing on the audio
     * thread.
     *
     * <p>A repeated request keeps the first reason: the flush service
     * records the reason of the first stop request it receives
     * ({@link CaptureFlushService#requestStop(TakeManifest.SealedBy)}), so a
     * Stop after a device-loss rescue — or a rescue after a Stop — changes
     * neither the seal nor the manifest and only returns the same
     * termination signal.</p>
     *
     * @param reason {@link TakeManifest.SealedBy#STOP} or
     *               {@link TakeManifest.SealedBy#DEVICE_LOSS}: the pipeline
     *               requests no other seal — the flush thread's own reasons
     *               are its to raise, and {@code CRASH_RECOVERY} is written
     *               by the recovery scan alone
     * @return the flush thread's termination, as for {@link #requestStop()}
     * @throws IllegalArgumentException for any other reason
     * @throws IllegalStateException    if a take is being prepared — that
     *                                  take is cancelled with {@link #cancelStart()}
     */
    public CompletionStage<Void> requestStop(TakeManifest.SealedBy reason) {
        Objects.requireNonNull(reason, "reason must not be null");
        if (reason != TakeManifest.SealedBy.STOP && reason != TakeManifest.SealedBy.DEVICE_LOSS) {
            throw new IllegalArgumentException("a pipeline stop is sealed by STOP or DEVICE_LOSS, not " + reason);
        }
        if (preparing) {
            throw new IllegalStateException("Recording pipeline is still preparing its take under "
                    + outputDirectory + "; cancel it with cancelStart()");
        }
        CaptureFlushService service = flush;
        if (finalizationPending) {
            // The service keeps the first request's reason; this one is only
            // the same termination signal again.
            service.requestStop(reason);
            return service.termination();
        }
        if (!active) {
            return CompletableFuture.completedStage(null);
        }
        active = false;
        // From here until the clips are built the take is finalising; a
        // further request skips this block.
        finalizationPending = true;
        clipTempoBpm = transport.getTempo();
        try {
            // A count-in still pending is cancelled before anything else
            // (story 328): a stop during the count-in ends a take that never
            // recorded, and a render thread that fired first put the
            // transport in recording — stopped below like any other take.
            cancelPendingCountIn();
            // The fence, first: from this store on no callback publishes a
            // block it had not already decided to publish — and every block
            // that is published was stamped before the transport stop below
            // moves the playhead.
            closeInputProducers();

            // Remove the recording callback
            audioEngine.setRecordingCallback(null);

            // Clear recording indicator on armed tracks
            for (Track track : armedTracks) {
                track.setRecording(false);
            }

            // Stop the transport (story 315: this returns the playhead to the
            // record-start anchor, per Transport.isReturnToStartOnStop()).
            transport.stop();
        } finally {
            // Whatever threw above, the take is sealed and its thread ends:
            // nothing else would ever ask for it.
            service.requestStop(reason);
        }
        return service.termination();
    }

    /**
     * Completes the stop — the second half, once the signal
     * {@link #requestStop()} returned has completed. Caller thread (FX in the
     * app); no storage I/O and no waiting. It builds the take's clips from
     * what the flush thread wrote, at the tempo read when the stop began:
     * {@link AudioClip}s on the armed tracks referencing every sealed
     * segment of the take in manifest order, or, in loop-record, each
     * track's laps as take lanes with the compiled comp clip of the default
     * selection — the last whole lap — on the main lane. It adds them to the
     * tracks ({@code addClip}, {@code getTakeComping()}), records them in
     * {@link #getRecordedClips()} / {@link #getRecordedTakeLanes()} and ends
     * the finalisation. It repeats none
     * of {@code requestStop()}'s one-shot steps.
     *
     * <p>The clips carry no audio data ({@link AudioClip#getAudioData()} is
     * {@code null}): the pipeline keeps no copy of what it captured. Each
     * clip — every take's clip in a loop-record stack too — lists its
     * sealed segment files ({@link AudioClip#getSourceSegmentPaths()}) and
     * declares the sample rate, channel count and frame count it was
     * captured with ({@link AudioClip#getSourceRateMetadata()}). A caller
     * that wants the clips published with their audio reads it back first —
     * {@link #recordedSegmentPaths()}, then {@link SegmentFile#readFrames(List)}
     * off this thread — and completes the stop with
     * {@link #completeStop(Function)} instead. A
     * clip whose take ended with a segment that did not seal lists only the
     * segments that did — none, when its only segment is the one that
     * failed — and still declares every frame captured: the frames the list
     * does not hold are in the {@code .part} the failed seal left for
     * recovery.</p>
     *
     * <p>Idempotent once the clips have been returned: a further call
     * returns an empty list, as does a call on a pipeline that was never
     * started or whose start was cancelled — an empty list always means
     * "nothing was recorded".</p>
     *
     * @return the list of {@link AudioClip}s created on armed tracks
     * @throws IllegalStateException if the flush thread has not terminated yet
     *                               (nothing is read or built then, and the
     *                               finalisation stays pending), the pipeline
     *                               is still active (no stop was requested),
     *                               or a take is being prepared
     */
    public List<AudioClip> completeStop() {
        return completeStop(NO_RECORDED_AUDIO);
    }

    /**
     * Completes the stop as {@link #completeStop()} does, and gives each
     * clip the audio the caller has already read back for it: for every
     * clip the take publishes — the plain take's clip of each armed track,
     * and in loop-record the clip of <em>every</em> take of each track's
     * stack, not only the active one — {@code loadedAudio} is asked once,
     * with the clip's segment-path list
     * ({@link AudioClip#getSourceSegmentPaths()}, one of the lists
     * {@link #recordedSegmentPaths()} returned), and what it returns is
     * attached with {@link AudioClip#setAudioData} <em>before</em> the clip
     * is added to its track ({@code addClip}, {@code addTakeLane}). So no
     * clip of the take is ever visible on a track without its audio, unless
     * the lookup had none for it.
     *
     * <p>The lookup is called on this thread — the caller thread, FX in the
     * app — and must not block, wait or touch storage: it hands over arrays
     * that were read earlier, off this thread, from the lists
     * {@code recordedSegmentPaths()} returned (a map lookup). It returns
     * {@code null} for "no audio": the clip is then published exactly as
     * {@code completeStop()} publishes it, without audio data. A clip whose
     * segment-path list is empty — its only segment did not seal — has
     * nothing that could have been read; the lookup is not asked for it and
     * it is published without audio. The array is attached as it is, not
     * copied. If the lookup throws, the exception propagates: the clips
     * published before it stay published, and the finalisation has ended.</p>
     *
     * @param loadedAudio from a clip's segment-path list to its audio
     *                    {@code [channel][frame]}, or {@code null} for none
     * @return the list of {@link AudioClip}s created on armed tracks
     * @throws IllegalStateException as {@link #completeStop()}
     */
    public List<AudioClip> completeStop(Function<List<String>, float[][]> loadedAudio) {
        Objects.requireNonNull(loadedAudio, "loadedAudio must not be null");
        if (preparing) {
            throw new IllegalStateException("Recording pipeline is still preparing its take under "
                    + outputDirectory + "; there is no stop to complete");
        }
        if (!finalizationPending) {
            if (active) {
                throw new IllegalStateException("Recording pipeline is recording: call requestStop() first");
            }
            return Collections.emptyList();
        }
        CaptureFlushService service = flush;
        if (!service.isTerminated()) {
            throw new IllegalStateException("The take under " + outputDirectory + " is still being written"
                    + " to disk: call completeStop() once the stage requestStop() returned has completed");
        }
        finalizationPending = false;
        return buildClips(service, loadedAudio);
    }

    /**
     * Returns the segment-path list of every clip the {@link #completeStop()}
     * that follows will publish with at least one sealed segment, so that
     * the caller can read their audio back
     * ({@link SegmentFile#readFrames(List)}) off this thread <em>before</em>
     * it completes the stop, and hand it to
     * {@link #completeStop(Function)}. Caller thread; it reads what the
     * flush thread left and touches no storage and never waits.
     *
     * <p>One list per clip, in publication order: for each armed track, in
     * armed order, the plain take's clip — every sealed segment of the
     * track, in manifest order — or, in loop-record, one list per take of
     * the track's stack, lap by lap, each holding that lap's sealed
     * segments. Each list equals the {@link AudioClip#getSourceSegmentPaths()}
     * of the clip it stands for. A clip with no sealed segment — its only
     * segment did not seal — is left out: there is nothing to read for it,
     * and {@code completeStop} publishes it without audio. A track that
     * recorded nothing gets no clip and no list.</p>
     *
     * <p>Meaningful between the completion of the stage
     * {@link #requestStop()} returned and {@code completeStop}: on a
     * pipeline with no finalisation pending — never started, cancelled, or
     * whose clips were returned — the list is empty.</p>
     *
     * @return the lists, unmodifiable; possibly empty
     * @throws IllegalStateException if the flush thread has not terminated
     *                               yet, or a take is being prepared
     */
    public List<List<String>> recordedSegmentPaths() {
        if (preparing) {
            throw new IllegalStateException("Recording pipeline is still preparing its take under "
                    + outputDirectory + "; there is no recorded take yet");
        }
        if (!finalizationPending) {
            return Collections.emptyList();
        }
        CaptureFlushService service = flush;
        if (!service.isTerminated()) {
            throw new IllegalStateException("The take under " + outputDirectory + " is still being written"
                    + " to disk: its segment lists are final once the stage requestStop() returned has completed");
        }
        boolean loopRecorded = service.config().loopRecord();
        List<List<String>> lists = new ArrayList<>();
        for (Track track : armedTracks) {
            TrackCapture capture = captures.get(track);
            if (capture == null) {
                continue;
            }
            if (loopRecorded) {
                for (AudioClip lap : capture.lapClips()) {
                    List<String> lapPaths = lap.getSourceSegmentPaths();
                    if (!lapPaths.isEmpty()) {
                        lists.add(List.copyOf(lapPaths));
                    }
                }
                continue;
            }
            RecordingSession session = capture.session();
            if (session != null && session.getTotalSamplesRecorded() > 0) {
                List<String> segmentPaths = capture.sealedSegmentPaths();
                if (!segmentPaths.isEmpty()) {
                    lists.add(segmentPaths);
                }
            }
        }
        return Collections.unmodifiableList(lists);
    }

    /**
     * Gives {@code clip} the audio {@code loadedAudio} has for its
     * segment-path list, if the list is not empty and the lookup returns
     * one. Called before the clip is added to a track.
     */
    private static void attachLoadedAudio(AudioClip clip, Function<List<String>, float[][]> loadedAudio) {
        List<String> segmentPaths = clip.getSourceSegmentPaths();
        if (segmentPaths.isEmpty()) {
            return;
        }
        float[][] audio = loadedAudio.apply(segmentPaths);
        if (audio != null) {
            clip.setAudioData(audio);
        }
    }

    /**
     * Builds the take's clips on the caller thread once the flush thread has
     * terminated — a plain take's from its first written frame at
     * {@link #clipTempoBpm}, a loop-record take's from the stacks the flush
     * thread built — gives each the audio {@code loadedAudio} has for it,
     * and only then adds them to the armed tracks and records them in
     * {@link #recordedClips}.
     */
    private List<AudioClip> buildClips(CaptureFlushService service,
                                       Function<List<String>, float[][]> loadedAudio) {
        // The take ends the way it began: the mode the flush thread worked
        // from, not whatever the field holds now.
        boolean loopRecorded = service.config().loopRecord();

        List<AudioClip> clips = new ArrayList<>();

        for (Track track : armedTracks) {
            TrackCapture capture = captures.get(track);
            if (capture == null) {
                continue;
            }

            // In loop-record mode the laps were stacked on the flush thread.
            // Ingest each as a take lane of the track's one take model (book
            // §3.5), select the last whole lap, and put the compiled comp on
            // the main lane: that is what plays.
            if (loopRecorded) {
                List<AudioClip> laps = capture.lapClips();
                if (!laps.isEmpty()) {
                    // Every lap's clip gets its audio before any of them
                    // can be seen through the track.
                    for (AudioClip lap : laps) {
                        attachLoadedAudio(lap, loadedAudio);
                    }
                    TakeComping comping = track.getTakeComping();
                    // The selection before this take touches it: the default
                    // region below deselects what it overlaps, and the
                    // caller's undo puts this back.
                    compSelectionBeforeIngestion.put(track, List.copyOf(comping.getCompRegions()));
                    // A lane audition (Alt-click solo) is transient by
                    // design and ends with this take: a solo makes
                    // compile() play that lane whole and slice no region,
                    // so the take would publish no clip (story 328 review
                    // round 2). The undo restores the selection, not the
                    // audition.
                    comping.endAuditions();
                    List<TakeLane> lanes = new ArrayList<>(laps.size());
                    int firstLaneIndex = comping.getTakeLaneCount();
                    for (AudioClip lap : laps) {
                        TakeLane lane = new TakeLane("Take " + (firstLaneIndex + lanes.size() + 1));
                        lane.addClip(lap);
                        comping.addTakeLane(lane);
                        lanes.add(lane);
                    }
                    // Default selection: the last COMPLETE lap over its whole
                    // extent; a lone partial lap is the selection itself.
                    int completeLaps = Math.min(capture.completeLaps(), laps.size());
                    int selectedLap = completeLaps > 0 ? completeLaps - 1 : laps.size() - 1;
                    AudioClip selected = laps.get(selectedLap);
                    comping.addCompRegion(new CompRegion(
                            firstLaneIndex + selectedLap, selected.getStartBeat(), selected.getDurationBeats()));
                    CompileCompAction compile = new CompileCompAction(track);
                    compile.execute();
                    recordedTakeLanes.put(track, List.copyOf(lanes));
                    // This take's outcome is the comp slice(s) of ITS laps: a
                    // recompile also re-slices an earlier take's surviving
                    // regions, which are not clips this take produced.
                    for (AudioClip compClip : compile.getCompiledClips()) {
                        if (!isSliceOfAnyOf(compClip, laps)) {
                            continue;
                        }
                        recordedClips.putIfAbsent(track, compClip);
                        clips.add(compClip);
                    }
                }
                continue;
            }

            RecordingSession session = capture.session();
            if (session != null && session.getTotalSamplesRecorded() > 0) {
                double durationSeconds = session.getTotalSamplesRecorded() / format.sampleRate();
                double durationBeats = durationSeconds * (clipTempoBpm / 60.0);
                if (durationBeats <= 0) {
                    durationBeats = 0.01;
                }
                List<String> segmentPaths = capture.sealedSegmentPaths();

                // The clip starts where its first frame was written, less
                // the track's compensation — under punch gating that is the
                // punch-in point or the record position inside the region,
                // whichever writing began at (PR #984 review).
                AudioClip clip = new AudioClip(
                        "Recording — " + track.getName(),
                        capture.laneStartBeat(clipTempoBpm),
                        durationBeats,
                        segmentPaths.isEmpty() ? null : segmentPaths.getFirst());
                clip.setSourceSegmentPaths(segmentPaths);
                // Nothing is read here: the clip names its segment files and
                // declares what was captured; reading them back is storage
                // I/O, which is not this thread's to do. What the caller
                // read beforehand is attached before the track sees the clip.
                clip.setSourceRateMetadata(
                        TrackCapture.declaredRate(session, session.getTotalSamplesRecorded()));
                attachLoadedAudio(clip, loadedAudio);

                track.addClip(clip);
                recordedClips.put(track, clip);
                clips.add(clip);
            }
        }

        return Collections.unmodifiableList(clips);
    }

    /**
     * Returns whether the pipeline is currently active (recording).
     *
     * @return {@code true} if recording is in progress
     */
    public boolean isActive() {
        return active;
    }

    /**
     * Returns whether a take is being prepared: {@link #prepare(long)} has
     * returned and neither {@link #beginCapture()} nor {@link #cancelStart()}
     * has run since. Meanwhile the pipeline is not
     * {@linkplain #isActive() active}, {@code prepare(long)} and
     * {@link #requestStop()} are refused, and every setter that refuses a
     * change while recording refuses it too. Any thread.
     *
     * @return {@code true} while a take is being prepared
     */
    public boolean isPreparing() {
        return preparing;
    }

    /**
     * Returns whether a {@link #requestStop()} has begun and
     * {@link #completeStop()} has not yet returned the take's clips — the
     * take is being finalised: its flush thread may still be draining,
     * sealing or writing the manifest. Meanwhile the pipeline is not
     * {@linkplain #isActive() active}, {@link #prepare(long)} is refused, every
     * setter that refuses a change while recording refuses it too, and the
     * {@code completeStop()} made once the flush thread has terminated
     * completes the stop. Any thread.
     *
     * @return {@code true} while the stop of the current take is incomplete
     */
    public boolean isFinalizationPending() {
        return finalizationPending;
    }

    /**
     * Returns the termination signal of the current take's
     * {@code capture-flush} thread, or of the last take's until the next
     * {@link #prepare(long)} — the stage {@link #cancelStart()} and
     * {@link #requestStop()} return ({@link CaptureFlushService#termination()}).
     * It is how a caller follows the thread after a {@link #beginCapture()}
     * that failed: that rollback asked the thread to discard the take and
     * left the pipeline idle, so {@code cancelStart()} is refused, and the
     * signal completes once the thread has deleted the segment and manifest
     * files it created for the take (best-effort: what an I/O error keeps
     * from being deleted is left and the error logged). If that thread had
     * already ended on its own before the discard was asked for — a
     * throwable that escaped its drain loop sealed the take early — the
     * discard deletes nothing, the take stays as it was sealed early, and
     * the signal has already completed. The next {@code prepare(long)} of this
     * pipeline is refused until that thread has marked itself terminated
     * ({@link CaptureFlushService#isTerminated()}), right before the signal
     * completes. A completed stage when no
     * prepare has created a take's flush service (never prepared, or the
     * last prepare failed before it created one). Caller thread; it reads a
     * field and never waits.
     *
     * @return the signal; a holder cannot complete it, and a dependent
     *         registered with a non-async method runs on the
     *         {@code capture-flush} thread, or on the registering thread if
     *         the signal has completed already
     */
    public CompletionStage<Void> termination() {
        CaptureFlushService service = flush;
        return service == null ? CompletableFuture.completedStage(null) : service.termination();
    }

    /**
     * Returns the early-seal signal of the current take, or of the last take
     * until the next {@link #prepare(long)}: it completes, at most once, on the
     * {@code capture-flush} thread, when that thread has sealed the take on
     * its own — disk exhaustion or a write failure ({@link EarlySeal}) — and
     * that seal is done; never before the take's readiness. It never
     * completes for the seal {@link #requestStop()} requests
     * ({@link #stopSealFailure()} reports a lane that threw in that seal), for
     * a cancelled start ({@link #cancelStart()}), for the rollback of a failed
     * start or for the flush service's {@code stopAndAbandon} test seam, never
     * on the audio thread and never exceptionally, and a holder cannot
     * complete it; see {@link CaptureFlushService#earlySeal()}, including
     * the early seal in the final sweep of a stop already requested. The
     * pipeline does nothing on it: the callback stays installed and the
     * transport keeps its state until {@code requestStop()}, after which
     * {@link #completeStop()} returns the clips of what was sealed. Each
     * prepare creates the take's own signal, so a pipeline started again
     * never hands out the previous take's. Once the take's flush thread has
     * terminated — as when {@code completeStop()} has returned the clips —
     * the signal has completed if it ever will. Caller thread (the one that
     * runs the take's lifecycle).
     *
     * @return the signal; a dependent registered with a non-async method
     *         runs on the {@code capture-flush} thread, or on the registering
     *         thread if the signal has completed already
     * @throws IllegalStateException if no prepare has created a take's flush
     *                               service yet ({@link #prepare(long)} never
     *                               called, or the last one failed before it
     *                               created one)
     */
    public CompletionStage<EarlySeal> earlySeal() {
        CaptureFlushService service = flush;
        if (service == null) {
            throw new IllegalStateException("Recording pipeline has not been started");
        }
        return service.earlySeal();
    }

    /**
     * Returns the failure of the seal {@link #requestStop()} requested for the
     * current take, or for the last take until the next {@link #prepare(long)}, if
     * a lane's seal threw in it ({@link StopSealFailure}): a segment whose
     * seal failed is left as its {@code .part} for recovery, the take's final
     * manifest reads {@code seal-status=aborted} with
     * {@code sealed-by=write-failure} when the flush thread's write of it
     * lands ({@link #finalManifestFailure()} reports one that did not), and
     * {@link #completeStop()} still returns the clips it built.
     * Empty when no lane's seal threw in that seal, for a take the
     * {@code capture-flush} thread sealed early ({@link #earlySeal()} reports
     * that one, also when it sealed the take in the final sweep of the stop),
     * for a cancelled start, for the rollback of a failed start and for the
     * flush service's {@code stopAndAbandon} test seam; see
     * {@link CaptureFlushService#stopSealFailure()}. Final once the take's
     * flush thread has terminated — as when the signal {@code requestStop()}
     * returned has completed; read before that, empty may only mean that the
     * seal has not run yet. Each prepare creates the take's own flush
     * service, so a pipeline started again never reports the previous take's.
     * Caller thread (the one that runs the take's lifecycle).
     *
     * @return the failure of the stop's seal, or empty
     * @throws IllegalStateException if no prepare has created a take's flush
     *                               service yet ({@link #prepare(long)} never
     *                               called, or the last one failed before it
     *                               created one)
     */
    public Optional<StopSealFailure> stopSealFailure() {
        CaptureFlushService service = flush;
        if (service == null) {
            throw new IllegalStateException("Recording pipeline has not been started");
        }
        return service.stopSealFailure();
    }

    /**
     * Returns the failure of the final manifest write of the current take, or
     * of the last take until the next {@link #prepare(long)}, if the write of the
     * manifest that carries the take's seal — {@code sealed}/{@code stop},
     * {@code aborted}/{@code device-loss}, {@code aborted}/{@code write-failure}
     * — failed on every attempt and no later attempt landed it
     * ({@link FinalManifestFailure}): every lane had its seal first, and
     * {@link #completeStop()} still returns the clips it built, but the
     * manifest on disk is the last one written and reads
     * {@code seal-status=streaming}, so the take is recorded neither as
     * stopped nor as rescued, and the recovery scan ({@link TakeRecovery#scan};
     * story 332 runs it on project open) treats it as a crash candidate and
     * rebuilds it; the value carries the reason the
     * manifest was to carry. Independent of {@link #stopSealFailure()}: a
     * stop or a rescue whose every lane sealed can report this and nothing
     * else, and a lane that threw can report both. Empty when the final
     * write landed, for a cancelled start, for the rollback of a failed start
     * and for the flush service's {@code stopAndAbandon} test seam; see
     * {@link CaptureFlushService#finalManifestFailure()}. Final once the
     * take's flush thread has terminated — as when the signal
     * {@code requestStop()} returned has completed; read before that, empty
     * may only mean that the seal has not run yet. Each prepare creates the
     * take's own flush service, so a pipeline started again never reports
     * the previous take's. Caller thread (the one that runs the take's
     * lifecycle).
     *
     * @return the failure of the final manifest write, or empty
     * @throws IllegalStateException if no prepare has created a take's flush
     *                               service yet ({@link #prepare(long)} never
     *                               called, or the last one failed before it
     *                               created one)
     */
    public Optional<FinalManifestFailure> finalManifestFailure() {
        CaptureFlushService service = flush;
        if (service == null) {
            throw new IllegalStateException("Recording pipeline has not been started");
        }
        return service.finalManifestFailure();
    }

    /**
     * Returns the recording session for the given track (its current lane
     * while recording, its last lane after a stop), or {@code null} before
     * {@link #prepare(long)} and after a start that was cancelled or rolled
     * back. While the take is being prepared the {@code capture-flush}
     * thread may still be starting that session; while the finalisation is
     * {@linkplain #isFinalizationPending() pending} it may still be sealing
     * it; its results are final once {@link #completeStop()} has returned
     * the clips.
     *
     * @param track the track
     * @return the recording session, or {@code null}
     */
    public RecordingSession getSession(Track track) {
        TrackCapture capture = captures.get(track);
        return capture == null ? null : capture.session();
    }

    /**
     * Returns the list of armed tracks involved in this recording.
     *
     * @return the armed tracks
     */
    public List<Track> getArmedTracks() {
        return armedTracks;
    }

    /**
     * Returns an unmodifiable map of tracks to their recorded clips,
     * populated by the {@link #completeStop()} that returns them — empty
     * while the finalisation is {@linkplain #isFinalizationPending() pending}.
     *
     * @return the map of recorded clips
     */
    public Map<Track, AudioClip> getRecordedClips() {
        return Collections.unmodifiableMap(recordedClips);
    }

    /**
     * Returns the count-in mode configured for this pipeline.
     *
     * @return the count-in mode
     */
    public CountInMode getCountInMode() {
        return countInMode;
    }

    /**
     * Returns the input monitoring mode configured for this pipeline.
     *
     * <p>This is the pipeline-level <em>default</em> monitoring mode
     * applied to newly armed tracks that are still at the sentinel
     * {@link InputMonitoringMode#OFF} default when the pipeline
     * starts. Per-track overrides set via
     * {@link Track#setInputMonitoring(InputMonitoringMode)} take
     * precedence and are never overwritten.</p>
     *
     * @return the pipeline default monitoring mode
     */
    public InputMonitoringMode getMonitoringMode() {
        return monitoringMode;
    }

    /**
     * Returns the punch range configured for this pipeline, or {@code null}
     * if no punch recording is active.
     *
     * @return the punch range, or {@code null}
     */
    public PunchRange getPunchRange() {
        return punchRange;
    }

    /**
     * Returns the beat position at which recording started.
     *
     * <p>This is captured when {@link #prepare(long)} is called — the punch
     * start when a punch is set, otherwise the transport's position — and is
     * the take's anchor. It does not position the recorded clips: each clip
     * starts where its first frame was actually written, less the track's
     * compensation (PR #984 review), which under punch gating can be later
     * than this anchor — a record start inside the punch region writes from
     * the playhead. When the transport is stopped
     * or paused as capture begins, {@link #beginCapture()} puts the transport
     * back at the position it had then, so a seek while the take was being
     * prepared cannot separate recording from this anchor; over a rolling
     * transport it does not, so when this anchor is the transport's position,
     * recording begins about the preparation time after it (see
     * {@code beginCapture()}).</p>
     *
     * <p>It is the manifest's {@code start-beat}, and it outlives the take:
     * only the next {@link #prepare(long)} replaces it, so after a stop or a
     * device-loss rescue ({@link #requestStop(TakeManifest.SealedBy)}) it
     * still names where the last take began — the position the record
     * coordinator seeks to when the lost device returns (story 327).</p>
     *
     * @return the recording start beat position
     */
    public double getRecordingStartBeat() {
        return recordingStartBeat;
    }

    /**
     * Returns the frame position of {@link #getRecordingStartBeat()} at the
     * tempo current when {@link #prepare(long)} ran — the manifest's {@code start-frame}.
     */
    public long getRecordingStartFrame() {
        return recordingStartFrame;
    }

    /**
     * Whether {@link #getRecordingStartFrame()} is a punch-in: the start of
     * the transport's enabled punch region, or of this pipeline's punch
     * range, which {@link #prepare(long)} read as the take's anchor. Such a
     * take is recording while the transport plays its pre-roll, the frames
     * before the punch-in; any other take's start-frame is the transport's
     * position when {@link #prepare(long)} ran. Like the start-frame, only
     * the next {@link #prepare(long)} replaces it.
     *
     * @return whether the take's start-frame is a punch-in
     */
    public boolean isRecordingStartAPunchIn() {
        return recordingStartIsAPunchIn;
    }

    /**
     * Returns the transport frame of {@code beats} at the take's tempo and
     * rate — the unit of the manifest's frames, as {@link #noteClockEvent}
     * takes them. Meaningful once {@link #prepare(long)} ran. Caller thread.
     *
     * @param beats a transport position in beats
     * @return that position in the take's transport frames
     */
    public long transportFrameOf(double beats) {
        return beatsToFrames(beats, takeTempoBpm);
    }

    // ─────────────────────────────────────────────────────────────────────
    // Take directory, flush seams and limits
    // ─────────────────────────────────────────────────────────────────────

    /** Returns the take directory segments and the manifest are written under. */
    public Path getTakeDirectory() {
        return outputDirectory;
    }

    /** Returns the {@code take.manifest} path inside the take directory. */
    public Path getTakeManifestPath() {
        return TakeManifest.manifestPath(outputDirectory);
    }

    /**
     * Blocks until every block published to the ring before this call has
     * been applied by the flush thread, bounded by
     * {@link CaptureFlushService#DEFAULT_AWAIT_TIMEOUT}. Test/diagnostic
     * seam. Any thread but the flush thread.
     *
     * @throws IllegalStateException if capture never began (the pipeline was
     *                               never started, its take is still being
     *                               prepared, or its start was cancelled or
     *                               rolled back), the bound elapses, or the
     *                               flush thread has stopped with blocks
     *                               unapplied
     */
    public void awaitFlushed() {
        awaitFlushed(CaptureFlushService.DEFAULT_AWAIT_TIMEOUT);
    }

    /**
     * Blocks until every block published before this call has been applied,
     * or {@code timeout} elapses.
     *
     * @see #awaitFlushed()
     */
    public void awaitFlushed(Duration timeout) {
        CaptureFlushService service = flush;
        // A pending finalisation's thread may still be in the final sweep,
        // before anything is sealed: that take was started.
        if (service == null || (!active && !finalizationPending && !service.isSealed())) {
            throw new IllegalStateException("Recording pipeline has not been started");
        }
        service.awaitFlushed(timeout);
    }

    /**
     * Returns how many incoming blocks the callback dropped because the ring
     * was full, in the current take or in the last one until the next
     * {@link #prepare(long)}; {@code 0} while the pipeline holds no ring (see
     * {@link #getCaptureRing()}).
     */
    public long getOverflowCount() {
        long total = 0;
        for (CaptureRing input : inputRings) total += input.overflowCount();
        return total;
    }

    /**
     * Returns how many blocks the callbacks have published into the take's
     * rings — the take's own and each sibling input's — in the current take
     * or in the last one until the next {@link #prepare(long)}; {@code 0} while
     * the pipeline holds no ring (see {@link #getCaptureRing()}). Published
     * blocks are what the flush thread writes, so a count that no longer
     * grows says that no callback publishes any more. Any thread.
     */
    public long getPublishedBlocks() {
        long total = 0;
        for (CaptureRing input : inputRings) total += input.publishedBlocks();
        return total;
    }

    /**
     * Returns how many delivered frames the callback had to cut off because
     * their block was longer than a ring slot ({@code format.bufferSize()}
     * frames), in the current take or in the last one until the next
     * {@link #prepare(long)}; {@code 0} while the pipeline holds no ring (see
     * {@link #getCaptureRing()}). Any thread.
     */
    public long getTruncatedFrames() {
        long total = 0;
        for (CaptureRing input : inputRings) total += input.truncatedFrames();
        return total;
    }

    /**
     * Returns how many truncation episodes — runs of blocks longer than a
     * ring slot, each one {@code gap=…|0} entry — the current take opened, or
     * the last one until the next {@link #prepare(long)}; {@code 0} while the
     * pipeline holds no take. Any thread.
     */
    public long getTruncationEpisodes() {
        CaptureFlushService service = flush;
        return service == null ? 0L : service.truncationEpisodes();
    }

    /**
     * Returns how many blocks the stream rendered into the current take's
     * files (or the last take's until the next {@link #prepare(long)}) with
     * no captured input behind them while its input was live: the blocks of
     * the take's {@code input-silence} entries, one per block with frames
     * inside the punch region, whatever the lap. Silence the input's stop
     * covers is not in it, nor the tail of a take a device loss sealed; the
     * tail of any other seal is (story 338, rulings E24, E48, E49, E76, E79
     * and E90). {@code 0} while the pipeline holds no take. Any thread.
     */
    public long getStarvedInputBlocks() {
        CaptureFlushService service = flush;
        return service == null ? 0L : service.starvedInputBlocks();
    }

    /** Returns the frames inside the punch region of the blocks {@link #getStarvedInputBlocks()} counts. Any thread. */
    public long getStarvedInputFrames() {
        CaptureFlushService service = flush;
        return service == null ? 0L : service.starvedInputFrames();
    }

    /**
     * Returns the ring-overflow blocks of the current take (or the last one
     * until the next {@link #prepare(long)}) that have a {@code gap=} line and
     * whose run reaches into the punch region, all of them with no punch
     * region: blocks that carried audio a track records, and input-starved
     * blocks where an applied starved block in their place would count; and,
     * at a stop that is not a device loss's in a take not sealed early, the
     * blocks a ring received after the take's final sweep that carried such
     * audio (story 338, rulings E86, E213 and E273 to E287). A run of dropped
     * blocks is counted once the block after it is applied, once the input's
     * starved run it leads into has ended, or at the seal when none follows.
     * {@code 0} while the pipeline holds no take. Any thread.
     */
    public long getFileOverflowBlocks() {
        CaptureFlushService service = flush;
        return service == null ? 0L : service.fileOverflowBlocks();
    }

    /**
     * Returns the frames {@link #getTruncatedFrames()} counts that lie inside
     * the punch region, after the kept frames of their block (story 338,
     * ruling E86). {@code 0} while the pipeline holds no take. Any thread.
     */
    public long getFileTruncatedFrames() {
        CaptureFlushService service = flush;
        return service == null ? 0L : service.fileTruncatedFrames();
    }

    /**
     * Returns the truncation episodes {@link #getTruncationEpisodes()} counts
     * that have at least one truncated frame inside the punch region (story
     * 338, ruling E86). {@code 0} while the pipeline holds no take. Any thread.
     */
    public long getFileTruncationEpisodes() {
        CaptureFlushService service = flush;
        return service == null ? 0L : service.fileTruncationEpisodes();
    }

    /**
     * Returns whether the current take's capture takes no clock event any
     * more: its {@code capture-flush} thread has sealed it, early or for a
     * stop, or has terminated, so {@link #noteClockEvent} ignores what it is
     * handed ({@link CaptureFlushService#ignoresClockEvents()}; story 338,
     * ruling E280). Volatile reads only and no allocation, so a caller may
     * ask on every display frame. {@code false} while no prepare has created
     * a take's flush service. Any thread.
     *
     * @return whether the take's capture has been sealed or its thread has ended
     */
    public boolean isCaptureSealed() {
        CaptureFlushService service = flush;
        return service != null && service.ignoresClockEvents();
    }

    /**
     * Hands a clock event to the current take, dated at {@code frame}, a
     * transport frame at the take's rate: the flush thread writes it into
     * {@code take.manifest} as a {@code clock} entry on its next pass, or at
     * the seal (story 338, rulings E30, E40 and E62). Any thread; never
     * blocks. Ignored while no take is prepared and once the take is sealed
     * or its thread has ended ({@link #isCaptureSealed()}).
     *
     * @param event what the clock did; not {@code null}
     * @param frame the transport frame the event is dated at
     */
    public void noteClockEvent(TakeManifest.ClockEvent event, long frame) {
        Objects.requireNonNull(event, "event must not be null");
        CaptureFlushService service = flush;
        if (service != null) {
            service.noteClockEvent(event, frame);
        }
    }

    /**
     * Sets the segment rotation caps (defaults 30 min / 500 MB). Must be
     * called before {@link #prepare(long)}.
     *
     * @param maxSegmentDuration rotate when a segment holds this much audio; positive
     * @param maxSegmentBytes    rotate when a segment's data chunk reaches this size, and
     *                           before an append would take it past this size; positive and
     *                           at most {@link SegmentWriter#MAX_DATA_BYTES}
     * @throws IllegalArgumentException if a cap is out of range
     * @throws IllegalStateException    if a take is being prepared or is recording, or
     *                                  the previous take is still being finalised
     */
    public void setSegmentLimits(Duration maxSegmentDuration, long maxSegmentBytes) {
        requireInactive("segment limits");
        Objects.requireNonNull(maxSegmentDuration, "maxSegmentDuration must not be null");
        if (maxSegmentDuration.isZero() || maxSegmentDuration.isNegative()) {
            throw new IllegalArgumentException("maxSegmentDuration must be positive: " + maxSegmentDuration);
        }
        long byteCap = RecordingSession.requireSegmentByteCap(maxSegmentBytes);
        this.maxSegmentDuration = maxSegmentDuration;
        this.maxSegmentBytes = byteCap;
    }

    /** Returns the segment duration cap. */
    public Duration getMaxSegmentDuration() {
        return maxSegmentDuration;
    }

    /** Returns the segment byte cap. */
    public long getMaxSegmentBytes() {
        return maxSegmentBytes;
    }

    /**
     * Sets the writers' force-to-storage cadence (default
     * {@link SegmentWriter#DEFAULT_FORCE_CADENCE}, 5 s). Must be called
     * before {@link #prepare(long)}.
     */
    public void setForceCadence(Duration forceCadence) {
        requireInactive("force cadence");
        Objects.requireNonNull(forceCadence, "forceCadence must not be null");
        if (forceCadence.isNegative()) {
            throw new IllegalArgumentException("forceCadence must not be negative: " + forceCadence);
        }
        this.forceCadence = forceCadence;
    }

    /** Returns the force cadence the sessions' writers use. */
    public Duration getForceCadence() {
        return forceCadence;
    }

    /**
     * Sets the monotonic clock the writers' force cadence, the headroom
     * watch, the manifest retry interval and the peak publication interval
     * read (default
     * {@code System::nanoTime}). Test/diagnostic seam; must be called before
     * {@link #prepare(long)}.
     */
    public void setNanoClock(LongSupplier nanoClock) {
        requireInactive("nano clock");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
    }

    /**
     * Sets the sink for user-facing warnings (ring overflow, block
     * truncation, low disk, disk exhaustion, early seal, a segment that
     * could not be sealed, an unwritable manifest, a flush-loop failure);
     * {@code null} logs at WARNING. Called on the {@code capture-flush}
     * thread only; a sink that touches the UI must marshal itself. A sink
     * that throws a {@link RuntimeException} is logged and ignored; it can
     * never end a take. In the application, the record coordinator sets it
     * for each take. Must be called before {@link #prepare(long)}.
     */
    public void setWarningSink(Consumer<String> warningSink) {
        requireInactive("warning sink");
        this.warningSink = warningSink;
    }

    /**
     * Sets the sink for the peak snapshots of the lanes being captured
     * (Recording Reliability book §4.5; default: none are delivered, and
     * none are built). For
     * each armed track the sink receives an immutable
     * {@link CapturePeakSnapshot} of the current lane's bounded, decimated
     * peak mirror: at most once per
     * {@link CaptureFlushService#PEAK_PUBLISH_INTERVAL} while the lane gains
     * frames, and once more when the lane is finalized — at each loop wrap
     * in loop-record, and when the take is sealed. Called on the
     * {@code capture-flush} thread only, never on the audio callback; a sink
     * that touches the UI must marshal itself. Whatever a sink throws — a
     * {@link RuntimeException} or an {@link Error} — is logged, once per
     * track of a take, and ignored; it can never end a take, and it never
     * replaces the failure of a seal. Must be called before
     * {@link #prepare(long)}.
     *
     * @param peakSnapshotSink the sink; not {@code null}
     * @throws IllegalStateException if a take is being prepared or is recording, or the
     *                               previous take is still being finalised
     */
    public void setPeakSnapshotSink(Consumer<CapturePeakSnapshot> peakSnapshotSink) {
        requireInactive("peak snapshot sink");
        this.peakSnapshotSink = Objects.requireNonNull(peakSnapshotSink, "peakSnapshotSink must not be null");
    }

    /** Injects the disk-headroom watch the flush thread ticks (default: the take directory's file store). */
    void setDiskHeadroomWatch(DiskHeadroomWatch watch) {
        requireInactive("disk headroom watch");
        this.diskHeadroomWatch = watch;
    }

    /**
     * Requests a ring of at least {@code slots} slots (0 = the
     * format-derived default). A request the ring refuses — more than
     * {@link CaptureRing#MAX_SLOTS} — is accepted here and fails the next
     * {@link #prepare(long)} at the ring allocation.
     */
    void setRingSlots(int slots) {
        requireInactive("ring size");
        if (slots < 0) {
            throw new IllegalArgumentException("slots must not be negative: " + slots);
        }
        this.ringSlots = slots;
    }

    /** Replaces how per-lane sessions are created (start-failure tests). */
    void setSessionFactory(TrackCapture.SessionFactory factory) {
        requireInactive("session factory");
        this.sessionFactory = Objects.requireNonNull(factory, "factory must not be null");
    }

    /**
     * Replaces how every segment gets its channel in the sessions the
     * pipeline's own factory builds (test seam: a delegating channel makes
     * the writers' {@code force} calls observable). A factory installed
     * with {@link #setSessionFactory} builds its sessions itself and is not
     * affected. Must be called before {@link #prepare(long)}.
     *
     * @throws IllegalStateException if a take is being prepared or is recording, or the
     *                               previous take is still being finalised
     */
    void setChannelOpener(SegmentWriter.ChannelOpener opener) {
        requireInactive("channel opener");
        this.channelOpener = Objects.requireNonNull(opener, "opener must not be null");
    }

    /**
     * Fault seam (test-only): {@code fault} runs inside the rollback of a
     * failed {@link #prepare(long)} or {@link #beginCapture()} — after
     * {@code beginCapture()}'s rollback has removed the recording callback,
     * and before the take's flush service is asked to discard the take — so
     * a test can make the rollback itself throw. {@code null} removes it.
     */
    void setRollbackFault(Runnable fault) {
        this.rollbackFault = fault;
    }

    /**
     * Returns the flush service of the current take, or of the last take
     * until the next {@link #prepare(long)}; {@code null} before the first
     * prepare and after a prepare that failed before it created one.
     */
    CaptureFlushService getCaptureFlushService() {
        return flush;
    }

    /**
     * Returns the capture ring of the current take, or of the last take
     * until the next {@link #prepare(long)}; {@code null} before the first
     * prepare and after a prepare that failed before it allocated one.
     */
    CaptureRing getCaptureRing() {
        return ring;
    }

    /**
     * Refuses a pre-start setting while a take is being prepared or is
     * recording, and while one is still finalising: the
     * {@code capture-flush} thread starts lane 0's sessions while the take is
     * being prepared, and in loop-record it creates each later lane on that
     * thread — ahead of the lap, or at a wrap, also in the final sweep —
     * through {@link #newSession}, which
     * reads the segment limits, the force cadence, the clock and the channel
     * opener. The other settings wait for the take in the same way.
     */
    private void requireInactive(String what) {
        if (preparing) {
            throw new IllegalStateException("cannot change the " + what + " while a take is being prepared");
        }
        if (active) {
            throw new IllegalStateException("cannot change the " + what + " while recording");
        }
        if (finalizationPending) {
            throw new IllegalStateException("cannot change the " + what
                    + " while the previous take is still being finalised");
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Driver round-trip latency compensation
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Returns the driver-reported round-trip latency this pipeline will
     * compensate for at {@link #prepare(long)}. Defaults to
     * {@link RoundTripLatency#UNKNOWN} (no compensation).
     *
     * @return the configured round-trip latency; never {@code null}
     */
    public RoundTripLatency getReportedLatency() {
        return reportedLatency;
    }

    /**
     * Configures the primary device's effective round-trip latency, including user calibration.
     * Must be called <em>before</em> {@link #prepare(long)} — the pipeline
     * captures the value once when each session starts so it cannot
     * drift mid-take. Typical use is to read
     * {@code AudioBackend.reportedLatency()} once per opened stream and
     * pass the result here.
     *
     * <p>This is the round-trip caused by the driver's own input/output
     * buffer pipelines (story this method was added for) — separate
     * from PDC (story 124), which compensates plugin latency inside the
     * graph.</p>
     *
     * @param latency the round-trip latency the driver reported; must
     *                not be {@code null}
     */
    public void setReportedLatency(RoundTripLatency latency) {
        this.reportedLatency = Objects.requireNonNull(latency, "latency must not be null");
        reportedLatencyConfigured = true;
        reportedLatencyDevice = null;
    }

    /**
     * Configures a device-qualified calibration, including an explicit zero.
     * Physical sources on other devices retain their own driver latency.
     * Must be called before {@link #prepare(long)}.
     */
    public void setReportedLatency(DeviceId device, RoundTripLatency latency) {
        setReportedLatency(latency);
        reportedLatencyDevice = Objects.requireNonNull(device, "device must not be null");
    }

    private boolean calibrationMatches(com.benesquivelmusic.daw.core.audio.CaptureRoutingPlan.Source source) {
        return reportedLatencyDevice.backend().equals(source.device().backend())
                && source.selectionLabels().contains(reportedLatencyDevice.name());
    }

    /**
     * Returns whether driver round-trip compensation is enabled. Mirrors
     * the "Apply latency compensation to recorded takes" toggle in the
     * Audio Settings dialog. Default is {@code true}.
     *
     * @return {@code true} when compensation is applied to recorded clip
     *         start positions
     */
    public boolean isApplyLatencyCompensation() {
        return applyLatencyCompensation;
    }

    /**
     * Enables or disables driver round-trip compensation. Useful for
     * diagnostic listening or for users wired through a hardware
     * monitor mixer who already pre-compensate. Must be called
     * <em>before</em> {@link #prepare(long)}.
     *
     * @param apply {@code true} to compensate, {@code false} to leave
     *              recorded takes uncompensated
     */
    public void setApplyLatencyCompensation(boolean apply) {
        this.applyLatencyCompensation = apply;
    }

    /**
     * Returns the compensation amount (in sample frames) the pipeline
     * resolved at {@link #prepare(long)} from the configured
     * {@link #getReportedLatency()} and toggle state. {@code 0} when
     * compensation is disabled or the driver reports zero latency. Only
     * meaningful after {@link #prepare(long)}.
     *
     * @return resolved compensation in sample frames (never negative)
     */
    public long getResolvedCompensationFrames() {
        return resolvedCompensationFrames;
    }

    /**
     * The current take's count-in: the schedule
     * {@link #beginCapture(Runnable, CountInSchedule)} installed, in whatever
     * phase it is now, until the next {@link #prepare(long)}. Empty for a take
     * that began capture at once.
     *
     * @return the take's count-in, or empty
     */
    public Optional<CountInSchedule> countInSchedule() {
        return Optional.ofNullable(countInSchedule);
    }

    /**
     * Returns whether input monitoring should be active, given the current
     * monitoring mode and transport state.
     *
     * <p>This reflects the pipeline-level default and does <em>not</em>
     * consider per-track monitoring overrides. Use
     * {@link #isInputMonitoringActive(Track)} to ask the question for a
     * specific armed track (per-track mode + transport state + panic
     * button), which is what the render pipeline consults in its
     * per-track read step.</p>
     *
     * @return {@code true} if input monitoring is active at the pipeline
     *         level
     */
    public boolean isInputMonitoringActive() {
        return switch (monitoringMode) {
            case OFF -> false;
            case ALWAYS -> true;
            case AUTO -> active;
            // Tape mode at the pipeline level is treated as "input audible
            // while stopped or recording" since there is no per-track
            // context here; use isInputMonitoringActive(Track) for the
            // full tape-mode resolution.
            case TAPE -> !active
                    || transport.getState() == com.benesquivelmusic.daw.core.transport.TransportState.RECORDING;
        };
    }

    /**
     * Returns whether input monitoring should be audible for the given
     * armed track, taking into account the track's per-track monitoring
     * mode, the current transport state, any configured punch range, and
     * the global "Mute All Inputs" panic switch.
     *
     * <p>This is the per-track query used by the render pipeline to
     * decide whether to pass the routed input buffer through to the
     * track's {@link com.benesquivelmusic.daw.core.audio.MixerChannel}
     * (input audible) or to let the normal playback signal reach the
     * channel (input muted).</p>
     *
     * @param track the armed track to query (must not be {@code null})
     * @return {@code true} if the input should be audible for that track
     */
    public boolean isInputMonitoringActive(Track track) {
        return resolveMonitoring(track).inputAudible();
    }

    /**
     * Resolves the {@link com.benesquivelmusic.daw.sdk.audio.MonitoringResolution}
     * for the given track, consulting its per-track monitoring mode, the
     * current transport state, punch status, and the global
     * {@linkplain #isAllInputsMuted() panic switch}.
     *
     * @param track the track to resolve for (must not be {@code null})
     * @return the monitoring resolution for this block; never {@code null}
     */
    public com.benesquivelmusic.daw.sdk.audio.MonitoringResolution resolveMonitoring(Track track) {
        Objects.requireNonNull(track, "track must not be null");
        if (allInputsMuted) {
            return com.benesquivelmusic.daw.sdk.audio.MonitoringResolution.SILENT;
        }
        InputMonitoringMode mode = track.getInputMonitoring();
        return mode.resolve(
                transport.getState(),
                track.isArmed(),
                isInsidePunchRange(),
                format.sampleRate());
    }

    /**
     * Returns whether the transport's current position is inside the
     * configured punch range (if any). Pipelines without a punch range
     * report {@code true}, matching the classic tape-machine behaviour
     * where the whole timeline is "inside" and tape-mode acts as a
     * simple play/record monitor toggle.
     */
    private boolean isInsidePunchRange() {
        PunchRegion transportPunch = transport.isPunchEnabled()
                ? transport.getPunchRegion()
                : null;
        if (transportPunch != null) {
            double pos = transport.getPositionInBeats();
            double bpm = transport.getTempo();
            double startBeats = (transportPunch.startFrames() / projectSampleRate)
                    * (bpm / 60.0);
            double endBeats = (transportPunch.endFrames() / projectSampleRate)
                    * (bpm / 60.0);
            return pos >= startBeats && pos < endBeats;
        }
        if (punchRange != null) {
            double pos = transport.getPositionInBeats();
            return pos >= punchRange.punchInBeat() && pos < punchRange.punchOutBeat();
        }
        return true;
    }

    /**
     * Returns {@code true} if the global "Mute All Inputs" panic switch
     * is engaged. When {@code true}, {@link #resolveMonitoring(Track)}
     * returns {@link com.benesquivelmusic.daw.sdk.audio.MonitoringResolution#SILENT}
     * for every track, silencing every monitor send without altering
     * any configured per-track monitoring modes or affecting the
     * recorded signal.
     *
     * @return whether the panic switch is engaged
     */
    public boolean isAllInputsMuted() {
        return allInputsMuted;
    }

    /**
     * Engages or releases the global "Mute All Inputs" panic switch.
     * Typically wired to the mixer header's panic button — the
     * drummer-tracking lifesaver for silencing every monitor send in
     * one click without changing any configured monitoring modes or
     * altering what is being recorded to disk.
     *
     * @param muted {@code true} to silence all monitor inputs,
     *              {@code false} to restore normal per-track resolution
     */
    public void setAllInputsMuted(boolean muted) {
        this.allInputsMuted = muted;
    }

    /**
     * Finds all armed tracks in the given list.
     *
     * @param tracks the tracks to search
     * @return a list of tracks that are armed for recording
     */
    public static List<Track> findArmedTracks(List<Track> tracks) {
        Objects.requireNonNull(tracks, "tracks must not be null");
        List<Track> armed = new ArrayList<>();
        for (Track track : tracks) {
            if (track.isArmed()) {
                armed.add(track);
            }
        }
        return armed;
    }

    private long beatsToFrames(double beats, double bpm) {
        double seconds = beats * 60.0 / bpm;
        return Math.round(seconds * format.sampleRate());
    }

    /**
     * Whether {@code compClip} is a main-lane slice of one of {@code laps}:
     * a slice lists exactly its lap's segment files
     * ({@code TakeComping.compile}), which no other lap shares.
     */
    private static boolean isSliceOfAnyOf(AudioClip compClip, List<AudioClip> laps) {
        for (AudioClip lap : laps) {
            if (!lap.getSourceSegmentPaths().isEmpty()
                    && lap.getSourceSegmentPaths().equals(compClip.getSourceSegmentPaths())) {
                return true;
            }
        }
        return false;
    }

    // ─────────────────────────────────────────────────────────────────────
    // Loop-record (story 132)
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Returns whether loop-record mode is enabled. When {@code true}, each
     * loop lap of the {@link Transport} is stacked as a new {@link TakeLane}
     * of each armed track's {@link TakeComping}, rather than the pipeline
     * recording one long session across the laps.
     */
    public boolean isLoopRecord() {
        return loopRecord;
    }

    /**
     * Enables or disables loop-record mode. Must be called before
     * {@link #prepare(long)}: the mode is part of the take's configuration, and a
     * change while a take is being prepared or is recording is refused.
     *
     * <p>The mode takes effect only over an enabled loop: a take prepared
     * with loop playback disabled is a plain session whatever this flag
     * says (story 328 review) — laps are loop passes, and without a wrap
     * there is none to stack.</p>
     *
     * @throws IllegalStateException if a take is being prepared or is recording, or the
     *                               previous take is still being finalised
     */
    public void setLoopRecord(boolean loopRecord) {
        requireInactive("loop-record mode");
        this.loopRecord = loopRecord;
    }

    /**
     * Returns an unmodifiable map of the loop-record laps stacked so far,
     * keyed by armed track, in lap order — the ingestion path of the one
     * take model (book §3.5). The map is populated as each loop lap wraps
     * (on the flush thread; the values are immutable snapshots); once
     * {@link #completeStop()} has returned the clips it holds the final
     * laps, which are then also the track's take lanes
     * ({@link #getRecordedTakeLanes()}). While the finalisation is
     * {@linkplain #isFinalizationPending() pending} the flush thread may not
     * have stacked the last lap yet.
     *
     * <p>Package-private: an observation seam for the package's tests, which
     * read the laps while the finalisation is pending; the one take model's
     * public face is {@link #getRecordedTakeLanes()}.</p>
     *
     * @return the per-track lap clips (never {@code null}; tracks without a lap are absent)
     */
    Map<Track, List<AudioClip>> getLapClips() {
        Map<Track, List<AudioClip>> laps = new LinkedHashMap<>();
        for (Map.Entry<Track, TrackCapture> entry : captures.entrySet()) {
            List<AudioClip> lapClips = entry.getValue().lapClips();
            if (!lapClips.isEmpty()) {
                laps.put(entry.getKey(), lapClips);
            }
        }
        return Collections.unmodifiableMap(laps);
    }

    /**
     * Returns an unmodifiable map of the take lanes the {@link #completeStop()}
     * that returned them added to each armed track's {@link TakeComping}, in
     * lap order — empty for a plain take and while the finalisation is
     * {@linkplain #isFinalizationPending() pending}. The caller's undo
     * removes these lanes together with the comp clip in
     * {@link #getRecordedClips()}.
     *
     * @return the per-track take lanes (never {@code null})
     */
    public Map<Track, List<TakeLane>> getRecordedTakeLanes() {
        return Collections.unmodifiableMap(recordedTakeLanes);
    }

    /**
     * Returns, per track whose lanes {@link #completeStop()} added, the comp
     * selection the track had immediately before this take's laps were
     * ingested (story 328 review). Ingesting the take's default region
     * deselects every earlier region it overlaps; the caller's undo of the
     * take restores this selection and recompiles, so an earlier take's
     * comp plays again exactly as it did before Record was pressed. Empty
     * for a plain take and while the finalisation is pending.
     *
     * @return the per-track pre-ingestion comp regions (never {@code null})
     */
    public Map<Track, List<CompRegion>> getCompSelectionBeforeIngestion() {
        return Collections.unmodifiableMap(compSelectionBeforeIngestion);
    }
}
