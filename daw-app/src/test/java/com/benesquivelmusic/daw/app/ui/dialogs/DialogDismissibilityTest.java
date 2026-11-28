package com.benesquivelmusic.daw.app.ui.dialogs;

import com.benesquivelmusic.daw.app.ui.JavaFxToolkitExtension;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.benesquivelmusic.daw.app.ui.snapshot.FxSnapshotTest.runOnFxThread;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(JavaFxToolkitExtension.class)
class DialogDismissibilityTest {

    @Test
    void repeatedInstallationReusesOneHiddenCancelAndPreservesCloseGlyph() {
        InstallationState state = runOnFxThread(() -> {
            DawgDialog<Void> dialog = new DawgDialog<>();
            Node originalCloseGlyph = dialog.getGraphic();

            Button first = DialogDismissibility.installHiddenCancel(dialog);
            Button second = DialogDismissibility.installHiddenCancel(dialog);

            return new InstallationState(
                    List.copyOf(dialog.getDialogPane().getButtonTypes()),
                    first,
                    second,
                    originalCloseGlyph,
                    dialog.getGraphic(),
                    second.isVisible(),
                    second.isManaged());
        });

        assertThat(state.originalCloseGlyph()).isNotNull();
        assertThat(state.second()).isSameAs(state.first());
        assertThat(state.buttonTypes()).containsExactly(ButtonType.CANCEL);
        assertThat(state.visible()).isFalse();
        assertThat(state.managed()).isFalse();
        assertThat(state.installedCloseGlyph()).isSameAs(state.originalCloseGlyph());
    }

    @Test
    void existingCanonicalCancelIsReusedAndHidden() {
        InstallationState state = runOnFxThread(() -> {
            DawgDialog<Void> dialog = new DawgDialog<>();
            dialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
            Button existing = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);

            Button installed = DialogDismissibility.installHiddenCancel(dialog);

            return new InstallationState(
                    List.copyOf(dialog.getDialogPane().getButtonTypes()),
                    existing,
                    installed,
                    null,
                    dialog.getGraphic(),
                    installed.isVisible(),
                    installed.isManaged());
        });

        assertThat(state.second()).isSameAs(state.first());
        assertThat(state.buttonTypes()).containsExactly(ButtonType.CANCEL);
        assertThat(state.visible()).isFalse();
        assertThat(state.managed()).isFalse();
    }

    private enum CloseRequest {
        /** What the header close glyph calls. */
        CLOSE,
        /** The window's close box. */
        WINDOW_CLOSE_REQUEST
    }

    /**
     * A {@link DawgDialog} of {@code Void} given no button closes when the
     * person asks, so showAndWait returns: the base class makes it closable
     * when it shows.
     */
    @ParameterizedTest
    @EnumSource(CloseRequest.class)
    void aDialogGivenNoButtonClosesWhenAskedAndShowAndWaitReturns(CloseRequest request) {
        runOnFxThread(() -> {
            DawgDialog<Void> dialog = new DawgDialog<>();
            dialog.setTitle("No buttons");
            AtomicReference<Throwable> failure = new AtomicReference<>();
            dialog.setOnShown(_ -> Platform.runLater(() -> {
                try {
                    Window window = dialog.getDialogPane().getScene().getWindow();
                    switch (request) {
                        case CLOSE -> dialog.close();
                        case WINDOW_CLOSE_REQUEST -> Event.fireEvent(window,
                                new WindowEvent(window, WindowEvent.WINDOW_CLOSE_REQUEST));
                    }
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            }));

            showWithWatchdog(dialog, failure);

            rethrow(failure.get());
            assertThat(dialog.isShowing()).isFalse();
            return null;
        });
    }

    private static void showWithWatchdog(DawgDialog<Void> dialog, AtomicReference<Throwable> failure) {
        PauseTransition watchdog = new PauseTransition(Duration.seconds(2));
        watchdog.setOnFinished(_ -> {
            failure.compareAndSet(null, new AssertionError("the dialog did not close when asked"));
            Window window = dialog.getDialogPane().getScene().getWindow();
            if (window != null) {
                window.hide();
            }
        });
        watchdog.play();
        try {
            dialog.showAndWait();
        } finally {
            watchdog.stop();
        }
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure != null) {
            throw new AssertionError(failure);
        }
    }

    private record InstallationState(
            List<ButtonType> buttonTypes,
            Button first,
            Button second,
            Node originalCloseGlyph,
            Node installedCloseGlyph,
            boolean visible,
            boolean managed) {
    }
}
