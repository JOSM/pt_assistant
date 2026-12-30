// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * A road from west to east, 200 m long, that a bus route uses. In most tests it has a bus bay from 80 to 120 m:
 *
 * <pre>
 *   0 --------- 80 ==right== 120 --------- 200
 * </pre>
 */
@BasicPreferences
@Projection
class RoadStretchTest {
    private final DataSet ds = new DataSet();
    private final Relation route = new Relation();
    private final Node n0 = node(0, 0);
    private final Node n80 = node(80, 0);
    private final Node n120 = node(120, 0);
    private final Node n200 = node(200, 0);

    @BeforeEach
    void setUp() {
        route.put("type", "route");
        route.put("route", "bus");
        ds.addPrimitive(route);
    }

    private static LatLon at(double x, double y) {
        return new LatLon(50.87 + y / 111_200, 4.7 + x / 70_200);
    }

    private Node node(double x, double y, String... tags) {
        return add(new Node(at(x, y)), tags);
    }

    private Way way(List<Node> nodes, String... tags) {
        Way w = new Way();
        w.setNodes(nodes);
        return add(w, tags);
    }

    private <T extends OsmPrimitive> T add(T p, String... tags) {
        for (int i = 0; i < tags.length; i += 2) {
            p.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(p);
        return p;
    }

    private void road() {
        route.addMember(new RelationMember("", way(List.of(n0, n80, n120, n200), "highway", "secondary")));
    }

    private void roadWithBay() {
        Stream.of(way(List.of(n0, n80), "highway", "secondary"),
            way(List.of(n80, n120), "highway", "secondary", "bus_bay", "right"),
            way(List.of(n120, n200), "highway", "secondary")).forEach(w -> route.addMember(new RelationMember("", w)));
    }

    private RoadStretch.End end(double x) {
        Way nearest = ds.getWays().stream().filter(RoadStretch::isRoad).min(Comparator.comparingDouble(
            w -> RoadStretch.at(w, at(x, 0).getEastNorth(ProjectionRegistry.getProjection()))
                .node().greatCircleDistance(at(x, 0)))).orElseThrow();
        return RoadStretch.at(nearest, at(x, 0).getEastNorth(ProjectionRegistry.getProjection()));
    }

    private RoadStretch stretch(double from, double to) {
        return RoadStretch.between(end(from), end(to));
    }

    /** The ways of the route in the order of its members, with their bays. */
    private String members() {
        return route.getMembers().stream().map(m -> x(m.getWay().firstNode()) + ".." + x(m.getWay().lastNode())
            + (m.getWay().hasKey("bus_bay") ? "=" + m.getWay().get("bus_bay") : "")).collect(Collectors.joining(" "));
    }

    private static long x(Node n) {
        return Math.round((n.lon() - 4.7) * 70_200);
    }

    /** Tags the stretch, checks that undo brings everything back, and returns what the route looked like. */
    private String bay(double from, double to, String side) {
        String before = members();
        int nodes = ds.getNodes().size();
        RoadStretch.Edit edit = stretch(from, to).tag("bus_bay", side);
        assertEquals(before, members(), "nothing is changed before the command is executed");
        edit.command().executeCommand();
        String after = members();
        assertTrue(edit.ways().stream().allMatch(w -> w.isUsable() && w.hasKey("bus_bay")));
        assertTrue(ds.getNodes().stream().allMatch(n -> n.isDeleted() || !n.getParentWays().isEmpty() || n.isTagged()));
        edit.command().undoCommand();
        assertEquals(before, members());
        assertEquals(nodes, ds.getNodes().size());
        edit.command().executeCommand();
        assertEquals(after, members(), "redo");
        return after;
    }

    @Test
    void aBayIsCutOutOfARoad() {
        road();
        assertEquals("0..60 60..140=right 140..200", bay(60, 140, "right"));
    }

    @Test
    void aBayCanBeBetweenTwoNodesOfTheRoad() {
        road();
        assertEquals("0..90 90..110=left 110..200", bay(110, 90, "left"));
    }

    @Test
    void aBayOnTheOtherSideOverlapsTheStart() {
        roadWithBay();
        assertEquals("0..60 60..80=left 80..100=both 100..120=right 120..200", bay(60, 100, "left"));
    }

    @Test
    void itDoesNotMatterWhichEndIsClickedFirst() {
        roadWithBay();
        assertEquals("0..60 60..80=left 80..100=both 100..120=right 120..200", bay(100, 60, "left"));
    }

    @Test
    void aBayOnTheOtherSideOverlapsTheEnd() {
        roadWithBay();
        assertEquals("0..80 80..105=right 105..120=both 120..150=left 150..200", bay(105, 150, "left"));
    }

    @Test
    void aLongerBayGoesAroundTheOneThatIsThere() {
        roadWithBay();
        assertEquals("0..60 60..80=left 80..120=both 120..140=left 140..200", bay(60, 140, "left"));
    }

    @Test
    void aBayCanStartOrEndWhereTheOtherDoes() {
        roadWithBay();
        assertEquals("0..80 80..105=both 105..120=right 120..200", bay(80, 105, "left"));
    }

    @Test
    void aBayCanGoToTheFarEndOfTheOther() {
        roadWithBay();
        assertEquals("0..60 60..80=left 80..120=both 120..200", bay(60, 120, "left"));
    }

    @Test
    void theSameBayOrTheSameSideIsNotDoubled() {
        roadWithBay();
        assertNull(stretch(80, 120).tag("bus_bay", "right"), "nothing to do");
        assertEquals("0..60 60..80=right 80..120=right 120..200", bay(60, 120, "right"));
    }

    @Test
    void leftAndRightAreTurnedOnAWayInTheOtherDirection() {
        way(List.of(n0, n80), "highway", "secondary");
        Way back = way(List.of(n200, n80), "highway", "secondary", "bus_bay", "left");
        RoadStretch stretch = stretch(60, 100);
        assertTrue(stretch.hasMixedDirections());
        assertEquals("left", stretch.propose().sides().get(0), "there is one on the right already, seen from the first way");
        stretch.tag("bus_bay", "left").command().executeCommand();
        assertEquals(1, ds.getWays().stream().filter(w -> !w.isDeleted() && w.hasTag("bus_bay", "both")).count());
        assertEquals("left", back.get("bus_bay"));
    }

    @Test
    void aStopNearbyMakesItABusBayEvenIfARoadCrosses() {
        road();
        way(List.of(node(100, -30), node(100, 30)), "highway", "motorway");
        assertEquals("bridge", stretch(60, 140).propose().key());
        node(130, 6, "highway", "bus_stop");
        assertEquals(new RoadStretch.Proposal("bus_bay", List.of("left", "right", "both")), stretch(60, 140).propose());
        assertEquals("left", stretch(140, 60).propose().sides().get(0), "sides are those of the way, not of the clicks");
        node(100, -6, "public_transport", "platform");
        assertEquals("right", stretch(60, 140).propose().sides().get(0));
    }

    @Test
    void aSideStreetIsNoReasonForABridge() {
        way(List.of(n0, n80, n120, n200), "highway", "secondary");
        way(List.of(n120, node(120, 60)), "highway", "residential");
        assertEquals("bus_bay", stretch(60, 140).propose().key());
    }

    @Test
    void aWaterwayGetsATunnel() {
        way(List.of(n0, n200), "waterway", "stream");
        assertEquals("tunnel", stretch(60, 140).propose().key());
        RoadStretch.Edit edit = stretch(60, 140).tag("tunnel", "culvert");
        edit.command().executeCommand();
        assertEquals("-1", edit.ways().get(0).get("layer"));
    }

    @Test
    void aRoundaboutIsCutAtTwoPlaces() {
        Way ring = way(List.of(n0, node(40, 40), n80, node(40, -40), n0), "highway", "secondary", "junction", "roundabout");
        RoadStretch stretch = RoadStretch.between(RoadStretch.at(ring, ring.getNode(3)), RoadStretch.at(ring, ring.getNode(1)));
        RoadStretch.Edit edit = stretch.tag("bus_bay", "right");
        edit.command().executeCommand();
        assertEquals(1, edit.ways().size());
        assertEquals(3, edit.ways().get(0).getNodesCount());
        assertEquals(2, ds.getWays().stream().filter(w -> !w.isDeleted()).count());
    }

    @Test
    void unconnectedRoadsHaveNoStretch() {
        way(List.of(n0, n80), "highway", "secondary");
        way(List.of(n120, n200), "highway", "secondary");
        assertNull(stretch(60, 140));
        assertNull(RoadStretch.between(end(60), end(60)));
    }

    @Test
    void nothingHappensIfTheRoadIsGone() {
        road();
        RoadStretch stretch = stretch(60, 140);
        ds.getWays().forEach(w -> w.setDeleted(true));
        assertNull(stretch.tag("bus_bay", "right"));
    }
}
