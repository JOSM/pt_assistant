// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmUtils;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/** How people travel along a route that is not for public transport: where they can go, and where they like to go. */
// the sets come from Set.of, so the constants stay immutable
@SuppressWarnings("ImmutableEnumChecker")
public enum TravelMode {
    /** On a bicycle or a mountain bike. */
    BICYCLE("bicycle", Set.of(), Set.of("footway", "pedestrian", "trunk", "trunk_link"), Set.of("cycleway")),
    /** On foot. */
    FOOT("foot", Set.of("bus_guideway"), Set.of("trunk", "trunk_link"), Set.of("footway", "path", "pedestrian", "track", "steps")),
    /** On a horse. */
    HORSE("horse", Set.of("bus_guideway", "steps", "corridor", "elevator"),
        Set.of("footway", "pedestrian", "cycleway", "trunk", "trunk_link"), Set.of("bridleway", "track"));

    private static final Set<String> FOR_NO_ONE = Set.of("motorway", "motorway_link", "construction", "proposed", "raceway");

    private final String key;
    private final Set<String> impossible;
    private final Set<String> onlyIfAllowed;
    private final Set<String> preferred;

    /**
     * Describes a way to travel.
     *
     * @param key the key of the access tag
     * @param impossible the kinds of roads that cannot be used
     * @param onlyIfAllowed those that are not proposed, unless the access tag allows it
     * @param preferred those that people like more than others
     */
    TravelMode(String key, Set<String> impossible, Set<String> onlyIfAllowed, Set<String> preferred) {
        this.key = key;
        this.impossible = impossible;
        this.onlyIfAllowed = onlyIfAllowed;
        this.preferred = preferred;
    }

    /** Returns how people travel along a route; null if it is not for bicycles, walking or horses. */
    public static TravelMode of(Relation route) {
        return RouteUtils.isBicycleRoute(route) ? BICYCLE : RouteUtils.isFootRoute(route) ? FOOT
            : RouteUtils.isHorseRoute(route) ? HORSE : null;
    }

    /** Returns the key for directions that only count for people who travel like this. */
    public String onewayKey() {
        return "oneway:" + key;
    }

    /** Returns whether an exception or a rule with this name in a turn restriction is for people who travel like this. */
    public boolean isCalled(String name) {
        return key.equals(name);
    }

    /** Returns 1 if people can only take the way in the direction in which it is drawn, -1 for the other one, and 0 for both. */
    public int oneway(Way way) {
        if (this == BICYCLE) {
            return RouteUtils.isOnewayForBicycles(way);
        }
        String own = way.get(onewayKey());
        String direction = own != null || this == FOOT ? own : way.get("oneway");
        boolean isRoundabout = own == null && this != FOOT && WayUtils.isRoundabout(way);
        return OsmUtils.isReversed(direction) ? -1 : OsmUtils.isTrue(direction) || isRoundabout ? 1 : 0;
    }

    /** Returns whether people who come onto a way at one of its ends go against its direction. */
    public boolean isAgainstOneway(Way way, Node from) {
        int oneway = oneway(way);
        return oneway != 0 && from.equals(oneway == 1 ? way.lastNode() : way.firstNode());
    }

    private static boolean isOneOf(Way way, Set<String> highways) {
        return way.hasKey("highway") && highways.contains(way.get("highway"));
    }

    /** Returns whether a route can use this kind of road. */
    public boolean canUse(Way way) {
        return this == BICYCLE ? WayUtils.isSuitableForBicycle(way)
            : way.hasKey("highway") && !isOneOf(way, FOR_NO_ONE) && !isOneOf(way, impossible);
    }

    /**
     * Returns whether a way can be proposed: the mapper can still choose others.
     *
     * @param way the way
     * @param wasUsed whether the route went along it before: then it can be any kind of road
     */
    public boolean isProposable(Way way, boolean wasUsed) {
        if (way.hasTag(key, "no", "use_sidepath", "dismount", "private")) {
            return false;
        }
        return way.hasTag(key, "yes", "designated", "permissive")
            || !(way.hasTag("access", "no", "private") || (!wasUsed && isOneOf(way, onlyIfAllowed)));
    }

    /** Returns whether people like this road more than others. */
    public boolean isPreferred(Way way) {
        return isOneOf(way, preferred) || way.hasTag(key, "designated");
    }
}
