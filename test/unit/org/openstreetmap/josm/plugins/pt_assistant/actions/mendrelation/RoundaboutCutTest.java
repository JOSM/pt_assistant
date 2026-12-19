// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * A route enters a roundabout that is split in two parts, and leaves it by a road that meets one part in the middle.
 * The legs must say that the part has to be split there, and once it is, the legs lead round the roundabout to the
 * exit.
 */
class RoundaboutCutTest {
    private final DataSet ds = new DataSet();
    private long id = 1;

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private Node node(double lon, double lat) {
        Node n = new Node(id++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stop(Node n, String name) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Way way(String highway, Node... nodes) {
        Way w = new Way(id++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", highway);
        ds.addPrimitive(w);
        return w;
    }

    private Way entry;
    private Way upper;
    private Way lower;
    private Way exit;
    private Node exitJunction;
    private Relation route;

    private void build() {
        Node a = node(4.0000, 51.0000);
        Node s1 = stop(node(4.0005, 51.0000), "Before");
        Node e = node(4.0010, 51.0000);
        exitJunction = node(4.0013, 51.0003);
        Node f = node(4.0010, 51.0006);
        Node g = node(4.0007, 51.0003);
        entry = way("residential", a, s1, e);
        upper = way("secondary", e, exitJunction, f);
        lower = way("secondary", f, g, e);
        for (Way w : List.of(upper, lower)) {
            w.put("junction", "roundabout");
        }
        Node x2 = stop(node(4.0020, 51.0003), "After");
        exit = way("residential", exitJunction, x2, node(4.0030, 51.0003));
        route = new Relation(id++, 1);
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        route.addMember(new RelationMember("stop", s1));
        route.addMember(new RelationMember("stop", x2));
        route.addMember(new RelationMember("", entry));
        route.addMember(new RelationMember("", exit));
        ds.addPrimitive(route);
    }

    @Test
    void aRouteThatLeavesAPartInTheMiddleAsksForItToBeSplitThere() {
        build();
        StopLegConnector.Plan plan = StopLegConnector.plan(route, null);
        assertTrue(plan.legs().get(0).found(), "the roads connect the stops");
        assertEquals(1, plan.cuts().size());
        assertEquals(upper, plan.cuts().get(0).way());
        assertEquals(exitJunction, plan.cuts().get(0).node());
        assertEquals(plan.anchors().get(0), plan.cuts().get(0).from(), "the leg it belongs to");

        SplitWayCommand split = SplitWayCommand.split(upper, List.of(exitJunction), List.of());
        assertNotNull(split);
        split.executeCommand();

        StopLegConnector.Plan after = StopLegConnector.plan(route, null);
        assertTrue(after.cuts().isEmpty(), "the parts now end where the route leaves");
        assertTrue(after.legs().get(0).found());
        Way first = after.legs().get(0).ways().get(0);
        assertTrue(first.isFirstLastNode(exitJunction), "the part up to the exit " + after.legs().get(0).ways());
        assertFalse(after.chain().contains(lower), "the route does not go on round the roundabout");
        assertEquals(entry, after.chain().get(0));
        assertEquals(exit, after.chain().get(after.chain().size() - 1));
    }

    @Test
    void aRouteThatKeepsToTheEndsOfThePartsNeedsNoSplit() {
        build();
        // the exit is at the part's end now: move it
        exit.setNodes(List.of(upper.lastNode(), exit.getNode(1), exit.lastNode()));
        StopLegConnector.Plan plan = StopLegConnector.plan(route, null);
        assertTrue(plan.cuts().isEmpty());
    }

    /** The road ends in the middle of a part of the roundabout, where the next stop is: that part needs a cut too. */
    @Test
    void aRoadThatMeetsTheTargetPartInTheMiddleNeedsACut() {
        build();
        // the entry road now ends at the exit junction, and the second stop is on the roundabout part itself
        entry.setNodes(List.of(entry.firstNode(), entry.getNode(1), exitJunction));
        Node onRing = node(4.0013, 51.0030); // far enough from the entry road to be its own stop
        upper.setNodes(List.of(upper.firstNode(), exitJunction, onRing, upper.lastNode()));
        onRing.put("public_transport", "stop_position");
        onRing.put("bus", "yes");
        onRing.put("name", "On the ring");
        route.setMembers(List.of(route.getMember(0), new RelationMember("stop", onRing), new RelationMember("", entry)));
        // the mapper has chosen the roundabout part as the way of the second stop
        StopLegConnector.Plan plan = StopLegConnector.plan(route, route.getMembers(), null, Map.of(onRing, upper));
        assertEquals(List.of(upper), plan.cuts().stream().map(StopLegConnector.Cut::way).toList());
    }

    /** The route has both ways, but the road meets the part in the middle: that is no join, the part needs a cut. */
    @Test
    void waysThatMeetAPartInTheMiddleAreNotJoinedByTheRouteAlready() {
        build();
        route.setMembers(List.of(route.getMember(0), route.getMember(1), new RelationMember("", entry),
            new RelationMember("", upper), new RelationMember("", exit)));
        StopLegConnector.Plan plan = StopLegConnector.plan(route, null);
        assertEquals(List.of(upper), plan.cuts().stream().map(StopLegConnector.Cut::way).distinct().toList());
    }

    /** A stop the mapper chose a roundabout part for is served by the part that has it once the part is split. */
    @Test
    void aSplitPartGivesTheStopTheChosenWayToThePartThatHasIt() throws Exception {
        build();
        // the stop is on the shorter part: the split leaves the original way with the longer one
        Node onRing = node(4.0011, 51.0001);
        upper.setNodes(List.of(upper.firstNode(), onRing, exitJunction, node(4.0013, 51.0004), node(4.0012, 51.0005),
            upper.lastNode()));
        Node nowhere = stop(node(4.0100, 51.0100), "Nowhere");
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.stopWays().put(onRing, upper);
        helper.stopWays().put(nowhere, null);

        SplitWayCommand split = SplitWayCommand.split(upper, List.of(exitJunction), List.of());
        assertNotNull(split);
        split.executeCommand();
        List<Way> parts = new java.util.ArrayList<>(List.of(split.getOriginalWay()));
        parts.addAll(split.getNewWays());
        assertFalse(split.getOriginalWay().containsNode(onRing), "the original way is left without the stop");
        helper.remapStopWays(Map.of(upper, parts));

        Way chosen = helper.stopWays().get(onRing);
        assertTrue(chosen.containsNode(onRing), "the part that has the stop");
        assertTrue(helper.stopWays().containsKey(nowhere) && helper.stopWays().get(nowhere) == null,
            "no way stays no way");
    }
}
