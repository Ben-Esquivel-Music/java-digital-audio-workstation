package com.benesquivelmusic.daw.app.ui.dialogs;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;

import java.util.List;
import java.util.Objects;

/**
 * JavaFX's closing rule, and construction helpers for content-owned
 * {@link DawgDialog} hosts.
 *
 * <p>JavaFX refuses to close a dialog without an answer (Escape, the
 * window's close box, {@code close()} while the result is {@code null})
 * unless {@link #isDismissible(DialogPane)} holds. A host whose content owns
 * the visible footer therefore carries one hidden {@link ButtonType#CANCEL}:
 * it is lifecycle plumbing for the window close request, the header close
 * glyph, and programmatic {@code close()}. It is never another visible
 * action. A keyboard Escape does not reach such a dialog: the hidden button's
 * scene accelerator takes the key (future story 414). {@link DawgDialog}
 * installs the button itself, when it shows, on a dialog that would
 * otherwise trap the person.</p>
 */
public final class DialogDismissibility {

    private DialogDismissibility() {
        // utility class
    }

    /**
     * Whether JavaFX lets the dialog of {@code pane} close without an answer
     * (its {@code FXDialog.requestPermissionToClose}): the pane has exactly
     * one button, or a button whose data is a cancel button
     * ({@link ButtonBar.ButtonData#isCancelButton()}: {@code CANCEL_CLOSE},
     * which {@link ButtonType#CANCEL} and {@link ButtonType#CLOSE} carry, or
     * {@code NO}).
     *
     * @param pane the dialog's pane; must not be {@code null}
     * @return whether JavaFX grants a close without an answer: the window's close box,
     *         {@code close()}, and Escape when no hidden cancel button takes the key first
     */
    public static boolean isDismissible(DialogPane pane) {
        List<ButtonType> buttons = Objects.requireNonNull(pane, "pane must not be null").getButtonTypes();
        if (buttons.size() == 1) {
            return true;
        }
        for (ButtonType button : buttons) {
            if (button != null && button.getButtonData() != null && button.getButtonData().isCancelButton()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Installs one invisible, unmanaged cancel-data button.
     *
     * <p>{@link DawgDialog} initially owns a fully wired header close glyph.
     * Adding a cancel-data button normally retracts it because a visible
     * footer Cancel makes the glyph redundant. This helper captures and
     * restores that same node after hiding the plumbing button, preserving
     * the glyph's existing action, accessibility text, and style without
     * weakening the visible-footer rule. Repeated installation reuses the
     * existing canonical {@link ButtonType#CANCEL} button.</p>
     *
     * @param dialog the content-owned host; must not be {@code null}
     * @return the installed hidden button
     */
    public static Button installHiddenCancel(DawgDialog<?> dialog) {
        Objects.requireNonNull(dialog, "dialog must not be null");
        Node contentOwnedCloseGlyph = dialog.getGraphic();

        if (!dialog.getDialogPane().getButtonTypes().contains(ButtonType.CANCEL)) {
            dialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
        }
        Button hiddenCancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
        hiddenCancel.setVisible(false);
        hiddenCancel.setManaged(false);

        if (contentOwnedCloseGlyph != null && dialog.getGraphic() == null) {
            dialog.setGraphic(contentOwnedCloseGlyph);
        }
        return hiddenCancel;
    }
}
