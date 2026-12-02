package com.benesquivelmusic.daw.core.persistence;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.automation.AutomationData;
import com.benesquivelmusic.daw.core.automation.AutomationLane;
import com.benesquivelmusic.daw.core.automation.AutomationParameter;
import com.benesquivelmusic.daw.core.automation.AutomationPoint;
import com.benesquivelmusic.daw.core.automation.ObjectParameterTarget;
import com.benesquivelmusic.daw.core.comping.CompRegion;
import com.benesquivelmusic.daw.core.comping.TakeComping;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.sdk.spatial.ObjectParameter;
import com.benesquivelmusic.daw.core.marker.Marker;
import com.benesquivelmusic.daw.core.marker.MarkerManager;
import com.benesquivelmusic.daw.core.marker.MarkerRange;
import com.benesquivelmusic.daw.core.midi.MidiCcEvent;
import com.benesquivelmusic.daw.core.midi.MidiCcLane;
import com.benesquivelmusic.daw.core.midi.MidiCcLaneType;
import com.benesquivelmusic.daw.core.midi.MidiClip;
import com.benesquivelmusic.daw.core.midi.MidiNoteData;
import com.benesquivelmusic.daw.core.midi.SoundFontAssignment;
import com.benesquivelmusic.daw.core.mixer.*;
import com.benesquivelmusic.daw.core.mixer.snapshot.ChannelSnapshot;
import com.benesquivelmusic.daw.core.mixer.snapshot.InsertSnapshot;
import com.benesquivelmusic.daw.core.mixer.snapshot.MixerSnapshot;
import com.benesquivelmusic.daw.core.mixer.snapshot.MixerSnapshotManager;
import com.benesquivelmusic.daw.core.mixer.snapshot.SendSnapshot;
import com.benesquivelmusic.daw.core.mixer.spatial.BedBus;
import com.benesquivelmusic.daw.core.mixer.spatial.BedBusManager;
import com.benesquivelmusic.daw.core.mixer.spatial.BedChannelRouting;
import com.benesquivelmusic.daw.core.plugin.LiveAnalyzerPlugin;
import com.benesquivelmusic.daw.core.plugin.MidiEffectPlugin;
import com.benesquivelmusic.daw.core.plugin.PluginSourceKind;
import com.benesquivelmusic.daw.core.plugin.builtin.midi.ArpeggiatorPlugin;
import com.benesquivelmusic.daw.core.preset.ReflectivePresetSerializer;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.project.ViewportState;
import com.benesquivelmusic.daw.core.project.edit.NudgeSettings;
import com.benesquivelmusic.daw.core.recording.Metronome;
import com.benesquivelmusic.daw.core.reference.ReferenceTrack;
import com.benesquivelmusic.daw.core.reference.ReferenceTrackManager;
import com.benesquivelmusic.daw.core.telemetry.RoomConfiguration;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackFoldState;
import com.benesquivelmusic.daw.core.track.TrackGroup;
import com.benesquivelmusic.daw.core.transport.TempoChangeEvent;
import com.benesquivelmusic.daw.core.transport.TempoMap;
import com.benesquivelmusic.daw.core.transport.TimeSignatureChangeEvent;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.sdk.audio.performance.DegradationPolicy;
import com.benesquivelmusic.daw.sdk.audio.performance.TrackCpuBudget;
import com.benesquivelmusic.daw.sdk.editor.PluginParameterStore;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;
import com.benesquivelmusic.daw.sdk.plugin.ExternalPluginHost;
import com.benesquivelmusic.daw.sdk.spatial.ImmersiveFormat;
import com.benesquivelmusic.daw.sdk.telemetry.AcousticTreatment;
import com.benesquivelmusic.daw.sdk.telemetry.AudienceMember;
import com.benesquivelmusic.daw.sdk.telemetry.CeilingShape;
import com.benesquivelmusic.daw.sdk.telemetry.MicrophonePlacement;
import com.benesquivelmusic.daw.sdk.telemetry.Position3D;
import com.benesquivelmusic.daw.sdk.transport.ClickOutput;
import com.benesquivelmusic.daw.sdk.transport.PreRollPostRoll;
import com.benesquivelmusic.daw.sdk.transport.PunchRegion;
import com.benesquivelmusic.daw.sdk.telemetry.RoomDimensions;
import com.benesquivelmusic.daw.sdk.telemetry.SoundSource;
import com.benesquivelmusic.daw.sdk.telemetry.SourceDirectivity;
import com.benesquivelmusic.daw.sdk.telemetry.SurfaceMaterialMap;
import com.benesquivelmusic.daw.sdk.telemetry.TreatmentKind;
import com.benesquivelmusic.daw.sdk.telemetry.WallAttachment;
import com.benesquivelmusic.daw.sdk.visualization.LoudnessTarget;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Serializes a {@link DawProject} into XML for persistence.
 *
 * <p>The serialized format captures the complete project state including
 * tracks, clips, mixer settings, transport state, and project metadata.
 * The output can be written to a {@code project.daw} file or used for
 * checkpoint snapshots.</p>
 */
public final class ProjectSerializer {

    private static final Logger LOG = Logger.getLogger(ProjectSerializer.class.getName());

    /**
     * Serializes the given project to an XML string.
     *
     * <p>Clip asset references that lie under the project directory
     * ({@code project.getMetadata().projectPath()}, when set) are written
     * project-relative with forward slashes; every other reference is
     * written verbatim — the {@link ProjectPaths} rule (story 323). A
     * project that has no directory yet relativises nothing.</p>
     *
     * @param project the project to serialize
     * @return the XML representation of the project
     * @throws IOException if serialization fails
     */
    public String serialize(DawProject project) throws IOException {
        return capture(project).toXml();
    }

    /**
     * Serializes the given project to an XML string, writing every asset
     * reference that {@code remap} names as its substitute instead — what a
     * project archive writes, whose document points at the archived copies
     * ({@code assets/<sha>_<name>}) while the live project keeps pointing
     * at the originals.
     *
     * <p>The substitution is applied as the document is written, so the
     * project is only read: no clip, take-lane clip or SoundFont assignment
     * is changed, and an edit or a recompile that runs while an archive is
     * being written can never copy a substitute into the live session. An
     * audio-clip reference — a clip's {@code source-file} and each of its
     * {@code source-segment} paths, of every clip the document writes
     * ({@link com.benesquivelmusic.daw.core.comping.TakeComping#clipsAsSaved},
     * the selection compile mid-audition included, and every take lane's
     * clips) — is looked up in
     * {@link AssetReferenceRemap#clipReferences()} and then goes through the
     * same project-relative rule as {@link #serialize(DawProject)}; a
     * SoundFont path is looked up, by its {@link Path#toString()} form, in
     * {@link AssetReferenceRemap#soundFontPaths()}. A reference the remap
     * does not name is written exactly as {@link #serialize(DawProject)}
     * writes it.</p>
     *
     * @param project the project to serialize
     * @param remap   the reference substitutions; {@link AssetReferenceRemap#NONE} for none
     * @return the XML representation of the project
     * @throws IOException if serialization fails
     */
    public String serialize(DawProject project, AssetReferenceRemap remap) throws IOException {
        Objects.requireNonNull(remap, "remap must not be null");
        return capture(project).toXml(remap);
    }

    /**
     * Captures the project as a document without rendering it (story 331;
     * Persistence Integrity book §2.3): the whole model walk runs here, on
     * the calling thread — the thread that owns the model, so no edit can
     * interleave with it — and the returned {@link ProjectDocument} renders
     * the XML later, on whatever thread it is handed to, without reading the
     * model again. {@code capture(project).toXml()} is
     * {@link #serialize(DawProject)} and
     * {@code capture(project).toXml(remap)} is
     * {@link #serialize(DawProject, AssetReferenceRemap)}, byte for byte.
     *
     * @param project the project to capture
     * @return the captured document, confined to one thread at a time
     * @throws IOException if no XML document can be created
     */
    public ProjectDocument capture(DawProject project) throws IOException {
        return capture(project, FormerRoots.NONE);
    }

