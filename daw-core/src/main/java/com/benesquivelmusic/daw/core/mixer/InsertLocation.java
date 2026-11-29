package com.benesquivelmusic.daw.core.mixer;

import java.util.Objects;

/**
 * Where an insert sits, as the project names it: the slot's name, its
 * channel's name and its 1-based position among all the channel's inserts,
 * bypassed ones included. Every text that names an insert after a fault, a
 * re-enable or a failed render builds the name from {@link #label()} (story
 * 340, rulings R3 and R12b).
 *
 * @param slotName     the slot's name, untruncated
 * @param channelName  the channel's name, blank when the channel has none;
 *                     {@code null} when the insert is in no channel
 * @param insertNumber the insert's 1-based position on its channel; 0 when it
 *                     is in no channel
 */
public record InsertLocation(String slotName, String channelName, int insertNumber) {

    public InsertLocation {
        Objects.requireNonNull(slotName, "slotName must not be null");
        if (channelName != null && insertNumber < 1) {
            throw new IllegalArgumentException("insertNumber must be positive on a channel: " + insertNumber);
        }
        if (channelName == null && insertNumber != 0) {
            throw new IllegalArgumentException("an insert in no channel has no position: " + insertNumber);
        }
    }

    /**
     * An insert in no channel: a removed insert, or one of a retired project.
     *
     * @param slotName the slot's name
     * @return the location, with no position
     */
    public static InsertLocation unplaced(String slotName) {
        return new InsertLocation(slotName, null, 0);
    }

    /**
     * Whether the insert is on a channel.
     *
     * @return {@code true} when {@link #position()} names a position
     */
    public boolean hasPosition() {
        return channelName != null;
    }

    /**
     * The insert's position as the project shows it: {@code "<channel> / Insert <n>"},
     * or {@code "Insert <n>"} when the channel's name is blank.
     *
     * @return the position, or an empty string when the insert is in no channel
     */
    public String position() {
        if (channelName == null) {
            return "";
        }
        return channelName.isBlank()
                ? "Insert " + insertNumber
                : channelName + " / Insert " + insertNumber;
    }

    /**
     * The insert named for the person at the desk: {@code "<slot> (<channel> / Insert <n>)"},
     * {@code "<slot> (Insert <n>)"} when the channel's name is blank, and the
     * slot's name alone when the insert is in no channel.
     *
     * @return the label
     */
    public String label() {
        return hasPosition() ? slotName + " (" + position() + ")" : slotName;
    }

    /**
     * This location under another name: an editor's fault names the editor,
     * at its slot's position.
     *
     * @param name the name to show
     * @return the location with {@code name} as its slot name
     */
    public InsertLocation named(String name) {
        return new InsertLocation(name, channelName, insertNumber);
    }
}
