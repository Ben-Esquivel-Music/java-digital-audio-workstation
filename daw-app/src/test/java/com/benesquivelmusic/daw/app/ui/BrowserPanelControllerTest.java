package com.benesquivelmusic.daw.app.ui;

import javafx.scene.control.Button;
import javafx.scene.layout.BorderPane;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(JavaFxToolkitExtension.class)
class BrowserPanelControllerTest {

    @Test
    void shouldRejectNullBrowserPanel() throws Exception {
        Story307TestSupport.onFx(() -> {
            assertThatThrownBy(() -> new BrowserPanelController(
                    null, new Button(), new BorderPane()))
                    .isInstanceOf(NullPointerException.class);
            return null;
        });
    }

    @Test
    void shouldRejectNullButton() throws Exception {
        Story307TestSupport.onFx(() -> {
            assertThatThrownBy(() -> new BrowserPanelController(
                    new BrowserPanel(), null, new BorderPane()))
                    .isInstanceOf(NullPointerException.class);
            return null;
        });
    }

    @Test
    void shouldRejectNullRootPane() throws Exception {
        Story307TestSupport.onFx(() -> {
            assertThatThrownBy(() -> new BrowserPanelController(
                    new BrowserPanel(), new Button(), null))
                    .isInstanceOf(NullPointerException.class);
            return null;
        });
    }

    @Test
    void shouldStartWithPanelHidden() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            assertThat(controller.isPanelVisible()).isFalse();
            assertThat(rootPane.getRight()).isNull();
            return null;
        });
    }

    @Test
    void shouldTogglePanelVisible() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            // Toggle on
            controller.toggleBrowserPanel();
            assertThat(controller.isPanelVisible()).isTrue();
            assertThat(rootPane.getRight()).isSameAs(panel);
            return null;
        });
    }

    @Test
    void shouldTogglePanelBackToHidden() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            // Toggle on then off
            controller.toggleBrowserPanel();
            assertThat(controller.isPanelVisible()).isTrue();

            controller.toggleBrowserPanel();
            assertThat(controller.isPanelVisible()).isFalse();
            return null;
        });
    }

    @Test
    void shouldAddActiveStyleWhenPanelVisible() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            controller.toggleBrowserPanel();
            assertThat(button.getStyleClass()).contains("toolbar-button-active");
            return null;
        });
    }

    @Test
    void shouldRemoveActiveStyleWhenPanelHidden() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            assertThat(button.getStyleClass()).doesNotContain("toolbar-button-active");
            return null;
        });
    }

    @Test
    void shouldWireButtonOnAction() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            assertThat(button.getOnAction()).isNotNull();
            return null;
        });
    }

    @Test
    void shouldReturnBrowserPanel() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);

            assertThat(controller.getBrowserPanel()).isSameAs(panel);
            return null;
        });
    }

    @Test
    void shouldInvokeVisibilityChangedCallbackOnToggle() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            boolean[] callbackInvoked = {false};
            controller.setOnVisibilityChanged(() -> callbackInvoked[0] = true);

            controller.toggleBrowserPanel();
            assertThat(callbackInvoked[0]).isTrue();
            return null;
        });
    }

    @Test
    void shouldNotFailWithoutVisibilityChangedCallback() throws Exception {
        Story307TestSupport.onFx(() -> {
            BrowserPanel panel = new BrowserPanel();
            Button button = new Button("Library");
            BorderPane rootPane = new BorderPane();
            BrowserPanelController controller = new BrowserPanelController(panel, button, rootPane);
            controller.initialize();

            // No callback set — should not throw
            controller.toggleBrowserPanel();
            assertThat(controller.isPanelVisible()).isTrue();
            return null;
        });
    }
}
