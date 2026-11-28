package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.settings.SettingsProfileSheet;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A profile import over a stored key-binding set in which two actions already
 * share a shortcut: the Apply writes no key binding and rejects both rows, so
 * the sheet must not say that the settings were imported and applied.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class ProfileImportOverAStoredShortcutConflictTest {

    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle(
            "com.benesquivelmusic.daw.app.i18n.Messages", Locale.ROOT);
    /** Has no default of its own; the person stored the newer action's default on it. */
    private static final DawAction HOLDER = DawAction.TOGGLE_POST_ROLL;
    /** Its default is the key {@link #HOLDER} stores. */
    private static final DawAction OWNER = DawAction.TOGGLE_LOOP_RECORD;

    @Test
    void anImportThatCouldNotApplyItsKeyBindingsDoesNotSayItWasApplied(@TempDir Path tempDir) throws Exception {
        Preferences settings = Preferences.userRoot().node("profileImportOverConflict_" + System.nanoTime());
        try {
            settings.node("keybindings").put("keybinding." + HOLDER.name(), OWNER.defaultBinding().getName());
            SettingsModel model = new SettingsModel(settings);
            KeyCombination imported = new KeyCodeCombination(KeyCode.F9,
                    KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN, KeyCombination.SHIFT_DOWN);
            assertThat(model.getKeyBindingManager().getAllBindings().values())
                    .as("premise: the imported shortcut is free").noneMatch(bound -> bound.getName()
                            .equals(imported.getName()));
            Path file = tempDir.resolve("shortcuts.dawgprofile");
            Files.writeString(file, "# dawg-settings-profile v1\n"
                    + "keyBindings|keybinding." + DawAction.PLAY_STOP.name() + "=" + imported.getName() + "\n",
                    StandardCharsets.UTF_8);

            SettingsDialog dialog = Story307TestSupport.onFx(() -> {
                SettingsDialog created = new SettingsDialog(model);
                created.showProfileSheet();
                return created;
            });
            SettingsProfileSheet sheet = Story307TestSupport.onFx(() ->
                    (SettingsProfileSheet) dialog.getDialogPane().lookup(".settings-profile-sheet-overlay"));
            String appliedText = MessageFormat.format(MESSAGES.getString("settings.profile.imported"), 1);
            String notAllAppliedText = MessageFormat.format(
                    MESSAGES.getString("settings.profile.importedNotAllApplied"), 1);
            try {
                Story307TestSupport.onFx(() -> {
                    sheet.importFrom(file);
                    return null;
                });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                List<String> status = statusTexts(sheet);
                while (System.nanoTime() < deadline
                        && !status.contains(appliedText) && !status.contains(notAllAppliedText)) {
                    Thread.sleep(10);
                    status = statusTexts(sheet);
                }

                assertThat(status).doesNotContain(appliedText).contains(notAllAppliedText);
            } finally {
                Story307TestSupport.onFx(() -> {
                    sheet.dispose();
                    return null;
                });
            }
        } finally {
            settings.removeNode();
        }
    }

    private static List<String> statusTexts(SettingsProfileSheet sheet) throws Exception {
        return Story307TestSupport.onFx(() -> {
            List<String> texts = new ArrayList<>();
            for (Node node : sheet.lookupAll(".settings-profile-status")) {
                if (node instanceof Label label && label.isVisible()) {
                    texts.add(label.getText());
                }
            }
            return texts;
        });
    }
}
