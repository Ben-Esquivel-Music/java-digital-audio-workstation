package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.mixer.Mixer;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.plugin.PluginFault;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.benesquivelmusic.daw.app.ui.SaveFlowFixture.onFx;
import static com.benesquivelmusic.daw.app.ui.SaveFlowFixture.runOnFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * A project the window installs after launch — through
 * {@code MainController.replacePluginProject}, the step every door that
 * replaces the project takes — renders under the window's plugin supervisor:
 * a plugin in it that throws on the audio thread is bypassed, taken out of
 * its chain and reported once, and the block still renders. The controller is
 * partial (it is never FXML-loaded in tests): its live project and its
 * supervisor are set on its fields.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class InstalledProjectPluginsAreSupervisedTest {

    private static final int FRAMES = 64;

    @TempDir
    Path home;

    @Test
    void aPluginThatThrowsInAnInstalledProjectIsBypassedEvictedAndReportedOnce() throws Exception {
        PluginInvocationSupervisor supervisor = new PluginInvocationSupervisor(home.resolve("plugin-faults.log"));
        BlockingQueue<PluginFault> faults = new LinkedBlockingQueue<>();
        supervisor.publisher().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            @Override public void onNext(PluginFault fault) { faults.add(fault); }
            @Override public void onError(Throwable failure) { }
            @Override public void onComplete() { }
        });
        DawProject startup = new DawProject("Untitled Project", AudioFormat.STUDIO_QUALITY);
        DawProject opened = new DawProject("Song B", AudioFormat.STUDIO_QUALITY);
        Track vox = new Track("Vox", TrackType.AUDIO);
        opened.addTrack(vox);
        MixerChannel channel = opened.getMixerChannelForTrack(vox);
        InsertSlot slot = new InsertSlot("Crusher", new ThrowingProcessor());
        channel.addInsert(slot);
        try {
            MainController main = onFx(() -> {
                MainController controller = new MainController();
                setField(controller, "project", startup);
                setField(controller, "pluginSupervisor", supervisor);
                return controller;
            });
            runOnFx(() -> replacePluginProject(main, opened));

            Mixer mixer = opened.getMixer();
            int audioChannels = opened.getFormat().channels();
            mixer.prepareForPlayback(audioChannels, FRAMES);
            assertThatCode(() -> renderBlock(mixer, audioChannels)).as("the block renders")
                    .doesNotThrowAnyException();

            PluginFault fault = faults.poll(5, TimeUnit.SECONDS);
            assertThat(fault).as("the fault was reported").isNotNull();
            assertThat(fault.slot()).isSameAs(slot);
            assertThat(slot.isBypassed()).isTrue();
            assertThat(channel.getEffectsChain().isEmpty()).as("the insert left the chain").isTrue();
            for (int block = 0; block < 4; block++) {
                renderBlock(mixer, audioChannels);
            }
            // The supervisor drains one queue in order: a marker reported now arrives after any later fault.
            supervisor.reportUiFault("marker", null, new IllegalStateException("marker"));
            PluginFault next = faults.poll(5, TimeUnit.SECONDS);
            assertThat(next).isNotNull();
            assertThat(next.source()).as("reported once").isEqualTo(PluginFault.Source.EDITOR);
        } finally {
            supervisor.close();
        }
    }

    private static void renderBlock(Mixer mixer, int audioChannels) {
        float[][][] buffers = new float[mixer.getChannels().size()][audioChannels][FRAMES];
        mixer.drainInsertParameters();
        mixer.mixDown(buffers, new float[audioChannels][FRAMES], FRAMES);
    }

    /** An insert whose processing always throws. */
    private static final class ThrowingProcessor implements AudioProcessor {
        @Override public void process(float[][] input, float[][] output, int frames) {
            throw new IllegalStateException("crushed");
        }
        @Override public void reset() { }
        @Override public int getInputChannelCount() { return 2; }
        @Override public int getOutputChannelCount() { return 2; }
    }

    private static void replacePluginProject(MainController main, DawProject next) {
        try {
            Method replace = MainController.class.getDeclaredMethod("replacePluginProject", DawProject.class);
            replace.setAccessible(true);
            replace.invoke(main, next);
        } catch (InvocationTargetException failure) {
            throw new AssertionError(failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void setField(MainController target, String name, Object value) {
        try {
            Field field = MainController.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
