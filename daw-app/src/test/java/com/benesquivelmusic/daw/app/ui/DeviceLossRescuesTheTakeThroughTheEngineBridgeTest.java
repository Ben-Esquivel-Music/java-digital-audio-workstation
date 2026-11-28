package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.recording.RecordState;
import com.benesquivelmusic.daw.core.audio.BackendStreamRung;
import com.benesquivelmusic.daw.core.audio.StreamingProvision;
import com.benesquivelmusic.daw.core.persistence.ProjectManager;
import com.benesquivelmusic.daw.core.recording.RecordingPipeline;
import com.benesquivelmusic.daw.core.recording.TakeDirectories;
import com.benesquivelmusic.daw.core.recording.TakeManifest;
import com.benesquivelmusic.daw.core.transport.TransportState;
import com.benesquivelmusic.daw.sdk.audio.DeviceId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static com.benesquivelmusic.daw.app.ui.DeviceLossRecordingFixture.await;
import static com.benesquivelmusic.daw.app.ui.DeviceLossRecordingFixture.awaitOnFx;
import static com.benesquivelmusic.daw.app.ui.DeviceLossRecordingFixture.onFx;
import static com.benesquivelmusic.daw.app.ui.DeviceLossRecordingFixture.runOnFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

/**
 * Story 327, through the production detection wiring (Recording Reliability
 * book §5.5, §5.2 "Device lost" / "Device returned"): a real
 * {@link DefaultAudioEngineController} over the engine the take records
 * through, its engine-state events bridged to the {@link TransportController}
 * by the same {@link EngineStateBridge} {@code MainController} subscribes,
 * and the host's device events from {@code MockAudioBackend}'s fixture — no
 * hand-called {@code onDeviceLost}. Unplugging the recording device seals the
 * take on disk under the project, registers it, reports it with a "Review"
 * action and leaves the machine in DEVICE_LOST; a different device arriving
 * changes nothing and repeats the remediation; the lost device returning
 * settles to IDLE with the armed set kept, and recording resumes only when
 * the user presses Record again, into a new take.
 *
 * <p>A test that asserts the exact toasts shown from a point while the take
 * still records records it over the fixture's {@link CaptureBlockBudget}
 * device, so a capture thread slowed by a busy machine cannot add a
 * "Capture ring overflow" WARNING to them; every other test records over
 * the stock mock.</p>
 */
@ExtendWith(JavaFxToolkitExtension.class)
@Tag("slow")
class DeviceLossRescuesTheTakeThroughTheEngineBridgeTest {

    /** A status text production never writes: overwritten before a loss whose own status write is under test. */
    private static final String SENTINEL_STATUS = "sentinel: not yet rewritten by the second loss";

    @TempDir
    Path projectDirectory;

    private DeviceLossRecordingFixture fixture;

    @BeforeEach
    void wireTheProductionDetectionPath() throws Exception {
        fixture = DeviceLossRecordingFixture.withEngineBridge(projectDirectory);
    }

