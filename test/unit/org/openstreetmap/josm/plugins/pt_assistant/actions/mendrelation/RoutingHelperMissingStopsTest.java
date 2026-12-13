// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/**
 * The routing helper started on a route of De Lijn 538 whose stops partly have no roads loaded around them, in two
 * phases: first nothing is loaded near those stops, then the helper's download around them is answered from the full
 * session data, as Overpass would, and the roads must be there for the route and its network model.
 */
@BasicPreferences
class RoutingHelperMissingStopsTest {
    private static final String SESSION = "test/data/routing-helper-de-lijn-538.joz";
    /** Follows its own GPX shape. */
    private static final long ROUTE = 18497142L;

    @TempDir
    Path temp;

    /** Everything in the session: what a download can bring. */
    private DataSet world;
    /** What is loaded when the helper starts: the route, its stops and the middle third of its ways. */
    private DataSet loaded;
    private Relation route;

    @org.junit.jupiter.api.AfterEach
    void forgetOverpassFailure() {
        OverpassStatus.reset();
    }

    @BeforeEach
    void loadSession() throws Exception {
        OverpassStatus.reset();
        Config.setUrlsProvider(JosmUrls.getInstance());
        try (ZipFile session = new ZipFile(SESSION)) {
            world = RoutingHelperHarness.load(extract(session, "layers/02/data.osm"));
        }
        Relation full = (Relation) world.getPrimitiveById(ROUTE, OsmPrimitiveType.RELATION);
        List<Integer> wayIndices = new ArrayList<>();
        for (int i = 0; i < full.getMembersCount(); i++) {
            if (PublicTransportMendRelationAction.isRouteWayMember(full.getMember(i))) {
                wayIndices.add(i);
            }
        }
        int from = wayIndices.get(wayIndices.size() / 3);
        int to = wayIndices.get(2 * wayIndices.size() / 3);

        loaded = new DataSet();
        Map<Long, Node> nodes = new HashMap<>();
        List<RelationMember> members = new ArrayList<>();
        for (int i = 0; i < full.getMembersCount(); i++) {
            RelationMember m = full.getMember(i);
            if (m.isNode()) {
                members.add(new RelationMember(m.getRole(), copy(m.getNode(), nodes)));
            } else if (m.isWay() && PublicTransportMendRelationAction.isRouteWayMember(m) && i >= from && i <= to) {
                Way w = m.getWay();
                Way c = new Way(w.getUniqueId(), w.getVersion());
                c.setKeys(w.getKeys());
                c.setNodes(w.getNodes().stream().map(n -> copy(n, nodes)).toList());
                loaded.addPrimitive(c);
                members.add(new RelationMember(m.getRole(), c));
            }
        }
        route = new Relation(full.getUniqueId(), full.getVersion());
        route.setKeys(full.getKeys());
        route.setMembers(members);
        loaded.addPrimitive(route);
    }

    private Node copy(Node n, Map<Long, Node> nodes) {
        return nodes.computeIfAbsent(n.getUniqueId(), id -> {
            Node c = new Node(n);
            loaded.addPrimitive(c);
            return c;
        });
    }

