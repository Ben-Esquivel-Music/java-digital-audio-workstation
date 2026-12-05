package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress;
import com.benesquivelmusic.daw.core.audio.PlaybackConversionPreparer;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Shows the conversions playback needs: while sources are being prepared, one
 * operation in the Session Status Strip that counts them, and the same text in
 * the status bar each time the count changes; when none is left,
 * a status-bar line saying the audio is ready (and how many sources could not
 * be prepared); and one ERROR notification per source that failed.
 *
 * <p>The preparer calls it on the sweeping thread, which can be the FX thread,
 * or on a conversion thread. Each state change is marshalled to the FX thread
 * through the dispatcher, where the state is read, so a late delivery can only
 * show the current state. The dispatcher coalesces the changes of one screen
 * refresh into one delivery, so the calling thread also records the cache
 * generation under which it saw sources pending: a preparation that starts and
 * ends within one refresh then still posts the ready line.</p>
 *
 * <p>The ready line is posted only for a preparation of the current generation
 * (342-R116). A project switch, a rate change or a tier change moves the
 * generation and drops the preparation under way: its operation goes, no ready
 * line is posted for it, and a line this class posted for an older generation
 * is cleared if the status bar still shows it, while a line another writer
 * posted since is left alone (342-R117). A change with nothing seen pending
 * under the current generation (a discarded job ending late) posts nothing.</p>
 */
final class PlaybackPreparationStatus implements PlaybackConversionPreparer.Listener {

    /**
     * One read of the preparer's state: taken on the FX thread at delivery,
     * and on the notifying thread to stamp the generation under which sources
     * were seen pending with the pending count of the same read.
     */
    @FunctionalInterface
    interface Counts {
        PlaybackConversionPreparer.State read();
    }

    /** A line this class put in the status bar, and the generation it stands for. */
    private record PostedLine(String text, long generation) { }

    private static final long NOT_SEEN = -1L;

    private final Counts counts;
    private final FxDispatcher dispatcher;
    private final ProjectOperationProgress progress;
    private final Consumer<String> statusBar;
    private final Supplier<String> statusBarText;
    private final BiConsumer<NotificationLevel, String> notifications;

    private final AtomicLong pendingSeenUnder = new AtomicLong(NOT_SEEN);

    // FX thread only.
    private ProjectOperationProgress.NamedOperation shown;
    private PostedLine posted;

    /**
     * Creates the status of {@code preparer}'s work.
     *
     * @param preparer      the preparer whose counts are shown
     * @param dispatcher    the FX-thread seam
     * @param progress      the Session Status Strip's model
     * @param statusBar     sets the status-bar text; called on the FX thread
     * @param statusBarText reads the status-bar text, which may be {@code null}; called on the FX thread
     * @param notifications posts a notification; called on any thread
     * @return the status, to install as the preparer's listener
     */
    static PlaybackPreparationStatus of(PlaybackConversionPreparer preparer, FxDispatcher dispatcher,
                                        ProjectOperationProgress progress, Consumer<String> statusBar,
                                        Supplier<String> statusBarText,
                                        BiConsumer<NotificationLevel, String> notifications) {
        Objects.requireNonNull(preparer, "preparer must not be null");
        return new PlaybackPreparationStatus(preparer::state, dispatcher, progress, statusBar, statusBarText,
                notifications);
    }

    PlaybackPreparationStatus(Counts counts, FxDispatcher dispatcher, ProjectOperationProgress progress,
                              Consumer<String> statusBar, Supplier<String> statusBarText,
                              BiConsumer<NotificationLevel, String> notifications) {
        this.counts = Objects.requireNonNull(counts, "counts must not be null");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher must not be null");
        this.progress = Objects.requireNonNull(progress, "progress must not be null");
        this.statusBar = Objects.requireNonNull(statusBar, "statusBar must not be null");
        this.statusBarText = Objects.requireNonNull(statusBarText, "statusBarText must not be null");
        this.notifications = Objects.requireNonNull(notifications, "notifications must not be null");
    }

    @Override
    public void stateChanged() {
        // The preparer notifies after it marks its sources pending and before it hands
        // them to the pool, so the start of every preparation is seen here.
        PlaybackConversionPreparer.State now = counts.read();
        if (now.pendingSources() > 0) {
            // Two notifying threads can store out of order; the newer generation is the one that counts.
            pendingSeenUnder.accumulateAndGet(now.generation(), Math::max);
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
        // Cleared before the state is read: cleared after, this delivery could take the mark of a
        // preparation that starts between the two reads and post a ready line while it is pending.
        long seenUnder = pendingSeenUnder.getAndSet(NOT_SEEN);
        PlaybackConversionPreparer.State now = counts.read();
        if (now.pendingSources() > 0) {
            showCount(now);
            return;
        }
        boolean currentCountShown = shown != null && posted != null && posted.generation() == now.generation();
        if (shown != null) {
            progress.removeOperation(shown);
            shown = null;
        }
        if (currentCountShown || seenUnder == now.generation()) {
            String ready = readyText(now.targetRateHz(), now.failedSources());
            statusBar.accept(ready);
            posted = new PostedLine(ready, now.generation());
        } else if (posted != null && posted.generation() != now.generation()) {
            if (posted.text().equals(withoutCellSeparator(statusBarText.get()))) {
                statusBar.accept("");
            }
            posted = null;
        }
    }

    /** FX thread. */
    private void showCount(PlaybackConversionPreparer.State now) {
        ProjectOperationProgress.NamedOperation next =
                new ProjectOperationProgress.NamedOperation(preparingText(now.targetRateHz(), now.pendingSources()));
        if (shown == null) {
            progress.addOperation(next);
        } else if (!shown.name().equals(next.name())) {
            progress.replaceOperation(shown, next);
        } else {
            posted = new PostedLine(shown.name(), now.generation());
            return;
        }
        shown = next;
        posted = new PostedLine(next.name(), now.generation());
        // Replaces a ready line a finished preparation left, which is false while these clips are silent.
        statusBar.accept(next.name());
    }

    private static String withoutCellSeparator(String text) {
        return text != null && text.startsWith(StatusCellLabel.CELL_SEPARATOR)
                ? text.substring(StatusCellLabel.CELL_SEPARATOR.length())
                : text;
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
