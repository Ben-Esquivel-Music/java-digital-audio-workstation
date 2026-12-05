package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every drag path the advisor serves renders from it: each one calls
 * {@code update} on a pointer move, a presenter reads
 * {@code currentVisualState}, and the main window installs the drag layer
 * and hands the advisor to the file-drop target. Read from production
 * bytecode, so a test-only call cannot satisfy it.
 */
class DragFeedbackWiringTest {

    @Test
    void theClipDragComputesItsDestinationOnceAndRendersTheAdvisorsState() throws IOException {
        assertThat(invocations(ClipInteractionController.class, ClipDragDestination.class)).contains("compute");
        assertThat(invocations(ClipInteractionController.class, ClipDragFeedback.class))
                .contains("begin", "show", "commit", "revert");
        assertThat(invocations(ClipDragFeedback.class, DragVisualAdvisor.class))
                .contains("update", "currentVisualState");
        assertThat(invocations(ClipDragFeedback.class, ArrangementDragLayer.class)).contains("render");
    }

    @Test
    void theFileDropAndTheRackReorderUpdateTheAdvisor() throws IOException {
        assertThat(invocations(ArrangementFileDropTarget.class, DragVisualAdvisor.class))
                .contains("update", "currentVisualState");
        assertThat(invocations(ArrangementFileDropTarget.class, FileDropDestination.class)).contains("compute");
        assertThat(invocations(InsertEffectRack.class, DragVisualAdvisor.class)).contains("update");
    }

    @Test
    void theMainWindowInstallsTheLayerAndHandsTheAdvisorToTheFileDrop() throws IOException {
        assertThat(invocations(ArrangementCanvasFactory.class, ArrangementDragLayer.class)).contains("<init>");
        assertThat(invocations(ArrangementCanvasFactory.class, ClipInteractionController.class))
                .contains("setDragLayer");
        ClassDesc advisor = DragVisualAdvisor.class.describeConstable().orElseThrow();
        assertThat(calls(MainController.class, ArrangementFileDropTarget.class).stream()
                .filter(call -> call.name().equalsString("<init>"))
                .map(call -> call.typeSymbol().parameterList()))
                .as("MainController builds the file-drop target with the advisor")
                .anyMatch(params -> params.contains(advisor));
        assertThat(invocations(MainController.class, ArrangementFileDropTarget.class)).contains("install");
        assertThat(invocations(MainController.class, AnimationController.class))
                .as("the advisor is the animation controller's shared one").contains("dragVisualAdvisor");
    }

    @Test
    void theSystemDragHandlersCallWhatTheyAdapt() throws IOException {
        assertThat(invocations(InsertEffectRack.class, ListDragGhost.class)).contains("attach");
        assertThat(calls(BrowserPanel.class, ListDragGhost.class).stream()
                .filter(call -> call.name().equalsString("attach")))
                .as("the file tree and the sample list each attach a drag ghost")
                .hasSizeGreaterThanOrEqualTo(2);
        assertThat(invocations(InsertEffectRack.class, InsertEffectRack.class)).contains("showReorderTarget");
        assertThat(invocations(ArrangementFileDropTarget.class, ArrangementFileDropTarget.class))
                .contains("dragOver", "drop", "dragExited");
    }

    @Test
    void theMainWindowImportsTheDroppedFilesAndStopsImportsOfAReplacedProject() throws IOException {
        Set<String> importerCalls = new HashSet<>(invocations(MainController.class, AudioImportController.class));
        importerCalls.addAll(methodHandles(MainController.class, AudioImportController.class));
        assertThat(importerCalls).as("the file-drop target's importer is the import controller's batch entry")
                .contains("importAudioFiles");
        assertThat(invocations(MainController.class, AudioImportController.class))
                .contains("abandonImportsOfReplacedProject");
    }

    private static Set<String> invocations(Class<?> caller, Class<?> owner) throws IOException {
        return calls(caller, owner).stream().map(call -> call.name().stringValue())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static List<InvokeInstruction> calls(Class<?> caller, Class<?> owner) throws IOException {
        List<InvokeInstruction> all = instructions(caller, InvokeInstruction.class);
        assertThat(all).as("guard: %s's bytecode was read", caller.getSimpleName()).isNotEmpty();
        return all.stream()
                .filter(call -> call.owner().asSymbol().equals(owner.describeConstable().orElseThrow()))
                .toList();
    }

    /** The methods of {@code owner} that {@code caller}'s method references name (invokedynamic bootstrap arguments). */
    private static Set<String> methodHandles(Class<?> caller, Class<?> owner) throws IOException {
        ClassDesc ownerDesc = owner.describeConstable().orElseThrow();
        List<InvokeDynamicInstruction> indys = instructions(caller, InvokeDynamicInstruction.class);
        assertThat(indys).as("guard: %s's invokedynamic instructions were read", caller.getSimpleName()).isNotEmpty();
        Set<String> names = new HashSet<>();
        for (InvokeDynamicInstruction indy : indys) {
            for (ConstantDesc argument : indy.bootstrapArgs()) {
                if (argument instanceof DirectMethodHandleDesc handle && handle.owner().equals(ownerDesc)) {
                    names.add(handle.methodName());
                }
            }
        }
        return names;
    }

    private static <T> List<T> instructions(Class<?> caller, Class<T> kind) throws IOException {
        try (InputStream bytes = caller.getResourceAsStream(caller.getSimpleName() + ".class")) {
            return ClassFile.of().parse(Objects.requireNonNull(bytes).readAllBytes())
                    .methods().stream()
                    .flatMap(method -> method.code().stream())
                    .flatMap(code -> code.elementStream())
                    .filter(kind::isInstance).map(kind::cast)
                    .toList();
        }
    }
}
