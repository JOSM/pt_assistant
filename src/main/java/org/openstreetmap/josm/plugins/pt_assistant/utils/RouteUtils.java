// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.openstreetmap.josm.actions.relation.ExportRelationToGpxAction.Mode.FROM_FIRST_MEMBER;
import static org.openstreetmap.josm.actions.relation.ExportRelationToGpxAction.Mode.TO_LAYER;
import static org.openstreetmap.josm.plugins.pt_assistant.data.PTStop.isPTPlatform;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.openstreetmap.josm.actions.relation.ExportRelationToGpxAction;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.OsmUtils;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType.Direction;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;


/**
 * Utils class for routes
 *
 * @author darya, giacomo, polyglot
 *
 */
public final class RouteUtils {

    /** The key that tells how a route is mapped. */
    public static final String PT_VERSION_TAG = "public_transport:version";
    public static final String TAG_ROUTE = "route";
    /** The values of {@code route} for public transport, which are also the keys that say what stops at a stop. */
    public static final List<String> PT_MODES = List.of("bus", "coach", "trolleybus", "share_taxi", "tram", "light_rail",
        "subway", "train", "monorail", "ferry", "funicular", "aerialway");

    /** The values of {@code route} for vehicles that run on rails. */
    public static final Set<String> RAIL_MODES = Set.of("tram", "light_rail", "subway", "train", "monorail");

    /** The keys that tell of a lane or a track for buses. */
    public static final List<String> BUSWAY_KEYS = List.of("busway", "busway:left", "busway:right", "busway:both");

    /** A regular expression for what stands between the lines in ref and route_ref. */
    public static final String REF_SEPARATORS = "[;,/|]";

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
            // the role counts first: no vehicle goes over a platform
            return !rm.getRole().startsWith("platform") && !rm.getWay().hasTag("public_transport", "platform")
                && !rm.getWay().hasTag("highway", "platform") && !rm.getWay().hasTag("railway", "platform", "platform_edge");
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
        String mode = route == null || !route.hasKey(TAG_ROUTE) ? "bus" : route.get(TAG_ROUTE);
        boolean onRoads = ROAD_MODES.contains(mode);
        // a lane or track for buses against the traffic
        if (onRoads && BUSWAY_KEYS.stream().map(way::get)
                .anyMatch(v -> v != null && v.startsWith("opposite"))) {
            return 0;
        }
        for (String vehicle : vehicles(mode)) {
            Integer direction = onewayValue(way.get("oneway:" + vehicle));
            if (direction != null) {
                return direction;
            }
        }
        if (onRoads) {
            if (way.hasTag("trolley_wire", "backward")) {
                return 0;
            }
            for (String key : List.of("oneway:motor_vehicle", "oneway:vehicle")) {
                Integer direction = onewayValue(way.get(key));
                if (direction != null) {
                    return direction;
                }
            }
        }
        Integer direction = onewayValue(way.get("oneway"));
        if (direction != null) {
            return direction;
        }
        return way.hasTag("junction", "roundabout") || way.hasTag("highway", "motorway") ? 1 : 0;
    }

    /**
     * Returns the ways that a route drives against their direction.
     *
     * @param route the route, for the vehicles that it is for
     * @param ways the ways one after the other
     * @return their places in the list
     */
    public static List<Integer> waysAgainstOneway(Relation route, List<RelationMember> ways) {
        List<WayConnectionType> links = new WayConnectionTypeCalculator().updateLinks(ways);
        return IntStream.range(0, ways.size()).filter(i -> {
            int oneway = ways.get(i).isWay() ? isOnewayForPublicTransport(ways.get(i).getWay(), route) : 0;
            return (links.get(i).direction == Direction.FORWARD && oneway == -1)
                || (links.get(i).direction == Direction.BACKWARD && oneway == 1);
        }).boxed().toList();
    }

    /** The values of route for vehicles that use roads. */
    private static final Set<String> ROAD_MODES = Set.of("bus", "coach", "trolleybus", "share_taxi");

    /**
     * Returns the values of a tag that is a list, without differences in case and spaces.
     *
     * @param value the value of the tag, can be null
     * @param separators a regular expression for what stands between them, such as {@link #REF_SEPARATORS}
     * @return the values, in the order of the tag
     */
    public static Set<String> listValues(String value, String separators) {
        return value == null ? Set.of() : Arrays.stream(value.split(separators))
            .map(part -> part.replaceAll("\\s+", "").toUpperCase(Locale.ROOT)).filter(part -> !part.isEmpty())
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Returns the direction that a oneway tag gives: 1 forward, -1 backward, 0 both; null if it does not say.
     *
     * @param value the value of a oneway tag, can be null
     * @return the direction
     */
    private static Integer onewayValue(String value) {
        if (OsmUtils.isReversed(value)) {
            return -1;
        }
        if (OsmUtils.isTrue(value) || "designated".equals(value)) {
            return 1;
        }
        return OsmUtils.isFalse(value) ? Integer.valueOf(0) : null;
    }

    /**
     * Returns what the vehicles of a route are called in keys such as {@code oneway:bus}, {@code restriction:bus} and
     * in {@code except=*}.
     *
     * @param mode the value of {@code route=*}
     * @return the names, the most specific first
     */
    public static List<String> vehicles(String mode) {
        return switch (String.valueOf(mode)) {
            case "bus" -> List.of("bus", "psv");
            case "coach" -> List.of("coach", "tourist_bus", "bus", "psv");
            case "trolleybus" -> List.of("trolleybus", "bus", "psv");
            case "share_taxi" -> List.of("share_taxi", "minibus", "taxi", "psv");
            case "tram" -> List.of("tram", "psv");
            case "train" -> List.of("train", "rail");
            default -> List.of(String.valueOf(mode));
        };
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
     * Checks if the way is a track that the trains or trams of a route can run on. This is broad on purpose: trams run on
     * tracks of a light rail or a subway, and the other way around.
     *
     * @param mode the value of {@code route=*}, one that runs on rails
     * @param way the way
     * @return {@code true} if they can
     */
    public static boolean isTrackForMode(String mode, Way way) {
        return switch (mode) {
            case "train" -> way.hasTag("railway", "rail", "light_rail", "narrow_gauge", "preserved", "miniature")
                // trains are taken across the water too
                || way.hasTag(OSMTags.KEY_ROUTE, "ferry");
            case "monorail" -> way.hasTag("railway", "monorail");
            default -> way.hasTag("railway", "tram", "light_rail", "subway", "rail", "narrow_gauge", "preserved");
        };
    }

    /**
     * Returns whether the vehicles of the route run on rails.
     *
     * @param r the relation of a route
     * @return whether they do
     */
    public static boolean isRailRoute(Relation r) {
        return r.hasTag(TAG_ROUTE, RAIL_MODES);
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
     * Returns whether people ride or walk along a route there and back, rather than around in one direction.
     *
     * @param r the route
     * @return whether it is such a route
     */
    public static boolean isRiddenThereAndBack(Relation r) {
        return isBicycleFootOrHorseRoute(r) && !r.hasTag("roundtrip", "yes");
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
