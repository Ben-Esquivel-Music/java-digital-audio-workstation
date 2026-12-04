package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.clip.Clip;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;
import com.benesquivelmusic.daw.sdk.audio.TimelineRegion;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An audio clip placed on a track's timeline.
 *
 * <p>Each clip references a source audio file or buffer and is positioned
 * at a specific beat on the timeline with a given duration.</p>
 *
 * <p><strong>Segment references</strong> (Recording Reliability book §3.3,
 * §5.3 "Reference completeness"; story 323). A recorded take is streamed to
 * disk as one or more WAV segments; the clip carries the complete, ordered
 * list in {@link #getSourceSegmentPaths()}. Invariant: when that list is
 * non-empty, {@link #getSourceFilePath()} equals its first element — the
 * head is <em>derived</em> from the list, the list is the authority. A clip
 * backed by a single file (an import, a bounce) has an empty list and a
 * free-standing {@code sourceFilePath}.</p>
 *
 * <p><strong>Comp output</strong> (book §3.5). A clip a comp compiled onto
 * the main lane carries the compile pass that produced it as its owner
 * ({@link #compOutputOwner()}); the next compile replaces every clip of the
 * track that any pass of that comp owns. Edits that leave comp output comp
 * output keep the owner: an in-place edit (move, trim, fade, gain, stretch,
 * …) changes nothing about it, {@link #splitAt} gives it to both halves and
 * {@link #trimmedCopy} to the remnant. A copy the user makes —
 * {@link #duplicate()}, and every paste and track duplicate built on it — is
 * a user clip. A comp clip moved to another track keeps its owner, which is
 * inert there, so it behaves as a user clip on that track; the move clears
 * the owner only when the destination's comping holds the clip as
 * superseded output ({@link CrossTrackMoveAction}). Output a later compile
 * replaced never re-enters its own track ({@code Track.addClip}). The owner
 * is runtime state: it is not persisted.</p>
 */
public final class AudioClip implements TimelineRegion, Clip {

    private final String id;
    private String name;
    private double startBeat;
    private double durationBeats;
    private double sourceOffsetBeats;
    private String sourceFilePath;
    private List<String> sourceSegmentPaths = List.of();
    private double gainDb;
    private boolean reversed;
    private boolean locked;
    private double fadeInBeats;
    private double fadeOutBeats;
    private FadeCurveType fadeInCurveType;
    private FadeCurveType fadeOutCurveType;
    private double timeStretchRatio;
    private double pitchShiftSemitones;
    private StretchQuality stretchQuality;
    // Volatile: a recorded clip is already on its track, where the audio
    // thread reads this field, when another thread attaches its audio.
    private volatile float[][] audioData;
    private SourceRateMetadata sourceRateMetadata;
    private ClipGainEnvelope gainEnvelope;
    /** The comp this clip is output of, or {@code null} for a user clip. */
    private CompOutputOwner compOutputOwner;

    /**
     * Creates a new audio clip.
     *
     * @param name           the display name
     * @param startBeat      the start position in beats
     * @param durationBeats  the duration in beats
     * @param sourceFilePath the path to the source audio file (may be {@code null})
     */
    public AudioClip(String name, double startBeat, double durationBeats, String sourceFilePath) {
        this.id = UUID.randomUUID().toString();
        this.name = Objects.requireNonNull(name, "name must not be null");
        if (startBeat < 0) {
            throw new IllegalArgumentException("startBeat must not be negative: " + startBeat);
        }
        if (durationBeats <= 0) {
            throw new IllegalArgumentException("durationBeats must be positive: " + durationBeats);
        }
        this.startBeat = startBeat;
        this.durationBeats = durationBeats;
        this.sourceOffsetBeats = 0.0;
        this.sourceFilePath = sourceFilePath;
        this.gainDb = 0.0;
        this.reversed = false;
        this.locked = false;
        this.fadeInBeats = 0.0;
        this.fadeOutBeats = 0.0;
        this.fadeInCurveType = FadeCurveType.LINEAR;
        this.fadeOutCurveType = FadeCurveType.LINEAR;
        this.timeStretchRatio = 1.0;
        this.pitchShiftSemitones = 0.0;
        this.stretchQuality = StretchQuality.MEDIUM;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = Objects.requireNonNull(name, "name must not be null");
    }

    @Override
    public double getStartBeat() {
        return startBeat;
    }

    public void setStartBeat(double startBeat) {
        if (startBeat < 0) {
            throw new IllegalArgumentException("startBeat must not be negative: " + startBeat);
        }
        this.startBeat = startBeat;
    }

    @Override
    public double getDurationBeats() {
        return durationBeats;
    }

    public void setDurationBeats(double durationBeats) {
        if (durationBeats <= 0) {
            throw new IllegalArgumentException("durationBeats must be positive: " + durationBeats);
        }
        this.durationBeats = durationBeats;
    }

    @Override
    public double getSourceOffsetBeats() {
        return sourceOffsetBeats;
    }

    public void setSourceOffsetBeats(double sourceOffsetBeats) {
        this.sourceOffsetBeats = sourceOffsetBeats;
    }

    /**
     * Returns the path to the source audio file. When
     * {@link #getSourceSegmentPaths()} is non-empty this is its first element.
     */
    public String getSourceFilePath() {
        return sourceFilePath;
    }

    /**
     * Sets the source audio file path.
     *
     * @throws IllegalArgumentException if {@link #getSourceSegmentPaths()} is
     *         non-empty and {@code sourceFilePath} is not its first element —
     *         the segment list is the authority for a recorded take; clear it
     *         first ({@code setSourceSegmentPaths(List.of())}) to re-point the
     *         clip at a single file
     */
    public void setSourceFilePath(String sourceFilePath) {
        if (!sourceSegmentPaths.isEmpty()
                && !Objects.equals(sourceFilePath, sourceSegmentPaths.getFirst())) {
            throw new IllegalArgumentException("sourceFilePath must equal the first segment ("
                    + sourceSegmentPaths.getFirst() + ") while the clip carries a segment list; was: "
                    + sourceFilePath);
        }
        this.sourceFilePath = sourceFilePath;
    }

    /**
     * Returns the ordered, immutable list of segment files that together
     * hold this clip's audio (manifest order), or an empty list for a clip
     * backed by a single file. A take recorded in this session holds
     * absolute paths. After a load with a known project directory
     * ({@code ProjectDeserializer.deserialize(String, Path)}) each element is
     * an absolute path, or — when the project file's reference could not be
     * resolved against that directory — the reference as written: code that
     * opens a segment treats an element that is not an absolute path on this
     * platform as naming no file ({@code ProjectPaths.isAbsoluteReference}).
     * The serializer writes an element under the project directory
     * project-relative and every other element as it is held.
     */
    public List<String> getSourceSegmentPaths() {
        return sourceSegmentPaths;
    }

    /**
     * Sets the ordered segment list. A non-empty list also sets
     * {@link #getSourceFilePath()} to its first element (the head invariant);
     * an empty list leaves {@code sourceFilePath} untouched. The list is
     * checked before anything is assigned, so a refused call leaves both the
     * list and the head as they were.
     *
     * @param sourceSegmentPaths the segment paths in playback order; copied,
     *                           must not be {@code null}, contain {@code null}
     *                           or contain an empty element (a whitespace-only
     *                           element is accepted)
     * @throws NullPointerException     if the list or an element is {@code null}
     * @throws IllegalArgumentException naming its index, if an element is empty
     *         ({@link String#isEmpty()}): the saved form cannot carry one —
     *         {@code ProjectDeserializer} skips a {@code <source-segment>} whose
     *         {@code path} is empty, with a WARNING — so accepting it would let
     *         a save/load cycle shorten the list, move every later segment up
     *         one place and, when the empty element is first, change the head
     */
    public void setSourceSegmentPaths(List<String> sourceSegmentPaths) {
        List<String> copy = List.copyOf(
                Objects.requireNonNull(sourceSegmentPaths, "sourceSegmentPaths must not be null"));
        for (int i = 0; i < copy.size(); i++) {
            if (copy.get(i).isEmpty()) {
                throw new IllegalArgumentException("sourceSegmentPaths[" + i + "] must not be empty: "
                        + "a saved project cannot carry an empty segment path");
            }
        }
        this.sourceSegmentPaths = copy;
        if (!copy.isEmpty()) {
            this.sourceFilePath = copy.getFirst();
        }
    }

    /**
     * Makes this clip read what {@code other} reads: its source file path,
     * source segment list, source-rate metadata and audio buffer, whatever
     * this clip held before. Nothing else changes.
     *
     * <p>For a clip an edit put back on its track after it was off it — a
     * redo re-adding the clip it built the first time — while a relink, a
     * Save As or a finished load re-pointed only the clips on the track.</p>
     *
     * @param other the clip whose source this clip takes; not {@code null}
     */
    public void takeSourceFrom(AudioClip other) {
        Objects.requireNonNull(other, "other must not be null");
        // Both fields at once: the other clip's pair already keeps the head invariant.
        this.sourceSegmentPaths = other.sourceSegmentPaths;
        this.sourceFilePath = other.sourceFilePath;
        this.sourceRateMetadata = other.sourceRateMetadata;
        this.audioData = other.audioData;
    }

    /** Returns the clip gain in dB. */
    public double getGainDb() {
        return gainDb;
    }

    /** Sets the clip gain in dB. */
    public void setGainDb(double gainDb) {
        this.gainDb = gainDb;
    }

    /** Returns whether this clip's audio is reversed. */
    public boolean isReversed() {
        return reversed;
    }

    /** Sets whether this clip's audio is reversed. */
    public void setReversed(boolean reversed) {
        this.reversed = reversed;
    }

    /**
     * Returns {@code true} when this clip is time-locked and refuses
     * position-changing operations (move, nudge, slip, ripple,
     * cross-track drag).
     *
     * <p>Locked clips still play, split, trim, and render normally —
     * lock is strictly about timeline position.</p>
     */
    @Override
    public boolean isLocked() {
        return locked;
    }

    /**
     * Sets the time-lock flag directly. Prefer
     * {@code SetClipLockedAction} for user-driven changes so the toggle
     * lands on the undo stack.
     */
    @Override
    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    @Override
    public String getDisplayName() {
        return name;
    }

    /** Returns the fade-in duration in beats. */
    public double getFadeInBeats() {
        return fadeInBeats;
    }

    /**
     * Sets the fade-in duration in beats.
     *
     * @param fadeInBeats the fade-in duration (must not be negative)
     */
    public void setFadeInBeats(double fadeInBeats) {
        if (fadeInBeats < 0) {
            throw new IllegalArgumentException("fadeInBeats must not be negative: " + fadeInBeats);
        }
        this.fadeInBeats = fadeInBeats;
    }

    /** Returns the fade-out duration in beats. */
    public double getFadeOutBeats() {
        return fadeOutBeats;
    }

    /**
     * Sets the fade-out duration in beats.
     *
     * @param fadeOutBeats the fade-out duration (must not be negative)
     */
    public void setFadeOutBeats(double fadeOutBeats) {
        if (fadeOutBeats < 0) {
            throw new IllegalArgumentException("fadeOutBeats must not be negative: " + fadeOutBeats);
        }
        this.fadeOutBeats = fadeOutBeats;
    }

    /** Returns the fade-in curve type. */
    public FadeCurveType getFadeInCurveType() {
        return fadeInCurveType;
    }

    /**
     * Sets the fade-in curve type.
     *
     * @param fadeInCurveType the curve type (must not be {@code null})
     */
    public void setFadeInCurveType(FadeCurveType fadeInCurveType) {
        this.fadeInCurveType = Objects.requireNonNull(fadeInCurveType, "fadeInCurveType must not be null");
    }

    /** Returns the fade-out curve type. */
    public FadeCurveType getFadeOutCurveType() {
        return fadeOutCurveType;
    }

    /**
     * Sets the fade-out curve type.
     *
     * @param fadeOutCurveType the curve type (must not be {@code null})
     */
    public void setFadeOutCurveType(FadeCurveType fadeOutCurveType) {
        this.fadeOutCurveType = Objects.requireNonNull(fadeOutCurveType, "fadeOutCurveType must not be null");
    }

    /**
     * Returns the time-stretch ratio applied to this clip.
     *
     * <p>A ratio of {@code 1.0} means no stretching. A ratio of {@code 2.0}
     * doubles the duration (half speed). A ratio of {@code 0.5} halves the
     * duration (double speed).</p>
     *
     * @return the time-stretch ratio (always positive)
     */
    public double getTimeStretchRatio() {
        return timeStretchRatio;
    }

    /**
     * Sets the time-stretch ratio for this clip.
     *
     * @param timeStretchRatio the stretch ratio (must be between 0.25 and 4.0 inclusive)
     * @throws IllegalArgumentException if the ratio is outside the valid range
     */
    public void setTimeStretchRatio(double timeStretchRatio) {
        if (timeStretchRatio < 0.25 || timeStretchRatio > 4.0) {
            throw new IllegalArgumentException(
                    "timeStretchRatio must be in [0.25, 4.0]: " + timeStretchRatio);
        }
        this.timeStretchRatio = timeStretchRatio;
    }

    /**
     * Returns the pitch-shift amount in semitones applied to this clip.
     *
     * <p>A value of {@code 0.0} means no pitch shift. Positive values shift
     * pitch up; negative values shift pitch down. Fractional values represent
     * cent adjustments (e.g. {@code 0.5} = 50 cents up).</p>
     *
     * @return the pitch shift in semitones
     */
    public double getPitchShiftSemitones() {
        return pitchShiftSemitones;
    }

    /**
     * Sets the pitch-shift amount in semitones for this clip.
     *
     * @param pitchShiftSemitones the pitch shift in semitones (must be between -24 and 24 inclusive)
     * @throws IllegalArgumentException if the shift is outside the valid range
     */
    public void setPitchShiftSemitones(double pitchShiftSemitones) {
        if (pitchShiftSemitones < -24.0 || pitchShiftSemitones > 24.0) {
            throw new IllegalArgumentException(
                    "pitchShiftSemitones must be in [-24, 24]: " + pitchShiftSemitones);
        }
        this.pitchShiftSemitones = pitchShiftSemitones;
    }

    /**
     * Returns the quality setting used for time-stretching and pitch-shifting.
     *
     * @return the stretch quality (never {@code null})
     */
    public StretchQuality getStretchQuality() {
        return stretchQuality;
    }

    /**
     * Sets the quality setting for time-stretching and pitch-shifting.
     *
     * @param stretchQuality the quality setting (must not be {@code null})
     */
    public void setStretchQuality(StretchQuality stretchQuality) {
        this.stretchQuality = Objects.requireNonNull(stretchQuality, "stretchQuality must not be null");
    }

    /**
     * Returns the raw audio sample data, or {@code null} while no audio is
     * attached — the clip then plays as silence and the render path skips
     * it.
     *
     * <p>A clip the recording pipeline builds names its segment files
     * ({@link #getSourceSegmentPaths()}) and declares what was captured
     * ({@link #getSourceRateMetadata()}); the pipeline itself never reads
     * them. Its audio is what the caller read back from those files, off
     * the capture path: handed to the pipeline before the stop is completed,
     * it is attached before the clip is added to its track; otherwise — no
     * audio was handed over, or the read failed — the clip has none.</p>
     *
     * <p>A clip a project load builds ({@code ProjectDeserializer}) carries
     * only its source references; after the open, the clip rehydrator
     * ({@code com.benesquivelmusic.daw.core.persistence.ClipRehydrator})
     * decodes each source off the owner thread and attaches the audio on it,
     * the same array to every clip that reads from one source. A source that
     * is missing or does not decode leaves its clips without audio and is a
     * row of the missing-assets report until it is relinked or skipped (a
     * skipped clip stays silent).</p>
     *
     * <p>The field is volatile, so a reader on any thread — the audio thread
     * reads it each time it renders the clip — sees either {@code null} or
     * the array a completed {@link #setAudioData} published.</p>
     *
     * @return audio data as {@code [channel][sample]} in [-1.0, 1.0], or {@code null}
     */
    public float[][] getAudioData() {
        return audioData;
    }

    /**
     * Sets the raw audio sample data for this clip. The array is published
     * as it is, not copied: fill it before the call and do not write to it
     * afterwards.
     *
     * @param audioData audio data as {@code [channel][sample]}, or {@code null}
     */
    public void setAudioData(float[][] audioData) {
        this.audioData = audioData;
    }

    /**
     * Returns the rate this clip's audio frames are at — the project rate
     * for an imported or reopened file, the capture rate for a recorded take
     * — or {@code null} when the clip is treated as playing at the session
     * rate (a clip with no audio, or one built by hand).
     *
     * <p>When the session rate differs from this rate, the render pipeline
     * plays the conversion made ahead of playback (see
     * {@link PlaybackConversionPreparer}), and the clip is silent while
     * that conversion is not ready.</p>
     *
     * @return the source-rate metadata, or {@code null} if absent
     */
    public SourceRateMetadata getSourceRateMetadata() {
        return sourceRateMetadata;
    }

    /**
     * Sets this clip's native sample-rate metadata.
     *
     * @param sourceRateMetadata the metadata, or {@code null} to clear it
     */
    public void setSourceRateMetadata(SourceRateMetadata sourceRateMetadata) {
        this.sourceRateMetadata = sourceRateMetadata;
    }

    /**
     * Returns this clip's per-clip gain envelope, if one has been set.
     *
     * <p>When absent, clip-level gain behaves as a single scalar determined
     * by {@link #getGainDb()}. When present, the render pipeline evaluates
     * the envelope sample-accurately, overriding the scalar.</p>
     *
     * @return the optional gain envelope
     */
    public Optional<ClipGainEnvelope> gainEnvelope() {
        return Optional.ofNullable(gainEnvelope);
    }

    /**
     * Real-time-safe accessor for the per-clip gain envelope that does
     * not allocate an {@link Optional}.
     *
     * <p>Prefer this over {@link #gainEnvelope()} on the audio thread
     * (e.g. inside {@code RenderPipeline.renderSegment}) to honor the
     * zero-heap-allocation contract of
     * {@code @RealTimeSafe}-annotated code paths.</p>
     *
     * @return the envelope, or {@code null} if none is set
     */
    public ClipGainEnvelope getGainEnvelope() {
        return gainEnvelope;
    }

    /**
     * Sets (or clears, when {@code null}) the per-clip gain envelope.
     *
     * @param gainEnvelope the new envelope, or {@code null} to revert to
     *                     the scalar {@link #getGainDb()} behavior
     */
    public void setGainEnvelope(ClipGainEnvelope gainEnvelope) {
        this.gainEnvelope = gainEnvelope;
    }

    /**
     * Returns the compile pass this clip is output of, if it is comp output;
     * empty for a user clip.
     *
     * @return the owning compile pass, or empty
     */
    public Optional<CompOutputOwner> compOutputOwner() {
        return Optional.ofNullable(compOutputOwner);
    }

    /**
     * Returns whether this clip carries exactly {@code owner}: output of that
     * one compile pass. It is not a comp-membership test — output of another
     * pass of the same comp does not match; the comping's own
     * {@code TakeComping.isCompOutput} matches every pass.
     *
     * @param owner the compile pass to test for; not {@code null}
     * @return {@code true} if this clip's owner is {@code owner}
     */
    public boolean isCompOutputOf(CompOutputOwner owner) {
        Objects.requireNonNull(owner, "owner must not be null");
        return compOutputOwner == owner;
    }

    /**
     * Makes this clip output of the compile pass {@code owner}, or, with
     * {@code null}, a user clip.
     *
     * @param owner the owning compile pass, or {@code null} for a user clip
     */
    public void setCompOutputOwner(CompOutputOwner owner) {
        this.compOutputOwner = owner;
    }

    /** Returns the end beat position (start + duration). */
    public double getEndBeat() {
        return startBeat + durationBeats;
    }

    /**
     * Trims this clip to the specified beat range by adjusting the start,
     * duration, and source offset so that only the audio between
     * {@code newStartBeat} and {@code newEndBeat} is retained.
     *
     * <p>The new range must be within the clip's current bounds.</p>
     *
     * @param newStartBeat the new start beat (must be &ge; current start)
     * @param newEndBeat   the new end beat (must be &le; current end and &gt; newStartBeat)
     * @throws IllegalArgumentException if the range is invalid
     */
    public void trimTo(double newStartBeat, double newEndBeat) {
        if (newStartBeat < startBeat) {
            throw new IllegalArgumentException(
                    "newStartBeat must be >= startBeat: " + newStartBeat);
        }
        if (newEndBeat > getEndBeat()) {
            throw new IllegalArgumentException(
                    "newEndBeat must be <= endBeat: " + newEndBeat);
        }
        if (newEndBeat <= newStartBeat) {
            throw new IllegalArgumentException(
                    "newEndBeat must be > newStartBeat: " + newEndBeat);
        }
        double offsetDelta = newStartBeat - startBeat;
        this.sourceOffsetBeats += offsetDelta;
        this.startBeat = newStartBeat;
        this.durationBeats = newEndBeat - newStartBeat;
    }

    /**
     * Creates a duplicate of this clip with a new unique ID.
     *
     * <p>The duplicate is a user clip even when this clip is comp output: a
     * copy the user placed is theirs, and no recompile removes it.</p>
     *
     * @return a new {@code AudioClip} with the same properties but a different
     *         ID and no {@linkplain #compOutputOwner() comp owner}
     */
    public AudioClip duplicate() {
        AudioClip copy = new AudioClip(name, startBeat, durationBeats, sourceFilePath);
        copy.setSourceOffsetBeats(sourceOffsetBeats);
        copy.setGainDb(gainDb);
        copy.setReversed(reversed);
        copy.setLocked(locked);
        copy.setFadeInBeats(fadeInBeats);
        copy.setFadeOutBeats(fadeOutBeats);
        copy.setFadeInCurveType(fadeInCurveType);
        copy.setFadeOutCurveType(fadeOutCurveType);
        copy.setTimeStretchRatio(timeStretchRatio);
        copy.setPitchShiftSemitones(pitchShiftSemitones);
        copy.setStretchQuality(stretchQuality);
        copy.setAudioData(audioData);
        copy.setSourceRateMetadata(sourceRateMetadata);
        copy.setGainEnvelope(gainEnvelope);
        copy.setSourceSegmentPaths(sourceSegmentPaths);
        return copy;
    }

    /**
     * Creates the remnant of this clip that covers {@code [newStartBeat,
     * newEndBeat)}: a {@link #duplicate()} trimmed to that range
     * ({@link #trimTo}) that keeps this clip's
     * {@linkplain #compOutputOwner() comp owner}. For the piece of an
     * existing clip an edit leaves in place of it — the parts of a clip a
     * paste-over does not cover, the part of a clip a crop keeps — which is
     * still what the clip was, comp output included. This clip is not
     * changed.
     *
     * @param newStartBeat the remnant's start beat (must be &ge; this clip's start)
     * @param newEndBeat   the remnant's end beat (must be &le; this clip's end
     *                     and &gt; {@code newStartBeat})
     * @return the remnant, with a new unique ID
     * @throws IllegalArgumentException if the range is invalid
     */
    public AudioClip trimmedCopy(double newStartBeat, double newEndBeat) {
        AudioClip remnant = duplicate();
        remnant.trimTo(newStartBeat, newEndBeat);
        remnant.setCompOutputOwner(compOutputOwner);
        return remnant;
    }

    /**
     * Splits this clip at the given beat position, truncating this clip and
     * returning a new clip that covers the remainder.
     *
     * <p>After the split, this clip's duration is reduced so that it ends at
     * {@code splitBeat}, and the returned clip starts at {@code splitBeat}
     * with the remaining duration. Both halves keep this clip's
     * {@linkplain #compOutputOwner() comp owner}.</p>
     *
     * @param splitBeat the beat position at which to split (must be strictly
     *                  between {@code startBeat} and {@code getEndBeat()})
     * @return the new clip covering the portion after the split point
     * @throws IllegalArgumentException if {@code splitBeat} is not within this clip's bounds
     */
    public AudioClip splitAt(double splitBeat) {
        if (splitBeat <= startBeat || splitBeat >= getEndBeat()) {
            throw new IllegalArgumentException(
                    "splitBeat must be strictly between startBeat and endBeat: " + splitBeat);
        }
        double remainingDuration = getEndBeat() - splitBeat;
        double splitSourceOffset = sourceOffsetBeats + (splitBeat - startBeat);

        AudioClip second = new AudioClip(name + " (split)", splitBeat, remainingDuration, sourceFilePath);
        second.setSourceOffsetBeats(splitSourceOffset);
        second.setGainDb(gainDb);
        second.setReversed(reversed);
        second.setLocked(locked);
        second.setFadeInBeats(0.0);
        second.setFadeOutBeats(fadeOutBeats);
        second.setFadeOutCurveType(fadeOutCurveType);
        second.setTimeStretchRatio(timeStretchRatio);
        second.setPitchShiftSemitones(pitchShiftSemitones);
        second.setStretchQuality(stretchQuality);
        second.setAudioData(audioData);
        second.setSourceRateMetadata(sourceRateMetadata);
        second.setGainEnvelope(gainEnvelope);
        second.setSourceSegmentPaths(sourceSegmentPaths);
        // Both halves are what the clip was: comp output stays comp output.
        second.setCompOutputOwner(compOutputOwner);

        // Truncate this clip
        this.durationBeats = splitBeat - startBeat;
        this.fadeOutBeats = 0.0;

        return second;
    }
}
