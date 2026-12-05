package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipSourceFrames;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.UndoManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

class ClipTrimHandlerTest {
    private static final double PLAYBACK_RATE_HZ = 48_000.0;
    private static final double TEMPO_BPM = 120.0;
    private static final int FRAMES_PER_BEAT = 24_000;

    private UndoManager undoManager;
    private List<Track> tracks;
    private double pixelsPerBeat;
    private double scrollXBeats;
    private double scrollYPixels;
    private double trackHeight;
    private boolean snapEnabled;
    private GridResolution gridResolution;
    private int beatsPerBar;
    private int refreshCount;

    @BeforeEach
    void setUp() {
        undoManager = new UndoManager();
        tracks = new ArrayList<>();
        pixelsPerBeat = 40.0;
        scrollXBeats = 0.0;
        scrollYPixels = 0.0;
        trackHeight = 80.0;
        snapEnabled = false;
        gridResolution = GridResolution.QUARTER;
        beatsPerBar = 4;
        refreshCount = 0;
    }

    private ClipTrimHandler createHandler() {
        // Story 293 — the handler now takes a Deps record of direct functional
        // dependencies (the former Host is retired). Suppliers read the mutable
        // test fields live; trackIndexAtY is an inline uniform-spacing function
        // (the production canvas passes its lane-aware equivalent).
        return new ClipTrimHandler(new ClipTrimHandler.Deps(
                () -> pixelsPerBeat,
                () -> scrollXBeats,
                _ -> trackHeight,
                () -> tracks,
                () -> undoManager,
                () -> snapEnabled,
                () -> gridResolution,
                () -> beatsPerBar,
                () -> refreshCount++,
                y -> {
                    int index = (int) Math.floor((y + scrollYPixels) / trackHeight);
                    return (index < 0 || index >= tracks.size()) ? -1 : index;
                },
                trackIndex -> trackIndex * trackHeight - scrollYPixels,
                clip -> ClipSourceFrames.sourceLengthBeats(clip, PLAYBACK_RATE_HZ, TEMPO_BPM)));
    }

    // ── Edge detection ───────────────────────────────────────────────────────

