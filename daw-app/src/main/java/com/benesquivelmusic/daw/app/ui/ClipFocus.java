package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.track.Track;

import java.util.Objects;

/**
 * The most recently selected clip of the arrangement's selection, as the
 * Editor's Audio Waveform panel reads it: an audio clip with its track, a
 * MIDI clip (which the panel does not show), or nothing.
 */
public sealed interface ClipFocus {

    /** Nothing is selected. */
    ClipFocus NONE = new Nothing();

    /** No clip is selected. */
    record Nothing() implements ClipFocus {
    }

    /**
     * The most recently selected clip is a MIDI clip.
     *
     * @param track the track that holds it
     */
    record Midi(Track track) implements ClipFocus {
        public Midi {
            Objects.requireNonNull(track, "track must not be null");
        }
    }

    /**
     * The most recently selected clip is an audio clip.
     *
     * @param track the track that holds it
     * @param clip  the clip
     */
    record Audio(Track track, AudioClip clip) implements ClipFocus {
        public Audio {
            Objects.requireNonNull(track, "track must not be null");
            Objects.requireNonNull(clip, "clip must not be null");
        }
    }
}
