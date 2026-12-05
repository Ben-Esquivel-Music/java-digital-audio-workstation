package com.benesquivelmusic.daw.core.audioimport;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * An audio file decoded and converted to a target rate, before it is placed
 * in a project: what {@link AudioFileImporter#decode(Path, int)} returns and
 * {@link AudioFileImporter#place(DecodedAudioFile, double,
 * com.benesquivelmusic.daw.core.track.Track)} lands.
 *
 * <p>It holds no project, track or clip, so it can be built on any thread and
 * handed to the thread that owns the project. The sample arrays pass to the
 * clips the placement creates; nothing writes them after the decode.</p>
 *
 * @param file             the decoded file
 * @param format           the file's format
 * @param sourceSampleRate the rate the file is at, in Hz
 * @param sampleRate       the rate the decoded audio is at, in Hz
 * @param clips            the clips the file yields, in the order their
 *                         tracks are created: one for a plain file; for an
 *                         ADM BWF file the bed clip (when it has bed channels)
 *                         and then one clip per audio object
 */
public record DecodedAudioFile(Path file, SupportedAudioFormat format, int sourceSampleRate, int sampleRate,
                               List<Clip> clips) {

    public DecodedAudioFile {
        Objects.requireNonNull(file, "file must not be null");
        Objects.requireNonNull(format, "format must not be null");
        if (sourceSampleRate <= 0) {
            throw new IllegalArgumentException("sourceSampleRate must be positive: " + sourceSampleRate);
        }
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be positive: " + sampleRate);
        }
        clips = List.copyOf(Objects.requireNonNull(clips, "clips must not be null"));
        if (clips.isEmpty()) {
            throw new IllegalArgumentException("clips must not be empty");
        }
    }

    /** @return {@code true} if the decode converted the file's rate to {@link #sampleRate()} */
    public boolean converted() {
        return sourceSampleRate != sampleRate;
    }

    /** @return the frames of the first clip, the one an import reports */
    public int frames() {
        return clips.getFirst().frames();
    }

    /** @return the length of the first clip in seconds, at the rate it was decoded at */
    public double durationSeconds() {
        return (double) frames() / sampleRate;
    }

    /**
     * One clip's decoded audio.
     *
     * @param name          the name the clip and a track created for it get
     * @param audio         the samples as {@code [channel][frame]} at the decoded rate
     * @param onTargetTrack {@code true} when the clip goes on the caller's
     *                      target track if one is given (a plain file's clip,
     *                      an ADM bed clip); {@code false} when it always gets
     *                      a track of its own (an ADM object clip)
     */
    public record Clip(String name, float[][] audio, boolean onTargetTrack) {

        public Clip {
            Objects.requireNonNull(name, "name must not be null");
            Objects.requireNonNull(audio, "audio must not be null");
            if (audio.length == 0) {
                throw new IllegalArgumentException("audio must have at least one channel");
            }
        }

        /** @return the number of frames */
        public int frames() {
            return audio[0].length;
        }
    }
}
