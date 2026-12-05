package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.drag.DragSourceKind;
import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;
import com.benesquivelmusic.daw.app.ui.theme.ThemeManager;
import com.benesquivelmusic.daw.core.mixer.InsertEffectFactory;
import com.benesquivelmusic.daw.core.mixer.InsertEffectType;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(JavaFxToolkitExtension.class)
class InsertEffectRackTest {

    private InsertEffectRack createOnFxThread(MixerChannel channel, UndoManager undoManager)
            throws Exception {
        AtomicReference<InsertEffectRack> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ref.set(new InsertEffectRack(channel, 2, 44100.0, 512, undoManager));
            } finally {
                latch.countDown();
            }
        });
        latch.await(5, TimeUnit.SECONDS);
        return ref.get();
    }

    private void runOnFxThread(Runnable action) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                action.run();
            } finally {
                latch.countDown();
            }
        });
        latch.await(5, TimeUnit.SECONDS);
    }

    @Test
    void shouldRejectNullChannel() {
        assertThatThrownBy(() -> new InsertEffectRack(null, 2, 44100.0, 512, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldRenderEmptySlotsForNewChannel() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        InsertEffectRack rack = createOnFxThread(channel, null);

        assertThat(rack).isNotNull();
        // 1 header label + 8 empty slots = 9 children
        assertThat(rack.getChildren()).hasSize(9);
    }

    @Test
    void shouldRenderPopulatedAndEmptySlots() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        InsertSlot slot = InsertEffectFactory.createSlot(
                InsertEffectType.COMPRESSOR, 2, 44100.0);
        channel.addInsert(slot);

        InsertEffectRack rack = createOnFxThread(channel, null);

        assertThat(rack).isNotNull();
        // 1 header + 1 populated + 7 empty = 9 children
        assertThat(rack.getChildren()).hasSize(9);
    }

    @Test
    void shouldRebuildSlotsAfterAddingEffect() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        InsertEffectRack rack = createOnFxThread(channel, null);

        // Add an effect externally and rebuild
        channel.addInsert(InsertEffectFactory.createSlot(
                InsertEffectType.REVERB, 2, 44100.0));
        runOnFxThread(rack::rebuildSlots);

        // Still 9 children (1 header + 1 populated + 7 empty)
        assertThat(rack.getChildren()).hasSize(9);
        assertThat(channel.getInsertCount()).isEqualTo(1);
    }

    @Test
    void aReorderDragPaintsTheRowUnderItWithTheStylesheet() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        channel.addInsert(InsertEffectFactory.createSlot(InsertEffectType.COMPRESSOR, 2, 44100.0));
        InsertEffectRack rack = createOnFxThread(channel, null);
        AtomicReference<Color> highlighted = new AtomicReference<>();
        AtomicReference<Color> expected = new AtomicReference<>();
        AtomicBoolean clearedAfter = new AtomicBoolean();
        runOnFxThread(() -> {
            DragVisualAdvisor advisor = new DragVisualAdvisor();
            rack.setDragVisualAdvisor(advisor);
            Region probe = new Region();
            probe.getStyleClass().add("drop-target-active");
            StackPane root = new StackPane(rack, probe);
            root.getStyleClass().add("root-pane");
            Scene scene = new Scene(root, 300, 400);
            ThemeManager.getDefault().applyTo(scene);
            Region row = (Region) rack.lookup(".insert-slot-populated");
            advisor.beginDrag(DragSourceKind.PLUGIN, "Compressor", 0, 0, 100, 40);

            rack.showReorderTarget(row, true);
            root.applyCss();
            highlighted.set(firstFill(row));
            expected.set(firstFill(probe));
            rack.showReorderTarget(row, false);
            root.applyCss();
            clearedAfter.set(firstFill(row) == null || firstFill(row).getOpacity() == 0);
        });

        assertThat(expected.get()).as("premise: the stylesheet resolves the drop-target tint").isNotNull();
        assertThat(highlighted.get()).as("the row under the drag shows the drop-target tint")
                .isEqualTo(expected.get());
        assertThat(clearedAfter.get()).as("and loses it when the drag leaves").isTrue();
    }

    private static Color firstFill(Region region) {
        if (region.getBackground() == null || region.getBackground().getFills().isEmpty()) {
            return null;
        }
        return region.getBackground().getFills().getFirst().getFill() instanceof Color color ? color : null;
    }

    @Test
    void shouldHaveInsertEffectsRackStyleClass() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        InsertEffectRack rack = createOnFxThread(channel, null);

        assertThat(rack.getStyleClass()).contains("insert-effects-rack");
    }

    @Test
    void shouldWorkWithUndoManager() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        UndoManager undoManager = new UndoManager();
        InsertEffectRack rack = createOnFxThread(channel, undoManager);

        assertThat(rack).isNotNull();
        assertThat(rack.getChannel()).isSameAs(channel);
    }

    @Test
    void shouldWireEffectsToChannelEffectsChain() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        InsertSlot slot = InsertEffectFactory.createSlot(
                InsertEffectType.COMPRESSOR, 2, 44100.0);
        channel.addInsert(slot);

        InsertEffectRack rack = createOnFxThread(channel, null);

        // The effects chain should contain the compressor processor
        assertThat(channel.getEffectsChain().getProcessors()).hasSize(1);
        assertThat(channel.getEffectsChain().getProcessors().getFirst())
                .isSameAs(slot.getProcessor());
    }

    @Test
    void shouldBypassedEffectNotInChain() throws Exception {
        MixerChannel channel = new MixerChannel("Test");
        InsertSlot slot = InsertEffectFactory.createSlot(
                InsertEffectType.COMPRESSOR, 2, 44100.0);
        channel.addInsert(slot);
        channel.setInsertBypassed(0, true);

        InsertEffectRack rack = createOnFxThread(channel, null);

        // Bypassed effect should not be in the processing chain
        assertThat(channel.getEffectsChain().getProcessors()).isEmpty();
    }

    @Test
    void aToggleThatReenablesAFaultedInsertWhoseRestartThrowsShowsTheInsertBypassed(@TempDir Path home)
            throws Exception {
        PluginInvocationSupervisor supervisor = new PluginInvocationSupervisor(home.resolve("plugin-faults.log"));
        try {
            MixerChannel channel = new MixerChannel("Test");
            channel.setPluginSupervisor(supervisor);
            InsertSlot slot = new InsertSlot("Crusher", new FailingProcessor());
            channel.addInsert(slot);
            channel.prepareEffectsChain(1, 16);
            channel.getEffectsChain().process(new float[1][16], new float[1][16], 16);
            assertThat(slot.isFaulted()).isTrue();
            InsertEffectRack rack = createOnFxThread(channel, new UndoManager());

            runOnFxThread(() -> bypassToggle(rack).fire());

            AtomicBoolean shownActive = new AtomicBoolean(true);
            runOnFxThread(() -> shownActive.set(bypassToggle(rack).isSelected()));
            assertThat(slot.isBypassed()).isTrue();
            assertThat(shownActive).as("the toggle shows the insert bypassed").isFalse();
        } finally {
            supervisor.close();
        }
    }

    /** The first populated row's bypass toggle. FX thread. */
    private static ToggleButton bypassToggle(InsertEffectRack rack) {
        return ((Parent) rack.getChildren().get(1)).getChildrenUnmodifiable().stream()
                .filter(ToggleButton.class::isInstance).map(ToggleButton.class::cast)
                .findFirst().orElseThrow();
    }

    /** Throws from its processing and from its reset. */
    private static final class FailingProcessor implements AudioProcessor {
        @Override public void process(float[][] input, float[][] output, int frames) {
            throw new IllegalStateException("crush");
        }
        @Override public void reset() {
            throw new IllegalStateException("restart");
        }
        @Override public int getInputChannelCount() { return 1; }
        @Override public int getOutputChannelCount() { return 1; }
    }
}