    /**
     * {@link #capture(DawProject)}, writing the project's <em>former
     * roots</em> project-relative too (story 333, Save As; Persistence
     * Integrity book §3.3): a clip reference that the project-relative rule
     * leaves absolute and that lies strictly under a former root is written
     * as its path under that root when that root's own held set holds the
     * path — the copy holds that root's file there
     * ({@link ProjectPaths#relativize(Path, FormerRoots, String)}). A former
     * root is a folder this session saved the open project from as a copy, so
     * such a reference — a clip held only by the undo history and brought
     * back after the Save As re-pointed the live ones — names the copy's own
     * file; one whose file the copy does not hold stays absolute and still
     * names the original's. Pure path arithmetic, with no disk access, like
     * the rest of the capture.
     *
     * @param project     the project to capture
     * @param formerRoots the folders the open project was saved from as a copy this session, each with what the
     *                    copy holds of it; {@link FormerRoots#NONE} for none
     * @return the captured document, confined to one thread at a time
     * @throws IOException if no XML document can be created
     */
    public ProjectDocument capture(DawProject project, FormerRoots formerRoots) throws IOException {
        Objects.requireNonNull(formerRoots, "formerRoots must not be null");
        Path projectRoot = projectRootOf(project);
        ReferenceRecorder references = new ReferenceRecorder(projectRoot, formerRoots);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.newDocument();

            buildDocument(document, project, references);
            return new ProjectDocument(document, projectRoot, formerRoots, references.sites());
        } catch (ParserConfigurationException e) {
            throw new IOException("Failed to serialize project", e);
        }
    }

    /**
     * Returns the directory clip references are relativised against —
     * the project's saved directory — or {@code null} when the project has
     * none yet (unit tests, a project never saved).
     */
    private static Path projectRootOf(DawProject project) {
        return project.getMetadata() != null ? project.getMetadata().projectPath() : null;
    }

    /**
     * Asset-reference substitutions applied while a document is written
     * ({@link #serialize(DawProject, AssetReferenceRemap)}), keyed by the
     * reference as the live project holds it.
     *
     * @param clipReferences audio-clip references — a clip's source file and
     *                       each of its segment paths — to their substitutes
     * @param soundFontPaths SoundFont paths, in their {@link Path#toString()}
     *                       form, to their substitutes
     */
    public record AssetReferenceRemap(Map<String, String> clipReferences,
                                      Map<String, String> soundFontPaths) {

        /** No substitution: the document holds the project's own references. */
        public static final AssetReferenceRemap NONE = new AssetReferenceRemap(Map.of(), Map.of());

        /**
         * @throws NullPointerException if either map, or any key or value, is {@code null}
         */
        public AssetReferenceRemap {
            clipReferences = Map.copyOf(clipReferences);
            soundFontPaths = Map.copyOf(soundFontPaths);
        }
    }

    /**
     * How an audio-clip reference is written: the remap first, then the
     * project-relative rule with the project's former roots
     * ({@link ProjectPaths#relativize(Path, FormerRoots, String)}).
     */
    static String clipReference(Path projectRoot, FormerRoots formerRoots, AssetReferenceRemap remap,
                                String reference) {
        String written = reference == null
                ? null : remap.clipReferences().getOrDefault(reference, reference);
        return ProjectPaths.relativize(projectRoot, formerRoots, written);
    }

    /** How a SoundFont path, in its {@link Path#toString()} form, is written: the remap, then forward slashes. */
    static String soundFontPath(AssetReferenceRemap remap, String stored) {
        return remap.soundFontPaths().getOrDefault(stored, stored).replace('\\', '/');
    }

    /**
     * Writes asset references as {@link #serialize(DawProject)} does — no
     * remap — and records each site, with the reference as the live project
     * holds it, so the {@link ProjectDocument} can rewrite it through a remap
     * without reading the model again.
     */
    private static final class ReferenceRecorder {

        private final Path projectRoot;
        private final FormerRoots formerRoots;
        private final List<ProjectDocument.ReferenceSite> sites = new ArrayList<>();

        ReferenceRecorder(Path projectRoot, FormerRoots formerRoots) {
            this.projectRoot = projectRoot;
            this.formerRoots = formerRoots;
        }

        String clipReference(String reference) {
            return ProjectSerializer.clipReference(projectRoot, formerRoots, AssetReferenceRemap.NONE, reference);
        }

        String soundFontPath(Path path) {
            return ProjectSerializer.soundFontPath(AssetReferenceRemap.NONE, path.toString());
        }

        /** Records the attribute just written for {@code liveReference}. */
        void record(Attr attribute, ProjectDocument.ReferenceKind kind, String liveReference) {
            sites.add(new ProjectDocument.ReferenceSite(Objects.requireNonNull(attribute, "attribute"),
                    new ProjectDocument.AssetReference(kind, liveReference)));
        }

        List<ProjectDocument.ReferenceSite> sites() {
            return sites;
        }
    }

    private void buildDocument(Document document, DawProject project, ReferenceRecorder references) {
        Element root = document.createElement("daw-project");
        root.setAttribute("version", Integer.toString(
                com.benesquivelmusic.daw.core.persistence.migration.MigrationRegistry.CURRENT_VERSION));
        document.appendChild(root);

        buildMetadata(document, root, project);
        buildAudioFormat(document, root, project);
        buildTransport(document, root, project.getTransport());
        Set<UUID> writtenTrackIds = writtenTrackIds(project);
        buildTracks(document, root, project, references);
        buildMixer(document, root, project, writtenTrackIds);
        buildMarkers(document, root, project.getMarkerManager());
        buildTrackGroups(document, root, project);
        buildMetronome(document, root, project.getMetronome());
        buildReferenceTrackManager(document, root, project.getReferenceTrackManager());
        buildRoomConfiguration(document, root, project.getRoomConfiguration());
        buildMixerSnapshots(document, root, project.getMixerSnapshotManager(), project.getMixer());
        buildBedBus(document, root, project.getBedBusManager(), writtenTrackIds);
        buildRippleMode(document, root, project);
        buildNudgeSettings(document, root, project);
        buildLoudnessTarget(document, root, project);
        buildActiveHrtfProfile(document, root, project);
        buildLayout(document, root, project);
        buildViewport(document, root, project.getViewportState());
    }

    private void buildViewport(Document document, Element root, ViewportState state) {
        if (state.equals(ViewportState.defaultState())) {
            return;
        }
        Element viewport = document.createElement("arrangement-viewport");
        viewport.setAttribute("zoom", Double.toString(state.getHorizontalZoom()));
        viewport.setAttribute("track-height", Double.toString(state.getTrackHeight()));
        viewport.setAttribute("scroll-x-beats", Double.toString(state.getScrollXBeats()));
        viewport.setAttribute("scroll-y-pixels", Double.toString(state.getScrollYPixels()));
        root.appendChild(viewport);
    }

    /**
     * Persists the opaque {@code LayoutManager} JSON blob (story 282).
     * Embedded as a CDATA-wrapped text node so the (hand-rolled) inner
     * JSON does not need re-escaping. Omitted entirely when the project
     * has no layout state, so legacy projects round-trip byte-identical
     * until the user explicitly saves a layout.
     */
    private void buildLayout(Document document, Element root, DawProject project) {
        String json = project.getLayoutJson();
        if (json == null || json.isBlank()) {
            return;
        }
        Element elem = document.createElement("layout");
        // Split the content around "]]>" so we never prematurely terminate
        // a CDATA section — each segment is safe inside its own CDATA block.
        String[] parts = json.split("]]>", -1);
        for (int i = 0; i < parts.length; i++) {
            elem.appendChild(document.createCDATASection(parts[i] + (i < parts.length - 1 ? "]]" : "")));
            if (i < parts.length - 1) {
                elem.appendChild(document.createTextNode(">"));
            }
        }
        root.appendChild(elem);
    }

    private void buildActiveHrtfProfile(Document document, Element root, DawProject project) {
        String name = project.getActiveHrtfProfileName();
        if (name == null) {
            return;
        }
        Element elem = document.createElement("active-hrtf-profile");
        elem.setAttribute("name", name);
        root.appendChild(elem);
    }

    private void buildLoudnessTarget(Document document, Element root, DawProject project) {
        LoudnessTarget target = project.getLoudnessTarget();
        Element elem = document.createElement("loudness-target");
        elem.setAttribute("value", target.name());
        root.appendChild(elem);
    }

    private void buildNudgeSettings(Document document, Element root, DawProject project) {
        NudgeSettings ns = project.getNudgeSettings();
        Element elem = document.createElement("nudge-settings");
        elem.setAttribute("unit", ns.unit().name());
        elem.setAttribute("amount", String.valueOf(ns.amount()));
        root.appendChild(elem);
    }

    private void buildRippleMode(Document document, Element root, DawProject project) {
        // Always emit the element so that round-trip produces identical
        // output regardless of mode. OFF is the default and harmless to
        // preserve explicitly — it documents the user's intent.
        Element elem = document.createElement("ripple-mode");
        elem.setAttribute("value", project.getRippleMode().name());
        root.appendChild(elem);
    }

    private void buildMetadata(Document document, Element root, DawProject project) {
        Element metadata = document.createElement("metadata");
        root.appendChild(metadata);

        Element name = document.createElement("name");
        name.setTextContent(project.getName());
        metadata.appendChild(name);

        ProjectMetadata meta = project.getMetadata();
        Element createdAt = document.createElement("created-at");
        createdAt.setTextContent(meta.createdAt().toString());
        metadata.appendChild(createdAt);

        Element lastModified = document.createElement("last-modified");
        lastModified.setTextContent(meta.lastModified().toString());
        metadata.appendChild(lastModified);
    }

    private void buildAudioFormat(Document document, Element root, DawProject project) {
        Element format = document.createElement("audio-format");
        format.setAttribute("sample-rate", String.valueOf(project.getFormat().sampleRate()));
        format.setAttribute("channels", String.valueOf(project.getFormat().channels()));
        format.setAttribute("bit-depth", String.valueOf(project.getFormat().bitDepth()));
        format.setAttribute("buffer-size", String.valueOf(project.getFormat().bufferSize()));
        root.appendChild(format);
    }

    private void buildTransport(Document document, Element root, Transport transport) {
        Element elem = document.createElement("transport");
        elem.setAttribute("tempo", String.valueOf(transport.getTempo()));
        elem.setAttribute("time-sig-numerator", String.valueOf(transport.getTimeSignatureNumerator()));
        elem.setAttribute("time-sig-denominator", String.valueOf(transport.getTimeSignatureDenominator()));
        elem.setAttribute("loop-enabled", String.valueOf(transport.isLoopEnabled()));
        elem.setAttribute("loop-start", String.valueOf(transport.getLoopStartInBeats()));
        elem.setAttribute("loop-end", String.valueOf(transport.getLoopEndInBeats()));
        elem.setAttribute("position", String.valueOf(transport.getPositionInBeats()));
        PunchRegion punch = transport.getPunchRegion();
        if (punch != null) {
            elem.setAttribute("punch-start-frames", String.valueOf(punch.startFrames()));
            elem.setAttribute("punch-end-frames", String.valueOf(punch.endFrames()));
            elem.setAttribute("punch-enabled", String.valueOf(punch.enabled()));
        }
        PreRollPostRoll prpr = transport.getPreRollPostRoll();
        if (prpr != null && !prpr.equals(PreRollPostRoll.DISABLED)) {
            elem.setAttribute("pre-roll-bars", String.valueOf(prpr.preBars()));
            elem.setAttribute("post-roll-bars", String.valueOf(prpr.postBars()));
            elem.setAttribute("pre-roll-enabled", String.valueOf(prpr.enabled()));
        }
        buildTempoMap(document, elem, transport.getTempoMap());
        root.appendChild(elem);
    }

    /**
     * The tempo map after beat 0 (story 334, studio ruling E7): the tempo
     * changes, then the meter changes, each list in the map's position order,
     * positions in transport (quarter-note) beats. Beat 0 lives only in the
     * transport's {@code tempo} and {@code time-sig-*} attributes, so the
     * lists never hold an entry at beat 0; a {@code transition} is the ramp
     * into its entry.
     */
    private void buildTempoMap(Document document, Element transportElem, TempoMap tempoMap) {
        for (TempoChangeEvent change : tempoMap.getTempoChanges()) {
            if (change.positionInBeats() > 0) {
                Element changeElem = document.createElement("tempo-change");
                changeElem.setAttribute("position", String.valueOf(change.positionInBeats()));
                changeElem.setAttribute("bpm", String.valueOf(change.bpm()));
                changeElem.setAttribute("transition", change.transitionType().name());
                transportElem.appendChild(changeElem);
            }
        }
        for (TimeSignatureChangeEvent change : tempoMap.getTimeSignatureChanges()) {
            if (change.positionInBeats() > 0) {
                Element changeElem = document.createElement("meter-change");
                changeElem.setAttribute("position", String.valueOf(change.positionInBeats()));
                changeElem.setAttribute("numerator", String.valueOf(change.numerator()));
                changeElem.setAttribute("denominator", String.valueOf(change.denominator()));
                transportElem.appendChild(changeElem);
            }
        }
    }

    private void buildTracks(Document document, Element root, DawProject project, ReferenceRecorder references) {
        Element tracksElem = document.createElement("tracks");
        root.appendChild(tracksElem);

        for (Track track : project.getTracks()) {
            tracksElem.appendChild(buildTrackElement(document, track, references));
        }
    }

    private Element buildTrackElement(Document document, Track track, ReferenceRecorder references) {
        Element elem = document.createElement("track");
        elem.setAttribute("id", track.getId());
        elem.setAttribute("name", track.getName());
        elem.setAttribute("type", track.getType().name());
        elem.setAttribute("volume", String.valueOf(track.getVolume()));
        elem.setAttribute("pan", String.valueOf(track.getPan()));
        elem.setAttribute("muted", String.valueOf(track.isMuted()));
        elem.setAttribute("solo", String.valueOf(track.isSolo()));
        elem.setAttribute("armed", String.valueOf(track.isArmed()));
        elem.setAttribute("phase-inverted", String.valueOf(track.isPhaseInverted()));
        elem.setAttribute("color", track.getColor().getHexColor());
        // Stable input identity (backend + qualified endpoint name) is the source of
        // truth. Additive optional attributes: older readers ignore them, and a file
        // without them is read through the legacy "input-device" index hint, which is
        // written back only while the track has no identity yet (an unmigrated load).
        track.getInputDevice().ifPresentOrElse(device -> {
            elem.setAttribute("input-device-backend", device.backend());
            elem.setAttribute("input-device-name", device.name());
        }, () -> {
            if (track.getLegacyInputDeviceIndexHint() != Track.NO_INPUT_DEVICE) {
                elem.setAttribute("input-device", String.valueOf(track.getLegacyInputDeviceIndexHint()));
            }
        });
        elem.setAttribute("input-routing-channel", String.valueOf(track.getInputRouting().firstChannel()));
        elem.setAttribute("input-routing-count", String.valueOf(track.getInputRouting().channelCount()));
        if (!track.getInputRoutingDisplayName().isEmpty()) {
            elem.setAttribute("input-routing-name", track.getInputRoutingDisplayName());
        }
        elem.setAttribute("collapsed", String.valueOf(track.isCollapsed()));
        elem.setAttribute("automation-mode", track.getAutomationMode().name());
        elem.setAttribute("input-monitoring", track.getInputMonitoring().name());

        TrackFoldState foldState = track.getFoldState();
        elem.setAttribute("automation-folded", String.valueOf(foldState.automationFolded()));
        elem.setAttribute("takes-folded", String.valueOf(foldState.takesFolded()));
        elem.setAttribute("midi-folded", String.valueOf(foldState.midiFolded()));
        elem.setAttribute("header-height-override",
                String.valueOf(foldState.headerHeightOverride()));

        String midiInputDeviceName = track.getMidiInputDeviceName();
        if (midiInputDeviceName != null) {
            elem.setAttribute("midi-input-device", midiInputDeviceName);
        }

        // The main lane as it plays once auditions end (PR #984 review): a
        // lane audition is a monitoring state, so mid-audition every writer
        // (Save, Save As, autosave checkpoint, snapshot, archive) saves the
        // selected comp, never the soloed take; otherwise the track's clips.
        TakeComping comping = track.getTakeComping();
        List<AudioClip> clips = comping.clipsAsSaved(track);
        if (!clips.isEmpty()) {
            Element clipsElem = document.createElement("clips");
            elem.appendChild(clipsElem);
            for (AudioClip clip : clips) {
                Element clipElem = buildClipElement(document, clip, references);
                // Story 334 (studio ruling E14): the comp output is marked, so the
                // open adopts it and the next compile replaces exactly it. Only a
                // main-lane clip carries the mark; lane clips never do.
                if (comping.savesAsCompOutput(track, clip)) {
                    clipElem.setAttribute("comp-output", "true");
                }
                clipsElem.appendChild(clipElem);
            }
        }
        buildTakes(document, elem, comping, references);

        SoundFontAssignment sfAssignment = track.getSoundFontAssignment();
        if (sfAssignment != null) {
            Element sfElem = document.createElement("soundfont-assignment");
            sfElem.setAttribute("path", references.soundFontPath(sfAssignment.soundFontPath()));
            references.record(sfElem.getAttributeNode("path"), ProjectDocument.ReferenceKind.SOUND_FONT,
                    sfAssignment.soundFontPath().toString());
            sfElem.setAttribute("bank", String.valueOf(sfAssignment.bank()));
            sfElem.setAttribute("program", String.valueOf(sfAssignment.program()));
            sfElem.setAttribute("preset-name", sfAssignment.presetName());
            elem.appendChild(sfElem);
        }

        buildAutomationData(document, elem, track.getAutomationData());
        buildMidiClip(document, elem, track.getMidiClip());
        buildMidiEffectChain(document, elem, track);

        return elem;
    }

    /**
     * Writes the track's {@code <takes>} element right after its
     * {@code <clips>} (story 334; Persistence Integrity book §4.6; studio
     * rulings E8, E13), or nothing when the track has no take lane: one
     * {@code <take id name muted>} per lane in lane order — the id is the
     * lane's canonical UUID — holding the lane's clips through
     * {@link #buildClipElement}, so their asset references are written and
     * recorded like every other clip's; then one
     * {@code <comp-region take-id start-beat duration-beats>} per comp
     * region in list order, naming its lane by id. A lane's solo is a
     * monitoring state and is never written. Reads the comping only through
     * its writer seams ({@link TakeComping#takeLanesAsSaved()},
     * {@link TakeComping#clipsOf}, {@link TakeComping#compRegionsAsSaved()}).
     */
    private void buildTakes(Document document, Element trackElem, TakeComping comping,
                            ReferenceRecorder references) {
        List<TakeLane> lanes = comping.takeLanesAsSaved();
        if (lanes.isEmpty()) {
            return;
        }
        Element takesElem = document.createElement("takes");
        for (TakeLane lane : lanes) {
            Element takeElem = document.createElement("take");
            takeElem.setAttribute("id", lane.getId());
            takeElem.setAttribute("name", lane.getName());
            takeElem.setAttribute("muted", String.valueOf(lane.isMuted()));
            for (AudioClip clip : comping.clipsOf(lane)) {
                takeElem.appendChild(buildClipElement(document, clip, references));
            }
            takesElem.appendChild(takeElem);
        }
        for (CompRegion region : comping.compRegionsAsSaved()) {
            if (region.takeIndex() >= lanes.size()) {
                continue; // names no lane: a compile skips it too
            }
            Element regionElem = document.createElement("comp-region");
            regionElem.setAttribute("take-id", lanes.get(region.takeIndex()).getId());
            regionElem.setAttribute("start-beat", String.valueOf(region.startBeat()));
            regionElem.setAttribute("duration-beats", String.valueOf(region.durationBeats()));
            takesElem.appendChild(regionElem);
        }
        trackElem.appendChild(takesElem);
    }

    /**
     * Writes the track's {@code <midi-clip>} element — the clip's lock flag,
     * its notes in clip order and its CC editing lanes with their breakpoints
     * — or nothing when the clip has no notes, no lanes and is not locked.
     * Every track owns a {@link MidiClip}, whatever its type; the element is
     * written for any track that holds MIDI. Columns are stored as the model
     * holds them (one column is a quarter of a transport beat). A lane's
     * {@code cc-number} is written only for {@link MidiCcLaneType#ARBITRARY_CC}:
     * every other lane type derives its CC number from the type. Read back by
     * {@link ProjectDeserializer}.
     */
    private void buildMidiClip(Document document, Element trackElem, MidiClip clip) {
        if (clip.isEmpty() && clip.getCcLanes().isEmpty() && !clip.isLocked()) {
            return;
        }
        Element clipElem = document.createElement("midi-clip");
        clipElem.setAttribute("locked", String.valueOf(clip.isLocked()));

        Element notesElem = document.createElement("notes");
        for (MidiNoteData note : clip.getNotes()) {
            Element noteElem = document.createElement("note");
            noteElem.setAttribute("note-number", String.valueOf(note.noteNumber()));
            noteElem.setAttribute("start-column", String.valueOf(note.startColumn()));
            noteElem.setAttribute("duration-columns", String.valueOf(note.durationColumns()));
            noteElem.setAttribute("velocity", String.valueOf(note.velocity()));
            noteElem.setAttribute("channel", String.valueOf(note.channel()));
            notesElem.appendChild(noteElem);
        }
        clipElem.appendChild(notesElem);

        Element lanesElem = document.createElement("cc-lanes");
        for (MidiCcLane lane : clip.getCcLanes()) {
            Element laneElem = document.createElement("cc-lane");
            laneElem.setAttribute("type", lane.getType().name());
            if (lane.getType() == MidiCcLaneType.ARBITRARY_CC) {
                laneElem.setAttribute("cc-number", String.valueOf(lane.getCcNumber()));
            }
            laneElem.setAttribute("high-resolution", String.valueOf(lane.isHighResolution()));
            laneElem.setAttribute("channel", String.valueOf(lane.getChannel()));
            laneElem.setAttribute("height-ratio", String.valueOf(lane.getHeightRatio()));
            for (MidiCcEvent event : lane.getEvents()) {
                Element eventElem = document.createElement("event");
                eventElem.setAttribute("column", String.valueOf(event.column()));
                eventElem.setAttribute("value", String.valueOf(event.value()));
                laneElem.appendChild(eventElem);
            }
            lanesElem.appendChild(laneElem);
        }
        clipElem.appendChild(lanesElem);

        trackElem.appendChild(clipElem);
    }

    /**
     * Writes the per-track {@code <midi-effect-chain>} element with one
     * {@code <midi-effect>} child per plugin in chain order. Each entry is
     * keyed by its plugin's stable descriptor id ({@code plugin-id}); an
     * arpeggiator's parameter values follow as attributes. A placeholder for
     * an effect the open did not recognise ({@link UnresolvedMidiEffect}) is
     * written back with exactly the attributes it was read with, in the same
     * order and the same chain position.
     *
     * <p>Projects without this element load with an empty chain because
     * {@link Track#getMidiEffectChain()} is initialized empty.</p>
     */
    private void buildMidiEffectChain(Document document, Element trackElem, Track track) {
        List<MidiEffectPlugin> chain = track.getMidiEffectChain();
        if (chain.isEmpty()) {
            return;
        }
        Element chainElem = document.createElement("midi-effect-chain");
        for (MidiEffectPlugin plugin : chain) {
            Element pluginElem = document.createElement("midi-effect");
            switch (plugin) {
                case UnresolvedMidiEffect unresolved ->
                        unresolved.attributes().forEach(pluginElem::setAttribute);
                case ArpeggiatorPlugin arp -> {
                    pluginElem.setAttribute("plugin-id", arp.getDescriptor().id());
                    pluginElem.setAttribute("rate", arp.getRate().name());
                    pluginElem.setAttribute("pattern", arp.getPattern().name());
                    pluginElem.setAttribute("octave-range", String.valueOf(arp.getOctaveRange()));
                    pluginElem.setAttribute("gate", String.valueOf(arp.getGate()));
                    pluginElem.setAttribute("swing", String.valueOf(arp.getSwing()));
                    pluginElem.setAttribute("latch", String.valueOf(arp.isLatch()));
                }
                default -> pluginElem.setAttribute("plugin-id", plugin.getDescriptor().id());
            }
            chainElem.appendChild(pluginElem);
        }
        trackElem.appendChild(chainElem);
    }

    /**
     * Writes one {@code <clip>} element. The {@code source-file} attribute
     * and — for a recorded take — one {@code <source-segment path="…"/>}
     * child per entry of {@link AudioClip#getSourceSegmentPaths()}, in
     * manifest order, pass through the remap and then
     * {@link ProjectPaths#relativize}: a reference under the project
     * directory is written project-relative with forward slashes (Recording
     * Reliability book §3.3, §5.3, §9.5), every other reference verbatim.
     * Children are omitted for a single-file clip.
     */
    private Element buildClipElement(Document document, AudioClip clip, ReferenceRecorder references) {
        Element elem = document.createElement("clip");
        elem.setAttribute("name", clip.getName());
        elem.setAttribute("start-beat", String.valueOf(clip.getStartBeat()));
        elem.setAttribute("duration-beats", String.valueOf(clip.getDurationBeats()));
        elem.setAttribute("source-offset", String.valueOf(clip.getSourceOffsetBeats()));
        elem.setAttribute("gain-db", String.valueOf(clip.getGainDb()));
        elem.setAttribute("reversed", String.valueOf(clip.isReversed()));
        if (clip.isLocked()) {
            elem.setAttribute("locked", "true");
        }
        elem.setAttribute("fade-in-beats", String.valueOf(clip.getFadeInBeats()));
        elem.setAttribute("fade-out-beats", String.valueOf(clip.getFadeOutBeats()));
        elem.setAttribute("fade-in-curve", clip.getFadeInCurveType().name());
        elem.setAttribute("fade-out-curve", clip.getFadeOutCurveType().name());
        elem.setAttribute("time-stretch-ratio", String.valueOf(clip.getTimeStretchRatio()));
        elem.setAttribute("pitch-shift-semitones", String.valueOf(clip.getPitchShiftSemitones()));
        elem.setAttribute("stretch-quality", clip.getStretchQuality().name());
        if (clip.getSourceFilePath() != null) {
            elem.setAttribute("source-file", references.clipReference(clip.getSourceFilePath()));
            references.record(elem.getAttributeNode("source-file"), ProjectDocument.ReferenceKind.CLIP_SOURCE_FILE,
                    clip.getSourceFilePath());
        }
        for (String segmentPath : clip.getSourceSegmentPaths()) {
            Element segmentElem = document.createElement("source-segment");
            segmentElem.setAttribute("path", references.clipReference(segmentPath));
            references.record(segmentElem.getAttributeNode("path"), ProjectDocument.ReferenceKind.CLIP_SOURCE_SEGMENT,
                    segmentPath);
            elem.appendChild(segmentElem);
        }
        clip.gainEnvelope().ifPresent(env -> {
            Element envElem = document.createElement("gain-envelope");
            for (com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope.BreakpointDb bp
                    : env.breakpoints()) {
                Element bpElem = document.createElement("breakpoint");
                bpElem.setAttribute("frame-offset", String.valueOf(bp.frameOffsetInClip()));
                bpElem.setAttribute("db-gain", String.valueOf(bp.dbGain()));
                bpElem.setAttribute("curve", bp.curve().name());
                envElem.appendChild(bpElem);
            }
            elem.appendChild(envElem);
        });
        return elem;
    }

    /**
     * The ids of the tracks this document writes. An id-keyed mixer
     * reference — a cue send, a VCA member, a channel link, a bed routing —
     * is written only when it names one of them (a channel id equals its
     * track's id): {@link DawProject#removeTrack} deliberately keeps a deleted
     * track's references in the live model so undo can restore them, and a
     * file that saved them would make every reopen report a reference to a
     * missing track. The live model is not changed.
     */
    private static Set<UUID> writtenTrackIds(DawProject project) {
        Set<UUID> ids = new HashSet<>();
        for (Track track : project.getTracks()) {
            ids.add(UUID.fromString(track.getId()));
        }
        return ids;
    }

    private void buildMixer(Document document, Element root, DawProject project,
                            Set<UUID> writtenTrackIds) {
        Mixer mixer = project.getMixer();
        Element mixerElem = document.createElement("mixer");
        root.appendChild(mixerElem);

        // The master and the track channels carry no name: the master is
        // always "Master", and a track channel is rebuilt from its track
        // (track@name is the single source — the channel's own name is the
        // one the track had when the channel was created).
        // Each strip is named as the reader names it, for the lines its inserts log.
        mixerElem.appendChild(buildMixerChannelElement(document, "master", mixer.getMasterChannel(), mixer,
                new UnreadProjectItem.InMixer("master")));

        Element channelsElem = document.createElement("channels");
        mixerElem.appendChild(channelsElem);
        List<MixerChannel> channels = mixer.getChannels();
        for (int i = 0; i < channels.size(); i++) {
            MixerChannel channel = channels.get(i);
            channelsElem.appendChild(buildMixerChannelElement(document, "channel", channel, mixer,
                    trackChannelStrip(project, channel, i)));
        }

        // A return bus beyond the mixer's default one is recreated with its name.
        Element returnBusesElem = document.createElement("return-buses");
        mixerElem.appendChild(returnBusesElem);
        List<MixerChannel> returnBuses = mixer.getReturnBuses();
        for (int i = 0; i < returnBuses.size(); i++) {
            MixerChannel returnBus = returnBuses.get(i);
            Element busElem = buildMixerChannelElement(document, "return-bus", returnBus, mixer,
                    new UnreadProjectItem.InMixer("return bus " + (i + 1) + " '"
                            + UnreadProjectItem.logText(returnBus.getName()) + "'"));
            busElem.setAttribute("name", returnBus.getName());
            returnBusesElem.appendChild(busElem);
        }

        Element cueBusesElem = document.createElement("cue-buses");
        mixerElem.appendChild(cueBusesElem);
        for (CueBus bus : project.getCueBusManager().getCueBuses()) {
            Element busElem = document.createElement("cue-bus");
            busElem.setAttribute("id", bus.id().toString());
            busElem.setAttribute("label", bus.label());
            busElem.setAttribute("hardware-output-index", String.valueOf(bus.hardwareOutputIndex()));
            busElem.setAttribute("master-gain", String.valueOf(bus.masterGain()));
            for (CueSend send : bus.sends()) {
                if (!writtenTrackIds.contains(send.trackId())) {
                    continue;
                }
                Element sendElem = document.createElement("cue-send");
                sendElem.setAttribute("track-id", send.trackId().toString());
                sendElem.setAttribute("gain", String.valueOf(send.gain()));
                sendElem.setAttribute("pan", String.valueOf(send.pan()));
                sendElem.setAttribute("pre-fader", String.valueOf(send.preFader()));
                busElem.appendChild(sendElem);
            }
            cueBusesElem.appendChild(busElem);
        }

        // VCA groups, mirroring the cue-bus pattern; read back by
        // ProjectDeserializer. Legacy projects without this element simply
        // load with no VCAs (the manager starts empty).
        Element vcaGroupsElem = document.createElement("vca-groups");
        mixerElem.appendChild(vcaGroupsElem);
        for (VcaGroup group : project.getVcaGroupManager().getVcaGroups()) {
            Element groupElem = document.createElement("vca-group");
            groupElem.setAttribute("id", group.id().toString());
            groupElem.setAttribute("label", group.label());
            groupElem.setAttribute("master-gain-db", String.valueOf(group.masterGainDb()));
            if (group.color() != null) {
                groupElem.setAttribute("color", group.color().getHexColor());
            }
            for (UUID memberId : group.memberChannelIds()) {
                if (!writtenTrackIds.contains(memberId)) {
                    continue;
                }
                Element memberElem = document.createElement("vca-member");
                memberElem.setAttribute("channel-id", memberId.toString());
                groupElem.appendChild(memberElem);
            }
            vcaGroupsElem.appendChild(groupElem);
        }

        // Channel links — persisted in project XML, mirroring the vca-groups pattern.
        // Legacy projects without this element simply load with no links because
        // the manager starts empty.
        Element channelLinksElem = document.createElement("channel-links");
        mixerElem.appendChild(channelLinksElem);
        for (ChannelLink link : project.getChannelLinkManager().getLinks()) {
            if (!writtenTrackIds.contains(link.leftChannelId())
                    || !writtenTrackIds.contains(link.rightChannelId())) {
                continue;
            }
            Element linkElem = document.createElement("channel-link");
            linkElem.setAttribute("left-channel-id", link.leftChannelId().toString());
            linkElem.setAttribute("right-channel-id", link.rightChannelId().toString());
            linkElem.setAttribute("mode", link.mode().name());
            linkElem.setAttribute("link-faders", String.valueOf(link.linkFaders()));
            linkElem.setAttribute("link-pans", String.valueOf(link.linkPans()));
            linkElem.setAttribute("link-mute-solo", String.valueOf(link.linkMuteSolo()));
            linkElem.setAttribute("link-sends", String.valueOf(link.linkSends()));
            channelLinksElem.appendChild(linkElem);
        }
    }

    /**
     * The track channel's strip as the log names it — and as the reader
     * names it: the owning track, numbered from 1 in the project's track
     * order, or {@code Mixer channel <channelIndex + 1>} for a channel no
     * track owns.
     */
    private static UnreadProjectItem.Location trackChannelStrip(DawProject project, MixerChannel channel,
                                                                int channelIndex) {
        return project.getTrackForChannel(channel)
                .<UnreadProjectItem.Location>map(owner -> new UnreadProjectItem.OnTrack(
                        project.getTracks().indexOf(owner), owner.getName()))
                .orElseGet(() -> new UnreadProjectItem.InMixer("channel " + (channelIndex + 1)));
    }

    /**
     * Writes a master, track channel or return bus with its inserts, sends
     * and budget; {@code strip} names the channel in the lines its inserts
     * log.
     */
    private Element buildMixerChannelElement(Document document, String tagName,
                                             MixerChannel channel, Mixer mixer, UnreadProjectItem.Location strip) {
        Element elem = document.createElement(tagName);
        elem.setAttribute("volume", String.valueOf(channel.getVolume()));
        elem.setAttribute("pan", String.valueOf(channel.getPan()));
        elem.setAttribute("muted", String.valueOf(channel.isMuted()));
        elem.setAttribute("solo", String.valueOf(channel.isSolo()));
        elem.setAttribute("solo-safe", String.valueOf(channel.isSoloSafe()));
        elem.setAttribute("phase-inverted", String.valueOf(channel.isPhaseInverted()));
        if (!channel.getOutputRouting().isMaster()) {
            elem.setAttribute("output-routing-channel",
                    String.valueOf(channel.getOutputRouting().firstChannel()));
            elem.setAttribute("output-routing-count",
                    String.valueOf(channel.getOutputRouting().channelCount()));
            if (!channel.getOutputRoutingDisplayName().isEmpty()) {
                elem.setAttribute("output-routing-name",
                        channel.getOutputRoutingDisplayName());
            }
        }

        // Serialize insert effect slots
        List<InsertSlot> insertSlots = channel.getInsertSlots();
        if (!insertSlots.isEmpty()) {
            Element insertsElem = document.createElement("inserts");
            elem.appendChild(insertsElem);
            for (int i = 0; i < insertSlots.size(); i++) {
                InsertSlot slot = insertSlots.get(i);
                Element slotElem = document.createElement("insert");
                Optional<OfflineInsert> offline = slot.offline();
                if (offline.isPresent()) {
                    writeOfflineInsert(document, slotElem, slot, offline.get(), mixer);
                    insertsElem.appendChild(slotElem);
                    continue;
                }
                slotElem.setAttribute("name", slot.getName());
                slotElem.setAttribute("bypassed", String.valueOf(slot.isBypassed()));
                // Story 129 (UI): always persist the per-insert "expensive"
                // flag (true or false) so user overrides survive a round-
                // trip. Previously we only wrote the attribute when true,
                // which silently re-enabled the flag on types that default
                // to expensive (e.g. REVERB) after the user cleared it.
                slotElem.setAttribute("expensive", String.valueOf(slot.isExpensive()));
                AnalyzerInsertPersistence.write(slotElem, slot);
                DawPlugin plugin = slot.getPlugin();
                Optional<PluginSourceKind> kind = plugin == null || plugin instanceof LiveAnalyzerPlugin
                        ? Optional.empty() : PluginSourceKind.of(plugin);
                InsertEffectType effectType = slot.getEffectType();
                if (kind.isPresent()) {
                    // Story 334: every plugin-backed insert — first-party,
                    // external JAR or CLAP — saves its plugin's identity, never
                    // a built-in effect type, and its parameters or state.
                    writePluginDescriptor(document, slotElem, slot, kind.get(), strip, i);
                } else if (effectType != null) {
                    slotElem.setAttribute("effect-type", effectType.name());
                    if (ReflectivePresetSerializer.isSupported(slot.getProcessor())) {
                        writeNamedParameters(document, slotElem, slot);
                    } else {
                        // Fallback for processors that do not (yet) declare
                        // @ProcessorParam annotations: preserve the legacy
                        // id-keyed serialization.
                        Map<Integer, Double> paramValues =
                                slot.snapshotParameterValues();
                        for (Map.Entry<Integer, Double> entry : paramValues.entrySet()) {
                            Element paramElem = document.createElement("parameter");
                            paramElem.setAttribute("id", String.valueOf(entry.getKey()));
                            paramElem.setAttribute("value", String.valueOf(entry.getValue()));
                            slotElem.appendChild(paramElem);
                        }
                    }
                }
                // Serialize sidechain source reference
                sidechainKey(slot.getSidechainSource(), mixer)
                        .ifPresent(key -> slotElem.setAttribute("sidechain-source", key));
                insertsElem.appendChild(slotElem);
            }
        }

        // Serialize sends
        List<Send> sends = channel.getSends();
        if (!sends.isEmpty()) {
            Element sendsElem = document.createElement("sends");
            elem.appendChild(sendsElem);
            List<MixerChannel> returnBuses = mixer.getReturnBuses();
            for (Send send : sends) {
                Element sendElem = document.createElement("send");
                sendElem.setAttribute("level", String.valueOf(send.getLevel()));
                // The tap is the send's only stored fact; the legacy "mode"
                // is a lossy view of it and is no longer written (schema v2).
                sendElem.setAttribute("tap", send.getTap().name());
                int targetIndex = returnBuses.indexOf(send.getTarget());
                sendElem.setAttribute("target-index", String.valueOf(targetIndex));
                sendsElem.appendChild(sendElem);
            }
        }

        // Serialize per-track CPU budget
        TrackCpuBudget cpuBudget = channel.getCpuBudget();
        if (cpuBudget != null) {
            elem.appendChild(buildCpuBudgetElement(document, cpuBudget));
        }

        return elem;
    }

    /**
     * A processor's {@code @ProcessorParam} values, name-keyed through the
     * reflective snapshot — robust to parameter-id renumbering, and complete
     * when a processor gains a parameter — with the editor values its audio
     * thread has not applied yet.
     */
    private static void writeNamedParameters(Document document, Element slotElem, InsertSlot slot) {
        Map<String, Double> named = ReflectivePresetSerializer.snapshot(slot.getProcessor(),
                slot.getParameterStore().snapshotPendingUiValues());
        for (Map.Entry<String, Double> entry : named.entrySet()) {
            Element paramElem = document.createElement("parameter");
            paramElem.setAttribute("name", entry.getKey());
            paramElem.setAttribute("value", String.valueOf(entry.getValue()));
            slotElem.appendChild(paramElem);
        }
    }

    /**
     * A plugin-backed insert's descriptor (story 334; Persistence Integrity
     * book §4.5): the plugin's source kind, stable id and version — never a
     * file path — then a CLAP plugin's state, or the parameters: name-keyed
     * when the plugin's processor declares {@code @ProcessorParam}
     * accessors, else every value of the slot's parameter store by id.
     */
    private static void writePluginDescriptor(Document document, Element slotElem, InsertSlot slot,
                                              PluginSourceKind kind, UnreadProjectItem.Location strip,
                                              int insertIndex) {
        DawPlugin plugin = slot.getPlugin();
        slotElem.setAttribute("plugin-source", kind.token());
        slotElem.setAttribute("plugin-id", plugin.getDescriptor().id());
        slotElem.setAttribute("plugin-version", plugin.getDescriptor().version());
        if (kind == PluginSourceKind.CLAP && plugin instanceof ExternalPluginHost host) {
            writePluginState(document, slotElem, slot, host, strip, insertIndex);
        } else if (ReflectivePresetSerializer.isSupported(slot.getProcessor())) {
            writeNamedParameters(document, slotElem, slot);
        } else {
            PluginParameterStore store = slot.getParameterStore();
            for (int j = 0; j < store.parameterCount(); j++) {
                Element paramElem = document.createElement("parameter");
                paramElem.setAttribute("id", String.valueOf(store.parameterIdAt(j)));
                paramElem.setAttribute("value", String.valueOf(store.value(j)));
                slotElem.appendChild(paramElem);
            }
        }
    }

    /**
     * A CLAP plugin's state, asked of the plugin here, during the capture,
     * on the thread that owns the model (studio ruling E10.4), and written
     * inline as Base64 when it is not empty (E10.3). A plugin that fails to
     * return its state never empties the slot's saved one (E10.2): the state
     * it last loaded or saved is written instead and the failure is logged;
     * with no such state nothing is written, and the line says the insert
     * reopens at its defaults (studio ruling G8).
     */
    private static void writePluginState(Document document, Element slotElem, InsertSlot slot,
                                         ExternalPluginHost host, UnreadProjectItem.Location strip, int insertIndex) {
        byte[] state;
        try {
            state = host.saveState();
            if (state.length > 0) {
                slot.rememberPluginState(state);
            }
        } catch (RuntimeException failed) {
            state = slot.lastPluginState();
            String notReturned = strip.describe() + ": insert " + (insertIndex + 1) + " '"
                    + UnreadProjectItem.logText(slot.getName()) + "' CLAP plugin '"
                    + UnreadProjectItem.logText(host.getDescriptor().id()) + "' did not return its state";
            LOG.log(Level.WARNING, state.length > 0
                    ? notReturned + "; the state it last saved is kept"
                    : notReturned + ", and it has no earlier saved state; it will reopen at its defaults");
        }
        if (state.length > 0) {
            Element stateElem = document.createElement("plugin-state");
            stateElem.setTextContent(Base64.getEncoder().encodeToString(state));
            slotElem.appendChild(stateElem);
        }
    }

    /**
     * Writes an offline insert back as its file saved it (Persistence
     * Integrity book §4.5; story 334): every attribute in the order it was
     * read, then its {@code <parameter>} and {@code <plugin-state>} children.
     * Two values come from the live slot: the bypass decision when a mixer
     * snapshot recall changed it (an absent saved flag still {@code false}
     * stays absent), and a sidechain key that resolved at open, written from
     * the live source so it follows strip moves — and omitted once that strip
     * is gone. A key that did not resolve is written back as saved.
     */
    private static void writeOfflineInsert(Document document, Element slotElem, InsertSlot slot,
                                           OfflineInsert offline, Mixer mixer) {
        SequencedMap<String, String> written = new LinkedHashMap<>(offline.saved().attributes());
        if (slot.isBypassed() != "true".equalsIgnoreCase(written.get("bypassed"))) {
            written.put("bypassed", String.valueOf(slot.isBypassed()));
        }
        if (offline.sidechainResolvedAtOpen()) {
            Optional<String> live = sidechainKey(slot.getSidechainSource(), mixer);
            if (live.isPresent()) {
                written.put("sidechain-source", live.get());
            } else {
                written.remove("sidechain-source");
            }
        }
        written.forEach(slotElem::setAttribute);
        for (SavedInsertChild child : offline.saved().children()) {
            Element childElem = switch (child.tag()) {
                case PARAMETER -> document.createElement("parameter");
                case PLUGIN_STATE -> document.createElement("plugin-state");
            };
            child.attributes().forEach(childElem::setAttribute);
            if (!child.text().isEmpty()) {
                childElem.setTextContent(child.text());
            }
            slotElem.appendChild(childElem);
        }
    }

    /**
     * The {@code sidechain-source} key of {@code source}: {@code channel:<i>}
     * or {@code return:<i>} by its position in the mixer; empty for no
     * source, or for a strip the mixer no longer holds.
     */
    private static Optional<String> sidechainKey(MixerChannel source, Mixer mixer) {
        if (source == null) {
            return Optional.empty();
        }
        int channelIndex = mixer.getChannels().indexOf(source);
        if (channelIndex >= 0) {
            return Optional.of("channel:" + channelIndex);
        }
        int returnIndex = mixer.getReturnBuses().indexOf(source);
        return returnIndex >= 0 ? Optional.of("return:" + returnIndex) : Optional.empty();
    }

    private Element buildCpuBudgetElement(Document document, TrackCpuBudget cpuBudget) {
        Element budgetElem = document.createElement("cpu-budget");
        budgetElem.setAttribute("max-fraction", String.valueOf(cpuBudget.maxFractionOfBlock()));
        DegradationPolicy policy = cpuBudget.onOverBudget();
        switch (policy) {
            case DegradationPolicy.BypassExpensive _ ->
                budgetElem.setAttribute("policy", "bypass-expensive");
            case DegradationPolicy.ReduceOversampling r -> {
                budgetElem.setAttribute("policy", "reduce-oversampling");
                budgetElem.setAttribute("fallback-factor", String.valueOf(r.fallbackFactor()));
            }
            case DegradationPolicy.SubstituteSimpleKernel s -> {
                budgetElem.setAttribute("policy", "substitute-simple-kernel");
                budgetElem.setAttribute("kernel-id", s.kernelId());
            }
            case DegradationPolicy.DoNothing _ ->
                budgetElem.setAttribute("policy", "do-nothing");
        }
        return budgetElem;
    }

    private void buildAutomationData(Document document, Element trackElem, AutomationData automationData) {
        Map<AutomationParameter, AutomationLane> lanes = automationData.getLanes();
        Map<ObjectParameterTarget, AutomationLane> objectLanes = automationData.getObjectLanes();
        if (lanes.isEmpty() && objectLanes.isEmpty()) {
            return;
        }

        Element automationElem = document.createElement("automation");
        trackElem.appendChild(automationElem);

        for (Map.Entry<AutomationParameter, AutomationLane> entry : lanes.entrySet()) {
            AutomationLane lane = entry.getValue();
            Element laneElem = document.createElement("lane");
            laneElem.setAttribute("parameter", entry.getKey().name());
            laneElem.setAttribute("visible", String.valueOf(lane.isVisible()));
            automationElem.appendChild(laneElem);

            for (AutomationPoint point : lane.getPoints()) {
                Element pointElem = document.createElement("point");
                pointElem.setAttribute("time", String.valueOf(point.getTimeInBeats()));
                pointElem.setAttribute("value", String.valueOf(point.getValue()));
                pointElem.setAttribute("interpolation", point.getInterpolationMode().name());
                laneElem.appendChild(pointElem);
            }
        }

        // Object-parameter lanes (Story 172). Persisted alongside mixer lanes
        // so that recorded spatial trajectories survive project save/load.
        for (Map.Entry<ObjectParameterTarget, AutomationLane> entry : objectLanes.entrySet()) {
            ObjectParameterTarget target = entry.getKey();
            AutomationLane lane = entry.getValue();
            Element laneElem = document.createElement("object-lane");
            laneElem.setAttribute("object-id", target.objectInstanceId());
            laneElem.setAttribute("parameter", target.parameter().name());
            laneElem.setAttribute("visible", String.valueOf(lane.isVisible()));
            automationElem.appendChild(laneElem);

            for (AutomationPoint point : lane.getPoints()) {
                Element pointElem = document.createElement("point");
                pointElem.setAttribute("time", String.valueOf(point.getTimeInBeats()));
                pointElem.setAttribute("value", String.valueOf(point.getValue()));
                pointElem.setAttribute("interpolation", point.getInterpolationMode().name());
                laneElem.appendChild(pointElem);
            }
        }
    }

    private void buildMarkers(Document document, Element root, MarkerManager markerManager) {
        List<Marker> markers = markerManager.getMarkers();
        List<MarkerRange> ranges = markerManager.getMarkerRanges();
        if (markers.isEmpty() && ranges.isEmpty()) {
            return;
        }

        Element markersElem = document.createElement("markers");
        root.appendChild(markersElem);

        for (Marker marker : markers) {
            Element markerElem = document.createElement("marker");
            markerElem.setAttribute("name", marker.getName());
            markerElem.setAttribute("position", String.valueOf(marker.getPositionInBeats()));
            markerElem.setAttribute("type", marker.getType().name());
            markerElem.setAttribute("color", marker.getColor());
            markersElem.appendChild(markerElem);
        }

        for (MarkerRange range : ranges) {
            Element rangeElem = document.createElement("marker-range");
            rangeElem.setAttribute("name", range.getName());
            rangeElem.setAttribute("start", String.valueOf(range.getStartPositionInBeats()));
            rangeElem.setAttribute("end", String.valueOf(range.getEndPositionInBeats()));
            rangeElem.setAttribute("type", range.getType().name());
            rangeElem.setAttribute("color", range.getColor());
            markersElem.appendChild(rangeElem);
        }
    }

    private void buildTrackGroups(Document document, Element root, DawProject project) {
        List<TrackGroup> groups = project.getTrackGroups();
        if (groups.isEmpty()) {
            return;
        }

        Element groupsElem = document.createElement("track-groups");
        root.appendChild(groupsElem);

        List<Track> allTracks = project.getTracks();
        for (TrackGroup group : groups) {
            Element groupElem = document.createElement("group");
            groupElem.setAttribute("name", group.getName());
            groupsElem.appendChild(groupElem);

            for (Track track : group.getTracks()) {
                int trackIndex = allTracks.indexOf(track);
                if (trackIndex >= 0) {
                    Element memberElem = document.createElement("member");
                    memberElem.setAttribute("track-index", String.valueOf(trackIndex));
                    groupElem.appendChild(memberElem);
                }
            }
        }
    }

    private void buildMetronome(Document document, Element root, Metronome metronome) {
        Element metronomeElem = document.createElement("metronome");
        metronomeElem.setAttribute("enabled", String.valueOf(metronome.isEnabled()));
        metronomeElem.setAttribute("volume", String.valueOf(metronome.getVolume()));
        metronomeElem.setAttribute("click-sound", metronome.getClickSound().name());
        metronomeElem.setAttribute("subdivision", metronome.getSubdivision().name());

        ClickOutput clickOutput = metronome.getClickOutput();
        if (clickOutput != null && !clickOutput.equals(ClickOutput.MAIN_MIX_ONLY)) {
            Element co = document.createElement("click-output");
            co.setAttribute("hardware-channel-index",
                    String.valueOf(clickOutput.hardwareChannelIndex()));
            co.setAttribute("gain", String.valueOf(clickOutput.gain()));
            co.setAttribute("main-mix-enabled",
                    String.valueOf(clickOutput.mainMixEnabled()));
            co.setAttribute("side-output-enabled",
                    String.valueOf(clickOutput.sideOutputEnabled()));
            metronomeElem.appendChild(co);
        }
        root.appendChild(metronomeElem);
    }

    private void buildReferenceTrackManager(Document document, Element root,
                                             ReferenceTrackManager manager) {
        List<ReferenceTrack> refTracks = manager.getReferenceTracks();
        if (refTracks.isEmpty()) {
            return;
        }

        Element refElem = document.createElement("reference-tracks");
        refElem.setAttribute("active-index", String.valueOf(manager.getActiveIndex()));
        refElem.setAttribute("reference-active", String.valueOf(manager.isReferenceActive()));
        root.appendChild(refElem);

        for (ReferenceTrack ref : refTracks) {
            Element trackElem = document.createElement("reference-track");
            trackElem.setAttribute("name", ref.getName());
            trackElem.setAttribute("source-file", ref.getSourceFilePath());
            trackElem.setAttribute("gain-offset-db", String.valueOf(ref.getGainOffsetDb()));
            trackElem.setAttribute("loop-enabled", String.valueOf(ref.isLoopEnabled()));
            trackElem.setAttribute("loop-start", String.valueOf(ref.getLoopStartInBeats()));
            trackElem.setAttribute("loop-end", String.valueOf(ref.getLoopEndInBeats()));
            trackElem.setAttribute("integrated-lufs", String.valueOf(ref.getIntegratedLufs()));
            // Story 042 — Atmos A/B comparison: persist optional immersive
            // bed format and per-channel trim values discovered by the
            // AtmosAbComparator's auto-trim feature. Both attributes are
            // omitted for stereo references so older files stay clean.
            if (ref.getImmersiveFormat() != null) {
                trackElem.setAttribute("immersive-format",
                        ref.getImmersiveFormat().name());
            }
            double[] trims = ref.getPerChannelTrimDb();
            if (trims != null && trims.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < trims.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(trims[i]);
                }
                trackElem.setAttribute("per-channel-trim-db", sb.toString());
            }
            refElem.appendChild(trackElem);
        }
    }

    private void buildRoomConfiguration(Document document, Element root,
                                         RoomConfiguration config) {
        if (config == null) {
            return;
        }

        Element configElem = document.createElement("room-configuration");
        RoomDimensions dims = config.getDimensions();
        configElem.setAttribute("width", String.valueOf(dims.width()));
        configElem.setAttribute("length", String.valueOf(dims.length()));
        // Legacy "height" attribute (maxHeight) kept for readers that
        // predate CeilingShape support. New readers use the <ceiling> child.
        configElem.setAttribute("height", String.valueOf(dims.height()));
        // Legacy "wall-material" attribute kept for readers that predate
        // SurfaceMaterialMap support; it carries the predominant
        // (front-wall) material so older readers still produce a sane
        // single-material configuration on load.
        configElem.setAttribute("wall-material", config.getWallMaterial().name());
        SurfaceMaterialMap materialMap = config.getMaterialMap();
        Element materialsElem = document.createElement("surface-materials");
        materialsElem.setAttribute("floor", materialMap.floor().name());
        materialsElem.setAttribute("front-wall", materialMap.frontWall().name());
        materialsElem.setAttribute("back-wall", materialMap.backWall().name());
        materialsElem.setAttribute("left-wall", materialMap.leftWall().name());
        materialsElem.setAttribute("right-wall", materialMap.rightWall().name());
        materialsElem.setAttribute("ceiling", materialMap.ceiling().name());
        configElem.appendChild(materialsElem);
        configElem.appendChild(buildCeilingElement(document, dims.ceiling()));
        root.appendChild(configElem);

        for (SoundSource source : config.getSoundSources()) {
            Element sourceElem = document.createElement("sound-source");
            sourceElem.setAttribute("name", source.name());
            Position3D pos = source.position();
            sourceElem.setAttribute("x", String.valueOf(pos.x()));
            sourceElem.setAttribute("y", String.valueOf(pos.y()));
            sourceElem.setAttribute("z", String.valueOf(pos.z()));
            sourceElem.setAttribute("power-db", String.valueOf(source.powerDb()));
            // Directivity pattern — omitted for the OMNIDIRECTIONAL default
            // so older files remain readable and tests comparing raw XML
            // are not disturbed when the user never changed it.
            SourceDirectivity directivity =
                    config.getSourceDirectivity(source.name());
            if (directivity != SourceDirectivity.OMNIDIRECTIONAL) {
                sourceElem.setAttribute("directivity", directivity.name());
            }
            configElem.appendChild(sourceElem);
        }

        for (MicrophonePlacement mic : config.getMicrophones()) {
            Element micElem = document.createElement("microphone");
            micElem.setAttribute("name", mic.name());
            Position3D pos = mic.position();
            micElem.setAttribute("x", String.valueOf(pos.x()));
            micElem.setAttribute("y", String.valueOf(pos.y()));
            micElem.setAttribute("z", String.valueOf(pos.z()));
            micElem.setAttribute("azimuth", String.valueOf(mic.azimuth()));
            micElem.setAttribute("elevation", String.valueOf(mic.elevation()));
            configElem.appendChild(micElem);
        }

        for (AudienceMember member : config.getAudienceMembers()) {
            Element memberElem = document.createElement("audience-member");
            memberElem.setAttribute("name", member.name());
            Position3D pos = member.position();
            memberElem.setAttribute("x", String.valueOf(pos.x()));
            memberElem.setAttribute("y", String.valueOf(pos.y()));
            memberElem.setAttribute("z", String.valueOf(pos.z()));
            configElem.appendChild(memberElem);
        }

        for (AcousticTreatment treatment : config.getAppliedTreatments()) {
            Element t = document.createElement("applied-treatment");
            t.setAttribute("kind", treatment.kind().name());
            t.setAttribute("size-w", String.valueOf(treatment.sizeMeters().getWidth()));
            t.setAttribute("size-h", String.valueOf(treatment.sizeMeters().getHeight()));
            t.setAttribute("improvement-lufs",
                    String.valueOf(treatment.predictedImprovementLufs()));
            switch (treatment.location()) {
                case WallAttachment.OnSurface on -> {
                    t.setAttribute("location", "on-surface");
                    t.setAttribute("surface", on.surface().name());
                    t.setAttribute("u", String.valueOf(on.u()));
                    t.setAttribute("v", String.valueOf(on.v()));
                }
                case WallAttachment.InCorner in -> {
                    t.setAttribute("location", "in-corner");
                    t.setAttribute("surface-a", in.surfaceA().name());
                    t.setAttribute("surface-b", in.surfaceB().name());
                    t.setAttribute("z", String.valueOf(in.z()));
                }
            }
            configElem.appendChild(t);
        }
    }

    private Element buildCeilingElement(Document document, CeilingShape shape) {
        Element ceiling = document.createElement("ceiling");
        ceiling.setAttribute("kind", shape.kind().name());
        switch (shape) {
            case CeilingShape.Flat flat ->
                    ceiling.setAttribute("height", String.valueOf(flat.height()));
            case CeilingShape.Domed dome -> {
                ceiling.setAttribute("base-height", String.valueOf(dome.baseHeight()));
                ceiling.setAttribute("apex-height", String.valueOf(dome.apexHeight()));
            }
            case CeilingShape.BarrelVault vault -> {
                ceiling.setAttribute("base-height", String.valueOf(vault.baseHeight()));
                ceiling.setAttribute("apex-height", String.valueOf(vault.apexHeight()));
                ceiling.setAttribute("axis", vault.axis().name());
            }
            case CeilingShape.Cathedral c -> {
                ceiling.setAttribute("eave-height", String.valueOf(c.eaveHeight()));
                ceiling.setAttribute("ridge-height", String.valueOf(c.ridgeHeight()));
                ceiling.setAttribute("axis", c.ridgeAxis().name());
            }
            case CeilingShape.Angled a -> {
                ceiling.setAttribute("low-height", String.valueOf(a.lowHeight()));
                ceiling.setAttribute("high-height", String.valueOf(a.highHeight()));
                ceiling.setAttribute("axis", a.slopeAxis().name());
            }
        }
        return ceiling;
    }

    private void buildMixerSnapshots(Document document, Element root,
                                     MixerSnapshotManager manager, Mixer mixer) {
        List<MixerSnapshot> snapshots = manager.getSnapshots();
        MixerSnapshot slotA = manager.getSlotA();
        MixerSnapshot slotB = manager.getSlotB();
        if (snapshots.isEmpty() && slotA == null && slotB == null) {
            return;
        }

        Element root0 = document.createElement("mixer-snapshots");
        root0.setAttribute("active-slot", manager.getActiveSlot().name());
        root.appendChild(root0);

        for (MixerSnapshot snapshot : snapshots) {
            root0.appendChild(buildSnapshotElement(document, "snapshot", snapshot, mixer));
        }
        if (slotA != null) {
            Element slotElem = buildSnapshotElement(document, "slot-a", slotA, mixer);
            root0.appendChild(slotElem);
        }
        if (slotB != null) {
            Element slotElem = buildSnapshotElement(document, "slot-b", slotB, mixer);
            root0.appendChild(slotElem);
        }
    }

    private Element buildSnapshotElement(Document document, String tagName, MixerSnapshot snapshot,
                                         Mixer mixer) {
        Element elem = document.createElement(tagName);
        elem.setAttribute("name", snapshot.name());
        elem.setAttribute("timestamp", snapshot.timestamp().toString());

        elem.appendChild(buildChannelSnapshotElement(document, "master", snapshot.master(), mixer));

        Element channelsElem = document.createElement("channels");
        elem.appendChild(channelsElem);
        for (ChannelSnapshot cs : snapshot.channels()) {
            channelsElem.appendChild(buildChannelSnapshotElement(document, "channel", cs, mixer));
        }

        Element returnsElem = document.createElement("return-buses");
        elem.appendChild(returnsElem);
        for (ChannelSnapshot cs : snapshot.returnBuses()) {
            returnsElem.appendChild(buildChannelSnapshotElement(document, "return-bus", cs, mixer));
        }
        return elem;
    }

    private Element buildChannelSnapshotElement(Document document, String tagName, ChannelSnapshot cs,
                                                Mixer mixer) {
        Element elem = document.createElement(tagName);
        elem.setAttribute("volume", String.valueOf(cs.volume()));
        elem.setAttribute("pan", String.valueOf(cs.pan()));
        elem.setAttribute("muted", String.valueOf(cs.muted()));
        elem.setAttribute("solo", String.valueOf(cs.solo()));
        elem.setAttribute("phase-inverted", String.valueOf(cs.phaseInverted()));
        if (!cs.outputRouting().isMaster()) {
            elem.setAttribute("output-routing-channel",
                    String.valueOf(cs.outputRouting().firstChannel()));
            elem.setAttribute("output-routing-count",
                    String.valueOf(cs.outputRouting().channelCount()));
        }

        if (!cs.inserts().isEmpty()) {
            Element insertsElem = document.createElement("inserts");
            elem.appendChild(insertsElem);
            for (InsertSnapshot is : cs.inserts()) {
                Element insertElem = document.createElement("insert");
                insertElem.setAttribute("bypassed", String.valueOf(is.bypassed()));
                if (is.effectType() != null) {
                    insertElem.setAttribute("effect-type", is.effectType().name());
                }
                for (Map.Entry<Integer, Double> entry : is.parameters().entrySet()) {
                    Element paramElem = document.createElement("parameter");
                    paramElem.setAttribute("id", String.valueOf(entry.getKey()));
                    paramElem.setAttribute("value", String.valueOf(entry.getValue()));
                    insertElem.appendChild(paramElem);
                }
                insertsElem.appendChild(insertElem);
            }
        }

        if (!cs.sends().isEmpty()) {
            Element sendsElem = document.createElement("sends");
            elem.appendChild(sendsElem);
            List<MixerChannel> returnBuses = mixer.getReturnBuses();
            for (SendSnapshot ss : cs.sends()) {
                Element sendElem = document.createElement("send");
                // Story 322 — per-send snapshot state keyed by target bus.
                // "target" is the bus id (the in-memory recall key);
                // "target-index" is what survives a reload, because return
                // bus ids are regenerated when a project is opened.
                sendElem.setAttribute("target", ss.targetId().toString());
                int targetIndex = indexOfReturnBus(returnBuses, ss.targetId());
                if (targetIndex >= 0) {
                    sendElem.setAttribute("target-index", String.valueOf(targetIndex));
                }
                sendElem.setAttribute("level", String.valueOf(ss.level()));
                sendElem.setAttribute("tap", ss.tap().name());
                sendsElem.appendChild(sendElem);
            }
        }

        TrackCpuBudget cpuBudget = cs.cpuBudget();
        if (cpuBudget != null) {
            elem.appendChild(buildCpuBudgetElement(document, cpuBudget));
        }

        return elem;
    }

    private static int indexOfReturnBus(List<MixerChannel> returnBuses, java.util.UUID busId) {
        for (int i = 0; i < returnBuses.size(); i++) {
            if (returnBuses.get(i).getId().equals(busId)) {
                return i;
            }
        }
        return -1;
    }

    private void buildBedBus(Document document, Element root, BedBusManager manager,
                             Set<UUID> writtenTrackIds) {
        BedBus bus = manager.getBedBus();
        Element bedBusElem = document.createElement("bed-bus");
        bedBusElem.setAttribute("id", bus.id().toString());
        bedBusElem.setAttribute("format", bus.format().name());
        double[] gains = bus.channelGainsDb();
        StringBuilder gainCsv = new StringBuilder();
        for (int i = 0; i < gains.length; i++) {
            if (i > 0) gainCsv.append(',');
            gainCsv.append(gains[i]);
        }
        bedBusElem.setAttribute("channel-gains-db", gainCsv.toString());

        Element routingsElem = document.createElement("bed-routings");
        for (BedChannelRouting routing : manager.getRoutings().values()) {
            if (!writtenTrackIds.contains(routing.trackId())) {
                continue;
            }
            Element routingElem = document.createElement("bed-routing");
            routingElem.setAttribute("track-id", routing.trackId().toString());
            routingElem.setAttribute("format", routing.format().name());
            double[] rGains = routing.channelGainsDb();
            StringBuilder rcsv = new StringBuilder();
            for (int i = 0; i < rGains.length; i++) {
                if (i > 0) rcsv.append(',');
                // Encode -inf as the literal token "-inf" — Double.toString
                // produces "-Infinity" which is verbose and not symmetric
                // with our parsing path; keep the encoding compact and
                // self-documenting.
                double db = rGains[i];
                if (Double.isInfinite(db) && db < 0) {
                    rcsv.append("-inf");
                } else {
                    rcsv.append(db);
                }
            }
            routingElem.setAttribute("channel-gains-db", rcsv.toString());
            routingsElem.appendChild(routingElem);
        }
        bedBusElem.appendChild(routingsElem);
        root.appendChild(bedBusElem);
    }

    @SuppressWarnings("unused")
    private static ImmersiveFormat parseFormat(String name) {
        try {
            return ImmersiveFormat.valueOf(name);
        } catch (IllegalArgumentException e) {
            return ImmersiveFormat.FORMAT_7_1_4;
        }
    }
}
