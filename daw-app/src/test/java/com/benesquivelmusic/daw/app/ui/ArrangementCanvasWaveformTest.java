package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.CurveShape;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

import static com.benesquivelmusic.daw.app.ui.OpenProjectFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the arrangement draws for an audio clip is what plays (342-R1, R4,
 * R6, R15): the waveform of the clip's own source window, nothing past the
 * end of the source, the plain body while its peaks are pending, its gain
 * envelope, and the SRC badge at its bottom-left. At 48 kHz and 120 BPM a
 * beat is 24 000 frames and 40 px; an 80 px lane puts the clip body at
 * rows 2-77, a ±0.9 waveform at rows 9-71.
 */
@ExtendWith(JavaFxToolkitExtension.class)
@Tag("slow")
class ArrangementCanvasWaveformTest {

    private static final int WIDTH = 480;
    private static final int HEIGHT = 160;
    private static final int FRAMES_PER_BEAT = 24_000;
    private static final int PEAK_ROW = 20;
    private static final int CENTRE_ROW = 40;
    private static final int QUIET_ROW = 74;

    @Test
    void eachHalfOfASplitDrawsItsOwnWindow() throws Exception {
        float[][] audio = new float[1][8 * FRAMES_PER_BEAT];
        fillLoud(audio, 4 * FRAMES_PER_BEAT, 8 * FRAMES_PER_BEAT);
        AudioClip first = clip("Loop", 0.0, 8.0, audio);
        AudioClip second = first.splitAt(4.0);

        int[] pixels = paint(track(first, second), 48_000.0);

        assertThat(peaksAt(pixels, 60, PEAK_ROW)).as("the first half reads the silent half").isFalse();
        assertThat(peaksAt(pixels, 100, PEAK_ROW)).isFalse();
        assertThat(peaksAt(pixels, 220, PEAK_ROW)).as("the second half reads the loud half").isTrue();
        assertThat(peaksAt(pixels, 260, PEAK_ROW)).isTrue();
    }

    @Test
    void aSlipOrALeftTrimMovesTheDrawnPeaksWithTheWindow() throws Exception {
        float[][] audio = new float[1][4 * FRAMES_PER_BEAT];
        fillLoud(audio, 2 * FRAMES_PER_BEAT, 3 * FRAMES_PER_BEAT);

        AudioClip untouched = clip("Hit", 0.0, 4.0, audio);
        int[] before = paint(track(untouched), 48_000.0);
        assertThat(peaksAt(before, 100, PEAK_ROW)).as("the hit at beat 2.5").isTrue();
        assertThat(peaksAt(before, 60, PEAK_ROW)).isFalse();

        AudioClip slipped = clip("Hit", 0.0, 4.0, audio);
        slipped.setSourceOffsetBeats(1.0);
        int[] afterSlip = paint(track(slipped), 48_000.0);
        assertThat(peaksAt(afterSlip, 60, PEAK_ROW)).as("slipped one beat earlier").isTrue();
        assertThat(peaksAt(afterSlip, 100, PEAK_ROW)).isFalse();

        AudioClip trimmed = clip("Hit", 0.0, 4.0, audio);
        trimmed.trimTo(1.0, 4.0);
        int[] afterTrim = paint(track(trimmed), 48_000.0);
        assertThat(peaksAt(afterTrim, 100, PEAK_ROW)).as("a left trim leaves the hit where it plays").isTrue();
        assertThat(peaksAt(afterTrim, 60, PEAK_ROW)).isFalse();
    }

    @Test
    void nothingIsDrawnPastTheEndOfTheSource() throws Exception {
        float[][] audio = new float[1][4 * FRAMES_PER_BEAT];
        fillLoud(audio, 0, 4 * FRAMES_PER_BEAT);

        int[] pixels = paint(track(clip("Short", 0.0, 6.0, audio)), 48_000.0);

        assertThat(peaksAt(pixels, 100, PEAK_ROW)).isTrue();
        assertThat(peaksAt(pixels, 200, CENTRE_ROW)).as("beat 5 lies past the source: not even a centre line")
                .isFalse();
    }

    @Test
    void aWindowEdgeShowsTheFrameInsideItAndNeverTheOneOutside() throws Exception {
        // The clip at beat 1 (x 40, 80 px wide) reads frames [25 000, 73 000): both edges off the 64-frame grid.
        int first = 25_000;
        int end = first + 2 * FRAMES_PER_BEAT;
        int lastColumn = 40 + 80 - 1;
        float[][] outside = new float[1][4 * FRAMES_PER_BEAT];
        outside[0][first - 1] = 0.9f;
        outside[0][end] = 0.9f;
        float[][] inside = new float[1][4 * FRAMES_PER_BEAT];
        inside[0][first] = 0.9f;
        inside[0][end - 1] = 0.9f;

        int[] trimmedOff = paint(track(windowed(outside, first)), 48_000.0);
        int[] keptIn = paint(track(windowed(inside, first)), 48_000.0);

        // Positive impulses draw above the centre row only, so row 60 is the body there.
        assertThat(peaksAt(trimmedOff, 40, PEAK_ROW, 60)).as("the hit one frame before the window").isFalse();
        assertThat(peaksAt(trimmedOff, lastColumn, PEAK_ROW, 60)).as("the hit at the window's end").isFalse();
        assertThat(peaksAt(keptIn, 40, PEAK_ROW, 60)).as("the hit at the window's first frame").isTrue();
        assertThat(peaksAt(keptIn, lastColumn, PEAK_ROW, 60)).as("the hit at the window's last frame").isTrue();
    }

