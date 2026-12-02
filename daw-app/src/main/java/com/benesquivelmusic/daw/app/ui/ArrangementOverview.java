package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.automation.AutomationData;
import com.benesquivelmusic.daw.core.automation.AutomationLane;
import com.benesquivelmusic.daw.core.automation.AutomationPoint;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.track.Track;

import java.util.Collection;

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
        double end = visit(track, null);
        AutomationData automation = track.getAutomationData();
        end = Math.max(end, lastAutomationBeat(automation.getLanes().values()));
        end = Math.max(end, lastAutomationBeat(automation.getPluginLanes().values()));
        return Math.max(end, lastAutomationBeat(automation.getObjectLanes().values()));
    }

    private static double lastAutomationBeat(Collection<AutomationLane> lanes) {
        double end = 0;
        for (AutomationLane lane : lanes) {
            // Points are sorted by time. Older sessions may contain non-finite timestamps.
            for (AutomationPoint point : lane.getPoints().reversed()) {
                double beat = point.getTimeInBeats();
                if (Double.isFinite(beat)) {
                    end = Math.max(end, beat);
                    break;
                }
            }
        }
        return end;
    }

    private static double span(double start, double end, SpanConsumer painter) {
        if (painter != null) painter.accept(start, end);
        return end;
    }
}
