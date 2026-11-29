package com.benesquivelmusic.daw.core.mixer;

import java.util.Objects;

/**
 * An insert's plugin failed during an offline render of its channel's chain
 * (a freeze): whatever the processor, or the parameter application that
 * prepares it, threw. The render fails, and the live session is untouched —
 * the slot is not bypassed, nothing is counted and no fault is reported
 * (story 340, ruling R5).
 */
public final class InsertRenderException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient InsertSlot slot;

    /**
     * @param slot  the insert whose plugin failed
     * @param cause what the plugin's code threw
     */
    public InsertRenderException(InsertSlot slot, Throwable cause) {
        // A fixed message: the cause's own text is the plugin's code, read only where it is shown.
        super("The insert " + Objects.requireNonNull(slot, "slot must not be null").getName()
                + " failed in an offline render", Objects.requireNonNull(cause, "cause must not be null"));
        this.slot = slot;
    }

    /**
     * The insert whose plugin failed.
     *
     * @return the slot
     */
    public InsertSlot slot() {
        return slot;
    }
}
