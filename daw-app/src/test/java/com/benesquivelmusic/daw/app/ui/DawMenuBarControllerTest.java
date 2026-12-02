package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.plugin.BuiltInDawPlugin;
import com.benesquivelmusic.daw.core.project.DawProject;
import javafx.application.Platform;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.prefs.Preferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link DawMenuBarController}.
 *
 * <p>Verifies menu structure, item counts, accelerator presence, and
 * disabled-state synchronization without requiring a live scene graph.</p>
 */
@ExtendWith(JavaFxToolkitExtension.class)
class DawMenuBarControllerTest {
    private static final List<String> MENU_TITLES = List.of("File", "Edit", "Tracks", "Clip", "Plugins", "Window", "Help");

    private void runOnFxThread(Runnable action) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable thrown) {
                failure.set(thrown);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        if (failure.get() != null) throw new AssertionError("FX action failed", failure.get());
    }

    @Test
    void anAssertionOnTheFxThreadIsReportedToTheCallingTest() {
        AssertionError failure = new AssertionError("injected FX assertion");
        assertThatThrownBy(() -> runOnFxThread(() -> { throw failure; }))
                .isInstanceOf(AssertionError.class).hasCause(failure);
    }

    /**
     * Builds a controller from a {@link StubHost}: the host supplies the
     * action callbacks ({@link DawMenuBarController.MenuActions}) and its
     * mutable state fields back the six live enablement suppliers (story 293
     * retired the cascade-feeding {@code Host} state queries).
     */
    private DawMenuBarController newController(StubHost host) {
        return new DawMenuBarController(
                host, freshKeyBindingManager(),
                () -> host.dirty,
                () -> host.canUndo,
                () -> host.canRedo,
                () -> host.clipboard,
                () -> host.selection,
                () -> !host.project.getTracks().isEmpty(),
                () -> host.unresolvedAssets,
                () -> host.closeProjectAvailable);
    }

    /**
     * Minimal stub host that records invocations and provides configurable
     * state for menu sync tests.
     */
    static final class StubHost implements DawMenuBarController.MenuActions {
        private final DawProject project =
                new DawProject("Test", AudioFormat.STUDIO_QUALITY);
        boolean dirty;
        boolean canUndo;
        boolean canRedo;
        boolean clipboard;
        boolean selection;
        boolean unresolvedAssets;
        boolean closeProjectAvailable;

        int newProjectCalls;
        int openProjectCalls;
        int saveProjectCalls;
        int saveProjectAsCalls;
        int recentProjectsCalls;
        int importSessionCalls;
        int exportSessionCalls;
        int importAudioCalls;
        int undoCalls;
        int redoCalls;
        int copyCalls;
        int cutCalls;
        int pasteCalls;
        int duplicateCalls;
        int deleteCalls;
        int toggleSnapCalls;
        int managePluginsCalls;
        int settingsCalls;
        int activateBuiltInPluginCalls;
        Class<? extends BuiltInDawPlugin> lastActivatedPluginClass;
        int switchViewCalls;
        int toggleBrowserCalls;
        int toggleHistoryCalls;
        int toggleNotificationsCalls;
        int toggleVisualizationsCalls;
        int helpCalls;

        @Override public void onNewProject() { newProjectCalls++; }
        @Override public void onOpenProject() { openProjectCalls++; }
        @Override public void onSaveProject() { saveProjectCalls++; }
        @Override public void onSaveProjectAs() { saveProjectAsCalls++; }
        int closeProjectCalls;
        int exitCalls;
        /** What Close Project does besides counting: a test delegates it as MainController does (story 333). */
        Runnable closeProjectAction = () -> { };
        /** What Exit does besides counting: a test delegates it as MainController does (story 333). */
        Runnable exitAction = () -> { };
        @Override public void onCloseProject() { closeProjectCalls++; closeProjectAction.run(); }
        @Override public void onExit() { exitCalls++; exitAction.run(); }
        @Override public void onRecentProjects() { recentProjectsCalls++; }
        @Override public void onImportSession() { importSessionCalls++; }
        @Override public void onExportSession() { exportSessionCalls++; }
        @Override public void onImportAudioFile() { importAudioCalls++; }
        @Override public void onUndo() { undoCalls++; }
        @Override public void onRedo() { redoCalls++; }
        @Override public void onCopy() { copyCalls++; }
        @Override public void onCut() { cutCalls++; }
        @Override public void onPaste() { pasteCalls++; }
        @Override public void onDuplicate() { duplicateCalls++; }
        @Override public void onDeleteSelection() { deleteCalls++; }
        @Override public void onToggleSnap() { toggleSnapCalls++; }
        @Override public void onManagePlugins() { managePluginsCalls++; }
        @Override public void onOpenSettings() { settingsCalls++; }
        int audioSettingsCalls;
        @Override public void onOpenAudioSettings() { audioSettingsCalls++; }
        @Override public void onActivateBuiltInPlugin(Class<? extends BuiltInDawPlugin> pluginClass) {
            activateBuiltInPluginCalls++;
            lastActivatedPluginClass = pluginClass;
        }
        @Override public void onSwitchView(DawView v) { switchViewCalls++; }
        @Override public void onZoomIn() { }
        @Override public void onZoomOut() { }
        @Override public void onZoomToFit() { }
        @Override public void onToggleBrowser() { toggleBrowserCalls++; }
        @Override public void onToggleHistory() { toggleHistoryCalls++; }
        @Override public void onToggleNotificationHistory() { toggleNotificationsCalls++; }
        @Override public void onToggleVisualizations() { toggleVisualizationsCalls++; }
        @Override public void onToggleFoldFocusedTrack() { /* not used in these tests */ }
        @Override public void onToggleFoldSelectedTracks() { /* not used in these tests */ }
        @Override public void onFoldAllAutomation() { /* not used in these tests */ }
        int addTrackFromTemplateCalls;
        int manageTemplatesCalls;
        @Override public void onAddTrackFromTemplate() { addTrackFromTemplateCalls++; }
        @Override public void onManageTemplates() { manageTemplatesCalls++; }
        // Story 035 — freeze entries (not exercised in these structural tests)
        @Override public void onFreezeFocusedTrack() { /* not used */ }
        @Override public void onUnfreezeFocusedTrack() { /* not used */ }
        @Override public void onFreezeSelectedTracks() { /* not used */ }
        @Override public void onUnfreezeSelectedTracks() { /* not used */ }
        // Story 042 — clip stretch / shift entries (not exercised here)
        @Override public void onTimeStretchClip() { /* not used */ }
        @Override public void onPitchShiftClip() { /* not used */ }
        @Override public void onHelp() { helpCalls++; }
        // Story 329 — re-presents the open's missing-assets report
        int relinkMissingAssetsCalls;
        @Override public void onRelinkMissingAssets() { relinkMissingAssetsCalls++; }
    }

    private KeyBindingManager freshKeyBindingManager() {
        Preferences prefs = Preferences.userRoot()
                .node("dawMenuBarTest_" + System.nanoTime());
        return new KeyBindingManager(prefs);
    }

    // ── Constructor null checks ──────────────────────────────────────────────

    @Test
    void shouldRejectNullHost() {
        BooleanSupplier off = () -> false;
        assertThatThrownBy(() -> new DawMenuBarController(
                null, freshKeyBindingManager(), off, off, off, off, off, off, off, off))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldRejectNullKeyBindingManager() {
        BooleanSupplier off = () -> false;
        assertThatThrownBy(() -> new DawMenuBarController(
                new StubHost(), null, off, off, off, off, off, off, off, off))
                .isInstanceOf(NullPointerException.class);
    }

    // ── Menu bar structure ───────────────────────────────────────────────────

    @Test
    void shouldBuildMenuBarWithSevenMenus() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            MenuBar bar = controller.build();

            assertThat(bar.getMenus()).hasSize(MENU_TITLES.size());
        });
    }

    @Test
    void shouldHaveCorrectMenuTitles() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            MenuBar bar = controller.build();

            List<String> titles = bar.getMenus().stream()
                    .map(Menu::getText).toList();
            assertThat(titles).containsExactlyElementsOf(MENU_TITLES);
        });
    }

    @Test
    void shouldHaveDawMenuBarStyleClass() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            MenuBar bar = controller.build();

            assertThat(bar.getStyleClass()).contains("daw-menu-bar");
        });
    }

    // ── File menu ────────────────────────────────────────────────────────────

    @Test
    void fileMenuShouldHaveExpectedItems() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu fileMenu = controller.getMenuBar().getMenus().getFirst();
            List<String> itemTexts = fileMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).contains(
                    "New Project", "Save Project",
                    "Import Audio File\u2026");
        });
    }

    @Test
    void saveAsSitsRightAfterSaveProjectWithNoShortcutAndDelegatesToItsHostMethod() throws Exception {
        // Story 333 \u2014 ruling R5's menu item, its label from the bundle; R12 #5: no default shortcut.
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller = newController(host);
            controller.build();

            List<MenuItem> items = controller.getMenuBar().getMenus().getFirst().getItems();
            MenuItem save = items.stream().filter(item -> "Save Project".equals(item.getText())).findFirst()
                    .orElseThrow();
            MenuItem saveAs = items.get(items.indexOf(save) + 1);
            assertThat(saveAs.getText()).isEqualTo("Save As\u2026");
            assertThat(saveAs.getAccelerator()).isNull();
            saveAs.fire();

            assertThat(host.saveProjectAsCalls).isEqualTo(1);
            assertThat(host.saveProjectCalls).isZero();
        });
    }

    // ── Edit menu ────────────────────────────────────────────────────────────

    @Test
    void editMenuShouldHaveUndoRedoAndClipboardItems() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            List<String> itemTexts = editMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).contains(
                    "Undo", "Redo", "Copy", "Cut", "Paste",
                    "Duplicate", "Delete Selection", "Toggle Snap");
        });
    }

    @Test
    void editMenuShouldContainSettingsItem() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            List<String> itemTexts = editMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).contains("Settings\u2026");
        });
    }

    @Test
    void editMenuSettingsShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem settings = editMenu.getItems().stream()
                    .filter(item -> "Settings\u2026".equals(item.getText()))
                    .findFirst().orElseThrow();
            settings.fire();

            assertThat(host.settingsCalls).isEqualTo(1);
        });
    }

    @Test
    void editMenuShouldContainAudioSettingsItem() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            List<String> itemTexts = editMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).contains("Audio Settings\u2026");
        });
    }

    @Test
    void editMenuAudioSettingsShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem audioSettings = editMenu.getItems().stream()
                    .filter(item -> "Audio Settings\u2026".equals(item.getText()))
                    .findFirst().orElseThrow();
            audioSettings.fire();

            assertThat(host.audioSettingsCalls).isEqualTo(1);
        });
    }

    // ── Plugins menu ───────────────────────────────────────────────────────

    @Test
    void pluginsMenuShouldContainBuiltInPluginLabels() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            List<String> itemTexts = pluginsMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            List<String> expectedLabels = BuiltInDawPlugin.discoverAll().stream()
                    .map(BuiltInDawPlugin::getMenuLabel)
                    .toList();

            assertThat(itemTexts).containsAll(expectedLabels);
        });
    }

    @Test
    void pluginsMenuShouldContainPluginManagerItem() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            List<String> itemTexts = pluginsMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).contains("Plugin Manager\u2026");
        });
    }

    @Test
    void pluginsMenuShouldNotContainSettingsItem() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            List<String> itemTexts = pluginsMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).doesNotContain("Settings\u2026");
        });
    }

    @Test
    void pluginsMenuShouldHavePluginManagerAsLastNonSeparator() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            List<MenuItem> nonSeparators = pluginsMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .toList();

            assertThat(nonSeparators.getLast().getText()).isEqualTo("Plugin Manager\u2026");
        });
    }

    @Test
    void pluginsMenuShouldGroupPluginsByCategoryWithSeparators() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            long separatorCount = pluginsMenu.getItems().stream()
                    .filter(item -> item instanceof SeparatorMenuItem)
                    .count();

            // Count expected groups (categories with at least one plugin)
            List<BuiltInDawPlugin.MenuEntry> entries = BuiltInDawPlugin.menuEntries();
            long categoryCount = entries.stream()
                    .map(BuiltInDawPlugin.MenuEntry::category)
                    .distinct()
                    .count();

            // Separators: (categoryCount - 1) between groups + 1 before Plugin Manager
            assertThat(separatorCount).isEqualTo(categoryCount);
        });
    }

    @Test
    void pluginsMenuBuiltInPluginShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            // Find the first built-in plugin menu item (not Plugin Manager)
            List<BuiltInDawPlugin.MenuEntry> entries = BuiltInDawPlugin.menuEntries();
            assertThat(entries)
                    .as("menuEntries() must find at least one built-in plugin")
                    .isNotEmpty();
            String firstLabel = entries.getFirst().label();

            MenuItem pluginItem = pluginsMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .filter(item -> firstLabel.equals(item.getText()))
                    .findFirst().orElseThrow();
            pluginItem.fire();

            assertThat(host.activateBuiltInPluginCalls).isEqualTo(1);
        });
    }

    @Test
    void pluginsMenuPluginManagerShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu pluginsMenu = controller.getMenuBar().getMenus().get(4);
            MenuItem managePlugins = pluginsMenu.getItems().stream()
                    .filter(item -> "Plugin Manager\u2026".equals(item.getText()))
                    .findFirst().orElseThrow();
            managePlugins.fire();

            assertThat(host.managePluginsCalls).isEqualTo(1);
        });
    }

    // ── Window menu ──────────────────────────────────────────────────────────

    @Test
    void windowMenuShouldHaveViewSwitchItems() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu windowMenu = controller.getMenuBar().getMenus().get(5);
            List<String> itemTexts = windowMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            assertThat(itemTexts).contains(
                    "Arrangement", "Mixer", "Editor",
                    "Mastering",
                    "Toggle Browser", "Toggle Undo History");
        });
    }

    // ── Help menu ────────────────────────────────────────────────────────────

    @Test
    void helpMenuShouldHaveHelpItem() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu helpMenu = controller.getMenuBar().getMenus().getLast();
            List<String> itemTexts = helpMenu.getItems().stream()
                    .filter(item -> !(item instanceof SeparatorMenuItem))
                    .map(MenuItem::getText)
                    .toList();

            // Story 336 \u2014 Help \u25b8 Open Log Folder follows Help\u2026.
            assertThat(itemTexts).containsExactly("Help\u2026", "Open Log Folder");
        });
    }

    // ── State synchronization ────────────────────────────────────────────────

    @Test
    void saveShouldBeDisabledWhenProjectNotDirty() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.dirty = false;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu fileMenu = controller.getMenuBar().getMenus().getFirst();
            MenuItem save = fileMenu.getItems().stream()
                    .filter(item -> "Save Project".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(save.isDisable()).isTrue();
        });
    }

    @Test
    void saveShouldBeEnabledWhenProjectDirty() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.dirty = true;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu fileMenu = controller.getMenuBar().getMenus().getFirst();
            MenuItem save = fileMenu.getItems().stream()
                    .filter(item -> "Save Project".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(save.isDisable()).isFalse();
        });
    }

    @Test
    void undoShouldBeDisabledWhenNoHistory() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.canUndo = false;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem undo = editMenu.getItems().stream()
                    .filter(item -> "Undo".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(undo.isDisable()).isTrue();
        });
    }

    @Test
    void undoShouldBeEnabledWhenCanUndo() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.canUndo = true;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem undo = editMenu.getItems().stream()
                    .filter(item -> "Undo".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(undo.isDisable()).isFalse();
        });
    }

    @Test
    void copyAndCutShouldBeDisabledWhenNoSelection() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.selection = false;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem copy = editMenu.getItems().stream()
                    .filter(item -> "Copy".equals(item.getText()))
                    .findFirst().orElseThrow();
            MenuItem cut = editMenu.getItems().stream()
                    .filter(item -> "Cut".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(copy.isDisable()).isTrue();
            assertThat(cut.isDisable()).isTrue();
        });
    }

    @Test
    void pasteShouldBeDisabledWhenClipboardEmpty() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.clipboard = false;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem paste = editMenu.getItems().stream()
                    .filter(item -> "Paste".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(paste.isDisable()).isTrue();
        });
    }

    @Test
    void pasteShouldBeEnabledWhenClipboardHasContent() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            host.clipboard = true;
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.syncMenuState();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem paste = editMenu.getItems().stream()
                    .filter(item -> "Paste".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(paste.isDisable()).isFalse();
        });
    }

    /**
     * Story 329 (D15) — "Relink Missing Assets…" sits beside the archive
     * actions, is enabled exactly while the supplier says the open's report
     * has rows, and routes to the host. Run through the fixture's FX helper,
     * which rethrows what the FX action threw.
     */
    @Test
    void relinkMissingAssetsFollowsTheUnresolvedAssetsQueryAndDelegatesToHost() throws Exception {
        OpenProjectFixture.runOnFx(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller = newController(host);
            controller.build();
            List<MenuItem> fileItems = controller.getMenuBar().getMenus().getFirst().getItems();
            MenuItem relink = fileItems.stream()
                    .filter(item -> "Relink Missing Assets…".equals(item.getText()))
                    .findFirst().orElseThrow();
            MenuItem restore = fileItems.stream()
                    .filter(item -> "Restore from Archive…".equals(item.getText()))
                    .findFirst().orElseThrow();
            assertThat(fileItems.indexOf(relink)).as("next to the archive actions")
                    .isEqualTo(fileItems.indexOf(restore) + 1);
            assertThat(relink.isDisable()).as("nothing unresolved").isTrue();

            host.unresolvedAssets = true;
            controller.syncMenuState();
            assertThat(relink.isDisable()).isFalse();
            relink.fire();
            assertThat(host.relinkMissingAssetsCalls).isEqualTo(1);

            host.unresolvedAssets = false;
            controller.syncMenuState();
            assertThat(relink.isDisable()).isTrue();
        });
    }

    // ── Menu item actions ────────────────────────────────────────────────────

    @Test
    void fileMenuNewProjectShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu fileMenu = controller.getMenuBar().getMenus().getFirst();
            MenuItem newProject = fileMenu.getItems().stream()
                    .filter(item -> "New Project".equals(item.getText()))
                    .findFirst().orElseThrow();
            newProject.fire();

            assertThat(host.newProjectCalls).isEqualTo(1);
        });
    }

    @Test
    void editMenuUndoShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu editMenu = controller.getMenuBar().getMenus().get(1);
            MenuItem undo = editMenu.getItems().stream()
                    .filter(item -> "Undo".equals(item.getText()))
                    .findFirst().orElseThrow();
            undo.fire();

            assertThat(host.undoCalls).isEqualTo(1);
        });
    }

    @Test
    void windowMenuShouldDelegateSwitchView() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu windowMenu = controller.getMenuBar().getMenus().get(5);
            MenuItem arrangement = windowMenu.getItems().stream()
                    .filter(item -> "Arrangement".equals(item.getText()))
                    .findFirst().orElseThrow();
            arrangement.fire();

            assertThat(host.switchViewCalls).isEqualTo(1);
        });
    }

    @Test
    void helpMenuShouldDelegateToHost() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();

            Menu helpMenu = controller.getMenuBar().getMenus().getLast();
            MenuItem help = helpMenu.getItems().stream()
                    .filter(item -> item.getText().startsWith("Help"))
                    .findFirst().orElseThrow();
            help.fire();

            assertThat(host.helpCalls).isEqualTo(1);
        });
    }

    // ── Idempotent build ────────────────────────────────────────────────────

    @Test
    void buildShouldBeIdempotent() throws Exception {
        runOnFxThread(() -> {
            StubHost host = new StubHost();
            DawMenuBarController controller =
                    newController(host);
            controller.build();
            controller.build();

            assertThat(controller.getMenuBar().getMenus()).extracting(Menu::getText)
                    .containsExactlyElementsOf(MENU_TITLES);
        });
    }

    // ── Constants ────────────────────────────────────────────────────────────

    @Test
    void menuIconSizeShouldBe14() {
        assertThat(DawMenuBarController.MENU_ICON_SIZE).isEqualTo(14);
    }
}
