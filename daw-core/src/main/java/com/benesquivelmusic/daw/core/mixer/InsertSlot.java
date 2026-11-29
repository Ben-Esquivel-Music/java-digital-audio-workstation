package com.benesquivelmusic.daw.core.mixer;

import com.benesquivelmusic.daw.core.plugin.PluginCapabilities;
import com.benesquivelmusic.daw.core.plugin.PluginCapabilityIntrospector;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;
import com.benesquivelmusic.daw.sdk.annotation.RealTimeSafe;
import com.benesquivelmusic.daw.sdk.editor.PluginParameterStore;
import com.benesquivelmusic.daw.sdk.plugin.PluginContext;
import com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor;
import com.benesquivelmusic.daw.sdk.plugin.PluginParameter;
import com.benesquivelmusic.daw.sdk.plugin.PluginType;

import java.util.Objects;
import java.util.UUID;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Represents a single insert effect slot on a mixer channel strip.
 *
 * <p>Each slot holds a reference to an {@link AudioProcessor}, a display name
 * identifying the loaded effect, and an independent bypass flag. When bypassed,
 * the slot's processor is excluded from the channel's processing chain.</p>
 *
 * <p>For dynamics processors that implement
 * {@link com.benesquivelmusic.daw.sdk.audio.SidechainAwareProcessor}, a
 * sidechain source can be configured to route another mixer channel's audio
 * as the detection input.</p>
 */
public final class InsertSlot {

    private final UUID pluginInstanceId = UUID.randomUUID();
    private final String name;
    private final AudioProcessor processor;
    private final InsertEffectType effectType;
    private final DawPlugin plugin;
    private final PluginCapabilities capabilities;
    private final DawPlugin editorPlugin;
    private record ParameterBinding(PluginParameterStore store, PluginParameterStore.IndexConsumer sink) { }
    private volatile ParameterBinding parameterBinding;
    private final ReflectiveParameterRegistry.AudioParameterSetter parameterSetter;
    private boolean editorParametersFinalized;
    private Runnable disposal;
    private boolean disposed;
    private MixerChannel owner;
    private final boolean instrument;
    private com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor supervisor;
    /** Not bypassed, bypassed, or bypassed by a fault and not re-enabled since. */
    private enum BypassState { ACTIVE, BYPASSED, FAULTED }
    /**
     * Bypass and fault in one word, read without a lock, and every write is
     * one atomic operation: the audio thread's fault an exchange, every other
     * transition a compare-and-set from the one state it leaves. A bypass or
     * an un-bypass that races a fault never erases it, and the audio thread
     * calls no code of a faulted slot's plugin (story 340, ruling R12a and
     * decision M5).
     */
    private final AtomicReference<BypassState> bypassState = new AtomicReference<>(BypassState.ACTIVE);
    private volatile boolean expensive;
    private volatile MixerChannel sidechainSource;
    /** Why the slot is offline and what its file saved; {@code null} for a working slot. */
    private final OfflineInsert offline;
    /** The plugin state the slot last loaded or saved (story 334, studio ruling E10.2); never {@code null}. */
    private volatile byte[] lastPluginState = new byte[0];

    /**
     * Creates a new insert slot with the specified name and processor.
     *
     * @param name      the display name of the effect (e.g., "Compressor")
     * @param processor the audio processor for this slot
     */
    public InsertSlot(String name, AudioProcessor processor) {
        this(name, processor, null, null);
    }

    /**
     * Creates a new insert slot with the specified name, processor, and effect type.
     *
     * @param name       the display name of the effect (e.g., "Compressor")
     * @param processor  the audio processor for this slot
     * @param effectType the built-in effect type, or {@code null}
     */
    public InsertSlot(String name, AudioProcessor processor, InsertEffectType effectType) {
        this(name, processor, effectType, null);
    }

    /**
     * Creates a new insert slot associated with a {@link DawPlugin}.
     *
     * <p>The plugin reference is optional — it is retained so the host can
     * route plugin-parameter automation values back to the plugin via
     * {@link DawPlugin#setAutomatableParameter(int, double)} during playback.
     * Slots created without a plugin (built-in DSP processors, legacy code
     * paths) pass {@code null}.</p>
     *
     * @param name       the display name of the effect
     * @param processor  the audio processor for this slot
     * @param effectType the built-in effect type, or {@code null}
     * @param plugin     the source plugin, or {@code null}
     */
    public InsertSlot(String name, AudioProcessor processor,
                      InsertEffectType effectType, DawPlugin plugin) {
        this(name, processor, effectType, plugin, null);
    }

