package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.diagnostics.FailureCopy;
import com.benesquivelmusic.daw.app.diagnostics.FingerprintRateLimiter;

import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The application's {@link NotificationManager}: every notice goes to the
 * window's {@link NotificationBar}, at the level it was given and with its
 * action, and so into the bar's notification history.
 *
 * <p>Every method posts to the FX thread and returns; all state is touched
 * there. The bar is resolved inside the post, because the window builds it
 * after this sink: a notice whose post runs before there is a bar is written
 * to the log only.</p>
 *
 * <p>A repeat is held back: a notice that is not an ERROR is not shown again
 * while the last notice the bar showed, from any producer, is this same
 * notice put there by this sink less than
 * {@link FingerprintRateLimiter#WINDOW_NANOS 30 s} ago. The repeat is
 * written to the log and does not enter the history. When the same notice
 * comes again after the window, with nothing else shown since, it is shown
 * with the funnel's repeat sentence: how many times it happened since it was
 * first shown, this time included. The count starts over as soon as the bar
 * shows any other notice. An ERROR is shown every time.</p>
 */
final class NotificationBarSink implements NotificationManager {

    /** The label of the action that opens the audio settings, here and on the startup failure notice. */
    static final String OPEN_AUDIO_SETTINGS = "Open Audio Settings";

    private static final Logger LOG = Logger.getLogger(NotificationBarSink.class.getName());

    private final Supplier<NotificationBar> bar;
    private final Consumer<Runnable> postFx;
    private final Runnable openAudioSettings;
    private final LongSupplier nanoClock;
    private final InstantSource wallClock;
    private final FailureCopy copy;

    private String runMessage;
    private NotificationLevel runLevel;
    private String runShownText;
    private long runShownAtNanos;
    private Instant runFirstShown;
    private long runCount;

    /**
     * The sink of one window.
     *
     * @param bar               the window's notification bar, read live; {@code null} until the window builds it
     * @param postFx            hands work to the FX thread
     * @param openAudioSettings opens the application's audio settings
     * @param nanoClock         the monotonic clock the 30 s window is measured on
     * @param wallClock         the clock the repeat sentence's time is read from
     */
    NotificationBarSink(Supplier<NotificationBar> bar, Consumer<Runnable> postFx, Runnable openAudioSettings,
                        LongSupplier nanoClock, InstantSource wallClock) {
        this.bar = Objects.requireNonNull(bar, "bar must not be null");
        this.postFx = Objects.requireNonNull(postFx, "postFx must not be null");
        this.openAudioSettings = Objects.requireNonNull(openAudioSettings, "openAudioSettings must not be null");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
        this.wallClock = Objects.requireNonNull(wallClock, "wallClock must not be null");
        this.copy = FailureCopy.fromBundle(wallClock, ZoneId.systemDefault());
    }

    @Override
    public void notify(String message) {
        notify(NotificationLevel.WARNING, message);
    }

    @Override
    public void notify(String message, String actionLabel, Runnable action) {
        notify(NotificationLevel.WARNING, message, actionLabel, action);
    }

    @Override
    public void notifyInformation(String message) {
        notify(NotificationLevel.INFO, message);
    }

    @Override
    public void notify(NotificationLevel level, String message) {
        post(level, message, null, null);
    }

    @Override
    public void notify(NotificationLevel level, String message, String actionLabel, Runnable action) {
        Objects.requireNonNull(actionLabel, "actionLabel must not be null");
        Objects.requireNonNull(action, "action must not be null");
        post(level, message, actionLabel, action);
    }

    @Override
    public void notifyWithAudioSettings(NotificationLevel level, String message) {
        post(level, message, OPEN_AUDIO_SETTINGS, openAudioSettings);
    }

    private void post(NotificationLevel level, String message, String actionLabel, Runnable action) {
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(message, "message must not be null");
        postFx.accept(() -> show(level, message, actionLabel, action));
    }

    private void show(NotificationLevel level, String message, String actionLabel, Runnable action) {
        NotificationBar target = bar.get();
        if (target == null) {
            LOG.log(Level.WARNING, "A notice was raised before the notification bar exists and is not shown: {0}",
                    message);
            return;
        }
        long now = nanoClock.getAsLong();
        boolean continuesTheRun = level != NotificationLevel.ERROR && level == runLevel && message.equals(runMessage)
                && runShownText != null && runShownText.equals(target.getMessage());
        if (!continuesTheRun) {
            showOn(target, level, message, actionLabel, action);
            runMessage = message;
            runLevel = level;
            runShownText = message;
            runShownAtNanos = now;
            runFirstShown = wallClock.instant();
            runCount = 1;
            return;
        }
        runCount++;
        if (now - runShownAtNanos < FingerprintRateLimiter.WINDOW_NANOS) {
            LOG.log(Level.INFO, "A repeat of the notice on the notification bar is not shown again: {0}", message);
            return;
        }
        String repeated = copy.repeated(asSentence(message), runCount, runFirstShown);
        showOn(target, level, repeated, actionLabel, action);
        runShownText = repeated;
        runShownAtNanos = now;
    }

    /** {@code message} ending in sentence punctuation, so the repeat sentence after it starts a new sentence. */
    private static String asSentence(String message) {
        return message.endsWith(".") || message.endsWith("!") || message.endsWith("?") || message.endsWith("…")
                ? message : message + ".";
    }

    private static void showOn(NotificationBar target, NotificationLevel level, String text, String actionLabel,
                               Runnable action) {
        if (action == null) {
            target.show(level, text);
        } else {
            target.show(level, text, actionLabel, action);
        }
    }
}
