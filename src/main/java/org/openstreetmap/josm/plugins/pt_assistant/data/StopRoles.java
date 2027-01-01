// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.List;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/**
 * What a stop member of a route relation is, and which members are one stop. A route may list only platforms, only
 * stop_positions, or both (a stop_position and its platform next to each other): those two count as one stop. The
 * members that are not downloaded have no tags, so for them the role says what they are.
 */
public final class StopRoles {

    /** What a stop member is. */
    public enum Kind {
        STOP_POSITION, PLATFORM
    }

    /** A stop_position and a platform this close are taken as one stop, if the route lists them next to each other. */
    public static final double SAME_STOP_METRES = 30;

    private static final String[] NODE_ROLES = {"stop", "stop_entry_only", "stop_exit_only",
        "platform", "platform_entry_only", "platform_exit_only"};

    private StopRoles() {
    }

    /**
     * Returns what the member is: by its tags, or, if it is not downloaded, by its role ({@code stop*} for a node,
     * {@code platform*}); null if it is no stop of the route.
     */
    public static Kind kindOf(RelationMember member) {
        OsmPrimitive p = member.getMember();
        if (p.isIncomplete()) {
            String role = member.getRole() == null ? "" : member.getRole();
            if (role.startsWith("stop")) {
                return member.isNode() ? Kind.STOP_POSITION : null;
            }
            return role.startsWith("platform") ? Kind.PLATFORM : null;
        }
        if (PTStop.isPTStopPosition(member)) {
            return Kind.STOP_POSITION;
        }
        return PTStop.isPTPlatform(member) ? Kind.PLATFORM : null;
    }

    /**
     * Returns the members with the role of a stop_position or of a platform where it is the other way around. Older
     * routes often have the role {@code stop} for a bus stop beside the road, which PTv2 keeps for a node on the road.
     * Stops without a role get the one they need.
     * A bus stop that is a node of a road (not of a sidewalk), and members that are not downloaded, keep their role.
     *
     * @param members the members of a PTv2 route
     * @return the members, in the same order; equal to {@code members} if all roles are right
     */
    public static List<RelationMember> corrected(List<RelationMember> members) {
        return members.stream().map(StopRoles::corrected).toList();
    }

    private static RelationMember corrected(RelationMember member) {
        OsmPrimitive p = member.getMember();
        String role = member.getRole();
        Kind kind = p.isIncomplete() ? null : kindOf(member);
        if (role.isEmpty() && kind != null) {
            return withRole(member, kind);
        }
        if (kind == Kind.STOP_POSITION && role.startsWith("platform")) {
            return new RelationMember("stop" + role.substring("platform".length()), p);
        }
        return kind == Kind.PLATFORM && role.startsWith("stop") && !isOnRoad(p)
            ? new RelationMember("platform" + role.substring("stop".length()), p) : member;
    }

    /**
     * Returns a stop that has no role with the one it needs, or as it is if that is not clear.
     *
     * @param member the member without a role
     * @param kind what it is
     * @return the member to use
     */
    private static RelationMember withRole(RelationMember member, Kind kind) {
        OsmPrimitive p = member.getMember();
        if (kind == Kind.STOP_POSITION) {
            return new RelationMember("stop", p);
        }
        // the ground of a bus station is no platform
        return StopUtils.verifyStopAreaPlatform(p) && !isOnRoad(p) ? new RelationMember("platform", p) : member;
    }

    /**
     * Returns whether a node is part of a way that vehicles of public transport use.
     *
     * @param p a stop
     * @return whether it is such a node
     */
    private static boolean isOnRoad(OsmPrimitive p) {
        return p instanceof Node n && n.getParentWays().stream().anyMatch(w ->
            RouteUtils.isWaySuitableForPublicTransport(w) || RouteUtils.isFerryOrAerialway(w));
    }

    /** Returns whether the member counts as a stop when the stops of a route are numbered. */
    public static boolean isStopLike(RelationMember member) {
        if (kindOf(member) != null) {
            return true;
        }
        if (!member.getMember().isIncomplete()) {
            return false;
        }
        if (member.isNode()) {
            return true;
        }
        for (String role : NODE_ROLES) {
            if (role.equals(member.getRole())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether a stop_position and a platform that the route lists next to each other are one stop: one is
     * not downloaded (the roles are all there is), or they are in one stop_area, have the same name, or lie within
     * {@value #SAME_STOP_METRES} m of each other.
     */
    public static boolean sameStop(RelationMember a, RelationMember b) {
        Kind ka = kindOf(a);
        Kind kb = kindOf(b);
        if (ka == null || kb == null || ka == kb) {
            return false;
        }
        OsmPrimitive pa = a.getMember();
        OsmPrimitive pb = b.getMember();
        if (pa.isIncomplete() || pb.isIncomplete()) {
            return true;
        }
        Relation areaA = stopArea(pa);
        if (areaA != null && areaA == stopArea(pb)) {
            return true;
        }
        String name = pa.getName();
        if (name != null && name.equalsIgnoreCase(pb.getName())) {
            return true;
        }
        LatLon la = center(pa);
        LatLon lb = center(pb);
        return la != null && lb != null && la.greatCircleDistance(lb) <= SAME_STOP_METRES;
    }

    /**
     * Returns for each member the number of its stop, counted from 1, or 0 for a member that is no stop. A stop_position
     * and a platform listed next to each other have the same number.
     */
    public static int[] numbers(List<RelationMember> members) {
        int[] numbers = new int[members.size()];
        int count = 0;
        int previous = -1;
        boolean previousPaired = false;
        for (int i = 0; i < members.size(); i++) {
            RelationMember member = members.get(i);
            if (!isStopLike(member)) {
                continue;
            }
            if (previous >= 0 && !previousPaired && sameStop(members.get(previous), member)) {
                numbers[i] = numbers[previous];
                previousPaired = true;
            } else {
                numbers[i] = ++count;
                previousPaired = false;
            }
            previous = i;
        }
        return numbers;
    }

    private static Relation stopArea(OsmPrimitive p) {
        for (OsmPrimitive referrer : p.getReferrers()) {
            if (referrer instanceof Relation r && StopUtils.isStopArea(r)) {
                return r;
            }
        }
        return null;
    }

    private static LatLon center(OsmPrimitive p) {
        return p.getBBox() == null || p.getBBox().getCenter() == null ? null : new LatLon(p.getBBox().getCenter());
    }
}