    @AfterEach
    void stopEverything() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    void unpluggingTheRecordingDeviceSealsRegistersAndReportsTheTake() throws Exception {
        Path takeDirectory = fixture.recordABudgetedTakeUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        assertThat(fixture.engineController().orElseThrow().getWatchedDevice())
                .as("premise: the stream-open seam bound the controller to the recording device")
                .contains(device);
        int before = fixture.shownCount();

        fixture.unplug();
        fixture.awaitRescued();

        fixture.assertNoBlockBeyondTheAllowanceAndNoneDropped();
        TakeManifest manifest = TakeManifest.read(TakeManifest.manifestPath(takeDirectory));
        assertThat(manifest.sealStatus()).isEqualTo(TakeManifest.SealStatus.ABORTED);
        assertThat(manifest.sealedBy()).contains(TakeManifest.SealedBy.DEVICE_LOSS);
        assertThat(manifest.sealedAt()).as("sealed-at is stamped").isPresent();
        assertThat(filesUnder(takeDirectory)).as("every segment is sealed; no .part remains")
                .noneMatch(file -> file.getFileName().toString().endsWith(".part"));
        assertThat(takeDirectory.resolve(fixture.guitar().getId()).resolve("segment-000.wav")).isRegularFile();

        Optional<IncompleteTakeStore> store = onFx(() -> fixture.coordinator().rescuedTakeStore());
        assertThat(store).as("the project has a rescued-take registry").isPresent();
        Path takesDirectory = TakeDirectories.takesDirectory(ProjectManager.audioDirectory(projectDirectory))
                .toAbsolutePath().normalize();
        assertThat(store.orElseThrow().rescuedTakes())
                .extracting(IncompleteTakeStore.RescuedTake::reason, IncompleteTakeStore.RescuedTake::takeDirectory,
                        IncompleteTakeStore.RescuedTake::deviceName, IncompleteTakeStore.RescuedTake::clipCount,
                        IncompleteTakeStore.RescuedTake::sealedSegmentCount)
                .containsExactly(tuple(TakeManifest.SealedBy.DEVICE_LOSS, takeDirectory.toAbsolutePath().normalize(),
                        Optional.of(device.name()), 1, 1));
        assertThat(store.orElseThrow().latest().orElseThrow().takeDirectory().getParent())
                .as("the registered take lies under the project's audio/takes").isEqualTo(takesDirectory);

        String message = RecordCoordinator.rescuedTakeMessage(device, 1, 1);
        assertThat(message).as("ruling E111").startsWith("The audio device was disconnected during recording")
                .contains("saved");
        List<NotificationEntry> entries = fixture.entriesSince(before);
        assertThat(entries).as("one WARNING with the Review action, and nothing else")
                .extracting(NotificationEntry::level, NotificationEntry::message, NotificationEntry::actionLabel)
                .containsExactly(tuple(NotificationLevel.WARNING, message, Optional.of("Review")));

        assertThat(onFx(() -> fixture.coordinator().getState())).isEqualTo(RecordState.DEVICE_LOST);
        assertThat(onFx(() -> fixture.recIndicator().isVisible())).as("REC is off").isFalse();
        assertThat(onFx(() -> fixture.statusBar().getText()))
                .isEqualTo(RecordCoordinator.deviceLostStatus(device, true));
        assertThat(onFx(() -> fixture.transportStatus().getText())).isEqualTo("Device lost");
        assertThat(onFx(() -> List.copyOf(fixture.transportStatus().getStyleClass())))
                .contains("status-device-lost");
        assertThat(onFx(() -> fixture.project().getTransport().getState())).isEqualTo(TransportState.STOPPED);
        assertThat(onFx(() -> List.copyOf(fixture.guitar().getClips()))).as("the clip is on the track").hasSize(1);
        assertThat(onFx(() -> fixture.project().isDirty())).isTrue();

        assertThat(fixture.engineController().orElseThrow().engineState()).isEqualTo(EngineState.DEVICE_LOST);
        assertThat(fixture.engine().isStreamOpen()).as("the lost device's stream is closed").isFalse();
        assertThat(fixture.engineNotices()).anyMatch(notice -> notice.contains("disconnected"));

        double anchor = fixture.pipeline().getRecordingStartBeat();
        Runnable review = entries.getFirst().action().orElseThrow();
        runOnFx(() -> {
            fixture.project().getTransport().setPositionInBeats(anchor + 3.0);
            review.run();
        });
        assertThat(onFx(() -> fixture.project().getTransport().getPositionInBeats()))
                .as("Review seeks to the take's start anchor while the transport is stopped")
                .isCloseTo(anchor, within(1e-9));
        assertThat(onFx(() -> fixture.statusBar().getText()))
                .startsWith("Rescued take: audio/takes/" + takeDirectory.getFileName() + " — ")
                .endsWith(" recorded");
    }

    /**
     * Fix round A7: the Review action seeks only while the transport is
     * STOPPED. Once the device has returned and the user plays, Review over
     * the rolling transport only puts the take's folder and length in the
     * status bar; the playhead is not pulled back to the anchor.
     */
    @Test
    void reviewOverARollingTransportSetsTheStatusButDoesNotSeek() throws Exception {
        Path takeDirectory = fixture.recordUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        int before = fixture.shownCount();
        fixture.unplug();
        fixture.awaitRescued();
        Runnable review = fixture.entriesSince(before).stream()
                .filter(entry -> entry.actionLabel().equals(Optional.of("Review"))).findFirst().orElseThrow()
                .action().orElseThrow();
        double anchor = fixture.pipeline().getRecordingStartBeat();
        fixture.plugIn(device);
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the coordinator settled to IDLE");
        runOnFx(() -> {
            fixture.project().getTransport().setPositionInBeats(anchor + 5.0);
            fixture.controller().start();
        });
        assertThat(onFx(() -> fixture.project().getTransport().getState()))
                .as("premise: the transport rolls again after the return").isEqualTo(TransportState.PLAYING);

        runOnFx(review);

        assertThat(onFx(() -> fixture.project().getTransport().getPositionInBeats()))
                .as("no seek over a rolling transport").isGreaterThanOrEqualTo(anchor + 4.0);
        assertThat(onFx(() -> fixture.statusBar().getText()))
                .startsWith("Rescued take: audio/takes/" + takeDirectory.getFileName() + " — ")
                .endsWith(" recorded");
        runOnFx(fixture.controller()::stop);
    }

