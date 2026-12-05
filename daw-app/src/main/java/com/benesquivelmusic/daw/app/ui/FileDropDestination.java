package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;

import java.nio.file.Path;
import java.util.List;

/**
 * Where a drop of audio files on the arrangement puts them. The drag-over
 * chip and the drop both call {@link #compute}, so the files land at the
 * beat the chip showed.
 *
 * @param beat       the snapped beat every clip starts at
 * @param laneTrack  the AUDIO track under the pointer, which takes the first
 *                   file; {@code null} when every file gets a new track
 * @param laneIndex  its index, or {@code -1}
 * @param chipText   the chip's words (studio-engineer rulings, "Wording")
 */
record FileDropDestination(double beat, Track laneTrack, int laneIndex, String chipText) {

    /** The chip's words when the drag does not name its files until the drop. */
    static final String UNNAMED_FILES = "Audio files";

    /**
     * Computes the destination of a drop at {@code pointerBeat} over track
     * {@code trackIndex} ({@code -1} below the last lane).
     *
     * @param supported the supported files of the drop, in drop order; empty
     *                  with {@code namesKnown == false} when the drag does
     *                  not expose them yet
     */
    static FileDropDestination compute(List<Path> supported, boolean namesKnown, double pointerBeat,
                                       int trackIndex, List<Track> tracks, DragSnap snap) {
        double beat = snap.snap(Math.max(0.0, pointerBeat));
        Track lane = trackIndex >= 0 && trackIndex < tracks.size()
                && tracks.get(trackIndex).getType() == TrackType.AUDIO ? tracks.get(trackIndex) : null;
        return new FileDropDestination(beat, lane, lane == null ? -1 : trackIndex,
                chipText(supported, namesKnown, lane != null));
    }

    private static String chipText(List<Path> supported, boolean namesKnown, boolean overAudioLane) {
        if (!namesKnown || supported.isEmpty()) {
            return UNNAMED_FILES;
        }
        int count = supported.size();
        String first = String.valueOf(supported.getFirst().getFileName());
        if (overAudioLane) {
            return count == 1 ? first : first + " + " + (count - 1) + " on new tracks";
        }
        return count == 1 ? first + " — new track" : count + " files — new tracks";
    }
}