    @Test
    void shouldDetectLeftEdge() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        // Left edge at beat 4.0 = pixel 160 at 40px/beat
        // y=40 is in track 0
        ClipTrimHandler.EdgeHit hit = handler.hitTestEdge(160.0, 40.0);
        assertThat(hit).isNotNull();
        assertThat(hit.edge()).isEqualTo(ClipTrimHandler.TrimEdge.LEFT);
        assertThat(hit.clip()).isSameAs(clip);
    }

    @Test
    void shouldDetectRightEdge() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        // Right edge at beat 12.0 = pixel 480 at 40px/beat
        ClipTrimHandler.EdgeHit hit = handler.hitTestEdge(480.0, 40.0);
        assertThat(hit).isNotNull();
        assertThat(hit.edge()).isEqualTo(ClipTrimHandler.TrimEdge.RIGHT);
        assertThat(hit.clip()).isSameAs(clip);
    }

    @Test
    void shouldReturnNullWhenNotNearEdge() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        // Middle of clip at beat 8.0 = pixel 320
        assertThat(handler.hitTestEdge(320.0, 40.0)).isNull();
    }

    @Test
    void shouldReturnNullWhenOutsideAllTracks() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        track.addClip(new AudioClip("Vocal", 4.0, 8.0, null));
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        // y=200 is outside track bounds (1 track × 80px)
        assertThat(handler.hitTestEdge(160.0, 200.0)).isNull();
    }

    @Test
    void anEdgeXOverATakeLaneOfTheTrackIsNoEdge() {
        // PR #984 review F3: the track's slot runs on below its main lane
        // through three take lanes, so the track index alone resolves the
        // track there; only the main lane's band has clip edges.
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);
        double slotHeight = trackHeight + 3 * ArrangementCanvas.TAKE_LANE_HEIGHT;
        ClipTrimHandler handler = new ClipTrimHandler(new ClipTrimHandler.Deps(
                () -> pixelsPerBeat,
                () -> scrollXBeats,
                _ -> trackHeight,
                () -> tracks,
                () -> undoManager,
                () -> snapEnabled,
                () -> gridResolution,
                () -> beatsPerBar,
                () -> refreshCount++,
                y -> y >= 0 && y < slotHeight ? 0 : -1,
                trackIndex -> 0.0,
                _ -> 0.0));

        double overTakeLane = trackHeight + ArrangementCanvas.TAKE_LANE_HEIGHT / 2;
        assertThat(handler.hitTestEdge(160.0, overTakeLane)).as("left edge X over a take lane").isNull();
        assertThat(handler.hitTestEdge(480.0, overTakeLane)).as("right edge X over a take lane").isNull();
        assertThat(handler.hitTestEdge(160.0, trackHeight)).as("the main lane's bottom bound").isNull();
        ClipTrimHandler.EdgeHit onMainLane = handler.hitTestEdge(160.0, trackHeight - 1.0);
        assertThat(onMainLane).isNotNull();
        assertThat(onMainLane.clip()).isSameAs(clip);
    }

    // ── Left edge trim ───────────────────────────────────────────────────────

    @Test
    void shouldTrimLeftEdgeForward() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        clip.setSourceOffsetBeats(0.0);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 160.0);
        assertThat(handler.isTrimming()).isTrue();
        assertThat(handler.getActiveEdge()).isEqualTo(ClipTrimHandler.TrimEdge.LEFT);

        // Drag left edge to beat 6.0 (pixel 240)
        handler.completeTrim(240.0);

        assertThat(clip.getStartBeat()).isEqualTo(6.0);
        assertThat(clip.getDurationBeats()).isEqualTo(6.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(2.0);
        assertThat(handler.isTrimming()).isFalse();
    }

    @Test
    void shouldTrimRightEdgeInward() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);

        // Drag right edge to beat 10.0 (pixel 400)
        handler.completeTrim(400.0);

        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getDurationBeats()).isEqualTo(6.0);
        assertThat(clip.getEndBeat()).isEqualTo(10.0);
    }

    // ── Boundary clamping ────────────────────────────────────────────────────

    @Test
    void shouldClampLeftEdgeToPreventNegativeSourceOffset() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        clip.setSourceOffsetBeats(0.0); // No room to extend left
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 160.0);
        // Try to drag left edge to beat 2.0 (pixel 80) — should be clamped to 4.0
        handler.completeTrim(80.0);

        // Source offset can't go below 0, so start stays at 4.0
        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(0.0);
    }

    @Test
    void shouldClampLeftEdgeToPreventNegativeStart() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 2.0, 8.0, null);
        clip.setSourceOffsetBeats(4.0); // Room to extend left
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 80.0);
        // Try to drag far left to beat -5.0 (pixel -200) — should clamp to 0.0
        handler.completeTrim(-200.0);

        assertThat(clip.getStartBeat()).isEqualTo(0.0);
        assertThat(clip.getDurationBeats()).isEqualTo(10.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(2.0);
    }

    @Test
    void shouldClampRightEdgeToOriginalEnd() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);
        // Try to extend right edge beyond the original end (beat 12.0)
        handler.completeTrim(600.0); // beat 15.0

        // Should be clamped to the original end
        assertThat(clip.getEndBeat()).isEqualTo(12.0);
        assertThat(clip.getDurationBeats()).isEqualTo(8.0);
    }

    @Test
    void aRightEdgeTrimmedInStopsExactlyAtTheSourceEndWhenDraggedBackOut() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 7.0, null);
        clip.setSourceOffsetBeats(1.0);
        clip.setAudioData(new float[][] { new float[8 * FRAMES_PER_BEAT] });   // 8 beats: the source ends at beat 11
        track.addClip(clip);
        tracks.add(track);
        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 440.0);
        handler.completeTrim(320.0);                                          // beat 8
        assertThat(clip.getEndBeat()).isEqualTo(8.0);

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 320.0);
        handler.updateTrim(800.0, 0);                                         // beat 20
        assertThat(handler.getPreviewBeat()).as("the preview stops at the source end").isEqualTo(11.0);
        handler.completeTrim(800.0);

        assertThat(clip.getEndBeat()).isEqualTo(11.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(1.0);
        assertThat(undoManager.undoSize()).isEqualTo(2);
    }

    @Test
    void aPlainClickOnTheRightEdgeOfAClipLongerThanItsSourceCommitsNothing() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 10.0, null);
        clip.setSourceOffsetBeats(1.0);
        clip.setAudioData(new float[][] { new float[8 * FRAMES_PER_BEAT] });   // the source ends at beat 11
        track.addClip(clip);
        tracks.add(track);
        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 560.0);
        handler.completeTrim(560.0);                                         // beat 14: the clip's own end

        assertThat(clip.getEndBeat()).isEqualTo(14.0);
        assertThat(undoManager.canUndo()).isFalse();
    }

    @Test
    void aPlainClickOnAnOffGridRightEdgeWithSnapOnChangesNothing() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 2.0, 2.7, null);
        clip.setAudioData(new float[][] { new float[8 * FRAMES_PER_BEAT] });   // the source ends at beat 10
        track.addClip(clip);
        tracks.add(track);
        snapEnabled = true;
        gridResolution = GridResolution.QUARTER;
        ClipTrimHandler handler = createHandler();
        double edgeX = clip.getEndBeat() * pixelsPerBeat;                     // beat 4.7

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, edgeX);
        handler.updateTrim(edgeX, 0);
        assertThat(handler.getPreviewBeat()).as("the preview keeps the edge where it is").isEqualTo(clip.getEndBeat());
        handler.completeTrim(edgeX);

        assertThat(clip.getStartBeat()).isEqualTo(2.0);
        assertThat(clip.getDurationBeats()).isEqualTo(2.7);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(0.0);
        assertThat(undoManager.canUndo()).isFalse();
    }

    @Test
    void shouldEnforceMinimumClipDuration() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);
        // Try to drag right edge all the way to the start
        handler.completeTrim(160.0); // beat 4.0

        // Should maintain at least MIN_CLIP_DURATION_BEATS
        assertThat(clip.getDurationBeats()).isGreaterThanOrEqualTo(
                ClipTrimHandler.MIN_CLIP_DURATION_BEATS);
    }

    // ── Snap to grid ─────────────────────────────────────────────────────────

    @Test
    void shouldSnapTrimToGrid() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);
        snapEnabled = true;
        gridResolution = GridResolution.QUARTER;

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);
        // Drag right edge to beat 9.3 (pixel 372) — should snap to 9.0
        handler.completeTrim(372.0);

        assertThat(clip.getEndBeat()).isCloseTo(9.0, offset(0.01));
    }

    // ── Undo integration ─────────────────────────────────────────────────────

    @Test
    void shouldRegisterUndoableAction() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 160.0);
        handler.completeTrim(240.0); // beat 6.0

        assertThat(clip.getStartBeat()).isEqualTo(6.0);

        undoManager.undo();

        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getDurationBeats()).isEqualTo(8.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(0.0);
    }

    @Test
    void shouldNotRegisterActionWhenNoChange() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 160.0);
        // Release at the same position (beat 4.0 = pixel 160)
        handler.completeTrim(160.0);

        assertThat(undoManager.canUndo()).isFalse();
    }

    // ── Cancel ───────────────────────────────────────────────────────────────

    @Test
    void shouldCancelTrimAndRestoreOriginalState() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 160.0);
        handler.updateTrim(240.0, 0); // Preview at beat 6.0
        handler.cancelTrim();

        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getDurationBeats()).isEqualTo(8.0);
        assertThat(handler.isTrimming()).isFalse();
    }

    // ── Preview state ────────────────────────────────────────────────────────

    @Test
    void shouldUpdatePreviewDuringDrag() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);
        handler.updateTrim(400.0, 0); // beat 10.0

        assertThat(handler.getPreviewBeat()).isCloseTo(10.0, offset(0.01));
        assertThat(handler.getPreviewTrackIndex()).isEqualTo(0);
    }

    @Test
    void shouldClampPreviewBeatToEffectiveEdge() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);
        // Drag right edge to beat 15.0 (beyond original end 12.0)
        handler.updateTrim(600.0, 0);

        // Preview should be clamped to 12.0 (the clip's effective right edge)
        assertThat(handler.getPreviewBeat()).isCloseTo(12.0, offset(0.01));
    }

    @Test
    void shouldClearPreviewAfterCompletion() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, null);
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.RIGHT, 480.0);
        handler.completeTrim(400.0);

        assertThat(handler.getPreviewBeat()).isLessThan(0);
        assertThat(handler.getPreviewTrackIndex()).isEqualTo(-1);
    }

    // ── Edge threshold constant ──────────────────────────────────────────────

    @Test
    void edgeThresholdShouldBeSixPixels() {
        assertThat(ClipTrimHandler.EDGE_THRESHOLD_PIXELS).isEqualTo(6.0);
    }

    // ── Left edge extend backward (previously trimmed clip) ──────────────────

    @Test
    void shouldExtendLeftEdgeBackwardWhenSourceOffsetAllows() {
        Track track = new Track("Track 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("Vocal", 6.0, 6.0, null);
        clip.setSourceOffsetBeats(2.0); // Was trimmed 2 beats from original start
        track.addClip(clip);
        tracks.add(track);

        ClipTrimHandler handler = createHandler();

        handler.beginTrim(track, clip, ClipTrimHandler.TrimEdge.LEFT, 240.0);
        // Drag left to beat 4.0 (pixel 160) — extending the clip back
        handler.completeTrim(160.0);

        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getDurationBeats()).isEqualTo(8.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(0.0);
    }
}