    /**
     * Creates an offline insert slot (story 334; Persistence Integrity book
     * §4.5): an insert a project open could not load, kept at its chain
     * position. Its processor is a {@link PassThroughProcessor} whose output
     * equals its input at zero latency, whatever its bypass flag (studio
     * ruling E1); it holds no plugin, so it is never an instrument and offers
     * no sidechain input; and it carries the element its file saved, which
     * the next save writes back.
     *
     * @param name     the name the slot shows: the saved {@code name}, or the
     *                 saved identity when there is none
     * @param channels the project's channel count
     * @param offline  why the slot is offline and what its file saved
     * @return the slot, not bypassed and not flagged expensive
     */
    public static InsertSlot ofOffline(String name, int channels, OfflineInsert offline) {
        return new InsertSlot(name, new PassThroughProcessor(channels), null, null,
                Objects.requireNonNull(offline, "offline must not be null"));
    }

    private InsertSlot(String name, AudioProcessor processor,
                       InsertEffectType effectType, DawPlugin plugin, OfflineInsert offline) {
        this.offline = offline;
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.processor = Objects.requireNonNull(processor, "processor must not be null");
        if (processor instanceof com.benesquivelmusic.daw.core.dsp.PreparedParameterProcessor prepared) {
            prepared.enableRealtimeParameterPreparation();
        }
        this.effectType = effectType;
        this.plugin = plugin != null ? plugin : processor instanceof DawPlugin dawPlugin ? dawPlugin : null;
        this.instrument = this.plugin != null && this.plugin.getDescriptor().type() == PluginType.INSTRUMENT;
        this.capabilities = PluginCapabilityIntrospector.capabilitiesOf(processor);
        this.editorPlugin = this.plugin != null ? this.plugin : new ProcessorPlugin();
        var parameterStore = new PluginParameterStore(editorPlugin.getParameters());
        var reflected = ReflectiveParameterRegistry.getParameterValues(processor);
        boolean pluginSetter = hasParameterSetter(this.plugin);
        parameterSetter = pluginSetter ? this.plugin::setAutomatableParameter
                : this.plugin instanceof com.benesquivelmusic.daw.sdk.plugin.ExternalPluginHost external
                ? external::setParameterValue : ReflectiveParameterRegistry.createAudioParameterSetter(processor);
        for (int i = 0; i < parameterStore.parameterCount(); i++) {
            Double value = reflected.get(parameterStore.parameterIdAt(i));
            if (value != null && !pluginSetter) {
                parameterStore.writeFromAudio(i, value);
            } else if (this.plugin instanceof com.benesquivelmusic.daw.sdk.plugin.ExternalPluginHost external) {
                parameterStore.writeFromAudio(i, external.getParameterValue(parameterStore.parameterIdAt(i)));
            }
        }
        parameterBinding = bindParameters(parameterStore);
        // Story 129 (UI): mark long-tail / oversampled / convolution
        // built-in DSP "expensive" by default so the BypassExpensive
        // degradation policy has sensible candidates without the user
        // having to flag each insert manually. Conservative dynamics
        // (compressor, gate, EQ) default to false and stay engaged.
        this.expensive = isExpensiveByDefault(effectType);
    }

