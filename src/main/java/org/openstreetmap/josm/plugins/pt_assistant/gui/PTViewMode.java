// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.openstreetmap.josm.tools.I18n.marktr;

import java.util.Arrays;

/**
 * Visualization modes for {@link PTAssistantPaintVisitor}.
 */
public enum PTViewMode {
    DEFAULT("default", marktr("Default (validation & direction)")),
    NETWORK_LEVELS("network_levels", marktr("Network levels (stops, segments, legs)")),
    LEGS("legs", marktr("Legs between the stops")),
    SPIDER_BUNDLES("spider_bundles", marktr("Spider diagram (line bundles)"));

    private final String key;
    private final String labelKey;

    PTViewMode(String key, String labelKey) {
        this.key = key;
        this.labelKey = labelKey;
    }

    public String getKey() {
        return key;
    }

    public String getLabelKey() {
        return labelKey;
    }

    public static PTViewMode fromKey(String key) {
        if (key == null) {
            return DEFAULT;
        }
        return Arrays.stream(values())
            .filter(mode -> mode.key.equals(key))
            .findFirst()
            .orElse(DEFAULT);
    }
}
