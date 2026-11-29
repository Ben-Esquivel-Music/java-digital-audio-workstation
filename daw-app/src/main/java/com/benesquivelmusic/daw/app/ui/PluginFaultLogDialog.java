package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.plugin.PluginFault;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.plugin.PluginReenabled;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.concurrent.Flow;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Non-modal window that lists {@link PluginFault} events, each with an
 * expandable stack trace and, for an insert's fault, a button that shows the
 * insert's state now.
 *
 * <p>The dialog subscribes to {@link PluginInvocationSupervisor#publisher()}
 * and {@link PluginInvocationSupervisor#reenabled()} and marshals incoming
 * events onto the JavaFX application thread. A row names the insert by its
 * name, channel and position (story 340, ruling R12b). An audio or restart
 * fault whose insert is no longer among its own channel's inserts when it
 * reaches the FX thread gets no row (ruling R7). A row's button is read from
 * its insert each time the list is drawn, which is on a new fault, on a
 * re-enable, and on a click of a button that the edit gate allows, so every
 * row of an insert follows it whichever route re-enabled it: "Re-enable
 * plugin" while a fault holds it bypassed, "Re-enabled" once it runs again,
 * "Plugin removed" once it left its channel; an editor's row has no button.
 * Removing an insert or opening another project draws nothing, so a row can
 * show "Re-enable plugin" for a removed insert until the next draw; its
 * click then re-enables nothing and shows "Plugin removed".</p>
 *
 * <p>With the window's edit gate ({@code MainController.projectActionsAllowed()}),
 * a row's Re-enable is refused while the gate says no, whatever raised it:
 * the slot stays bypassed and the button as it was (PR #989 review
 * 5711460812).</p>
 */
@com.benesquivelmusic.daw.app.ui.dialogs.LegacyDialog(
        "migrate to DawgDialog — story 276 follow-up; not a Dialog "
        + "subclass (controller that builds a Dialog internally)")
public final class PluginFaultLogDialog {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_INSTANT;

    private final Stage stage;
    private final ObservableList<FaultRow> rows = FXCollections.observableArrayList();
    private final ListView<FaultRow> list = new ListView<>(rows);
    private final PluginInvocationSupervisor supervisor;
    private final BooleanSupplier projectActionsAllowed;
    private final EventSubscriber<PluginFault> faultSubscriber = new EventSubscriber<>(this::addFault);
    private final EventSubscriber<PluginReenabled> reenabledSubscriber = new EventSubscriber<>(_ -> list.refresh());

    /**
     * @param supervisor            the supervisor whose faults the log lists
     * @param projectActionsAllowed the window's edit gate, read on the FX thread by a row's Re-enable;
     *                              must not be {@code null}
     */
    public PluginFaultLogDialog(PluginInvocationSupervisor supervisor, BooleanSupplier projectActionsAllowed) {
        this.supervisor = supervisor;
        this.projectActionsAllowed = Objects.requireNonNull(projectActionsAllowed,
                "projectActionsAllowed must not be null");
        this.stage = new Stage();
        stage.setTitle("Plugin Fault Log");
        stage.initModality(Modality.NONE);

        list.setCellFactory(_ -> new FaultCell());
        list.setPlaceholder(new Label("No plugin faults recorded this session."));

        Label footnote = new Label(
                "This log records exceptions and some JVM errors thrown by "
                        + "plugin audio code. Native segfaults (for example in "
                        + "FFM downcalls) cannot be caught here, and severe JVM "
                        + "failures such as OOM may leave the process too "
                        + "unstable to log reliably.");
        footnote.setWrapText(true);
        footnote.setPadding(new Insets(6, 8, 0, 8));
        footnote.getStyleClass().add("plugin-fault-footnote");

        BorderPane root = new BorderPane(list);
        root.setBottom(footnote);
        root.setPadding(new Insets(8));
        stage.setScene(new Scene(root, 720, 480));

        // Keep the subscriptions for the lifetime of this dialog instance so
        // the same dialog can be hidden and shown again via showDialog()
        // without losing fault events. Cleanup is handled by close().
        supervisor.publisher().subscribe(faultSubscriber);
        supervisor.reenabled().subscribe(reenabledSubscriber);
    }

    /** Brings the dialog to the front, creating/showing the stage as needed. */
    public void showDialog() {
        if (!stage.isShowing()) {
            stage.show();
        }
        stage.toFront();
        stage.requestFocus();
    }

    /**
     * Closes the dialog stage and cancels the subscriptions so the
     * publishers do not retain a reference to this instance after close.
     */
    public void close() {
        faultSubscriber.cancel();
        reenabledSubscriber.cancel();
        stage.close();
    }

    /** FX thread: a row for {@code fault}, unless it is an insert's and the insert has left the graph. */
    private void addFault(PluginFault fault) {
        if (fault.source() != PluginFault.Source.EDITOR
                && (fault.slot() == null || !fault.slot().isInGraph())) {
            return;
        }
        rows.addFirst(new FaultRow(fault));
        list.refresh();
    }

    private static String header(PluginFault fault) {
        String when = fault.clock() == null ? "" : TIME.format(fault.clock());
        String subject = fault.source() == PluginFault.Source.EDITOR
                ? fault.location().slotName() + " editor"
                : fault.location().label();
        return when + " — " + subject + " — "
                + fault.exceptionClass() + (fault.message() == null ? "" : ": " + fault.message());
    }

    /** The button as the row's insert is now. */
    private static void showInsertState(Button button, InsertSlot slot) {
        if (!slot.isInGraph()) {
            button.setText("Plugin removed");
            button.setDisable(true);
        } else if (slot.isFaulted()) {
            button.setText("Re-enable plugin");
            button.setDisable(false);
        } else {
            button.setText("Re-enabled");
            button.setDisable(true);
        }
    }

    private record FaultRow(PluginFault fault) {
    }

    /** Hands each event to the FX thread. */
    private static final class EventSubscriber<T> implements Flow.Subscriber<T> {
        private final Consumer<T> onFx;
        private volatile Flow.Subscription subscription;

        EventSubscriber(Consumer<T> onFx) {
            this.onFx = onFx;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(T item) {
            FxDispatcher.runOnFx(() -> onFx.accept(item));
        }

        @Override
        public void onError(Throwable throwable) {
            // Publisher errors should not happen in practice; requesting more
            // would be pointless if the publisher is broken.
        }

        @Override
        public void onComplete() {
        }

        void cancel() {
            Flow.Subscription current = subscription;
            if (current != null) {
                current.cancel();
            }
        }
    }

    private final class FaultCell extends ListCell<FaultRow> {

        private final Button reenable = new Button();

        FaultCell() {
            reenable.setOnAction(_ -> {
                FaultRow row = getItem();
                if (row == null || !projectActionsAllowed.getAsBoolean()) {
                    return;
                }
                InsertSlot slot = row.fault().slot();
                if (slot.isInGraph() && slot.isFaulted()) {
                    supervisor.reenable(slot);
                }
                showInsertState(reenable, slot);
                list.refresh();
            });
        }

        @Override
        protected void updateItem(FaultRow row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            PluginFault f = row.fault();

            Label header = new Label(header(f));
            header.setWrapText(true);
            header.getStyleClass().add("plugin-fault-header");

            TextArea stack = new TextArea(f.stackTrace());
            stack.setEditable(false);
            stack.setWrapText(false);
            stack.setPrefRowCount(6);

            TitledPane details = new TitledPane("Stack trace", stack);
            details.setExpanded(false);

            VBox body = new VBox(4, header, details);
            if (f.source() != PluginFault.Source.EDITOR && f.slot() != null) {
                showInsertState(reenable, f.slot());
                HBox actions = new HBox(6, reenable);
                actions.setPadding(new Insets(4, 0, 0, 0));
                body.getChildren().add(actions);
            }
            body.setPadding(new Insets(6));
            setText(null);
            setGraphic(body);
        }
    }
}
