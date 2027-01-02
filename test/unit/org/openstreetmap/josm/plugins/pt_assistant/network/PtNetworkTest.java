// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripLinker;
import org.openstreetmap.josm.spi.preferences.Config;

class PtNetworkTest {

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private final DataSet ds = new DataSet();
    private long nextId = 1;

    private Node node(double lon) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51.0, 4.0 + lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stopPosition(Node n, String name) {
        n.put("public_transport", "stop_position");
        n.put("bus", "yes");
        n.put("name", name);
        return n;
    }

    private Node platform(double lon, String name, String... tags) {
        Node p = new Node(nextId++, 1);
        p.setCoor(new LatLon(51.0001, 4.0 + lon)); // ~11 m north of the road
        p.put("highway", "bus_stop");
        p.put("public_transport", "platform");
        p.put("name", name);
        for (int i = 0; i < tags.length; i += 2) {
            p.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(p);
        return p;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "primary");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(String ref, List<OsmPrimitive> stops, Way... ways) {
        Relation r = new Relation(nextId++, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", ref);
        List<RelationMember> members = new ArrayList<>();
        for (OsmPrimitive s : stops) {
            boolean position = "stop_position".equals(s.get("public_transport"));
            members.add(new RelationMember(position ? "stop" : "platform", s));
        }
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    /**
     * Line 1 runs w01 w12 w23 w34, line 2 comes from b, shares w12 w23 and turns off at n3. Stops of line 1: at n0
     * (start), at n2 (where w12 and w23 meet: two ways) and at m inside w34 (one way).
     */
    @Test
    void segmentsLegsAndStops() {
        Node n0 = stopPosition(node(0), "Start");
        Node n1 = node(0.001);
        Node n2 = stopPosition(node(0.002), "Split");
        Node n3 = node(0.003);
        Node m = stopPosition(node(0.0035), "Middle");
        Node n4 = node(0.004);
        Node b = node(0.0005);
        Node c = node(0.0031);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        Way w23 = way(n2, n3);
        Way w34 = way(n3, m, n4);
        Way wb1 = way(b, n1);
        Way w3c = way(n3, c);
        Relation one = route("1", List.of(n0, platform(0, "Start"), n2, platform(0.002, "Split"), m,
            platform(0.0035, "Middle")), w01, w12, w23, w34);
        Relation two = route("2", List.of(n2), wb1, w12, w23, w3c);

        Relation master = new Relation(nextId++, 1);
        master.put("type", "route_master");
        master.put("ref", "1");
        master.put("colour", "#ff0000");
        master.put("ref:De_Lijn", "3001");
        master.setMembers(List.of(new RelationMember("", one)));
        ds.addPrimitive(master);

        PtNetwork net = PtNetwork.build(ds.getRelations());
        Trip t1 = net.trip(one);
        Trip t2 = net.trip(two);
        assertNotNull(t1);
        assertNotNull(t2);

        // segments: [w01] [w12 w23] [w34] for line 1, [wb1] [w12 w23] [w3c] for line 2
        assertEquals(5, net.segments().size());
        BundleSegment shared = t1.ways().get(1).segment();
        assertSame(shared, t2.ways().get(1).segment());
        assertEquals(List.of(w12, w23), shared.ways().stream().map(DirectedWay::way).toList());
        assertEquals(Set.of(one, two), new HashSet<>(shared.routes()));
        assertEquals(List.of("1", "2"), shared.lines().stream().map(LineInfo::ref).toList());
        assertEquals(new Color(0xff0000), shared.lines().get(0).colour());
        assertEquals("ref:De_Lijn", t1.line().info().operatorRefKey());
        assertEquals("3001", t1.line().info().operatorRef());
        assertTrue(shared.lengthMetres() > 100, String.valueOf(shared.lengthMetres()));
        assertEquals(2, net.segmentsOf(w12).size() + net.segmentsOf(w34).size());

        // stop_position and platform listed together are one stop each; three visits
        assertEquals(3, t1.visits().size());
        StopVisit start = t1.visits().get(0);
        StopVisit split = t1.visits().get(1);
        StopVisit middle = t1.visits().get(2);
        assertTrue(start.placed() && split.placed() && middle.placed());
        assertEquals(w12, split.arrivalWay());
        assertEquals(w23, split.departureWay());
        assertEquals(w34, middle.arrivalWay());
        assertEquals(w34, middle.departureWay());
        assertEquals(n2, split.stop().stopPosition());
        assertEquals(Set.of(w12, w23), split.stop().ways());
        // line 2 lists only the stop_position at n2, which is the same stop
        assertSame(split.stop(), net.trip(two).visits().get(0).stop());

        // legs: Start -> Split over [w01][w12], Split -> Middle over [w23][w34]
        assertEquals(2, t1.legs().size());
        Leg first = t1.legs().get(0);
        assertEquals(List.of(w01, w12), first.ways().stream().map(DirectedWay::way).toList());
        assertEquals(2, first.spans().size());
        assertFalse(first.spans().get(1).whole(), "the leg ends part-way along the shared segment");
        Leg second = t1.legs().get(1);
        assertEquals(List.of(w23, w34), second.ways().stream().map(DirectedWay::way).toList());
        assertFalse(second.gap());
        assertEquals(List.of(second), net.legsBetween(split.stop(), middle.stop()));

        // what follows w12 towards n2: the shared segment continues with w23
        PtNetwork.Continuation cont = net.continuations(w12, n2).get(0);
        assertEquals(List.of(w23), cont.after().stream().map(DirectedWay::way).toList());
        assertTrue(net.continuations(w12, n1).isEmpty(), "nobody travels w12 the other way");
    }

    @Test
    void stopPositionSeenAloneFirstJoinsItsPlatformLater() {
        Node n0 = node(0);
        Node n1 = stopPosition(node(0.001), "Mid");
        Node n2 = node(0.002);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        // the route listing only the stop_position gets the lower id, so it is built first
        Relation alone = route("1", List.of(n1), w01, w12);
        Node p = platform(0.001, "Mid");
        Relation both = route("2", List.of(n1, p), w01, w12);
        PtNetwork net = PtNetwork.build(List.of(both, alone));
        PtStop a = net.trip(alone).visits().get(0).stop();
        PtStop b = net.trip(both).visits().get(0).stop();
        assertSame(a, b);
        assertEquals(p, a.platform());
        assertSame(a, net.stop(p));
        assertSame(a, net.stop(n1));
        assertEquals(1, net.stops().size());
    }

    @Test
    void waysBetweenFollowsTheTripWithoutGaps() {
        Node n0 = node(0);
        Node n1 = node(0.001);
        Node n2 = node(0.002);
        Node n3 = node(0.003);
        Node n4 = node(0.004);
        Node n5 = node(0.005);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        Way w23 = way(n2, n3);
        Way w45 = way(n4, n5);
        Relation r = route("5", List.of(), w01, w12, w23, w45);
        Trip t = PtNetwork.build(List.of(r)).trip(r);
        assertEquals(List.of(w12), t.waysBetween(w01, w23));
        assertEquals(List.of(), t.waysBetween(w01, w12));
        assertEquals(null, t.waysBetween(w23, w01), "not in the direction of travel");
        assertEquals(null, t.waysBetween(w01, w45), "w45 lies beyond a gap");
    }

    @Test
    void platformWithoutStopPositionAndGaps() {
        Node n0 = node(0);
        Node n1 = node(0.001);
        Node n2 = node(0.002);
        Node n3 = node(0.003);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        Way w23 = way(n2, n3);
        Node p0 = platform(0, "A");
        Node p3 = platform(0.003, "B");
        // platforms only, and w12 is missing: a gap
        Relation r = route("7", List.of(p0, p3), w01, w23);
        PtNetwork net = PtNetwork.build(ds.getRelations());
        Trip t = net.trip(r);
        assertEquals(2, t.visits().size());
        assertTrue(t.visits().get(0).placed(), "snapped to the nearest node of the path");
        assertEquals(n0, t.visits().get(0).node());
        assertEquals(n3, t.visits().get(1).node());
        assertEquals(1, t.legs().size());
        assertTrue(t.legs().get(0).gap());
        assertTrue(t.unplaced().isEmpty());
    }

    /** The road to a loop is driven twice: the stops on each side are on their own time, also without one at the loop. */
    @Test
    void stopsOnBothSidesOfTheRoadToALoop() {
        Node a = node(0);
        Node b = node(0.004);
        Node c = node(0.008);
        Node north = new Node(nextId++, 1);
        north.setCoor(new LatLon(51.0005, 4.009));
        ds.addPrimitive(north);
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way loop = way(c, node(0.01), north, c);
        Node out1 = platform(0.002, "Out 1");
        Node out2 = platform(0.0055, "Out 2");
        out1.setCoor(new LatLon(50.9999, out1.lon()));
        out2.setCoor(new LatLon(50.9999, out2.lon()));
        Node back2 = platform(0.0055, "Back 2");
        Node back1 = platform(0.002, "Back 1");
        Relation r = route("1", List.of(out1, out2, back2, back1), ab, bc, loop, bc, ab);
        assertEquals(List.of(0, 1, 3, 4), wayIndexes(r));

        // on the other side of the road, but before a stop that is certainly on the way out
        out1.setCoor(new LatLon(51.0001, out1.lon()));
        assertEquals(List.of(0, 1, 3, 4), wayIndexes(r));
    }

    private static List<Integer> wayIndexes(Relation route) {
        return PtNetwork.build(List.of(route)).trip(route).visits().stream().map(StopVisit::wayIndex).toList();
    }

    @Test
    void gtfsVariantsAreLinkedIncludingShorterOnes() {
        Node n0 = node(0);
        Node n1 = node(0.001);
        Node n2 = node(0.002);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        Relation r = route("538", List.of(platform(0, "A", "ref:De_Lijn", "101"),
            platform(0.001, "B", "ref:De_Lijn", "102"), platform(0.002, "C", "ref:De_Lijn", "103")), w01, w12);
        Trip t = PtNetwork.build(ds.getRelations()).trip(r);
        assertEquals(3, t.visits().size());

        Map<String, GtfsStop> stops = Map.of(
            "gs:delijn:101", new GtfsStop("gs:delijn:101", "", "A", 51, 4),
            "gs:delijn:102", new GtfsStop("gs:delijn:102", "", "B", 51, 4),
            "gs:delijn:103", new GtfsStop("gs:delijn:103", "", "C", 51, 4));
        GtfsVariant full = new GtfsVariant("gr:1", List.of("gs:delijn:101", "gs:delijn:102", "gs:delijn:103"), 20,
            "shFull", "C");
        GtfsVariant shorter = new GtfsVariant("gr:1", List.of("gs:delijn:102", "gs:delijn:103"), 4, "shShort", "C");
        GtfsVariant other = new GtfsVariant("gr:1", List.of("gs:delijn:103", "gs:delijn:101"), 4, "shBack", "A");
        List<GtfsVariantRef> links = new GtfsTripLinker(List.of(shorter, full, other), stops, new org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile("t", "t", "", "", "ref:De_Lijn",
            List.of("ref:De_Lijn"), null, Map.of(), null)).link(t);
        assertEquals(List.of("shFull", "shShort"), links.stream().map(GtfsVariantRef::shapeId).toList());
        assertTrue(links.get(0).whole(t));
        assertFalse(links.get(1).whole(t));
        assertEquals(1, links.get(1).fromVisit());
    }

    /** On real data every way of every trip is in one segment and legs cover the path between their stops. */
    @Test
    void realRoutesAreConsistent() throws Exception {
        DataSet real = OsmReader.parseDataSet(TestFiles.DL286_AFTER(), null);
        PtNetwork net = PtNetwork.build(real.getRelations());
        assertFalse(net.trips().isEmpty());
        for (Trip trip : net.trips()) {
            for (TripWay tw : trip.ways()) {
                assertSame(tw.way(), tw.segment().ways().get(tw.indexInSegment()));
            }
            long placed = trip.visits().stream().filter(StopVisit::placed).count();
            assertEquals(Math.max(0, placed - 1), trip.legs().size());
            for (Leg leg : trip.legs()) {
                if (leg.fromWay() >= 0) {
                    assertEquals(leg.toWay() - leg.fromWay() + 1, leg.ways().size(), trip.toString());
                }
            }
        }
    }

    /** The network around a route has the routes that share a stop with it, and gives the route the same stops and legs. */
    @Test
    void theNetworkAroundARouteHasTheRoutesAtItsStops() {
        Node n0 = node(0);
        Node n1 = node(0.002);
        Node n2 = node(0.004);
        Node n3 = node(0.006);
        Way w01 = way(n0, n1);
        Way w12 = way(n1, n2);
        Way w23 = way(n2, n3);
        Node a = platform(0.001, "A");
        Node b = platform(0.003, "B");
        Node c = platform(0.005, "C");
        Relation one = route("1", List.of(a, b), w01, w12);
        Relation two = route("2", List.of(b, c), w12, w23);
        Relation three = route("3", List.of(c), w23);

        PtNetwork around = PtNetwork.forRoute(one);
        assertNotNull(around.trip(two), "shares stop B");
        assertNull(around.trip(three), "shares no stop with line 1, so it is not looked at");
        PtNetwork all = PtNetwork.build(ds.getRelations());
        assertEquals(all.trip(one).visits().stream().map(StopVisit::node).toList(),
            around.trip(one).visits().stream().map(StopVisit::node).toList());
        assertEquals(all.stop(b).ways(), around.stop(b).ways());
        assertEquals(1, around.trip(one).legs().size());

        assertSame(around, PtNetwork.forRoute(one), "not built again while nothing changed");
        two.put("ref", "2A");
        assertNotSame(around, PtNetwork.forRoute(one), "the data changed");
    }

    /** A route that shares only the stop_area of a stop, with the stop_position on the other side, counts as well. */
    @Test
    void theNetworkAroundARouteKnowsTheStopArea() {
        Node n0 = node(0);
        Node n1 = stopPosition(node(0.002), "A");
        Way w = way(n0, n1);
        Node platform = platform(0.002, "A");
        Relation area = new Relation(nextId++, 1);
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.setMembers(List.of(new RelationMember("stop", n1), new RelationMember("platform", platform)));
        ds.addPrimitive(area);
        Relation one = route("1", List.of(platform), w);
        Relation two = route("2", List.of(n1), w);
        assertNotNull(PtNetwork.forRoute(one).trip(two));
    }

    /** Once the network of all routes is there, it is used, and many routes one after the other do not each get their own. */
    @Test
    void manyRoutesShareOneNetwork() {
        Way w = way(node(0), node(0.002));
        List<Relation> routes = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            routes.add(route("" + i, List.of(platform(0.0001 * i, "S" + i)), w));
        }
        PtNetwork first = PtNetwork.forRoute(routes.get(0));
        routes.forEach(PtNetwork::forRoute);
        PtNetwork last = PtNetwork.forRoute(routes.get(11));
        assertSame(PtNetwork.forDataSet(ds), last);
        assertNull(first.trip(routes.get(1)));
        assertNotNull(last.trip(routes.get(1)));
    }

    private PtStop.Corner cornerOf(double lat, double lon, double... road) {
        ds.clear();
        Node stop = platform(0, "Stop");
        stop.setCoor(new LatLon(51 + lat, 4 + lon));
        Node a = node(0);
        a.setCoor(new LatLon(51 + road[0], 4 + road[1]));
        Node b = node(0);
        b.setCoor(new LatLon(51 + road[2], 4 + road[3]));
        Relation route = route("1", List.of(stop), way(a, b));
        return PtNetwork.build(List.of(route)).stop(stop).labelCorner();
    }

    /** Zoomed out, a number on the side of the road would seem to belong to the stop across the road. */
    @Test
    void theNumberOfAStopGoesWhereTheRoadIsNot() {
        double near = 0.0001;
        // a road from south to north, which bends a little
        assertEquals(new PtStop.Corner(false, true), cornerOf(0, -near, -0.001, 0, 0.001, 0.00001));
        assertEquals(new PtStop.Corner(true, true), cornerOf(0, near, -0.001, 0, 0.001, 0.00001));
        // a road from west to east
        assertEquals(new PtStop.Corner(true, true), cornerOf(near, 0, 0, -0.001, 0, 0.001));
        assertEquals(new PtStop.Corner(true, false), cornerOf(-near, 0, 0, -0.001, 0, 0.001));
        // a road from south-west to north-east
        assertEquals(new PtStop.Corner(false, true), cornerOf(near, -near, -0.001, -0.001, 0.001, 0.001));
        assertEquals(new PtStop.Corner(true, false), cornerOf(-near, near, -0.001, -0.001, 0.001, 0.001));
        // on the road there is no side
        assertEquals(new PtStop.Corner(true, true), cornerOf(0, 0, 0, -0.001, 0, 0.001));
    }
}
