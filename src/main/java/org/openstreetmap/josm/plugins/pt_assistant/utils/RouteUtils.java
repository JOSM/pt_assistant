// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.openstreetmap.josm.actions.relation.ExportRelationToGpxAction.Mode.FROM_FIRST_MEMBER;
import static org.openstreetmap.josm.actions.relation.ExportRelationToGpxAction.Mode.TO_LAYER;
import static org.openstreetmap.josm.plugins.pt_assistant.data.PTStop.isPTPlatform;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import org.openstreetmap.josm.actions.relation.ExportRelationToGpxAction;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.OsmUtils;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;


/**
 * Utils class for routes
 *
 * @author darya, giacomo, polyglot
 *
 */
public final class RouteUtils {

    private static final String PT_VERSION_TAG = "public_transport:version";
    public static final String TAG_ROUTE = "route";
    /** The values of {@code route} for public transport, which are also the keys that say what stops at a stop. */
    public static final List<String> PT_MODES = List.of("bus", "coach", "trolleybus", "share_taxi", "tram", "light_rail",
        "subway", "train", "monorail", "ferry", "funicular", "aerialway");

    private RouteUtils() {
        // private constructor for util classes
    }

    /**
     * Checks if the relation is a route of one of the following categories:
     * bus, trolleybus, share_taxi, tram, light_rail, subway, train.
     *
     * @param r
     *            Relation to be checked
     * @return true if the route belongs to the categories that can be validated
     *         with the pt_assistant plugin, false otherwise.
     */
    public static boolean isVersionTwoPTRoute(Relation r) {
        return isPTRoute(r) && r.hasTag(PT_VERSION_TAG, "2") && !r.hasTag("bus", "on_demand");
    }

    private static final String[] acceptedRouteTags = {"bus", "coach", "trolleybus", "share_taxi", "tram", "light_rail",
            "subway", "train", "monorail" };

    /**
     * Adds the version of the PT route schema to the given PT route.
     *
     * If the given relation is not a PT route (as determined by {@link #isPTRoute(Relation)}),
     * then this method does NOT change the given relation!
     * @param r the relation for which the version of the PT route is set
     * @param version the version that should be set for the given relation
     */
    public static void setPTRouteVersion(final Relation r, final String version) {
        if (isPTRoute(r)) {
            r.put(PT_VERSION_TAG, version);
        }
    }

    public static void removeOnewayAndSplitRoundaboutWays(final Relation r) {
        if (isPTRoute(r)) {
            ExportRelationToGpxAction ea = new ExportRelationToGpxAction(EnumSet.of(FROM_FIRST_MEMBER, TO_LAYER));
            ea.setPrimitives(Collections.singleton(r));
            ea.actionPerformed(null);
            for (RelationMember nestedRelationMember : r.getMembers()) {
                if (nestedRelationMember.getType().equals(OsmPrimitiveType.WAY)) {
                    if (nestedRelationMember.getWay().hasTag("oneway", "yes") ||
                        (nestedRelationMember.getWay().hasTag("junction", "roundabout") &&
                            !nestedRelationMember.getWay().isClosed()
                        )
                    )
                {
                    r.removeMembersFor(nestedRelationMember.getWay());
                }
                }
            }
        }
    }

    /**
     * Adds the ways next to the platforms that are not in the route yet, each once.
     *
     * @param r a route
     */
    public static void addWayMembersAdjacentToPlatforms(final Relation r) {
        if (isPTRoute(r)) {
            for (RelationMember relationMember : r.getMembers()) {
                if (isPTPlatform(relationMember)) {
                    PTStop ptStop = new PTStop(relationMember);
                    Way servedWay = ptStop.findServingWays(ptStop);
                    if (servedWay != null && r.getMembers().stream().noneMatch(m -> m.refersTo(servedWay))) {
                        r.addMember(new RelationMember("", servedWay));
                    }
                }
            }
        }
    }

    /**
     * Tells whether the relation is a route driven by bus on roads.
     *
     * @param r a relation
     * @return whether it is a route driven by bus on roads: {@code route=bus} or {@code route=coach}
     */
    public static boolean isBusRoute(Relation r) {
        return r != null && r.hasTag(TAG_ROUTE, "bus", "coach");
    }

