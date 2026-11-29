package com.benesquivelmusic.daw.core.plugin;

import com.benesquivelmusic.daw.core.mixer.InsertLocation;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;

import java.util.Objects;

/**
 * A faulted insert's plugin was reset and is back in its channel's chain:
 * published by {@link PluginInvocationSupervisor#reenable(InsertSlot)} after
 * the rebuild that put the slot back.
 *
 * @param slot     the re-enabled insert
 * @param location where it sits, when it was re-enabled
 */
public record PluginReenabled(InsertSlot slot, InsertLocation location) {

    public PluginReenabled {
        Objects.requireNonNull(slot, "slot must not be null");
        Objects.requireNonNull(location, "location must not be null");
    }
}