    private Path extract(ZipFile session, String name) throws IOException {
        Path file = temp.resolve(name.replace('/', '-'));
        ZipEntry entry = session.getEntry(name);
        try (InputStream in = session.getInputStream(entry)) {
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    private RelationMember memberOf(Node stop) {
        return route.getMembers().stream().filter(m -> m.getMember() == stop).findFirst().orElseThrow();
    }

    /** Phase 1: the stops without roads around them are found and proposed for the download, and only those. */
    @Test
    void phase1TheStopsWithoutRoadsAreProposed() throws Exception {
        List<Node> missing = PublicTransportMendRelationAction.stopsWithoutWays(route);
        assertFalse(missing.isEmpty(), "a third of the ways on either side is not loaded");
        for (Node stop : missing) {
            assertNull(StopWayFinder.find(route, memberOf(stop)), "no road is loaded near " + stop.getName());
        }
        Trip trip = PtNetwork.forDataSet(loaded).trip(route);
        for (StopVisit v : trip.visits()) {
            if (missing.contains(v.stop().primitive())) {
                assertFalse(v.placed(), "the model cannot place " + v.stop().name() + " yet");
            }
        }

        List<org.openstreetmap.josm.data.Bounds> boxes = PublicTransportMendRelationAction.boxesAround(missing,
            PublicTransportMendRelationAction.STOP_BOX_METRES);
        assertEquals(missing.size(), boxes.size());
        for (int i = 0; i < missing.size(); i++) {
            assertTrue(boxes.get(i).contains(missing.get(i).getCoor()), "the box covers " + missing.get(i).getName());
        }
        // the stops that have their roads are far enough from the boxes not to be downloaded again for them
        long servedInside = route.getMembers().stream().filter(RelationMember::isNode).map(RelationMember::getNode)
            .filter(n -> !missing.contains(n))
            .filter(n -> boxes.stream().anyMatch(b -> b.contains(n.getCoor()))).count();
        assertTrue(servedInside <= 2, "at most a neighbouring stop shares a box: " + servedInside);
    }

    /**
     * Phase 2: the helper's own start, with the downloads from the OSM API answered from the session data. The roads near every stop
     * that had none are then in the route's data set, and the network model built on it sees them.
     */
    @Test
    void phase2AfterTheDownloadTheRoadsNearTheStopsAreThere() throws Exception {
        List<Node> missing = PublicTransportMendRelationAction.stopsWithoutWays(route);
        PtNetwork before = PtNetwork.forDataSet(loaded);

        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.missingStops = missing;
        h.aroundMissingStops = true;
        h.onFly = true;
        h.apiSimulator = RoutingHelperHarness.apiFrom(world, loaded);
        h.downloadEntireArea();

        assertTrue(h.queries.isEmpty(), "no Overpass query: it is heavy, and when the server is busy it fails");
        assertEquals(missing.size(), h.startDownloads().size(), "one small area around each stop without a way");
        for (int i = 0; i < missing.size(); i++) {
            assertTrue(h.startDownloads().get(i).contains(missing.get(i).getCoor()));
            assertTrue(h.startDownloads().get(i).getArea() < 0.0001, "a small area");
        }
        for (Node stop : missing) {
            Way way = StopWayFinder.find(route, memberOf(stop));
            assertNotNull(way, "a road near " + stop.getName() + " was downloaded");
            assertTrue(way.getDataSet() == loaded, "into the route's own data set");
        }
        PtNetwork after = PtNetwork.forDataSet(loaded);
        assertTrue(after != before, "the network model is rebuilt after the download");
        assertTrue(PublicTransportMendRelationAction.stopsWithoutWays(route).size() <= missing.size());
    }
    /**
     * Phase 3: "Around Stops" asks Overpass, which fails. The roads then come from the OSM API, around the same
     * points, and the rest of the session does not ask Overpass again.
     */
    @Test
    void phase3WhenOverpassFailsTheOsmApiIsUsedForTheRestOfTheSession() throws Exception {
        List<Node> missing = PublicTransportMendRelationAction.stopsWithoutWays(route);
        long stopNodes = route.getMembers().stream().filter(RelationMember::isNode).count();

        RoutingHelperHarness first = RoutingHelperHarness.on(route);
        first.missingStops = List.of();
        first.aroundStops = true;
        first.onFly = true;
        first.overpassFails = true;
        first.apiSimulator = RoutingHelperHarness.apiFrom(world, loaded);
        first.downloadEntireArea();

        assertEquals(1, first.queries.size(), "Overpass was asked");
        assertEquals(stopNodes, first.startDownloads().size(), "then the OSM API, around every stop");
        assertFalse(OverpassStatus.usable(), "the failure is remembered");
        for (Node stop : missing) {
            assertNotNull(StopWayFinder.find(route, memberOf(stop)), "a road near " + stop.getName());
        }

        RoutingHelperHarness second = RoutingHelperHarness.on(route);
        second.missingStops = List.of();
        second.aroundStops = true;
        second.onFly = true;
        second.apiSimulator = RoutingHelperHarness.apiFrom(world, loaded);
        second.downloadEntireArea();

        assertTrue(second.queries.isEmpty(), "Overpass is not asked again in this session");
        assertEquals(stopNodes, second.startDownloads().size());
    }
}
