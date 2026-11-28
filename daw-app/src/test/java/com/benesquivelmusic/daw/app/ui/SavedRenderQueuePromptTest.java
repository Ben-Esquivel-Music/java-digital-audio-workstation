package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.dialogs.DialogDismissibility;

import javafx.scene.control.Alert;
import javafx.scene.control.DialogPane;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.benesquivelmusic.daw.app.ui.snapshot.FxSnapshotTest.runOnFxThread;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(JavaFxToolkitExtension.class)
class SavedRenderQueuePromptTest {

    @Test
    void theNoticeHasOneButtonAndEscapeAndTheCloseBoxCanCloseIt() {
        runOnFxThread(() -> {
            Alert notice = SavedRenderQueuePrompt.build(3);
            DialogPane pane = notice.getDialogPane();

            assertThat(pane.getButtonTypes()).hasSize(1);
            assertThat(DialogDismissibility.isDismissible(pane)).as("Escape and the close box can close it").isTrue();
            return null;
        });
    }
}
