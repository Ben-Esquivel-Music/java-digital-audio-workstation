package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.display.WaveformDisplay;
import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.audio.CrossTrackMoveAction;
import com.benesquivelmusic.daw.core.audio.SplitClipAction;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.visualization.WaveformData;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.benesquivelmusic.daw.app.ui.SaveFlowFixture.onFx;
import static com.benesquivelmusic.daw.app.ui.SaveFlowFixture.runOnFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The Editor's Audio Waveform panel shows the focused clip's own window and
 * its Trim acts on that clip alone (342-R7, R8).
 */
@ExtendWith(JavaFxToolkitExtension.class)
class EditorWaveformFeedTest {

    private static final double RATE = 48_000.0;
    private static final double TEMPO = 120.0;
    private static final int FRAMES_PER_BEAT = 24_000;
    private static final float LOUD = 0.8f;

    private final SelectionModel selection = new SelectionModel();
    private final List<Runnable> drains = new ArrayList<>();
    private final AtomicReference<Double> playhead = new AtomicReference<>(0.0);
    private final Track track = new Track("Drums", TrackType.AUDIO);

    /** Four beats: the first two silent, the last two loud. */
    private static float[][] silentThenLoud() {
        float[] samples = new float[4 * FRAMES_PER_BEAT];
        for (int frame = 2 * FRAMES_PER_BEAT; frame < samples.length; frame++) {
            samples[frame] = LOUD;
        }
        return new float[][] {samples};
    }

    private static AudioClip clip(String name, double start, double duration, double offset, float[][] audio) {
        AudioClip clip = new AudioClip(name, start, duration, null);
        clip.setSourceOffsetBeats(offset);
        clip.setAudioData(audio);
        return clip;
    }

    private EditorWaveformFeed feed(EditorView editor, Function<AudioClip, ClipAudioState> states) {
        return feed(editor, states, () -> List.of(track));
    }

    private EditorWaveformFeed feed(EditorView editor, Function<AudioClip, ClipAudioState> states,
                                    Supplier<List<Track>> tracks) {
        PeakCache peaks = new PeakCache(Runnable::run, drains::add);
        EditorWaveformFeed feed = new EditorWaveformFeed(new EditorWaveformFeed.Sources(
                editor, selection::getClipFocus, tracks, peaks, () -> RATE, () -> TEMPO, playhead::get, states));
        editor.getWaveformDisplay().resize(200, 80);
        return feed;
    }

    /** Re-feeds as the window does on a selection or history change, then lands the pending peaks. */
    private void refresh(EditorWaveformFeed feed) {
        feed.refresh();
        // A landed pyramid's refresh asks for the window edges' details: their drains come next.
        while (!drains.isEmpty()) {
            runDrains();
        }
    }

    /** Runs the drains posted so far, as one dispatcher pulse would. FX thread. */
    private void runDrains() {
        List<Runnable> pending = List.copyOf(drains);
        drains.clear();
        pending.forEach(Runnable::run);
    }

    private static float peakOf(WaveformData data) {
        float peak = 0f;
        for (float max : data.maxValues()) {
            peak = Math.max(peak, max);
        }
        return peak;
    }

