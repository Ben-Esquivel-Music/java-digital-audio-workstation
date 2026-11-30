package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.vm.ProjectVM;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioEngine;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.midi.MidiNoteData;
import com.benesquivelmusic.daw.core.persistence.ProjectManager;
import com.benesquivelmusic.daw.core.plugin.PluginRegistry;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.ScrollBar;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import org.mockito.MockedConstruction;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.prefs.Preferences;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;

/** The real arrangement from main-view.fxml and its production controller wiring, without starting a device. */
final class ArrangementNavigationFixture implements AutoCloseable {
    final MainController main = new MainController();
    final DawProject project;
    final BorderPane root;
    final Scene scene;
    final ArrangementCanvas canvas;
    final ViewNavigationController navigation;
    final TimelineRuler ruler;
    final ArrangementMinimap minimap;
    final ArrangementTrackRows rows;
    final ScrollBar horizontal;
    final ScrollBar vertical;
    final Label status;
    final Menu window;
    final ContextMenu context;
    final KeyBindingManager keys;
    private final TrackStripController strips;
    private final ProjectVM projectVM;
    private final FxDispatcher dispatcher = new FxDispatcher();

    ArrangementNavigationFixture(DawProject project) throws Exception {
        this(project, DawView.ARRANGEMENT);
    }

    ArrangementNavigationFixture(DawProject project, DawView activeView) throws Exception {
        this.project = project;
        URL location = Objects.requireNonNull(getClass().getResource("main-view.fxml"));
        FXMLLoader loader = new FXMLLoader(location);
        try (InputStream stream = location.openStream()) {
            String fxml = new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("\\s+fx:controller=\"[^\"]*\"", "")
                    .replaceAll("\\s+onAction=\"#[^\"]*\"", "");
            root = loader.load(new ByteArrayInputStream(fxml.getBytes(StandardCharsets.UTF_8)));
        }
        for (Field field : MainController.class.getDeclaredFields()) {
            if (field.isAnnotationPresent(FXML.class)) {
                field.setAccessible(true);
                field.set(main, loader.getNamespace().get(field.getName()));
            }
        }
        scene = new Scene(root, 1400, 760);
        root.resize(scene.getWidth(), scene.getHeight());
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("styles.css")).toExternalForm());
        rows = (ArrangementTrackRows) loader.getNamespace().get("trackListPanel");
        horizontal = (ScrollBar) loader.getNamespace().get("arrangementHorizontalScroll");
        vertical = (ScrollBar) loader.getNamespace().get("arrangementVerticalScroll");
        minimap = (ArrangementMinimap) loader.getNamespace().get("arrangementMinimap");
        status = (Label) loader.getNamespace().get("statusBarLabel");

        Preferences preferences = mock(Preferences.class);
        keys = new KeyBindingManager(preferences);
        projectVM = new ProjectVM(project, dispatcher);
        install("project", project);
        install("projectManager", mock(ProjectManager.class));
        install("projectVM", projectVM);
        install("activeView", activeView);
        install("fxDispatcher", dispatcher);
        install("toolbarStateStore", new ToolbarStateStore(preferences));
        install("keyBindingManager", keys);
        install("undoManager", new UndoManager());
        install("pluginRegistry", mock(PluginRegistry.class));
        install("audioEngine", mock(AudioEngine.class));
        install("sessionInputSelection", new StubSessionInputSelection());
        install("notificationBar", new NotificationBar());
        install("animationController", mock(AnimationController.class));
        install("audioImportController", mock(AudioImportController.class));
        call("createViewNavigationController");
        navigation = read("viewNavigationController", ViewNavigationController.class);
        navigation.setMixerView(mock(MixerView.class));
        navigation.initializeZoomControls();
        call("rebuildTrackControlWiring");
        call("createTrackStripController");
        strips = read("trackStripController", TrackStripController.class);
        for (Track track : project.getTracks()) {
            strips.addTrackToUI(track);
        }
        call("createArrangementCanvas");
        canvas = read("arrangementCanvas", ArrangementCanvas.class);
        ruler = read("timelineRuler", TimelineRuler.class);

        // Window menu commands are real. The workspaces menu normally seeds the user's settings directory.
        try (MockedConstruction<WorkspaceManager> ignored = mockConstruction(WorkspaceManager.class)) {
            call("createMenuBar");
        }
        MenuBar bar = read("menuBarController", DawMenuBarController.class).getMenuBar();
        window = bar.getMenus().stream().filter(menu -> "Window".equals(menu.getText())).findFirst().orElseThrow();
        context = strips.buildTrackContextMenu(project.getTracks().getFirst(), new Label(),
                (HBox) rows.getChildren().getFirst());
        call("createKeyboardShortcutController");
        read("keyboardShortcutController", KeyboardShortcutController.class).register(scene);
        settle();
    }

    static DawProject largeSession() {
        DawProject project = new DawProject("200 bars", AudioFormat.CD_QUALITY);
        Track first = project.createAudioTrack("Start");
        first.addClip(new AudioClip("Count in", 0, 4, null));
        for (int i = 1; i < 39; i++) {
            project.createAudioTrack("Track " + (i + 1));
        }
        Track last = project.createMidiTrack("End");
        last.getMidiClip().addNote(MidiNoteData.of(60, 796 * 4, 4 * 4, 96));
        return project;
    }

    void settle() {
        root.applyCss();
        root.layout();
        root.layout();
    }

    void tickPlayhead() throws Exception {
        call("tickArrangementOverlays");
    }

    @Override public void close() {
        strips.dispose();
        main.trackControlWiring().dispose();
        projectVM.dispose();
        dispatcher.dispose();
    }

    void install(String name, Object value) throws ReflectiveOperationException {
        Field field = MainController.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(main, value);
    }

    private <T> T read(String name, Class<T> type) throws ReflectiveOperationException {
        Field field = MainController.class.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(main));
    }

    private void call(String name) throws ReflectiveOperationException {
        Method method = MainController.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(main);
    }
}
