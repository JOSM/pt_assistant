// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.safe;

import java.util.Arrays;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;

/** Tells whether an OSM route and a GTFS route are of the same line, by their tags alone. */
final class GtfsLineIdentity {

    /** What the tags say about the line of a route. */
    enum Verdict {
        /** The tags name the same line. */
        SAME,
        /** The tags name another line. */
        DIFFERENT,
        /** The tags name no line, or none that can be compared. */
        UNKNOWN
    }

    private GtfsLineIdentity() {
    }

    /**
     * Compares the line of an OSM route relation with that of a GTFS route. What the route itself lacks is taken from
     * its route_master.
     *
     * @param route the OSM route relation
     * @param gtfsRouteId the route_id of the GTFS route
     * @param gtfsRef the short name of the GTFS route, or null if it is not known
     * @param profile the operator profile
     * @return what the tags say
     */
    static Verdict compare(Relation route, String gtfsRouteId, String gtfsRef, GtfsOperatorProfile profile) {
        Relation master = route.getDataSet() == null ? null : LineColors.routeMaster(route);
        String opRefKey = profile.getOperatorRefKey();
        return compare(profile.getFeedTags().get(route, GtfsFeedTags.ROUTE_ID),
            opRefKey.isEmpty() ? "" : tag(route, master, opRefKey),
            tag(route, master, "ref"), tag(route, master, "operator"), gtfsRouteId, gtfsRef, profile);
    }

    /**
     * Returns whether the operator is all that tells the OSM route from the GTFS route: they have the same number. That
     * can be the same line after another operator took it over, or another line in the same town.
     */
    static boolean differsOnlyInOperator(Relation route, String gtfsRouteId, String gtfsRef, GtfsOperatorProfile profile) {
        if (compare(route, gtfsRouteId, gtfsRef, profile) != Verdict.DIFFERENT) {
            return false;
        }
        Relation master = route.getDataSet() == null ? null : LineColors.routeMaster(route);
        String opRefKey = profile.getOperatorRefKey();
        return compare(profile.getFeedTags().get(route, GtfsFeedTags.ROUTE_ID), opRefKey.isEmpty() ? "" : tag(route, master, opRefKey),
            tag(route, master, "ref"), "", gtfsRouteId, gtfsRef, profile) == Verdict.SAME;
    }

    /**
     * Compares the line of an OSM route with that of a GTFS route. The first of these that both have decides:
     * {@code gtfs:route_id}, the operator's own number of the line, {@code ref} together with the operator.
     */
    static Verdict compare(String osmRouteId, String osmOperatorRef, String osmRef, String osmOperator,
            String gtfsRouteId, String gtfsRef, GtfsOperatorProfile profile) {
        if (!safe(osmRouteId).isEmpty() && !safe(gtfsRouteId).isEmpty()) {
            return verdict(safe(osmRouteId).equals(safe(gtfsRouteId)));
        }
        if (!profile.getOperatorRefKey().isEmpty()) {
            String lineId = safe(profile.resolveLineId(gtfsRouteId));
            if (!lineId.isEmpty() && !safe(osmOperatorRef).isEmpty()) {
                return verdict(lineId.equals(safe(osmOperatorRef)));
            }
        }
        if (safe(osmRef).isEmpty() || safe(gtfsRef).isEmpty()) {
            return Verdict.UNKNOWN;
        }
        // lines of different operators can have the same number
        String operator = safe(profile.getOperatorTag());
        boolean sameOperator = operator.isEmpty() || safe(osmOperator).isEmpty()
            || Arrays.stream(osmOperator.split(";")).anyMatch(o -> operator.equalsIgnoreCase(o.trim()));
        return verdict(sameOperator && profile.getLinePrefixes().isLine(osmRef, gtfsRef));
    }

    private static Verdict verdict(boolean same) {
        return same ? Verdict.SAME : Verdict.DIFFERENT;
    }

    private static String tag(Relation route, Relation master, String key) {
        String own = safe(route.get(key));
        return own.isEmpty() && master != null ? safe(master.get(key)) : own;
    }
}
