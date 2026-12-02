package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.event.EventBusPublisher;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoableAction;
import com.benesquivelmusic.daw.sdk.event.ClipEvent;

import java.time.Instant;
import java.util.*;

/**
 * An undoable action that duplicates selected {@link AudioClip}s as a group.
 *
 * <p>Executing this action creates a duplicate of each selected clip and
 * places the duplicated group immediately after the rightmost end beat of
 * the original selection while preserving relative spacing and source-track
 * assignments. Undoing removes the duplicated clips; a redo puts back the
 * same duplicates, so a redone edit of one lands on the clip that plays.</p>
 */
public final class DuplicateClipsAction implements UndoableAction {

    private final List<Map.Entry<Track, AudioClip>> entries;
    private final List<Map.Entry<Track, AudioClip>> duplicatedEntries = new ArrayList<>();

    /**
     * Creates a new duplicate-clips action.
     *
     * @param entries the (track, clip) pairs to duplicate; the list is
     *                defensively copied and must not be empty
     * @throws NullPointerException     if {@code entries} is {@code null}
     * @throws IllegalArgumentException if {@code entries} is empty
     */
    public DuplicateClipsAction(List<Map.Entry<Track, AudioClip>> entries) {
        Objects.requireNonNull(entries, "entries must not be null");
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("entries must not be empty");
        }
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
    }

    @Override
    public String description() {
        return "Duplicate Clips";
    }

    @Override
    public void execute() {
        if (!duplicatedEntries.isEmpty()) {
            putBackDuplicates();
            return;
        }
        double earliestStartBeat = Double.MAX_VALUE;
        double rightmostEndBeat = Double.NEGATIVE_INFINITY;
        for (Map.Entry<Track, AudioClip> entry : entries) {
            AudioClip original = entry.getValue();
            earliestStartBeat = Math.min(earliestStartBeat, original.getStartBeat());
            rightmostEndBeat = Math.max(rightmostEndBeat, original.getEndBeat());
        }
        double groupShift = rightmostEndBeat - earliestStartBeat;

        for (Map.Entry<Track, AudioClip> entry : entries) {
            Track track = entry.getKey();
            AudioClip original = entry.getValue();
            AudioClip duplicate = original.duplicate();
            duplicate.setStartBeat(original.getStartBeat() + groupShift);
            track.addClip(duplicate);
            duplicatedEntries.add(Map.entry(track, duplicate));
            EventBusPublisher.publish(new ClipEvent.Added(
                    UUID.fromString(track.getId()),
                    UUID.fromString(duplicate.getId()),
                    Instant.now()));
        }
    }

    /** A redo: the same copies, each reading what its original reads now. */
    private void putBackDuplicates() {
        for (int i = 0; i < duplicatedEntries.size(); i++) {
            Track track = duplicatedEntries.get(i).getKey();
            AudioClip duplicate = duplicatedEntries.get(i).getValue();
            duplicate.takeSourceFrom(entries.get(i).getValue());
            track.addClip(duplicate);
            EventBusPublisher.publish(new ClipEvent.Added(
                    UUID.fromString(track.getId()),
                    UUID.fromString(duplicate.getId()),
                    Instant.now()));
        }
    }

    @Override
    public void undo() {
        for (int i = duplicatedEntries.size() - 1; i >= 0; i--) {
            Map.Entry<Track, AudioClip> entry = duplicatedEntries.get(i);
            Track t = entry.getKey();
            AudioClip c = entry.getValue();
            t.removeClip(c);
            EventBusPublisher.publish(new ClipEvent.Removed(
                    UUID.fromString(t.getId()),
                    UUID.fromString(c.getId()),
                    Instant.now()));
        }
    }
}
