package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.drag.DragSourceKind;
import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;
import com.benesquivelmusic.daw.app.ui.drag.DragVisualState;
import com.benesquivelmusic.daw.app.ui.drag.DropTargetKind;
import com.benesquivelmusic.daw.app.ui.motion.MotionManager;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.GroupMoveClipsAction;
import com.benesquivelmusic.daw.core.track.Track;

import javafx.scene.Cursor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Draws a pointer clip drag on the {@link ArrangementDragLayer} from what the
 * shared {@link DragVisualAdvisor} says: one ghost per dragged clip at its
 * destination, the lane under the pointer, the snap line, and the no-drop
 * cursor; Esc slides the ghosts back. Feedback is shown only for a drag this
 * presenter began on the advisor; without an advisor or a layer the gesture
 * works without it.
 */
final class ClipDragFeedback {

    private static final double ADVISOR_GHOST_WIDTH = 80;
    private static final double ADVISOR_GHOST_HEIGHT = 24;

    private final ArrangementCanvas canvas;
    private final Supplier<List<Track>> tracks;
    private final List<AudioClip> ghostClips = new ArrayList<>();
    private DragVisualAdvisor advisor;
    private ArrangementDragLayer layer;
    private boolean ownsAdvisorDrag;
    private Cursor cursorBeforeNoDrop;
    private boolean noDropShown;

    ClipDragFeedback(ArrangementCanvas canvas, Supplier<List<Track>> tracks) {
        this.canvas = Objects.requireNonNull(canvas, "canvas must not be null");
        this.tracks = Objects.requireNonNull(tracks, "tracks must not be null");
    }

    void setAdvisor(DragVisualAdvisor advisor) {
        this.advisor = advisor;
    }

    DragVisualAdvisor advisor() {
        return advisor;
    }

    void setLayer(ArrangementDragLayer layer) {
        this.layer = layer;
    }

    /** The press on a clip: the drag begins on the advisor when it is idle (a click too; it shows nothing). */
    void begin(AudioClip clip, double screenX, double screenY) {
        ownsAdvisorDrag = false;
        if (advisor == null || advisor.state() != DragVisualAdvisor.State.IDLE) {
            return;
        }
        advisor.beginDrag(DragSourceKind.CLIP, nameOf(clip), screenX, screenY,
                ADVISOR_GHOST_WIDTH, ADVISOR_GHOST_HEIGHT);
        ownsAdvisorDrag = true;
    }

    /**
     * A pointer move to canvas y {@code pointerY}: tells the advisor the
     * target (a track lane when the drop is allowed, none when it is not;
     * never a modifier, ruling B2) and draws what it answers.
     */
    void show(ClipDragDestination destination, DragSnap snap, double pointerY) {
        if (!ownsAdvisorDrag || advisor.state() != DragVisualAdvisor.State.DRAGGING) {
            return;
        }
        advisor.update(destination.valid() ? DropTargetKind.TRACK_LANE : DropTargetKind.NONE,
                xAtBeat(destination.grabbedStart()), snap.label(), Set.of());
        showNoDropCursor(!destination.valid());
        DragVisualState state = advisor.currentVisualState().orElse(null);
        if (state == null || layer == null) {
            return;
        }
        List<ArrangementDragLayer.Ghost> ghosts = new ArrayList<>();
        ghostClips.clear();
        if (destination.placements().isEmpty()) {
            AudioClip grabbed = destination.grabbed();
            double height = canvas.getTrackHeight();
            ghosts.add(new ArrangementDragLayer.Ghost(new ArrangementDragLayer.Box(
                    xAtBeat(destination.snappedStart()), pointerY - height / 2, widthOf(grabbed), height),
                    state.ghost().label(), false));
            ghostClips.add(grabbed);
        }
        for (GroupMoveClipsAction.Destination placement : destination.placements()) {
            int targetIndex = tracks.get().indexOf(placement.targetTrack());
            if (targetIndex < 0) {
                continue;
            }
            ArrangementDragLayer.Box lane = layer.mainLane(targetIndex);
            String label = placement.clip() == destination.grabbed()
                    ? state.ghost().label() : nameOf(placement.clip());
            ghosts.add(new ArrangementDragLayer.Ghost(new ArrangementDragLayer.Box(
                    xAtBeat(placement.startBeat()), lane.y(), widthOf(placement.clip()), lane.height()),
                    label, false));
            ghostClips.add(placement.clip());
        }
        ArrangementDragLayer.Box lane = state.highlight().valid()
                ? layer.mainLane(destination.pointerTrackIndex()) : null;
        double lineX = state.snap().visible() ? state.snap().snappedXPx() : Double.NaN;
        layer.render(new ArrangementDragLayer.Frame(ghosts, state.ghost().opacity(), lane, lineX,
                state.snap().snapValueLabel()));
    }

