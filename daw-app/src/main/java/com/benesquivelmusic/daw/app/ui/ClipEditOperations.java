package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.track.Track;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure clip-editing operations used by the track context menu.
 *
 * <p>Each operation mutates a {@link Track}'s clip list and returns a
 * {@link Result} that captures the removed and added clips so the caller
 * can build an {@link com.benesquivelmusic.daw.core.undo.UndoableAction}.</p>
 *
 * <p>This class is intentionally free of JavaFX dependencies so that the
 * editing logic can be unit-tested without the toolkit.</p>
 */
final class ClipEditOperations {

    private ClipEditOperations() { /* utility class */ }

    /**
     * The result of a clip-editing operation, capturing the clips that were
     * removed from and added to the track so the operation can be undone and
     * redone, and for each added clip, at the same index, the clip it was
     * made from: for a remnant or a trimmed copy the removed clip it was cut
     * from, for a pasted copy the clip it duplicates.
     */
    record Result(List<AudioClip> removedClips, List<AudioClip> addedClips, List<AudioClip> addedOrigins) {
        Result {
            removedClips = List.copyOf(removedClips);
            addedClips = List.copyOf(addedClips);
            addedOrigins = List.copyOf(addedOrigins);
            if (addedOrigins.size() != addedClips.size()) {
                throw new IllegalArgumentException("one origin per added clip: "
                        + addedOrigins.size() + " origins for " + addedClips.size() + " added clips");
            }
        }

        /**
         * Reverses the operation: removes added clips and restores removed
         * clips — except comp output a recompile has replaced since, which
         * {@link Track#addClip} refuses, so a swipe or an audition between
         * the edit and its undo cannot leave the comp playing twice.
         */
        void undo(Track track) {
            for (AudioClip clip : addedClips) track.removeClip(clip);
            for (AudioClip clip : removedClips) track.addClip(clip);
        }

        /**
         * Applies the operation again with the clips it made the first time,
         * so an edit redone after it still lands on clips that play. Each
         * added clip first {@linkplain AudioClip#takeSourceFrom takes the
         * source} of the clip it was made from as that clip is now, so a
         * relink while the operation was undone reaches it too. Changes
         * nothing when a clip it removed is no longer on the track — a
         * recompile between the undo and the redo replaced it.
         *
         * @return whether the operation was applied again
         */
        boolean redo(Track track) {
            for (AudioClip clip : removedClips) {
                if (!track.getClips().contains(clip)) {
                    return false;
                }
            }
            for (AudioClip clip : removedClips) track.removeClip(clip);
            for (int i = 0; i < addedClips.size(); i++) {
                AudioClip clip = addedClips.get(i);
                clip.takeSourceFrom(addedOrigins.get(i));
                track.addClip(clip);
            }
            return true;
        }
    }

    /**
     * The result of a trim operation, capturing the original clip state so
     * the operation can be undone by restoring each clip's properties.
     */
    record TrimResult(List<AudioClip> trimmedClips, List<double[]> savedState) {
        TrimResult {
            trimmedClips = List.copyOf(trimmedClips);
            savedState = List.copyOf(savedState);
        }

        /** Reverses the trim by restoring saved start, duration, and sourceOffset. */
        void undo() {
            for (int i = 0; i < trimmedClips.size(); i++) {
                AudioClip clip = trimmedClips.get(i);
                double[] saved = savedState.get(i);
                clip.setStartBeat(saved[0]);
                clip.setDurationBeats(saved[1]);
                clip.setSourceOffsetBeats(saved[2]);
            }
        }
    }

