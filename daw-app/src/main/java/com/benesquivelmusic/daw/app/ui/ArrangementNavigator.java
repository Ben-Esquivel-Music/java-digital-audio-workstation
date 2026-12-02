package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.project.ViewportState;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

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
    private final BooleanSupplier userNavigationAllowed;

    private double viewportWidth;
    private double viewportHeight;
    private double sessionEndBeats = DEFAULT_SESSION_BEATS;
    private double playheadExtent;
    private double[] rowExtras = {};
    private double[] headerHeightOverrides = {};
    private double[] rowOffsets = {0};
    private double indexedTrackHeight = TrackHeightZoom.DEFAULT_TRACK_HEIGHT;
    private boolean fittingWidth;
    private Runnable onUserNavigation;

    public ArrangementNavigator() {
        this(() -> true);
    }

    /** @param userNavigationAllowed the window's edit gate, read before each user gesture */
    public ArrangementNavigator(BooleanSupplier userNavigationAllowed) {
        this.userNavigationAllowed = Objects.requireNonNull(userNavigationAllowed);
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

    /**
     * Run a user's gesture unless the edit gate refuses it, so a refused gesture neither moves the view
     * nor reaches the saved viewport. Resize, restore and transport follow do not pass through here.
     *
     * @return whether the gesture ran
     */
    public boolean userNavigation(Runnable gesture) {
        if (!userNavigationAllowed.getAsBoolean()) {
            return false;
        }
        ViewportState before = captureState();
        gesture.run();
        if (onUserNavigation != null && !before.equals(captureState())) {
            onUserNavigation.run();
        }
        return true;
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
        applyFittedZoom();
        if (playheadExtent > 0) {
            // A saved pan into post-roll must also fit once JavaFX supplies the new width.
            playheadExtent = Math.max(playheadExtent, scrollPosition.selectedHorizontalBeats() + getVisibleBeats());
            minimapModel.setTotalDurationBeats(Math.max(sessionEndBeats, playheadExtent));
        }
        updateBounds();
        notifyChanged();
    }

    public double getViewportHeight() {
        return viewportHeight;
    }

    public void setTrackCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Track count must be non-negative");
        }
        if (count != rowExtras.length) {
            setContentExtent(sessionEndBeats, Arrays.copyOf(rowExtras, count),
                    Arrays.copyOf(headerHeightOverrides, count));
        }
    }

    public void setTotalSessionBeats(double beats) {
        setContentExtent(beats, rowExtras, headerHeightOverrides);
    }

    /** Replace the session duration and per-row additional heights together. */
    public void setContentExtent(double beats, double[] extraRowHeights) {
        setContentExtent(beats, extraRowHeights, new double[extraRowHeights.length]);
    }

    void setContentExtent(double beats, double[] extraRowHeights, double[] headerOverrides) {
        if (!Double.isFinite(beats) || beats <= 0) {
            throw new IllegalArgumentException("Session duration must be positive and finite");
        }
        if (extraRowHeights.length != headerOverrides.length) {
            throw new IllegalArgumentException("Each row requires a header height and a sublane height");
        }
        boolean rowsChanged = !Arrays.equals(rowExtras, extraRowHeights)
                || !Arrays.equals(headerHeightOverrides, headerOverrides);
        if (!rowsChanged && sessionEndBeats == beats) {
            return;
        }
        if (rowsChanged) {
            double previousHeight = getContentHeight();
            for (int i = 0; i < extraRowHeights.length; i++) {
                double extra = extraRowHeights[i];
                if (!Double.isFinite(extra) || extra < 0) {
                    throw new IllegalArgumentException("Extra row height must be non-negative and finite");
                }
                double override = headerOverrides[i];
                if (!Double.isFinite(override) || override < 0) {
                    throw new IllegalArgumentException("Header height override must be non-negative and finite");
                }
            }
            rowExtras = extraRowHeights.clone();
            headerHeightOverrides = headerOverrides.clone();
            rowOffsets = new double[rowExtras.length + 1];
            indexRowOffsets();
            minimapModel.setTrackCount(rowExtras.length);
            clampAfterRowShrink(previousHeight);
        }
        sessionEndBeats = beats;
        extentChanged();
    }

    /** Release transport headroom on return to the arrangement and respect an explicit fit while parked. */
    void updatePlayheadExtent(double beat, boolean following) {
        if (beat <= sessionEndBeats) {
            clearPlayheadExtent();
        } else if (following || !fittingWidth) {
            ensurePlayheadExtent(beat);
        }
    }

    /** Reserve space ahead of a transport position beyond the arrangement. */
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
        return mainLaneHeight(index) + rowExtras[index];
    }

    double mainLaneHeight(int index) {
        double override = headerHeightOverrides[index];
        return override == 0 ? getTrackHeight() : override;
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
        if (indexedTrackHeight != getTrackHeight()) {
            indexRowOffsets();
        }
        return rowOffsets[index];
    }

    private void indexRowOffsets() {
        indexedTrackHeight = getTrackHeight();
        for (int i = 0; i < rowExtras.length; i++) {
            rowOffsets[i + 1] = rowOffsets[i] + rowHeight(i);
        }
    }

    public void setScrollXBeats(double beats) {
        double before = scrollPosition.selectedHorizontalBeats();
        scrollPosition.setHorizontalOffsetBeats(beats);
        if (before != scrollPosition.selectedHorizontalBeats()) {
            notifyChanged();
        }
    }

    public void setScrollYPixels(double pixels) {
        double before = scrollPosition.selectedVerticalPixels();
        scrollPosition.setVerticalOffsetPixels(pixels);
        if (before != scrollPosition.selectedVerticalPixels()) {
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
        double previousHeight = getContentHeight();
        verticalZoom.setTrackHeight(height);
        if (getTrackHeight() != before) {
            clampAfterRowShrink(previousHeight);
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
        return new ViewportState(horizontalZoom.getLevel(), getTrackHeight(),
                scrollPosition.selectedHorizontalBeats(), scrollPosition.selectedVerticalPixels());
    }

    public void restoreState(ViewportState state) {
        restoreState(state, 0);
    }

    void restoreState(ViewportState state, double transportBeat) {
        Objects.requireNonNull(state);
        fittingWidth = false;
        // The saved window may have been a different size or FXML may not have laid out this one yet.
        // Retain valid fit scales from any pixel-addressable viewport for this session.
        double duration = sessionEndBeats;
        double savedScale = Math.clamp(state.getHorizontalZoom(),
                Math.min(ZoomLevel.MIN_ZOOM, 1 / BASE_PIXELS_PER_BEAT / duration),
                Math.max(ZoomLevel.MAX_ZOOM, Integer.MAX_VALUE / BASE_PIXELS_PER_BEAT / duration));
        horizontalZoom.restoreLevel(savedScale);
        verticalZoom.setTrackHeight(state.getTrackHeight());
        playheadExtent = 0;
        if (transportBeat > duration) {
            // A saved origin may be ahead of the parked playhead in its transport headroom.
            double lastOrigin = transportBeat + Integer.MAX_VALUE / currentPixelsPerBeat();
            double savedOrigin = Math.min(state.getScrollXBeats(), lastOrigin);
            playheadExtent = Math.max(transportBeat, savedOrigin) + getVisibleBeats();
        }
        double navigableEnd = Math.max(duration, playheadExtent);
        minimapModel.setTotalDurationBeats(navigableEnd);
        updateBounds();
        scrollPosition.restoreOrigin(Math.min(state.getScrollXBeats(), navigableEnd),
                Math.min(state.getScrollYPixels(), getContentHeight()));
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
        double previousDuration = minimapModel.getTotalDurationBeats();
        double duration = Math.max(sessionEndBeats, playheadExtent);
        minimapModel.setTotalDurationBeats(duration);
        applyFittedZoom();
        if (duration < previousDuration) {
            scrollPosition.setMaxHorizontalBeats(maxScrollX());
        }
        updateBounds();
        notifyChanged();
    }

    private void applyFittedZoom() {
        if (fittingWidth && viewportWidth > 0) {
            horizontalZoom.setLevel(fitLevel());
        }
    }

    private void updateBounds() {
        scrollPosition.setViewportBounds(maxScrollX(), maxScrollY());
    }

    private void clampAfterRowShrink(double previousHeight) {
        if (getContentHeight() < previousHeight) {
            scrollPosition.setMaxVerticalPixels(maxScrollY());
        }
    }

    private double maxScrollX() {
        return fittingWidth ? 0 : Math.max(0, minimapModel.getTotalDurationBeats() - getVisibleBeats());
    }

    private double maxScrollY() {
        return Math.max(0, getContentHeight() - viewportHeight);
    }

    private void notifyChanged() {
        listeners.forEach(Runnable::run);
    }
}