    @Test
    void aDifferentDeviceArrivingChangesNothingAndRepeatsTheRemediation() throws Exception {
        Path takeDirectory = fixture.recordUntilABlockIsOnDisk();
        DeviceId lost = fixture.activeDevice();
        fixture.unplug();
        fixture.awaitRescued();
        DeviceId other = new DeviceId(fixture.backend().name(), "Some Other Interface");
        int before = fixture.shownCount();

        fixture.plugIn(other);
        await(() -> stillDisconnectedNotices().size() >= 1, "the first remediation");
        fixture.plugIn(other);
        await(() -> stillDisconnectedNotices().size() >= 2, "the second remediation");
        runOnFx(() -> { }); // whatever the arrivals posted has run

        assertThat(stillDisconnectedNotices()).as("once per arrival, naming both devices").hasSize(2)
                .allSatisfy(notice -> assertThat(notice).as("ruling E111: the lost default device is unnamed")
                        .startsWith("The audio device is still disconnected — ").doesNotContain(lost.name())
                        .contains(other.name()));
        assertThat(fixture.engineController().orElseThrow().engineState()).isEqualTo(EngineState.DEVICE_LOST);
        assertThat(fixture.engine().isStreamOpen()).as("nothing was reopened").isFalse();
        assertThat(onFx(() -> fixture.coordinator().getState())).isEqualTo(RecordState.DEVICE_LOST);
        assertThat(onFx(() -> fixture.coordinator().recordAvailableProperty().get())).isFalse();
        assertThat(fixture.entriesSince(before)).as("the transport showed nothing new").isEmpty();
        assertThat(fixture.engineNotices()).noneMatch(notice -> notice.contains("reconnected"));
        assertThat(onFx(() -> fixture.guitar().isArmed())).isTrue();
        assertThat(onFx(() -> fixture.coordinator().rescuedTakeStore()).orElseThrow().rescuedTakes())
                .extracting(IncompleteTakeStore.RescuedTake::takeDirectory)
                .containsExactly(takeDirectory.toAbsolutePath().normalize());
    }

    @Test
    void theLostDeviceReturningSettlesToIdleWithTheArmedSetAndRecordsOnlyOnRequest() throws Exception {
        Path takeDirectory = fixture.recordUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        fixture.unplug();
        fixture.awaitRescued();
        double anchor = fixture.pipeline().getRecordingStartBeat();
        runOnFx(() -> fixture.project().getTransport().setPositionInBeats(anchor + 5.0));
        int before = fixture.shownCount();

        fixture.plugIn(device);
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the coordinator settled to IDLE");

        assertThat(fixture.engineController().orElseThrow().engineState()).isEqualTo(EngineState.STOPPED);
        assertThat(fixture.engine().isStreamOpen()).as("reopened").isTrue();
        assertThat(fixture.engine().isStreamPaused()).as("open but parked; nothing records").isTrue();
        assertThat(onFx(() -> fixture.guitar().isArmed())).as("the armed set is kept").isTrue();
        assertThat(onFx(() -> fixture.project().getTransport().getState())).isEqualTo(TransportState.STOPPED);
        assertThat(onFx(() -> fixture.project().getTransport().getPositionInBeats()))
                .as("the transport sits at the rescued take's start anchor").isCloseTo(anchor, within(1e-9));
        assertThat(onFx(() -> fixture.coordinator().recordAvailableProperty().get())).isTrue();
        assertThat(onFx(() -> fixture.controller().isRecordingInFlight())).isFalse();
        assertThat(onFx(() -> fixture.recIndicator().isVisible())).isFalse();
        assertThat(onFx(() -> fixture.transportStatus().getText())).isNotEqualTo("Device lost");
        assertThat(fixture.entriesSince(before))
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(tuple(NotificationLevel.INFO,
                        "The audio device reconnected. Tracks are still armed; press Record to continue."));

        runOnFx(fixture.controller()::toggleRecord);
        awaitOnFx(() -> !fixture.controller().isPreparingTake(), "the new take's files were created");
        Path newTakeDirectory = onFx(() -> fixture.controller().activeTakeDirectory()).orElseThrow();
        assertThat(newTakeDirectory).as("Record starts a new take, not the rescued one").isNotEqualTo(takeDirectory);
        assertThat(onFx(() -> fixture.coordinator().getState())).isEqualTo(RecordState.RECORDING);
        assertThat(TakeManifest.read(TakeManifest.manifestPath(takeDirectory)).sealedBy())
                .as("the rescued take is untouched").contains(TakeManifest.SealedBy.DEVICE_LOSS);
    }

