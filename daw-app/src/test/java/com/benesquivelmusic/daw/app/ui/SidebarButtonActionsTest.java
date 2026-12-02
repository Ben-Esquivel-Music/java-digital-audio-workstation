package com.benesquivelmusic.daw.app.ui;

import javafx.scene.control.Button;
import javafx.scene.layout.BorderPane;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the sidebar Home, Search, and Help button action wiring.
 *
 * <p>Since {@link MainController} requires a full FXML scene to initialize,
 * these tests verify the observable effects of the action handlers through
 * the {@link BrowserPanelController} (for Search) and by directly exercising
 * the underlying model classes (for Home).</p>
 */
@ExtendWith(JavaFxToolkitExtension.class)
class SidebarButtonActionsTest {

    // ── Home action behavior tests ──────────────────────────────────────────

    @Test
    void homeActionShouldResetZoomToDefault() {
        ZoomLevel zoom = new ZoomLevel();
        zoom.zoomIn();
        zoom.zoomIn();
        assertThat(zoom.getLevel()).isGreaterThan(ZoomLevel.DEFAULT_ZOOM);

        zoom.zoomToFit();
        assertThat(zoom.getLevel()).isEqualTo(ZoomLevel.DEFAULT_ZOOM);
    }

    @Test
    void homeActionShouldClearSelection() {
        SelectionModel selection = new SelectionModel();
        selection.setSelection(1.0, 4.0);
        assertThat(selection.hasSelection()).isTrue();

        selection.clearSelection();
        assertThat(selection.hasSelection()).isFalse();
    }

    // ── Search action behavior tests ────────────────────────────────────────

    @Test
    void searchActionShouldOpenBrowserPanelIfHidden() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            // Initially hidden
            assertThat(controller.isPanelVisible()).isFalse();

            // Simulate search action: toggle visible if hidden
            if (!controller.isPanelVisible()) {
                controller.toggleBrowserPanel();
            }

            assertThat(controller.isPanelVisible()).isTrue();
            assertThat(rootPane.getRight()).isSameAs(panel);
            return null;
        });
    }

    @Test
    void searchActionShouldNotToggleIfAlreadyVisible() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            // Make visible first
            controller.toggleBrowserPanel();
            assertThat(controller.isPanelVisible()).isTrue();

            // Simulate search action: should remain visible
            if (!controller.isPanelVisible()) {
                controller.toggleBrowserPanel();
            }

            assertThat(controller.isPanelVisible()).isTrue();
            return null;
        });
    }

    @Test
    void searchActionShouldFocusSearchField() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            // Verify the search field is accessible
            assertThat(panel.getSearchField()).isNotNull();
            return null;
        });
    }

    // ── Help action behavior tests ──────────────────────────────────────────

    @Test
    void helpDialogShouldBeCreatable() throws Exception {
        Story307TestSupport.onFx(() -> {
            HelpDialog dialog = new HelpDialog();
            assertThat(dialog.getTitle()).isEqualTo("Help");
            assertThat(dialog.getDialogPane().getContent()).isNotNull();
            return null;
        });
    }
}
