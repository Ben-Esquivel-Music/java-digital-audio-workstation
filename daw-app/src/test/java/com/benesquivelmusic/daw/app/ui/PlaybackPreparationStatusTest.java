package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress;
import com.benesquivelmusic.daw.core.audio.PlaybackConversionPreparer;

import javafx.application.Platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(JavaFxToolkitExtension.class)
class PlaybackPreparationStatusTest {

    /** Counts the test sets, as the preparer's would read at delivery. */
    private static final class FakeCounts implements PlaybackPreparationStatus.Counts {
        private volatile long generation;
        private volatile int pending;
        private volatile int failed;

        @Override
        public PlaybackConversionPreparer.State read() {
            return new PlaybackConversionPreparer.State(generation, pending, failed, 48_000);
        }
    }

    private final FxDispatcher dispatcher = new FxDispatcher();
    private final ProjectOperationProgress progress = new ProjectOperationProgress(dispatcher);
    private final FakeCounts counts = new FakeCounts();
    private final AtomicReference<String> statusBar = new AtomicReference<>();
    private final List<String> notifications = new CopyOnWriteArrayList<>();
    private final PlaybackPreparationStatus status = new PlaybackPreparationStatus(counts, dispatcher, progress,
            statusBar::set, statusBar::get, (level, message) -> notifications.add(level + ": " + message));

    @Test
    void theStripCountsTheSourcesLeftInOneOperation() throws Exception {
        counts.pending = 3;
        deliverStateChange();
        assertThat(operationNames()).containsExactly("Preparing audio for playback at 48 kHz: 3 sources left");

        counts.pending = 1;
        deliverStateChange();
        assertThat(operationNames()).containsExactly("Preparing audio for playback at 48 kHz: 1 source left");
    }

    @Test
    void whenNothingIsLeftTheStripClearsAndTheStatusBarSaysTheAudioIsReady() throws Exception {
        counts.pending = 2;
        deliverStateChange();
        counts.pending = 0;
        deliverStateChange();

        assertThat(operationNames()).isEmpty();
        assertThat(statusBar.get()).isEqualTo("Audio ready for playback at 48 kHz");
    }

    @Test
    void aNewPreparationReplacesTheReadyLineInTheStatusBar() throws Exception {
        counts.pending = 1;
        deliverStateChange();
        counts.pending = 0;
        deliverStateChange();
        assertThat(statusBar.get()).as("premise").isEqualTo("Audio ready for playback at 48 kHz");

        counts.pending = 2;
        deliverStateChange();

        assertThat(statusBar.get()).isEqualTo("Preparing audio for playback at 48 kHz: 2 sources left");
    }

    @Test
    void theReadyLineCountsTheSourcesThatCouldNotBePrepared() throws Exception {
        counts.pending = 3;
        deliverStateChange();
        counts.pending = 0;
        counts.failed = 2;
        deliverStateChange();

        assertThat(statusBar.get()).isEqualTo("Audio ready for playback at 48 kHz; 2 sources could not be prepared");
    }

    @Test
    void aPreparationThatStartsAndEndsBeforeOnePulseStillPostsTheReadyLineWithTheCurrentFailedCount()
            throws Exception {
        counts.pending = 3;
        deliverStateChange();
        counts.pending = 0;
        counts.failed = 2;
        deliverStateChange();
        assertThat(statusBar.get()).as("premise")
                .isEqualTo("Audio ready for playback at 48 kHz; 2 sources could not be prepared");

        counts.pending = 1;
        status.stateChanged();
        counts.pending = 0;
        counts.failed = 3;
        status.stateChanged();
        runOnFx(dispatcher::pulse);
        runOnFx(() -> { });

        assertThat(statusBar.get()).isEqualTo("Audio ready for playback at 48 kHz; 3 sources could not be prepared");
        assertThat(operationNames()).isEmpty();
    }

    @Test
    void aStateChangeWithNothingSeenPendingLeavesTheStatusBarAlone() throws Exception {
        runOnFx(() -> statusBar.set("Project saved"));
        counts.failed = 1;

        deliverStateChange();

        assertThat(statusBar.get()).isEqualTo("Project saved");
    }

    @Test
    void aPreparationDroppedByAProjectSwitchClearsItsCountAndPostsNoReadyLine() throws Exception {
        counts.pending = 3;
        deliverStateChange();
        assertThat(statusBar.get()).as("premise")
                .isEqualTo("Preparing audio for playback at 48 kHz: 3 sources left");

        counts.generation = 1;
        counts.pending = 0;
        deliverStateChange();

        assertThat(operationNames()).isEmpty();
        assertThat(statusBar.get()).isEmpty();
    }

    @Test
    void aPreparationDroppedBeforeItWasShownLeavesAnotherWritersLineAlone() throws Exception {
        runOnFx(() -> statusBar.set("Project saved"));
        counts.pending = 2;
        status.stateChanged();
        counts.generation = 1;
        counts.pending = 0;

        deliverStateChange();

        assertThat(statusBar.get()).isEqualTo("Project saved");
    }

    @Test
    void aFailedSourceIsOneErrorNotificationNamingItsClips() {
        status.conversionFailed("Vocal", 0, 44_100, "not enough memory");
        status.conversionFailed("Drums", 2, 48_000, "bad buffer");

        assertThat(notifications).containsExactly(
                "ERROR: Could not prepare Vocal for playback at 44.1 kHz (not enough memory); it stays silent"
                        + " until the Audio Settings rate or SRC Quality changes or the project is reopened.",
                "ERROR: Could not prepare Drums for playback at 48 kHz (bad buffer); it and 2 other clips"
                        + " sharing its audio stay silent until the Audio Settings rate or SRC Quality changes or"
                        + " the project is reopened.");
    }

    /** A worker's callback, then the FX pulse that runs it, then the strip's own posts. */
    private void deliverStateChange() throws Exception {
        status.stateChanged();
        runOnFx(dispatcher::pulse);
        runOnFx(() -> { });
    }

    private List<String> operationNames() throws Exception {
        List<String> names = new ArrayList<>();
        runOnFx(() -> progress.getOperations().forEach(operation -> names.add(operation.name())));
        return names;
    }

    private static void runOnFx(Runnable action) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable failure) {
                error.set(failure);
            } finally {
                done.countDown();
            }
        });
        assertThat(done.await(30, TimeUnit.SECONDS)).as("the FX thread ran the action").isTrue();
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }
}
