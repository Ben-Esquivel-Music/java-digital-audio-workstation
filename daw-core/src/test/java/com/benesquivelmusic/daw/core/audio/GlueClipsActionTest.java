package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope.BreakpointDb;
import com.benesquivelmusic.daw.sdk.audio.CurveShape;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class GlueClipsActionTest {

    private static final double RATE = 48_000.0;
    private static final double TEMPO = 120.0;
    /** Envelope frames per beat at {@link #RATE} and {@link #TEMPO}. */
    private static final long FRAMES_PER_BEAT = 24_000L;

    private UndoManager undoManager;
    private Track track;

    @BeforeEach
    void setUp() {
        undoManager = new UndoManager();
        track = new Track("Vocals", TrackType.AUDIO);
    }

    @Test
    void shouldGlueAdjacentClipsIntoOne() {
        AudioClip first = new AudioClip("Part A", 0.0, 4.0, "/audio/a.wav");
        AudioClip second = new AudioClip("Part B", 4.0, 4.0, "/audio/a.wav");
        second.setSourceOffsetBeats(4.0);
        track.addClip(first);
        track.addClip(second);

        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);
        undoManager.execute(action);

        assertThat(track.getClips()).hasSize(1);
        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.getStartBeat()).isEqualTo(0.0);
        assertThat(merged.getDurationBeats()).isEqualTo(8.0);
        assertThat(merged.getEndBeat()).isEqualTo(8.0);
        assertThat(merged.getName()).isEqualTo("Part A");
    }

    @Test
    void shouldPreserveFadesFromOriginalClips() {
        AudioClip first = new AudioClip("Part A", 0.0, 4.0, null);
        first.setFadeInBeats(1.0);
        first.setFadeInCurveType(FadeCurveType.S_CURVE);
        AudioClip second = new AudioClip("Part B", 4.0, 4.0, null);
        second.setFadeOutBeats(0.5);
        second.setFadeOutCurveType(FadeCurveType.EQUAL_POWER);
        track.addClip(first);
        track.addClip(second);

        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);
        undoManager.execute(action);

        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.getFadeInBeats()).isEqualTo(1.0);
        assertThat(merged.getFadeInCurveType()).isEqualTo(FadeCurveType.S_CURVE);
        assertThat(merged.getFadeOutBeats()).isEqualTo(0.5);
        assertThat(merged.getFadeOutCurveType()).isEqualTo(FadeCurveType.EQUAL_POWER);
    }

    @Test
    void shouldUndoGlueAndRestoreBothClips() {
        AudioClip first = new AudioClip("Part A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("Part B", 4.0, 4.0, null);
        track.addClip(first);
        track.addClip(second);

        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);
        undoManager.execute(action);
        assertThat(track.getClips()).hasSize(1);

        undoManager.undo();

        assertThat(track.getClips()).hasSize(2);
        assertThat(track.getClips()).contains(first, second);
    }

    @Test
    void shouldRedoGlueAfterUndo() {
        AudioClip first = new AudioClip("Part A", 2.0, 4.0, null);
        AudioClip second = new AudioClip("Part B", 6.0, 4.0, null);
        track.addClip(first);
        track.addClip(second);

        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);
        undoManager.execute(action);
        undoManager.undo();

        undoManager.redo();

        assertThat(track.getClips()).hasSize(1);
        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.getStartBeat()).isEqualTo(2.0);
        assertThat(merged.getDurationBeats()).isEqualTo(8.0);
    }

    @Test
    void aRedoneGainEditAfterARedoneGlueLandsOnTheMergedClipThatPlays() {
        float[][] buffer = new float[1][8 * (int) FRAMES_PER_BEAT];
        AudioClip first = new AudioClip("A", 0.0, 4.0, "/audio/a.wav");
        first.setAudioData(buffer);
        AudioClip second = new AudioClip("B", 4.0, 4.0, "/audio/a.wav");
        second.setSourceOffsetBeats(4.0);
        second.setAudioData(buffer);
        track.addClip(first);
        track.addClip(second);
        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));
        AudioClip merged = track.getClips().getFirst();
        ClipGainEnvelope dip = new ClipGainEnvelope(List.of(
                new BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new BreakpointDb(2 * FRAMES_PER_BEAT, -12.0, CurveShape.LINEAR)));
        undoManager.execute(new SetClipGainEnvelopeAction(merged, dip));

        undoManager.undo();
        undoManager.undo();
        undoManager.redo();
        undoManager.redo();

        assertThat(track.getClips()).singleElement().isSameAs(merged);
        assertThat(merged.getGainEnvelope()).isSameAs(dip);
    }

    @Test
    void aRedoneGlueTakesTheAudioThatLandedOnItsHalvesWhileItWasUndone() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        track.addClip(first);
        track.addClip(second);
        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));
        AudioClip merged = track.getClips().getFirst();
        undoManager.undo();
        float[][] loaded = new float[1][8 * (int) FRAMES_PER_BEAT];
        SourceRateMetadata rate = SourceRateMetadata.of(44_100, 1);
        for (AudioClip half : List.of(first, second)) {
            half.setAudioData(loaded);
            half.setSourceRateMetadata(rate);
        }

        undoManager.redo();

        assertThat(track.getClips()).singleElement().isSameAs(merged);
        assertThat(merged.getAudioData()).isSameAs(loaded);
        assertThat(merged.getSourceRateMetadata()).isSameAs(rate);
    }

    @Test
    void shouldHaveCorrectDescription() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);

        assertThat(action.description()).isEqualTo("Glue Clips");
    }

    @Test
    void shouldRejectReversedClipOrder() {
        AudioClip first = new AudioClip("A", 8.0, 4.0, null);
        AudioClip second = new AudioClip("B", 0.0, 4.0, null);

        assertThatThrownBy(() -> new GlueClipsAction(track, first, second, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectSameClipInstance() {
        AudioClip clip = new AudioClip("A", 0.0, 4.0, null);

        assertThatThrownBy(() -> new GlueClipsAction(track, clip, clip, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("distinct");
    }

    @Test
    void shouldRejectNonAdjacentClipsWithGap() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("B", 6.0, 4.0, null);

        assertThatThrownBy(() -> new GlueClipsAction(track, first, second, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("adjacent");
    }

    @Test
    void shouldRejectOverlappingClips() {
        AudioClip first = new AudioClip("A", 0.0, 6.0, null);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);

        assertThatThrownBy(() -> new GlueClipsAction(track, first, second, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("adjacent");
    }

    @Test
    void shouldRejectDifferingSourceFilePaths() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, "/audio/a.wav");
        AudioClip second = new AudioClip("B", 4.0, 4.0, "/audio/b.wav");

        assertThatThrownBy(() -> new GlueClipsAction(track, first, second, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("source file path");
    }

    @Test
    void shouldRejectDifferingAudioDataBuffers() {
        float[][] bufferA = {{0.1f, 0.2f}};
        float[][] bufferB = {{0.3f, 0.4f}};
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        first.setAudioData(bufferA);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        second.setAudioData(bufferB);

        assertThatThrownBy(() -> new GlueClipsAction(track, first, second, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("audio data");
    }

    @Test
    void shouldPreserveSourceOffsetAndGain() {
        float[][] buffer = new float[1][10 * (int) FRAMES_PER_BEAT];
        AudioClip first = new AudioClip("A", 0.0, 4.0, "/audio/a.wav");
        first.setAudioData(buffer);
        first.setSourceOffsetBeats(2.0);
        first.setGainDb(-3.0);
        AudioClip second = new AudioClip("B", 4.0, 4.0, "/audio/a.wav");
        second.setAudioData(buffer);
        second.setSourceOffsetBeats(6.0);
        track.addClip(first);
        track.addClip(second);

        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);
        undoManager.execute(action);

        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.getSourceOffsetBeats()).isEqualTo(2.0);
        assertThat(merged.getGainDb()).isEqualTo(-3.0);
        assertThat(merged.getSourceFilePath()).isEqualTo("/audio/a.wav");
    }

    @Test
    void shouldCarryTheSegmentListOfARotatedTakeOntoTheMergedClip() {
        // Story 323: splitting a rotated take gives both halves the take's
        // segment list; gluing them back must not drop it.
        List<String> segments = List.of("/takes/t1/segment-000.wav", "/takes/t1/segment-001.wav");
        AudioClip first = new AudioClip("Take", 0.0, 4.0, segments.getFirst());
        first.setSourceSegmentPaths(segments);
        AudioClip second = new AudioClip("Take", 4.0, 4.0, segments.getFirst());
        second.setSourceSegmentPaths(segments);
        second.setSourceOffsetBeats(4.0);
        track.addClip(first);
        track.addClip(second);

        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));

        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.getSourceSegmentPaths()).containsExactlyElementsOf(segments);
        assertThat(merged.getSourceFilePath()).isEqualTo(segments.getFirst());
    }

    @Test
    void shouldRejectClipsWhoseSegmentListsDifferEvenWhenTheHeadsAgree() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, "/takes/t1/segment-000.wav");
        first.setSourceSegmentPaths(
                List.of("/takes/t1/segment-000.wav", "/takes/t1/segment-001.wav"));
        AudioClip second = new AudioClip("B", 4.0, 4.0, "/takes/t1/segment-000.wav");
        second.setSourceSegmentPaths(List.of("/takes/t1/segment-000.wav"));

        assertThatThrownBy(() -> new GlueClipsAction(track, first, second, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("segment list");
    }

    @Test
    void shouldPreserveProcessingProperties() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        first.setReversed(true);
        first.setTimeStretchRatio(2.0);
        first.setPitchShiftSemitones(3.5);
        first.setStretchQuality(StretchQuality.HIGH);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        track.addClip(first);
        track.addClip(second);

        GlueClipsAction action = new GlueClipsAction(track, first, second, RATE, TEMPO);
        undoManager.execute(action);

        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.isReversed()).isTrue();
        assertThat(merged.getTimeStretchRatio()).isEqualTo(2.0);
        assertThat(merged.getPitchShiftSemitones()).isEqualTo(3.5);
        assertThat(merged.getStretchQuality()).isEqualTo(StretchQuality.HIGH);
    }

    @Test
    void glueOfTwoClipsOfTheSameCompIsThatCompsOutput() {
        CompOutputOwner owner = new CompOutputOwner() { };
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("A (split)", 4.0, 4.0, null);
        first.setCompOutputOwner(owner);
        second.setCompOutputOwner(owner);
        track.addClip(first);
        track.addClip(second);

        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));

        assertThat(track.getClips()).singleElement().matches(merged -> merged.isCompOutputOf(owner));
    }

    @Test
    void glueOfACompClipAndAUserClipIsAUserClip() {
        CompOutputOwner owner = new CompOutputOwner() { };
        AudioClip comp = new AudioClip("A", 0.0, 4.0, null);
        comp.setCompOutputOwner(owner);
        AudioClip user = new AudioClip("B", 4.0, 4.0, null);
        track.addClip(comp);
        track.addClip(user);

        undoManager.execute(new GlueClipsAction(track, comp, user, RATE, TEMPO));

        assertThat(track.getClips()).singleElement().matches(merged -> merged.compOutputOwner().isEmpty());
        undoManager.undo();
        assertThat(comp.isCompOutputOf(owner)).as("the undo puts the comp clip back as it was").isTrue();
        assertThat(user.compOutputOwner()).isEmpty();
    }

    @Test
    void glueOfClipsOfTwoDifferentCompsIsAUserClip() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        first.setCompOutputOwner(new CompOutputOwner() { });
        second.setCompOutputOwner(new CompOutputOwner() { });
        track.addClip(first);
        track.addClip(second);

        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));

        assertThat(track.getClips()).singleElement().matches(merged -> merged.compOutputOwner().isEmpty());
    }

    @Test
    void aGlueWhoseClipsLeftTheTrackDoesNothingOnRedo() {
        // A recompile between the glue's undo and its redo replaced the
        // clips: gluing them would add a merged clip over the fresh comp.
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        track.addClip(first);
        track.addClip(second);
        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));
        undoManager.undo();
        track.removeClip(first);
        track.removeClip(second);
        AudioClip replacement = new AudioClip("Comp", 0.0, 8.0, null);
        track.addClip(replacement);

        undoManager.redo();
        assertThat(track.getClips()).containsExactly(replacement);

        undoManager.undo();
        assertThat(track.getClips()).as("an undo of a glue that did nothing puts nothing back")
                .containsExactly(replacement);
    }

    @Test
    void anUndoOfAGlueWhoseMergedClipLeftTheTrackPutsNothingBack() {
        // Glue two comp halves, swipe, undo the swipe: the recompile replaced
        // the merged clip, so restoring the halves would double the comp.
        AudioClip first = new AudioClip("A", 0.0, 4.0, null);
        AudioClip second = new AudioClip("B", 4.0, 4.0, null);
        track.addClip(first);
        track.addClip(second);
        undoManager.execute(new GlueClipsAction(track, first, second, RATE, TEMPO));
        AudioClip merged = track.getClips().getFirst();
        track.removeClip(merged);
        AudioClip recompiled = new AudioClip("Comp", 0.0, 8.0, null);
        track.addClip(recompiled);

        undoManager.undo();

        assertThat(track.getClips()).containsExactly(recompiled);
    }

    @Test
    void glueOfTwoHalvesOfATakeKeepsItsNativeRateAndItsSharedEnvelope() {
        AudioClip take = new AudioClip("Take", 0.0, 8.0, "/takes/t1.wav");
        take.setAudioData(new float[2][192_000]);
        take.setSourceRateMetadata(new SourceRateMetadata(48_000, 2, 192_000));
        ClipGainEnvelope ride = new ClipGainEnvelope(List.of(
                new BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new BreakpointDb(6 * FRAMES_PER_BEAT, -6.0, CurveShape.LINEAR)));
        take.setGainEnvelope(ride);
        track.addClip(take);
        undoManager.execute(new SplitClipAction(track, take, 4.0));
        AudioClip secondHalf = track.getClips().getLast();

        undoManager.execute(new GlueClipsAction(track, take, secondHalf, 96_000.0, TEMPO));

        AudioClip merged = track.getClips().getFirst();
        assertThat(merged.getSourceRateMetadata()).isEqualTo(new SourceRateMetadata(48_000, 2, 192_000));
        assertThat(merged.getGainEnvelope()).isSameAs(ride);
    }

    @Test
    void glueOfASplitWithOneHalfDippedPlaysTheSameGainBeforeAndAfter() {
        AudioClip clip = new AudioClip("Vocal", 0.0, 8.0, "/audio/vocal.wav");
        clip.setAudioData(new float[1][8 * (int) FRAMES_PER_BEAT]);
        clip.setGainDb(-3.0);
        track.addClip(clip);
        undoManager.execute(new SplitClipAction(track, clip, 4.0));
        AudioClip secondHalf = track.getClips().getLast();
        secondHalf.setGainEnvelope(new ClipGainEnvelope(List.of(
                new BreakpointDb(5 * FRAMES_PER_BEAT, -3.0, CurveShape.LINEAR),
                new BreakpointDb(6 * FRAMES_PER_BEAT, -15.0, CurveShape.LINEAR),
                new BreakpointDb(7 * FRAMES_PER_BEAT, -3.0, CurveShape.LINEAR))));
        ClipGainEnvelope secondBefore = secondHalf.getGainEnvelope();

        undoManager.execute(new GlueClipsAction(track, clip, secondHalf, RATE, TEMPO));

        ClipGainEnvelope merged = track.getClips().getFirst().getGainEnvelope();
        assertThat(merged).as("the halves played different gains").isNotNull();
        long junction = 4 * FRAMES_PER_BEAT;
        for (long frame = 0; frame < junction; frame += 997) {
            assertThat(merged.dbAtFrame(frame)).as("frame %d of the first half", frame).isCloseTo(-3.0, within(1e-9));
        }
        assertThat(merged.dbAtFrame(junction - 1)).isCloseTo(-3.0, within(1e-9));
        for (long frame = junction; frame < 8 * FRAMES_PER_BEAT; frame += 997) {
            assertThat(merged.dbAtFrame(frame)).as("frame %d of the second half", frame)
                    .isCloseTo(secondBefore.dbAtFrame(frame), within(1e-9));
        }
    }

    @Test
    void glueRefusesASecondClipThatDoesNotContinueTheFirstsSource() {
        AudioClip first = new AudioClip("A", 0.0, 4.0, "/audio/a.wav");
        AudioClip slipped = new AudioClip("B", 4.0, 4.0, "/audio/a.wav");
        slipped.setSourceOffsetBeats(5.0);

        assertThat(GlueClipsAction.continuesSource(first, slipped)).isFalse();
        assertThatThrownBy(() -> new GlueClipsAction(track, first, slipped, RATE, TEMPO))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
