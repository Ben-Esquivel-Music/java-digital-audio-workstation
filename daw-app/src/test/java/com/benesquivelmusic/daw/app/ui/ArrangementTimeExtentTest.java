package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.automation.AutomationLane;
import com.benesquivelmusic.daw.core.automation.AutomationParameter;
import com.benesquivelmusic.daw.core.automation.AutomationPoint;
import com.benesquivelmusic.daw.core.automation.ObjectParameterTarget;
import com.benesquivelmusic.daw.core.automation.PluginParameterTarget;
import com.benesquivelmusic.daw.core.persistence.ProjectDeserializer;
import com.benesquivelmusic.daw.core.persistence.ProjectSerializer;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.sdk.spatial.ObjectParameter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;

import static com.benesquivelmusic.daw.app.ui.ArrangementStripFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@ExtendWith(JavaFxToolkitExtension.class)
class ArrangementTimeExtentTest {
    @Test
    @Tag("slow")
    void pauseAndStopWithRetainedPositionKeepThePlayheadReachableUntilItReturns() throws Exception {
        onFx(() -> {
            DawProject project = new DawProject("Overdub", AudioFormat.CD_QUALITY);
            project.createAudioTrack("Guitar").addClip(new AudioClip("Verse", 0, 32, null));
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project)) {
                project.markClean();
                Transport transport = project.getTransport();
                transport.setReturnToStartOnStop(false);
                transport.play();
                transport.setPositionInBeats(64);
                view.tickPlayhead();
                double left = view.horizontal.getValue();
                double visible = view.canvas.getWidth() / view.canvas.getPixelsPerBeat();
                assertThat(left).isGreaterThan(32);
                assertThat(64.0).isBetween(left, left + visible);

                transport.pause();
                view.tickPlayhead();
                assertThat(view.horizontal.getValue()).isEqualTo(left);
                transport.stop();
                view.tickPlayhead();
                assertThat(transport.getPositionInBeats()).isEqualTo(64);
                assertThat(view.horizontal.getValue()).isEqualTo(left);
                assertThat(project.isDirty()).isFalse();

                view.horizontal.setValue(0);
                view.tickPlayhead();
                assertThat(view.horizontal.getValue()).as("a parked playhead allows manual scrolling").isZero();
                view.horizontal.setValue(left);
                assertThat(view.horizontal.getValue()).isEqualTo(left);
                transport.setPositionInBeats(0);
                view.tickPlayhead();
                assertThat(view.horizontal.getValue()).isZero();
                assertThat(view.horizontal.getMax()).isCloseTo(Math.max(0, 32 - visible), within(1e-6));
            }
            return null;
        });
    }

    @Test
    @Tag("slow")
    void reopenRestoresTheManualPanAroundAParkedPlayheadBeyondTheLastClip() throws Exception {
        double savedLeft = 63.0;
        DawProject project = new DawProject("Overdub", AudioFormat.CD_QUALITY);
        project.createAudioTrack("Guitar").addClip(new AudioClip("Verse", 0, 32, null));
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project)) {
                Transport transport = project.getTransport();
                transport.play();
                transport.setPositionInBeats(64);
                view.tickPlayhead();
                transport.pause();
                view.tickPlayhead();
                view.horizontal.setValue(savedLeft);
                assertThat(project.getViewportState().getScrollXBeats()).isEqualTo(savedLeft);
            }
            return null;
        });
        DawProject reopened = new ProjectDeserializer().deserialize(new ProjectSerializer().serialize(project));
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(reopened)) {
                // The last legal offset is derived from the laid-out width, so the displayed origin may sit a
                // rounding step below the saved one; a thousandth of a pixel changes no drawn pixel.
                double thousandthOfAPixelInBeats = 0.001 / view.canvas.getPixelsPerBeat();
                assertThat(reopened.getTransport().getPositionInBeats()).isEqualTo(64);
                assertThat(view.horizontal.getValue()).isCloseTo(savedLeft, within(thousandthOfAPixelInBeats));
                view.tickPlayhead();
                assertThat(view.horizontal.getValue()).isCloseTo(savedLeft, within(thousandthOfAPixelInBeats));
                assertThat(view.ruler.getScrollOffsetBeats()).isEqualTo(view.horizontal.getValue());
                assertThat(reopened.getViewportState().getScrollXBeats()).isEqualTo(savedLeft);
                assertThat(reopened.isDirty()).isFalse();
            }
            return null;
        });
    }

    @Test
    void aStationaryPlayheadRespectsAnExplicitFitUntilEditingZoomReturns() throws Exception {
        onFx(() -> {
            ArrangementNavigator navigator = new ArrangementNavigator();
            ArrangementCanvas canvas = new ArrangementCanvas(navigator);
            canvas.resize(400, 160);
            navigator.setTotalSessionBeats(32);
            canvas.setTransportPlayhead(64, true);
            canvas.setTransportPlayhead(64, false);
            navigator.fitAll();
            canvas.setTransportPlayhead(64, false);
            assertThat(navigator.beatAtX(400)).isEqualTo(32);
            assertThat(navigator.getScrollPosition().getMaxHorizontalBeats()).isZero();
            navigator.zoomHorizontal(1);
            canvas.setTransportPlayhead(64, false);
            assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isGreaterThan(64);
        });
    }

    @Test
    void scrollAndFitIncludeFoldedTrackAutomationAcrossAllTargets() throws Exception {
        onFx(() -> {
            Track track = new Track("Objects", TrackType.AUDIO_OBJECT);
            track.setFoldState(track.getFoldState().withAutomationFolded(true));
            AutomationLane volume = track.getAutomationData().getOrCreateLane(AutomationParameter.VOLUME);
            volume.setVisible(false);
            volume.addPoint(new AutomationPoint(64, 0.5));
            ArrangementNavigator navigator = new ArrangementNavigator();
            ArrangementCanvas canvas = new ArrangementCanvas(navigator);
            canvas.resize(400, 160);
            canvas.setTracks(List.of(track));
            assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isEqualTo(64);
            navigator.navigateToMinimapPosition(1);
            assertThat(navigator.getScrollXBeats()).isEqualTo(54);

            track.addClip(new AudioClip("Room", 0, 16, null));
            AutomationLane plugin = track.getAutomationData().getOrCreatePluginLane(
                    new PluginParameterTarget("reverb", 0, "Wet", 0, 1, 0, ""));
            plugin.addPoint(new AutomationPoint(96, 0.5));
            canvas.refresh();
            assertThat(navigator.getMinimapModel().getTotalDurationBeats()).isEqualTo(96);
            AutomationLane object = track.getAutomationData().getOrCreateObjectLane(
                    new ObjectParameterTarget("room", ObjectParameter.X));
            object.addPoint(new AutomationPoint(128, 0.5));
            canvas.refresh();
            navigator.fitAll();
            assertThat(navigator.beatAtX(400)).isCloseTo(128, within(1e-6));
            object.clearPoints();
            canvas.refresh();
            assertThat(navigator.beatAtX(400)).isCloseTo(96, within(1e-6));
        });
    }
}
