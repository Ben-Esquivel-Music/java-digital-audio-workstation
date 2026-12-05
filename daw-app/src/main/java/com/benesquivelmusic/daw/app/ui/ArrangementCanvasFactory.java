package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.edit.RippleMode;
import javafx.scene.layout.StackPane;

import java.util.function.Consumer;

/**
 * Factory that assembles the arrangement canvas, timeline ruler, and clip
 * interaction controller, returning the three components as a result record.
 *
 * <p>Extracted from {@code MainController} to keep the main coordinator
 * free of arrangement UI assembly details.</p>
 */
final class ArrangementCanvasFactory {

    interface Host {
        DawProject project();
        UndoManager undoManager();
        SelectionModel selectionModel();
        EditTool activeEditTool();
        boolean isSnapEnabled();
        GridResolution gridResolution();
        void refreshCanvas();
        void seekToPosition(double beat);
        void updateStatusBar(String text);
        RippleMode rippleMode();
        void showNotification(NotificationLevel level, String message);
        // Story 042 — Time-Stretching and Pitch-Shifting clip context menu.
        void onTimeStretchClip();
        void onPitchShiftClip();

        /**
         * @return whether the project may be edited now — the window's edit
         *         gate, read by the clip context menus' items (PR #989 review
         *         5711460812)
         */
        boolean projectActionsAllowed();

        /**
         * @return the rate playback runs at: the engine's live format rate
         *         where an engine exists, else the project rate
         */
        double playbackRateHz();
    }

    record Result(ArrangementCanvas canvas, TimelineRuler ruler, ClipInteractionController clipInteraction,
                  ArrangementDragLayer dragLayer) {}

    private ArrangementCanvasFactory() {}

    static Result create(StackPane arrangementContentPane, Host host,
                         Consumer<Double> seekConsumer, ArrangementNavigator navigator, PeakCache peaks) {
        ArrangementCanvas canvas = new ArrangementCanvas(navigator, peaks);
        // Read at every paint (342-R1): waveform windows, envelopes and the SRC badge
        // follow a tempo change and an Audio Settings rate change, and the project swap.
        // Lambdas, not method references, so the wiring proof can read both calls in the bytecode.
        canvas.setTimebase(() -> host.playbackRateHz(), () -> host.project().getTransport().getTempo());
        arrangementContentPane.getChildren().addFirst(canvas);
        canvas.setMinSize(0, 0);

        TimelineRuler ruler = new TimelineRuler(host.project().getTransport(), navigator);
        ruler.setAutoScroll(false); // The canvas follows the playhead for the shared viewport.
        // Story 328 — punch frames are PROJECT-rate; the ruler converts them to
        // beats at that rate so the drawn region matches the frames the capture
        // gate acts on (book §5.6). Re-applied on every project switch by
        // MainController.rebuildViewModels().
        ruler.setSampleRate(host.project().getFormat().sampleRate());
        ruler.addSeekListener(seekConsumer::accept);
        // A loop or punch gesture that changed the transport marks the project
        // dirty (PR #984 review). Read live: the project is swapped on Open / New,
        // and the ruler is rebound to the new transport, not rebuilt.
        ruler.setOnTransportEdited(() -> host.project().markDirty());

        // Story 293 — the ClipInteractionController's former Host is retired;
        // adapt this factory's host into a Deps record of direct functional
        // dependencies. Geometry getters read the live canvas; tool/snap/grid/
        // ripple/selection read the factory host; the swappable undo manager is
        // read live via host::undoManager.
        ClipInteractionController clipInteraction = new ClipInteractionController(canvas,
                new ClipInteractionController.Deps(
                        () -> host.project().getTracks(),
                        host::activeEditTool,
                        host::undoManager,
                        canvas::getPixelsPerBeat,
                        canvas::getScrollXBeats,
                        host::isSnapEnabled,
                        host::gridResolution,
                        () -> host.project().getTransport().getTimeSignatureNumerator(),
                        host::refreshCanvas,
                        host::seekToPosition,
                        host::selectionModel,
                        host::updateStatusBar,
                        host::rippleMode,
                        host::showNotification,
                        canvas::tempoBpm,
                        host::onTimeStretchClip,
                        host::onPitchShiftClip,
                        host::projectActionsAllowed,
                        canvas::playbackRateHz,
                        // Read live: the project is swapped on Open / New.
                        () -> host.project().markDirty()));
        clipInteraction.install();
        // One drag layer per canvas: the clip drag and the file drop draw on it, never both at once.
        ArrangementDragLayer dragLayer = new ArrangementDragLayer(canvas);
        clipInteraction.setDragLayer(dragLayer);

        return new Result(canvas, ruler, clipInteraction, dragLayer);
    }
}