    /**
     * Pastes the given clips at the specified playhead position on the target
     * track, splitting and removing any existing clips that overlap the pasted
     * region.
     *
     * <p>The overlap removal is computed once against a snapshot of the track's
     * pre-existing clips, so multiple clipboard entries do not interfere with
     * each other.</p>
     *
     * <p>The pieces of an overlapped clip left either side of the paste are
     * {@linkplain AudioClip#trimmedCopy trimmed copies}, so a remnant of comp
     * output stays comp output; the pasted clips are
     * {@linkplain AudioClip#duplicate() duplicates}, user clips that no
     * recompile removes.</p>
     *
     * @param track     the target track
     * @param clipsToPaste the clipboard clips to paste (originals — they will be duplicated)
     * @param playhead  the beat position at which to paste
     * @return a {@link Result} for undo support
     */
    static Result pasteOver(Track track, List<AudioClip> clipsToPaste, double playhead) {
        Objects.requireNonNull(track, "track must not be null");
        Objects.requireNonNull(clipsToPaste, "clipsToPaste must not be null");

        List<AudioClip> removedClips = new ArrayList<>();
        List<AudioClip> addedClips = new ArrayList<>();
        List<AudioClip> addedOrigins = new ArrayList<>();

        // Compute the combined paste span across all entries
        double pasteEnd = playhead;
        List<AudioClip> pastedDuplicates = new ArrayList<>();
        for (AudioClip original : clipsToPaste) {
            AudioClip pasted = original.duplicate();
            pasted.setStartBeat(playhead);
            pasteEnd = Math.max(pasteEnd, playhead + pasted.getDurationBeats());
            pastedDuplicates.add(pasted);
        }

        // Snapshot existing clips and split/remove overlaps once
        for (AudioClip clip : new ArrayList<>(track.getClips())) {
            double clipStart = clip.getStartBeat();
            double clipEnd = clip.getEndBeat();
            if (clipStart < pasteEnd && clipEnd > playhead) {
                track.removeClip(clip);
                removedClips.add(clip);
                if (clipStart < playhead) {
                    AudioClip before = clip.trimmedCopy(clipStart, playhead);
                    track.addClip(before);
                    addedClips.add(before);
                    addedOrigins.add(clip);
                }
                if (clipEnd > pasteEnd) {
                    AudioClip after = clip.trimmedCopy(pasteEnd, clipEnd);
                    track.addClip(after);
                    addedClips.add(after);
                    addedOrigins.add(clip);
                }
            }
        }

        // Add all pasted clips
        for (int i = 0; i < pastedDuplicates.size(); i++) {
            AudioClip pasted = pastedDuplicates.get(i);
            track.addClip(pasted);
            addedClips.add(pasted);
            addedOrigins.add(clipsToPaste.get(i));
        }

        return new Result(removedClips, addedClips, addedOrigins);
    }

    /**
     * Trims all clips on the track that overlap the selection range so that
     * they fit within the selection boundaries.
     *
     * <p>Clips fully inside the selection are unchanged. Clips that extend
     * beyond the selection have their start, duration, and source offset
     * adjusted in place.</p>
     *
     * @param track    the target track
     * @param selStart the selection start beat
     * @param selEnd   the selection end beat
     * @return a {@link TrimResult} for undo support, or {@code null} if no
     *         clips overlapped the selection
     */
    static TrimResult trimToSelection(Track track, double selStart, double selEnd) {
        Objects.requireNonNull(track, "track must not be null");

        List<AudioClip> clipsToTrim = new ArrayList<>();
        for (AudioClip clip : track.getClips()) {
            if (clip.getStartBeat() < selEnd && clip.getEndBeat() > selStart) {
                clipsToTrim.add(clip);
            }
        }
        if (clipsToTrim.isEmpty()) {
            return null;
        }

        List<double[]> savedState = new ArrayList<>();
        for (AudioClip clip : clipsToTrim) {
            savedState.add(new double[]{
                    clip.getStartBeat(), clip.getDurationBeats(), clip.getSourceOffsetBeats()});
        }

        for (AudioClip clip : clipsToTrim) {
            double newStart = Math.max(clip.getStartBeat(), selStart);
            double newEnd = Math.min(clip.getEndBeat(), selEnd);
            if (newEnd > newStart) {
                double offsetDelta = newStart - clip.getStartBeat();
                clip.setSourceOffsetBeats(clip.getSourceOffsetBeats() + offsetDelta);
                clip.setStartBeat(newStart);
                clip.setDurationBeats(newEnd - newStart);
            }
        }

        return new TrimResult(clipsToTrim, savedState);
    }

    /**
     * Crops the track to the selection range, removing clips entirely outside
     * the selection and trimming clips that partially overlap.
     *
     * <p>Clips fully inside the selection are left untouched. Clips that
     * extend beyond the selection are replaced with
     * {@linkplain AudioClip#trimmedCopy trimmed copies}, which stay comp
     * output when the clip was. Clips entirely outside are removed.</p>
     *
     * @param track    the target track
     * @param selStart the selection start beat
     * @param selEnd   the selection end beat
     * @return a {@link Result} for undo support
     */
    static Result crop(Track track, double selStart, double selEnd) {
        Objects.requireNonNull(track, "track must not be null");

        List<AudioClip> removedClips = new ArrayList<>();
        List<AudioClip> addedClips = new ArrayList<>();
        List<AudioClip> addedOrigins = new ArrayList<>();

        for (AudioClip clip : new ArrayList<>(track.getClips())) {
            double clipStart = clip.getStartBeat();
            double clipEnd = clip.getEndBeat();
            if (clipEnd <= selStart || clipStart >= selEnd) {
                // Completely outside — remove
                track.removeClip(clip);
                removedClips.add(clip);
            } else if (clipStart < selStart || clipEnd > selEnd) {
                // Partially inside — replace with trimmed copy
                double newStart = Math.max(clipStart, selStart);
                double newEnd = Math.min(clipEnd, selEnd);
                AudioClip trimmed = clip.trimmedCopy(newStart, newEnd);
                track.removeClip(clip);
                removedClips.add(clip);
                track.addClip(trimmed);
                addedClips.add(trimmed);
                addedOrigins.add(clip);
            }
            // Fully inside — keep as-is
        }

        return new Result(removedClips, addedClips, addedOrigins);
    }
}
