package com.benesquivelmusic.daw.core.audioimport;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.export.SampleRateConverter;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Imports audio files into a {@link DawProject}.
 *
 * <p>This service handles reading audio files in all supported formats
 * (WAV, FLAC, AIFF, OGG Vorbis, MP3), optionally converting them to the
 * project's sample rate, creating an {@link AudioClip} with the decoded
 * audio data, and placing it on a track at a given position.</p>
 *
 * <p>If the imported file's sample rate differs from the project's sample rate,
 * automatic conversion is performed using high-quality windowed sinc
 * interpolation via {@link SampleRateConverter}.</p>
 *
 * <p>The decode, the rate conversion and the ADM BWF clip extraction are the
 * shared ones — {@link ReferenceFileLoader#read(Path)},
 * {@link ReferenceFileLoader#convertSampleRate(float[][], int, int)} and
 * {@link AdmClipAudio#extract(AdmImportResult, int)} — which the
 * project-open clip rehydrator also uses, so a clip reloaded from a saved
 * project holds the same samples its import produced (Persistence
 * Integrity book §4.3, §5.1).</p>
 *
 * <p>An import is two steps: {@link #decode(Path, int)} reads and converts
 * the file and touches no project, so it may run on a background thread;
 * {@link #place(DecodedAudioFile, double, Track)} creates the tracks and clips on
 * the thread that owns the project. The {@code importFile} methods run both.</p>
 */
public final class AudioFileImporter {

    /** The reason a file whose source holds zero frames is refused. */
    private static final String NO_AUDIO = "the file holds no audio";

    private final DawProject project;

    /**
     * Creates an importer for the given project.
     *
     * @param project the target project for imported audio
     */
    public AudioFileImporter(DawProject project) {
        this.project = Objects.requireNonNull(project, "project must not be null");
    }

    /**
     * Imports an audio file onto a new track at the specified beat position.
     *
     * <p>A new audio track is created with the file name as its name. The
     * audio data is decoded, converted to the project sample rate if necessary,
     * and placed as an {@link AudioClip} at {@code startBeat}.</p>
     *
     * @param file      the audio file to import
     * @param startBeat the beat position where the clip should start
     * @return the import result containing the new track and clip
     * @throws IOException              if the file cannot be read
     * @throws IllegalArgumentException if the file format is unsupported or invalid
     */
    public AudioImportResult importFile(Path file, double startBeat) throws IOException {
        return importFile(file, startBeat, null, ImportProgressListener.NONE);
    }

    /**
     * Imports an audio file onto an existing track at the specified beat position.
     *
     * <p>If {@code targetTrack} is {@code null}, a new audio track is created.</p>
     *
     * @param file        the audio file to import
     * @param startBeat   the beat position where the clip should start
     * @param targetTrack the track to place the clip on, or {@code null} to create a new track
     * @return the import result containing the track and clip
     * @throws IOException              if the file cannot be read
     * @throws IllegalArgumentException if the file format is unsupported or invalid
     */
    public AudioImportResult importFile(Path file, double startBeat, Track targetTrack) throws IOException {
        return importFile(file, startBeat, targetTrack, ImportProgressListener.NONE);
    }

    /**
     * Imports an audio file with progress reporting.
     *
     * @param file        the audio file to import
     * @param startBeat   the beat position where the clip should start
     * @param targetTrack the track to place the clip on, or {@code null} to create a new track
     * @param listener    the progress listener
     * @return the import result containing the track and clip
     * @throws IOException              if the file cannot be read
     * @throws IllegalArgumentException if the file format is unsupported or invalid
     */
    public AudioImportResult importFile(Path file, double startBeat, Track targetTrack,
                                        ImportProgressListener listener) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        Objects.requireNonNull(listener, "listener must not be null");
        requireNonNegative(startBeat);

        DecodedAudioFile decoded = decode(file, projectSampleRate(), listener);
        AudioPlacement placement = place(decoded, startBeat, targetTrack);
        listener.onProgress(file, 1.0);
        return placement.firstResult();
    }

    /**
     * Reads {@code file} and converts it to {@code targetSampleRate}, touching
     * no project, track or clip — callable from any thread.
     *
     * <p>A plain file yields one clip named after the file. An ADM BWF file
     * ({@code .wav} with an {@code axml} chunk) yields its bed clip and one
     * clip per audio object, named as {@link AdmClipAudio#extract} names them.</p>
     *
     * @param file             the audio file
     * @param targetSampleRate the rate to convert to, in Hz (the project rate
     *                         read by the caller)
     * @return the decoded audio
     * @throws IOException              if the file cannot be read
     * @throws IllegalArgumentException if the format is unsupported or the
     *                                  file holds no audio to import
     */
    public static DecodedAudioFile decode(Path file, int targetSampleRate) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        return decode(file, targetSampleRate, ImportProgressListener.NONE);
    }

    /**
     * Places {@code decoded} in this importer's project at {@code startBeat},
     * on the caller's thread: a clip goes on {@code targetTrack} when the
     * decode marks it {@link DecodedAudioFile.Clip#onTargetTrack() for the target
     * track} and one is given, and on a new audio track appended to the
     * project otherwise.
     *
     * <p>Each clip's length in beats comes from its frames, the rate it was
     * decoded at and the tempo read now; its {@link SourceRateMetadata} states
     * the decoded rate, so playback converts it when the project rate has
     * changed since the decode.</p>
     *
     * @param decoded     the decoded audio
     * @param startBeat   the beat every clip starts at
     * @param targetTrack the track for the target-track clip, or {@code null}
     * @return every track created and every clip added
     */
    public AudioPlacement place(DecodedAudioFile decoded, double startBeat, Track targetTrack) {
        Objects.requireNonNull(decoded, "decoded must not be null");
        requireNonNegative(startBeat);
        double tempo = project.getTransport().getTempo();
        String sourcePath = decoded.file().toString();
        // Every clip is built before the first track is created, so a clip that cannot be built leaves the
        // project as it was.
        List<AudioClip> clips = new ArrayList<>(decoded.clips().size());
        for (DecodedAudioFile.Clip decodedClip : decoded.clips()) {
            float[][] audio = decodedClip.audio();
            AudioClip clip = new AudioClip(decodedClip.name(), startBeat,
                    framesToBeats(decodedClip.frames(), decoded.sampleRate(), tempo), sourcePath);
            clip.setSourceRateMetadata(new SourceRateMetadata(decoded.sampleRate(), audio.length, audio[0].length));
            clip.setAudioData(audio);
            clips.add(clip);
        }
        List<Track> createdTracks = new ArrayList<>();
        List<AudioPlacement.Placed> placed = new ArrayList<>();
        for (int i = 0; i < clips.size(); i++) {
            DecodedAudioFile.Clip decodedClip = decoded.clips().get(i);
            Track track;
            if (decodedClip.onTargetTrack() && targetTrack != null) {
                track = targetTrack;
            } else {
                track = project.createAudioTrack(decodedClip.name());
                createdTracks.add(track);
            }
            track.addClip(clips.get(i));
            placed.add(new AudioPlacement.Placed(track, clips.get(i)));
        }
        return new AudioPlacement(decoded, createdTracks, placed);
    }

    private static DecodedAudioFile decode(Path file, int targetSampleRate, ImportProgressListener listener)
            throws IOException {
        if (targetSampleRate <= 0) {
            throw new IllegalArgumentException("targetSampleRate must be positive: " + targetSampleRate);
        }
        SupportedAudioFormat format = SupportedAudioFormat.fromPath(file)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unsupported audio file format: " + file.getFileName()));

        // ADM BWF (.wav with axml chunk) is routed through the spatial importer
        // so that bed channels and audio objects materialize as separate tracks.
        if (format == SupportedAudioFormat.WAV && AdmBwfImporter.isAdmBwf(file)) {
            return decodeAdmBwf(file, targetSampleRate, listener);
        }

        listener.onProgress(file, 0.0);
        AudioReadResult readResult = ReferenceFileLoader.read(file, format);
        if (readResult.numFrames() == 0) {
            throw new IllegalArgumentException(NO_AUDIO);
        }
        listener.onProgress(file, 0.3);
        // The shared helper returns the decoded array itself when the rates already match.
        float[][] audioData = ReferenceFileLoader.convertSampleRate(
                readResult.audioData(), readResult.sampleRate(), targetSampleRate);
        listener.onProgress(file, 0.8);
        return new DecodedAudioFile(file, format, readResult.sampleRate(), targetSampleRate,
                List.of(new DecodedAudioFile.Clip(deriveClipName(file), audioData, true)));
    }

    private static DecodedAudioFile decodeAdmBwf(Path file, int targetSampleRate, ImportProgressListener listener)
            throws IOException {
        listener.onProgress(file, 0.0);
        AdmImportResult adm = AdmBwfImporter.parse(file);
        // Bed and objects share the file's one data chunk, so an empty one leaves the whole file empty.
        if (holdsEmptyChannel(adm.bedAudio()) || holdsEmptyChannel(adm.objectAudio())) {
            throw new IllegalArgumentException(NO_AUDIO);
        }
        listener.onProgress(file, 0.4);
        // The bed clip and one clip per audio object, with their import names —
        // the same extraction the project-open rehydrator uses.
        List<AdmClipAudio> admClips = AdmClipAudio.extract(adm, targetSampleRate);
        listener.onProgress(file, 0.6);
        if (admClips.isEmpty()) {
            throw new IllegalArgumentException(
                    "ADM BWF contains neither bed channels nor audio objects: " + file);
        }
        List<DecodedAudioFile.Clip> clips = new ArrayList<>(admClips.size());
        for (AdmClipAudio admClip : admClips) {
            // The bed may land on the caller's track; every object gets its own.
            clips.add(new DecodedAudioFile.Clip(admClip.clipName(), admClip.audio(), admClip.bed()));
        }
        return new DecodedAudioFile(file, SupportedAudioFormat.WAV, adm.sampleRate(), targetSampleRate, clips);
    }

    private static boolean holdsEmptyChannel(List<float[]> channels) {
        for (float[] channel : channels) {
            if (channel.length == 0) {
                return true;
            }
        }
        return false;
    }

    private int projectSampleRate() {
        return (int) project.getFormat().sampleRate();
    }

    private static void requireNonNegative(double startBeat) {
        if (startBeat < 0) {
            throw new IllegalArgumentException("startBeat must not be negative: " + startBeat);
        }
    }

    /**
     * Imports multiple audio files, creating a new track for each file.
     *
     * <p>Each file is placed at the specified start beat on its own new track.
     * This is the typical behavior when dragging multiple files from the file
     * system onto the arrangement view.</p>
     *
     * @param files     the audio files to import
     * @param startBeat the beat position where each clip should start
     * @return the list of import results (one per file)
     * @throws IOException if any file cannot be read
     */
    public List<AudioImportResult> importFiles(List<Path> files, double startBeat) throws IOException {
        return importFiles(files, startBeat, ImportProgressListener.NONE);
    }

    /**
     * Imports multiple audio files with progress reporting.
     *
     * @param files     the audio files to import
     * @param startBeat the beat position where each clip should start
     * @param listener  the progress listener
     * @return the list of import results (one per file)
     * @throws IOException if any file cannot be read
     */
    public List<AudioImportResult> importFiles(List<Path> files, double startBeat,
                                                ImportProgressListener listener) throws IOException {
        Objects.requireNonNull(files, "files must not be null");
        Objects.requireNonNull(listener, "listener must not be null");
        if (files.isEmpty()) {
            throw new IllegalArgumentException("files must not be empty");
        }

        List<AudioImportResult> results = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            Path file = files.get(i);
            listener.onFileStarted(file, i, files.size());
            try {
                AudioImportResult result = importFile(file, startBeat, null, listener);
                results.add(result);
                listener.onFileCompleted(file, result);
            } catch (IOException | IllegalArgumentException e) {
                listener.onFileError(file, e);
                throw e;
            }
        }
        return results;
    }

    /**
     * Imports a file at the current playhead position.
     *
     * <p>This is the behavior for File &gt; Import Audio, where the clip
     * is placed at the current transport position.</p>
     *
     * @param file the audio file to import
     * @return the import result
     * @throws IOException if the file cannot be read
     */
    public AudioImportResult importAtPlayhead(Path file) throws IOException {
        double playheadBeat = project.getTransport().getPositionInBeats();
        return importFile(file, playheadBeat);
    }

    /**
     * Imports an ADM BWF (.wav with embedded {@code axml} chunk) and
     * materializes its bed channels and audio objects as project tracks.
     *
     * <p>Behaviour:</p>
     * <ul>
     *   <li>Each ADM {@code audioObject} becomes a new audio track with an
     *       {@link AudioClip} containing that object's audio.</li>
     *   <li>Bed channels collectively become a single multi-channel
     *       audio track named {@code "Bed (<layout>)"}.</li>
     *   <li>The first created track (bed track if present, otherwise the
     *       first object track) is returned via the {@link AudioImportResult}.</li>
     * </ul>
     *
     * <p>For full access to per-object spatial metadata, automation
     * envelopes and unmatched ADM tags, use {@link #importAdmBwfDetailed(Path, double)}
     * which exposes the underlying {@link AdmImportResult}.</p>
     *
     * @param file      the ADM BWF file
     * @param startBeat the beat position where each clip should start
     * @return an import result for the first track produced
     * @throws IOException if the file cannot be read
     */
    public AudioImportResult importAdmBwf(Path file, double startBeat) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        DecodedAudioFile decoded = decodeAdmBwf(file, projectSampleRate(), ImportProgressListener.NONE);
        return place(decoded, startBeat, null).firstResult();
    }

    /**
     * Parses an ADM BWF file and returns its rich, deinterleaved spatial
     * import result without modifying the project.
     *
     * <p>Use this method when the caller needs access to the parsed
     * {@link com.benesquivelmusic.daw.core.spatial.objectbased.AudioObject}
     * metadata, per-object timed automation, the bed {@code SpeakerLayout},
     * or the unmatched {@code customMetadata} (e.g. {@code audioProgrammeName}
     * for round-trip preservation).</p>
     *
     * @param file      the ADM BWF file
     * @param startBeat the beat position where clips would be created
     *                  (currently unused — provided for symmetry with
     *                  {@link #importAdmBwf(Path, double)})
     * @return the parsed ADM import result
     * @throws IOException if the file cannot be read
     */
    public AdmImportResult importAdmBwfDetailed(Path file, double startBeat) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        if (startBeat < 0) {
            throw new IllegalArgumentException("startBeat must not be negative: " + startBeat);
        }
        return AdmBwfImporter.parse(file);
    }

    private static double framesToBeats(int numFrames, int sampleRate, double tempo) {
        double durationSeconds = (double) numFrames / sampleRate;
        return durationSeconds * (tempo / 60.0);
    }

    /**
     * Derives the clip name — also the name of a track created for it — from
     * the file name (without extension).
     */
    private static String deriveClipName(Path file) {
        String fileName = file.getFileName().toString();
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex > 0) {
            return fileName.substring(0, dotIndex);
        }
        return fileName;
    }
}