    /**
     * Fix round (PR #982 review, Copilot F1): the loss's FX turn can run after
     * the controller's watch has moved — an open the controller did not drive
     * lands on another device while the loss is still queued behind a busy FX
     * thread. The loss is still delivered as the loss of the device that was
     * lost, because the bridge carries the device captured at the transition:
     * the rescue names and registers it, and the STOPPED that follows,
     * carrying the other device, ends the loss without a seek and with the
     * "Audio is now on" INFO — shown on that STOPPED turn, right behind the
     * loss's turn, so it precedes the rescue WARNING, which waits for the
     * seal and the publication turn. The FX thread is held while the
     * device-event thread and the publisher's executor post behind it, so
     * the order is exact and nothing is timed. The fixture's engine drives no
     * transport (no graph is set), so the playhead is parked five beats past
     * the anchor before the loss — a seek applies inline on an unclaimed
     * transport — and return-to-start is off: the rescue's stop leaves it
     * there, where a seek to the anchor would be seen.
     */
    @Test
    void aLossDeliveredAfterTheWatchMovedToAnotherDeviceStillNamesTheLostDevice() throws Exception {
        runOnFx(() -> fixture.project().getTransport().setReturnToStartOnStop(false));
        Path takeDirectory = fixture.recordABudgetedTakeUntilABlockIsOnDisk();
        DeviceId lost = fixture.activeDevice();
        DeviceId other = new DeviceId(fixture.backend().name(), "Some Other Interface");
        DefaultAudioEngineController engineController = fixture.engineController().orElseThrow();
        double anchor = fixture.pipeline().getRecordingStartBeat();
        double parked = anchor + 5.0;
        runOnFx(() -> fixture.project().getTransport().setPositionInBeats(parked));
        int before = fixture.shownCount();

        try (DeviceLossRecordingFixture.FxHold hold = DeviceLossRecordingFixture.holdTheFxThread()) {
            fixture.unplug();
            await(() -> engineController.engineState() == EngineState.DEVICE_LOST, "the controller declared the loss");
            // An open the controller did not drive, on another rung, before
            // the loss's FX turn has run: the seam rebinds the watch and
            // publishes STOPPED behind the queued DEVICE_LOST.
            fixture.engine().setStreamingProvision(new StreamingProvision(fixture.backend().name(),
                    List.of(new BackendStreamRung(fixture.backend(), other))));
            fixture.engine().startAudioOutput();
            fixture.engine().pauseAudioOutput();
            assertThat(engineController.engineState()).isEqualTo(EngineState.STOPPED);
            assertThat(engineController.getWatchedDevice())
                    .as("premise: the watch moved to the other device before the loss was delivered").contains(other);
        }
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the loss ended on the other device");

        fixture.assertNoBlockBeyondTheAllowanceAndNoneDropped();
        assertThat(onFx(() -> fixture.coordinator().rescuedTakeStore()).orElseThrow().rescuedTakes())
                .extracting(IncompleteTakeStore.RescuedTake::takeDirectory, IncompleteTakeStore.RescuedTake::deviceName)
                .containsExactly(tuple(takeDirectory.toAbsolutePath().normalize(), Optional.of(lost.name())));
        assertThat(fixture.entriesSince(before))
                .as("the end of the loss names both devices and is not a return; the rescue, reported once the"
                        + " take is published, names the lost device")
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(
                        tuple(NotificationLevel.INFO, RecordCoordinator.lossEndedOnAnotherDeviceMessage(other, lost)),
                        tuple(NotificationLevel.WARNING, RecordCoordinator.rescuedTakeMessage(lost, 1, 1)));
        assertThat(onFx(() -> fixture.project().getTransport().getPositionInBeats()))
                .as("no seek: the playhead stays where it was parked, not at the rescued take's anchor")
                .isCloseTo(parked, within(1e-9));
        assertThat(fixture.engineNotices()).noneMatch(notice -> notice.contains("reconnected"));
        assertThat(onFx(() -> fixture.guitar().isArmed())).as("the armed set is kept").isTrue();
        assertThat(onFx(() -> fixture.transportStatus().getText())).isNotEqualTo("Device lost");
    }

