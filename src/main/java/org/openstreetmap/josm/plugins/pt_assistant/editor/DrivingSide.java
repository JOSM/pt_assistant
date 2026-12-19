// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.List;
import java.util.Locale;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;

/**
 * Which side of the road vehicles drive on for a route: from the GTFS operator profile whose operator matches the
 * route's {@code operator} tag, else from a plugin preference.
 */
public final class DrivingSide {

    /** Used when no operator profile matches the route. */
    public static final BooleanProperty LEFT_HAND_TRAFFIC = new BooleanProperty("pt_assistant.left-hand-traffic", false);

    private static volatile List<GtfsOperatorProfile> profiles;

    private DrivingSide() {
    }

    /** Returns whether vehicles of this route (or route_master) drive on the left. */
    public static boolean isLeftHand(Relation route) {
        String operator = route.get("operator");
        Relation master = LineColors.routeMaster(route);
        if (operator == null && master != null) {
            operator = master.get("operator");
        }
        Boolean fromProfile = fromProfiles(operator);
        return fromProfile != null ? fromProfile : LEFT_HAND_TRAFFIC.get();
    }

    static Boolean fromProfiles(String operator) {
        if (operator == null || operator.isBlank()) {
            return null;
        }
        for (GtfsOperatorProfile profile : profiles()) {
            String tag = profile.getOperatorTag();
            if (tag.isEmpty()) {
                continue;
            }
            for (String value : operator.split(";")) {
                if (value.trim().toLowerCase(Locale.ROOT).equals(tag.trim().toLowerCase(Locale.ROOT))) {
                    return profile.isLeftHandTraffic();
                }
            }
        }
        return null;
    }

    private static List<GtfsOperatorProfile> profiles() {
        List<GtfsOperatorProfile> loaded = profiles;
        if (loaded == null) {
            loaded = GtfsOperatorProfile.loadAllProfiles();
            profiles = loaded;
        }
        return loaded;
    }

    /** Forgets the cached profiles, e.g. after one was edited. */
    public static void reload() {
        profiles = null;
    }
}
