package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.GroupMoveClipsAction;
import com.benesquivelmusic.daw.core.clip.LockedClipException;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Where a pointer clip drag puts its clips. The ghost shown while the
 * pointer moves and the commit at the release are both computed by
 * {@link #compute}, so the clips land where the ghost was.
 *
 * @param grabbed          the clip the pointer holds
 * @param outcome          whether the drop is allowed, and if not why
 * @param reason           the status-bar text of a refused drop; empty when valid
 * @param pointerTrack     the track under the pointer, or {@code null} below the last lane
 * @param pointerTrackIndex its index, or {@code -1}
 * @param snappedStart     the grabbed clip's snapped start before any group clamp
 * @param beatDelta        {@code snappedStart} minus the grabbed clip's start
 * @param trackDelta       the pointer's track index minus the grabbed clip's
 * @param moves            whether the release changes anything (a click does not)
 * @param placements       every dragged clip with its destination track and start;
 *                         empty below the last lane
 */
record ClipDragDestination(AudioClip grabbed,
                           Outcome outcome,
                           String reason,
                           Track pointerTrack,
                           int pointerTrackIndex,
                           double snappedStart,
                           double beatDelta,
                           int trackDelta,
                           boolean moves,
                           List<GroupMoveClipsAction.Destination> placements) {

    static final String WRONG_TRACK_TYPE = "Audio clips can only be moved to audio tracks.";
    static final String NO_LANE = "Drop the clip on a track lane to move it.";

    /** Below this many beats a same-track release is a click, not a move. */
    private static final double MOVE_EPSILON_BEATS = 0.001;

    enum Outcome { VALID, NO_LANE, WRONG_TRACK_TYPE, LOCKED }

    ClipDragDestination {
        placements = List.copyOf(placements);
    }

    /**
     * What the press fixed for the whole gesture.
     *
     * @param clip             the grabbed clip
     * @param sourceTrack      its track
     * @param sourceTrackIndex its track's index at the press
     * @param grabOffsetBeats  the press beat minus the clip's start
     * @param group            whether every selected clip moves with it
     * @param selection        the selected clips (used for a group drag)
     */
    record Gesture(AudioClip clip, Track sourceTrack, int sourceTrackIndex, double grabOffsetBeats,
                   boolean group, List<ClipboardEntry> selection) {
        Gesture {
            Objects.requireNonNull(clip, "clip must not be null");
            Objects.requireNonNull(sourceTrack, "sourceTrack must not be null");
            selection = List.copyOf(selection);
        }

        /** The clips a release moves: the selection for a group, else the grabbed clip. */
        List<Map.Entry<Track, AudioClip>> entries() {
            List<Map.Entry<Track, AudioClip>> entries = new ArrayList<>();
            if (group) {
                for (ClipboardEntry entry : selection) {
                    entries.add(Map.entry(entry.sourceTrack(), entry.clip()));
                }
            } else {
                entries.add(Map.entry(sourceTrack, clip));
            }
            return entries;
        }
    }

    boolean valid() {
        return outcome == Outcome.VALID;
    }

    /** Where the grabbed clip starts: after the group clamp for a group, else {@link #snappedStart}. */
    double grabbedStart() {
        for (GroupMoveClipsAction.Destination placement : placements) {
            if (placement.clip() == grabbed) {
                return placement.startBeat();
            }
        }
        return snappedStart;
    }

    /** Where the grabbed clip lands, or {@code null} below the last lane. */
    Track grabbedTarget() {
        for (GroupMoveClipsAction.Destination placement : placements) {
            if (placement.clip() == grabbed) {
                return placement.targetTrack();
            }
        }
        return null;
    }

    /**
     * Computes the destination of a drag whose pointer is at
     * {@code pointerBeat} over track {@code pointerTrackIndex} ({@code -1}
     * below the last lane). The arithmetic is the release's: the grabbed
     * clip's start is {@code snap(max(0, pointerBeat - grabOffset))}; a group
     * moves as {@link GroupMoveClipsAction#destinations} places it. A clip may
     * land on an AUDIO track or on a track of its source track's type (ruling
     * B1); one clip that may not makes the whole drag a no-drop.
     *
     * <p>While the pointer is within the click slop of the press, every clip
     * stays where it is: a click never snaps or moves a clip, even a locked
     * one.</p>
     *
     * @param withinClickSlop whether the pointer is within
     *                        {@link ClipInteractionController#CLICK_SLOP_PX}
     *                        of the press on both axes
     */
    static ClipDragDestination compute(Gesture gesture, double pointerBeat, int pointerTrackIndex,
                                       boolean withinClickSlop, List<Track> tracks, DragSnap snap) {
        AudioClip grabbed = gesture.clip();
        if (withinClickSlop) {
            return stayingPut(gesture);
        }
        double snappedStart = snap.snap(Math.max(0.0, pointerBeat - gesture.grabOffsetBeats()));
        double beatDelta = snappedStart - grabbed.getStartBeat();
        if (pointerTrackIndex < 0 || pointerTrackIndex >= tracks.size()) {
            return new ClipDragDestination(grabbed, Outcome.NO_LANE, NO_LANE, null, -1,
                    snappedStart, beatDelta, 0, false, List.of());
        }
        Track pointerTrack = tracks.get(pointerTrackIndex);
        int trackDelta = pointerTrackIndex - gesture.sourceTrackIndex();
        List<Map.Entry<Track, AudioClip>> entries = gesture.entries();
        List<GroupMoveClipsAction.Destination> placements;
        boolean moves;
        if (gesture.group()) {
            placements = entries.isEmpty() ? List.of()
                    : GroupMoveClipsAction.destinations(entries, beatDelta, trackDelta, tracks);
            moves = !entries.isEmpty() && (Math.abs(beatDelta) > MOVE_EPSILON_BEATS || trackDelta != 0);
        } else {
            placements = List.of(new GroupMoveClipsAction.Destination(
                    gesture.sourceTrack(), grabbed, pointerTrack, snappedStart));
            moves = pointerTrack != gesture.sourceTrack() || Math.abs(beatDelta) > MOVE_EPSILON_BEATS;
        }

        Outcome outcome = Outcome.VALID;
        String reason = "";
        int locked = moves ? lockedCount(entries) : 0;
        if (locked > 0) {
            outcome = Outcome.LOCKED;
            reason = new LockedClipException("Move", locked).getMessage();
        } else if (!placements.stream().allMatch(ClipDragDestination::trackAccepts)) {
            outcome = Outcome.WRONG_TRACK_TYPE;
            reason = WRONG_TRACK_TYPE;
        }
        return new ClipDragDestination(grabbed, outcome, reason, pointerTrack, pointerTrackIndex,
                snappedStart, beatDelta, trackDelta, moves, placements);
    }

    private static ClipDragDestination stayingPut(Gesture gesture) {
        List<GroupMoveClipsAction.Destination> placements = new ArrayList<>();
        for (Map.Entry<Track, AudioClip> entry : gesture.entries()) {
            placements.add(new GroupMoveClipsAction.Destination(
                    entry.getKey(), entry.getValue(), entry.getKey(), entry.getValue().getStartBeat()));
        }
        return new ClipDragDestination(gesture.clip(), Outcome.VALID, "", gesture.sourceTrack(),
                gesture.sourceTrackIndex(), gesture.clip().getStartBeat(), 0.0, 0, false, placements);
    }

    private static boolean trackAccepts(GroupMoveClipsAction.Destination placement) {
        TrackType target = placement.targetTrack().getType();
        return target == TrackType.AUDIO || target == placement.sourceTrack().getType();
    }

    private static int lockedCount(List<Map.Entry<Track, AudioClip>> entries) {
        int count = 0;
        for (Map.Entry<Track, AudioClip> entry : entries) {
            if (entry.getValue().isLocked()) {
                count++;
            }
        }
        return count;
    }
}
