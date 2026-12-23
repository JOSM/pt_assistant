// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.wizard;

import static org.openstreetmap.josm.tools.I18n.tr;

/** What a mapper wants to map: the wizard only offers what is of use for that. */
enum Topic {
    PUBLIC_TRANSPORT,
    CYCLING,
    HIKING;

    String getLabel() {
        switch (this) {
        case CYCLING:
            return tr("Cycling routes and node networks");
        case HIKING:
            return tr("Hiking and walking routes and node networks");
        default:
            return tr("Public transport: stops and routes");
        }
    }
}
