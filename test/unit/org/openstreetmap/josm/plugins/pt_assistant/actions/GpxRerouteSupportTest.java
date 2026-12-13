// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxReroute;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxReroute.Section;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxReroute.Step;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * A route along a straight track that makes a detour north between b and c, while a road runs along the track
 * from b past c to a side street at g: rerouting takes the detour out and puts in the part of that road from b to c.
 */
class GpxRerouteSupportTest {
    private static final double LAT = 50.8500;

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        Config.setUrlsProvider(JosmUrls.getInstance());
    }

    private static final class Map {
        final DataSet ds = new DataSet();
        final Node a = node(LAT, 4.3500);
        final Node b = node(LAT, 4.3520);
        final Node d = node(LAT + 0.0020, 4.3540);
        final Node m = node(LAT, 4.3540);
        final Node c = node(LAT, 4.3560);
        final Node g = node(LAT, 4.3570);
        final Node e = node(LAT, 4.3600);
        final Way ab = way("Start", a, b);
        final Way bd = way("Detour", b, d);
        final Way dc = way("Detour", d, c);
        final Way road = way("Main", b, m, c, g);
        final Way ge = way("End", g, e);
        final Relation route = new Relation();
        final TrackEntry track = new TrackEntry("shape", List.of(new LatLon(LAT, 4.3500), new LatLon(LAT, 4.3600)));

        Map(boolean withRoad) {
            if (!withRoad) {
                ds.removePrimitive(road);
            }
            route.put("type", "route");
            route.put("route", "bus");
            route.addMember(new RelationMember("platform", a));
            route.addMember(new RelationMember("", ab));
            route.addMember(new RelationMember("", bd));
            route.addMember(new RelationMember("", dc));
            // the route already uses the road from c on, as the track does
            route.addMember(new RelationMember("", cg()));
            route.addMember(new RelationMember("", ge));
            route.addMember(new RelationMember("platform", e));
            ds.addPrimitive(route);
        }

        private Way cgWay;

        /** A separate way c-g, standing in for the part of the road the route already uses in the plain map. */
        Way cg() {
            if (cgWay == null) {
                cgWay = way("Main", c, g);
            }
            return cgWay;
        }

        Node node(double lat, double lon) {
            Node n = new Node(new LatLon(lat, lon));
            ds.addPrimitive(n);
            return n;
        }

        Way way(String name, Node... nodes) {
            Way w = new Way();
            w.setNodes(List.of(nodes));
            w.put("highway", "secondary");
            w.put("name", name);
            ds.addPrimitive(w);
            return w;
        }

        ComparisonResult compare() {
            return GpxRouteComparison.compareToTrack(ComposedBusRoutes.build(List.of(route)), track, 25, 50);
        }

        List<Section> sections() {
            Trip trip = PtNetwork.build(List.of(route)).trip(route);
            return GpxReroute.sections(ds, route, trip, compare());
        }
    }

    @Test
    void theDetourIsASectionBetweenTheWaysThatFollowTheTrack() {
        Map map = new Map(true);
        List<Section> sections = map.sections();
        assertEquals(1, sections.size());
        assertEquals(List.of(map.bd, map.dc), sections.get(0).remove());
        assertEquals(map.b, sections.get(0).start());
        assertEquals(map.c, sections.get(0).end());
    }

    @Test
    void thePathFollowsTheRoadAlongTheTrackAndIsCutAtC() {
        Map map = new Map(true);
        Section section = map.sections().get(0);
        List<Step> path = GpxReroute.path(map.ds, map.route, section);
        assertNotNull(path);
        assertEquals(1, path.size());
        Step step = path.get(0);
        assertEquals(map.road, step.way());
        assertEquals(List.of(map.b, map.m, map.c), step.nodes());
        // the road goes on past c to g: it is split at c, not at b where it starts
        assertEquals(List.of(map.c), step.splitNodes());
        assertTrue(GpxReroute.maxDeviation(path, section.track()) < 1);
    }

    @Test
    void withoutARoadAlongTheTrackThereIsNoPath() {
        Map map = new Map(false);
        Section section = map.sections().get(0);
        assertNull(GpxReroute.path(map.ds, map.route, section));
    }

    @Test
    void aOnewayAgainstTheTrackIsNotTaken() {
        Map map = new Map(true);
        map.road.put("oneway", "-1");
        Section section = map.sections().get(0);
        // the only way back to the track is the detour itself, far from it
        List<Step> path = GpxReroute.path(map.ds, map.route, section);
        assertTrue(path == null || GpxReroute.maxDeviation(path, section.track()) > GpxReroute.MAX_PATH_DEVIATION_METRES);
    }

    @Test
    void aPrivateRoadIsNotTaken() {
        Map map = new Map(true);
        map.road.put("access", "private");
        Section section = map.sections().get(0);
        List<Step> path = GpxReroute.path(map.ds, map.route, section);
        assertTrue(path == null || GpxReroute.maxDeviation(path, section.track()) > GpxReroute.MAX_PATH_DEVIATION_METRES);
    }

    @Test
    void reroutingSplitsTheRoadReplacesTheDetourAndUndoesInOneStep() {
        Map map = new Map(true);
        List<RelationMember> before = map.route.getMembers();
        int ways = map.ds.getWays().size();

        assertEquals(1, GpxRerouteSupport.rerouteLoaded(map.compare()));

        assertEquals(ways + 1, map.ds.getWays().size(), "the road is split in two");
        List<Way> memberWays = map.route.getMembers().stream().filter(RelationMember::isWay)
                .map(RelationMember::getWay).toList();
        assertFalse(memberWays.contains(map.bd));
        assertFalse(memberWays.contains(map.dc));
        Way piece = memberWays.get(1);
        assertEquals(List.of(map.b, map.m, map.c), piece.getNodes());
        assertEquals(List.of(map.ab, piece, map.cg(), map.ge), memberWays);
        assertEquals("platform", map.route.getMember(0).getRole());
        assertEquals("platform", map.route.getMember(map.route.getMembersCount() - 1).getRole());

        ComparisonResult after = map.compare();
        assertTrue(after.divergingWays().isEmpty());
        assertTrue(after.offTrackWays().isEmpty());

        UndoRedoHandler.getInstance().undo();
        assertEquals(before, map.route.getMembers());
        assertEquals(ways, map.ds.getWays().stream().filter(w -> !w.isDeleted()).count());
        assertEquals(List.of(map.b, map.m, map.c, map.g), map.road.getNodes());
    }

    @Test
    void aStepAroundAClosedWayPassesItsFirstNodeInBothDirections() {
        Map map = new Map(true);
        Node p0 = map.node(LAT + 0.001, 4.351);
        Node p1 = map.node(LAT + 0.001, 4.352);
        Node p2 = map.node(LAT + 0.002, 4.352);
        Node p3 = map.node(LAT + 0.002, 4.351);
        Way ring = map.way("Ring", p0, p1, p2, p3, p0);
        assertEquals(List.of(p3, p0, p1), new Step(ring, 3, 1, true).nodes());
        assertEquals(List.of(p1, p0, p3), new Step(ring, 1, 3, false).nodes());
        assertEquals(List.of(p0, p3, p2), new Step(ring, 0, 2, false).nodes());
        assertEquals(List.of(p1, p2, p3), new Step(ring, 1, 3).nodes());
        assertTrue(new Step(ring, 1, 3).splitNodes().isEmpty());
    }

    @Test
    void replaceKeepsStopsAndPutsThePathWhereTheFirstRemovedWayWas() {
        Map map = new Map(true);
        List<RelationMember> members = GpxReroute.replace(map.route.getMembers(), List.of(map.bd, map.dc),
                List.of(map.road));
        assertEquals(List.of("platform", "", "", "", "", "platform"), members.stream().map(RelationMember::getRole).toList());
        assertEquals(map.road, members.get(2).getMember());
    }
}
