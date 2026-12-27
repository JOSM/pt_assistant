// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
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
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.spi.preferences.Config;

/** The helper offers the ways of another route over the stops that follow, as one long stretch. */
class LongStretchTest {

    private static final int ROADS = 13;

    private DataSet ds;
    private long nextId;
    /** A street of ways 100, 101, ...; there is a stop in the middle of every fourth, and a side street at each node. */
    private Way[] road;
    private List<Node> stops;

    @BeforeEach
    void street() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        LearnedHops.clear();
        ds = new DataSet();
        nextId = 1;
        road = new Way[ROADS];
        stops = new ArrayList<>();
        Node from = node(0, 0);
        for (int i = 0; i < ROADS; i++) {
            Node mid = node(i * 0.002 + 0.001, 0);
            Node to = node(i * 0.002 + 0.002, 0);
            road[i] = way(100 + i, from, mid, to);
            if (i % 4 == 0) {
                mid.put("public_transport", "stop_position");
                mid.put("bus", "yes");
                mid.put("name", "Stop " + i / 4);
                stops.add(mid);
            } else if (i % 4 == 2) {
                way(200 + i, to, node(i * 0.002 + 0.002, 0.002)); // a side street after ways 2, 6 and 10
            }
            from = to;
        }
    }

    @AfterEach
    void forget() {
        LearnedHops.clear();
    }

    private Node node(double lon, double lat) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(51 + lat, 4 + lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(long id, Node... nodes) {
        Way w = new Way(id, 1);
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(long id, String ref, List<Node> at, Way... ways) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("ref", ref);
        r.put("public_transport:version", "2");
        at.forEach(s -> r.addMember(new RelationMember("stop", s)));
        for (Way w : ways) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);
        return r;
    }

    /** The route being edited, as the helper starts it: the stops and the ways next to them. */
    private Relation edited() {
        return route(1000, "7", stops, road[0], road[4], road[8], road[12]);
    }

    private static List<Long> ids(List<Way> ways) {
        return ways.stream().map(Way::getUniqueId).toList();
    }

    private List<Way> roads(int from, int to) {
        return List.of(road).subList(from, to);
    }

    private static RoutingHelperHarness startedOn(Relation route) throws Exception {
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.currentIndex = 4;
        helper.callNextWay(4);
        return helper;
    }

    @Test
    void theLongStretchComesFirstThenTheNextWayThenTheNextIntersection() throws Exception {
        route(1001, "12", stops, road);
        RoutingHelperHarness helper = startedOn(edited());

        assertEquals(List.of(ids(roads(1, 12)), ids(roads(1, 4)), ids(roads(1, 3))),
            helper.multiWayProposals.stream().map(LongStretchTest::ids).toList());
        assertTrue(helper.showOption0, "Shorter leads to the choices for this gap only");
    }

    @Test
    void theLongStretchClosesAllItsGapsAtOnce() throws Exception {
        route(1001, "12", stops, road);
        Relation route = edited();
        RoutingHelperHarness helper = startedOn(route);

        helper.getNextWayAfterSelection(helper.multiWayProposals.get(0));

        assertEquals(List.of(road), StopLegConnector.routeWays(route.getMembers()));
        assertEquals(route.getMembers().stream().map(m -> m.getMember().getUniqueId()).toList(), helper.editorIds());
        assertEquals(1, helper.ended, "there is nothing left to ask");
        assertEquals(0, helper.conflicts);
    }

    @Test
    void afterTheNextWayTheRestIsOfferedAgain() throws Exception {
        route(1001, "12", stops, road);
        RoutingHelperHarness helper = startedOn(edited());

        helper.getNextWayAfterSelection(helper.multiWayProposals.get(1));

        assertEquals(road[4], helper.currentWay);
        assertEquals(ids(roads(5, 12)), ids(helper.multiWayProposals.get(0)));
    }

    @Test
    void theStretchEndsWhereTheOtherRouteHasOtherStops() throws Exception {
        route(1001, "12", stops.subList(0, 3), roads(0, 9).toArray(Way[]::new));
        RoutingHelperHarness helper = startedOn(edited());
        assertEquals(ids(roads(1, 8)), ids(helper.multiWayProposals.get(0)));
    }

    @Test
    void aRouteThatOnlyReachesTheNextWayIsNoLongStretch() {
        Relation other = route(1001, "12", stops.subList(0, 2), roads(0, 5).toArray(Way[]::new));
        Relation route = edited();
        assertEquals(null, LongStretch.find(route, route.getMembers(), 4, null, List.of(new CachedHops.Route(1001, "12",
            LearnedHops.hopsOf(other, Double.NaN))), null, false));
    }

    @Test
    void theStretchEndsAtTheLastGapItCloses() throws Exception {
        route(1001, "12", stops, road);
        // from the third stop on the route is complete
        Relation route = route(1000, "7", stops, road[0], road[4], road[8], road[9], road[10], road[11], road[12]);
        RoutingHelperHarness helper = startedOn(route);
        assertEquals(ids(roads(1, 8)), ids(helper.multiWayProposals.get(0)));

        helper.getNextWayAfterSelection(helper.multiWayProposals.get(1));
        assertTrue(helper.multiWayProposals.stream().allMatch(ways -> ways.size() <= 3), "one gap is left: nothing long");
    }

    @Test
    void theOppositeDirectionIsNotOffered() {
        List<Node> back = new ArrayList<>(stops);
        java.util.Collections.reverse(back);
        List<Way> ways = new ArrayList<>(List.of(road));
        java.util.Collections.reverse(ways);
        Relation other = route(1001, "12", back, ways.toArray(Way[]::new));
        Relation route = edited();
        assertEquals(null, LongStretch.find(route, route.getMembers(), 4, null, List.of(new CachedHops.Route(1001, "12",
            LearnedHops.hopsOf(other, Double.NaN))), null, false));
    }

    @Test
    void turnByTurnLeavesTheLongStretchOutUntilLongerIsChosen() throws Exception {
        route(1001, "12", stops, road);
        Relation route = edited();
        RoutingHelperHarness helper = RoutingHelperHarness.on(route);
        helper.turnByTurn = true;
        helper.currentIndex = 4;
        helper.callNextWay(4);
        assertTrue(helper.multiWayProposals.stream().noneMatch(ways -> ways.size() == 11));
        assertTrue(helper.showOption0, "Longer brings it back");

        helper.toggleTurnByTurn();
        helper.callNextWay(4);
        assertEquals(11, helper.multiWayProposals.get(0).size());
    }

    @Test
    void aRouteOfTheCacheIsOfferedOnceItsWaysAreDownloaded() throws Exception {
        Relation other = route(1001, "12", stops, road);
        List<CachedHops.Route> cached = List.of(new CachedHops.Route(1001, "12", LearnedHops.hopsOf(other, Double.NaN)));
        ds.removePrimitive(other);
        List<Node> nodes = road[6].getNodes();
        ds.removePrimitive(road[6]);

        RoutingHelperHarness helper = RoutingHelperHarness.on(edited());
        helper.useCachedRoutes(cached);
        helper.onFly = true;
        helper.waySimulator = ids -> ids.forEach(id -> road[6] = way(id, nodes.toArray(Node[]::new)));
        helper.currentIndex = 4;
        helper.callNextWay(4);

        assertEquals(List.of(106L), helper.waysAsked);
        assertEquals(ids(roads(1, 12)), ids(helper.multiWayProposals.get(0)));
    }

    @Test
    void whatDoesNotArriveIsNotAskedForAgain() throws Exception {
        Relation other = route(1001, "12", stops, road);
        List<CachedHops.Route> cached = List.of(new CachedHops.Route(1001, "12", LearnedHops.hopsOf(other, Double.NaN)));
        ds.removePrimitive(other);
        ds.removePrimitive(road[10]);

        RoutingHelperHarness helper = RoutingHelperHarness.on(edited());
        helper.useCachedRoutes(cached);
        helper.onFly = true;
        helper.currentIndex = 4;
        helper.callNextWay(4);

        assertEquals(List.of(110L), helper.waysAsked);
        assertEquals(ids(roads(1, 8)), ids(helper.multiWayProposals.get(0)), "as far as the ways are there");
    }

    @Test
    void theStopPositionAndThePlatformOfAStopAreOneStop() {
        Relation other = route(1001, "12", stops, road);
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < stops.size(); i++) {
            keys.add(LearnedHops.key(stops.get(i)));
            keys.add("n90" + i);
        }
        List<LearnedHops.Hop> hops = LearnedHops.hopsOf(other, Double.NaN).stream().map(h -> new LearnedHops.Hop(
            h.relationId(), h.fromPos(), "n90" + h.fromPos(), h.fromPosition() == null ? h.fromPlatform() : h.fromPosition(),
            "n90" + (h.fromPos() + 1), h.toPosition() == null ? h.toPlatform() : h.toPosition(), h.wayIds(),
            h.lengthMetres(), h.gpxShare(), h.learnedAt())).toList();
        assertEquals(List.of(ids(List.of(road))), LongStretch.runs(hops, keys));
    }

    @Test
    void aRouteThatWasEditedBeforeShowsTheWayToo() throws Exception {
        Relation other = route(1001, "12", stops, road);
        LearnedHops.learn(Map.of(1001L, LearnedHops.hopsOf(other, Double.NaN)));
        ds.removePrimitive(other);
        RoutingHelperHarness helper = startedOn(edited());
        assertFalse(helper.multiWayProposals.isEmpty());
        assertEquals(ids(roads(1, 12)), ids(helper.multiWayProposals.get(0)));
    }
}
