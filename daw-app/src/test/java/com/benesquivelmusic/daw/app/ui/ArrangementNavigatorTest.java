package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.project.ViewportState;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class ArrangementNavigatorTest {

    @Test
    void defaultConstructorShouldInitializeComponents() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThat(navigator.getHorizontalZoom()).isNotNull();
        assertThat(navigator.getVerticalZoom()).isNotNull();
        assertThat(navigator.getScrollPosition()).isNotNull();
        assertThat(navigator.getMinimapModel()).isNotNull();
    }

    @Test
    void defaultZoomShouldBeAtDefaultLevel() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThat(navigator.getHorizontalZoom().getLevel()).isEqualTo(ZoomLevel.DEFAULT_ZOOM);
        assertThat(navigator.getVerticalZoom().getTrackHeight()).isEqualTo(TrackHeightZoom.DEFAULT_TRACK_HEIGHT);
    }

    @Test
    void defaultScrollShouldBeAtOrigin() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThat(navigator.getScrollPosition().getHorizontalOffsetBeats()).isEqualTo(0.0);
        assertThat(navigator.getScrollPosition().getVerticalOffsetPixels()).isEqualTo(0.0);
    }

    // ── Horizontal zoom at cursor ──────────────────────────────────────────

    @Test
    void zoomHorizontalAtShouldZoomInAndAdjustScroll() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);

        double scrollBefore = navigator.getScrollPosition().getHorizontalOffsetBeats();
        double zoomBefore = navigator.getHorizontalZoom().getLevel();

        navigator.zoomHorizontalAt(1, 400.0);

        assertThat(navigator.getHorizontalZoom().getLevel()).isGreaterThan(zoomBefore);
    }

    @Test
    void zoomHorizontalAtShouldPreserveCursorPosition() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        navigator.getScrollPosition().setHorizontalOffsetBeats(10.0);

        double cursorX = 400.0;
        double ppbBefore = navigator.currentPixelsPerBeat();
        double cursorBeatBefore = navigator.getScrollPosition().getHorizontalOffsetBeats()
                + cursorX / ppbBefore;

        navigator.zoomHorizontalAt(1, cursorX);

        double ppbAfter = navigator.currentPixelsPerBeat();
        double cursorBeatAfter = navigator.getScrollPosition().getHorizontalOffsetBeats()
                + cursorX / ppbAfter;

        assertThat(cursorBeatAfter).isCloseTo(cursorBeatBefore, offset(0.01));
    }

    @Test
    void zoomHorizontalAtWithZeroStepsShouldNotChange() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        double zoomBefore = navigator.getHorizontalZoom().getLevel();
        navigator.zoomHorizontalAt(0, 400.0);
        assertThat(navigator.getHorizontalZoom().getLevel()).isEqualTo(zoomBefore);
    }

    @Test
    void zoomHorizontalAtNegativeStepsShouldZoomOut() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        double zoomBefore = navigator.getHorizontalZoom().getLevel();

        navigator.zoomHorizontalAt(-1, 400.0);

        assertThat(navigator.getHorizontalZoom().getLevel()).isLessThan(zoomBefore);
    }

    @Test
    void zoomHorizontalShouldZoomAtCenter() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        double zoomBefore = navigator.getHorizontalZoom().getLevel();

        navigator.zoomHorizontal(2);

        assertThat(navigator.getHorizontalZoom().getLevel()).isGreaterThan(zoomBefore);
    }

    // ── Vertical zoom ──────────────────────────────────────────────────────

    @Test
    void zoomVerticalShouldIncreaseTrackHeight() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        double heightBefore = navigator.getVerticalZoom().getTrackHeight();

        navigator.zoomVertical(1);

        assertThat(navigator.getVerticalZoom().getTrackHeight()).isGreaterThan(heightBefore);
    }

    @Test
    void zoomVerticalNegativeShouldDecreaseTrackHeight() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        double heightBefore = navigator.getVerticalZoom().getTrackHeight();

        navigator.zoomVertical(-1);

        assertThat(navigator.getVerticalZoom().getTrackHeight()).isLessThan(heightBefore);
    }

    @Test
    void zoomVerticalMultipleStepsShouldCompound() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        double heightBefore = navigator.getVerticalZoom().getTrackHeight();

        navigator.zoomVertical(3);

        double expected = heightBefore
                * TrackHeightZoom.ZOOM_FACTOR
                * TrackHeightZoom.ZOOM_FACTOR
                * TrackHeightZoom.ZOOM_FACTOR;
        assertThat(navigator.getVerticalZoom().getTrackHeight()).isCloseTo(expected, offset(0.01));
    }

    // ── Keyboard zoom ──────────────────────────────────────────────────────

    @Test
    void keyboardZoomInShouldIncreaseZoom() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        double zoomBefore = navigator.getHorizontalZoom().getLevel();

        navigator.keyboardZoomIn();

        assertThat(navigator.getHorizontalZoom().getLevel()).isGreaterThan(zoomBefore);
    }

    @Test
    void keyboardZoomOutShouldDecreaseZoom() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        double zoomBefore = navigator.getHorizontalZoom().getLevel();

        navigator.keyboardZoomOut();

        assertThat(navigator.getHorizontalZoom().getLevel()).isLessThan(zoomBefore);
    }

    @Test
    void fitAllShouldFrameSessionAndResetOffsets() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);

        navigator.zoomHorizontal(5);
        navigator.zoomVertical(3);
        navigator.getScrollPosition().setHorizontalOffsetBeats(50.0);

        navigator.fitAll();

        assertThat(navigator.xAtBeat(0)).isZero();
        assertThat(navigator.xAtBeat(256)).isEqualTo(800.0);
        assertThat(navigator.getVerticalZoom().getTrackHeight()).isEqualTo(TrackHeightZoom.DEFAULT_TRACK_HEIGHT);
        assertThat(navigator.getScrollPosition().getHorizontalOffsetBeats()).isEqualTo(0.0);
        assertThat(navigator.getScrollPosition().getVerticalOffsetPixels()).isEqualTo(0.0);
    }

    @Test
    void fitIncludesLongSessionsBelowTheUsualWheelZoomRangeAndFollowsFinalLayout() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportSize(800, 320);
        navigator.setContentExtent(10_000, new double[40]);
        navigator.fitAll();
        assertThat(navigator.xAtBeat(10_000)).isCloseTo(800, offset(1e-9));
        navigator.setViewportSize(780, 320);
        assertThat(navigator.xAtBeat(10_000)).isCloseTo(780, offset(1e-9));
        assertThat(navigator.getScrollPosition().getMaxHorizontalBeats()).isZero();
        assertThat(navigator.getZoomPercentageString()).isEqualTo("0.195%");

        ArrangementNavigator reopened = new ArrangementNavigator();
        reopened.setContentExtent(10_000, new double[40]);
        reopened.restoreState(navigator.captureState());
        reopened.setViewportSize(780, 320);
        assertThat(reopened.xAtBeat(10_000)).isCloseTo(780, offset(1e-9));
    }

    @Test
    void resizingReclampsBothAxesAndProjectsNewMinimapFrame() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setContentExtent(800, new double[40]);
        navigator.setViewportSize(800, 300);
        navigator.setScrollXBeats(800);
        navigator.setScrollYPixels(3200);
        assertThat(navigator.getScrollXBeats()).isEqualTo(780);
        assertThat(navigator.getScrollYPixels()).isEqualTo(2900);

        navigator.setViewportSize(1200, 400);
        assertThat(navigator.getScrollXBeats()).isEqualTo(770);
        assertThat(navigator.getScrollYPixels()).isEqualTo(2800);
        assertThat(navigator.getMinimapModel().getViewportStartFraction()).isEqualTo(770.0 / 800);
        assertThat(navigator.getMinimapModel().getViewportEndFraction()).isEqualTo(1.0);
        assertThat(navigator.trackIndexAtY(399)).isEqualTo(39);
        assertThat(navigator.trackIndexAtY(400)).isEqualTo(-1);
    }

    @Test
    void rowTopsAndHitsShareScrolledGeometryIncludingExtraHeight() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportSize(800, 100);
        navigator.setContentExtent(800, new double[]{30, 0, 40});
        navigator.zoomVertical(1);
        navigator.setScrollYPixels(60);
        double secondTop = navigator.rowTop(1);
        assertThat(secondTop).isCloseTo(62, offset(1e-9));
        assertThat(navigator.rowHeight(0)).isCloseTo(122, offset(1e-9));
        assertThat(navigator.trackIndexAtY(secondTop - 0.01)).isZero();
        assertThat(navigator.trackIndexAtY(secondTop)).isEqualTo(1);
    }

    @Test
    void followingPastFinalClipAddsTemporaryRoomWithoutChangingZoomOrGrowingEachPulse() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportSize(800, 400);
        navigator.setContentExtent(128, new double[4]);
        navigator.ensurePlayheadExtent(200);
        navigator.setScrollXBeats(198);
        assertThat(navigator.xAtBeat(200)).isEqualTo(80);
        double extended = navigator.getMinimapModel().getTotalDurationBeats();
        assertThat(extended).isGreaterThanOrEqualTo(218);
        navigator.ensurePlayheadExtent(200.25);
        assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isEqualTo(extended);

        ViewportState whileRecording = navigator.captureState();
        navigator.setTotalSessionBeats(180);
        navigator.clearPlayheadExtent();
        assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isEqualTo(180);
        assertThat(navigator.getScrollXBeats()).isEqualTo(160);

        navigator.ensurePlayheadExtent(200);
        navigator.restoreState(whileRecording);
        assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isEqualTo(180);
        assertThat(navigator.getScrollXBeats()).isEqualTo(160);
        navigator.ensurePlayheadExtent(200);
        navigator.fitAll();
        assertThat(navigator.xAtBeat(180)).isCloseTo(800, offset(1e-9));
        assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isEqualTo(180);
    }

    @Test
    void zoomCommandAvailabilityIncludesFitScaleAndReactsToContentChanges() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportSize(800, 400);
        navigator.setTotalSessionBeats(4000);
        navigator.setPixelsPerBeat(ZoomLevel.MIN_ZOOM * ArrangementNavigator.BASE_PIXELS_PER_BEAT);
        assertThat(navigator.getHorizontalZoom().canZoomOut()).isTrue();
        navigator.fitAll();
        assertThat(navigator.getHorizontalZoom().canZoomOut()).isFalse();
        navigator.zoomHorizontalAt(1, 200);
        assertThat(navigator.getHorizontalZoom().canZoomOut()).isTrue();
        navigator.setTotalSessionBeats(200);
        assertThat(navigator.getHorizontalZoom().canZoomOut()).isFalse();
    }

    @Test
    void onlyEffectiveDeliberateGesturesSignalASaveableViewChange() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        AtomicInteger changed = new AtomicInteger();
        navigator.setOnUserNavigation(changed::incrementAndGet);
        navigator.setViewportSize(800, 400);
        navigator.setContentExtent(400, new double[16]);
        navigator.ensurePlayheadExtent(600);
        navigator.setScrollXBeats(590);
        navigator.clearPlayheadExtent();
        navigator.restoreState(ViewportState.defaultState());
        navigator.userNavigation(() -> navigator.setScrollXBeats(-100));
        assertThat(changed.get()).isZero();

        navigator.userNavigation(() -> navigator.setScrollXBeats(100));
        navigator.userNavigation(() -> navigator.setScrollXBeats(100));
        assertThat(changed.get()).isEqualTo(1);

        navigator.setOnUserNavigation(null);
        navigator.userNavigation(navigator::fitAll);
        assertThat(changed.get()).isEqualTo(1);
    }

    @Test
    void aClosedEditGateRefusesTheGestureUntilItOpens() {
        AtomicBoolean allowed = new AtomicBoolean(false);
        ArrangementNavigator navigator = new ArrangementNavigator(allowed::get);
        AtomicInteger changed = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        navigator.setOnUserNavigation(changed::incrementAndGet);
        navigator.setViewportSize(800, 400);
        navigator.setContentExtent(400, new double[16]);
        ViewportState before = navigator.captureState();
        Runnable gesture = () -> {
            ran.incrementAndGet();
            navigator.setScrollXBeats(100);
        };

        assertThat(navigator.userNavigation(gesture)).isFalse();
        assertThat(ran.get()).isZero();
        assertThat(navigator.captureState()).isEqualTo(before);
        assertThat(changed.get()).isZero();

        allowed.set(true);
        assertThat(navigator.userNavigation(gesture)).isTrue();
        assertThat(ran.get()).isEqualTo(1);
        assertThat(navigator.getScrollXBeats()).isEqualTo(100);
        assertThat(changed.get()).isEqualTo(1);
    }

    // ── Minimap navigation ─────────────────────────────────────────────────

    @Test
    void navigateToMinimapPositionShouldUpdateScroll() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(128.0);

        navigator.navigateToMinimapPosition(0.5);

        assertThat(navigator.getScrollPosition().getHorizontalOffsetBeats()).isGreaterThan(0.0);
    }

    @Test
    void applyMinimapDragShouldScrollHorizontally() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(128.0);

        navigator.applyMinimapDrag(0.1);

        assertThat(navigator.getScrollPosition().getHorizontalOffsetBeats()).isGreaterThan(0.0);
    }

    // ── Viewport state persistence ─────────────────────────────────────────

    @Test
    void parkedPlayheadAndHorizontalZoomPreserveTheRestoredTrackOriginAcrossLayout() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportSize(400, 600);
        navigator.setContentExtent(32, new double[10]);
        ViewportState saved = new ViewportState(1, 80, 63, 720);
        navigator.restoreState(saved, 64);
        navigator.setViewportSize(800, 600);
        navigator.updatePlayheadExtent(64, false);
        assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isGreaterThan(84);
        assertThat(navigator.getScrollYPixels()).isEqualTo(200);
        assertThat(navigator.captureState()).isEqualTo(saved);
        navigator.zoomHorizontal(1);
        assertThat(navigator.captureState().getScrollYPixels()).isEqualTo(720);
        navigator.setViewportSize(400, 80);
        assertThat(navigator.getScrollYPixels()).isEqualTo(720);
    }

    @Test
    void trackEditsPreserveTheRestoredBeatAndEachContentShrinkClampsOnlyItsOwnAxis() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportSize(1200, 600);
        navigator.setContentExtent(200, new double[10]);
        navigator.restoreState(new ViewportState(1, 80, 190, 720));
        assertThat(navigator.getScrollXBeats()).isEqualTo(170);
        navigator.setTrackCount(11);
        navigator.setTrackHeight(100);
        assertThat(navigator.captureState().getScrollXBeats()).isEqualTo(190);
        assertThat(navigator.captureState().getScrollYPixels()).isEqualTo(720);
        navigator.setTrackCount(7);
        assertThat(navigator.captureState().getScrollXBeats()).isEqualTo(190);
        assertThat(navigator.captureState().getScrollYPixels()).isEqualTo(100);
        navigator.setViewportSize(400, 80);
        assertThat(navigator.getScrollXBeats()).isEqualTo(190);
        navigator.setTotalSessionBeats(100);
        assertThat(navigator.captureState().getScrollXBeats()).isEqualTo(90);
        navigator.setContentExtent(200, new double[10]);
        assertThat(navigator.getScrollXBeats()).isEqualTo(90);
        assertThat(navigator.getScrollYPixels()).isEqualTo(100);
    }

    @Test
    void captureStateShouldReturnCurrentState() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);

        navigator.zoomHorizontal(2);
        navigator.zoomVertical(1);
        navigator.getScrollPosition().setHorizontalOffsetBeats(10.0);
        navigator.getScrollPosition().setVerticalOffsetPixels(50.0);

        ViewportState state = navigator.captureState();
        assertThat(state.getHorizontalZoom()).isEqualTo(navigator.getHorizontalZoom().getLevel());
        assertThat(state.getTrackHeight()).isEqualTo(navigator.getVerticalZoom().getTrackHeight());
        assertThat(state.getScrollXBeats()).isEqualTo(navigator.getScrollPosition().getHorizontalOffsetBeats());
        assertThat(state.getScrollYPixels()).isEqualTo(navigator.getScrollPosition().getVerticalOffsetPixels());
    }

    @Test
    void restoreStateShouldRestoreAllValues() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        navigator.setTrackCount(20);

        ViewportState state = new ViewportState(2.0, 120.0, 30.0, 100.0);
        navigator.restoreState(state);

        assertThat(navigator.getHorizontalZoom().getLevel()).isEqualTo(2.0);
        assertThat(navigator.getVerticalZoom().getTrackHeight()).isEqualTo(120.0);
        assertThat(navigator.getScrollPosition().getHorizontalOffsetBeats()).isCloseTo(30.0, offset(0.01));
        assertThat(navigator.getScrollPosition().getVerticalOffsetPixels()).isCloseTo(100.0, offset(0.01));
    }

    @Test
    void restoreStateShouldRejectNull() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThatThrownBy(() -> navigator.restoreState(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void captureAndRestoreShouldRoundTrip() {
        ArrangementNavigator navigator1 = new ArrangementNavigator();
        navigator1.setViewportWidthPixels(800.0);
        navigator1.setTotalSessionBeats(256.0);
        navigator1.zoomHorizontal(3);
        navigator1.zoomVertical(2);
        navigator1.getScrollPosition().setHorizontalOffsetBeats(20.0);

        ViewportState captured = navigator1.captureState();

        ArrangementNavigator navigator2 = new ArrangementNavigator();
        navigator2.setViewportWidthPixels(800.0);
        navigator2.setTotalSessionBeats(256.0);
        navigator2.restoreState(captured);

        assertThat(navigator2.getHorizontalZoom().getLevel())
                .isCloseTo(navigator1.getHorizontalZoom().getLevel(), offset(0.001));
        assertThat(navigator2.getVerticalZoom().getTrackHeight())
                .isCloseTo(navigator1.getVerticalZoom().getTrackHeight(), offset(0.001));
    }

    // ── Status display ─────────────────────────────────────────────────────

    @Test
    void getZoomPercentageStringShouldDelegateToHorizontalZoom() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThat(navigator.getZoomPercentageString()).isEqualTo("100%");
    }

    @Test
    void currentPixelsPerBeatShouldScaleWithZoom() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        double basePpb = navigator.currentPixelsPerBeat();
        assertThat(basePpb).isCloseTo(ArrangementNavigator.BASE_PIXELS_PER_BEAT, offset(0.001));

        navigator.getHorizontalZoom().setLevel(2.0);
        assertThat(navigator.currentPixelsPerBeat())
                .isCloseTo(ArrangementNavigator.BASE_PIXELS_PER_BEAT * 2.0, offset(0.001));
    }

    @Test
    void getVisibleBeatsShouldDependOnViewportWidth() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        double visibleBeats = navigator.getVisibleBeats();
        assertThat(visibleBeats).isCloseTo(800.0 / ArrangementNavigator.BASE_PIXELS_PER_BEAT, offset(0.001));
    }

    @Test
    void getVisibleBeatsShouldDecreaseWhenZoomedIn() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        double beatsBefore = navigator.getVisibleBeats();

        navigator.getHorizontalZoom().zoomIn();
        double beatsAfter = navigator.getVisibleBeats();

        assertThat(beatsAfter).isLessThan(beatsBefore);
    }

    @Test
    void setTotalSessionBeatsShouldRejectZero() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThatThrownBy(() -> navigator.setTotalSessionBeats(0.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void setTotalSessionBeatsShouldRejectNegative() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThatThrownBy(() -> navigator.setTotalSessionBeats(-10.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void setTrackCountShouldRejectNegative() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        assertThatThrownBy(() -> navigator.setTrackCount(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void setTrackCountShouldUpdateMinimapModel() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setTrackCount(8);
        assertThat(navigator.getMinimapModel().getTrackCount()).isEqualTo(8);
    }

    @Test
    void minimapShouldSyncAfterZoom() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);

        navigator.zoomHorizontal(3);

        // After zooming in, visible beats decrease, so viewport fraction should decrease
        assertThat(navigator.getMinimapModel().getViewportWidthFraction()).isLessThan(1.0);
    }

    @Test
    void minimapShouldSyncAfterScroll() {
        ArrangementNavigator navigator = new ArrangementNavigator();
        navigator.setViewportWidthPixels(800.0);
        navigator.setTotalSessionBeats(256.0);
        navigator.getHorizontalZoom().setLevel(4.0);

        navigator.navigateToMinimapPosition(0.5);

        assertThat(navigator.getMinimapModel().getViewportStartFraction()).isGreaterThan(0.0);
    }
}