    private static boolean hasParameterSetter(DawPlugin plugin) {
        if (plugin == null) {
            return false;
        }
        try {
            return plugin.getClass().getMethod("setAutomatableParameter", int.class, double.class)
                    .getDeclaringClass() != DawPlugin.class;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private ParameterBinding bindParameters(PluginParameterStore store) {
        return new ParameterBinding(store,
                index -> parameterSetter.set(store.parameterIdAt(index), store.value(index)));
    }

    /**
     * Finalizes metadata from an FX-thread Declarative factory before its controls bind.
     * The first factory may refine the plugin's initial descriptors. Matching values,
     * including pending UI changes, survive that refinement. The same finalized store
     * then survives every close and reload; rendering captures store and sink together.
     */
    public synchronized void prepareEditorParameters(List<PluginParameter> parameters) {
        Objects.requireNonNull(parameters, "parameters must not be null");
        if (editorParametersFinalized || parameters.isEmpty()) { return; }
        PluginParameterStore current = parameterBinding.store();
        boolean same = current.parameterCount() == parameters.size();
        for (int index = 0; same && index < parameters.size(); index++) {
            same = current.parameter(index).equals(parameters.get(index));
        }
        if (!same) {
            var prepared = new PluginParameterStore(parameters);
            for (int index = 0; index < prepared.parameterCount(); index++) {
                for (int previousIndex = 0; previousIndex < current.parameterCount(); previousIndex++) {
                    if (current.parameterIdAt(previousIndex) == prepared.parameterIdAt(index)) {
                        prepared.writeFromUi(index, current.value(previousIndex));
                        break;
                    }
                }
            }
            parameterBinding = bindParameters(prepared);
        }
        editorParametersFinalized = true;
    }

    /** The editor always describes this slot's live processor. */
    public DawPlugin getEditorPlugin() {
        return editorPlugin;
    }

    /** Slot lifetime state: closing a window never drops pending parameter writes. */
    public PluginParameterStore getParameterStore() {
        return parameterBinding.store();
    }

    /** Captures persistent id-keyed state, including editor changes awaiting a render callback. */
    public java.util.Map<Integer, Double> snapshotParameterValues() {
        var pending = getParameterStore().snapshotPendingUiValues();
        var values = new java.util.LinkedHashMap<>(
                effectType == null ? ReflectiveParameterRegistry.getParameterValues(processor)
                        : InsertEffectFactory.getParameterValues(effectType, processor));
        values.putAll(pending);
        return values;
    }

    /**
     * Applies {@code value} to the parameter {@code parameterId} now, on the
     * calling thread, through the setter the audio thread drains to, and
     * records it in the {@linkplain #getParameterStore() parameter store} as
     * the value in force, with nothing pending for the audio thread. For a
     * project reader building a slot no audio thread renders yet (story 334,
     * studio ruling G3): a reopened plugin then holds its saved values before
     * its first processed block, and a value its setter refuses is found at
     * the open instead of faulting the slot during playback. Pass a value
     * inside the parameter's range.
     *
     * @param parameterId the parameter's id in the store
     * @param value       the value to apply
     * @throws IllegalArgumentException when the store has no parameter with
     *                                  that id, or when the setter refuses the
     *                                  value — the store then keeps the value
     *                                  it held
     */
    public void applyParameterNow(int parameterId, double value) {
        PluginParameterStore store = getParameterStore();
        int index = store.indexOf(parameterId);
        parameterSetter.set(parameterId, value);
        store.writeFromAudio(index, value);
    }

    /**
     * Why this slot is offline and what its project file saved, for an insert
     * a project open could not load ({@link #ofOffline}); empty for a working
     * slot. The one way daw-core and the application tell an offline insert
     * apart (story 334).
     *
     * @return the offline insert, or empty
     */
    public Optional<OfflineInsert> offline() {
        return Optional.ofNullable(offline);
    }

    /**
     * Records the plugin state this slot last loaded or saved — a CLAP
     * plugin's state blob — so that a save whose plugin fails to return its
     * state writes this one instead of none (story 334, studio ruling E10.2).
     *
     * @param state the state, copied
     */
    public void rememberPluginState(byte[] state) {
        lastPluginState = Objects.requireNonNull(state, "state must not be null").clone();
    }

    /**
     * The plugin state this slot last loaded or saved ({@link #rememberPluginState}).
     *
     * @return a copy of the state; empty when none was loaded or saved
     */
    public byte[] lastPluginState() {
        return lastPluginState.clone();
    }

    /**
     * Applies the parameter writes pending in the {@linkplain #getParameterStore()
     * store} to the plugin, on the audio thread. A faulted slot's plugin is not
     * called: its pending writes stay in the store until a re-enable (story
     * 340, ruling R12a). Whatever the plugin throws faults the slot.
     */
    @RealTimeSafe
    public void drainParametersToAudio() {
        if (isFaulted()) { return; }
        try {
            applyPendingParameters();
        } catch (Throwable failure) {
            com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor current = supervisor;
            if (current != null) {
                current.reportAudioFault(this, failure);
            } else {
                markFaulted();
            }
        }
    }

    private void applyPendingParameters() {
        ParameterBinding binding = parameterBinding;
        binding.store().drainToAudio(binding.sink());
        if (processor instanceof com.benesquivelmusic.daw.core.dsp.PreparedParameterProcessor prepared) {
            prepared.applyPreparedParameters();
        }
    }

    /**
     * Faults this slot after a fault in its plugin's code, whether it was
     * active or bypassed, in one atomic exchange: no bypass edit made at the
     * same instant can undo it, and only {@link #clearFaultAfterReset()}
     * clears it. Callable on the audio thread; allocates nothing and takes no
     * lock.
     *
     * @return {@code true} when this call faulted the slot, {@code false} when
     *         it was already faulted — one fault is reported once
     */
    @RealTimeSafe
    public boolean markFaulted() {
        if (bypassState.getAndSet(BypassState.FAULTED) == BypassState.FAULTED) {
            return false;
        }
        notifyMetronome(true);
        return true;
    }

    /**
     * Whether a fault bypassed this slot and it has not been re-enabled since.
     *
     * @return {@code true} while the slot is faulted; it is then also bypassed
     */
    public boolean isFaulted() {
        return bypassState.get() == BypassState.FAULTED;
    }

    /**
     * Where this slot sits now: its channel and its 1-based position among all
     * the channel's inserts, or no position when it is in no channel.
     *
     * @return the location
     */
    public InsertLocation location() {
        MixerChannel channel = owner;
        if (channel != null) {
            int index = channel.getInsertSlots().indexOf(this);
            if (index >= 0) {
                String channelName = channel.getName();
                return new InsertLocation(name, channelName == null ? "" : channelName, index + 1);
            }
        }
        return InsertLocation.unplaced(name);
    }

    public boolean isInstrument() {
        return instrument;
    }

    /**
     * Resolves pending controls and expensive DSP state before offline
     * rendering begins. A faulted slot is skipped. What the plugin throws
     * fails the render and leaves the live slot as it is (story 340, ruling R5).
     *
     * @throws InsertRenderException when the plugin throws
     */
    public void prepareParametersForOfflineRendering() {
        if (isFaulted()) {
            return;
        }
        try {
            applyPendingParameters();
            if (processor instanceof com.benesquivelmusic.daw.core.dsp.PreparedParameterProcessor prepared) {
                prepared.awaitParameterPreparation();
            }
        } catch (Throwable failure) {
            throw new InsertRenderException(this, failure);
        }
    }

    /** Transfers resource ownership (including a plugin loader) to this graph slot. */
    public synchronized void setDisposal(Runnable disposal) {
        if (disposed) {
            throw new IllegalStateException("Insert slot has been disposed");
        }
        this.disposal = Objects.requireNonNull(disposal);
    }

    void attachOwner(MixerChannel channel) {
        owner = channel;
        notifyMetronome(isBypassed());
    }

    void attachSupervisor(com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor supervisor) {
        this.supervisor = supervisor;
    }

    void removedFromGraph() {
        if (plugin instanceof com.benesquivelmusic.daw.core.plugin.MetronomePlugin metronome
                && metronome.getMetronome() != null) {
            metronome.getMetronome().releasePluginBypass(this);
        }
    }

    /** Off-audio-thread eviction/reenable publication for the exact owning channel. */
    public void rebuildOwningChain() {
        MixerChannel channel = owner;
        if (channel != null) { channel.refreshInsertChain(); }
    }

    public boolean isInGraph() {
        MixerChannel channel = owner;
        return channel != null && channel.getInsertSlots().contains(this);
    }

    /** Called only after the owning channel has quiesced every old render. */
    public synchronized void disposeAfterQuiescence() {
        if (disposed) {
            return;
        }
        disposed = true;
        removedFromGraph();
        if (processor instanceof com.benesquivelmusic.daw.core.dsp.PreparedParameterProcessor prepared) {
            prepared.closeParameterPreparation();
        }
        if (disposal != null) {
            disposal.run();
        } else if (plugin != null) {
            plugin.dispose();
        } else if (processor instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("Failed to close insert " + name, e);
            }
        }
    }

    private final class ProcessorPlugin implements DawPlugin {
        private final PluginDescriptor descriptor = new PluginDescriptor(
                "processor." + processor.getClass().getName(), name, "1.0", "DAW", PluginType.EFFECT);

        @Override public PluginDescriptor getDescriptor() { return descriptor; }
        @Override public void initialize(PluginContext context) { }
        @Override public void activate() { }
        @Override public void deactivate() { }
        @Override public void dispose() { }
        @Override public Optional<AudioProcessor> asAudioProcessor() { return Optional.of(processor); }
        @Override public List<PluginParameter> getParameters() {
            return ReflectiveParameterRegistry.getParameterDescriptors(processor.getClass());
        }
    }

    private static boolean isExpensiveByDefault(InsertEffectType type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case CONVOLUTION_REVERB,
                 REVERB,
                 SPRING_REVERB,
                 VELVET_NOISE_REVERB,
                 ANALOG_DISTORTION,
                 WAVESHAPER,
                 PITCH_SHIFT,
                 TIME_STRETCH,
                 LESLIE -> true;
            default -> false;
        };
    }

