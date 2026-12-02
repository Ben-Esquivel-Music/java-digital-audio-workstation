package com.benesquivelmusic.daw.app.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** The live arrangement wiring seams from story 341. Read production bytecode so test-only calls cannot satisfy them. */
class ArrangementViewportWiringTest {

    @Test
    void mainWindowBootsTheNavigatorAndInstallsViewportControls() throws IOException {
        assertThat(invocations(MainController.class, MainController.class)).contains("createArrangementCanvas");
        assertThat(invocations(MainController.class, ArrangementViewportControls.class)).contains("<init>");
        assertThat(invocations(MainController.class, ViewNavigationController.class)).contains("arrangementNavigator");
        assertThat(invocations(MainController.class, ArrangementCanvasFactory.class)).contains("create");
    }

    @Test
    void scrollbarsDriveBothAxesAndBothTimeSurfacesReadTheLiveScale() throws IOException {
        assertThat(invocations(ArrangementViewportControls.class, ArrangementCanvas.class))
                .contains("setScrollXBeats", "setScrollYPixels");
        assertThat(invocations(ViewNavigationController.class, ArrangementNavigator.class)).contains("zoomHorizontalAt");
        for (Class<?> surface : Set.of(ArrangementCanvas.class, TimelineRuler.class)) {
            assertThat(invocations(surface, ArrangementNavigator.class)).as(surface.getSimpleName())
                    .contains("currentPixelsPerBeat", "getScrollXBeats");
        }
    }

    private static Set<String> invocations(Class<?> caller, Class<?> owner) throws IOException {
        try (InputStream bytes = caller.getResourceAsStream(caller.getSimpleName() + ".class")) {
            return ClassFile.of().parse(Objects.requireNonNull(bytes).readAllBytes()).methods().stream()
                    .flatMap(method -> method.code().stream())
                    .flatMap(code -> code.elementStream())
                    .filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
                    .filter(call -> call.owner().asSymbol().equals(owner.describeConstable().orElseThrow()))
                    .map(call -> call.name().stringValue()).collect(Collectors.toUnmodifiableSet());
        }
    }
}
