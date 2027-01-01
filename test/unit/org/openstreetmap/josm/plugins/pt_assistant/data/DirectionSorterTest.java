// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionSorter.Repair;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests of {@link DirectionSorter}, with cycle highway F18 and with small routes. */
@BasicPreferences
@Projection
class DirectionSorterTest {
    private static final long F18 = 13030631;

    private final DataSet ds = new DataSet();
    private final Node a = node(50, 4);
    private final Node b = node(50, 4.001);
    private final Node c = node(50.0005, 4.002);
    private final Node d = node(50, 4.003);
    private final Node e = node(50, 4.004);
    private final Node south = node(49.9995, 4.002);
    private Relation route;

    @BeforeEach
    void start() {
        route = new Relation();
        route.put("type", "route");
        route.put("route", "bicycle");
    }

    private Node node(double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        ds.addPrimitive(node);
        return node;
    }

    private RelationMember way(String oneway, Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.put("highway", "residential");
        way.put("oneway", oneway);
        ds.addPrimitive(way);
        return new RelationMember("", way);
    }

    private static List<RelationMember> repaired(Relation route, List<RelationMember> members) {
        List<RelationMember> now = new ArrayList<>(members);
        for (int turn = 0; turn < 20; turn++) {
            List<Repair> repairs = DirectionSorter.repairs(route, now);
            if (repairs.isEmpty()) {
                return now;
            }
            Repair repair = repairs.get(0);
            List<RelationMember> next = new ArrayList<>();
            for (int i = 0; i <= now.size(); i++) {
                if (i == repair.first()) {
                    next.addAll(repair.members());
                }
                if (i < now.size() && !repair.elsewhere().contains(i) && (i < repair.first() || i >= repair.first() + repair.count())) {
                    next.add(now.get(i));
                }
            }
            now = next;
        }
        throw new AssertionError("no end");
    }

    /** All ways of the crossing and of Merkenveld are in the relation, without roles or in the wrong place. */
    @Test
    void theWaysOfF18GetTheirRolesAndTheirPlace() {
        DataSet afterData = TestFiles.importOsmFile(TestFiles.F18_AFTER(), "after");
        Relation after = (Relation) afterData.getPrimitiveById(F18, OsmPrimitiveType.RELATION);
        Relation before = (Relation) TestFiles.importOsmFile(TestFiles.F18_BEFORE(), "before")
            .getPrimitiveById(F18, OsmPrimitiveType.RELATION);
        assertEquals(List.of(), DirectionSorter.repairs(after, after.getMembers()), "nothing to do when it is right");
        assertEquals(List.of(), DirectionSorter.repairs(before, before.getMembers()),
            "nothing is known about ways that are not downloaded");

        List<RelationMember> now = repaired(before, before.getMembers().stream()
            .map(m -> new RelationMember(m.getRole(), afterData.getPrimitiveById(m.getUniqueId(), OsmPrimitiveType.WAY))).toList());

        assertEquals(after.getMembers().subList(0, 82), now.subList(0, 82), "up to the station, where ways are missing");
        assertEquals(before.getMembersCount(), now.size());
    }

    @Test
    void theSideThatCanOnlyBeRiddenBackIsTheWayBack() {
        RelationMember first = way(null, a, b);
        RelationMember south1 = way("yes", d, south);
        RelationMember south2 = way(null, b, south);
        RelationMember north = way(null, b, c, d);
        RelationMember last = way(null, d, e);

        List<RelationMember> expected = List.of(first, role("forward", north), role("backward", south2), role("forward", south1), last);
        assertEquals(expected, repaired(route, List.of(first, south2, south1, north, last)));
        assertEquals(expected, repaired(route, List.of(first, south2, south1, last, north)), "north is at the end");
        assertEquals(expected, repaired(route, List.of(first, last, south1, north, south2)), "nothing is in its place");
        assertEquals(expected, repaired(route, List.of(first, north, south2, south1, last, north)), "north is there twice");
    }

    private static RelationMember role(String role, RelationMember member) {
        return new RelationMember(role, member.getMember());
    }

    @Test
    void withoutOnewayStreetsTheRolesTellOrNothingDoes() {
        RelationMember first = way(null, a, b);
        RelationMember north = way(null, b, c, d);
        RelationMember southSide = way(null, d, south, b);
        RelationMember last = way(null, d, e);

        List<RelationMember> unknown = List.of(first, north, southSide, last);
        assertEquals(unknown, repaired(route, unknown));
        assertEquals(List.of(first, role("forward", north), role("forward", southSide), last),
            repaired(route, List.of(first, southSide, role("forward", north), last)));
    }

