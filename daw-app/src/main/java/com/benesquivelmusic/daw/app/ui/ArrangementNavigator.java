package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.project.ViewportState;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** The arrangement's coordinate system, shared by drawing, hit-testing and navigation. */
public final class ArrangementNavigator {

    static final double DEFAULT_SESSION_BEATS = 128.0;
    static final double BASE_PIXELS_PER_BEAT = 40.0;

    private final ZoomLevel horizontalZoom = new ZoomLevel(this::fitLevel);
    private final TrackHeightZoom verticalZoom = new TrackHeightZoom();
    private final ScrollPosition scrollPosition = new ScrollPosition();
    private final MinimapModel minimapModel = new MinimapModel(DEFAULT_SESSION_BEATS, 0,
            this::getScrollXBeats, this::getVisibleBeats);
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    private double viewportWidth;
    private double viewportHeight;
    private double sessionEndBeats = DEFAULT_SESSION_BEATS;
    private double playheadExtent;
    private double[] rowExtras = {};
    private double[] cumulativeExtras = {0};
    private boolean fittingWidth;
    private Runnable onUserNavigation;

    public ArrangementNavigator() {
        updateBounds();
    }

    public ZoomLevel getHorizontalZoom() {
        return horizontalZoom;
    }

    public TrackHeightZoom getVerticalZoom() {
        return verticalZoom;
    }

    public ScrollPosition getScrollPosition() {
        return scrollPosition;
    }

    public MinimapModel getMinimapModel() {
        return minimapModel;
    }

    public void addChangeListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** Observe a user's change to the saved view independently of resize, restore and transport follow. */
    public void setOnUserNavigation(Runnable listener) {
        onUserNavigation = listener;
    }

    public void userNavigation(Runnable gesture) {
        ViewportState before = captureState();
        gesture.run();
        if (onUserNavigation != null && !before.equals(captureState())) {
            onUserNavigation.run();
        }
    }

    public void setViewportWidthPixels(double width) {
        setViewportSize(width, viewportHeight);
    }

    public void setViewportSize(double width, double height) {
        if (!Double.isFinite(width) || !Double.isFinite(height)) {
            throw new IllegalArgumentException("Viewport size must be finite");
        }
        width = Math.max(0, width);
        height = Math.max(0, height);
        if (viewportWidth == width && viewportHeight == height) {
            return;
        }
        viewportWidth = width;
        viewportHeight = height;
        extentChanged();
    }

    public double getViewportHeight() {
        return viewportHeight;
    }

