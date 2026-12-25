// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Arrays;

/** Which stop_area relations the mapper wants in an area. */
public enum StopAreaStyle {
    /** None at all. */
    NONE("none"),
    /** Only where the distance between a stop_position and a platform could pair the wrong ones. */
    WHERE_UNCLEAR("where_unclear"),
    /** One for each direction of travel. */
    PER_DIRECTION("per_direction"),
    /** One for each direction of travel, and a stop_area_group that holds those of one name. */
    GROUPED("grouped"),
    /** One that holds the stops of both directions. */
    TOGETHER("together");

    private final String key;

    StopAreaStyle(String key) {
        this.key = key;
    }

    /** Returns how the choice is written in the settings. */
    public String key() {
        return key;
    }

    /**
     * Returns the choice that is written so in the settings.
     * @param key the value in the settings
     * @return the choice; null if none was made
     */
    public static StopAreaStyle fromKey(String key) {
        return Arrays.stream(values()).filter(s -> s.key.equals(key)).findFirst().orElse(null);
    }

    /** Returns whether every stop gets a stop_area, so that one without it lacks something. */
    public boolean isForAllStops() {
        return this == PER_DIRECTION || this == GROUPED || this == TOGETHER;
    }

    /** Returns what this choice means, for the user. */
    public String describe() {
        return switch (this) {
            case NONE -> tr("no stop areas");
            case WHERE_UNCLEAR -> tr("stop areas only where a stop position and a platform could be paired wrongly");
            case PER_DIRECTION -> tr("a stop area for each direction of travel");
            case GROUPED -> tr("a stop area for each direction of travel, and a group that holds them");
            case TOGETHER -> tr("one stop area for both directions of travel");
        };
    }
}