    /**
     * Fix round (PR #982): the fast re-plug ordering — the lost device returns
     * before the loss's FX turn has run. The return reopens and parks the
     * stream on the device-event thread and publishes its STOPPED only after
     * the park; the loss's turn then finds the stream open and leaves it
     * alone, and the STOPPED, carrying the lost device, is its return: the
     * seek to the rescued take's anchor and the "reconnected" INFO — on that
     * turn, so before the rescue WARNING, which waits for the seal and the
     * publication turn. The FX thread is held while both are posted behind
     * it; the playhead is parked five beats past the anchor before the loss,
     * with return-to-start off, so the seek is seen.
     */
    @Test
    void theLostDeviceReturningBeforeTheLossTurnRunsIsStillItsReturn() throws Exception {
        runOnFx(() -> fixture.project().getTransport().setReturnToStartOnStop(false));
        Path takeDirectory = fixture.recordABudgetedTakeUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        DefaultAudioEngineController engineController = fixture.engineController().orElseThrow();
        double anchor = fixture.pipeline().getRecordingStartBeat();
        runOnFx(() -> fixture.project().getTransport().setPositionInBeats(anchor + 5.0));
        int before = fixture.shownCount();

        try (DeviceLossRecordingFixture.FxHold hold = DeviceLossRecordingFixture.holdTheFxThread()) {
            fixture.unplug();
            await(() -> engineController.engineState() == EngineState.DEVICE_LOST, "the controller declared the loss");
            fixture.plugIn(device);
            await(() -> engineController.engineState() == EngineState.STOPPED, "the controller reopened on the return");
            assertThat(fixture.engine().isStreamOpen()).as("premise: reopened before the loss's FX turn ran").isTrue();
            assertThat(fixture.engine().isStreamPaused()).as("premise: and parked before STOPPED was published").isTrue();
        }
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the coordinator settled to IDLE");

        fixture.assertNoBlockBeyondTheAllowanceAndNoneDropped();
        assertThat(onFx(() -> fixture.coordinator().rescuedTakeStore()).orElseThrow().rescuedTakes())
                .extracting(IncompleteTakeStore.RescuedTake::takeDirectory, IncompleteTakeStore.RescuedTake::deviceName)
                .containsExactly(tuple(takeDirectory.toAbsolutePath().normalize(), Optional.of(device.name())));
        assertThat(fixture.entriesSince(before))
                .as("the return is reported on its own turn; the rescue once the take is published")
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(
                        tuple(NotificationLevel.INFO,
                                "The audio device reconnected. Tracks are still armed; press Record to continue."),
                        tuple(NotificationLevel.WARNING, RecordCoordinator.rescuedTakeMessage(device, 1, 1)));
        assertThat(onFx(() -> fixture.project().getTransport().getPositionInBeats()))
                .as("the return seeks to the rescued take's anchor").isCloseTo(anchor, within(1e-9));
        assertThat(fixture.engine().isStreamOpen()).isTrue();
        assertThat(fixture.engine().isStreamPaused()).as("open but parked; nothing records").isTrue();
        assertThat(fixture.engineNotices()).anyMatch(notice -> notice.contains("reconnected"));
        assertThat(onFx(() -> fixture.guitar().isArmed())).as("the armed set is kept").isTrue();
    }

