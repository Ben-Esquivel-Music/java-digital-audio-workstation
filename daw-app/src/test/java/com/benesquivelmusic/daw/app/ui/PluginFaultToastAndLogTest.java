package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;

import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import javafx.stage.Window;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static com.benesquivelmusic.daw.app.ui.SaveFlowFixture.onFx;
import static com.benesquivelmusic.daw.app.ui.SaveFlowFixture.runOnFx;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The fault toasts and the Plugin Fault Log as the person at the desk reads
 * them, over a channel rendered through its chain: a toast names the insert
 * by its name, channel and position, shows once the insert is out of the
 * chain, counts this plugin's errors, announces a re-enable once the insert
 * is back, says that an insert whose restart threw stays bypassed (and
 * nothing of that once a later attempt re-enabled it), asks for
 * a save and a restart after a Java virtual machine error, says nothing for
 * an insert no longer in the graph, and names an editor's fault at WARNING; a
 * log row names the insert, and its button follows the insert whichever route
 * re-enabled it.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class PluginFaultToastAndLogTest {

    private static final int FRAMES = 32;
    private static final long WAIT_SECONDS = 10;

    @TempDir
    Path home;

    /** A toast as the bar recorded it, with the chain's size when it was shown. */
    private record Toast(NotificationLevel level, String message, String action, int chainSize) {
    }

    private final BlockingQueue<Toast> toasts = new LinkedBlockingQueue<>();
    private PluginInvocationSupervisor supervisor;
    private PluginFaultUiController faults;
    private MixerChannel channel;
    private InsertSlot comp;
    private InsertSlot crusher;
    private Crusher crusherProcessor;

    @BeforeEach
    void build() throws Exception {
        supervisor = new PluginInvocationSupervisor(home.resolve("plugin-faults.log"));
        channel = new MixerChannel("Lead Vox");
        channel.setPluginSupervisor(supervisor);
        comp = new InsertSlot("Comp", new Crusher());
        crusherProcessor = new Crusher();
        crusher = new InsertSlot("Crusher", crusherProcessor);
        channel.addInsert(comp);
        channel.addInsert(crusher);
        channel.prepareEffectsChain(1, FRAMES);
        faults = onFx(() -> {
            NotificationBar bar = new NotificationBar();
            bar.setAnimated(false);
            NotificationHistoryService history = new NotificationHistoryService();
            history.addListener(entry -> toasts.add(new Toast(entry.level(), entry.message(),
                    entry.actionLabel().orElse(null), channel.getEffectsChain().size())));
            bar.setHistoryService(history);
            return new PluginFaultUiController(supervisor, bar, new FxDispatcher(), () -> true);
        });
    }

    @AfterEach
    void dispose() throws Exception {
        try {
            runOnFx(faults::dispose);
        } finally {
            supervisor.close();
        }
    }

    @Test
    void aFaultToastNamesTheInsertOnceItIsOutOfTheChainCountsTheErrorsAndAReenableIsAnnouncedOnceItIsBack()
            throws Exception {
        crusherProcessor.fail = true;
        renderBlock();

        Toast bypassed = nextToast();
        assertThat(bypassed.level()).isEqualTo(NotificationLevel.ERROR);
        assertThat(bypassed.message()).isEqualTo("Crusher (Lead Vox / Insert 2) was bypassed after an error.");
        assertThat(bypassed.action()).isEqualTo("Open Fault Log");
        assertThat(bypassed.chainSize()).as("shown once the insert was out of the chain").isEqualTo(1);

        crusherProcessor.fail = false;
        runOnFx(() -> channel.setInsertBypassed(1, false));
        Toast reenabled = nextToast();
        assertThat(reenabled.level()).isEqualTo(NotificationLevel.INFO);
        assertThat(reenabled.message()).isEqualTo("Crusher (Lead Vox / Insert 2) re-enabled.");
        assertThat(reenabled.action()).isNull();
        assertThat(reenabled.chainSize()).as("shown once the insert was back in the chain").isEqualTo(2);

        crusherProcessor.fail = true;
        renderBlock();
        assertThat(nextToast().message()).isEqualTo(
                "Crusher (Lead Vox / Insert 2) was bypassed after an error — 2 errors from this plugin this session.");
    }

    @Test
    void aReenableWhoseRestartThrowsSaysTheInsertStaysBypassed() throws Exception {
        crusherProcessor.fail = true;
        renderBlock();
        nextToast();
        crusherProcessor.fail = false;
        crusherProcessor.resetFails = true;

        runOnFx(() -> channel.setInsertBypassed(1, false));

        Toast restart = nextToast();
        assertThat(restart.level()).isEqualTo(NotificationLevel.ERROR);
        assertThat(restart.message()).isEqualTo("Crusher (Lead Vox / Insert 2) could not be re-enabled: "
                + "it had an error as it restarted, and stays bypassed.");
        assertThat(restart.action()).isEqualTo("Open Fault Log");
        assertThat(crusher.isBypassed()).isTrue();
    }

    @Test
    void aFailedRestartSaysNothingOnceALaterAttemptReenabledTheInsert() throws Exception {
        crusherProcessor.fail = true;
        renderBlock();
        nextToast();
        crusherProcessor.fail = false;

        // Both attempts in one FX turn: the failed one's toast is shown after the second succeeded.
        boolean[] attempts = onFx(() -> {
            crusherProcessor.resetFails = true;
            boolean failed = supervisor.reenable(crusher);
            crusherProcessor.resetFails = false;
            return new boolean[] {failed, supervisor.reenable(crusher)};
        });
        assertThat(attempts).containsExactly(false, true);
        // The supervisor drains one queue in order: this marker's toast comes after the restart fault's.
        supervisor.reportUiFault("Comp", comp, new IllegalStateException("marker"));

        List<Toast> shown = new ArrayList<>();
        while (shown.stream().noneMatch(toast -> toast.level() == NotificationLevel.WARNING)
                || shown.stream().noneMatch(toast -> toast.level() == NotificationLevel.INFO)) {
            shown.add(nextToast());
        }
        assertThat(shown).extracting(Toast::message)
                .contains("Crusher (Lead Vox / Insert 2) re-enabled.")
                .noneMatch(message -> message.contains("could not be re-enabled"));
    }

    @Test
    void aJavaVirtualMachineErrorsToastAsksForASaveAndARestart() throws Exception {
        crusherProcessor.fatal = new InternalError("broken");
        renderBlock();

        Toast fatal = nextToast();
        assertThat(fatal.level()).isEqualTo(NotificationLevel.ERROR);
        assertThat(fatal.message()).isEqualTo("Crusher (Lead Vox / Insert 2) was bypassed after a Java virtual "
                + "machine error. Save your project and restart the application.");
    }

    @Test
    void aFaultOfAnInsertNoLongerInTheGraphShowsNoToastAndNoRowAndAnEditorsFaultIsAWarning() throws Exception {
        runOnFx(() -> {
            // The toast is shown on this thread, so it reads the graph after the removal.
            supervisor.reportAudioFault(crusher, new IllegalStateException("crush"));
            channel.removeInsert(crusher);
        });
        supervisor.reportUiFault("Comp", comp, new IllegalStateException("editor"));

        Toast editor = nextToast();
        assertThat(editor.message()).as("the removed insert's fault showed nothing")
                .isEqualTo("The Comp editor (Lead Vox / Insert 1) reported an error. The plugin's audio is not affected.");
        assertThat(editor.level()).isEqualTo(NotificationLevel.WARNING);
        assertThat(editor.action()).isEqualTo("Open Fault Log");

        runOnFx(faults::openFaultLog);
        List<String> headers = awaitOnFx(() -> {
            List<String> shown = faultLogNodes().filter(Label.class::isInstance).map(Label.class::cast)
                    .map(Label::getText).filter(text -> text != null && text.contains(" — ")).toList();
            return shown.isEmpty() ? null : shown;
        }, "the editor's row");
        assertThat(headers).singleElement().asString()
                .contains(" — Comp editor — java.lang.IllegalStateException: editor");
    }

    @Test
    void aLogRowNamesTheInsertAndItsButtonFollowsTheInsertWhenTheRackReenablesIt() throws Exception {
        crusherProcessor.fail = true;
        renderBlock();
        nextToast();
        crusherProcessor.fail = false;
        runOnFx(faults::openFaultLog);

        Label header = awaitOnFx(() -> faultLogNodes().filter(Label.class::isInstance).map(Label.class::cast)
                .filter(label -> label.getText() != null && label.getText().contains("Crusher")).findFirst()
                .orElse(null), "the fault's row");
        assertThat(onFx(header::getText))
                .contains(" — Crusher (Lead Vox / Insert 2) — java.lang.IllegalStateException: crush");
        Button faulted = awaitOnFx(() -> rowButton("Re-enable plugin"), "the row's Re-enable button");
        assertThat(onFx(faulted::isDisabled)).isFalse();

        runOnFx(() -> channel.setInsertBypassed(1, false));

        Button running = awaitOnFx(() -> rowButton("Re-enabled"), "the row following the rack's re-enable");
        assertThat(onFx(running::isDisabled)).isTrue();
        assertThat(onFx(() -> rowButton("Re-enable plugin"))).as("no row still offers a re-enable").isNull();
    }

    private void renderBlock() {
        float[][] input = new float[1][FRAMES];
        java.util.Arrays.fill(input[0], 0.5f);
        channel.drainInsertParameters();
        channel.getEffectsChain().process(input, new float[1][FRAMES], FRAMES);
    }

    private Toast nextToast() throws InterruptedException {
        Toast toast = toasts.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(toast).as("a toast within %d s", WAIT_SECONDS).isNotNull();
        return toast;
    }

    /** The shown Plugin Fault Log's nodes, laid out. FX thread. */
    private static Stream<Node> faultLogNodes() {
        return Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(window -> "Plugin Fault Log".equals(window.getTitle()) && window.isShowing())
                .findFirst()
                .map(window -> {
                    Parent root = window.getScene().getRoot();
                    root.applyCss();
                    root.layout();
                    return nodes(root);
                })
                .orElseGet(Stream::empty);
    }

    /** The fault log's row button showing {@code text}, or {@code null}. FX thread. */
    private static Button rowButton(String text) {
        return faultLogNodes().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElse(null);
    }

    private static Stream<Node> nodes(Node node) {
        return node instanceof Parent parent
                ? Stream.concat(Stream.of(node), parent.getChildrenUnmodifiable().stream()
                        .flatMap(PluginFaultToastAndLogTest::nodes))
                : Stream.of(node);
    }

    /** Reads {@code value} on the FX thread, one turn at a time, until it is not {@code null}; bounded. */
    private static <T> T awaitOnFx(Supplier<T> value, String what) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        for (;;) {
            T found = onFx(value);
            if (found != null) {
                return found;
            }
            assertThat(System.nanoTime() - deadline < 0).as("%s within %d s", what, WAIT_SECONDS).isTrue();
        }
    }

    /** Passes its input through, or throws while {@link #fail} or {@link #fatal} is set; its reset can throw. */
    private static final class Crusher implements AudioProcessor {
        volatile boolean fail;
        volatile Error fatal;
        volatile boolean resetFails;

        @Override public void process(float[][] input, float[][] output, int frames) {
            Error error = fatal;
            if (error != null) {
                throw error;
            }
            if (fail) {
                throw new IllegalStateException("crush");
            }
            for (int lane = 0; lane < output.length; lane++) {
                System.arraycopy(input[lane], 0, output[lane], 0, frames);
            }
        }
        @Override public void reset() {
            if (resetFails) {
                throw new IllegalStateException("restart");
            }
        }
        @Override public int getInputChannelCount() { return 1; }
        @Override public int getOutputChannelCount() { return 1; }
    }
}
