package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.track.Track;

/** Beat ranges shared by the full-session overview and the navigation extent. */
final class ArrangementOverview {
    interface SpanConsumer {
        void accept(double start, double end);
    }

    private ArrangementOverview() {}

    static double visit(Track track, SpanConsumer painter) {
        double end = 0;
        for (AudioClip clip : track.getClips()) {
            end = Math.max(end, span(clip.getStartBeat(), clip.getEndBeat(), painter));
        }
        for (TakeLane lane : track.getTakeComping().getTakeLanes()) {
            for (AudioClip clip : lane.getClips()) {
                end = Math.max(end, span(clip.getStartBeat(), clip.getEndBeat(), painter));
            }
        }
        ClipMidiPreviewRenderer.PreviewBounds midi = ClipMidiPreviewRenderer.computeBounds(track.getMidiClip().getNotes());
        if (midi != null) {
            end = Math.max(end, span(midi.startBeat(), midi.startBeat() + midi.durationBeats(), painter));
        }
        return end;
    }

    static double endBeat(Track track) {
        return visit(track, null);
    }

    private static double span(double start, double end, SpanConsumer painter) {
        if (painter != null) painter.accept(start, end);
        return end;
    }
}