    @Test
    void pendingPeaksDrawThePlainBodyWithNoWord() throws Exception {
        float[][] audio = new float[1][4 * FRAMES_PER_BEAT];
        fillLoud(audio, 0, 4 * FRAMES_PER_BEAT);
        List<Runnable> neverRun = new ArrayList<>();

        int[] pending = onFx(() -> pixels(canvas(track(clip("Verse", 0.0, 4.0, audio)), 48_000.0,
                new PeakCache(neverRun::add, Runnable::run))));
        int[] withoutAudio = paint(track(clip("Verse", 0.0, 4.0, null)), 48_000.0);

        assertThat(pending).as("the body of a clip that has no audio and reads from no file").isEqualTo(withoutAudio);
    }

    @Test
    void aTakeLaneClipDrawsItsOwnWindow() throws Exception {
        float[][] audio = new float[1][4 * FRAMES_PER_BEAT];
        fillLoud(audio, 2 * FRAMES_PER_BEAT, 3 * FRAMES_PER_BEAT);
        Track track = new Track("Vox", TrackType.AUDIO);
        TakeLane lane = new TakeLane("Take 1");
        lane.addClip(clip("Take 1", 0.0, 4.0, audio));
        track.getTakeComping().addTakeLane(lane);

        int[] pixels = paint(track, 48_000.0);

        // The take lane sits under the 80 px main lane: its clip body is rows 84-115.
        assertThat(peaksAt(pixels, 100, 92, 113)).as("the take's phrase at beat 2.5").isTrue();
        assertThat(peaksAt(pixels, 140, 92, 113)).as("its silence at beat 3.5").isFalse();
    }

