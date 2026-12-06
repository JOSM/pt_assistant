// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Arrays;

/**
 * Coloring strategies for way segments in {@link PTViewMode#RAINBOW_STOPS}.
 */
public enum RainbowSegmentStyle {
    OPPOSITE_TO_STOPS("opposite_stops", marktr("Opposite/contrasting to stops")),
    ALTERNATING("alternating", marktr("Alternating segment colors"));

    private final String key;
    private final String labelKey;

    RainbowSegmentStyle(String key, String labelKey) {
        this.key = key;
        this.labelKey = labelKey;
    }

    public String getKey() {
        return key;
    }

    public String getLabelKey() {
        return labelKey;
    }

    @Override
    public String toString() {
        return tr(labelKey);
    }

    public static RainbowSegmentStyle fromKey(String key) {
        if (key == null) {
            return OPPOSITE_TO_STOPS;
        }
        return Arrays.stream(values())
            .filter(style -> style.key.equals(key))
            .findFirst()
            .orElse(OPPOSITE_TO_STOPS);
    }
}