    /**
     * Returns the stable, per-instance plugin id used by the typed
     * {@code PluginEvent} hierarchy (story 283). Each {@code InsertSlot}
     * instance has its own freshly-generated {@link UUID}; insert /
     * remove / bypass actions publish events carrying this id so
     * subscribers can locate the affected slot in the project model.
     *
     * @return the plugin instance id (never {@code null})
     */
    public UUID getPluginInstanceId() {
        return pluginInstanceId;
    }

    /**
     * Returns the display name of the effect in this slot.
     *
     * @return the effect name
     */
    public String getName() {
        return name;
    }

    /**
     * Returns the audio processor loaded in this slot.
     *
     * @return the audio processor
     */
    public AudioProcessor getProcessor() {
        return processor;
    }

    /**
     * Returns the built-in effect type for this slot, or {@code null} if the
     * slot was created without a type (e.g., for CLAP/external plugins or
     * legacy code that uses the two-argument constructor).
     *
     * @return the effect type, or {@code null}
     */
    public InsertEffectType getEffectType() {
        return effectType;
    }

    /**
     * Returns the {@link DawPlugin} that produced this slot, or {@code null}
     * if the slot was created directly from a raw {@link AudioProcessor}
     * (built-in DSP, an {@linkplain #offline() offline} insert, legacy code).
     * A first-party, external JAR or CLAP plugin's slot holds its plugin.
     *
     * <p>The host uses the plugin reference to route plugin-parameter
     * automation values from {@link com.benesquivelmusic.daw.core.automation.AutomationData
     * AutomationData} back to {@link DawPlugin#setAutomatableParameter(int, double)}
     * during playback.</p>
     *
     * @return the originating plugin, or {@code null}
     */
    public DawPlugin getPlugin() {
        return plugin;
    }