    /**
     * Fix round (PR #982 review, Copilot r4289337584 — high): a stream
     * reopened before the loss's FX turn has run renders with the engine's
     * stop having left the take's recording callback installed; before the
     * fix the pipeline's stop on that FX turn was the first thing to close
     * the take's producer gate, so every block the reopened pump rendered
     * meanwhile entered the rescued take. Now {@code onDeviceRemoved} halts
     * capture on the device-event thread before it closes the lost stream
     * ({@code AudioEngine.haltRecordingCapture()}: gate closed, callback
     * removed), and a reopen can only follow that close. The FX thread is
     * held across the loss and the reopen; the reopened stream is an open
     * the controller did not drive — the shape of
     * {@code MainController.pluginGraphChanged}, which runs under no monitor
     * of the controller — on the same rung, and it is left RUNNING until the
     * backend has sunk three blocks' worth of output, a premise that reads
     * nothing of the take. The take's published-block count, sampled once
     * the loss had joined the old pump (the stream is closed), is unchanged
     * after the reopened pump has rendered, and the sealed take holds
     * exactly those blocks' frames. The STOPPED the open publishes names the
     * lost device and ends the loss as its return.
     */
    @Test
    void aStreamReopenedBeforeTheLossTurnRunsPublishesNothingIntoTheRescuedTake() throws Exception {
        Path takeDirectory = fixture.recordUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        DefaultAudioEngineController engineController = fixture.engineController().orElseThrow();
        RecordingPipeline pipeline = fixture.pipeline();
        int blockFrames = fixture.project().getFormat().bufferSize();
        int bytesPerSunkBlock = blockFrames * fixture.project().getFormat().channels() * Short.BYTES;
        long publishedAtTheLoss;

        try (DeviceLossRecordingFixture.FxHold hold = DeviceLossRecordingFixture.holdTheFxThread()) {
            fixture.unplug();
            await(() -> engineController.engineState() == EngineState.DEVICE_LOST, "the controller declared the loss");
            assertThat(fixture.engine().isStreamOpen())
                    .as("premise: the loss closed the stream, so the old pump has joined").isFalse();
            publishedAtTheLoss = pipeline.getPublishedBlocks();
            assertThat(publishedAtTheLoss).as("premise: the take had published blocks before the loss").isPositive();

            // An open the controller did not drive, before the loss's FX
            // turn, on the lost device's rung: its pump renders — and would
            // have run the callback the engine's stop left installed.
            fixture.engine().startAudioOutput();
            await(() -> fixture.backend().recordedOutput().length >= 3 * bytesPerSunkBlock,
                    "premise: the reopened pump rendered at least three blocks");
            fixture.engine().pauseAudioOutput();

            assertThat(pipeline.getPublishedBlocks())
                    .as("no block of the reopened stream reached the take's ring").isEqualTo(publishedAtTheLoss);
            assertThat(fixture.engine().getRecordingCallback())
                    .as("the loss removed the take's callback on the device-event thread; the reopen found none").isNull();
        }
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the loss ended on the reopened stream");
        fixture.awaitPublished();

        TakeManifest manifest = TakeManifest.read(TakeManifest.manifestPath(takeDirectory));
        assertThat(manifest.sealedBy()).contains(TakeManifest.SealedBy.DEVICE_LOSS);
        long sealedFrames = manifest.segments().stream().mapToLong(TakeManifest.SegmentEntry::frames).sum();
        assertThat(sealedFrames)
                .as("the sealed take holds exactly the frames published before the loss; none of the reopened stream's")
                .isEqualTo(publishedAtTheLoss * blockFrames);
        assertThat(pipeline.getPublishedBlocks()).isEqualTo(publishedAtTheLoss);
        assertThat(onFx(() -> fixture.coordinator().rescuedTakeStore()).orElseThrow().rescuedTakes())
                .extracting(IncompleteTakeStore.RescuedTake::takeDirectory, IncompleteTakeStore.RescuedTake::deviceName)
                .containsExactly(tuple(takeDirectory.toAbsolutePath().normalize(), Optional.of(device.name())));
        assertThat(fixture.engine().isStreamOpen()).isTrue();
        assertThat(fixture.engine().isStreamPaused()).as("open but parked; nothing records").isTrue();
        assertThat(onFx(() -> fixture.guitar().isArmed())).as("the armed set is kept").isTrue();
    }

    /**
     * Fix round (PR #982 review, Copilot F1 — high): loss, return, loss
     * again, all before the rescued take's publication has settled. The
     * return sets the coordinator's pending-return flag and the publication
     * then settles to IDLE; a second loss before that must undo the return,
     * or the publication offers Record with the stream closed. Nothing is
     * timed: the rescued take's readback runs on the storage executor, which
     * here holds it ({@code SteppedTakeFixture.ManualStorage}), so the
     * publication turn cannot run until the test releases it; each engine
     * state's FX turn is awaited through the fixture's delivery count, so the
     * return runs with the stream open (the transport controller reads
     * {@code isStreamOpen()} at delivery — a return the second loss had
     * already closed would not count as one) and the second loss runs
     * before the publication. The device lost twice is the same one, so the
     * second loss's status names it and says the take is still being saved;
     * the rescue's own report and registration, once published, name it
     * too. With the second-loss branch removed the machine settles to IDLE
     * with Record available and no stream.
     */
    @Test
    void aSecondLossBeforeTheRescuedTakeIsPublishedUndoesTheReturnAndKeepsRecordUnavailable() throws Exception {
        Path takeDirectory = fixture.recordABudgetedTakeUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        DefaultAudioEngineController engineController = fixture.engineController().orElseThrow();
        // Installed once the take records: the record start allocates the
        // take directory on the same executor.
        SteppedTakeFixture.ManualStorage storage = new SteppedTakeFixture.ManualStorage();
        runOnFx(() -> fixture.coordinator().setStorageExecutorForTest(storage));
        int before = fixture.shownCount();
        int delivered = fixture.engineStateDeliveries();
        String reconnected = "The audio device reconnected. Tracks are still armed; press Record to continue.";

        fixture.unplug();
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.DEVICE_LOST, "the loss's turn ran");
        storage.awaitQueued(1);
        assertThat(onFx(() -> fixture.controller().isTakeBeingWritten()))
                .as("premise: the rescued take's readback is held, so its publication is pending").isTrue();

