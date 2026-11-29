package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.midi.MidiClip;
import com.benesquivelmusic.daw.core.midi.MidiNoteData;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackColor;
import com.benesquivelmusic.daw.core.track.TrackType;

import javafx.application.Platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(JavaFxToolkitExtension.class)
class ArrangementCanvasTest {

    // ── Construction ────────────────────────────────────────────────────────

    @Test
    void shouldCreateCanvasWithToolkit() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ref.set(new ArrangementCanvas());
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get()).isNotNull();
    }

    // ── Take lanes (story 328, book §5.6) ──────────────────────────────────

    @Test
    void takeLanesGrowTheTrackSlotThroughTheOneHeightComputationAndResolveByY() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setTrackHeight(80.0);
                Track comped = new Track("Vox", TrackType.AUDIO);
                for (int i = 1; i <= 3; i++) {
                    TakeLane lane = new TakeLane("Take " + i);
                    lane.addClip(new AudioClip("Take " + i, 0.0, 4.0, null));
                    comped.getTakeComping().addTakeLane(lane);
                }
                Track plain = new Track("Gtr", TrackType.AUDIO);
                canvas.setTracks(List.of(comped, plain));
                double laneHeight = ArrangementCanvas.TAKE_LANE_HEIGHT;
                double lanes = 3 * laneHeight;

                assertThat(laneHeight % 4.0).as("4 px grid").isZero();
                assertThat(canvas.takeLanesHeight(comped)).isEqualTo(lanes);
                assertThat(canvas.takeLanesHeight(plain)).isZero();
                assertThat(canvas.computeLaneY(1)).as("the next track starts below the lanes").isEqualTo(80.0 + lanes);
                assertThat(canvas.trackIndexAtY(80.0 + 10.0)).as("a take lane still belongs to its track").isZero();
                assertThat(canvas.trackIndexAtY(80.0 + lanes + 1.0)).isEqualTo(1);

                assertThat(canvas.takeLaneIndexAtY(0, 40.0)).as("the main lane above").isEqualTo(-1);
                assertThat(canvas.takeLaneIndexAtY(0, 80.0 + 1.0)).isZero();
                assertThat(canvas.takeLaneIndexAtY(0, 80.0 + laneHeight + 1.0)).isEqualTo(1);
                assertThat(canvas.takeLaneIndexAtY(0, 80.0 + 2 * laneHeight + 1.0)).isEqualTo(2);
                assertThat(canvas.takeLaneIndexAtY(0, 80.0 + lanes + 1.0)).as("below the last lane").isEqualTo(-1);
                assertThat(canvas.takeLaneIndexAtY(1, 80.0 + lanes + 10.0)).as("no comping on this track").isEqualTo(-1);
                assertThat(canvas.takeLaneIndexAtY(-1, 10.0)).isEqualTo(-1);

                canvas.setScrollYPixels(50.0);
                assertThat(canvas.takeLaneIndexAtY(0, 80.0 + laneHeight + 1.0 - 50.0)).as("scroll-aware").isEqualTo(1);
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        if (failure.get() != null) {
            throw new AssertionError("failed on the FX thread", failure.get());
        }
    }

    @Test
    void takeLanesStayDrawnWhenTheirMainLaneScrollsAboveTheViewport() throws Exception {
        // PR #984 review F2. An 80 px main lane scrolled 100 px up sits at
        // Y -100..-20: its three take lanes sit at -20..20, 20..60 and 60..100.
        // Lane 1 (odd index) is filled with LANE_COLOR_EVEN; nothing else paints
        // its middle away from its name label and its clip.
        int argb = renderedPixel(true, false, 100.0, 300, 40);
        assertThat(argb).as("a pixel in the middle of take lane 1")
                .isEqualTo(argbOf(TrackLaneRenderer.LANE_COLOR_EVEN));
    }

    @Test
    void aMainLanePartlyScrolledAboveTheViewportStillDrawsItsClips() throws Exception {
        // The main-lane clips are culled with the main lane's own extent:
        // scrolled 40 px up, the lane is at Y -40..40 and its clip over
        // beats 0-10 still covers Y 20, with or without take lanes under it.
        int background = argbOf(TrackLaneRenderer.LANE_COLOR_EVEN);
        assertThat(renderedPixel(true, true, 40.0, 100, 20)).as("comped").isNotEqualTo(background);
        assertThat(renderedPixel(false, true, 40.0, 100, 20)).as("no take lanes").isNotEqualTo(background);
        assertThat(renderedPixel(false, false, 40.0, 100, 20)).as("no clip: the lane fill")
                .isEqualTo(background);
    }

    /**
     * Snapshots a 400×200 canvas in a {@link javafx.scene.Scene} with enough
     * 80 px tracks to scroll {@code scrollY} px. At 20 px/beat the method
     * returns the ARGB of pixel ({@code x}, {@code y}). With {@code comped}
     * the track has three take lanes, each a clip over beats 0-2; with
     * {@code mainLaneClip} its main lane holds a clip over beats 0-10.
     */
    private static int renderedPixel(boolean comped, boolean mainLaneClip, double scrollY, int x, int y)
            throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        int[] argb = new int[1];
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                new javafx.scene.Scene(canvas, 400, 200);
                canvas.setTrackHeight(80.0);
                canvas.setPixelsPerBeat(20.0);
                Track track = new Track("Vox", TrackType.AUDIO);
                if (comped) {
                    for (int i = 1; i <= 3; i++) {
                        TakeLane lane = new TakeLane("Take " + i);
                        lane.addClip(new AudioClip("Take " + i, 0.0, 2.0, null));
                        track.getTakeComping().addTakeLane(lane);
                    }
                }
                if (mainLaneClip) {
                    track.addClip(new AudioClip("Comp", 0.0, 10.0, null));
                }
                canvas.setTracks(List.of(track, new Track("Backing", TrackType.AUDIO),
                        new Track("Room", TrackType.AUDIO), new Track("Return", TrackType.AUDIO)));
                canvas.applyCss();
                canvas.layout();
                canvas.setScrollYPixels(scrollY);
                javafx.scene.image.WritableImage image =
                        canvas.snapshot(new javafx.scene.SnapshotParameters(), null);
                argb[0] = image.getPixelReader().getArgb(x, y);
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        if (failure.get() != null) {
            throw new AssertionError("failed on the FX thread", failure.get());
        }
        return argb[0];
    }

    private static int argbOf(javafx.scene.paint.Color color) {
        return ((int) Math.round(color.getOpacity() * 255) << 24)
                | ((int) Math.round(color.getRed() * 255) << 16)
                | ((int) Math.round(color.getGreen() * 255) << 8)
                | (int) Math.round(color.getBlue() * 255);
    }

    // ── Property setters ────────────────────────────────────────────────────

    @Test
    void shouldAcceptTracksAndRedraw() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();

                Track audio = new Track("Audio 1", TrackType.AUDIO);
                audio.setColor(TrackColor.BLUE);
                AudioClip clip = new AudioClip("Vocal", 0.0, 4.0, null);
                audio.addClip(clip);

                Track midi = new Track("MIDI 1", TrackType.MIDI);
                midi.setColor(TrackColor.GREEN);
                midi.getMidiClip().addNote(MidiNoteData.of(60, 0, 2, 100));
                midi.getMidiClip().addNote(MidiNoteData.of(64, 2, 2, 90));

                canvas.setTracks(List.of(audio, midi));
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldSetPixelsPerBeat() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setPixelsPerBeat(80.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getPixelsPerBeat()).isEqualTo(80.0);
    }

    @Test
    void shouldIgnoreNonPositivePixelsPerBeat() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        AtomicReference<Double> beforeRef = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                beforeRef.set(canvas.getPixelsPerBeat());
                canvas.setPixelsPerBeat(0.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getPixelsPerBeat()).isEqualTo(beforeRef.get());
    }

    @Test
    void shouldSetScrollOffsets() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                Track track = new Track("Lead", TrackType.AUDIO);
                track.addClip(new AudioClip("Tail", 16, 4, null));
                canvas.setTracks(List.of(track));
                canvas.setScrollXBeats(10.5);
                canvas.setScrollYPixels(42.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getScrollXBeats()).isEqualTo(10.5);
        assertThat(ref.get().getScrollYPixels()).isEqualTo(42.0);
    }

    @Test
    void shouldClampNegativeScrollToZero() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setScrollXBeats(-5.0);
                canvas.setScrollYPixels(-10.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getScrollXBeats()).isEqualTo(0.0);
        assertThat(ref.get().getScrollYPixels()).isEqualTo(0.0);
    }

    @Test
    void shouldSetTrackHeight() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setTrackHeight(120.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getTrackHeight()).isEqualTo(120.0);
    }

    @Test
    void shouldClampTrackHeightToMinimum() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setTrackHeight(5.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getTrackHeight()).isEqualTo(TrackHeightZoom.MIN_TRACK_HEIGHT);
    }

    @Test
    void shouldHandleNullTrackList() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setTracks(null);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldHandleEmptyTrackList() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setTracks(List.of());
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldRenderAudioClipWithWaveformData() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();

                Track track = new Track("Audio 1", TrackType.AUDIO);
                AudioClip clip = new AudioClip("Test Clip", 2.0, 8.0, null);
                float[][] audioData = new float[1][1024];
                for (int i = 0; i < 1024; i++) {
                    audioData[0][i] = (float) Math.sin(2 * Math.PI * i / 1024);
                }
                clip.setAudioData(audioData);
                clip.setFadeInBeats(1.0);
                clip.setFadeOutBeats(0.5);
                track.addClip(clip);

                canvas.setTracks(List.of(track));
                canvas.setPixelsPerBeat(40.0);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldRenderMidiClipWithNotes() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();

                Track track = new Track("MIDI 1", TrackType.MIDI);
                track.setColor(TrackColor.PURPLE);
                MidiClip midiClip = track.getMidiClip();
                midiClip.addNote(MidiNoteData.of(60, 0, 4, 100));
                midiClip.addNote(MidiNoteData.of(64, 4, 4, 90));
                midiClip.addNote(MidiNoteData.of(67, 8, 4, 80));

                canvas.setTracks(List.of(track));
                canvas.setPixelsPerBeat(40.0);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldSetPlayheadBeat() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setPlayheadBeat(16.0);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldHandleMultipleTracksWithMixedTypes() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();

                Track audio1 = new Track("Audio 1", TrackType.AUDIO);
                audio1.setColor(TrackColor.RED);
                audio1.addClip(new AudioClip("Vocals", 0.0, 16.0, null));
                audio1.addClip(new AudioClip("Chorus", 20.0, 8.0, null));

                Track midi1 = new Track("MIDI 1", TrackType.MIDI);
                midi1.setColor(TrackColor.BLUE);
                midi1.getMidiClip().addNote(MidiNoteData.of(48, 0, 8, 100));

                Track audio2 = new Track("Audio 2", TrackType.AUDIO);
                audio2.setColor(TrackColor.GREEN);
                audio2.addClip(new AudioClip("Bass", 4.0, 12.0, null));

                canvas.setTracks(List.of(audio1, midi1, audio2));
                canvas.setPixelsPerBeat(60.0);
                canvas.setTrackHeight(100.0);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    // ── Playhead getter ─────────────────────────────────────────────────────

    @Test
    void shouldReturnPlayheadBeat() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setPlayheadBeat(8.5);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().getPlayheadBeat()).isEqualTo(8.5);
    }

    // ── Auto-scroll toggle ──────────────────────────────────────────────────

    @Test
    void shouldToggleAutoScroll() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setAutoScroll(false);
                canvas.setPlayheadBeat(100.0);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    // ── Loop region overlay ─────────────────────────────────────────────────

    @Test
    void shouldSetLoopRegion() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setLoopRegion(true, 4.0, 12.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isLoopEnabled()).isTrue();
        assertThat(ref.get().getLoopStartBeat()).isEqualTo(4.0);
        assertThat(ref.get().getLoopEndBeat()).isEqualTo(12.0);
    }

    @Test
    void shouldDefaultLoopRegionDisabled() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ref.set(new ArrangementCanvas());
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isLoopEnabled()).isFalse();
    }

    @Test
    void shouldRenderLoopRegionWithTracks() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                Track audio = new Track("Audio 1", TrackType.AUDIO);
                audio.addClip(new AudioClip("Clip", 0.0, 16.0, null));
                canvas.setTracks(List.of(audio));
                canvas.setLoopRegion(true, 4.0, 12.0);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldDisableLoopRegion() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setLoopRegion(true, 4.0, 12.0);
                canvas.setLoopRegion(false, 4.0, 12.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isLoopEnabled()).isFalse();
    }

    @Test
    void loopHighlightColorShouldBeDefined() {
        assertThat(ArrangementCanvas.LOOP_HIGHLIGHT_COLOR).isNotNull();
    }

    // ── Time selection overlay ──────────────────────────────────────────────

    @Test
    void shouldSetSelectionRange() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setSelectionRange(true, 2.0, 8.0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isSelectionActive()).isTrue();
        assertThat(ref.get().getSelectionStartBeat()).isEqualTo(2.0);
        assertThat(ref.get().getSelectionEndBeat()).isEqualTo(8.0);
    }

    @Test
    void shouldDefaultSelectionInactive() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ref.set(new ArrangementCanvas());
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isSelectionActive()).isFalse();
    }

    @Test
    void shouldClearSelectionRange() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setSelectionRange(true, 2.0, 8.0);
                canvas.setSelectionRange(false, 0, 0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isSelectionActive()).isFalse();
    }

    @Test
    void shouldRenderSelectionWithTracks() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                Track audio = new Track("Audio 1", TrackType.AUDIO);
                audio.addClip(new AudioClip("Clip", 0.0, 16.0, null));
                canvas.setTracks(List.of(audio));
                canvas.setSelectionRange(true, 4.0, 12.0);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void selectionHighlightColorShouldBeDefined() {
        assertThat(ArrangementCanvas.SELECTION_HIGHLIGHT_COLOR).isNotNull();
    }

    @Test
    void selectionBorderColorShouldBeDefined() {
        assertThat(ArrangementCanvas.SELECTION_BORDER_COLOR).isNotNull();
    }

    @Test
    void selectionHandleColorShouldBeDefined() {
        assertThat(ArrangementCanvas.SELECTION_HANDLE_COLOR).isNotNull();
    }

    // ── Rubber-band selection overlay ────────────────────────────────────────

    @Test
    void rubberBandFillColorShouldBeDefined() {
        assertThat(ArrangementCanvas.RUBBER_BAND_FILL_COLOR).isNotNull();
    }

    @Test
    void rubberBandBorderColorShouldBeDefined() {
        assertThat(ArrangementCanvas.RUBBER_BAND_BORDER_COLOR).isNotNull();
    }

    @Test
    void clipSelectedBorderColorShouldBeDefined() {
        assertThat(ArrangementCanvas.CLIP_SELECTED_BORDER_COLOR).isNotNull();
    }

    @Test
    void clipSelectedOverlayColorShouldBeDefined() {
        assertThat(ArrangementCanvas.CLIP_SELECTED_OVERLAY_COLOR).isNotNull();
    }

    @Test
    void shouldSetAndClearRubberBand() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setRubberBand(true, 10, 20, 100, 80);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isRubberBandActive()).isTrue();
    }

    @Test
    void shouldClearRubberBand() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                canvas.setRubberBand(true, 10, 20, 100, 80);
                canvas.setRubberBand(false, 0, 0, 0, 0);
                ref.set(canvas);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isRubberBandActive()).isFalse();
    }

    @Test
    void shouldDefaultRubberBandInactive() throws Exception {

        AtomicReference<ArrangementCanvas> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ref.set(new ArrangementCanvas());
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(ref.get().isRubberBandActive()).isFalse();
    }

    @Test
    void shouldRenderRubberBandWithTracks() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                Track audio = new Track("Audio 1", TrackType.AUDIO);
                audio.addClip(new AudioClip("Clip", 0.0, 16.0, null));
                canvas.setTracks(List.of(audio));
                canvas.setRubberBand(true, 10, 5, 200, 70);
                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldRenderSelectedClipHighlight() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                Track audio = new Track("Audio 1", TrackType.AUDIO);
                AudioClip clip = new AudioClip("Clip", 0.0, 16.0, null);
                audio.addClip(clip);
                canvas.setTracks(List.of(audio));

                SelectionModel sm = new SelectionModel();
                sm.selectClip(audio, clip);
                canvas.setSelectionModel(sm);

                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldRenderSelectedMidiClipHighlight() throws Exception {

        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ArrangementCanvas canvas = new ArrangementCanvas();
                Track midi = new Track("MIDI 1", TrackType.MIDI);
                midi.getMidiClip().addNote(MidiNoteData.of(60, 0, 8, 100));
                canvas.setTracks(List.of(midi));

                SelectionModel sm = new SelectionModel();
                sm.selectMidiClip(midi, midi.getMidiClip());
                canvas.setSelectionModel(sm);

                canvas.refresh();
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
    }
}
