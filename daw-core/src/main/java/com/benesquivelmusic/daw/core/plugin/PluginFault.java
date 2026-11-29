package com.benesquivelmusic.daw.core.plugin;

import com.benesquivelmusic.daw.core.mixer.InsertLocation;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable record of a fault thrown by a plugin's code.
 *
 * <p>Published on the {@link PluginInvocationSupervisor} event stream: for an
 * audio fault after the drain thread has rebuilt the owning chain without the
 * bypassed slot, for a failed restart after the slot was left bypassed, and
 * for an editor fault, which bypasses nothing. It is also written to the
 * persistent fault log.</p>
 *
 * @param pluginId              stable identifier for the plugin: its
 *                              {@link com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor#id()},
 *                              else the slot's name, else the editor's name
 * @param exceptionClass        fully-qualified name of the thrown exception
 * @param message               exception message (may be {@code null}/empty)
 * @param stackTrace            formatted stack trace captured off the audio thread
 * @param clock                 timestamp at which the fault was detected
 * @param faultCountThisSession audio and restart faults recorded for this plugin id in
 *                              this session; never reset within it
 * @param slot                  the insert the fault came from; {@code null} for an
 *                              editor that has no slot
 * @param location              the insert's name and position when the drain thread
 *                              handled the fault; for an editor fault the editor's name
 *                              at its slot's position; never {@code null}
 * @param source                what raised the fault
 * @param fatal                 whether the thrown error is the virtual machine's own
 *                              ({@link PluginResolution.FailedToLoad#isFatal})
 */
public record PluginFault(
        String pluginId,
        String exceptionClass,
        String message,
        String stackTrace,
        Instant clock,
        int faultCountThisSession,
        InsertSlot slot,
        InsertLocation location,
        Source source,
        boolean fatal
) {

    /** What raised a {@link PluginFault}. */
    public enum Source {
        /** The plugin's audio code or parameter callbacks on the audio thread: the slot was bypassed. */
        AUDIO,
        /** The plugin's reset as it was re-enabled: the slot stays bypassed. */
        RESTART,
        /** The plugin's editor: the audio side is not affected. */
        EDITOR
    }

    public PluginFault {
        Objects.requireNonNull(location, "location must not be null");
        Objects.requireNonNull(source, "source must not be null");
    }
}