        fixture.plugIn(device);
        awaitOnFx(() -> fixture.engineStateDeliveries() == delivered + 2, "the return's turn ran");
        assertThat(fixture.engine().isStreamOpen()).as("premise: the return reopened the stream").isTrue();
        assertThat(fixture.entriesSince(before)).as("premise: the return was delivered as the return")
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(tuple(NotificationLevel.INFO, reconnected));
        assertThat(onFx(() -> fixture.coordinator().getState()))
                .as("premise: still DEVICE_LOST while the publication is pending").isEqualTo(RecordState.DEVICE_LOST);
        // The first loss wrote the very text the second loss writes, and
        // nothing in between rewrites the status bar: without this sentinel
        // the assertion after the second loss would hold with the second
        // loss's own status write deleted. The label is set, not bound.
        runOnFx(() -> fixture.statusBar().setText(SENTINEL_STATUS));

        fixture.unplug();
        await(() -> engineController.engineState() == EngineState.DEVICE_LOST, "the controller declared the second loss");
        assertThat(fixture.engine().isStreamOpen()).as("premise: the second loss closed the stream").isFalse();
        awaitOnFx(() -> fixture.engineStateDeliveries() == delivered + 3, "the second loss's turn ran");
        assertThat(onFx(() -> fixture.controller().isTakeBeingWritten()))
                .as("premise: the publication is still pending behind the second loss").isTrue();
        assertThat(onFx(() -> fixture.statusBar().getText()))
                .as("the second loss rewrote the status: the take is still being saved")
                .isEqualTo(RecordCoordinator.deviceLostStatus(device, false));

        storage.release();
        fixture.awaitPublished();
        runOnFx(() -> { }); // the settle the publication posted has run

        fixture.assertNoBlockBeyondTheAllowanceAndNoneDropped();
        assertThat(onFx(() -> fixture.coordinator().getState()))
                .as("the second loss undid the return: the publication settles to DEVICE_LOST, not IDLE")
                .isEqualTo(RecordState.DEVICE_LOST);
        assertThat(onFx(() -> fixture.coordinator().recordAvailableProperty().get()))
                .as("Record is not offered with the stream closed").isFalse();
        assertThat(fixture.engine().isStreamOpen()).isFalse();
        assertThat(engineController.engineState()).isEqualTo(EngineState.DEVICE_LOST);
        assertThat(onFx(() -> fixture.coordinator().rescuedTakeStore()).orElseThrow().rescuedTakes())
                .as("the take was rescued once, at the first loss")
                .extracting(IncompleteTakeStore.RescuedTake::takeDirectory, IncompleteTakeStore.RescuedTake::deviceName)
                .containsExactly(tuple(takeDirectory.toAbsolutePath().normalize(), Optional.of(device.name())));
        assertThat(fixture.entriesSince(before)).as("the return's INFO, then the one rescue WARNING; no second rescue")
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(
                        tuple(NotificationLevel.INFO, reconnected),
                        tuple(NotificationLevel.WARNING, RecordCoordinator.rescuedTakeMessage(device, 1, 1)));
        assertThat(onFx(() -> fixture.statusBar().getText()))
                .as("the publication reports the take preserved").isEqualTo(RecordCoordinator.deviceLostStatus(device, true));
        assertThat(onFx(() -> fixture.transportStatus().getText())).isEqualTo("Device lost");
        assertThat(onFx(() -> fixture.recIndicator().isVisible())).isFalse();

        fixture.plugIn(device);
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the next return settles to IDLE");

