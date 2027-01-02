// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Two stops with a short road and a detour between them. A route that a mapper sent over the detour teaches the
 * routing helper to send the next route between the same stops that way too.
 */
class LearnedHopsTest {
    private DataSet ds;
    private long nextId = 1;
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

    private Relation route(long id, Way... ways) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        r.put("public_transport:version", "2");
        List<RelationMember> members = new ArrayList<>();
        members.add(new RelationMember("platform", stopA));
        members.add(new RelationMember("platform", stopB));
        for (Way w : ways) {
            members.add(new RelationMember("", w));
        }
        r.setMembers(members);
        ds.addPrimitive(r);
        return r;
    }

    private List<Way> between(Relation r) {
        StopLegConnector.Plan plan = StopLegConnector.plan(r, null);
        assertEquals(1, plan.legs().size());
        assertTrue(plan.legs().get(0).found());
        return plan.legs().get(0).ways();
    }

    @Test
    void theNextRouteTakesTheWaysOfTheRouteThatWasFixed() {
        Relation next = route(1001, first, last);
        assertEquals(List.of(direct), between(next), "nothing learned yet: the shortest way");

        Relation fixed = route(1000, first, detour1, detour2, last);
        List<LearnedHops.Hop> hops = LearnedHops.hopsOf(fixed, Double.NaN);
        assertEquals(1, hops.size());
        assertEquals(List.of(first.getUniqueId(), detour1.getUniqueId(), detour2.getUniqueId(), last.getUniqueId()),
            hops.get(0).wayIds());
        assertTrue(hops.get(0).persistent());
        assertFalse(hops.get(0).trusted());
        LearnedHops.learn(Map.of(fixed.getUniqueId(), hops));

        assertEquals(List.of(detour1, detour2), between(next));
        // what a route taught itself does not count for it
        assertNull(LearnedHops.between(stopA, first, stopB, last, fixed));
        assertNotNull(LearnedHops.between(stopA, first, stopB, last, next));
    }

    @Test
    void aRouteAlongItsGpxTrackIsTrustedAndWinsOverALaterOne() {
        Relation viaDetour = route(1000, first, detour1, detour2, last);
        TrackEntry track = new TrackEntry("detour", List.of(new LatLon(51.0, 4.0), new LatLon(51.0, 4.002),
            new LatLon(51.0015, 4.003), new LatLon(51.0, 4.004), new LatLon(51.0, 4.006)));
        double share = LearnedHops.gpxShare(viaDetour, List.of(track));
        assertTrue(share >= LearnedHops.TRUSTED_SHARE, "share " + share);
        Relation viaDirect = route(1001, first, direct, last);
        assertTrue(Double.isNaN(LearnedHops.gpxShare(viaDirect, List.of(track))),
            "a track that is not the route's own says nothing about it");

        LearnedHops.learn(Map.of(viaDetour.getUniqueId(), LearnedHops.hopsOf(viaDetour, share)));
        LearnedHops.learn(Map.of(viaDirect.getUniqueId(), LearnedHops.hopsOf(viaDirect, Double.NaN)));

        Relation next = route(1002, first, last);
        LearnedHops.Path path = LearnedHops.between(stopA, first, stopB, last, next);
        assertNotNull(path);
        assertTrue(path.trusted());
        assertEquals(List.of(detour1, detour2), path.ways());
        assertEquals(List.of(detour1, detour2), between(next));
    }

    @Test
    void aTrustedRunWinsOverAnUntrustedOneLearnedLater() {
        // learnedAt set by hand: in the test above, whether the clock ticks between the two learn() calls decided
        LearnedHops.Hop trusted = new LearnedHops.Hop(1000, 0, "n101", null, "n102", null,
            List.of(1L, 2L, 3L), 300, 1.0, 1_000);
        LearnedHops.Hop later = new LearnedHops.Hop(1001, 0, "n101", null, "n102", null,
            List.of(1L, 4L, 3L), 200, Double.NaN, 2_000);
        LearnedHops.learn(Map.of(1000L, List.of(trusted), 1001L, List.of(later)));

        List<LearnedHops.Run> runs = LearnedHops.runs(List.of("n101", "n102"), 0, null);
        assertEquals(List.of(1000L, 1001L), runs.stream().map(LearnedHops.Run::relationId).toList());
        assertTrue(runs.get(0).trusted());
    }

    @Test
    void aRouteThatLeavesItsOwnTrackTeachesNothing() {
        Relation viaDirect = route(1000, first, direct, last);
        viaDirect.put("gtfs:shape_id", "S1");
        TrackEntry own = new TrackEntry("line 1 (S1)", List.of(new LatLon(51.0, 4.0), new LatLon(51.0, 4.002),
            new LatLon(51.0015, 4.003), new LatLon(51.0, 4.004), new LatLon(51.0, 4.006)));
        double share = LearnedHops.gpxShare(viaDirect, List.of(own));
        assertTrue(share < LearnedHops.TRUSTED_SHARE, "share " + share);
    }

    /** The other route can have the side of the road for the other direction. */
    @Test
    void aPathAgainstAOnewayStreetIsNotLearned() {
        detour1.put("oneway", "-1");
        Relation wrong = route(1000, first, detour1, detour2, last);
        LearnedHops.learn(Map.of(wrong.getUniqueId(), LearnedHops.hopsOf(wrong, Double.NaN)));
        assertEquals(List.of(direct), between(route(1001, first, last)));
        detour1.remove("oneway");
        assertEquals(List.of(detour1, detour2), between(route(1002, first, last)));
    }
}
