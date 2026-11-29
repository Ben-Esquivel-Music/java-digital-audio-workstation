package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.plugin.PluginText;
import com.benesquivelmusic.daw.core.mixer.InsertLocation;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.plugin.PluginFault;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.plugin.PluginReenabled;

import java.util.Objects;
import java.util.concurrent.Flow;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Connects a {@link PluginInvocationSupervisor} to the notification bar and
 * the {@link PluginFaultLogDialog}.
 *
 * <p>When a plugin faults, a toast names the insert — its name, channel and
 * position — and says what happened to it; its "Open Fault Log" action opens
 * the fault log for the full stack trace and the Re-enable button. When a
 * faulted insert is re-enabled, an INFO notice says so. Each toast checks the
 * insert on the FX thread as it is shown (story 340, rulings R3, R4a, R4b and
 * R7): an audio or restart fault of an insert no longer among its own
 * channel's inserts shows nothing, an audio fault of an insert already
 * re-enabled shows nothing, and a re-enable notice shows only while the
 * insert is back in its chain. An editor's fault is always shown.</p>
 */
public final class PluginFaultUiController {

    private final NotificationBar notificationBar;
    private final PluginFaultLogDialog dialog;
    private final EventSubscriber<PluginFault> faultSubscriber = new EventSubscriber<>(this::showFault);
    private final EventSubscriber<PluginReenabled> reenabledSubscriber = new EventSubscriber<>(this::showReenabled);

    /**
     * The FX-thread marshalling seam (story 289), injected on the production
     * path. May be {@code null} in a pure-unit context (the compatibility
     * constructor defaults it to {@link FxDispatcher#getDefault()});
     * {@link #postFx} tolerates the null.
     */
    private final FxDispatcher fxDispatcher;

    /**
     * Creates a controller that marshals fault toasts onto the FX thread
     * through the {@link FxDispatcher#getDefault() app-scoped default} seam.
     */
    public PluginFaultUiController(PluginInvocationSupervisor supervisor,
                                   NotificationBar notificationBar) {
        this(supervisor, notificationBar, FxDispatcher.getDefault());
    }

    /**
     * Creates a controller with an explicit FX-thread marshalling seam
     * (story 289), whose fault log's Re-enable is never refused.
     *
     * @param supervisor      the plugin invocation supervisor whose faults to surface
     * @param notificationBar the bar that shows fault toasts
     * @param fxDispatcher    the FX-thread marshalling seam, or {@code null} to use
     *                        the {@link FxDispatcher#getDefault() app-scoped default}
     */
    public PluginFaultUiController(PluginInvocationSupervisor supervisor,
                                   NotificationBar notificationBar,
                                   FxDispatcher fxDispatcher) {
        this(supervisor, notificationBar, fxDispatcher, () -> true);
    }

    /**
     * Creates a controller whose fault log reads the window's edit gate: a
     * row's Re-enable is refused while it says no (PR #989 review
     * 5711460812).
     *
     * @param supervisor            the plugin invocation supervisor whose faults to surface
     * @param notificationBar       the bar that shows fault toasts
     * @param fxDispatcher          the FX-thread marshalling seam, or {@code null} to use
     *                              the {@link FxDispatcher#getDefault() app-scoped default}
     * @param projectActionsAllowed the window's edit gate, {@code MainController.projectActionsAllowed()};
     *                              must not be {@code null}
     */
    public PluginFaultUiController(PluginInvocationSupervisor supervisor,
                                   NotificationBar notificationBar,
                                   FxDispatcher fxDispatcher,
                                   BooleanSupplier projectActionsAllowed) {
        Objects.requireNonNull(supervisor, "supervisor must not be null");
        this.notificationBar = Objects.requireNonNull(notificationBar, "notificationBar must not be null");
        // May be null in a pure-unit context; postFx() falls back to the
        // static seam, preserving today's behaviour byte-for-byte.
        this.fxDispatcher = fxDispatcher;
        this.dialog = new PluginFaultLogDialog(supervisor, projectActionsAllowed);
        supervisor.publisher().subscribe(faultSubscriber);
        supervisor.reenabled().subscribe(reenabledSubscriber);
    }

    /**
     * Posts {@code work} to the FX thread through the injected
     * {@link FxDispatcher} when present, else the static app-scoped seam — the
     * null branch reproduces today's behaviour exactly (story 289).
     */
    private void postFx(Runnable work) {
        FxDispatcher.runOnFx(fxDispatcher, work);
    }

    /** Opens the fault log dialog: a fault toast's action and an editor's fault banner open it. */
    public void openFaultLog() {
        dialog.showDialog();
    }

    /**
     * Cancels the toast subscriptions and closes the fault log dialog (which
     * cancels its own subscriptions). Called on application shutdown so the
     * publishers do not retain references after the UI is gone.
     */
    public void dispose() {
        faultSubscriber.cancel();
        reenabledSubscriber.cancel();
        dialog.close();
    }

    /** FX thread: the toast for {@code fault}, if the insert it names still is what the toast says. */
    private void showFault(PluginFault fault) {
        InsertSlot slot = fault.slot();
        InsertLocation location = fault.location();
        switch (fault.source()) {
            case AUDIO -> {
                if (slot != null && slot.isInGraph() && slot.isFaulted()) {
                    showError(audioFaultText(fault));
                }
            }
            case RESTART -> {
                if (slot != null && slot.isInGraph()) {
                    showError(PluginText.text("pluginFault.toast.restartFailed", location.label()));
                }
            }
            case EDITOR -> notificationBar.show(NotificationLevel.WARNING,
                    location.hasPosition()
                            ? PluginText.text("pluginFault.toast.editor", location.slotName(), location.position())
                            : PluginText.text("pluginFault.toast.editor.unplaced", location.slotName()),
                    PluginText.text("pluginFault.action.openLog"), this::openFaultLog);
        }
    }

    private static String audioFaultText(PluginFault fault) {
        String label = fault.location().label();
        if (fault.fatal()) {
            return PluginText.text("pluginFault.toast.bypassed.fatal", label);
        }
        if (fault.faultCountThisSession() >= 2) {
            return PluginText.text("pluginFault.toast.bypassed.repeated", label,
                    String.valueOf(fault.faultCountThisSession()));
        }
        return PluginText.text("pluginFault.toast.bypassed", label);
    }

    private void showError(String message) {
        notificationBar.show(NotificationLevel.ERROR, message,
                PluginText.text("pluginFault.action.openLog"), this::openFaultLog);
    }

    /** FX thread: the re-enable notice, while the insert is back in its chain. */
    private void showReenabled(PluginReenabled event) {
        InsertSlot slot = event.slot();
        if (slot.isInGraph() && !slot.isBypassed()) {
            notificationBar.show(NotificationLevel.INFO,
                    PluginText.text("pluginFault.toast.reenabled", event.location().label()));
        }
    }

    /** Hands each event to the FX thread, where {@code onFx} reads the insert's state as it is then. */
    private final class EventSubscriber<T> implements Flow.Subscriber<T> {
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
            postFx(() -> onFx.accept(item));
        }

        @Override
        public void onError(Throwable throwable) {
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
}