    @Test
    void otherRoutesStayAsTheyAre() {
        RelationMember first = way(null, a, b);
        RelationMember north = way("yes", b, c, d);
        RelationMember southSide = way("yes", d, south, b);
        RelationMember last = way(null, d, e);

        List<RelationMember> stick = List.of(first, north, southSide, first);
        assertEquals(stick, repaired(route, stick), "a circle at the end of a road");
        List<RelationMember> branch = List.of(first, southSide, way("yes", b, c), way("yes", c, d), last,
            way(null, c, node(50.001, 4.002)));
        assertEquals(branch, repaired(route, branch), "it is touched in a third place");
        List<RelationMember> wrong = List.of(first, southSide, north, last);
        route.put("roundtrip", "yes");
        assertEquals(wrong, repaired(route, wrong));
        route.remove("roundtrip");
        route.put("route", "bus");
        assertEquals(wrong, repaired(route, wrong));
    }

    @Test
    void theDirectionsCanJoinOnARoundabout() {
        Node west = node(50.0001, 4.0028);
        RelationMember ring = way(null, d, west, node(49.9999, 4.0029), d);
        ring.getWay().put("junction", "roundabout");
        RelationMember first = way(null, a, b);
        RelationMember north = way("yes", b, c, d);
        RelationMember southSide = way("yes", west, south, b);
        RelationMember last = way(null, d, e);

        assertEquals(List.of(first, role("forward", north), role("forward", southSide), ring, last),
            repaired(route, List.of(first, southSide, north, ring, last)));
    }

    @Test
    void waysThatHaveTheRightRolesStayWhereTheyAre() {
        RelationMember first = way(null, a, b);
        RelationMember north1 = role("forward", way(null, b, c));
        RelationMember north2 = role("forward", way(null, c, d));
        RelationMember back = role("backward", way(null, b, south));
        RelationMember last = way(null, d, e);

        DirectionSorter.Strays none = new DirectionSorter.Strays(List.of(), 0, Set.of());
        List<RelationMember> hidden = List.of(first, north1, north2, back, new RelationMember("forward", new Way(12345)), last);
        assertEquals(none, DirectionSorter.strays(route, hidden), "a way of the way back is not downloaded");
        assertEquals(Map.of(), DirectionSorter.open(route, hidden));
        List<RelationMember> twoEnds = List.of(first, north1, back, role("forward", way(null, node(49.99, 4.009), south)));
        assertEquals(none, DirectionSorter.strays(route, twoEnds), "the directions end in different places");
        assertEquals(Map.of(), DirectionSorter.open(route, twoEnds));
    }

    @Test
    void nothingIsMovedNearAWayThatIsNotDownloaded() {
        List<RelationMember> members = List.of(way(null, a, b), way(null, b, c), way(null, c, d), way(null, b, south),
            new RelationMember("", new Way(12345)), way(null, d, e));
        assertEquals(List.of(), DirectionSorter.strays(route, members).between());
    }

    @Test
    void aWayThatIsListedForBothDirectionsLosesItsRole() {
        RelationMember first = way(null, a, b);
        RelationMember one = way(null, b, c);
        RelationMember other = way(null, c, d);
        RelationMember last = way(null, d, e);

        assertEquals(new DirectionSorter.Copies(List.of(2), List.of(1)), DirectionSorter.copies(route,
            List.of(first, role("forward", one), role("backward", one), other, last), 0));
        assertEquals(new DirectionSorter.Copies(List.of(3, 4), List.of(1, 2)), DirectionSorter.copies(route,
            List.of(first, role("forward", one), role("forward", other), role("backward", other), role("backward", one), last), 0));
        assertEquals(new DirectionSorter.Copies(List.of(), List.of()), DirectionSorter.copies(route,
            List.of(first, role("forward", one), role("backward", one), other, last), 2), "the walk is past it");
    }

    /** A walking route can have a path on both sides of a lake: only a role tells that they are for one direction each. */
    @Test
    void aCircleInAWalkingRouteOnlyGetsRolesIfItHasOne() {
        route.put("route", "hiking");
        RelationMember south1 = way(null, d, south);
        List<RelationMember> members = List.of(way(null, a, b), way(null, b, c, d), way(null, b, south), south1, way(null, d, e));
        assertEquals(List.of(), DirectionSorter.repairs(route, members));

        List<RelationMember> withRole = new ArrayList<>(members);
        withRole.set(3, role("forward", south1));
        assertEquals(1, DirectionSorter.repairs(route, withRole).size());
    }
}