    public void setTrackCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Track count must be non-negative");
        }
        if (count != rowExtras.length) {
            setContentExtent(sessionEndBeats, Arrays.copyOf(rowExtras, count));
        }
    }

    public void setTotalSessionBeats(double beats) {
        setContentExtent(beats, rowExtras);
    }

    /** Replace the session duration and per-row additional heights together. */
    public void setContentExtent(double beats, double[] extraRowHeights) {
        if (!Double.isFinite(beats) || beats <= 0) {
            throw new IllegalArgumentException("Session duration must be positive and finite");
        }
        boolean rowsChanged = !Arrays.equals(rowExtras, extraRowHeights);
        if (!rowsChanged && sessionEndBeats == beats) {
            return;
        }
        if (rowsChanged) {
            double[] totals = new double[extraRowHeights.length + 1];
            for (int i = 0; i < extraRowHeights.length; i++) {
                double extra = extraRowHeights[i];
                if (!Double.isFinite(extra) || extra < 0) {
                    throw new IllegalArgumentException("Extra row height must be non-negative and finite");
                }
                totals[i + 1] = totals[i] + extra;
            }
            rowExtras = extraRowHeights.clone();
            cumulativeExtras = totals;
            minimapModel.setTrackCount(rowExtras.length);
        }
        sessionEndBeats = beats;
        extentChanged();
    }

    /** During playback or recording, reserve space ahead of a playhead that has passed the last clip. */
    public void ensurePlayheadExtent(double beat) {
        double visible = getVisibleBeats();
        if (!Double.isFinite(beat) || beat < sessionEndBeats || visible <= 0
                || beat + visible <= playheadExtent) {
            return;
        }
        fittingWidth = false;
        // A second page of headroom avoids changing the overview scale on each playhead pulse.
        playheadExtent = beat + 2 * visible;
        extentChanged();
    }

    /** Discard the extra transport-follow range and clamp scrolling to the musical content. */
    public void clearPlayheadExtent() {
        if (playheadExtent > 0) {
            playheadExtent = 0;
            extentChanged();
        }
    }

    public double getContentHeight() {
        return contentY(rowExtras.length);
    }

    public double currentPixelsPerBeat() {
        return BASE_PIXELS_PER_BEAT * horizontalZoom.getLevel();
    }

    public double getVisibleBeats() {
        return viewportWidth / currentPixelsPerBeat();
    }

    public double getTrackHeight() {
        return verticalZoom.getTrackHeight();
    }

    public double getScrollXBeats() {
        return scrollPosition.getHorizontalOffsetBeats();
    }

    public double getScrollYPixels() {
        return scrollPosition.getVerticalOffsetPixels();
    }

    public double beatAtX(double x) {
        return getScrollXBeats() + x / currentPixelsPerBeat();
    }

    public double xAtBeat(double beat) {
        return (beat - getScrollXBeats()) * currentPixelsPerBeat();
    }

    /** Viewport Y of the row's top edge. The index after the last row is the content bottom. */
    public double rowTop(int index) {
        return contentY(index) - getScrollYPixels();
    }

    public double rowHeight(int index) {
        return getTrackHeight() + rowExtras[index];
    }

    /** Find the row containing this viewport Y, using half-open row intervals. */
    public int trackIndexAtY(double viewportY) {
        double y = viewportY + getScrollYPixels();
        if (!(y >= 0 && y < getContentHeight())) {
            return -1;
        }
        int low = 0;
        int high = rowExtras.length;
        while (low + 1 < high) {
            int middle = low + (high - low) / 2;
            if (contentY(middle) <= y) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private double contentY(int index) {
        return index * getTrackHeight() + cumulativeExtras[index];
    }

    public void setScrollXBeats(double beats) {
        double before = getScrollXBeats();
        scrollPosition.setHorizontalOffsetBeats(beats);
        if (before != getScrollXBeats()) {
            notifyChanged();
        }
    }

    public void setScrollYPixels(double pixels) {
        double before = getScrollYPixels();
        scrollPosition.setVerticalOffsetPixels(pixels);
        if (before != getScrollYPixels()) {
            notifyChanged();
        }
    }

    public void setPixelsPerBeat(double pixels) {
        setZoomAt(pixels / BASE_PIXELS_PER_BEAT, 0);
    }

    public void zoomHorizontalAt(int steps, double cursorX) {
        zoomHorizontalBy(Math.pow(ZoomLevel.ZOOM_FACTOR, steps), cursorX);
    }

    /** Apply the incremental scale reported by a trackpad pinch around its gesture centre. */
    public void zoomHorizontalBy(double factor, double cursorX) {
        if ((factor > 1 && horizontalZoom.canZoomIn()) || (factor > 0 && factor < 1 && horizontalZoom.canZoomOut())) {
            setZoomAt(horizontalZoom.getLevel() * factor, cursorX);
        }
    }

    private void setZoomAt(double level, double anchorX) {
        double before = horizontalZoom.getLevel();
        double anchorBeat = beatAtX(anchorX);
        horizontalZoom.setLevel(level);
        if (before != horizontalZoom.getLevel()) {
            fittingWidth = false;
            updateBounds();
            scrollPosition.setHorizontalOffsetBeats(anchorBeat - anchorX / currentPixelsPerBeat());
            notifyChanged();
        }
    }

    public void zoomHorizontal(int steps) {
        zoomHorizontalAt(steps, viewportWidth / 2);
    }

    public void keyboardZoomIn() {
        zoomHorizontal(1);
    }

    public void keyboardZoomOut() {
        zoomHorizontal(-1);
    }

    public void setTrackHeight(double height) {
        double before = getTrackHeight();
        verticalZoom.setTrackHeight(height);
        if (getTrackHeight() != before) {
            updateBounds();
            notifyChanged();
        }
    }

    public void zoomVertical(int steps) {
        setTrackHeight(getTrackHeight() * Math.pow(TrackHeightZoom.ZOOM_FACTOR, steps));
    }

    /** Frame the full timeline. A subsequent scrollbar layout can change the usable width. */
    public void fitAll() {
        fittingWidth = true;
        playheadExtent = 0;
        verticalZoom.resetToDefault();
        scrollPosition.reset();
        extentChanged();
    }

    public void navigateToMinimapPosition(double fraction) {
        setScrollXBeats(minimapModel.clickToScrollOffset(fraction));
    }

    public void applyMinimapDrag(double deltaFraction) {
        setScrollXBeats(getScrollXBeats() + minimapModel.dragToScrollDelta(deltaFraction));
    }

    public ViewportState captureState() {
        return new ViewportState(horizontalZoom.getLevel(), getTrackHeight(), getScrollXBeats(), getScrollYPixels());
    }

    public void restoreState(ViewportState state) {
        Objects.requireNonNull(state);
        fittingWidth = false;
        playheadExtent = 0;
        minimapModel.setTotalDurationBeats(sessionEndBeats);
        // The saved window may have been a different size or FXML may not have laid out this one yet.
        // Retain valid fit scales from any pixel-addressable viewport for this session.
        double duration = sessionEndBeats;
        double savedScale = Math.clamp(state.getHorizontalZoom(),
                Math.min(ZoomLevel.MIN_ZOOM, 1 / BASE_PIXELS_PER_BEAT / duration),
                Math.max(ZoomLevel.MAX_ZOOM, Integer.MAX_VALUE / BASE_PIXELS_PER_BEAT / duration));
        horizontalZoom.restoreLevel(savedScale);
        verticalZoom.setTrackHeight(state.getTrackHeight());
        updateBounds();
        scrollPosition.setHorizontalOffsetBeats(state.getScrollXBeats());
        scrollPosition.setVerticalOffsetPixels(state.getScrollYPixels());
        notifyChanged();
    }

    public String getZoomPercentageString() {
        return horizontalZoom.toPercentageString();
    }

    private double fitLevel() {
        return viewportWidth > 0 ? viewportWidth / BASE_PIXELS_PER_BEAT / sessionEndBeats
                : ZoomLevel.DEFAULT_ZOOM;
    }

    private void extentChanged() {
        minimapModel.setTotalDurationBeats(Math.max(sessionEndBeats, playheadExtent));
        if (fittingWidth && viewportWidth > 0) {
            horizontalZoom.setLevel(fitLevel());
        }
        updateBounds();
        notifyChanged();
    }

    private void updateBounds() {
        double duration = minimapModel.getTotalDurationBeats();
        scrollPosition.setMaxHorizontalBeats(fittingWidth ? 0 : Math.max(0, duration - getVisibleBeats()));
        scrollPosition.setMaxVerticalPixels(Math.max(0, getContentHeight() - viewportHeight));
    }

    private void notifyChanged() {
        listeners.forEach(Runnable::run);
    }
}
