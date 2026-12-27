// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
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
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.spi.preferences.Config;

/** Two stops with a short road and a detour between them: routes that are loaded take either. */
class LegSolutionsTest {
    private DataSet ds;
    private long nextId;
    private Node stopA;
    private Node stopB;
    private Way first;
    private Way direct;
    private Way detour1;
    private Way detour2;
    private Way last;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void network() {
        ds = new DataSet();
        nextId = 1;
        LearnedHops.clear();
        LegSolutions.forgetRejected();
        Node a = node(51.0000, 4.0000);
        Node b = node(51.0000, 4.0020);
        Node x = node(51.0015, 4.0030);
        Node c = node(51.0000, 4.0040);
        Node d = node(51.0000, 4.0060);
        first = way(a, b);
        direct = way(b, c);
        detour1 = way(b, x);
        detour2 = way(x, c);
        last = way(c, d);
        stopA = stop(50.99995, 4.0010);
        stopB = stop(50.99995, 4.0050);
    }

    private Node node(double lat, double lon) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stop(double lat, double lon) {
        Node n = node(lat, lon);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("bus", "yes");
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.put("highway", "residential");
        w.setNodes(List.of(nodes));
        ds.addPrimitive(w);
        return w;
    }

    private Relation route(long id, String ref, Way... ways) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        r.put("ref", ref);
        r.addMember(new RelationMember("platform", stopA));
        r.addMember(new RelationMember("platform", stopB));
        for (Way w : ways) {
            r.addMember(new RelationMember("", w));
        }
        ds.addPrimitive(r);
        return r;
    }

    private RoutingHelperHarness helper(Relation route, int answer) throws Exception {
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.comparedLegs = new ArrayList<>();
        h.solutionAnswers = question -> answer;
        return h;
    }

    private static List<Way> run(RoutingHelperHarness h) {
        h.chooseLegs(() -> h.proposeLegs(() -> { }));
        return StopLegConnector.routeWays(h.members);
    }

    @Test
    void aConnectedLegOfAnotherRouteCanBeTaken() throws Exception {
        route(1000, "12", first, detour1, detour2, last);
        route(1001, "14", first, detour1, detour2, last);
        RoutingHelperHarness h = helper(route(1002, "1", first, direct, last), 1);
        assertEquals(List.of(first, detour1, detour2, last), run(h));
        assertEquals(1, h.comparedLegs.size());
        assertEquals("lines 12, 14", LegSolutions.lines(h.comparedLegs.get(0).others().get(0).routes()));
        assertEquals(List.of(), h.askedLegs, "the mapper chose already");
        assertEquals(List.of(), h.offeredRemovals, "what it takes the place of goes without asking");
    }

    @Test
    void keepingItsOwnWaysIsAskedOnce() throws Exception {
        route(1000, "12", first, detour1, detour2, last);
        Relation route = route(1002, "1", first, direct, last);
        RoutingHelperHarness h = helper(route, 0);
        assertEquals(List.of(first, direct, last), run(h));
        assertEquals(1, h.comparedLegs.size());
        assertEquals(List.of(first, direct, last), run(h));
        assertEquals(1, h.comparedLegs.size(), "not again");
    }

    @Test
    void aProposedLegIsComparedToo() throws Exception {
        route(1000, "12", first, detour1, detour2, last);
        RoutingHelperHarness proposed = helper(route(1002, "1", first, last), 0);
        assertEquals(List.of(first, direct, last), run(proposed), "the path the helper found itself");
        assertEquals(List.of(), proposed.askedLegs, "not a second question about the same leg");
        RoutingHelperHarness other = helper(route(1003, "2", first, last), 1);
        assertEquals(List.of(first, detour1, detour2, last), run(other));
        RoutingHelperHarness none = helper(route(1004, "3", first, last), -1);
        run(none);
        assertEquals(List.of(), none.askedLegs, "the walk finds that gap itself");
    }

    @Test
    void theRoutesWithoutTheChosenSolutionAreOpened() throws Exception {
        Way detour3 = way(detour1.firstNode(), detour2.lastNode());
        Relation twelve = route(1000, "12", first, detour1, detour2, last);
        Relation fourteen = route(1001, "14", first, detour1, detour2, last);
        Relation sixteen = route(1003, "16", first, detour3, last);

        RoutingHelperHarness other = helper(route(1002, "1", first, direct, last), 1);
        run(other);
        assertEquals(Map.of(sixteen, Set.of(detour3)), other.openedRoutes, "12 and 14 have what was chosen");
        assertEquals(Set.of(3), DifferingRoutes.rows(sixteen, Set.of(detour3)));

        RoutingHelperHarness own = helper(route(1004, "2", first, last), 0);
        run(own);
        assertEquals(Map.of(twelve, Set.of(detour1, detour2), fourteen, Set.of(detour1, detour2),
            sixteen, Set.of(detour3)), own.openedRoutes, "what was proposed for this route");

        RoutingHelperHarness none = helper(route(1005, "3", first, last), -1);
        run(none);
        assertEquals(Map.of(), none.openedRoutes, "nothing was chosen");
    }

    @Test
    void onlyConnectedLegsOfTheSameModeCount() throws Exception {
        route(1000, "12", first, detour1, last);
        route(1001, "13", first, detour1, detour2, last).put("route", "tram");
        route(1003, "14", first, direct, last);
        RoutingHelperHarness h = helper(route(1002, "1", first, direct, last), 1);
        assertEquals(List.of(first, direct, last), run(h));
        assertEquals(List.of(), h.comparedLegs);
    }

    @Test
    void theLabelsCompareWithTheTracksOfBothRoutes() {
        Relation own = route(1002, "1", first, direct, last);
        own.put("gtfs:shape_id", "straight");
        Relation other = route(1000, "12", first, detour1, detour2, last);
        other.put("gtfs:shape_id", "round");
        TrackEntry straight = new TrackEntry("straight", List.of(new LatLon(51.0, 4.0), new LatLon(51.0, 4.006)));
        TrackEntry round = new TrackEntry("round", List.of(new LatLon(51.0, 4.0), new LatLon(51.0, 4.002),
            new LatLon(51.0015, 4.003), new LatLon(51.0, 4.004), new LatLon(51.0, 4.006)));
        List<LegSolutions.Solution> solutions = List.of(new LegSolutions.Solution(List.of(first, direct, last), List.of()),
            new LegSolutions.Solution(List.of(first, detour1, detour2, last), List.of(other)));

        List<String> labels = LegSolutions.labels(own, solutions, "This route now", List.of(straight, round));
        assertTrue(labels.get(0).startsWith("This route now: 3 ways, "), labels.get(0));
        assertTrue(labels.get(0).contains("100% on the GPX track of this route"), labels.get(0));
        assertFalse(labels.get(0).contains("100% on the GPX track of line 12"), labels.get(0));
        assertTrue(labels.get(1).startsWith("line 12: 4 ways, "), labels.get(1));
        assertTrue(labels.get(1).contains("100% on the GPX track of line 12"), labels.get(1));
        assertFalse(labels.get(1).contains("100% on the GPX track of this route"), labels.get(1));
        assertFalse(LegSolutions.labels(own, solutions, "x", List.of()).get(0).contains("GPX"));
    }
}