    @Test
    void aTakeAtAnotherNativeRateShowsTheBadgeAtTheBottomLeftClearOfTheName() throws Exception {
        AudioClip plain = clip("Take", 0.0, 4.0, null);
        AudioClip converted = clip("Take", 0.0, 4.0, null);
        converted.setSourceRateMetadata(new SourceRateMetadata(44_100, 1, 4L * 22_050));

        int[] withoutBadge = paint(track(plain), 96_000.0);
        int[] withBadge = paint(track(converted), 96_000.0);

        boolean badgeDrawn = false;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                if (withBadge[y * WIDTH + x] != withoutBadge[y * WIDTH + x]) {
                    badgeDrawn = true;
                    assertThat(x).as("badge pixel (%d, %d) at the left, past the trim zone", x, y)
                            .isBetween(6, 120);
                    assertThat(y).as("badge pixel (%d, %d) at the bottom, below the name", x, y)
                            .isBetween(16, 77);
                }
            }
        }
        assertThat(badgeDrawn).as("a 44.1 kHz take played at 96 kHz shows its conversion").isTrue();
        assertThat(paint(track(converted), 44_100.0)).as("played at its own rate: no badge")
                .isEqualTo(paint(track(plain), 44_100.0));
    }

    @Test
    void aClipGainEnvelopeIsDrawn() throws Exception {
        AudioClip flat = clip("Ride", 0.0, 4.0, null);
        AudioClip ridden = clip("Ride", 0.0, 4.0, null);
        ridden.setGainEnvelope(new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, -12.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(2L * FRAMES_PER_BEAT, 6.0, CurveShape.LINEAR))));

        assertThat(Arrays.equals(paint(track(ridden), 48_000.0), paint(track(flat), 48_000.0)))
                .as("the envelope line is drawn").isFalse();
    }

    @Test
    void aGainPointTrimmedOutOfTheClipGetsNoHandleWhileOneInsideDoes() throws Exception {
        // The clip at beat 1 (x 40 to 120) reads frames [24 000, 72 000]; 600 frames are a pixel.
        long justOutside = FRAMES_PER_BEAT - 2 * 600;   // x 38: half its handle would lie on the clip
        long farOutside = 0L;                           // x 0: no handle reaches the clip
        long inside = 2L * FRAMES_PER_BEAT;             // x 80
        int[] nearPointOutside = paint(track(trimmedRide(justOutside, inside)), 48_000.0);
        int[] farPointOutside = paint(track(trimmedRide(farOutside, inside)), 48_000.0);

        // Every point sits at 0 dB, so both draw the same line through the clip.
        assertThat(nearPointOutside).as("the point outside the window draws no handle").isEqualTo(farPointOutside);
        double clipTop = ClipOverlayRenderer.CLIP_INSET;
        int handleRow = (int) ClipGainEnvelopeRenderer.dbToY(0.0, clipTop, 80.0 - 2 * clipTop);
        int handleFill = toArgb(ClipGainEnvelopeRenderer.BREAKPOINT_FILL);
        assertThat(nearPointOutside[handleRow * WIDTH + 80]).as("the handle of the point inside the window")
                .isEqualTo(handleFill);
    }

    /** A two-beat clip at beat 1 that reads from beat 1 of its source, with two 0 dB points. */
    private static AudioClip trimmedRide(long firstPointFrame, long secondPointFrame) {
        AudioClip clip = clip("Ride", 1.0, 2.0, null);
        clip.setSourceOffsetBeats(1.0);
        clip.setGainEnvelope(new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(firstPointFrame, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(secondPointFrame, 0.0, CurveShape.LINEAR))));
        return clip;
    }

    private static int toArgb(Color color) {
        return (int) Math.round(color.getOpacity() * 255) << 24
                | (int) Math.round(color.getRed() * 255) << 16
                | (int) Math.round(color.getGreen() * 255) << 8
                | (int) Math.round(color.getBlue() * 255);
    }

    private static int[] paint(Track track, double playbackRateHz) throws Exception {
        return onFx(() -> {
            List<Runnable> drains = new ArrayList<>();
            Executor synchronous = Runnable::run;
            ArrangementCanvas canvas = canvas(track, playbackRateHz, new PeakCache(synchronous, drains::add));
            // The drains the dispatcher runs on the next pulses: each repaints the canvas, and the repaint
            // after the pyramid lands asks for the window edges' details.
            while (!drains.isEmpty()) {
                List<Runnable> pending = List.copyOf(drains);
                drains.clear();
                pending.forEach(Runnable::run);
            }
            return pixels(canvas);
        });
    }

    /** A canvas of its own showing {@code track} at 40 px per beat and 120 BPM. FX thread. */
    private static ArrangementCanvas canvas(Track track, double playbackRateHz, PeakCache peaks) {
        ArrangementCanvas canvas = new ArrangementCanvas(new ArrangementNavigator(), peaks);
        new Scene(canvas, WIDTH, HEIGHT);
        canvas.setTrackHeight(80.0);
        canvas.setPixelsPerBeat(40.0);
        canvas.setTimebase(() -> playbackRateHz, () -> 120.0);
        canvas.setTracks(List.of(track));
        canvas.applyCss();
        canvas.layout();
        return canvas;
    }

    private static int[] pixels(ArrangementCanvas canvas) {
        WritableImage image = canvas.snapshot(new SnapshotParameters(), null);
        assertThat((int) image.getWidth()).as("fixture: one snapshot pixel per canvas pixel").isEqualTo(WIDTH);
        int[] argb = new int[WIDTH * HEIGHT];
        image.getPixelReader().getPixels(0, 0, WIDTH, HEIGHT, PixelFormat.getIntArgbInstance(), argb, 0, WIDTH);
        return argb;
    }

    /** Whether a waveform covers {@code (x, row)}: it differs from the body at {@link #QUIET_ROW}, which no peak reaches. */
    private static boolean peaksAt(int[] pixels, int x, int row) {
        return peaksAt(pixels, x, row, QUIET_ROW);
    }

    private static boolean peaksAt(int[] pixels, int x, int row, int quietRow) {
        return pixels[row * WIDTH + x] != pixels[quietRow * WIDTH + x];
    }

    private static Track track(AudioClip... clips) {
        Track track = new Track("Drums", TrackType.AUDIO);
        for (AudioClip clip : clips) {
            track.addClip(clip);
        }
        return track;
    }

    private static AudioClip clip(String name, double startBeat, double durationBeats, float[][] audio) {
        AudioClip clip = new AudioClip(name, startBeat, durationBeats, null);
        if (audio != null) {
            clip.setAudioData(audio);
        }
        return clip;
    }

    /** A two-beat clip at beat 1 whose window starts at source frame {@code firstFrame}. */
    private static AudioClip windowed(float[][] audio, int firstFrame) {
        AudioClip clip = clip("Hit", 1.0, 2.0, audio);
        clip.setSourceOffsetBeats(firstFrame / (double) FRAMES_PER_BEAT);
        return clip;
    }

    /** ±0.9 over {@code [from, to)}. */
    private static void fillLoud(float[][] audio, int from, int to) {
        for (int frame = from; frame < to; frame++) {
            audio[0][frame] = frame % 2 == 0 ? 0.9f : -0.9f;
        }
    }
}