    /** A release that landed (or a click): the advisor commits and the layer is cleared. */
    void commit() {
        restoreCursor();
        ghostClips.clear();
        if (layer != null) {
            layer.clear();
        }
        if (ownsAdvisorDrag && advisor.state() == DragVisualAdvisor.State.DRAGGING) {
            advisor.commit();
        }
        ownsAdvisorDrag = false;
    }

    /**
     * Esc, or a release that changed nothing: the snap line, the highlight and
     * the cursor clear at once, and the ghosts slide back to where their clips
     * are drawn over the advisor's revert time (ruling B6), or vanish at once
     * under Reduce Motion.
     */
    void revert() {
        restoreCursor();
        List<AudioClip> clips = List.copyOf(ghostClips);
        ghostClips.clear();
        boolean owned = ownsAdvisorDrag;
        ownsAdvisorDrag = false;
        if (!owned || advisor.state() != DragVisualAdvisor.State.DRAGGING) {
            clearLayer();
            return;
        }
        DragVisualAdvisor.CancelRevert revert = advisor.cancel();
        if (layer == null || !layer.isShowing() || !MotionManager.getDefault().isAnimationAllowed()) {
            clearLayer();
            advisor.revertCompleted();
            return;
        }
        List<ArrangementDragLayer.Box> origins = new ArrayList<>();
        for (AudioClip clip : clips) {
            origins.add(originOf(clip));
        }
        DragVisualAdvisor reverting = advisor;
        layer.slideGhostsTo(origins, revert.duration(), () -> {
            if (reverting.state() == DragVisualAdvisor.State.REVERTING) {
                reverting.revertCompleted();
            }
        });
    }

    /** A new press: a revert still sliding ends now, so the layer never shows two gestures. */
    void finishRevert() {
        if (layer != null) {
            layer.finishSlide();
        }
    }

    /** Where {@code clip} is drawn now: its start on its own track's main lane. */
    private ArrangementDragLayer.Box originOf(AudioClip clip) {
        List<Track> list = tracks.get();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getClips().contains(clip)) {
                ArrangementDragLayer.Box lane = layer.mainLane(i);
                return new ArrangementDragLayer.Box(xAtBeat(clip.getStartBeat()), lane.y(),
                        widthOf(clip), lane.height());
            }
        }
        return new ArrangementDragLayer.Box(xAtBeat(clip.getStartBeat()), 0, widthOf(clip), 0);
    }

    private double widthOf(AudioClip clip) {
        return clip.getDurationBeats() * canvas.getPixelsPerBeat();
    }

    private double xAtBeat(double beat) {
        return (beat - canvas.getScrollXBeats()) * canvas.getPixelsPerBeat();
    }

    private static String nameOf(AudioClip clip) {
        return clip.getName() == null || clip.getName().isEmpty() ? "clip" : clip.getName();
    }

    private void clearLayer() {
        if (layer != null) {
            layer.clear();
        }
    }

    private void showNoDropCursor(boolean noDrop) {
        if (noDrop && !noDropShown) {
            cursorBeforeNoDrop = canvas.getCursor();
            canvas.setCursor(RefusalCursor.get());
            noDropShown = true;
        } else if (!noDrop) {
            restoreCursor();
        }
    }

    private void restoreCursor() {
        if (noDropShown) {
            canvas.setCursor(cursorBeforeNoDrop);
            noDropShown = false;
            cursorBeforeNoDrop = null;
        }
    }
}
