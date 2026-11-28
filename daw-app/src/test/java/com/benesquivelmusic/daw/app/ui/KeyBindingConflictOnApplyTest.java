package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.settings.SettingRow;
import com.benesquivelmusic.daw.app.ui.settings.SettingsShell;
import com.benesquivelmusic.daw.app.ui.theme.ThemeManager;
import com.benesquivelmusic.daw.core.event.DefaultEventBus;
import com.benesquivelmusic.daw.core.event.EventBusPublisher;
import com.benesquivelmusic.daw.core.event.SubscriberFailureSink;
import com.benesquivelmusic.daw.sdk.event.EventBus;

import javafx.scene.input.KeyCombination;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * A stored key-binding set can already hold two actions on one shortcut:
 * loading checks nothing, so an upgrade whose new action defaults to a key
 * the person had stored on an older action puts one there. An Apply over
 * that set must keep every shortcut, show the conflict on both rows, and
 * still run every step after the key bindings.
 *
 * <p>The dialog is shown (headless) with an isolated theme manager, and its
 * {@code SettingsApplied} publish goes to a private bus, as in
 * {@link DefaultTempoRejectionTest}.</p>
 */
@Tag("slow")
@ExtendWith(JavaFxToolkitExtension.class)
class KeyBindingConflictOnApplyTest {

    /** Has no default of its own; the person stored the newer action's default on it. */
    private static final DawAction HOLDER = DawAction.TOGGLE_POST_ROLL;
    /** Its default is the key {@link #HOLDER} stores. */
    private static final DawAction OWNER = DawAction.TOGGLE_LOOP_RECORD;
    private static final String INTERVAL_ID = "project.autoSaveIntervalSeconds";

    private final List<Preferences> nodes = new ArrayList<>();
    private final List<SettingsDialog> shown = new ArrayList<>();
    private EventBus previousBus;
    private DefaultEventBus bus;

    @BeforeEach
    void isolateTheBusAndTheThemeManager() {
        previousBus = EventBusPublisher.getDefault();
        bus = DefaultEventBus.builder(SubscriberFailureSink.LOG_ONLY).uiExecutor(Runnable::run).build();
        EventBusPublisher.setDefault(bus);
        ThemeManager.setDefaultForTest(new ThemeManager(node("keyBindingConflictTheme")));
    }

    @AfterEach
    void closeAndRestore() throws Exception {
        Story307TestSupport.onFx(() -> {
            for (SettingsDialog dialog : shown) {
                dialog.setDirtyClosePrompt(() -> SettingsDialog.DirtyChoice.DISCARD);
                dialog.close();
            }
            return null;
        }, 30, TimeUnit.SECONDS);
        ThemeManager.setDefaultForTest(null);
        EventBusPublisher.setDefault(previousBus);
        bus.close();
        for (Preferences node : nodes) {
            try {
                node.removeNode();
            } catch (BackingStoreException | IllegalStateException alreadyGone) {
                // a node the model never flushed
            }
        }
    }

    @Test
    void anApplyOverAStoredConflictKeepsEveryShortcutRejectsBothRowsAndRunsTheLaterSteps() throws Exception {
        Preferences settings = node("keyBindingConflictOnApply");
        KeyCombination shared = OWNER.defaultBinding();
        settings.node("keybindings").put("keybinding." + HOLDER.name(), shared.getName());
        SettingsModel model = new SettingsModel(settings);
        Map<DawAction, String> before = names(model.getKeyBindingManager().getAllBindings());
        assertThat(before).as("precondition: the stored set holds the conflict")
                .containsEntry(HOLDER, shared.getName())
                .containsEntry(OWNER, shared.getName());
        AtomicInteger settingsChanged = new AtomicInteger();

        Story307TestSupport.onFx(() -> {
            SettingsDialog dialog = show(model);
            dialog.setSettingsChangeListener(_ -> settingsChanged.incrementAndGet());
            SettingsShell shell = dialog.getShell();
            shell.settingRow(INTERVAL_ID).orElseThrow().setValue(60);

            assertThatCode(dialog::applySettings).doesNotThrowAnyException();

            SettingRow holder = shell.settingRow("keybinding." + HOLDER.name()).orElseThrow();
            SettingRow owner = shell.settingRow("keybinding." + OWNER.name()).orElseThrow();
            assertThat(holder.isRejected()).isTrue();
            assertThat(owner.isRejected()).isTrue();
            assertThat(holder.rejectionProperty().get())
                    .contains(shared.getDisplayText()).contains(OWNER.displayName());
            assertThat(owner.rejectionProperty().get())
                    .contains(shared.getDisplayText()).contains(HOLDER.displayName());
            return null;
        }, 30, TimeUnit.SECONDS);

        assertThat(settingsChanged).as("the settings-change listener after the key bindings ran").hasValue(1);
        assertThat(names(model.getKeyBindingManager().getAllBindings())).isEqualTo(before);
        assertThat(names(new KeyBindingManager(settings.node("keybindings")).getAllBindings()))
                .as("nothing was stored as cleared")
                .isEqualTo(before);
    }

    private SettingsDialog show(SettingsModel model) {
        SettingsDialog dialog = new SettingsDialog(model);
        shown.add(dialog);
        dialog.selectCategory("keyBindings");
        dialog.show();
        dialog.getDialogPane().applyCss();
        dialog.getDialogPane().layout();
        return dialog;
    }

    private static Map<DawAction, String> names(Map<DawAction, KeyCombination> bindings) {
        Map<DawAction, String> names = new EnumMap<>(DawAction.class);
        bindings.forEach((action, binding) -> names.put(action, binding.getName()));
        return names;
    }

    private Preferences node(String prefix) {
        Preferences node = Preferences.userRoot().node(prefix + "_" + System.nanoTime());
        nodes.add(node);
        return node;
    }
}
