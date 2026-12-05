package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress;
import com.benesquivelmusic.daw.core.audio.PlaybackConversionPreparer;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Shows the conversions playback needs: while sources are being prepared, one
 * operation in the Session Status Strip that counts them, and the same text in
 * the status bar each time the count changes; when none is left,
 * a status-bar line saying the audio is ready (and how many sources could not
 * be prepared); and one ERROR notification per source that failed.
 *
 * <p>The preparer calls it on the sweeping thread, which can be the FX thread,
 * or on a conversion thread. Each state change is marshalled
 * to the FX thread through the dispatcher, where the counts are read, so a
 * late delivery can only show the current state. The dispatcher coalesces the
 * changes of one screen refresh into one delivery, so the calling thread also
 * records that it saw sources pending: a preparation that starts and ends within one
 * refresh then still posts the ready line, while a change with nothing seen
 * pending (a discarded job of an older preparation ending late) posts nothing
 * over whatever the status bar says by then.</p>
 */
final class PlaybackPreparationStatus implements PlaybackConversionPreparer.Listener {

    /**
     * The preparer's counts: all three read on the FX thread at delivery, and
     * the pending count also on the notifying thread: the sweeping thread,
     * which can be the FX thread, or a conversion thread.
     */
    interface Counts {
        int pendingSources();

        int failedSources();

        int targetRateHz();
    }

    private final Counts counts;
    private final FxDispatcher dispatcher;
    private final ProjectOperationProgress progress;
    private final Consumer<String> statusBar;
    private final BiConsumer<NotificationLevel, String> notifications;

    private final AtomicBoolean seenPending = new AtomicBoolean();

    // FX thread only.
    private ProjectOperationProgress.NamedOperation shown;

    /**
     * Creates the status of {@code preparer}'s work.
     *
     * @param preparer      the preparer whose counts are shown
     * @param dispatcher    the FX-thread seam
     * @param progress      the Session Status Strip's model
     * @param statusBar     sets the status-bar text; called on the FX thread
     * @param notifications posts a notification; called on any thread
     * @return the status, to install as the preparer's listener
     */
    static PlaybackPreparationStatus of(PlaybackConversionPreparer preparer, FxDispatcher dispatcher,
                                        ProjectOperationProgress progress, Consumer<String> statusBar,
                                        BiConsumer<NotificationLevel, String> notifications) {
        Objects.requireNonNull(preparer, "preparer must not be null");
        Counts counts = new Counts() {
            @Override
            public int pendingSources() {
                return preparer.pendingSources();
            }

            @Override
            public int failedSources() {
                return preparer.failedSources();
            }

            @Override
            public int targetRateHz() {
                return preparer.targetRateHz();
            }
        };
        return new PlaybackPreparationStatus(counts, dispatcher, progress, statusBar, notifications);
    }

    PlaybackPreparationStatus(Counts counts, FxDispatcher dispatcher, ProjectOperationProgress progress,
                              Consumer<String> statusBar, BiConsumer<NotificationLevel, String> notifications) {
        this.counts = Objects.requireNonNull(counts, "counts must not be null");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher must not be null");
        this.progress = Objects.requireNonNull(progress, "progress must not be null");
        this.statusBar = Objects.requireNonNull(statusBar, "statusBar must not be null");
        this.notifications = Objects.requireNonNull(notifications, "notifications must not be null");
    }

    @Override
    public void stateChanged() {
        // The preparer notifies after it marks its sources pending and before it hands
        // them to the pool, so the start of every preparation is seen here.
        if (counts.pendingSources() > 0) {
            seenPending.set(true);
        }
        dispatcher.onFx(this, this::refresh);
    }

    @Override
    public void conversionFailed(String firstClipName, int otherClipsSharing, int targetRateHz, String reason) {
        notifications.accept(NotificationLevel.ERROR,
                failureText(firstClipName, otherClipsSharing, targetRateHz, reason));
    }

    /** FX thread. */
    private void refresh() {
        // Cleared before the count is read: cleared after, this delivery could take the mark of a
        // preparation that starts between the two reads and post a ready line while it is pending.
        boolean preparationSeen = seenPending.getAndSet(false);
        int pending = counts.pendingSources();
        int rateHz = counts.targetRateHz();
        if (pending > 0) {
            ProjectOperationProgress.NamedOperation next =
                    new ProjectOperationProgress.NamedOperation(preparingText(rateHz, pending));
            if (shown == null) {
                progress.addOperation(next);
            } else if (!shown.name().equals(next.name())) {
                progress.replaceOperation(shown, next);
            } else {
                return;
            }
            shown = next;
            // Replaces a ready line a finished preparation left, which is false while these clips are silent.
            statusBar.accept(next.name());
            return;
        }
        boolean operationShown = shown != null;
        if (operationShown) {
            progress.removeOperation(shown);
            shown = null;
        }
        if (operationShown || preparationSeen) {
            statusBar.accept(readyText(rateHz, counts.failedSources()));
        }
    }

    static String preparingText(int rateHz, int pending) {
        return ProjectAudioText.count("playbackPreparation.preparing", pending, kilohertz(rateHz));
    }

    static String readyText(int rateHz, int failed) {
        return failed == 0
                ? ProjectAudioText.text("playbackPreparation.ready", kilohertz(rateHz))
                : ProjectAudioText.count("playbackPreparation.readyWithFailures", failed, kilohertz(rateHz));
    }

    static String failureText(String clipName, int otherClipsSharing, int rateHz, String reason) {
        return ProjectAudioText.count("playbackPreparation.failed", otherClipsSharing, clipName, kilohertz(rateHz),
                reason);
    }

    /** The rate as the clip's SRC badge writes it: 44.1, 48, 96. */
    private static String kilohertz(int rateHz) {
        return BigDecimal.valueOf(rateHz).movePointLeft(3).stripTrailingZeros().toPlainString();
    }
}
