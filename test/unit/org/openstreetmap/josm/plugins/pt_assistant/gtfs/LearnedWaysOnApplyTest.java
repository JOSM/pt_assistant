// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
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
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.spi.preferences.Config;

/** A route created from GTFS gets the ways that a route fixed earlier takes between the same stops. */
class LearnedWaysOnApplyTest {
    private final DataSet ds = new DataSet();
    private long nextId = 1;

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private Node node(double lat, double lon) {
        Node n = new Node(nextId++, 1);
        n.setCoor(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Node stop(String id, double lat, double lon) {
        Node n = node(lat, lon);
        n.put("highway", "bus_stop");
        n.put("public_transport", "platform");
        n.put("gtfs:stop_id", id);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way(nextId++, 1);
        w.put("highway", "residential");
        w.setNodes(List.of(nodes));
        ds.addPrimitive(w);
        return w;
    }

    @Test
    void newRouteGetsTheLearnedWaysOnce() {
        Node a = node(51.0, 4.000);
        Node b = node(51.0, 4.002);
        Node x = node(51.0015, 4.003);
        Node c = node(51.0, 4.004);
        Node d = node(51.0, 4.006);
        Node e = node(51.0, 4.008);
        Node f = node(51.0, 4.010);
        Way before = way(node(51.0, 3.998), a);
        Way w1 = way(a, b);
        way(b, c);
        Way w2 = way(b, x);
        Way w3 = way(x, c);
        Way w4 = way(c, d);
        Way w5 = way(d, e);
        Way w6 = way(e, f);
        Node s1 = stop("s1", 50.99995, 4.001);
        Node s2 = stop("s2", 50.99995, 4.005);
        Node s3 = stop("s3", 50.99995, 4.009);

        Relation fixed = new Relation(1000, 1);
        fixed.put("type", "route");
        fixed.put("route", "bus");
        fixed.put("public_transport:version", "2");
        List<RelationMember> members = new ArrayList<>();
        for (Node s : List.of(s1, s2, s3)) {
            members.add(new RelationMember("platform", s));
        }
        for (Way w : List.of(before, w1, w2, w3, w4, w5, w6)) {
            members.add(new RelationMember("", w));
        }
        fixed.setMembers(members);
        ds.addPrimitive(fixed);
        List<LearnedHops.Hop> hops = LearnedHops.hopsOf(fixed, Double.NaN);
        assertEquals(2, hops.size());
        LearnedHops.learn(Map.of(fixed.getUniqueId(), hops));

        GtfsRoute route = new GtfsRoute("r9", "9", "A - F", 3, "");
        GtfsVariant variant = new GtfsVariant("r9", List.of("s1", "s2", "s3"), 10, "sh9", "F");
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "", "One", s1.lat(), s1.lon()),
            "s2", new GtfsStop("s2", "", "Two", s2.lat(), s2.lon()),
            "s3", new GtfsStop("s3", "", "Three", s3.lat(), s3.lon()));
        assertTrue(GtfsOsmIntegrator.buildApplyVariantCommand(ds, route, variant, null, stops, null, false)
            .executeCommand());
        Relation created = ds.getRelations().stream().filter(r -> "r9".equals(r.get("gtfs:route_id")))
            .findFirst().orElseThrow();
        assertEquals(List.of(s1, s2, s3), created.getMembers().stream().filter(RelationMember::isNode)
            .map(RelationMember::getNode).toList());
        // from the first stop's way to the last stop's, each way once; not the way that leads up to the first stop
        assertEquals(List.of(w1, w2, w3, w4, w5, w6), created.getMembers().stream().filter(RelationMember::isWay)
            .map(RelationMember::getWay).toList());
        LearnedHops.learn(Map.of(fixed.getUniqueId(), List.of()));
    }
}
