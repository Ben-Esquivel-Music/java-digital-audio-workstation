package com.benesquivelmusic.daw.core.audioimport;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.track.Track;

import java.util.List;
import java.util.Objects;

/**
 * What placing one {@link DecodedAudioFile} in a project changed: every track
 * the placement created and every clip it added, in creation order.
 *
 * @param decoded       the placed audio
 * @param createdTracks the tracks the placement created; empty when every
 *                      clip went on the caller's target track
 * @param clips         every clip added, with the track it was added to
 */
public record AudioPlacement(DecodedAudioFile decoded, List<Track> createdTracks, List<Placed> clips) {

    public AudioPlacement {
        Objects.requireNonNull(decoded, "decoded must not be null");
        createdTracks = List.copyOf(Objects.requireNonNull(createdTracks, "createdTracks must not be null"));
        clips = List.copyOf(Objects.requireNonNull(clips, "clips must not be null"));
        if (clips.isEmpty()) {
            throw new IllegalArgumentException("clips must not be empty");
        }
    }

    /**
     * The first clip and its track, as a single-file import reports them.
     *
     * @return the result of the first clip
     */
    public AudioImportResult firstResult() {
        Placed first = clips.getFirst();
        return new AudioImportResult(first.track(), first.clip(), decoded.file(), decoded.converted());
    }

    /**
     * One clip the placement added, and the track it is on.
     *
     * @param track the track holding the clip
     * @param clip  the clip
     */
    public record Placed(Track track, AudioClip clip) {

        public Placed {
            Objects.requireNonNull(track, "track must not be null");
            Objects.requireNonNull(clip, "clip must not be null");
        }
    }
}