    /**
     * Returns the reflectively-discovered {@link PluginCapabilities} of the
     * processor loaded in this slot.
     *
     * <p>UI components (mixer channel strips, insert rack, generic parameter
     * editor) should query this record instead of performing {@code instanceof}
     * checks against specific capability interfaces. The value is computed once
     * when the slot is constructed and cached per processor class by
     * {@link PluginCapabilityIntrospector}.</p>
     *
     * @return the capabilities of the slot's processor; never {@code null}
     */
    public PluginCapabilities getCapabilities() {
        return capabilities;
    }

    /**
     * Returns whether this insert slot is bypassed.
     *
     * @return {@code true} if bypassed
     */
    public boolean isBypassed() {
        return bypassState.get() != BypassState.ACTIVE;
    }

    /**
     * Sets the bypassed state of this insert slot.
     *
     * <p><strong>Note:</strong> When modifying bypass state, call
     * {@link MixerChannel#setInsertBypassed(int, boolean)} instead to ensure
     * the channel's effects chain is updated accordingly.</p>
     *
     * <p>Neither value clears a fault: a faulted slot stays faulted and
     * bypassed, and so does one a fault reaches while this call runs;
     * {@code false} is {@link #unbypassUnlessFaulted()}. A faulted slot's
     * plugin is re-enabled through
     * {@code PluginInvocationSupervisor.reenable(InsertSlot)}, which resets it
     * first.</p>
     *
     * @param bypassed {@code true} to bypass this slot
     */
    public void setBypassed(boolean bypassed) {
        if (bypassed) {
            bypassState.compareAndSet(BypassState.ACTIVE, BypassState.BYPASSED);
            notifyMetronome(isBypassed());
        } else {
            unbypassUnlessFaulted();
        }
    }

