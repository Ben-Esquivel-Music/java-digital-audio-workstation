package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.display.WaveformDisplay;
import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.app.ui.peaks.PeakWindow;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipSourceFrames;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.sdk.visualization.WaveformData;
import javafx.beans.value.ChangeListener;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Feeds the Editor's Audio Waveform panel from the arrangement's focused
 * clip (342-R7): the clip's own source window, read from the window's
 * shared {@link PeakCache} at the panel's width, at the frames per beat
 * playback reads ({@link ClipSourceFrames}); the arrangement's Loading or
 * Offline word for a clip without audio; and the playhead cursor while the
 * playhead is inside the clip.
 *
 * <p>The feed pulls: every {@link #refresh()} re-reads the focus, the clip's
 * current buffer and the cache, so a peak result that lands for a clip or a
 * buffer the panel no longer shows is never drawn. FX thread only.</p>
 */
final class EditorWaveformFeed {

    /**
     * What the feed reads.
     *
     * @param editor         the session's Editor
     * @param focus          the arrangement's focused clip
     * @param tracks         the live project's tracks, as the arrangement shows them
     * @param peaks          the window's peak cache
     * @param playbackRateHz the live playback rate
     * @param tempoBpm       the transport tempo
     * @param playheadBeat   the transport playhead, in beats
     * @param audioStates    what a clip's body shows (Loading, Offline, ...)
     */
    record Sources(EditorView editor,
                   Supplier<ClipFocus> focus,
                   Supplier<List<Track>> tracks,
                   PeakCache peaks,
                   DoubleSupplier playbackRateHz,
                   DoubleSupplier tempoBpm,
                   DoubleSupplier playheadBeat,
                   Function<AudioClip, ClipAudioState> audioStates) {
        Sources {
            Objects.requireNonNull(editor, "editor must not be null");
            Objects.requireNonNull(focus, "focus must not be null");
            Objects.requireNonNull(tracks, "tracks must not be null");
            Objects.requireNonNull(peaks, "peaks must not be null");
            Objects.requireNonNull(playbackRateHz, "playbackRateHz must not be null");
            Objects.requireNonNull(tempoBpm, "tempoBpm must not be null");
            Objects.requireNonNull(playheadBeat, "playheadBeat must not be null");
            Objects.requireNonNull(audioStates, "audioStates must not be null");
        }
    }

    /**
     * What the feed last installed; it counts as shown only while the
     * display still holds {@code installed}, since the panel can be cleared
     * behind the feed. Arrays compare by identity, and the window by its
     * pyramid, bounds and edge details, so an edge detail that lands redraws
     * the panel.
     */
    private record Fed(AudioClip clip, float[][] audio, PeakWindow peaks, int columns) {
    }

    private final Sources sources;
    private final Runnable removeDrainListener;
    private final ChangeListener<Number> widthListener;
    private Fed fed;
    /**
     * The picture installed for {@link #fed}: the panel clears itself when
     * another clip is shown, so {@code fed} counts as shown only while the
     * display still holds this very object (342-R51).
     */
    private WaveformData installed;

    EditorWaveformFeed(Sources sources) {
        this.sources = Objects.requireNonNull(sources, "sources must not be null");
        this.removeDrainListener = sources.peaks().addDrainListener(this::refresh);
        this.widthListener = (_, _, _) -> refresh();
        display().widthProperty().addListener(widthListener);
    }

    /**
     * Shows the focused clip as it is now: re-run on a selection change, an
     * edit, undo or redo, audio arriving, a tempo or rate change, a cache
     * drain and a width change.
     */
    void refresh() {
        ClipFocus focus = onTheTrackHoldingItNow(sources.focus().get());
        sources.editor().showClipFocus(focus);
        if (focus instanceof ClipFocus.Audio(Track _, AudioClip clip)) {
            feed(clip);
        } else {
            fed = null;
            installed = null;
        }
        syncCursor();
    }

    /** Shows the cursor while the playhead is inside the shown clip, and hides it elsewhere. */
    void syncCursor() {
        AudioClip clip = sources.editor().getShownAudioClip();
        if (fed == null || clip == null || fed.clip() != clip) {
            display().hideCursor();
            return;
        }
        double beat = sources.playheadBeat().getAsDouble();
        double start = clip.getStartBeat();
        double duration = clip.getDurationBeats();
        if (duration > 0 && beat >= start && beat < start + duration) {
            display().showCursorAt((beat - start) / duration);
        } else {
            display().hideCursor();
        }
    }

    /** Detaches the feed from the cache and the panel. */
    void dispose() {
        removeDrainListener.run();
        display().widthProperty().removeListener(widthListener);
    }

    /**
     * The focused audio clip on the project track that holds it now, or
     * {@link ClipFocus#NONE} when no project track does. The track recorded
     * at selection time is not used: a cross-track move, or the undo of one,
     * leaves it stale, and a removed track still lists its clips.
     */
    private ClipFocus onTheTrackHoldingItNow(ClipFocus focus) {
        if (!(focus instanceof ClipFocus.Audio(Track _, AudioClip clip))) {
            return focus;
        }
        for (Track track : sources.tracks().get()) {
            if (track.getClips().contains(clip)) {
                return new ClipFocus.Audio(track, clip);
            }
        }
        return ClipFocus.NONE;
    }

    private void feed(AudioClip clip) {
        AudioEditorView panel = sources.editor().getAudioEditorView();
        float[][] audio = clip.getAudioData();
        if (audio == null) {
            clearWaveform();
            panel.showClipStatus(placeholderWord(sources.audioStates().apply(clip)));
            return;
        }
        panel.showClipStatus(null);
        int columns = (int) Math.floor(display().getWidth());
        if (columns < 1) {
            return;
        }
        ClipSourceFrames.FrameRange range = ClipSourceFrames.rawFrameRange(
                clip, sources.playbackRateHz().getAsDouble(), sources.tempoBpm().getAsDouble());
        Optional<PeakWindow> peaks = sources.peaks().window(audio, range.first(), range.lastExclusive());
        if (peaks.isEmpty() || peaks.get().isEmpty()) {
            // 342-R4: pending or failed peaks show the plain panel, never a word.
            clearWaveform();
            return;
        }
        Fed next = new Fed(clip, audio, peaks.get(), columns);
        if (next.equals(fed) && display().getWaveformData() == installed) {
            return;
        }
        installed = peaks.get().waveform(columns);
        display().setWaveformData(installed);
        fed = next;
    }

    private void clearWaveform() {
        if (fed != null) {
            display().setWaveformData(null);
            fed = null;
            installed = null;
        }
    }

    private static String placeholderWord(ClipAudioState state) {
        return switch (state) {
            case LOADING -> ProjectAudioText.text("clipPlaceholder.loading");
            case OFFLINE -> ProjectAudioText.text("clipPlaceholder.offline");
            case LOADED, NO_SOURCE -> null;
        };
    }

    private WaveformDisplay display() {
        return sources.editor().getWaveformDisplay();
    }
}
