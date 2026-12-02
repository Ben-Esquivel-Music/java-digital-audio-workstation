package com.benesquivelmusic.daw.core.project;

import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.concurrent.ChangeNotifier;
import com.benesquivelmusic.daw.core.marker.MarkerManager;
import com.benesquivelmusic.daw.core.mixer.ChannelLinkManager;
import com.benesquivelmusic.daw.core.mixer.CueBusManager;
import com.benesquivelmusic.daw.core.mixer.Mixer;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.mixer.VcaGroupManager;
import com.benesquivelmusic.daw.core.mixer.snapshot.MixerSnapshotManager;
import com.benesquivelmusic.daw.core.mixer.spatial.BedBusManager;
import com.benesquivelmusic.daw.core.persistence.ProjectMetadata;
import com.benesquivelmusic.daw.core.project.edit.NudgeSettings;
import com.benesquivelmusic.daw.core.recording.Metronome;
import com.benesquivelmusic.daw.core.reference.ReferenceTrack;
import com.benesquivelmusic.daw.core.reference.ReferenceTrackManager;
import com.benesquivelmusic.daw.core.telemetry.RoomConfiguration;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackColor;
import com.benesquivelmusic.daw.core.track.TrackGroup;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.sdk.edit.RippleMode;
import com.benesquivelmusic.daw.sdk.visualization.LoudnessTarget;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Represents an entire DAW project/session.
 *
 * <p>A project aggregates all tracks, the mixer, the transport,
 * the audio format configuration, and project metadata. When a track
 * is added, a corresponding mixer channel is automatically created.</p>
 *
 * <p><strong>Channel order equals track order</strong> as long as no track
 * id is in the project twice. {@code getMixer().getChannels()} is
 * {@link #getTracks()} mapped through
 * {@link #getMixerChannelForTrack(Track)}, element for element and in the
 * same order. The render path pairs track {@code t} with mixer channel
 * {@code t} by position (track buffers, mix-down, automation), and the
 * project file writes {@code <channels>} and {@code channel:<index>}
 * sidechain sources in mixer order and applies them by position on reopen,
 * so a channel out of place plays one track through another track's strip.
 * The four mutators that change either order keep them equal:
 * {@link #addTrack(Track)} appends to both for a track whose id is not
 * already in the project (re-adding a track that is present, or a track
 * that shares its id, appends to the track list only and breaks the
 * invariant), {@link #removeTrack(Track)} removes from both,
 * {@link #moveTrack(int, int)} moves both, and
 * {@link #duplicateTrack(Track)} inserts the copy right after the original
 * in both. Moving a track into or out of a folder
 * ({@link #moveTrackToFolder(Track, Track)},
 * {@link #removeTrackFromFolder(Track)}) reorders neither.</p>
 */
public final class DawProject {

    private String name;
    private final AudioFormat format;
    private final List<Track> tracks = new ArrayList<>();
    private final Mixer mixer;
    private final Transport transport;
    private final MarkerManager markerManager;
    private final ReferenceTrackManager referenceTrackManager;
    private final Metronome metronome;
    private final MixerSnapshotManager mixerSnapshotManager = new MixerSnapshotManager();
    private final CueBusManager cueBusManager = new CueBusManager();
    private final VcaGroupManager vcaGroupManager = new VcaGroupManager();
    private final ChannelLinkManager channelLinkManager = new ChannelLinkManager();
    private final BedBusManager bedBusManager = new BedBusManager();
    private RoomConfiguration roomConfiguration;
    private ProjectMetadata metadata;
    private volatile boolean dirty;

    /**
     * The source of every {@link #editRevision}: one counter for the whole
     * JVM, so two projects never share a revision and a model that replaced
     * another can never be mistaken for the one a save or checkpoint captured.
     */
    private static final AtomicLong EDIT_REVISIONS = new AtomicLong();

    /**
     * The project's edit revision (story 331, ruling F1): drawn from
     * {@link #EDIT_REVISIONS} when the project is created and again by every
     * {@link #markDirty()}, under {@link #dirtyLock}. {@code volatile} so
     * {@link #getEditRevision()} reads it without the lock.
     */
    private volatile long editRevision = EDIT_REVISIONS.incrementAndGet();

    /**
     * Tracks the mixer channel associated with each track, keyed by track ID.
     * The channel is kept in this map even after a track is removed, so that
     * undoing a remove can re-add the same channel object without creating
     * a duplicate. Mapping {@link #tracks} through this map gives the mixer's
     * channel list in order (see the class Javadoc).
     */
    private final Map<String, MixerChannel> trackChannelMap = new LinkedHashMap<>();
    private final List<TrackGroup> trackGroups = new ArrayList<>();
    private int nextColorIndex;
    private RippleMode rippleMode = RippleMode.OFF;
    private NudgeSettings nudgeSettings = NudgeSettings.DEFAULT;
    private LoudnessTarget loudnessTarget = LoudnessTarget.SPOTIFY;
    private String activeHrtfProfileName;
    /**
     * Story 282 — Mission Control named-layout JSON blob, written by
     * {@code LayoutManager.toJson()} and consumed by
     * {@code LayoutManager.fromJson(String)}. The schema is opaque to
     * the project layer — it is treated as a string and round-tripped
     * through {@code ProjectSerializer} / {@code ProjectDeserializer}
     * verbatim. {@code null} (default for new / legacy projects) means
     * "no saved layouts; fall back to the Default built-in".
     */
    private String layoutJson;
    private volatile ViewportState viewportState = ViewportState.defaultState();

    public ViewportState getViewportState() {
        return viewportState;
    }

    /** Store the view for the next save without marking the musical session as edited. */
    public void setViewportState(ViewportState viewportState) {
        this.viewportState = Objects.requireNonNull(viewportState);
    }

    // ── Toolkit-neutral change-notification seam (story 292) ─────────────────

    /**
     * The kinds of {@link DawProject} change a
     * {@link #addChangeListener(Consumer) listener} is notified of. A neutral
     * {@code Consumer<ChangeKind>} signal — never a {@code javafx.beans.Property}
     * — mirroring the seam on {@code Track} / {@code Transport} /
     * {@code MixerChannel} (stories 290/291), so {@code daw-core} stays
     * JavaFX-free while {@code daw-app}'s {@code ProjectVM} can observe
     * project-level facts (Control Synchronization Design Book §2.5, §3.2, §9).
     */
    public enum ChangeKind {
        /** The {@linkplain #getName() project name} changed. */
        NAME,
        /** The {@linkplain #isDirty() unsaved-changes (dirty) flag} changed. */
        DIRTY,
        /**
         * The {@linkplain #getTracks() track list} changed — a track was added,
         * removed, moved, or duplicated.
         */
        TRACKS
    }

    /**
     * Backs the toolkit-neutral {@code Consumer<ChangeKind>} change signal — the
     * register / unregister / lock-free notify mechanism lives in the shared
     * {@link ChangeNotifier}.
     */
    private final ChangeNotifier<ChangeKind> changes = new ChangeNotifier<>();

    /**
     * Guards the {@link #dirty}-flag transition so a concurrent
     * {@link #markDirty()} / {@link #markClean()} cannot interleave and lose a state
     * change (and its {@link ChangeKind#DIRTY} signal). The {@code dirty} field is
     * {@code volatile} so {@link #isDirty()} reads the latest value without taking
     * this lock; the listener notification fires outside the lock.
     */
    private final Object dirtyLock = new Object();

    /**
     * Creates a new DAW project.
     *
     * @param name   the project name
     * @param format the audio format for this project
     */
    public DawProject(String name, AudioFormat format) {
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.format = Objects.requireNonNull(format, "format must not be null");
        this.mixer = new Mixer();
        // Story 322 — the VCA fader is audible: the mixer folds
        // effectiveLinearMultiplier into every member channel's gain.
        this.mixer.setVcaGroupManager(vcaGroupManager);
        this.transport = new Transport();
        this.markerManager = new MarkerManager();
        this.referenceTrackManager = new ReferenceTrackManager();
        this.metronome = new Metronome(format.sampleRate(), format.channels());
        this.metadata = ProjectMetadata.createNew(name);
    }

    /** Returns the project name. */
    public String getName() {
        return name;
    }

    /** Sets the project name. */
    public void setName(String name) {
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.metadata = metadata.withName(name);
        notifyChange(ChangeKind.NAME);
    }

    /** Returns the audio format. */
    public AudioFormat getFormat() {
        return format;
    }

    /**
     * Adds a track to the project and ensures a corresponding mixer channel exists.
     *
     * <p>Precondition for the channel-order invariant (see the class
     * comment): the track's id is not already in the project. For such a
     * track the track list and the mixer both grow by one, at the end.
     * Re-adding a track that is present, or adding a track that shares its
     * id, appends it to the track list only — its channel is already in
     * the mixer — and leaves the two orders unequal.</p>
     *
     * <p>If the track has been added and removed before (e.g. via undo/redo), the
     * original {@link MixerChannel} is reused rather than creating a new one, which
     * keeps the mixer channel count consistent across add/remove cycles.</p>
     *
     * <p>Story 283 invariant: when the track's id is a valid UUID string,
     * the lazily-created channel is constructed so that
     * {@code channel.getId().equals(UUID.fromString(track.getId()))} holds.
     * Subscribers to {@code MixerEvent.ChannelRemoved} can therefore treat
     * {@code channelId()} as a {@code trackId} directly. Every track id is a
     * UUID string: {@link Track#Track(String, TrackType)} mints one, and
     * {@link Track#Track(UUID, String, TrackType)} — the constructor the
     * project deserializer restores a saved id with — stores the
     * {@link UUID} it is given. The random-id fallback covers only a
     * hypothetical non-UUID id, for which the invariant would not apply.</p>
     *
     * @param track the track to add
     */
    public void addTrack(Track track) {
        Objects.requireNonNull(track, "track must not be null");
        tracks.add(track);
        MixerChannel channel = trackChannelMap.computeIfAbsent(
                track.getId(),
                _ -> new MixerChannel(track.getName(), parseUuidOrRandom(track.getId())));
        channel.setColor(track.getColor());
        if (!mixer.getChannels().contains(channel)) {
            mixer.addChannel(channel);
        }
        notifyChange(ChangeKind.TRACKS);
    }

    private static UUID parseUuidOrRandom(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return UUID.randomUUID();
        }
    }

    /**
     * Creates and adds a new audio track with the given name.
     *
     * @param name the track name
     * @return the newly created track
     */
    public Track createAudioTrack(String name) {
        Track track = new Track(name, TrackType.AUDIO);
        track.setColor(TrackColor.fromPaletteIndex(nextColorIndex++));
        addTrack(track);
        return track;
    }

    /**
     * Creates and adds a new MIDI track with the given name.
     *
     * @param name the track name
     * @return the newly created track
     */
    public Track createMidiTrack(String name) {
        Track track = new Track(name, TrackType.MIDI);
        track.setColor(TrackColor.fromPaletteIndex(nextColorIndex++));
        addTrack(track);
        return track;
    }

    /**
     * Removes a track from the project and removes its mixer channel from the
     * active mixer. The track-to-channel mapping is retained so that a subsequent
     * {@link #addTrack(Track)} call (e.g. from an undo operation) reuses the same
     * channel rather than creating a duplicate.
     *
     * @param track the track to remove
     * @return {@code true} if the track was removed
     */
    public boolean removeTrack(Track track) {
        boolean removed = tracks.remove(track);
        if (removed) {
            MixerChannel channel = trackChannelMap.get(track.getId());
            if (channel != null) {
                mixer.removeChannel(channel);
            }
            notifyChange(ChangeKind.TRACKS);
        }
        return removed;
    }

    /** Releases every project-owned insert, including channels retained for undo. */
    public java.util.concurrent.CompletableFuture<Void> disposeInsertsWhenQuiescent() {
        mixer.getDelayCompensation().close();
        var channels = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<MixerChannel, Boolean>());
        channels.addAll(trackChannelMap.values());
        channels.addAll(mixer.getOwnedChannels());
        var futures = channels.stream().map(MixerChannel::disposeInsertsWhenQuiescent)
                .toArray(java.util.concurrent.CompletableFuture[]::new);
        return java.util.concurrent.CompletableFuture.allOf(futures);
    }

    /**
     * Moves a track from one position to another in the track list and
     * reorders the corresponding mixer channel to match.
     *
     * @param fromIndex the current index of the track to move
     * @param toIndex   the target index for the track
     * @throws IndexOutOfBoundsException if either index is out of range
     */
    public void moveTrack(int fromIndex, int toIndex) {
        if (fromIndex < 0 || fromIndex >= tracks.size()) {
            throw new IndexOutOfBoundsException("fromIndex out of range: " + fromIndex);
        }
        if (toIndex < 0 || toIndex >= tracks.size()) {
            throw new IndexOutOfBoundsException("toIndex out of range: " + toIndex);
        }
        if (fromIndex == toIndex) {
            return;
        }
        Track track = tracks.remove(fromIndex);
        tracks.add(toIndex, track);
        mixer.moveChannel(fromIndex, toIndex);
        notifyChange(ChangeKind.TRACKS);
    }

    /**
     * Returns an unmodifiable view of the tracks.
     *
     * @return the list of tracks
     */
    public List<Track> getTracks() {
        return Collections.unmodifiableList(tracks);
    }

    /**
     * Returns the {@link MixerChannel} associated with the given track, or
     * {@code null} if no channel has been created for it yet.
     *
     * @param track the track whose mixer channel is requested
     * @return the associated mixer channel, or {@code null}
     */
    public MixerChannel getMixerChannelForTrack(Track track) {
        Objects.requireNonNull(track, "track must not be null");
        return trackChannelMap.get(track.getId());
    }

    /**
     * Reverse lookup of {@link #getMixerChannelForTrack(Track)}: the track
     * whose mixer channel is {@code channel} (identity match), or empty for
     * a standalone channel (return bus, master) or a channel whose track has
     * been removed from the project.
     *
     * <p>Story 322 — the channel-intent path dual-writes the paired
     * {@code Track} when a mixer strip moves a {@code MixerChannel}, so the
     * arrangement surface stays consistent (Audio Engine Wiring Design Book
     * §2.10, §5.6).</p>
     *
     * @param channel the mixer channel to resolve (must not be {@code null})
     * @return the owning track, or empty if none
     */
    public Optional<Track> getTrackForChannel(MixerChannel channel) {
        Objects.requireNonNull(channel, "channel must not be null");
        for (Map.Entry<String, MixerChannel> entry : trackChannelMap.entrySet()) {
            if (entry.getValue() == channel) {
                String trackId = entry.getKey();
                for (Track track : tracks) {
                    if (track.getId().equals(trackId)) {
                        return Optional.of(track);
                    }
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * Duplicates the given track and adds the copy to the project.
     *
     * <p>The duplicated track receives a new unique ID, a new mixer channel,
     * and copies of its audio clips. The new track is inserted immediately after
     * the original in the track list, and its channel immediately after the
     * original's channel in the mixer, so channel order keeps matching track
     * order (see the class Javadoc).</p>
     *
     * @param track the track to duplicate
     * @return the new duplicated track
     * @throws IllegalArgumentException if the track is not in this project
     */
    public Track duplicateTrack(Track track) {
        Objects.requireNonNull(track, "track must not be null");
        int index = tracks.indexOf(track);
        if (index < 0) {
            throw new IllegalArgumentException("track is not in this project");
        }
        Track copy = track.duplicate(track.getName() + " (copy)");
        tracks.add(index + 1, copy);
        MixerChannel channel = new MixerChannel(copy.getName(), parseUuidOrRandom(copy.getId()));
        channel.setColor(copy.getColor());
        trackChannelMap.put(copy.getId(), channel);
        int originalChannelIndex = mixer.getChannels().indexOf(trackChannelMap.get(track.getId()));
        if (originalChannelIndex < 0) {
            mixer.addChannel(channel);
        } else {
            mixer.addChannel(originalChannelIndex + 1, channel);
        }
        notifyChange(ChangeKind.TRACKS);
        return copy;
    }

    /** Returns the mixer. */
    public Mixer getMixer() {
        return mixer;
    }

    /** Returns the transport. */
    public Transport getTransport() {
        return transport;
    }

    /** Returns the marker manager. */
    public MarkerManager getMarkerManager() {
        return markerManager;
    }

    /** Returns the reference track manager for A/B comparison. */
    public ReferenceTrackManager getReferenceTrackManager() {
        return referenceTrackManager;
    }

    /** Returns the metronome. */
    public Metronome getMetronome() {
        return metronome;
    }

    /**
     * Returns the mixer snapshot manager, which stores up to
     * {@link MixerSnapshotManager#MAX_SNAPSHOTS} saved mixer scenes plus two
     * dedicated A/B recall slots for rapid mix comparison.
     *
     * @return the mixer snapshot manager
     */
    public MixerSnapshotManager getMixerSnapshotManager() {
        return mixerSnapshotManager;
    }

    /**
     * Returns the manager for independent headphone/cue mix buses.
     *
     * <p>Each cue bus carries its own set of {@link com.benesquivelmusic.daw.core.mixer.CueSend
     * CueSend}s and is routed to a dedicated pair of hardware outputs so that
     * the singer, drummer, bassist, etc. can each have a different monitor
     * mix while tracking.</p>
     *
     * @return the cue bus manager (never null)
     */
    public CueBusManager getCueBusManager() {
        return cueBusManager;
    }

    /**
     * Returns the manager for {@link com.benesquivelmusic.daw.core.mixer.VcaGroup
     * VCA groups} — phantom faders that proportionally scale the levels of
     * member channels without introducing an additional summing point.
     *
     * <p>The manager is always present (never {@code null}); legacy projects
     * that had no VCAs simply load with an empty list.</p>
     *
     * @return the VCA group manager
     */
    public VcaGroupManager getVcaGroupManager() {
        return vcaGroupManager;
    }

    /**
     * Returns the manager for {@link com.benesquivelmusic.daw.core.mixer.ChannelLink
     * channel links} — the model behind the "stereo pair" / "Link Channels"
     * toggle that pairs two adjacent mono mixer channels so that core mixer
     * controls such as faders, pans, and mutes/solos can move together.
     * Insert and send link flags are also stored as part of the link
     * configuration for downstream layers (UI and audio path) that perform
     * the actual mirroring.
     *
     * <p>The manager is always present (never {@code null}); legacy projects
     * that had no links simply load with an empty list.</p>
     *
     * @return the channel link manager
     */
    public ChannelLinkManager getChannelLinkManager() {
        return channelLinkManager;
    }

    /**
     * Returns the manager for the project's Dolby Atmos {@link
     * com.benesquivelmusic.daw.core.mixer.spatial.BedBus bed bus} and the
     * per-track bed-channel routings that feed it.
     *
     * <p>The manager defaults to a 7.1.4 unity-gain bed bus and no routings;
     * legacy projects that lacked a bed bus simply load with this default.</p>
     *
     * @return the bed bus manager (never null)
     */
    public BedBusManager getBedBusManager() {
        return bedBusManager;
    }

    /**
     * Returns the room configuration for sound wave telemetry, or
     * {@code null} if no room has been configured for this project.
     *
     * @return the room configuration, or {@code null}
     */
    public RoomConfiguration getRoomConfiguration() {
        return roomConfiguration;
    }

    /**
     * Sets the room configuration for sound wave telemetry.
     *
     * @param roomConfiguration the room configuration, or {@code null} to clear
     */
    public void setRoomConfiguration(RoomConfiguration roomConfiguration) {
        this.roomConfiguration = roomConfiguration;
    }

    /**
     * Adds a reference track for A/B comparison.
     *
     * <p>Reference tracks bypass the mixer effects chain and are excluded
     * from export. The first added reference track becomes the active one.</p>
     *
     * @param referenceTrack the reference track to add
     * @throws NullPointerException if referenceTrack is {@code null}
     */
    public void addReferenceTrack(ReferenceTrack referenceTrack) {
        Objects.requireNonNull(referenceTrack, "referenceTrack must not be null");
        referenceTrackManager.addReferenceTrack(referenceTrack);
    }

    /**
     * Removes a reference track.
     *
     * @param referenceTrack the reference track to remove
     * @return {@code true} if the track was removed
     */
    public boolean removeReferenceTrack(ReferenceTrack referenceTrack) {
        return referenceTrackManager.removeReferenceTrack(referenceTrack);
    }

    /** Returns the project metadata. */
    public ProjectMetadata getMetadata() {
        return metadata;
    }

    /** Sets the project metadata. */
    public void setMetadata(ProjectMetadata metadata) {
        this.metadata = Objects.requireNonNull(metadata, "metadata must not be null");
    }

    /**
     * Returns whether the project has unsaved changes.
     *
     * @return {@code true} if the project has been modified since the last save
     */
    public boolean isDirty() {
        return dirty;
    }

    /**
     * Marks the project as having unsaved changes. Fires {@link ChangeKind#DIRTY}
     * exactly once on the clean&rarr;dirty transition (idempotent while already
     * dirty). The check-and-set runs under {@link #dirtyLock} so a concurrent
     * {@link #markClean()} cannot interleave and drop the transition; the signal is
     * fired outside the lock (a listener callback is never run while holding it).
     *
     * <p>Every call, also while already dirty, advances the
     * {@linkplain #getEditRevision() edit revision}: an edit made after a save or
     * a checkpoint captured the project is always told apart from the captured
     * state.</p>
     */
    public void markDirty() {
        synchronized (dirtyLock) {
            editRevision = EDIT_REVISIONS.incrementAndGet();
            if (dirty) {
                return;
            }
            dirty = true;
        }
        notifyChange(ChangeKind.DIRTY);
    }

    /**
     * Returns the project's edit revision (story 331, ruling F1): a number
     * taken when the project was created and replaced by a larger one on every
     * {@link #markDirty()} call, also while the project is already dirty. It
     * is unique across every project of the JVM, so a revision read from one
     * model never equals one read from another.
     *
     * <p>A save or a checkpoint reads it before it captures the project; the
     * capture holds the project as of that revision until the revision
     * moves on. {@link #markClean()} does not change it.</p>
     *
     * @return the current edit revision; any thread may read it
     */
    public long getEditRevision() {
        return editRevision;
    }

    /**
     * Marks the project clean if it has not been edited since
     * {@code revision} was read (story 331, ruling F1): a save written from a
     * capture taken at {@code revision} clears the unsaved-changes flag only
     * when no {@link #markDirty()} ran after that capture, so an edit made
     * while the save was writing keeps the project dirty. Fires
     * {@link ChangeKind#DIRTY} once on the dirty&rarr;clean transition, under
     * the same {@link #dirtyLock} guard as {@link #markDirty()} and outside it.
     *
     * @param revision the {@linkplain #getEditRevision() edit revision} the
     *                 written capture was taken at
     * @return {@code true} when the project is still at {@code revision} and
     *         is now clean (also when it already was); {@code false} when it
     *         was edited since and stays as it is
     */
    public boolean markCleanIfUnchanged(long revision) {
        synchronized (dirtyLock) {
            if (editRevision != revision) {
                return false;
            }
            if (!dirty) {
                return true;
            }
            dirty = false;
        }
        notifyChange(ChangeKind.DIRTY);
        return true;
    }

    /**
     * Marks the project as clean (all changes saved). Fires {@link ChangeKind#DIRTY}
     * exactly once on the dirty&rarr;clean transition (idempotent while already
     * clean), under the same {@link #dirtyLock} guard as {@link #markDirty()}.
     */
    public void markClean() {
        synchronized (dirtyLock) {
            if (!dirty) {
                return;
            }
            dirty = false;
        }
        notifyChange(ChangeKind.DIRTY);
    }

    // ── Change-listener registration (story 292) ─────────────────────────────

    /**
     * Registers a toolkit-neutral change listener notified after every
     * {@link ChangeKind name / dirty / tracks} change. The listener may be
     * invoked on whichever thread performed the mutation; a UI listener must
     * marshal onto the FX thread itself (the {@code ProjectVM} does so through
     * the story-289 {@code FxDispatcher}). Mirrors the seam on {@code Track} /
     * {@code Transport} / {@code MixerChannel}.
     *
     * @param listener the listener to add; must not be {@code null}
     * @return a {@link Runnable} removal token — running it (equivalently,
     *         calling {@link #removeChangeListener(Consumer)}) unregisters the
     *         listener
     * @throws NullPointerException if {@code listener} is {@code null}
     */
    public Runnable addChangeListener(Consumer<ChangeKind> listener) {
        return changes.add(listener);
    }

    /**
     * Unregisters a previously {@linkplain #addChangeListener(Consumer) added}
     * listener. A listener that was never added (or was already removed) is
     * silently ignored.
     *
     * @param listener the listener to remove; must not be {@code null}
     * @throws NullPointerException if {@code listener} is {@code null}
     */
    public void removeChangeListener(Consumer<ChangeKind> listener) {
        changes.remove(listener);
    }

    /** Notifies registered listeners of a change — delegates to {@link ChangeNotifier#fire}. */
    private void notifyChange(ChangeKind kind) {
        changes.fire(kind);
    }

    // ── Folder track support ────────────────────────────────────────────────

    /**
     * Creates and adds a new folder track with the given name.
     *
     * @param name the folder track name
     * @return the newly created folder track
     */
    public Track createFolderTrack(String name) {
        Track track = new Track(name, TrackType.FOLDER);
        track.setColor(TrackColor.fromPaletteIndex(nextColorIndex++));
        addTrack(track);
        return track;
    }

    /**
     * Moves a track into a folder track as a child.
     *
     * <p>If the track is already a child of another folder, it is removed
     * from the previous parent first.</p>
     *
     * @param track  the track to move into the folder
     * @param folder the destination folder track
     * @throws NullPointerException     if either argument is {@code null}
     * @throws IllegalArgumentException if folder is not a folder track,
     *                                  or if the track is the folder itself
     */
    public void moveTrackToFolder(Track track, Track folder) {
        Objects.requireNonNull(track, "track must not be null");
        Objects.requireNonNull(folder, "folder must not be null");
        if (folder.getType() != TrackType.FOLDER) {
            throw new IllegalArgumentException("target must be a folder track");
        }
        if (track == folder) {
            throw new IllegalArgumentException("a track cannot be moved into itself");
        }
        Track previousParent = track.getParentTrack();
        if (previousParent != null) {
            previousParent.removeChildTrack(track);
        }
        folder.addChildTrack(track);
        // Announce the structural change like addTrack/removeTrack/moveTrack do,
        // so reactive consumers (ProjectVM.tracks → the arrangement canvas) repaint
        // for a folder re-nesting (story 293 review #4).
        notifyChange(ChangeKind.TRACKS);
    }

    /**
     * Removes a track from its parent folder, making it a top-level track.
     *
     * @param track the track to remove from its folder
     * @throws NullPointerException     if track is {@code null}
     * @throws IllegalStateException    if the track has no parent folder
     */
    public void removeTrackFromFolder(Track track) {
        Objects.requireNonNull(track, "track must not be null");
        Track parent = track.getParentTrack();
        if (parent == null) {
            throw new IllegalStateException("track is not in a folder");
        }
        parent.removeChildTrack(track);
        // Announce the structural change so reactive consumers (ProjectVM.tracks →
        // the arrangement canvas) repaint for the folder removal (story 293 review #4).
        notifyChange(ChangeKind.TRACKS);
    }

    // ── Track group support ─────────────────────────────────────────────────

    /**
     * Creates a new track group with the given name and tracks.
     *
     * @param name   the group name
     * @param tracks the tracks to include in the group
     * @return the newly created track group
     * @throws NullPointerException if name or tracks is {@code null}
     */
    public TrackGroup createTrackGroup(String name, List<Track> tracks) {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(tracks, "tracks must not be null");
        TrackGroup group = new TrackGroup(name);
        for (Track track : tracks) {
            group.addTrack(track);
        }
        trackGroups.add(group);
        return group;
    }

    /**
     * Adds an existing track group to the project. Used by undo operations
     * to re-add a previously removed group.
     *
     * @param group the track group to add
     */
    public void addTrackGroup(TrackGroup group) {
        Objects.requireNonNull(group, "group must not be null");
        if (!trackGroups.contains(group)) {
            trackGroups.add(group);
        }
    }

    /**
     * Removes a track group from the project.
     *
     * @param group the track group to remove
     * @return {@code true} if the group was removed
     */
    public boolean removeTrackGroup(TrackGroup group) {
        return trackGroups.remove(group);
    }

    /**
     * Returns an unmodifiable view of the track groups in this project.
     *
     * @return the list of track groups
     */
    public List<TrackGroup> getTrackGroups() {
        return Collections.unmodifiableList(trackGroups);
    }

    // ── Ripple edit mode ────────────────────────────────────────────────────

    /**
     * Returns the current {@link RippleMode} for this project.
     *
     * <p>Ripple mode governs whether clip delete, cut, and move operations
     * propagate a gap-closing shift across later clips on the same track
     * ({@link RippleMode#PER_TRACK}), across every track
     * ({@link RippleMode#ALL_TRACKS}), or not at all ({@link RippleMode#OFF}).</p>
     *
     * @return the current ripple mode (never {@code null})
     */
    public RippleMode getRippleMode() {
        return rippleMode;
    }

    /**
     * Sets the ripple mode for this project.
     *
     * @param rippleMode the new ripple mode (must not be {@code null})
     */
    public void setRippleMode(RippleMode rippleMode) {
        this.rippleMode = Objects.requireNonNull(rippleMode, "rippleMode must not be null");
    }

    // ── Nudge settings ──────────────────────────────────────────────────────

    /**
     * Returns the current {@link NudgeSettings} for this project — the
     * unit and amount used by the {@code Ctrl+Left/Right} nudge
     * keyboard shortcuts.
     *
     * <p>Defaults to {@link NudgeSettings#DEFAULT} (one grid step) for
     * new or pre-existing projects.</p>
     *
     * @return the current nudge settings (never {@code null})
     */
    public NudgeSettings getNudgeSettings() {
        return nudgeSettings;
    }

    /**
     * Sets the nudge settings for this project.
     *
     * @param nudgeSettings the new nudge settings (must not be {@code null})
     */
    public void setNudgeSettings(NudgeSettings nudgeSettings) {
        this.nudgeSettings = Objects.requireNonNull(nudgeSettings,
                "nudgeSettings must not be null");
    }

    // ── Loudness target ─────────────────────────────────────────────────────

    /**
     * Returns the active platform/genre {@link LoudnessTarget} for this
     * project — used to drive the EBU R128 meter's target line, the
     * numeric readout's target-delta, and {@link
     * com.benesquivelmusic.daw.core.analysis.LoudnessMeter#validateForExport}
     * during export.
     *
     * <p>Defaults to {@link LoudnessTarget#SPOTIFY} for new projects.</p>
     *
     * @return the active loudness target (never {@code null})
     */
    public LoudnessTarget getLoudnessTarget() {
        return loudnessTarget;
    }

    /**
     * Sets the active platform/genre {@link LoudnessTarget} for this
     * project. The selection is persisted via {@code ProjectSerializer}.
     *
     * @param loudnessTarget the new loudness target (must not be {@code null})
     */
    public void setLoudnessTarget(LoudnessTarget loudnessTarget) {
        this.loudnessTarget = Objects.requireNonNull(loudnessTarget,
                "loudnessTarget must not be null");
    }

    // ── Active HRTF profile (binaural monitoring) ─────────────────────────────

    /**
     * Returns the active HRTF profile reference for binaural monitoring, or
     * {@code null} when no preference has been set (the
     * {@code BinauralMonitorPlugin} should fall back to its factory default).
     *
     * <p>The reference is purely a name — either one of the built-in
     * {@link com.benesquivelmusic.daw.sdk.spatial.HrtfProfile} display names,
     * or the file-stem of a personalized profile imported into
     * {@link com.benesquivelmusic.daw.core.spatial.binaural.HrtfProfileLibrary}.
     * Resolving a missing profile is the loader's responsibility (it should
     * fall back to the highest-matching factory profile and surface a one-shot
     * warning).</p>
     *
     * @return the active profile name, or {@code null} when unset
     */
    public String getActiveHrtfProfileName() {
        return activeHrtfProfileName;
    }

    /**
     * Sets the active HRTF profile reference for binaural monitoring. Pass
     * {@code null} to clear the project-level preference. The selection is
     * persisted by {@code ProjectSerializer}.
     *
     * @param name profile name (factory display name or imported file-stem),
     *             or {@code null} to clear
     */
    public void setActiveHrtfProfileName(String name) {
        this.activeHrtfProfileName = (name == null || name.isBlank()) ? null : name;
    }

    // ── Mission Control named layout (story 282) ─────────────────────────────

    /**
     * Returns the opaque {@code LayoutManager} JSON blob that captures
     * the project's user-saved named layouts and the currently-active
     * layout name. The string is produced by
     * {@code LayoutManager.toJson()} and consumed by
     * {@code LayoutManager.fromJson(String)}; the project layer treats
     * it as opaque.
     *
     * @return the layout JSON, or {@code null} if the project has no
     *         persisted layout state (legacy projects / new projects)
     */
    public String getLayoutJson() {
        return layoutJson;
    }

    /**
     * Sets the opaque {@code LayoutManager} JSON blob to be persisted
     * with this project. Blank / {@code null} clears the field so the
     * loader falls back to the Default built-in.
     */
    public void setLayoutJson(String json) {
        this.layoutJson = (json == null || json.isBlank()) ? null : json;
    }
}
