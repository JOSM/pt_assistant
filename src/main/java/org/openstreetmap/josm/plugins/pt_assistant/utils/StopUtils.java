// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.tools.Utils;

/**
 * Utils class for stop areas
 */
public final class StopUtils {
    /** Up to this far from a platform, a stop_position in its stop_area can be shared with other platforms, in metres. */
    private static final double SHARED_POSITION_METRES = 30;

    private StopUtils() {
        // private constructor for util classes
    }

    /**
     * Checks if a given relation is a stop_area.
     *
     * @param r Relation to be checked
     * @return true if the relation is a stop_area, false otherwise.
     */
    public static boolean isStopArea(final Relation r) {
        return r != null && r.hasTag("public_transport", "stop_area");
    }

    /**
     * Checks if a given object is a stop_position.
     *
     * @param p primitive to be checked
     * @return true if the object is a stop_position, false otherwise.
     */
    public static boolean isStopPosition(final OsmPrimitive p) {
        return p != null && p.hasTag("public_transport", "stop_position");
    }

    /**
     * Checks if a stop_position in the stop_area of a stop is the one of another platform. The stop_area of a bus
     * station can have many bays, and a stop_position for only some of them: that says nothing about the other bays.
     *
     * @param position a stop_position in the stop_area
     * @param stop a stop in the same stop_area
     * @param area the stop_area
     * @return true if the stop_position is not near the stop, and nearer to another platform of the stop_area
     */
    public static boolean isOfAnotherPlatform(final Node position, final OsmPrimitive stop, final Relation area) {
        if (position == stop || !position.isLatLonKnown()) {
            return false;
        }
        double own = metres(position.getCoor(), stop);
        // NaN, for a stop without a known place, is not greater
        return own > SHARED_POSITION_METRES && area.getMembers().stream().map(RelationMember::getMember)
            .filter(p -> p != stop && !isStopPosition(p) && verifyStopAreaPlatform(p))
            .anyMatch(p -> metres(position.getCoor(), p) < own);
    }

    /** Returns how far a node or a way is from the point, NaN if that is not known. */
    private static double metres(LatLon point, OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.isLatLonKnown() ? point.greatCircleDistance(n.getCoor()) : Double.NaN;
        }
        return p instanceof Way w && !w.isIncomplete() && w.getNodesCount() > 1
            ? StopWayFinder.distanceMetres(point, w) : Double.NaN;
    }

    /**
     * Check if node is a highway or railway stop
     *
     * @param n the node that is checked
     * @return true if one of the tags `highway=bus_stop`, `railway=tram_stop`
     *     or the combination of `public_transport=stop_position` and either `highway=*` or `railway=*` is present
     */
    public static boolean isHighwayOrRailwayStopPosition(final Node n) {
        return n != null && (
            n.hasTag("highway", "bus_stop") ||
            n.hasTag("railway", "tram_stop") ||
            (isStopPosition(n) && n.hasKey("highway", "railway"))
        );
    }

    /**
     * Checks if a node is a platform, but part of a road, of a track, or of the line of a ferry or an aerialway.
     * A platform should be next to it: on the way itself is the place where the vehicle stops.
     *
     * @param n the node that is checked
     * @return true if the node is tagged as a platform and is part of such a way
     */
    public static boolean isPlatformOnWay(final Node n) {
        return n != null && (n.hasTag("public_transport", "platform") || n.hasTag("highway", "platform")
            || n.hasTag("railway", "platform"))
            && n.getParentWays().stream().anyMatch(w -> !w.isDeleted() && (RouteUtils.isFerryOrAerialway(w)
                || (w.hasKey("highway", "railway") && !w.hasTag("highway", "platform") && !w.hasTag("railway", "platform"))));
    }

    /**
     * Returns whether a node is part of the road or track itself, where the vehicles stop.
     *
     * @param n a stop
     * @return whether vehicles of public transport use one of its ways
     */
    public static boolean isOnRoad(final Node n) {
        return n.getParentWays().stream().anyMatch(w -> !w.isDeleted()
            && (RouteUtils.isWaySuitableForPublicTransport(w) || RouteUtils.isFerryOrAerialway(w)));
    }

    /**
     * Checks if a given object is a platform.
     *
     * @param p primitive to be checked
     * @return true if the object is a platform, false otherwise.
     */
    public static boolean verifyStopAreaPlatform(final OsmPrimitive p) {
        return p != null && (
            p.hasTag("public_transport", "platform") ||
            p.hasTag("highway", "bus_stop") ||
            p.hasTag("highway", "platform") ||
            p.hasTag("railway", "platform")
        );
    }

    /**
     * Checks if a given object is part of an stop area relation
     *
     * @param member primitive to be checked
     * @return true if the object part of stop area relation, false otherwise.
     */
    public static boolean verifyIfMemberOfStopArea(final OsmPrimitive member) {
        return Utils.filteredCollection(member.getReferrers(), Relation.class).stream()
            .anyMatch(StopUtils::isStopArea);
    }

}