        assertThat(onFx(() -> fixture.coordinator().recordAvailableProperty().get())).isTrue();
        assertThat(fixture.engine().isStreamOpen()).as("reopened").isTrue();
        assertThat(fixture.engine().isStreamPaused()).as("open but parked; nothing records").isTrue();
        assertThat(onFx(() -> fixture.guitar().isArmed())).as("the armed set is kept").isTrue();
        assertThat(fixture.entriesSince(before)).as("the next return is reported as a return again")
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(
                        tuple(NotificationLevel.INFO, reconnected),
                        tuple(NotificationLevel.WARNING, RecordCoordinator.rescuedTakeMessage(device, 1, 1)),
                        tuple(NotificationLevel.INFO, reconnected));
        assertThat(onFx(() -> fixture.transportStatus().getText())).isNotEqualTo("Device lost");
        storage.joinEveryTask();
    }

    /**
     * The other second-loss status: the rescued take already published, no
     * return delivered, the same device lost again — the status names it
     * and says the take is preserved, not that it is still being saved
     * ({@code writingPipeline} is null once the publication turn has run).
     * The engine controller declares DEVICE_LOST only for the device of an
     * OPEN stream and publishes no state twice in a row, so a second loss
     * needs a reopen between — the device's return. The FX thread is held
     * while the device-event thread reopens on the return and closes again
     * on the second loss, so both states queue behind the hold: the STOPPED,
     * delivered with the stream closed, is only remembered by the transport
     * controller and never reaches the coordinator as a return; the
     * DEVICE_LOST that follows meets a coordinator still DEVICE_LOST with no
     * publication pending. Nothing is timed. The sentinel is the one of the
     * test above: the publication wrote the same text at its turn.
     */
    @Test
    void aSecondLossAfterTheRescuedTakeWasPublishedReportsItPreservedWithoutARescue() throws Exception {
        Path takeDirectory = fixture.recordUntilABlockIsOnDisk();
        DeviceId device = fixture.activeDevice();
        DefaultAudioEngineController engineController = fixture.engineController().orElseThrow();
        fixture.unplug();
        fixture.awaitRescued();
        runOnFx(() -> { }); // the settle the publication posted has run
        int before = fixture.shownCount();
        int delivered = fixture.engineStateDeliveries();
        assertThat(onFx(() -> fixture.controller().isTakeBeingWritten()))
                .as("premise: the publication has ended; nothing is pending").isFalse();
        assertThat(onFx(() -> fixture.statusBar().getText()))
                .as("premise: the publication reported the take preserved")
                .isEqualTo(RecordCoordinator.deviceLostStatus(device, true));
        runOnFx(() -> fixture.statusBar().setText(SENTINEL_STATUS));

        try (DeviceLossRecordingFixture.FxHold hold = DeviceLossRecordingFixture.holdTheFxThread()) {
            fixture.plugIn(device);
            await(() -> engineController.engineState() == EngineState.STOPPED, "the controller reopened on the return");
            assertThat(fixture.engine().isStreamOpen()).as("premise: reopened before the return's FX turn ran").isTrue();
            fixture.unplug();
            await(() -> engineController.engineState() == EngineState.DEVICE_LOST, "the controller declared the second loss");
            assertThat(fixture.engine().isStreamOpen()).as("premise: the second loss closed the stream").isFalse();
        }
        awaitOnFx(() -> fixture.engineStateDeliveries() == delivered + 2, "the return's and the second loss's turns ran");

        assertThat(onFx(() -> fixture.statusBar().getText()))
                .as("the second loss rewrote the status: the take is preserved, not still being saved")
                .isEqualTo(RecordCoordinator.deviceLostStatus(device, true));
        assertThat(onFx(() -> fixture.coordinator().getState())).isEqualTo(RecordState.DEVICE_LOST);
        assertThat(onFx(() -> fixture.coordinator().recordAvailableProperty().get()))
                .as("Record is not offered with the stream closed").isFalse();
        assertThat(onFx(() -> fixture.controller().isTakeBeingWritten())).as("no second rescue was started").isFalse();
        assertThat(fixture.entriesSince(before))
                .as("the closed-stream STOPPED was no return and the second loss no rescue: nothing was shown")
                .isEmpty();
        assertThat(onFx(() -> fixture.coordinator().rescuedTakeStore()).orElseThrow().rescuedTakes())
                .as("the take was rescued once, at the first loss")
                .extracting(IncompleteTakeStore.RescuedTake::takeDirectory, IncompleteTakeStore.RescuedTake::deviceName)
                .containsExactly(tuple(takeDirectory.toAbsolutePath().normalize(), Optional.of(device.name())));
        assertThat(onFx(() -> fixture.transportStatus().getText())).isEqualTo("Device lost");

        fixture.plugIn(device);
        awaitOnFx(() -> fixture.coordinator().getState() == RecordState.IDLE, "the next return settles to IDLE");
        assertThat(fixture.entriesSince(before)).as("the next return is reported as a return")
                .extracting(NotificationEntry::level, NotificationEntry::message)
                .containsExactly(tuple(NotificationLevel.INFO,
                        "The audio device reconnected. Tracks are still armed; press Record to continue."));
        assertThat(onFx(() -> fixture.coordinator().recordAvailableProperty().get())).isTrue();
    }

    private List<String> stillDisconnectedNotices() {
        return fixture.engineNotices().stream().filter(notice -> notice.contains("is still disconnected")).toList();
    }

    private static List<Path> filesUnder(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).toList();
        }
    }
}
