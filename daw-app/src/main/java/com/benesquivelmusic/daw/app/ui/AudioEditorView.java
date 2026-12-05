package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.display.WaveformDisplay;
import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.icons.IconNode;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.track.Track;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.control.Label;

/**
 * Audio waveform editor view for clip-level audio editing.
 *
 * <p>Provides a {@link WaveformDisplay} component with trim and
 * fade-in/fade-out handle buttons. Zoom controls live in the parent
 * {@link EditorView} toolbar and currently only affect the MIDI sub-view.</p>
 */
final class AudioEditorView extends VBox {

    private static final double TOOLBAR_ICON_SIZE = 14;

    private final WaveformDisplay waveformDisplay;
    private final Button trimBtn;
    private final Button fadeInBtn;
    private final Button fadeOutBtn;

    private Runnable onTrimAction;
    private Runnable onFadeInAction;
    private Runnable onFadeOutAction;

    private final Label clipNameLabel;
    private final Label clipStatusLabel;

    private Track selectedTrack;
    private AudioClip shownClip;

    /**
     * Creates a new audio editor view with waveform display and audio handles.
     */
    AudioEditorView() {
        Label audioLabel = new Label("Audio Waveform");
        audioLabel.getStyleClass().add("panel-header");
        audioLabel.setGraphic(IconNode.of(DawIcon.WAVEFORM, 14));
        audioLabel.setPadding(new Insets(0, 0, 4, 0));

        clipNameLabel = new Label();
        clipNameLabel.getStyleClass().add("panel-header");
        clipNameLabel.setPadding(new Insets(0, 0, 4, 0));
        HBox headerRow = new HBox(8, audioLabel, clipNameLabel);
        headerRow.setAlignment(Pos.CENTER_LEFT);

        waveformDisplay = new WaveformDisplay();
        waveformDisplay.setPrefHeight(200);
        waveformDisplay.setMinHeight(100);

        clipStatusLabel = new Label();
        clipStatusLabel.getStyleClass().add("placeholder-label");
        clipStatusLabel.setVisible(false);
        clipStatusLabel.setMouseTransparent(true);
        StackPane waveformArea = new StackPane(waveformDisplay, clipStatusLabel);
        VBox.setVgrow(waveformArea, Priority.ALWAYS);

        // Audio handle buttons
        trimBtn = new Button("Trim");
        trimBtn.setGraphic(IconNode.of(DawIcon.TRIM, TOOLBAR_ICON_SIZE));
        trimBtn.setTooltip(new Tooltip("Trim 10% off each end of this clip"));
        trimBtn.getStyleClass().add("editor-tool-button");
        trimBtn.setOnAction(event -> {
            if (onTrimAction != null) {
                onTrimAction.run();
            }
        });

        fadeInBtn = new Button("Fade In");
        fadeInBtn.setGraphic(IconNode.of(DawIcon.FADE_IN, TOOLBAR_ICON_SIZE));
        fadeInBtn.setTooltip(new Tooltip("Apply a 2-beat fade in to this clip"));
        fadeInBtn.getStyleClass().add("editor-tool-button");
        fadeInBtn.setOnAction(event -> {
            if (onFadeInAction != null) {
                onFadeInAction.run();
            }
        });

        fadeOutBtn = new Button("Fade Out");
        fadeOutBtn.setGraphic(IconNode.of(DawIcon.FADE_OUT, TOOLBAR_ICON_SIZE));
        fadeOutBtn.setTooltip(new Tooltip("Apply a 2-beat fade out to this clip"));
        fadeOutBtn.getStyleClass().add("editor-tool-button");
        fadeOutBtn.setOnAction(event -> {
            if (onFadeOutAction != null) {
                onFadeOutAction.run();
            }
        });

        updateAudioHandleButtons();

        HBox handles = new HBox(4, trimBtn, fadeInBtn, fadeOutBtn);
        handles.setAlignment(Pos.CENTER_LEFT);
        handles.setPadding(new Insets(4, 0, 0, 0));
        handles.getStyleClass().add("editor-audio-handles");

        getChildren().addAll(headerRow, waveformArea, handles);
        setSpacing(4);
        VBox.setVgrow(this, Priority.ALWAYS);
    }

    // ── Accessors (for testing and delegation) ──────────────────────────────

    WaveformDisplay getWaveformDisplay() {
        return waveformDisplay;
    }

    Button getTrimButton() {
        return trimBtn;
    }

    Button getFadeInButton() {
        return fadeInBtn;
    }

    Button getFadeOutButton() {
        return fadeOutBtn;
    }

    Label getClipNameLabel() {
        return clipNameLabel;
    }

    Label getClipStatusLabel() {
        return clipStatusLabel;
    }

    // ── Tool state ──────────────────────────────────────────────────────────

    void setActiveEditTool(EditTool tool) {
        Cursor cursor = switch (tool) {
            case POINTER -> Cursor.DEFAULT;
            case PENCIL -> Cursor.CROSSHAIR;
            case ERASER -> Cursor.HAND;
            default -> Cursor.DEFAULT;
        };
        waveformDisplay.setCursor(cursor);
    }

    // ── Audio handle callbacks ──────────────────────────────────────────────

    void setOnTrimAction(Runnable handler) {
        this.onTrimAction = handler;
    }

    void setOnFadeInAction(Runnable handler) {
        this.onFadeInAction = handler;
    }

    void setOnFadeOutAction(Runnable handler) {
        this.onFadeOutAction = handler;
    }

    // ── Clip state ──────────────────────────────────────────────────────────

    /**
     * Shows {@code track} with no clip: the panel is cleared and the handle
     * buttons are disabled, as they act only on a shown clip (342-R8).
     *
     * @param track the track, or {@code null}
     */
    void setSelectedTrack(Track track) {
        showClip(track, null);
    }

    /**
     * Names {@code clip} and enables the handle buttons for it; the waveform
     * itself is fed by {@link EditorWaveformFeed}. A {@code null} clip clears
     * the panel, its name and its status word.
     *
     * @param track the clip's track, or {@code null}
     * @param clip  the clip to show, or {@code null}
     */
    void showClip(Track track, AudioClip clip) {
        boolean sameClip = clip != null && clip == shownClip;
        this.selectedTrack = track;
        this.shownClip = clip;
        clipNameLabel.setText(clip != null ? clip.getName() : "");
        if (!sameClip) {
            showClipStatus(null);
            waveformDisplay.setWaveformData(null);
            waveformDisplay.hideCursor();
        }
        updateAudioHandleButtons();
    }

    /**
     * Shows a word over the panel for a clip without audio (the arrangement's
     * Loading or Offline wording), or removes it.
     *
     * @param text the word, or {@code null} for none
     */
    void showClipStatus(String text) {
        clipStatusLabel.setText(text != null ? text : "");
        clipStatusLabel.setVisible(text != null);
    }

    Track getSelectedTrack() {
        return selectedTrack;
    }

    AudioClip getShownClip() {
        return shownClip;
    }

    /**
     * Stops the embedded {@link WaveformDisplay}'s render loop and
     * releases its off-heap surface. Must be called from the JavaFX
     * Application Thread. Safe to call multiple times.
     */
    void dispose() {
        waveformDisplay.dispose();
    }

    private void updateAudioHandleButtons() {
        boolean disabled = shownClip == null || selectedTrack == null;
        trimBtn.setDisable(disabled);
        fadeInBtn.setDisable(disabled);
        fadeOutBtn.setDisable(disabled);
    }
}
