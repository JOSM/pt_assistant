// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.spi.preferences.Config;

/** What the helper proposes on the map before it walks the route: legs without a gap, and ways no stop needs. */
class LegsOnTheMapTest {

    private DataSet ds;
    private long nextId;
    private Way[] road;
    private Way[] spur;
    private Way loopOut;
    private Way loopBack;
    private List<RelationMember> stops;

    /** Six roads in a row with a stop at the first and the last, a loop at 0.004 and two side streets. */
    @BeforeEach
    void roads() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        LearnedHops.clear();
        ds = new DataSet();
        nextId = 1;
        Node[] at = new Node[7];
        for (int i = 0; i < at.length; i++) {
            at[i] = node(0, i * 0.002);
        }
        road = new Way[6];
        for (int i = 0; i < road.length; i++) {
            road[i] = way(at[i], at[i + 1]);
        }
        Node end = node(-0.002, 0.012);
        spur = new Way[] {way(at[6], end), way(end, node(-0.004, 0.012)), way(node(-0.006, 0.012), node(-0.008, 0.012))};
        Node top = node(0.003, 0.004);
        loopOut = way(at[2], node(0.0015, 0.0035), top);
        loopBack = way(top, node(0.0015, 0.0045), at[2]);
        stops = new ArrayList<>(List.of(stop(0.00005, 0.001, "First"), stop(0.00005, 0.011, "Last")));
    }

    private Node node(double lat, double lon) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way(100 + nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private RelationMember stop(double lat, double lon, String name) {
        Node n = node(lat, lon);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("name", name);
        return new RelationMember("platform", n);
    }

    private RoutingHelperHarness helper(Way... ways) throws Exception {
        Relation r = new Relation(1000, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        stops.forEach(r::addMember);
        for (Way w : ways) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);
        return RoutingHelperHarness.on(r);
    }

    private static List<Way> ways(RoutingHelperHarness h) {
        return StopLegConnector.routeWays(h.members);
    }

    @Test
    void aGapIsLeftToTheWalk() throws Exception {
        RoutingHelperHarness h = helper(road[0], road[2], road[5]);
        boolean[] done = {false};
        h.proposeLegs(() -> done[0] = true);
        assertTrue(done[0]);
        assertEquals(List.of(), h.askedLegs);
        assertEquals(List.of(road[0], road[2], road[5]), ways(h));
    }

    @Test
    void aMissingLoopIsProposedAsTheWalkSeesNoGap() throws Exception {
        stops.add(1, stop(0.0031, 0.004, "Loop"));
        RoutingHelperHarness h = helper(road);
        h.proposeLegs(() -> { });
        assertEquals(1, h.askedLegs.size(), "to the loop and back is one stretch");
        assertEquals(2, h.askedLegs.get(0).units().size());
        assertTrue(StopLegConnector.continuous(ways(h)));
        assertTrue(ways(h).contains(loopOut) || ways(h).contains(loopBack));
    }

    @Test
    void leavingTheStretchAsItIsChangesNothing() throws Exception {
        stops.add(1, stop(0.0031, 0.004, "Loop"));
        RoutingHelperHarness h = helper(road);
        h.legAnswers = stretch -> 0;
        h.proposeLegs(() -> { });
        assertEquals(List.of(road), ways(h));
    }

    @Test
    void afterTheFirstLegTheRestIsAskedAbout() throws Exception {
        stops.add(1, stop(0.0031, 0.004, "Loop"));
        RoutingHelperHarness h = helper(road);
        h.legAnswers = stretch -> 1;
        h.proposeLegs(() -> { });
        assertEquals(List.of(2, 1), h.askedLegs.stream().map(stretch -> stretch.units().size()).toList());
        assertEquals("Loop", h.askedLegs.get(1).units().get(0).get(0).from().name());
    }

    @Test
    void waysThatNoStopNeedsAreAskedAboutStretchByStretch() throws Exception {
        RoutingHelperHarness h = helper(loopOut, road[0], road[1], road[2], road[3], road[4], road[5], spur[2]);
        h.removalAnswers = stretch -> stretch.ways().contains(loopOut)
            ? PublicTransportMendRelationAction.RemovalAnswer.REMOVE : PublicTransportMendRelationAction.RemovalAnswer.KEEP;
        boolean[] done = {false};
        h.proposeLegs(() -> done[0] = true);
        assertEquals(List.of(List.of(loopOut), List.of(spur[2])),
            h.offeredRemovals.stream().map(PublicTransportMendRelationAction.SpareStretch::ways).toList());
        assertTrue(done[0]);
        assertEquals(List.of(road[0], road[1], road[2], road[3], road[4], road[5], spur[2]), ways(h), "the other one stays in its place");
        assertEquals(h.memberIds(), h.editorIds());
    }

    @Test
    void keepingTheRestAsksNoMore() throws Exception {
        RoutingHelperHarness h = helper(loopOut, road[0], road[1], road[2], road[3], road[4], road[5], spur[2]);
        h.removalAnswers = stretch -> PublicTransportMendRelationAction.RemovalAnswer.KEEP_REST;
        boolean[] done = {false};
        h.proposeLegs(() -> done[0] = true);
        assertTrue(done[0]);
        assertEquals(1, h.offeredRemovals.size());
        assertEquals(8, ways(h).size());
    }

    @Test
    void waysThatJoinUpAreOneStretch() {
        List<Way> route = List.of(road[0], spur[0], spur[1], spur[2], road[1], loopOut, loopBack);
        assertEquals(List.of(List.of(spur[0], spur[1]), List.of(spur[2]), List.of(loopOut), List.of(loopBack)),
            PublicTransportMendRelationAction.spareStretches(route, Set.of(spur[0], spur[1], spur[2], loopOut, loopBack),
                Set.of(loopBack)).stream().map(PublicTransportMendRelationAction.SpareStretch::ways).toList());
    }
}
