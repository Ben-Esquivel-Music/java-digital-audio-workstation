package com.benesquivelmusic.daw.app.ui;

import javafx.scene.control.Alert;

/**
 * The notice shown when the Render Queue opens on the jobs a previous session
 * saved (studio-engineer ruling R14). A job's render settings are not saved
 * with the queue, so nothing can be resumed and there is nothing to choose:
 * the saved list is deleted before the notice is shown, and its one button,
 * OK, is what Escape, Enter and the window's close box give.
 */
final class SavedRenderQueuePrompt {

    private SavedRenderQueuePrompt() {
    }

    /**
     * Builds the notice, unshown, for {@code jobCount} saved jobs. FX thread.
     *
     * @param jobCount how many jobs the saved list held
     * @return the notice; the caller sets its owner and theme and shows it
     */
    static Alert build(int jobCount) {
        Alert notice = new Alert(Alert.AlertType.INFORMATION);
        notice.setTitle("Render Queue");
        notice.setHeaderText("Found " + jobCount + " job(s) from previous session");
        notice.setContentText("These jobs could not be resumed: a job's render settings are not saved with the queue."
                + " They have been removed from the list.");
        return notice;
    }
}