    /**
     * Un-bypasses this slot unless a fault bypassed it, in one atomic
     * transition from bypassed to active: a fault the audio thread stores
     * before it wins, and the slot stays faulted and bypassed; a fault stored
     * after it is a new fault. An active slot stays active.
     *
     * <p>Call {@link MixerChannel#setInsertBypassed(int, boolean)} instead to
     * update the channel's effects chain as well.</p>
     *
     * @return {@code false} when the slot is faulted and was not un-bypassed;
     *         {@code true} when it was un-bypassed or already active
     */
    public boolean unbypassUnlessFaulted() {
        BypassState previous = bypassState.compareAndExchange(BypassState.BYPASSED, BypassState.ACTIVE);
        notifyMetronome(isBypassed());
        return previous != BypassState.FAULTED;
    }

    /**
     * Clears this slot's fault and makes it active, in one atomic transition
     * from faulted. For the re-enable path only, after its plugin's reset
     * returned: {@code PluginInvocationSupervisor.reenable(InsertSlot)}. A
     * channel with no plugin supervisor also clears a fault this way, with no
     * reset, when it un-bypasses the slot (story 340, decision M4). A fault
     * the audio thread stores after it is a new fault.
     *
     * @return {@code true} when this call cleared the fault; {@code false}
     *         when the slot was not faulted, and nothing changed
     */
    public boolean clearFaultAfterReset() {
        boolean cleared = bypassState.compareAndSet(BypassState.FAULTED, BypassState.ACTIVE);
        notifyMetronome(isBypassed());
        return cleared;
    }

    private void notifyMetronome(boolean bypassed) {
        if (plugin instanceof com.benesquivelmusic.daw.core.plugin.MetronomePlugin metronome
                && metronome.getMetronome() != null) {
            metronome.getMetronome().setPluginBypassed(this, bypassed);
        }
    }

    /**
     * Returns whether this insert is flagged as "expensive" — i.e.
     * eligible for selective bypass when the channel's per-track CPU
     * budget triggers the
     * {@link com.benesquivelmusic.daw.sdk.audio.performance.DegradationPolicy.BypassExpensive}
     * policy (story 129 UI).
     *
     * <p>Inserts the user considers mandatory (limiters, de-essers,
     * vocal compression) are left at {@code false} so that the engine
     * never silently disables them under load.</p>
     *
     * @return {@code true} when the insert is flagged as expensive
     */
    public boolean isExpensive() {
        return expensive;
    }

    /**
     * Sets the "expensive" flag for this insert. See {@link #isExpensive()}.
     *
     * @param expensive {@code true} to mark the insert as eligible for
     *                  bypass under {@code BypassExpensive}
     */
    public void setExpensive(boolean expensive) {
        this.expensive = expensive;
    }

    /**
     * Returns the mixer channel configured as the sidechain source for this
     * insert, or {@code null} if no sidechain source is set (internal
     * detection).
     *
     * <p>Only meaningful when the slot's processor implements
     * {@link com.benesquivelmusic.daw.sdk.audio.SidechainAwareProcessor}.</p>
     *
     * @return the sidechain source channel, or {@code null}
     */
    public MixerChannel getSidechainSource() {
        return sidechainSource;
    }

    /**
     * Sets the mixer channel to use as the sidechain detection source.
     *
     * <p>Pass {@code null} to clear the sidechain source and revert to
     * internal detection. The change takes effect on the next audio
     * processing block.</p>
     *
     * @param source the sidechain source channel, or {@code null} to clear
     */
    public void setSidechainSource(MixerChannel source) {
        this.sidechainSource = source;
    }
}
