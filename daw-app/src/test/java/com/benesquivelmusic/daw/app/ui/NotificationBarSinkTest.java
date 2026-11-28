package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.diagnostics.FailureCopy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.benesquivelmusic.daw.app.ui.ArrangementStripFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The window's notification sink on a real notification bar: each notice at
 * its level and with its action, in the history; a repeat of the notice the
 * bar last showed held back for 30 s and then shown with its count; a repeat
 * shown again once the bar showed something else; an error shown every time.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class NotificationBarSinkTest {

    private static final Instant FIRST = Instant.parse("2026-11-27T10:15:30Z");
    private static final String DRIVER_MOVED = "Driver moved to 44kHz — SRC inserted at device boundary.";

    private final AtomicLong nanos = new AtomicLong(1_000L);
    private final AtomicReference<Instant> wall = new AtomicReference<>(FIRST);
    private final InstantSource wallClock = () -> wall.get();
    private final AtomicInteger settingsOpened = new AtomicInteger();
    private final NotificationHistoryService history = new NotificationHistoryService();
    private NotificationBar bar;
    private NotificationBarSink sink;

    private void build() throws Exception {
        onFx(() -> {
            bar = new NotificationBar();
            bar.setAnimated(false);
            bar.setHistoryService(history);
            sink = new NotificationBarSink(() -> bar, Runnable::run, settingsOpened::incrementAndGet,
                    nanos::get, wallClock);
        });
    }

    private void after(Duration elapsed) {
        nanos.addAndGet(elapsed.toNanos());
        wall.set(wall.get().plus(elapsed));
    }

    private List<NotificationEntry> entries() {
        return history.getEntries();
    }

    @Test
    void aNoticeReachesTheBarAtItsLevelWithItsActionAndIsInTheHistory() throws Exception {
        build();

        onFx(() -> sink.notify("Clock unlocked"));
        assertThat(onFx(() -> bar.getCurrentLevel())).isEqualTo(NotificationLevel.WARNING);
        onFx(() -> sink.notifyWithAudioSettings(NotificationLevel.ERROR, "Audio device disconnected — playback stopped"));

        assertThat(onFx(() -> bar.getCurrentLevel())).isEqualTo(NotificationLevel.ERROR);
        assertThat(onFx(() -> bar.getMessage())).isEqualTo("Audio device disconnected — playback stopped");
        assertThat(entries()).extracting(NotificationEntry::level, NotificationEntry::message,
                        NotificationEntry::actionLabel)
                .containsExactly(tuple(NotificationLevel.WARNING, "Clock unlocked", Optional.empty()),
                        tuple(NotificationLevel.ERROR, "Audio device disconnected — playback stopped",
                                Optional.of("Open Audio Settings")));
        entries().getLast().action().orElseThrow().run();
        assertThat(settingsOpened).hasValue(1);
    }

    @Test
    void aRepeatInsideTheWindowIsHeldBackAndAfterItIsShownWithTheCount() throws Exception {
        build();

        onFx(() -> sink.notifyWithAudioSettings(NotificationLevel.WARNING, DRIVER_MOVED));
        after(Duration.ofSeconds(10));
        onFx(() -> sink.notifyWithAudioSettings(NotificationLevel.WARNING, DRIVER_MOVED));

        assertThat(entries()).as("the repeat is not shown and not in the history").hasSize(1);

        after(Duration.ofSeconds(25));
        onFx(() -> sink.notifyWithAudioSettings(NotificationLevel.WARNING, DRIVER_MOVED));

        String repeated = FailureCopy.fromBundle(wallClock, ZoneId.systemDefault()).repeated(DRIVER_MOVED, 3, FIRST);
        assertThat(repeated).startsWith(DRIVER_MOVED).isNotEqualTo(DRIVER_MOVED);
        assertThat(entries()).extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(tuple(NotificationLevel.WARNING, DRIVER_MOVED),
                        tuple(NotificationLevel.WARNING, repeated));
        assertThat(onFx(() -> bar.getMessage())).isEqualTo(repeated);
        assertThat(entries().getLast().actionLabel()).contains("Open Audio Settings");
    }

    @Test
    void aRepeatAfterTheBarShowedAnotherNoticeIsShownAgain() throws Exception {
        build();

        onFx(() -> sink.notify(NotificationLevel.INFO, "Audio engine reconfigured"));
        after(Duration.ofSeconds(2));
        onFx(() -> bar.show(NotificationLevel.SUCCESS, "Track added: Audio 1"));
        after(Duration.ofSeconds(2));
        onFx(() -> sink.notify(NotificationLevel.INFO, "Audio engine reconfigured"));

        assertThat(onFx(() -> bar.getMessage())).isEqualTo("Audio engine reconfigured");
        assertThat(entries()).extracting(NotificationEntry::message)
                .containsExactly("Audio engine reconfigured", "Track added: Audio 1", "Audio engine reconfigured");
    }

    @Test
    void anErrorRepeatedInsideTheWindowIsShownEachTime() throws Exception {
        build();

        onFx(() -> sink.notify(NotificationLevel.ERROR, "Interface A stopped responding — audio stopped.",
                "Reconnect", () -> { }));
        after(Duration.ofSeconds(1));
        onFx(() -> sink.notify(NotificationLevel.ERROR, "Interface A stopped responding — audio stopped.",
                "Reconnect", () -> { }));

        assertThat(entries()).extracting(NotificationEntry::level, NotificationEntry::message,
                        NotificationEntry::actionLabel)
                .containsExactly(
                        tuple(NotificationLevel.ERROR, "Interface A stopped responding — audio stopped.",
                                Optional.of("Reconnect")),
                        tuple(NotificationLevel.ERROR, "Interface A stopped responding — audio stopped.",
                                Optional.of("Reconnect")));
    }
}