    @Test
    void selectingAnAudioClipFeedsThePanelWithThatClipsOwnWindowAndNamesIt() throws Exception {
        float[][] audio = silentThenLoud();
        AudioClip quiet = clip("Quiet half", 0, 2, 0, audio);
        AudioClip loud = clip("Loud half", 2, 2, 2, audio);
        track.addClip(quiet);
        track.addClip(loud);
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged));

        runOnFx(() -> {
            selection.selectClip(track, quiet);
            refresh(feed);
        });
        WaveformData quietData = onFx(() -> editor.getWaveformDisplay().getWaveformData());
        assertThat(quietData).as("the panel is fed").isNotNull();
        assertThat(peakOf(quietData)).as("the silent window draws silence").isZero();
        assertThat(onFx(() -> editor.getAudioEditorView().getClipNameLabel().getText())).isEqualTo("Quiet half");

        runOnFx(() -> {
            selection.selectClip(track, loud);
            refresh(feed);
        });
        WaveformData loudData = onFx(() -> editor.getWaveformDisplay().getWaveformData());
        assertThat(peakOf(loudData)).as("the loud window of the same buffer draws its peaks").isEqualTo(LOUD);
        assertThat(onFx(() -> editor.getAudioEditorView().getClipNameLabel().getText())).isEqualTo("Loud half");
    }

    /**
     * 342-R51: selecting another clip clears the panel behind the feed; once
     * the panel is wide again the shown clip's window is drawn, not a blank.
     */
    @Test
    void aClipReselectedWhileThePanelWasCollapsedIsDrawnOnceThePanelIsWideAgain() throws Exception {
        float[][] audio = silentThenLoud();
        AudioClip loud = clip("Loud half", 2, 2, 2, audio);
        AudioClip quiet = clip("Quiet half", 0, 2, 0, audio);
        track.addClip(quiet);
        track.addClip(loud);
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged));
        WaveformDisplay display = editor.getWaveformDisplay();
        runOnFx(() -> {
            selection.selectClip(track, loud);
            refresh(feed);
        });
        float[] first = onFx(() -> display.getWaveformData().maxValues());

        runOnFx(() -> {
            display.resize(0, 80);
            selection.selectClip(track, quiet);
            refresh(feed);
            selection.selectClip(track, loud);
            refresh(feed);
            display.resize(200, 80);
            while (!drains.isEmpty()) {
                runDrains();
            }
        });

        WaveformData shown = onFx(display::getWaveformData);
        assertThat(shown).as("the panel draws the shown clip again").isNotNull();
        assertThat(shown.maxValues()).as("the loud clip's own window").containsExactly(first);
    }

    @Test
    void thePanelsFirstColumnNeverShowsTheFrameBeforeTheWindowAndShowsItsFirstFrameOnceSettled() throws Exception {
        // The window starts at frame 25 000, off the 64-frame grid.
        int first = 25_000;
        float[] samples = new float[4 * FRAMES_PER_BEAT];
        samples[first - 1] = 0.9f;
        samples[first] = LOUD;
        AudioClip hit = clip("Hit", 0, 2, first / (double) FRAMES_PER_BEAT, new float[][] {samples});
        track.addClip(hit);
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged));
        List<Float> firstColumns = new ArrayList<>();

        runOnFx(() -> {
            selection.selectClip(track, hit);
            feed.refresh();
            while (!drains.isEmpty()) {
                runDrains();
                WaveformData shown = editor.getWaveformDisplay().getWaveformData();
                if (shown != null) {
                    firstColumns.add(shown.maxValues()[0]);
                }
            }
        });

        assertThat(firstColumns).as("every picture the panel showed on the way").isNotEmpty()
                .allSatisfy(max -> assertThat(max).isLessThan(0.9f));
        assertThat(firstColumns.getLast()).as("settled: the window's first frame").isEqualTo(LOUD);
    }

    @Test
    void thePanelReWindowsAfterASplitAndItsUndoAndClearsWhenItsClipLeavesTheTrack() throws Exception {
        AudioClip whole = clip("Loop", 0, 4, 0, silentThenLoud());
        track.addClip(whole);
        UndoManager undo = new UndoManager();
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged));
        runOnFx(() -> {
            selection.selectClip(track, whole);
            refresh(feed);
        });
        float[] before = onFx(() -> editor.getWaveformDisplay().getWaveformData().maxValues());
        assertThat(before[before.length - 1]).isEqualTo(LOUD);

        SplitClipAction split = new SplitClipAction(track, whole, 2.0);
        runOnFx(() -> {
            undo.execute(split);
            refresh(feed);
        });
        assertThat(peakOf(onFx(() -> editor.getWaveformDisplay().getWaveformData())))
                .as("the first half now shows only its silent window").isZero();

        runOnFx(() -> {
            undo.undo();
            refresh(feed);
        });
        assertThat(onFx(() -> editor.getWaveformDisplay().getWaveformData().maxValues()))
                .as("the undo shows the whole clip again").containsExactly(before);

        runOnFx(() -> {
            undo.redo();
            selection.selectClip(track, track.getClips().getLast());
            refresh(feed);
            undo.undo();
            refresh(feed);
        });
        assertThat(onFx(editor::getShownAudioClip)).as("the second half left the track").isNull();
        assertThat(onFx(editor::getMode)).isEqualTo(EditorView.Mode.EMPTY);
    }

    @Test
    void aClipWithoutAudioShowsTheLoadingWordNotAnEmptyPanel() throws Exception {
        AudioClip pending = new AudioClip("Vocal", 0, 4, "audio/vocal.wav");
        track.addClip(pending);
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, _ -> ClipAudioState.LOADING));

        runOnFx(() -> {
            selection.selectClip(track, pending);
            refresh(feed);
        });

        assertThat(onFx(() -> editor.getAudioEditorView().getClipStatusLabel().isVisible())).isTrue();
        assertThat(onFx(() -> editor.getAudioEditorView().getClipStatusLabel().getText()))
                .isEqualTo(ProjectAudioText.text("clipPlaceholder.loading"));
        assertThat(onFx(() -> editor.getWaveformDisplay().getWaveformData())).isNull();
    }

    @Test
    void theCursorShowsOnlyWhileThePlayheadIsInsideTheClip() throws Exception {
        float[][] audio = silentThenLoud();
        AudioClip loud = clip("Loud half", 2, 2, 2, audio);
        track.addClip(loud);
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged));
        WaveformDisplay display = editor.getWaveformDisplay();
        runOnFx(() -> {
            selection.selectClip(track, loud);
            refresh(feed);
        });

        playhead.set(1.0);
        runOnFx(feed::syncCursor);
        assertThat(onFx(display::isCursorVisible)).as("before the clip").isFalse();

        playhead.set(3.0);
        runOnFx(feed::syncCursor);
        assertThat(onFx(display::isCursorVisible)).as("inside the clip").isTrue();
        assertThat(onFx(display::getCursorPosition)).isEqualTo(0.5);

        playhead.set(4.0);
        runOnFx(feed::syncCursor);
        assertThat(onFx(display::isCursorVisible)).as("at the clip's end").isFalse();
    }

    @Test
    void trimChangesOnlyTheShownClipAndItsUndoRestoresItAfterAnotherClipWasSplit() throws Exception {
        DawProject project = new DawProject("Trim", AudioFormat.CD_QUALITY);
        Track vox = project.createAudioTrack("Vox");
        AudioClip other = new AudioClip("Verse", 0, 4, null);
        AudioClip shown = new AudioClip("Chorus", 8, 4, null);
        vox.addClip(other);
        vox.addClip(shown);
        UndoManager undo = new UndoManager();
        List<String> notifications = new CopyOnWriteArrayList<>();
        EditorView editor = onFx(EditorView::new);
        runOnFx(() -> editor.showClipFocus(new ClipFocus.Audio(vox, shown)));
        ClipEditController controller = new ClipEditController(new ClipEditController.Deps(
                () -> project, () -> undo, new ClipboardManager(), selection,
                () -> { }, () -> { }, () -> { }, (text, icon) -> { },
                (level, message, undoCallback) -> notifications.add(message), (level, message) -> { },
                () -> editor, project::getRippleMode, () -> 1.0, () -> { }, () -> true,
                () -> project.getFormat().sampleRate()));

        runOnFx(controller::onEditorTrim);

        assertThat(shown.getStartBeat()).isGreaterThan(8.0);
        assertThat(shown.getDurationBeats()).isLessThan(4.0);
        assertThat(other.getStartBeat()).as("the other clip is untouched").isEqualTo(0.0);
        assertThat(other.getDurationBeats()).isEqualTo(4.0);
        assertThat(undo.undoSize()).isEqualTo(1);
        assertThat(notifications).singleElement().asString().contains("Chorus");

        new SplitClipAction(vox, other, 2.0).execute();
        List<AudioClip> afterSplit = List.copyOf(vox.getClips());
        double[] halves = afterSplit.stream()
                .filter(clip -> clip != shown).mapToDouble(AudioClip::getDurationBeats).toArray();

        assertThatCode(() -> runOnFx(undo::undo)).doesNotThrowAnyException();
        assertThat(shown.getStartBeat()).as("the trimmed clip is restored").isEqualTo(8.0);
        assertThat(shown.getDurationBeats()).isEqualTo(4.0);
        assertThat(vox.getClips()).as("nothing else moves").containsExactlyElementsOf(afterSplit);
        assertThat(vox.getClips().stream().filter(clip -> clip != shown)
                .mapToDouble(AudioClip::getDurationBeats).toArray()).containsExactly(halves);
    }

    @Test
    void aClipMovedToAnotherTrackStaysShownAndTrimActsOnItThere() throws Exception {
        DawProject project = new DawProject("Move", AudioFormat.CD_QUALITY);
        Track drums = project.createAudioTrack("Drums");
        Track percussion = project.createAudioTrack("Percussion");
        AudioClip loop = clip("Loop", 0, 4, 0, silentThenLoud());
        drums.addClip(loop);
        UndoManager undo = new UndoManager();
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged, project::getTracks));
        runOnFx(() -> {
            selection.selectClip(drums, loop);
            refresh(feed);
        });

        runOnFx(() -> {
            new CrossTrackMoveAction(drums, percussion, loop, loop.getStartBeat()).execute();
            refresh(feed);
        });

        assertThat(onFx(editor::getShownAudioClip)).as("the moved clip is still shown").isSameAs(loop);
        assertThat(onFx(() -> editor.getAudioEditorView().getClipNameLabel().getText())).isEqualTo("Loop");
        assertThat(onFx(() -> editor.getWaveformDisplay().getWaveformData())).isNotNull();
        assertThat(onFx(editor::getSelectedTrack)).isSameAs(percussion);

        runOnFx(editController(project, undo, editor)::onEditorTrim);

        assertThat(loop.getDurationBeats()).as("the trim shortened the moved clip").isLessThan(4.0);
        assertThat(percussion.getClips()).containsExactly(loop);
        assertThat(drums.getClips()).isEmpty();
        assertThat(undo.undoSize()).isEqualTo(1);
    }

    @Test
    void removingTheShownClipsTrackShowsNothingSelectedAndDisablesTrimAndFades() throws Exception {
        DawProject project = new DawProject("Remove", AudioFormat.CD_QUALITY);
        Track vox = project.createAudioTrack("Vox");
        AudioClip take = clip("Take", 0, 4, 0, silentThenLoud());
        vox.addClip(take);
        UndoManager undo = new UndoManager();
        EditorView editor = onFx(EditorView::new);
        EditorWaveformFeed feed = onFx(() -> feed(editor, ClipAudioState::unmanaged, project::getTracks));
        runOnFx(() -> {
            selection.selectClip(vox, take);
            refresh(feed);
        });
        assertThat(onFx(editor::getShownAudioClip)).isSameAs(take);

        runOnFx(() -> {
            project.removeTrack(vox);
            refresh(feed);
        });

        assertThat(onFx(editor::getShownAudioClip)).isNull();
        assertThat(onFx(editor::getMode)).isEqualTo(EditorView.Mode.EMPTY);
        assertThat(onFx(() -> editor.getPlaceholderLabel().getText())).isEqualTo(EditorView.NOTHING_SELECTED_TEXT);
        AudioEditorView panel = editor.getAudioEditorView();
        assertThat(onFx(() -> panel.getTrimButton().isDisabled())).isTrue();
        assertThat(onFx(() -> panel.getFadeInButton().isDisabled())).isTrue();
        assertThat(onFx(() -> panel.getFadeOutButton().isDisabled())).isTrue();
        runOnFx(editController(project, undo, editor)::onEditorTrim);
        assertThat(undo.canUndo()).as("no history entry for a clip that left the session").isFalse();
    }

    private ClipEditController editController(DawProject project, UndoManager undo, EditorView editor) {
        return new ClipEditController(new ClipEditController.Deps(
                () -> project, () -> undo, new ClipboardManager(), selection,
                () -> { }, () -> { }, () -> { }, (text, icon) -> { },
                (level, message, undoCallback) -> { }, (level, message) -> { },
                () -> editor, project::getRippleMode, () -> 1.0, () -> { }, () -> true,
                () -> project.getFormat().sampleRate()));
    }
}
