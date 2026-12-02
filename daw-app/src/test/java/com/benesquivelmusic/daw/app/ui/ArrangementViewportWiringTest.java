package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.display.WaveformDisplay;
import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.app.ui.peaks.PeakPyramid;
import com.benesquivelmusic.daw.app.ui.vm.TransportVM;
import com.benesquivelmusic.daw.core.transport.Transport;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.util.List;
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

    @Test
    void theCanvasPaintsFromTheWindowsPeakCacheAtTheLiveRateAndTempo() throws IOException {
        assertThat(invocations(MainController.class, PeakCache.class)).contains("onVirtualThreads");
        assertThat(invocations(ArrangementCanvasFactory.class, ArrangementCanvas.class)).contains("setTimebase");
        assertThat(invocations(MainController.class, TransportVM.class)).as("a tempo change repaints the canvas")
                .contains("tempoProperty");
    }

    @Test
    void theEditorPanelIsFedFromTheSelectionTheRepaintHookAndThePlayhead() throws IOException {
        assertThat(invocations(MainController.class, EditorWaveformFeed.class))
                .contains("<init>", "refresh", "syncCursor");
        assertThat(invocations(MainController.class, TransportVM.class)).contains("playheadProperty");
    }

    @Test
    void theArrangementAndTheEditorShareTheWindowsPeakCacheAndOnlyTheFeedFillsTheEditorPanel() throws IOException {
        ClassDesc peakCache = PeakCache.class.describeConstable().orElseThrow();
        assertThat(invocations(MainController.class, MainController.class)).contains("peakCache");
        assertThat(parameterLists(MainController.class, ArrangementCanvasFactory.class, "create"))
                .as("MainController hands the factory a peak cache").anyMatch(params -> params.contains(peakCache));
        assertThat(parameterLists(ArrangementCanvasFactory.class, ArrangementCanvas.class, "<init>"))
                .as("the factory builds the canvas on that cache").anyMatch(params -> params.contains(peakCache));
        assertThat(parameterLists(MainController.class, EditorWaveformFeed.Sources.class, "<init>"))
                .as("the Editor feed reads the same cache").anyMatch(params -> params.contains(peakCache));

        assertThat(invocations(ArrangementCanvasFactory.class, ArrangementCanvasFactory.Host.class))
                .as("the canvas's rate is the host's live playback rate").contains("playbackRateHz");
        assertThat(invocations(ArrangementCanvasFactory.class, Transport.class))
                .as("the canvas's tempo is the transport's").contains("getTempo");

        // The analyzer display also calls setWaveformData, so the caller has to be the feed itself.
        assertThat(invocations(EditorWaveformFeed.class, PeakCache.class)).contains("lookup");
        assertThat(invocations(EditorWaveformFeed.class, PeakPyramid.class)).contains("waveform");
        assertThat(invocations(EditorWaveformFeed.class, WaveformDisplay.class)).contains("setWaveformData");
    }

    private static Set<String> invocations(Class<?> caller, Class<?> owner) throws IOException {
        return calls(caller, owner).stream().map(call -> call.name().stringValue())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static List<List<ClassDesc>> parameterLists(Class<?> caller, Class<?> owner, String name)
            throws IOException {
        return calls(caller, owner).stream().filter(call -> call.name().equalsString(name))
                .map(call -> call.typeSymbol().parameterList()).toList();
    }

    private static List<InvokeInstruction> calls(Class<?> caller, Class<?> owner) throws IOException {
        try (InputStream bytes = caller.getResourceAsStream(caller.getSimpleName() + ".class")) {
            return ClassFile.of().parse(Objects.requireNonNull(bytes).readAllBytes()).methods().stream()
                    .flatMap(method -> method.code().stream())
                    .flatMap(code -> code.elementStream())
                    .filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
                    .filter(call -> call.owner().asSymbol().equals(owner.describeConstable().orElseThrow()))
                    .toList();
        }
    }
}
