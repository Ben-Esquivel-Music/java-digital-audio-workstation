package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClipSourceFramesTest {

    @Test
    void aClipWithoutMetadataIsReadAtThePlaybackRate() {
        AudioClip clip = new AudioClip("Loop", 0.0, 2.0, "/audio/loop.wav");
        clip.setSourceOffsetBeats(1.5);
        clip.setAudioData(new float[][] {new float[48_000], new float[36_000]});

        assertThat(ClipSourceFrames.rawFramesPerBeat(clip, 48_000.0, 120.0)).isEqualTo(24_000.0);
        assertThat(ClipSourceFrames.sourceLengthBeats(clip, 48_000.0, 120.0))
                .as("the shortest channel: 36000 frames = 0.75 s = 1.5 beats").isEqualTo(1.5);
        assertThat(ClipSourceFrames.rawFrameRange(clip, 48_000.0, 120.0))
                .isEqualTo(new ClipSourceFrames.FrameRange(36_000.0, 84_000.0));
    }

    @Test
    void gainPointFramesAreNativeForATakeUnknownForAnUnloadedFileAndAtPlaybackRateWithoutAFile() {
        AudioClip take = new AudioClip("Take", 0.0, 2.0, "/takes/t1.wav");
        take.setSourceOffsetBeats(1.5);
        take.setSourceRateMetadata(new SourceRateMetadata(44_100, 2, 88_200));
        AudioClip loading = new AudioClip("Loading", 0.0, 2.0, "/audio/vocal.wav");
        AudioClip pencil = new AudioClip("New Clip", 0.0, 2.0, null);

        assertThat(ClipSourceFrames.envelopeFramesPerBeat(take, 96_000.0, 120.0))
                .as("its own buffer's frames per beat, at its native 44.1 kHz").isEqualTo(22_050.0);
        assertThat(ClipSourceFrames.envelopeFramesPerBeat(loading, 96_000.0, 120.0))
                .as("a file clip with no audio attached: the frames' rate is unknown").isZero();
        assertThat(ClipSourceFrames.envelopeFramesPerBeat(pencil, 96_000.0, 120.0))
                .as("a clip with no file plays at the playback rate").isEqualTo(48_000.0);
        assertThat(ClipSourceFrames.sourceLengthBeats(take, 96_000.0, 120.0))
                .as("88200 frames at 44.1 kHz = 2 s = 4 beats").isEqualTo(4.0);
        assertThat(ClipSourceFrames.rawFrameRange(take, 96_000.0, 120.0))
                .isEqualTo(new ClipSourceFrames.FrameRange(33_075.0, 77_175.0));
    }

    @Test
    void anUnknownLengthOrANonPositiveRateOrTempoIsZero() {
        AudioClip pencil = new AudioClip("Empty", 0.0, 4.0, null);

        assertThat(ClipSourceFrames.sourceLengthBeats(pencil, 48_000.0, 120.0)).isZero();
        assertThat(ClipSourceFrames.rawFramesPerBeat(pencil, 48_000.0, 0.0)).isZero();
        assertThat(ClipSourceFrames.rawFramesPerBeat(pencil, 0.0, 120.0)).isZero();
    }
}