    public static boolean isPTRoute(Relation r) {
        return r != null && r.hasTag(OSMTags.KEY_ROUTE, acceptedRouteTags);
    }

    /** Returns whether this is a mode of public transport, as the value of {@code route=*} or the key on a stop. */
    public static boolean isPTMode(String mode) {
        return Arrays.asList(acceptedRouteTags).contains(mode);
    }

    /**
     * Checks, if the given relation member is a way that represents part of the route itself
     * (i.e. not something along the way like a stop area for public transport).
     * At the moment this check just checks the primitive type and the role of the member.
     *
     * @param member the relation member to check
     * @return {@code true} iff the given member contains a primitive of type {@link Way} and has role
     *         {@code forward}, {@code backward} or the empty role. Otherwise {@code false}.
     */
    public static boolean isRouteWayMember(final RelationMember member) {
        return member.isWay() && Arrays.asList("", ThereAndBack.FORWARD, ThereAndBack.BACKWARD).contains(member.getRole());
    }

    public static boolean isRoute(Relation r) {
        return r.get(OSMTags.KEY_ROUTE) != null;
    }

    /**
     * Checks if the relation member refers to a way in a public transport
     * route. Some OsmPrimitiveType.WAY have to be excluded because platforms
     * can be modeled with ways.
     *
     * @param rm
     *            relation member to be checked
     * @return true if the relation member refers to a way in a public transport
     *         route, false otherwise.
     */
    public static boolean isPTWay(RelationMember rm) {

        if (rm.getType().equals(OsmPrimitiveType.NODE)) {
            return false;
        }

        if (rm.getType().equals(OsmPrimitiveType.WAY)) {
            return !(rm.getWay().hasTag("public_transport", "platform") || rm.getWay().hasTag("highway", "platform")
                    || rm.getWay().hasTag("railway", "platform"));
        }

        Relation nestedRelation = rm.getRelation();
        if (nestedRelation.getMembersCount() == 0) {
            return false;
        }

        for (RelationMember nestedRelationMember : nestedRelation.getMembers()) {
            if (!nestedRelationMember.getType().equals(OsmPrimitiveType.WAY)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Checks if the given way has tags that make it oneway for public
     * transport. The test does not check whether the way violates those
     * restrictions.
     * @param way way to check
     *
     * @return 0 if the way is not oneway for public transport, 1 if the way is
     *         oneway for public transport, -1 if the way is reversely oneway
     *         for public transport
     */
    public static int isOnewayForPublicTransport(Way way) {
        return isOnewayForPublicTransport(way, null);
    }

    /**
     * Checks if the given way is oneway for the public transport mode of {@code route}.
     *
     * @param way way to check
     * @param route optional route relation providing transport mode context (e.g. bus, trolleybus, tram)
     * @return 0 if the way is not oneway for the route's public transport mode,
     *         1 if oneway forward, -1 if reversely oneway
     */
    public static int isOnewayForPublicTransport(Way way, Relation route) {
        if (OsmUtils.isTrue(way.get("oneway")) || OsmUtils.isReversed(way.get("oneway"))
                || way.hasTag("junction", "roundabout") || way.hasTag("highway", "motorway")) {

            if (isOnewayExemptForRoute(way, route)) {
                return 0;
            }
            if (OsmUtils.isReversed(way.get("oneway"))) {
                return -1;
            }
            return 1;
        }
        return 0;
    }

    private static boolean isOnewayExemptForRoute(Way way, Relation route) {
        if (way.hasTag("oneway", "no") || way.hasTag("oneway:psv", "no")) {
            return true;
        }
        if (route != null && route.hasTag("route", "tram")) {
            return way.hasTag("oneway:tram", "no");
        }
        // a bus lane or track is a way against the traffic too, unless the way says that buses go one way
        boolean busesOneway = way.hasTag("oneway:bus", "yes", "-1", "1", "true", "reverse")
            || way.hasTag("oneway:psv", "yes", "-1", "1", "true", "reverse");
        if (way.hasTag("busway", "opposite_lane", "opposite_track") || (!busesOneway && (way.hasTag("busway", "lane", "track")
                || way.hasTag("busway:left", "lane", "track") || way.hasTag("busway:right", "lane", "track")
                || way.hasTag("busway:both", "lane", "track")))
                || way.hasTag("trolley_wire", "backward")) {
            return true;
        }
        if (route != null && route.hasTag("route", "trolleybus")) {
            return way.hasTag("oneway:trolleybus", "no");
        }
        return way.hasTag("oneway:bus", "no");
    }

    /**
     * Returns whether bicycles may not take a way from one of its ends.
     *
     * @param way the way
     * @param from the end where they enter it
     * @return whether that is against its oneway direction
     */
    public static boolean isAgainstOnewayForBicycles(Way way, Node from) {
        int oneway = isOnewayForBicycles(way);
        return oneway != 0 && from.equals(oneway == 1 ? way.lastNode() : way.firstNode());
    }

    /**
     * Checks if the given way has tags that make it oneway for bicycles
     * The test does not check whether the way violates those
     * restrictions.
     * @param way way to check
     *
     * @return 0 if the way is not oneway for bicycles, 1 if the way is
     *         oneway for bicycles, -1 if the way is reversely oneway
     *         for bicycles
     */
    public static int isOnewayForBicycles(Way way) {

        if (OsmUtils.isTrue(way.get("oneway")) || OsmUtils.isReversed(way.get("oneway"))
                || way.hasTag("junction", "roundabout")) {

            if (!way.hasTag("busway", "lane") && !way.hasTag("cycleway", "opposite_lane")
                    && !way.hasTag("cycleway:left", "lane") && !way.hasTag("cycleway:right", "lane")
                    && !way.hasTag("oneway:bicycle", "no")) {

                if (OsmUtils.isReversed(way.get("oneway"))) {
                    return -1;
                }
                return 1;
            }
        }
        return 0;
    }

    /**
     * Checks if the type of the way is suitable for buses to go on it. The
     * direction of the way (i.e. one-way roads) is irrelevant for this test.
     *
     * @param way
     *            to be checked
     * @return true if the way is suitable for buses, false otherwise.
     */
    public static boolean isWaySuitableForBuses(Way way) {
        return WayUtils.isSuitableForBuses(way);
    }

    /**
     * Checks if this way is suitable for public transport (not only for buses)
     * @param way way
     * @return {@code true} if this way is suitable for public transport
     */
    public static boolean isWaySuitableForPublicTransport(Way way) {
        String[] acceptedRailwayTags = new String[] {"tram", "subway", "light_rail", "rail", "narrow_gauge",
                "monorail", "funicular" };

        return isWaySuitableForBuses(way) || way.hasTag("railway", acceptedRailwayTags);
    }

    /**
     * Checks if this way is the line of a ferry, or an aerialway that carries passengers.
     * @param way way
     * @return {@code true} if a ferry or the cabins or chairs of an aerialway follow this way
     */
    public static boolean isFerryOrAerialway(Way way) {
        return way.hasTag(OSMTags.KEY_ROUTE, "ferry") || way.hasTag("aerialway", "cable_car", "gondola", "mixed_lift",
            "chair_lift", "drag_lift", "t-bar", "j-bar", "platter", "rope_tow", "magic_carpet");
    }

    /** Returns whether this is a route for cycling, walking or riding, which has no stops. */
    public static boolean isBicycleFootOrHorseRoute(Relation r) {
        return isBicycleRoute(r) || isFootRoute(r) || isHorseRoute(r);
    }

    public static boolean isBicycleRoute(Relation r) {
        if (r == null) {
            return false;
        }

        return r.hasTag(OSMTags.KEY_ROUTE, "bicycle", "mtb");
    }

    /**
     * Returns whether people ride a bicycle route there and back, rather than around in one direction.
     *
     * @param r the route
     * @return whether it is such a route
     */
    public static boolean isRiddenThereAndBack(Relation r) {
        return isBicycleRoute(r) && !r.hasTag("roundtrip", "yes");
    }

    public static boolean isFootRoute(Relation r) {
        if (r == null) {
            return false;
        }
        return r.hasTag(OSMTags.KEY_ROUTE, "foot", "walking", "hiking");
    }

    public static boolean isHorseRoute(Relation r) {
        if (r == null) {
            return false;
        }

        return r.hasTag(OSMTags.KEY_ROUTE, "horse");
    }
}
