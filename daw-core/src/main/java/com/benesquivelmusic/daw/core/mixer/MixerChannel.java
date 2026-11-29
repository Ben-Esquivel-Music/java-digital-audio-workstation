package com.benesquivelmusic.daw.core.mixer;

import com.benesquivelmusic.daw.core.audio.EffectsChain;
import com.benesquivelmusic.daw.core.concurrent.ChangeNotifier;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.plugin.PluginResolution;
import com.benesquivelmusic.daw.core.track.TrackColor;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.annotation.RealTimeSafe;
import com.benesquivelmusic.daw.sdk.audio.performance.TrackCpuBudget;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Represents a single channel strip in the mixer.
 *
 * <p>Each mixer channel has independent volume, pan, mute and solo controls.
 * Audio reaches a return bus (reverb, delay return) only through the channel's
 * {@link Send} objects — one per target return bus, each with its own level and
 * {@link SendTap tap point}. Story 322 removed the legacy scalar "send level"
 * that no production render path read (Audio Engine Wiring Design Book §1.8,
 * §5.6): the per-send level rows on the multi-bus path are the one send
 * model, and {@code AutomationParameter.SEND_LEVEL} targets the send aimed at
 * the first return bus.</p>
 *
 * <p>Each channel provides up to {@value #MAX_INSERT_SLOTS} insert effect slots.
 * Insert effects are applied in order via an internal {@link EffectsChain}.
 * Individual inserts can be bypassed, reordered, added, or removed.</p>
 *
 * <h2>Toolkit-neutral change notification</h2>
 *
 * <p>Per the Control Synchronization Design Book (§1.3, §2.5, §3.2) the channel
 * exposes a <em>toolkit-neutral</em> notification seam: observers register a
 * {@link Consumer}&lt;{@link ChangeKind}&gt; via
 * {@link #addChangeListener(Consumer)} and are invoked <strong>after</strong>
 * each field mutation completes, so an observer that re-reads the channel in its
 * callback always sees the post-mutation value. The signal carries only a small
 * {@link ChangeKind} tag describing <em>what</em> slice changed — never a
 * state-bearing delta and, critically, never a {@code javafx.beans.*} type: the
 * core stays JavaFX-free so the view-model adapter
 * ({@code daw-app/.../ui/vm/MixerChannelVM}) is the sole bridge to FX Properties
 * (§9 rejection list). Notification is lock-free and allocation-free (an
 * immutable listener-snapshot array, read once and iterated by index); the
 * only sanctioned cross-thread sink is the view-model's lock-free,
 * single-reader buffer (§4.1, §4.6).</p>
 */
public final class MixerChannel {

    /** Maximum number of insert effect slots per channel. */
    public static final int MAX_INSERT_SLOTS = 8;

    /**
     * The kind of mixer-channel slice that a change notification refers to.
     *
     * <p>An observer registered via
     * {@link MixerChannel#addChangeListener(Consumer)} re-reads only the affected
     * slice from the channel when it receives the matching tag (Control
     * Synchronization Design Book §3.2, §3.4).</p>
     *
     * <p>Story 322 — the four scalar setters signal <em>only when the value
     * actually changes</em>. {@code RenderPipeline.applyAutomation} calls
     * {@link MixerChannel#setVolume}/{@link MixerChannel#setPan}/
     * {@link MixerChannel#setMuted} on the real-time thread every block; a
     * live registry of view-models subscribed to this signal would otherwise
     * receive a notification per block per channel even while nothing moved
     * (Audio Engine Wiring Design Book §5.6, design brief §2.2).</p>
     */
    public enum ChangeKind {
        /** The {@linkplain MixerChannel#getVolume() volume} changed. */
        VOLUME,
        /** The {@linkplain MixerChannel#getPan() pan position} changed. */
        PAN,
        /** The {@linkplain MixerChannel#isMuted() muted} flag changed. */
        MUTE,
        /** The {@linkplain MixerChannel#isSolo() solo} flag changed. */
        SOLO,
        /**
         * The {@linkplain MixerChannel#getInsertSlots() insert chain} was
         * rebuilt — a slot was added, removed, moved or (un)bypassed, or the
         * plugin supervisor changed. Fired once per rebuild, after the
         * published snapshot and the delay-compensation callback, so an
         * observer re-reading {@code getInsertSlots()} sees the new chain.
         * Never fired on the real-time thread: chain edits are UI/undo work
         * (story 322, design brief §2.2/§2.3).
         */
        INSERTS
    }

    /**
     * Backs the toolkit-neutral {@code Consumer<ChangeKind>} change signal — the
     * register / unregister / lock-free notify mechanism lives in the shared
     * {@link ChangeNotifier}.
     */
    private final ChangeNotifier<ChangeKind> changes = new ChangeNotifier<>();

    private final UUID id;
    private final String name;
    private double volume;
    private double pan;
    private boolean muted;
    private boolean solo;
    private boolean soloSafe;
    private boolean phaseInverted;
    private TrackColor color;
    private OutputRouting outputRouting = OutputRouting.MASTER;
    private String outputRoutingDisplayName = "";
    private final List<Send> sends = new ArrayList<>();
    private final List<InsertSlot> insertSlots = new ArrayList<>();
    private final java.util.Set<InsertSlot> ownedSlots = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private volatile List<InsertSlot> insertSnapshot = List.of();
    private final EffectsChain effectsChain = new EffectsChain();
    private TrackCpuBudget cpuBudget;
    private Runnable onEffectsChainChanged;
    private PluginInvocationSupervisor pluginSupervisor;

    /**
     * Creates a new mixer channel with the specified name and a freshly
     * generated {@link UUID} id.
     *
     * <p>Prefer {@link #MixerChannel(String, UUID)} when the channel is
     * being created in lock-step with a {@code Track} so the two share
     * the same id — see {@link com.benesquivelmusic.daw.core.project.DawProject#addTrack}
     * for the project-level invariant that {@code channel.getId()} equals
     * {@code UUID.fromString(track.getId())}.</p>
     *
     * @param name the display name
     */
    public MixerChannel(String name) {
        this(name, UUID.randomUUID());
    }

    /**
     * Creates a new mixer channel with the specified name and id.
     *
     * <p>Story 283 — used by {@code DawProject.addTrack} so the channel
     * id aligns with its owning track's id, allowing
     * {@code MixerEvent.ChannelRemoved.channelId()} to be consumed
     * directly as a {@code trackId} by Workshop S3 cache invalidation
     * without a project-side lookup.</p>
     *
     * @param name the display name (must not be {@code null})
     * @param id   the channel's persistent id (must not be {@code null})
     */
    public MixerChannel(String name, UUID id) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.volume = 1.0;
        this.pan = 0.0;
        this.muted = false;
        this.solo = false;
        this.soloSafe = false;
        this.phaseInverted = false;
    }

    /**
     * Returns the channel's persistent id. Story 283: when this channel
     * was created by {@code DawProject.addTrack}, the id equals
     * {@code UUID.fromString(track.getId())} so subscribers can use a
     * single value for both {@code trackId} and {@code channelId}.
     */
    public UUID getId() {
        return id;
    }

    /** Returns the channel name. */
    public String getName() {
        return name;
    }

    /** Returns the volume level (0.0 – 1.0). */
    public double getVolume() {
        return volume;
    }

    /**
     * Sets the volume level. Signals {@link ChangeKind#VOLUME} only when the
     * value actually changes (story 322 — see {@link ChangeKind}).
     */
    public void setVolume(double volume) {
        if (volume < 0.0 || volume > 1.0) {
            throw new IllegalArgumentException("volume must be between 0.0 and 1.0: " + volume);
        }
        if (this.volume == volume) {
            return;
        }
        this.volume = volume;
        notifyChange(ChangeKind.VOLUME);
    }

    /** Returns the pan position (−1.0 to 1.0). */
    public double getPan() {
        return pan;
    }

    /**
     * Sets the pan position. Signals {@link ChangeKind#PAN} only when the
     * value actually changes (story 322 — see {@link ChangeKind}).
     */
    public void setPan(double pan) {
        if (pan < -1.0 || pan > 1.0) {
            throw new IllegalArgumentException("pan must be between -1.0 and 1.0: " + pan);
        }
        if (this.pan == pan) {
            return;
        }
        this.pan = pan;
        notifyChange(ChangeKind.PAN);
    }

    /** Returns whether this channel is muted. */
    public boolean isMuted() {
        return muted;
    }

    /**
     * Sets the muted state. Signals {@link ChangeKind#MUTE} only when the
     * flag actually flips (story 322 — see {@link ChangeKind}).
     */
    public void setMuted(boolean muted) {
        if (this.muted == muted) {
            return;
        }
        this.muted = muted;
        notifyChange(ChangeKind.MUTE);
    }

    /** Returns whether this channel is soloed. */
    public boolean isSolo() {
        return solo;
    }

    /**
     * Sets the solo state. Signals {@link ChangeKind#SOLO} only when the
     * flag actually flips (story 322 — see {@link ChangeKind}).
     */
    public void setSolo(boolean solo) {
        if (this.solo == solo) {
            return;
        }
        this.solo = solo;
        notifyChange(ChangeKind.SOLO);
    }

    /**
     * Returns whether this channel is "solo safe" (a.k.a. solo-in-place
     * defeat). When any channel is soloed, channels with solo-safe set to
     * {@code true} remain audible in addition to the soloed channels.
     *
     * <p>This is the standard behaviour for reverb returns and group buses on
     * professional consoles: soloing a vocal should still feed the vocal's
     * reverb return rather than silencing it. By default, return buses are
     * created as solo-safe and input track channels are not.</p>
     *
     * @return {@code true} if this channel ignores solo-mute
     */
    public boolean isSoloSafe() {
        return soloSafe;
    }

    /**
     * Sets the solo-safe (solo-in-place defeat) state for this channel.
     *
     * @param soloSafe {@code true} to keep this channel audible regardless of
     *                 the project-wide solo state
     */
    public void setSoloSafe(boolean soloSafe) {
        this.soloSafe = soloSafe;
    }

    /** Returns whether this channel's phase is inverted. */
    public boolean isPhaseInverted() {
        return phaseInverted;
    }

    /** Sets the phase-inverted state. */
    public void setPhaseInverted(boolean phaseInverted) {
        this.phaseInverted = phaseInverted;
    }

    /**
     * Returns the output routing for this channel.
     *
     * <p>Determines where this channel's audio is sent after mixing.
     * The default is {@link OutputRouting#MASTER}, which sums into the
     * master bus. Alternative routings send audio to specific hardware
     * output channels, bypassing the master bus.</p>
     *
     * @return the output routing (never {@code null})
     */
    public OutputRouting getOutputRouting() {
        return outputRouting;
    }

    /**
     * Sets the output routing for this channel.
     *
     * @param outputRouting the output routing
     */
    public void setOutputRouting(OutputRouting outputRouting) {
        this.outputRouting = Objects.requireNonNull(outputRouting,
                "outputRouting must not be null");
    }

    /**
     * Returns the driver-reported display-name snapshot of this
     * channel's {@link #getOutputRouting() output routing} — story 199.
     *
     * <p>Empty string means "no snapshot recorded yet" and the UI falls
     * back to {@link OutputRouting#displayName()}.</p>
     *
     * @return the snapshot label (never {@code null}; may be empty)
     */
    public String getOutputRoutingDisplayName() {
        return outputRoutingDisplayName;
    }

    /**
     * Records a driver-reported display-name snapshot for this channel's
     * output routing. See {@link #getOutputRoutingDisplayName()}.
     *
     * @param name the snapshot label; an empty or {@code null} string
     *             clears the snapshot
     */
    public void setOutputRoutingDisplayName(String name) {
        this.outputRoutingDisplayName = (name == null) ? "" : name;
    }

    /**
     * Returns the color assigned to this mixer channel, or {@code null} if
     * no color has been assigned.
     *
     * @return the channel color, or {@code null}
     */
    public TrackColor getColor() {
        return color;
    }

    /**
     * Sets the color for this mixer channel.
     *
     * @param color the channel color (may be {@code null} to clear)
     */
    public void setColor(TrackColor color) {
        this.color = color;
    }

    /**
     * Returns the per-track CPU budget assigned to this channel, or
     * {@code null} if no budget has been configured (equivalent to
     * unlimited — preserving legacy behaviour).
     *
     * @return the CPU budget, or {@code null}
     */
    public TrackCpuBudget getCpuBudget() {
        return cpuBudget;
    }

    /**
     * Sets the per-track CPU budget for this mixer channel.
     *
     * <p>Pass {@code null} to remove the budget (unlimited).
     *
     * @param cpuBudget the CPU budget, or {@code null} to clear
     */
    public void setCpuBudget(TrackCpuBudget cpuBudget) {
        this.cpuBudget = cpuBudget;
    }

    /**
     * Adds a send routing to a return bus.
     *
     * @param send the send to add
     */
    public void addSend(Send send) {
        Objects.requireNonNull(send, "send must not be null");
        sends.add(send);
    }

    /**
     * Removes a send routing.
     *
     * @param send the send to remove
     * @return {@code true} if the send was removed
     */
    public boolean removeSend(Send send) {
        return sends.remove(send);
    }

    /**
     * Returns an unmodifiable view of the sends on this channel.
     *
     * @return the list of sends
     */
    public List<Send> getSends() {
        return Collections.unmodifiableList(sends);
    }

    /**
     * Returns the send targeting the specified return bus, or {@code null} if
     * no such send exists.
     *
     * <p>Identity lookup over an indexed loop — no iterator, no allocation —
     * so {@code RenderPipeline.applyAutomation} can resolve the
     * {@code SEND_LEVEL} target once per channel per block on the real-time
     * thread (story 322).</p>
     *
     * @param target the return bus to look up
     * @return the send for the given target, or {@code null}
     */
    @RealTimeSafe
    public Send getSendForTarget(MixerChannel target) {
        List<Send> current = sends;
        for (int i = 0, n = current.size(); i < n; i++) {
            Send send = current.get(i);
            if (send.getTarget() == target) {
                return send;
            }
        }
        return null;
    }

    /**
     * Pre-allocates float and double intermediate buffers for this channel's
     * effects chain so its scratch is ready for either mixer precision.
     *
     * <p>Call this when the audio engine starts or when the buffer size changes.
     * The chain remembers the dimensions and re-sizes its own scratch inside
     * the publication of every later chain rebuild, so an insert added to a
     * playing channel never renders a block through the allocating fallback.
     * It is therefore called unconditionally — an empty chain must learn the
     * dimensions too, or the first insert added to it would have none.</p>
     *
     * <p>Holds the channel's monitor, as a rebuild does: the plugin-fault
     * drain thread rebuilds the chain while an engine start prepares it.</p>
     *
     * @param audioChannels the number of audio channels (e.g., 2 for stereo)
     * @param blockSize     the number of sample frames per processing block
     */
    public synchronized void prepareEffectsChain(int audioChannels, int blockSize) {
        if (audioChannels > 0 && blockSize > 0) {
            effectsChain.allocateIntermediateBuffers(audioChannels, blockSize);
            effectsChain.allocateIntermediateDoubleBuffers(audioChannels, blockSize);
        }
    }

    /**
     * Sets a callback that is invoked whenever the effects chain is rebuilt
     * (e.g., when inserts are added, removed, reordered, or bypassed).
     *
     * <p>The {@link com.benesquivelmusic.daw.core.mixer.Mixer Mixer} uses this
     * to trigger delay compensation recalculation.</p>
     *
     * @param callback the callback to invoke, or {@code null} to clear
     */
    public void setOnEffectsChainChanged(Runnable callback) {
        this.onEffectsChainChanged = callback;
    }

    /**
     * Installs a {@link PluginInvocationSupervisor} that wraps each slot's
     * processor with a fault-catching adapter. Passing {@code null} removes
     * the supervisor (the chain then calls each processor directly, matching
     * pre-issue-552 behaviour). Triggers a chain rebuild.
     *
     * @param supervisor the supervisor to install, or {@code null}
     */
    public void setPluginSupervisor(PluginInvocationSupervisor supervisor) {
        this.pluginSupervisor = supervisor;
        rebuildEffectsChain();
    }

    // ── Insert effect slot management ───────────────────────────────────────

    /**
     * Returns the {@link EffectsChain} wired to this channel's insert slots.
     *
     * <p>The chain contains only the processors from non-bypassed insert slots,
     * in slot order. Use this chain in the audio processing pipeline.</p>
     *
     * @return the effects chain for this channel
     */
    public EffectsChain getEffectsChain() {
        return effectsChain;
    }

    /**
     * Adds an insert effect slot to the end of the insert chain.
     *
     * @param slot the insert slot to add
     * @throws IllegalStateException if the channel already has {@value #MAX_INSERT_SLOTS} inserts
     */
    public synchronized void addInsert(InsertSlot slot) {
        Objects.requireNonNull(slot, "slot must not be null");
        if (insertSlots.size() >= MAX_INSERT_SLOTS) {
            throw new IllegalStateException(
                    "cannot exceed " + MAX_INSERT_SLOTS + " insert slots");
        }
        insertSlots.add(slot);
        ownedSlots.add(slot);
        slot.attachOwner(this);
        rebuildEffectsChain();
    }

    /**
     * Inserts an effect slot at the specified index in the insert chain.
     *
     * @param index the insertion index
     * @param slot  the insert slot to add
     * @throws IllegalStateException if the channel already has {@value #MAX_INSERT_SLOTS} inserts
     */
    public synchronized void insertInsert(int index, InsertSlot slot) {
        Objects.requireNonNull(slot, "slot must not be null");
        if (insertSlots.size() >= MAX_INSERT_SLOTS) {
            throw new IllegalStateException(
                    "cannot exceed " + MAX_INSERT_SLOTS + " insert slots");
        }
        insertSlots.add(index, slot);
        ownedSlots.add(slot);
        slot.attachOwner(this);
        rebuildEffectsChain();
    }

    /**
     * Removes the insert slot at the specified index.
     *
     * @param index the index of the slot to remove
     * @return the removed insert slot
     */
    public synchronized InsertSlot removeInsert(int index) {
        InsertSlot removed = insertSlots.remove(index);
        removed.removedFromGraph();
        rebuildEffectsChain();
        return removed;
    }

    /**
     * Removes the specified insert slot.
     *
     * @param slot the insert slot to remove
     * @return {@code true} if the slot was removed
     */
    public synchronized boolean removeInsert(InsertSlot slot) {
        boolean removed = insertSlots.remove(slot);
        if (removed) {
            slot.removedFromGraph();
            rebuildEffectsChain();
        }
        return removed;
    }

    /**
     * Moves an insert slot from one position to another in the insert chain.
     *
     * @param fromIndex the current index of the slot to move
     * @param toIndex   the target index for the slot
     * @throws IndexOutOfBoundsException if either index is out of range
     */
    public synchronized void moveInsert(int fromIndex, int toIndex) {
        if (fromIndex < 0 || fromIndex >= insertSlots.size()) {
            throw new IndexOutOfBoundsException("fromIndex out of range: " + fromIndex);
        }
        if (toIndex < 0 || toIndex >= insertSlots.size()) {
            throw new IndexOutOfBoundsException("toIndex out of range: " + toIndex);
        }
        if (fromIndex == toIndex) {
            return;
        }
        InsertSlot slot = insertSlots.remove(fromIndex);
        insertSlots.add(toIndex, slot);
        rebuildEffectsChain();
    }

    /**
     * Sets the bypass state of the insert slot at the specified index and
     * updates the effects chain accordingly.
     *
     * <p>A bypass leaves a fault as it is. On a channel with a plugin
     * supervisor every un-bypass goes through
     * {@link PluginInvocationSupervisor#reenable(InsertSlot)}, which tells in
     * one atomic step whether the slot is faulted: a faulted slot, including
     * one a fault reaches in the instant of the un-bypass, has its plugin
     * reset first, and stays bypassed if its reset throws. The rack's toggle,
     * an editor's bypass and the undo of a bypass edit all come here, so a
     * faulted plugin has one recovery path (story 340, rulings R4c and R14).
     * On a channel with no supervisor (tests and headless tools) an un-bypass
     * clears a fault with no reset (decision M4).</p>
     *
     * @param index    the index of the insert slot
     * @param bypassed {@code true} to bypass the insert
     */
    public synchronized void setInsertBypassed(int index, boolean bypassed) {
        InsertSlot slot = insertSlots.get(index);
        if (bypassed) {
            slot.setBypassed(true);
            rebuildEffectsChain();
            return;
        }
        PluginInvocationSupervisor supervisor = pluginSupervisor;
        if (supervisor != null) {
            supervisor.reenable(slot);
            return;
        }
        if (!slot.unbypassUnlessFaulted()) {
            slot.clearFaultAfterReset();
        }
        rebuildEffectsChain();
    }

    /**
     * Returns an unmodifiable view of the insert slots on this channel.
     *
     * @return the list of insert slots
     */
    public List<InsertSlot> getInsertSlots() {
        return insertSnapshot;
    }

    @RealTimeSafe
    public void drainInsertParameters() {
        effectsChain.enterRender();
        try {
            if (effectsChain.isRetired()) return;
            List<InsertSlot> slots = insertSnapshot;
            for (int i = 0; i < slots.size(); i++) {
                slots.get(i).drainParametersToAudio();
            }
        } finally {
            effectsChain.leaveRender();
        }
    }

    /** Called by the offline renderer before it captures delay compensation. */
    public void prepareInsertParametersForOfflineRendering() {
        effectsChain.enterRender();
        try {
            if (effectsChain.isRetired()) return;
            for (InsertSlot slot : insertSnapshot) {
                slot.prepareParametersForOfflineRendering();
            }
        } finally {
            effectsChain.leaveRender();
        }
    }

    public boolean hasInstrumentInsert() {
        List<InsertSlot> slots = insertSnapshot;
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).isInstrument()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Project shutdown retires processors; rack view refresh never owns this operation.
     *
     * <p>Every slot is disposed, whatever another slot's plugin throws as it
     * is disposed — a checked exception it does not declare, a
     * {@link StackOverflowError}, one exception instance the plugins of two
     * slots both throw, even the virtual machine's own error, which waits
     * until every slot is disposed (story 334, findings FX2-5 and FX2-7, and
     * the final review's NIT-1). The returned future then fails with the first
     * failure, the others suppressed into it; the virtual machine's own error
     * comes first ({@link PluginResolution.FailedToLoad#isFatal}).</p>
     *
     * @return completes once every slot is disposed
     */
    public synchronized java.util.concurrent.CompletableFuture<Void> disposeInsertsWhenQuiescent() {
        List<InsertSlot> retired = List.copyOf(ownedSlots);
        ownedSlots.clear();
        insertSlots.clear();
        insertSnapshot = List.of();
        return effectsChain.retireAll(() -> {
            Throwable failure = null;
            for (InsertSlot slot : retired) {
                try {
                    slot.disposeAfterQuiescence();
                } catch (Throwable failed) {
                    failure = withFailure(failure, failed);
                }
            }
            switch (failure) {
                case null -> { }
                case RuntimeException unchecked -> throw unchecked;
                case Error error -> throw error;
                default -> throw new IllegalStateException("A plugin failed while its insert was disposed", failure);
            }
        });
    }

    /**
     * {@code failed} added to {@code failure}, the first so far: the virtual
     * machine's own error leads. The same instance thrown again — a plugin's
     * shared exception, thrown by two of its slots — is kept once, never
     * suppressed into itself, which {@link Throwable#addSuppressed} refuses by
     * throwing (story 334, the final review's NIT-1).
     */
    private static Throwable withFailure(Throwable failure, Throwable failed) {
        if (failure == null || failed == failure) {
            return failed;
        }
        if (PluginResolution.FailedToLoad.isFatal(failed) && !PluginResolution.FailedToLoad.isFatal(failure)) {
            failed.addSuppressed(failure);
            return failed;
        }
        failure.addSuppressed(failed);
        return failure;
    }

    /**
     * Returns the insert slot at the specified index.
     *
     * @param index the slot index
     * @return the insert slot
     */
    public InsertSlot getInsertSlot(int index) {
        return insertSlots.get(index);
    }

    /**
     * Returns the number of occupied insert slots.
     *
     * @return the insert count
     */
    public int getInsertCount() {
        return insertSlots.size();
    }

    /**
     * Rebuilds the internal {@link EffectsChain} from the current insert slots.
     *
     * <p>Only non-bypassed slots contribute their processors to the chain.
     * This method is called automatically by all insert-mutating methods.
     * Each processor is tagged with its {@link InsertSlot} so the chain's
     * tapped {@code process} overload can publish the slot's
     * {@code INSERT_IO} meter frames (story 318) — through the supervised
     * wrapper, which is what actually runs.</p>
     *
     * <p>The new chain is handed to {@link EffectsChain#replaceAll(List, List)}
     * as ONE publication. A drain-then-refill loop would publish every
     * intermediate chain to the render thread — including the empty one, so a
     * bypass toggle or a reorder could drop a block's inserts entirely.</p>
     *
     * <p>Story 322 — ends by signalling {@link ChangeKind#INSERTS} (after the
     * snapshot is published and the delay-compensation callback has run) so a
     * view-model can rebuild its insert facts from {@link #getInsertSlots()}.
     * The signal is fired while the channel monitor is held, matching the
     * existing shape of every insert-mutating entry point; observers must do
     * only lock-free, non-blocking work (see {@link #addChangeListener}).</p>
     */
    private synchronized void rebuildEffectsChain() {
        List<AudioProcessor> rebuilt = new ArrayList<>(insertSlots.size());
        List<Object> rebuiltTags = new ArrayList<>(insertSlots.size());
        for (InsertSlot slot : insertSlots) {
            slot.attachSupervisor(pluginSupervisor);
            if (!slot.isBypassed()) {
                AudioProcessor processor = slot.getProcessor();
                if (pluginSupervisor != null) {
                    processor = pluginSupervisor.supervise(slot, processor);
                }
                rebuilt.add(processor);
                rebuiltTags.add(slot);
            }
        }
        // The chain grows its own pre-allocated scratch inside that same
        // publication (it remembers the dimensions prepareEffectsChain gave
        // it), so there is no allocate-after-publish window here.
        effectsChain.replaceAll(rebuilt, rebuiltTags);
        insertSnapshot = List.copyOf(insertSlots);
        Runnable callback = onEffectsChainChanged;
        if (callback != null) {
            callback.run();
        }
        notifyChange(ChangeKind.INSERTS);
    }

    synchronized void refreshInsertChain() { rebuildEffectsChain(); }

    // ── Toolkit-neutral change notification ────────────────────────────────

    /**
     * Registers a toolkit-neutral change observer that is invoked
     * <strong>after</strong> each channel field mutation completes, carrying the
     * {@link ChangeKind} tag of the slice that changed.
     *
     * <p>Because the callback fires post-mutation, an observer that re-reads the
     * channel inside its callback always sees the new value (Control
     * Synchronization Design Book §3.2). The observer must do only lock-free,
     * non-blocking work — the sanctioned sink is the view-model's lock-free,
     * single-reader buffer (§4.1, §4.6).</p>
     *
     * @param listener the observer to register; must not be {@code null}
     * @return a removal token; run it to unregister the observer (mirrors the
     *         {@code DockManager.addListener} convention)
     * @throws NullPointerException if {@code listener} is {@code null}
     */
    public Runnable addChangeListener(Consumer<ChangeKind> listener) {
        return changes.add(listener);
    }

    /**
     * Removes a previously {@linkplain #addChangeListener(Consumer) registered}
     * observer. Equivalent to running the token returned by
     * {@code addChangeListener}. Safe to call with an unregistered listener
     * (no-op).
     *
     * @param listener the observer to remove; must not be {@code null}
     * @throws NullPointerException if {@code listener} is {@code null}
     */
    public void removeChangeListener(Consumer<ChangeKind> listener) {
        changes.remove(listener);
    }

    /** Notifies registered observers of a change — delegates to {@link ChangeNotifier#fire}. */
    private void notifyChange(ChangeKind kind) {
        changes.fire(kind);
    }
}
