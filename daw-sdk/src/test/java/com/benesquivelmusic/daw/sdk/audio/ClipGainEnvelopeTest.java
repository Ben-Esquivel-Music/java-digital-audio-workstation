package com.benesquivelmusic.daw.sdk.audio;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;

class ClipGainEnvelopeTest {

    @Test
    void constant_singleBreakpoint_clampsEverywhere() {
        var env = ClipGainEnvelope.constant(-6.0);
        assertThat(env.breakpoints()).hasSize(1);
        assertThat(env.dbAtFrame(0)).isEqualTo(-6.0);
        assertThat(env.dbAtFrame(1_000_000)).isEqualTo(-6.0);
        assertThat(env.linearAtFrame(0)).isCloseTo(Math.pow(10.0, -6.0 / 20.0), offset(1e-12));
    }

    @Test
    void emptyOrNull_breakpoints_throw() {
        assertThatThrownBy(() -> new ClipGainEnvelope(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClipGainEnvelope(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void linearCurve_interpolatesDbAtMidpoint() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(1000L, -12.0, CurveShape.LINEAR)));
        // Exactly at breakpoints
        assertThat(env.dbAtFrame(0L)).isEqualTo(0.0);
        assertThat(env.dbAtFrame(1000L)).isEqualTo(-12.0);
        // Sample-accurate linear interpolation at 25%, 50%, 75%
        assertThat(env.dbAtFrame(250L)).isCloseTo(-3.0, offset(1e-12));
        assertThat(env.dbAtFrame(500L)).isCloseTo(-6.0, offset(1e-12));
        assertThat(env.dbAtFrame(750L)).isCloseTo(-9.0, offset(1e-12));
    }

    @Test
    void exponentialCurve_usesQuadraticWeight() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.EXPONENTIAL),
                new ClipGainEnvelope.BreakpointDb(100L, -20.0, CurveShape.LINEAR)));
        // w(0.5) = 0.25 → db = 0 + (-20) * 0.25 = -5
        assertThat(env.dbAtFrame(50L)).isCloseTo(-5.0, offset(1e-12));
        // w(0.1) = 0.01 → db = -0.2
        assertThat(env.dbAtFrame(10L)).isCloseTo(-0.2, offset(1e-12));
    }

    @Test
    void sCurve_usesSmoothstepWeight() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.S_CURVE),
                new ClipGainEnvelope.BreakpointDb(100L, -10.0, CurveShape.LINEAR)));
        // w(0.5) = 0.5, w(0.25) = 0.15625, w(0.75) = 0.84375
        assertThat(env.dbAtFrame(50L)).isCloseTo(-5.0, offset(1e-12));
        assertThat(env.dbAtFrame(25L)).isCloseTo(-1.5625, offset(1e-9));
        assertThat(env.dbAtFrame(75L)).isCloseTo(-8.4375, offset(1e-9));
    }

    @Test
    void outOfRangeFrames_clampToEndpoints() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(100L, -3.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(200L, -9.0, CurveShape.LINEAR)));
        assertThat(env.dbAtFrame(0L)).isEqualTo(-3.0);
        assertThat(env.dbAtFrame(500L)).isEqualTo(-9.0);
    }

    @Test
    void constructor_sortsBreakpointsByFrameOffset() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(200L, -10.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(100L, -5.0, CurveShape.LINEAR)));
        assertThat(env.breakpoints())
                .extracting(ClipGainEnvelope.BreakpointDb::frameOffsetInClip)
                .containsExactly(0L, 100L, 200L);
    }

    @Test
    void breakpoint_rejectsNegativeFrameOffsetAndNullCurve() {
        assertThatThrownBy(() ->
                new ClipGainEnvelope.BreakpointDb(-1L, 0.0, CurveShape.LINEAR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void withBreakpoint_replacesExistingAtSameOffset() {
        var env = ClipGainEnvelope.constant(-6.0);
        var updated = env.withBreakpoint(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR));
        assertThat(updated.breakpoints()).hasSize(1);
        assertThat(updated.dbAtFrame(0L)).isEqualTo(0.0);
    }

    @Test
    void withoutBreakpoint_rejectsLastRemaining() {
        var env = ClipGainEnvelope.constant(0.0);
        assertThatThrownBy(() -> env.withoutBreakpoint(0))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void constructor_coalescesDuplicateFrameOffsets_keepingLast() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(1000L, -6.0, CurveShape.LINEAR),
                // duplicate offset — later entry wins
                new ClipGainEnvelope.BreakpointDb(1000L, -12.0, CurveShape.S_CURVE),
                new ClipGainEnvelope.BreakpointDb(2000L, -3.0, CurveShape.LINEAR)));
        assertThat(env.breakpoints()).hasSize(3);
        assertThat(env.breakpoints().get(1).dbGain()).isEqualTo(-12.0);
        assertThat(env.breakpoints().get(1).curve()).isEqualTo(CurveShape.S_CURVE);
    }

    @Test
    void curveWeight_clampsTOutsideUnitRange() {
        // LINEAR: w(-1) should clamp to 0.0, w(2) should clamp to 1.0
        assertThat(CurveShape.LINEAR.weight(-1.0)).isEqualTo(0.0);
        assertThat(CurveShape.LINEAR.weight(2.0)).isEqualTo(1.0);
        assertThat(CurveShape.EXPONENTIAL.weight(-0.5)).isEqualTo(0.0);
        assertThat(CurveShape.S_CURVE.weight(1.5)).isEqualTo(1.0);
    }

    @Test
    void fillLinearGains_matchesLinearAtFrame_acrossSegments() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(100L, -6.0, CurveShape.S_CURVE),
                new ClipGainEnvelope.BreakpointDb(250L, -12.0, CurveShape.EXPONENTIAL),
                new ClipGainEnvelope.BreakpointDb(400L, 0.0, CurveShape.LINEAR)));
        float[] gains = new float[500];
        env.fillLinearGains(0L, gains, 500);
        for (int i = 0; i < 500; i++) {
            assertThat((double) gains[i])
                    .as("frame %d", i)
                    .isCloseTo(env.linearAtFrame(i), offset(1e-6));
        }
    }

    @Test
    void fillLinearGains_withOffset_matchesLinearAtFrame() {
        var env = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, -12.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(50L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(150L, -6.0, CurveShape.LINEAR)));
        float[] gains = new float[60];
        // Start in the middle of the second segment to exercise the binary
        // search cursor seed.
        env.fillLinearGains(80L, gains, 60);
        for (int i = 0; i < 60; i++) {
            assertThat((double) gains[i])
                    .as("frame offset %d", 80 + i)
                    .isCloseTo(env.linearAtFrame(80L + i), offset(1e-6));
        }
    }

    @Test
    void fillLinearGains_rejectsInvalidCount() {
        var env = ClipGainEnvelope.constant(0.0);
        float[] gains = new float[4];
        assertThatThrownBy(() -> env.fillLinearGains(0L, gains, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> env.fillLinearGains(0L, gains, 5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fillLinearGains_atAnotherNativeRate_isExactlyLinearAtFrameOfTheRoundedNativeFrame() {
        // 900, 901 and 902 lie closer together than one reader frame at 96 kHz read at 44.1 kHz.
        ClipGainEnvelope envelope = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(200L, -3.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(500L, -18.0, CurveShape.S_CURVE),
                new ClipGainEnvelope.BreakpointDb(900L, 2.0, CurveShape.EXPONENTIAL),
                new ClipGainEnvelope.BreakpointDb(901L, -9.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(902L, -4.0, CurveShape.S_CURVE),
                new ClipGainEnvelope.BreakpointDb(1400L, -40.0, CurveShape.EXPONENTIAL)));
        int count = 1500;
        // {native rate, reader rate, start}: before the first point, inside the S-curve
        // segment, past the last point, for each direction.
        int[][] cases = {
                {96_000, 44_100, 0}, {96_000, 44_100, 321}, {96_000, 44_100, 700},
                {44_100, 96_000, 0}, {44_100, 96_000, 1524}, {44_100, 96_000, 4000}};
        for (int[] c : cases) {
            int nativeRate = c[0];
            int readerRate = c[1];
            long start = c[2];
            float[] expected = new float[count];
            for (int f = 0; f < count; f++) {
                expected[f] = (float) envelope.linearAtFrame(
                        Math.round((start + f) * (double) nativeRate / readerRate));
            }
            float[] gains = new float[count];

            envelope.fillLinearGains(start, gains, count, nativeRate, readerRate);

            assertThat(gains).as("%d Hz read at %d Hz from frame %d", nativeRate, readerRate, start)
                    .containsExactly(expected);
        }
    }
}
