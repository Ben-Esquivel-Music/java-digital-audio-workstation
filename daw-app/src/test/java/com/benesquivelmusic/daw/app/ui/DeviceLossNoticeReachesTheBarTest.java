package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.audio.BackendStreamRung;
import com.benesquivelmusic.daw.core.audio.StreamingProvision;
import com.benesquivelmusic.daw.sdk.audio.DeviceId;

import javafx.application.Platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static com.benesquivelmusic.daw.app.ui.ArrangementStripFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * An interface unplugged mid-session: the engine controller, given the
 * window's sink over a real notification bar, puts its device-lost notice on
 * the bar as an error that offers the audio settings.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class DeviceLossNoticeReachesTheBarTest {

    private static final String DISCONNECTED = "Audio device disconnected — playback stopped";

    @Test
    void anUnplugPutsTheDeviceLostNoticeOnTheBarWithOpenAudioSettings() throws Exception {
        NotificationHistoryService history = new NotificationHistoryService();
        NotificationBar bar = onFx(() -> {
            NotificationBar built = new NotificationBar();
            built.setAnimated(false);
            built.setHistoryService(history);
            return built;
        });
        AtomicInteger settingsOpened = new AtomicInteger();
        NotificationBarSink sink = new NotificationBarSink(() -> bar, Platform::runLater,
                settingsOpened::incrementAndGet, System::nanoTime, InstantSource.system());
        AudioEngine engine = new AudioEngine(AudioFormat.CD_QUALITY);
        DefaultAudioEngineController controller = new DefaultAudioEngineController(engine, null, sink);
        SpyStreamingBackend backend = new SpyStreamingBackend("SpyUnplug");
        DeviceId active = new DeviceId("SpyUnplug", "Mock Device");
        engine.setStreamingProvision(new StreamingProvision("SpyUnplug",
                List.of(new BackendStreamRung(backend, active))));
        engine.startAudioOutput();
        try {
            backend.simulateDeviceRemoved(active);
            awaitOnFx(() -> DISCONNECTED.equals(bar.getMessage()));

            assertThat(controller.engineState()).isEqualTo(EngineState.DEVICE_LOST);
            assertThat(onFx(bar::getCurrentLevel)).isEqualTo(NotificationLevel.ERROR);
            NotificationEntry shown = history.getEntries().getLast();
            assertThat(shown.message()).isEqualTo(DISCONNECTED);
            assertThat(shown.level()).isEqualTo(NotificationLevel.ERROR);
            assertThat(shown.actionLabel()).isEqualTo(Optional.of("Open Audio Settings"));
            onFx(() -> shown.action().orElseThrow().run());
            assertThat(settingsOpened).hasValue(1);
        } finally {
            engine.stopAudioOutput();
            engine.stop();
            controller.shutdown();
        }
    }

    private static void awaitOnFx(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!onFx(condition)) {
            assertThat(System.nanoTime()).as("the notice reached the bar in time").isLessThan(deadline);
            Thread.sleep(10);
        }
    }
}
