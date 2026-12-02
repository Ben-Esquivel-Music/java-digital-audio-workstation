package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AudioClipTest {

    @Test
    void shouldCreateClip() {
        AudioClip clip = new AudioClip("Vocal Take 1", 0.0, 16.0, "/audio/take1.wav");

        assertThat(clip.getId()).isNotNull();
        assertThat(clip.getName()).isEqualTo("Vocal Take 1");
        assertThat(clip.getStartBeat()).isEqualTo(0.0);
        assertThat(clip.getDurationBeats()).isEqualTo(16.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(0.0);
        assertThat(clip.getSourceFilePath()).isEqualTo("/audio/take1.wav");
        assertThat(clip.getGainDb()).isEqualTo(0.0);
    }

    @Test
    void shouldComputeEndBeat() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThat(clip.getEndBeat()).isEqualTo(12.0);
    }

    @Test
    void shouldUpdatePosition() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        clip.setStartBeat(8.0);
        assertThat(clip.getStartBeat()).isEqualTo(8.0);
        assertThat(clip.getEndBeat()).isEqualTo(12.0);
    }

    @Test
    void shouldUpdateDuration() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        clip.setDurationBeats(16.0);
        assertThat(clip.getDurationBeats()).isEqualTo(16.0);
    }

    @Test
    void shouldUpdateName() {
        AudioClip clip = new AudioClip("Original", 0.0, 4.0, null);

        clip.setName("Renamed");
        assertThat(clip.getName()).isEqualTo("Renamed");
    }

    @Test
    void shouldUpdateSourceOffset() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        clip.setSourceOffsetBeats(2.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(2.0);
    }

    @Test
    void shouldUpdateGain() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        clip.setGainDb(-6.0);
        assertThat(clip.getGainDb()).isEqualTo(-6.0);
    }

    @Test
    void shouldRejectNegativeStartBeat() {
        assertThatThrownBy(() -> new AudioClip("Test", -1.0, 4.0, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectNonPositiveDuration() {
        assertThatThrownBy(() -> new AudioClip("Test", 0.0, 0.0, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectNullName() {
        assertThatThrownBy(() -> new AudioClip(null, 0.0, 4.0, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldRejectSetNegativeStartBeat() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThatThrownBy(() -> clip.setStartBeat(-1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectSetNonPositiveDuration() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThatThrownBy(() -> clip.setDurationBeats(0.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldAllowNullSourceFilePath() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThat(clip.getSourceFilePath()).isNull();
    }

    @Test
    void shouldHaveUniqueIds() {
        AudioClip clip1 = new AudioClip("A", 0.0, 1.0, null);
        AudioClip clip2 = new AudioClip("B", 0.0, 1.0, null);

        assertThat(clip1.getId()).isNotEqualTo(clip2.getId());
    }

    // ── Reversed flag tests ─────────────────────────────────────────────────

    @Test
    void shouldDefaultToNotReversed() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThat(clip.isReversed()).isFalse();
    }

    @Test
    void shouldToggleReversed() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        clip.setReversed(true);
        assertThat(clip.isReversed()).isTrue();

        clip.setReversed(false);
        assertThat(clip.isReversed()).isFalse();
    }

    // ── Fade tests ──────────────────────────────────────────────────────────

    @Test
    void shouldDefaultToZeroFades() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThat(clip.getFadeInBeats()).isEqualTo(0.0);
        assertThat(clip.getFadeOutBeats()).isEqualTo(0.0);
    }

    @Test
    void shouldSetFadeIn() {
        AudioClip clip = new AudioClip("Test", 0.0, 8.0, null);

        clip.setFadeInBeats(2.0);
        assertThat(clip.getFadeInBeats()).isEqualTo(2.0);
    }

    @Test
    void shouldSetFadeOut() {
        AudioClip clip = new AudioClip("Test", 0.0, 8.0, null);

        clip.setFadeOutBeats(3.0);
        assertThat(clip.getFadeOutBeats()).isEqualTo(3.0);
    }

    @Test
    void shouldRejectNegativeFadeIn() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThatThrownBy(() -> clip.setFadeInBeats(-1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectNegativeFadeOut() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThatThrownBy(() -> clip.setFadeOutBeats(-1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ── Duplicate tests ─────────────────────────────────────────────────────

    @Test
    void shouldDuplicateClip() {
        AudioClip original = new AudioClip("Lead", 4.0, 8.0, "/audio/lead.wav");
        original.setSourceOffsetBeats(1.0);
        original.setGainDb(-3.0);
        original.setReversed(true);
        original.setFadeInBeats(0.5);
        original.setFadeOutBeats(1.5);

        AudioClip copy = original.duplicate();

        assertThat(copy.getId()).isNotEqualTo(original.getId());
        assertThat(copy.getName()).isEqualTo("Lead");
        assertThat(copy.getStartBeat()).isEqualTo(4.0);
        assertThat(copy.getDurationBeats()).isEqualTo(8.0);
        assertThat(copy.getSourceFilePath()).isEqualTo("/audio/lead.wav");
        assertThat(copy.getSourceOffsetBeats()).isEqualTo(1.0);
        assertThat(copy.getGainDb()).isEqualTo(-3.0);
        assertThat(copy.isReversed()).isTrue();
        assertThat(copy.getFadeInBeats()).isEqualTo(0.5);
        assertThat(copy.getFadeOutBeats()).isEqualTo(1.5);
    }

    // ── Split tests ─────────────────────────────────────────────────────────

    @Test
    void shouldSplitClipAtPlayhead() {
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, "/audio/vocal.wav");
        clip.setGainDb(-2.0);

        AudioClip second = clip.splitAt(8.0);

        // First half: beats 4..8
        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getDurationBeats()).isEqualTo(4.0);
        assertThat(clip.getEndBeat()).isEqualTo(8.0);

        // Second half: beats 8..12
        assertThat(second.getStartBeat()).isEqualTo(8.0);
        assertThat(second.getDurationBeats()).isEqualTo(4.0);
        assertThat(second.getEndBeat()).isEqualTo(12.0);
        assertThat(second.getName()).isEqualTo("Vocal (split)");
        assertThat(second.getSourceFilePath()).isEqualTo("/audio/vocal.wav");
        assertThat(second.getSourceOffsetBeats()).isEqualTo(4.0);
        assertThat(second.getGainDb()).isEqualTo(-2.0);
    }

    @Test
    void shouldPreserveFadesOnSplit() {
        AudioClip clip = new AudioClip("Vocal", 0.0, 16.0, null);
        clip.setFadeInBeats(2.0);
        clip.setFadeOutBeats(3.0);

        AudioClip second = clip.splitAt(8.0);

        // First half keeps fade-in, loses fade-out
        assertThat(clip.getFadeInBeats()).isEqualTo(2.0);
        assertThat(clip.getFadeOutBeats()).isEqualTo(0.0);

        // Second half loses fade-in, keeps fade-out
        assertThat(second.getFadeInBeats()).isEqualTo(0.0);
        assertThat(second.getFadeOutBeats()).isEqualTo(3.0);
    }

    @Test
    void shouldRejectSplitAtStart() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.splitAt(4.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectSplitAtEnd() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.splitAt(12.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectSplitOutsideBounds() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.splitAt(20.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ── Trim tests ──────────────────────────────────────────────────────────

    @Test
    void shouldTrimClipToSmallerRange() {
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, "/audio/vocal.wav");
        clip.setSourceOffsetBeats(1.0);

        clip.trimTo(6.0, 10.0);

        assertThat(clip.getStartBeat()).isEqualTo(6.0);
        assertThat(clip.getDurationBeats()).isEqualTo(4.0);
        assertThat(clip.getEndBeat()).isEqualTo(10.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(3.0);
    }

    @Test
    void shouldTrimClipToFullRange() {
        AudioClip clip = new AudioClip("Vocal", 4.0, 8.0, "/audio/vocal.wav");

        clip.trimTo(4.0, 12.0);

        assertThat(clip.getStartBeat()).isEqualTo(4.0);
        assertThat(clip.getDurationBeats()).isEqualTo(8.0);
        assertThat(clip.getEndBeat()).isEqualTo(12.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(0.0);
    }

    @Test
    void shouldRejectTrimStartBeforeClip() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.trimTo(2.0, 10.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectTrimEndAfterClip() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.trimTo(4.0, 14.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectTrimEndBeforeStart() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.trimTo(8.0, 6.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectTrimEqualStartAndEnd() {
        AudioClip clip = new AudioClip("Test", 4.0, 8.0, null);

        assertThatThrownBy(() -> clip.trimTo(6.0, 6.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ── Fade curve type tests ───────────────────────────────────────────────

    @Test
    void shouldDefaultToLinearFadeCurveTypes() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThat(clip.getFadeInCurveType()).isEqualTo(FadeCurveType.LINEAR);
        assertThat(clip.getFadeOutCurveType()).isEqualTo(FadeCurveType.LINEAR);
    }

    @Test
    void shouldSetFadeInCurveType() {
        AudioClip clip = new AudioClip("Test", 0.0, 8.0, null);

        clip.setFadeInCurveType(FadeCurveType.EQUAL_POWER);
        assertThat(clip.getFadeInCurveType()).isEqualTo(FadeCurveType.EQUAL_POWER);
    }

    @Test
    void shouldSetFadeOutCurveType() {
        AudioClip clip = new AudioClip("Test", 0.0, 8.0, null);

        clip.setFadeOutCurveType(FadeCurveType.S_CURVE);
        assertThat(clip.getFadeOutCurveType()).isEqualTo(FadeCurveType.S_CURVE);
    }

    @Test
    void shouldRejectNullFadeInCurveType() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThatThrownBy(() -> clip.setFadeInCurveType(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldRejectNullFadeOutCurveType() {
        AudioClip clip = new AudioClip("Test", 0.0, 4.0, null);

        assertThatThrownBy(() -> clip.setFadeOutCurveType(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldDuplicateClipWithFadeCurveTypes() {
        AudioClip original = new AudioClip("Lead", 4.0, 8.0, "/audio/lead.wav");
        original.setFadeInBeats(1.0);
        original.setFadeOutBeats(2.0);
        original.setFadeInCurveType(FadeCurveType.EQUAL_POWER);
        original.setFadeOutCurveType(FadeCurveType.S_CURVE);

        AudioClip copy = original.duplicate();

        assertThat(copy.getFadeInCurveType()).isEqualTo(FadeCurveType.EQUAL_POWER);
        assertThat(copy.getFadeOutCurveType()).isEqualTo(FadeCurveType.S_CURVE);
    }

    @Test
    void shouldPreserveFadeOutCurveTypeOnSplit() {
        AudioClip clip = new AudioClip("Vocal", 0.0, 16.0, null);
        clip.setFadeInBeats(2.0);
        clip.setFadeInCurveType(FadeCurveType.S_CURVE);
        clip.setFadeOutBeats(3.0);
        clip.setFadeOutCurveType(FadeCurveType.EQUAL_POWER);

        AudioClip second = clip.splitAt(8.0);

        // First half keeps its fade-in curve type
        assertThat(clip.getFadeInCurveType()).isEqualTo(FadeCurveType.S_CURVE);

        // Second half gets the original fade-out curve type
        assertThat(second.getFadeOutCurveType()).isEqualTo(FadeCurveType.EQUAL_POWER);
    }

    @Test
    void sourceRateMetadataDefaultsToNull() {
        AudioClip clip = new AudioClip("t", 0.0, 4.0, null);
        assertThat(clip.getSourceRateMetadata()).isNull();
    }

    @Test
    void sourceRateMetadataRoundTripsThroughSetter() {
        AudioClip clip = new AudioClip("t", 0.0, 4.0, null);
        SourceRateMetadata meta = SourceRateMetadata.of(44_100, 2);
        clip.setSourceRateMetadata(meta);
        assertThat(clip.getSourceRateMetadata()).isSameAs(meta);

        clip.setSourceRateMetadata(null);
        assertThat(clip.getSourceRateMetadata()).isNull();
    }

    @Test
    void duplicatePropagatesSourceRateMetadata() {
        AudioClip clip = new AudioClip("t", 0.0, 4.0, null);
        SourceRateMetadata meta = SourceRateMetadata.of(96_000, 2);
        clip.setSourceRateMetadata(meta);

        AudioClip copy = clip.duplicate();
        assertThat(copy.getSourceRateMetadata()).isEqualTo(meta);
    }

    @Test
    void splitPropagatesSourceRateMetadataToBothHalves() {
        AudioClip clip = new AudioClip("t", 0.0, 8.0, null);
        SourceRateMetadata meta = SourceRateMetadata.of(48_000, 2);
        clip.setSourceRateMetadata(meta);

        AudioClip second = clip.splitAt(4.0);
        assertThat(clip.getSourceRateMetadata()).isEqualTo(meta);
        assertThat(second.getSourceRateMetadata()).isEqualTo(meta);
    }

    // ── Segment references (story 323, D5) ───────────────────────────────

    @Test
    void settingSegmentPathsDerivesTheHeadAndKeepsAnImmutableCopy() {
        AudioClip clip = new AudioClip("Take", 0.0, 4.0, "/elsewhere.wav");
        java.util.List<String> segments = new java.util.ArrayList<>(
                java.util.List.of("/take/a/segment-000.wav", "/take/a/segment-001.wav"));

        clip.setSourceSegmentPaths(segments);
        segments.add("/take/a/segment-999.wav");

        assertThat(clip.getSourceSegmentPaths())
                .containsExactly("/take/a/segment-000.wav", "/take/a/segment-001.wav");
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/a/segment-000.wav");
        assertThatThrownBy(() -> clip.getSourceSegmentPaths().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> clip.setSourceSegmentPaths(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void sourceFilePathMustEqualTheHeadWhileSegmentsArePresent() {
        AudioClip clip = new AudioClip("Take", 0.0, 4.0, null);
        clip.setSourceSegmentPaths(java.util.List.of("/take/segment-000.wav", "/take/segment-001.wav"));

        assertThatThrownBy(() -> clip.setSourceFilePath("/take/segment-001.wav"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("segment-000.wav");
        assertThatThrownBy(() -> clip.setSourceFilePath(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");

        clip.setSourceFilePath("/take/segment-000.wav");
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
    }

    @Test
    void emptySegmentListLeavesSourceFilePathUntouchedAndFreesIt() {
        AudioClip clip = new AudioClip("Take", 0.0, 4.0, null);
        clip.setSourceSegmentPaths(java.util.List.of("/take/segment-000.wav"));

        clip.setSourceSegmentPaths(java.util.List.of());

        assertThat(clip.getSourceSegmentPaths()).isEmpty();
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
        clip.setSourceFilePath("/bounce.wav");
        assertThat(clip.getSourceFilePath()).isEqualTo("/bounce.wav");
    }

    @Test
    void anEmptySegmentPathIsRefusedAndLeavesTheListAndTheHeadAsTheyWere() {
        AudioClip clip = new AudioClip("Take", 0.0, 4.0, null);
        clip.setSourceSegmentPaths(java.util.List.of("/take/segment-000.wav", "/take/segment-001.wav"));

        assertThatThrownBy(() -> clip.setSourceSegmentPaths(java.util.List.of("a.wav", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("[1]");
        assertThat(clip.getSourceSegmentPaths())
                .containsExactly("/take/segment-000.wav", "/take/segment-001.wav");
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");

        // An empty FIRST element would also have become an empty head.
        assertThatThrownBy(() -> clip.setSourceSegmentPaths(java.util.List.of("", "b.wav")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("[0]");
        assertThat(clip.getSourceSegmentPaths())
                .containsExactly("/take/segment-000.wav", "/take/segment-001.wav");
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
    }

    @Test
    void aNullSegmentPathIsStillRefusedWithANullPointerException() {
        AudioClip clip = new AudioClip("Take", 0.0, 4.0, null);
        clip.setSourceSegmentPaths(java.util.List.of("/take/segment-000.wav", "/take/segment-001.wav"));

        assertThatThrownBy(() -> clip.setSourceSegmentPaths(java.util.Arrays.asList("a.wav", null)))
                .isInstanceOf(NullPointerException.class);
        assertThat(clip.getSourceSegmentPaths())
                .containsExactly("/take/segment-000.wav", "/take/segment-001.wav");
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
    }

    @Test
    void aWhitespaceOnlySegmentPathIsAccepted() {
        // Pins the alignment with the reader: ProjectDeserializer skips a
        // <source-segment> only when its path isEmpty(), so it keeps a
        // whitespace-only path — and the setter must accept every element
        // the reader keeps, or a hand-edited project would fail to open.
        AudioClip clip = new AudioClip("Take", 0.0, 4.0, null);

        clip.setSourceSegmentPaths(java.util.List.of("/take/segment-000.wav", " "));

        assertThat(clip.getSourceSegmentPaths()).containsExactly("/take/segment-000.wav", " ");
        assertThat(clip.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
    }

    @Test
    void duplicateAndSplitPropagateTheSegmentList() {
        AudioClip clip = new AudioClip("Take", 0.0, 8.0, null);
        clip.setSourceSegmentPaths(java.util.List.of("/take/segment-000.wav", "/take/segment-001.wav"));

        AudioClip copy = clip.duplicate();
        AudioClip second = clip.splitAt(4.0);

        assertThat(copy.getSourceSegmentPaths()).isEqualTo(clip.getSourceSegmentPaths());
        assertThat(copy.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
        assertThat(second.getSourceSegmentPaths()).isEqualTo(clip.getSourceSegmentPaths());
        assertThat(second.getSourceFilePath()).isEqualTo("/take/segment-000.wav");
        assertThat(clip.getSourceSegmentPaths()).hasSize(2);
    }

    @Test
    void aNewClipIsAUserClip() {
        AudioClip clip = new AudioClip("Take", 0.0, 8.0, null);

        assertThat(clip.compOutputOwner()).isEmpty();
        assertThat(clip.isCompOutputOf(new CompOutputOwner() { })).isFalse();
    }

    @Test
    void theCompOwnerIsComparedByIdentityAndCanBeCleared() {
        CompOutputOwner owner = new CompOutputOwner() { };
        CompOutputOwner other = new CompOutputOwner() { };
        AudioClip clip = new AudioClip("Comp", 0.0, 8.0, null);

        clip.setCompOutputOwner(owner);
        assertThat(clip.compOutputOwner()).containsSame(owner);
        assertThat(clip.isCompOutputOf(owner)).isTrue();
        assertThat(clip.isCompOutputOf(other)).isFalse();

        clip.setCompOutputOwner(null);
        assertThat(clip.compOutputOwner()).isEmpty();
        assertThatThrownBy(() -> clip.isCompOutputOf(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void splitAtKeepsTheCompOwnerOnBothHalves() {
        CompOutputOwner owner = new CompOutputOwner() { };
        AudioClip clip = new AudioClip("Comp", 0.0, 8.0, null);
        clip.setCompOutputOwner(owner);

        AudioClip second = clip.splitAt(3.0);

        assertThat(clip.isCompOutputOf(owner)).isTrue();
        assertThat(second.isCompOutputOf(owner)).isTrue();
    }

    @Test
    void duplicateDropsTheCompOwner() {
        CompOutputOwner owner = new CompOutputOwner() { };
        AudioClip clip = new AudioClip("Comp", 0.0, 8.0, null);
        clip.setCompOutputOwner(owner);

        AudioClip copy = clip.duplicate();

        assertThat(copy.compOutputOwner()).as("a copy the user places is a user clip").isEmpty();
        assertThat(clip.isCompOutputOf(owner)).as("the original is unchanged").isTrue();
    }

    @Test
    void trimmedCopyKeepsTheCompOwnerAndCoversExactlyTheRange() {
        CompOutputOwner owner = new CompOutputOwner() { };
        AudioClip clip = new AudioClip("Comp", 2.0, 8.0, "/take/segment-000.wav");
        clip.setSourceOffsetBeats(1.0);
        clip.setFadeInBeats(0.5);
        clip.setGainDb(-3.0);
        clip.setCompOutputOwner(owner);

        AudioClip remnant = clip.trimmedCopy(4.0, 7.0);

        assertThat(remnant).isNotSameAs(clip);
        assertThat(remnant.getId()).isNotEqualTo(clip.getId());
        assertThat(remnant.isCompOutputOf(owner)).isTrue();
        assertThat(remnant.getStartBeat()).isEqualTo(4.0);
        assertThat(remnant.getDurationBeats()).isEqualTo(3.0);
        assertThat(remnant.getSourceOffsetBeats()).as("the audio at beat 4 is 2 beats into the clip").isEqualTo(3.0);
        assertThat(remnant.getGainDb()).isEqualTo(-3.0);
        assertThat(remnant.getFadeInBeats()).as("the clip's other properties, as duplicate() copies them")
                .isEqualTo(0.5);
        assertThat(clip.getStartBeat()).as("the clip itself is unchanged").isEqualTo(2.0);
        assertThat(clip.getDurationBeats()).isEqualTo(8.0);
        assertThat(clip.getSourceOffsetBeats()).isEqualTo(1.0);
    }

    @Test
    void trimmedCopyOfAUserClipIsAUserClip() {
        AudioClip clip = new AudioClip("Take", 0.0, 8.0, null);

        assertThat(clip.trimmedCopy(0.0, 4.0).compOutputOwner()).isEmpty();
    }

    @Test
    void trimmedCopyRejectsARangeOutsideTheClip() {
        AudioClip clip = new AudioClip("Take", 2.0, 4.0, null);

        assertThatThrownBy(() -> clip.trimmedCopy(1.0, 4.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> clip.trimmedCopy(3.0, 7.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> clip.trimmedCopy(4.0, 4.0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void takeSourceFromSwapsASegmentedSourceAndAPlainOneEitherWay() {
        AudioClip segmented = new AudioClip("Take", 0.0, 4.0, null);
        segmented.setSourceSegmentPaths(List.of("/takes/a-1.wav", "/takes/a-2.wav"));
        float[][] segmentedAudio = new float[1][8];
        SourceRateMetadata segmentedRate = SourceRateMetadata.of(48_000, 1);
        segmented.setAudioData(segmentedAudio);
        segmented.setSourceRateMetadata(segmentedRate);
        AudioClip plain = new AudioClip("Import", 2.0, 2.0, "/imports/b.wav");
        float[][] plainAudio = new float[2][4];
        plain.setAudioData(plainAudio);

        AudioClip tookPlain = segmented.duplicate();
        tookPlain.takeSourceFrom(plain);
        AudioClip tookSegmented = plain.duplicate();
        tookSegmented.takeSourceFrom(segmented);

        assertThat(tookPlain.getSourceFilePath()).isEqualTo("/imports/b.wav");
        assertThat(tookPlain.getSourceSegmentPaths()).isEmpty();
        assertThat(tookPlain.getSourceRateMetadata()).isNull();
        assertThat(tookPlain.getAudioData()).isSameAs(plainAudio);
        assertThat(tookPlain.getStartBeat()).as("nothing but the source changes").isEqualTo(0.0);
        assertThat(tookSegmented.getSourceFilePath()).isEqualTo("/takes/a-1.wav");
        assertThat(tookSegmented.getSourceSegmentPaths()).containsExactly("/takes/a-1.wav", "/takes/a-2.wav");
        assertThat(tookSegmented.getSourceRateMetadata()).isSameAs(segmentedRate);
        assertThat(tookSegmented.getAudioData()).isSameAs(segmentedAudio);
        assertThat(tookSegmented.getStartBeat()).isEqualTo(2.0);
    }
}
