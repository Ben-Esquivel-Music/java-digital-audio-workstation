package com.benesquivelmusic.daw.app.ui;

/**
 * The snap settings a drag over the arrangement reads when the pointer
 * moves: a clip drag and a file drop snap their beat with the same
 * function, so the beat a drag shows is the beat its drop lands at.
 *
 * @param enabled     whether snap-to-grid is on
 * @param resolution  the grid; read only when {@code enabled}, may be
 *                    {@code null} otherwise
 * @param beatsPerBar beats per bar
 */
record DragSnap(boolean enabled, GridResolution resolution, int beatsPerBar) {

    /** The beat a drag at {@code beat} lands at: on the grid when snap is on, never below 0. */
    double snap(double beat) {
        return Math.max(0.0, SnapQuantizer.snapIfEnabled(beat, enabled, resolution, beatsPerBar));
    }

    /** The grid's name for the snap line ("1/4"), or empty when snap is off. */
    String label() {
        return enabled ? resolution.displayName() : "";
    }
}
