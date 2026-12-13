// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/**
 * Connecting De Lijn 538 (relation 18497143) stop by stop, in phases: first only the ways next to its stops are in
 * the route and loaded; then the roads between the stops are downloaded (answered from the session data) and the
 * legs must join up along the GPX track; finally the route as it was, with part of another itinerary in it, must get
 * that part proposed for removal.
 */
@BasicPreferences
class StopLegConnectorTest {
    private static final String SESSION = "test/data/routing-helper-de-lijn-538.joz";
    /** Has another route's ways between Hagelstein and Keerbergen. */
    private static final long ROUTE = 18497143L;

    @TempDir
    Path temp;

    private DataSet world;
    private Relation full;
    private GpxGuide guide;

    @BeforeEach
    void loadSession() throws Exception {
        Config.setUrlsProvider(JosmUrls.getInstance());
        List<TrackEntry> tracks = new ArrayList<>();
        try (ZipFile session = new ZipFile(SESSION)) {
            world = RoutingHelperHarness.load(extract(session, "layers/02/data.osm"));
            for (String layer : new String[] {"03", "04", "05", "06"}) {
                tracks.addAll(GpxRouteComparison
                    .loadTracksFromFile(extract(session, "layers/" + layer + "/data.gpx").toFile()));
            }
        }
        full = (Relation) world.getPrimitiveById(ROUTE, OsmPrimitiveType.RELATION);
        guide = GpxGuide.forRelation(full, tracks);
        assertNotNull(guide, "the route's GTFS shape is among the tracks");
    }

    private Path extract(ZipFile session, String name) throws IOException {
        Path file = temp.resolve(name.replace('/', '-'));
        ZipEntry entry = session.getEntry(name);
        try (InputStream in = session.getInputStream(entry)) {
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    /** A data set with only the route, its stops and those of its ways that {@code keep} accepts. */
    private static Relation loadedCopy(Relation route, Predicate<Way> keep) {
        DataSet loaded = new DataSet();
        Map<Long, Node> nodes = new HashMap<>();
        List<RelationMember> members = new ArrayList<>();
        for (RelationMember m : route.getMembers()) {
            if (m.isNode()) {
                members.add(new RelationMember(m.getRole(), copy(m.getNode(), nodes, loaded)));
            } else if (PublicTransportMendRelationAction.isRouteWayMember(m) && keep.test(m.getWay())) {
                Way w = m.getWay();
                Way c = new Way(w.getUniqueId(), w.getVersion());
                c.setKeys(w.getKeys());
                c.setNodes(w.getNodes().stream().map(n -> copy(n, nodes, loaded)).toList());
                loaded.addPrimitive(c);
                members.add(new RelationMember(m.getRole(), c));
            }
        }
        Relation r = new Relation(route.getUniqueId(), route.getVersion());
        r.setKeys(route.getKeys());
        r.setMembers(members);
        loaded.addPrimitive(r);
        return r;
    }

    private static Node copy(Node n, Map<Long, Node> nodes, DataSet loaded) {
        return nodes.computeIfAbsent(n.getUniqueId(), id -> {
            Node c = new Node(n);
            loaded.addPrimitive(c);
            return c;
        });
    }

    /** The ways next to a stop of the route: what the route still has after most of its ways were taken out. */
    private Relation onlyStopWays() {
        List<Node> stops = full.getMembers().stream().filter(RelationMember::isNode).map(RelationMember::getNode)
            .toList();
        return loadedCopy(full, w -> stops.stream()
            .anyMatch(s -> StopWayFinder.distanceMetres(s.getCoor(), w) <= StopLegConnector.STOP_WAY_METRES));
    }

    private void assertFollowsTheTrack(List<Way> ways) {
        assertTrue(StopLegConnector.continuous(ways), "the route joins up");
        assertEquals(ways.size(), new HashSet<>(ways).size(), "no way twice");
        for (Way w : ways) {
            assertTrue(guide.followShare(List.of(w)) >= StopLegConnector.FOLLOW_SHARE,
                "off the track: " + w.getUniqueId() + " " + w.get("name"));
        }
    }

    /** Phase 1: only the stops' ways are loaded. Each stop has its way, and the roads between them are asked for. */
    private RoutingHelperHarness helperOn(Relation route) throws Exception {
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.useGpx(guide.track());
        h.onFly = true;
        h.apiSimulator = RoutingHelperHarness.apiFrom(world, route.getDataSet());
        return h;
    }

    private static List<RelationMember> rows(RoutingHelperHarness h) {
        List<RelationMember> out = new ArrayList<>();
        for (int i = 0; i < h.memberTableModel.getRowCount(); i++) {
            out.add(h.memberTableModel.getValue(i));
        }
        return out;
    }

    /**
     * Phase 4: the routing helper itself, started on the route with only the stops' ways: it downloads the roads
     * between the stops, proposes each leg, and the route it walks next follows the track.
     */
    @Test
    void phase4TheRoutingHelperConnectsTheStopsBeforeWalking() throws Exception {
        Relation route = onlyStopWays();
        RoutingHelperHarness h = helperOn(route);
        boolean[] walked = {false};
        h.connectStops(() -> walked[0] = true);

        assertTrue(walked[0], "the walk goes on afterwards");
        assertFalse(h.apiDownloads.isEmpty(), "the roads between the stops were downloaded");
        assertEquals(1, h.askedLegs.size(), "\"Add all\" at the first leg takes the others without asking");
        assertFollowsTheTrack(StopLegConnector.routeWays(h.members));
        assertEquals(h.members, rows(h), "the editor's member list shows the same");
        assertEquals(route.getMembers().stream().filter(m -> !m.isWay()).toList(),
            h.members.stream().filter(m -> !m.isWay()).toList());
    }

    /** Phase 4, a leg skipped: the route keeps what it had between those two stops, the others are added. */
    @Test
    void phase4ASkippedLegKeepsTheRoutesOwnWays() throws Exception {
        Relation route = onlyStopWays();
        RoutingHelperHarness h = helperOn(route);
        h.legAnswers = leg -> leg.from().name().contains("Sint-Ursula")
            ? PublicTransportMendRelationAction.LegAnswer.SKIP : PublicTransportMendRelationAction.LegAnswer.ADD;
        h.connectStops(() -> { });

        assertTrue(h.askedLegs.size() > 1, "every leg is asked about");
        StopLegConnector.LegPlan skipped = h.askedLegs.stream()
            .filter(l -> l.from().name().contains("Sint-Ursula")).findFirst().orElseThrow();
        List<Way> ways = StopLegConnector.routeWays(h.members);
        for (Way w : skipped.ways()) {
            assertFalse(ways.contains(w) && !skipped.replaced().contains(w), "not added: " + w.getUniqueId());
        }
        for (StopLegConnector.LegPlan leg : h.askedLegs) {
            if (leg != skipped) {
                assertTrue(ways.containsAll(leg.ways()), "added: " + leg.from().name() + " -> " + leg.to().name());
            }
        }
        int from = ways.indexOf(skipped.from().way());
        assertEquals(skipped.to().way(), ways.get(from + 1 + skipped.replaced().size()),
            "the gap stays where it was, for the walk to deal with");
    }

    /** Phase 4 on the route as it was: the ways leaving the track are offered, and those go. */
    @Test
    void phase4TheHelperRemovesWhatLeavesTheTrack() throws Exception {
        Relation route = loadedCopy(full, w -> true);
        RoutingHelperHarness h = helperOn(route);
        h.connectStops(() -> { });

        assertTrue(h.offeredRemovals.stream().anyMatch(w -> w.getUniqueId() == 520502066L));
        List<Way> ways = StopLegConnector.routeWays(h.members);
        // a short bit on the track within the other itinerary goes with it
        assertTrue(h.offeredRemovals.stream().anyMatch(w -> w.getUniqueId() == 147373387L));
        assertFalse(ways.stream().anyMatch(w -> w.getUniqueId() == 147373387L));
        assertFollowsTheTrack(ways);
        assertEquals(h.members, rows(h));
    }

    /**
     * Data loaded by id, as "Do all" does, records no downloaded area; JOSM then counts every way as inside it, and
     * the helper never downloaded the roads next to the route's ways.
     */
    @Test
    void withoutADownloadedAreaTheRoadsAroundAWayAreDownloaded() {
        Relation route = onlyStopWays();
        Way way = StopLegConnector.routeWays(route.getMembers()).get(0);
        assertTrue(PublicTransportMendRelationAction.needsDownloadAround(way));
        BBox box = way.getBBox();
        route.getDataSet().addDataSource(new DataSource(new Bounds(box.getBottomRightLat() - 0.01,
            box.getTopLeftLon() - 0.01, box.getTopLeftLat() + 0.01, box.getBottomRightLon() + 0.01), "test"));
        assertFalse(PublicTransportMendRelationAction.needsDownloadAround(way));
    }

    @Test
    void phase1OnlyTheStopsWaysAreLoaded() {
        Relation route = onlyStopWays();
        List<StopLegConnector.Anchor> anchors = StopLegConnector.anchors(route, guide);
        assertTrue(anchors.size() > 10, "the stops have their ways: " + anchors.size());
        for (StopLegConnector.Anchor a : anchors) {
            assertTrue(a.way().getDataSet() == route.getDataSet());
        }

        StopLegConnector.Plan plan = StopLegConnector.plan(route, guide);
        assertTrue(plan.legs().stream().anyMatch(l -> !l.found()), "without the roads between, legs are missing");

        List<Bounds> needed = StopLegConnector.downloadsNeeded(route, anchors, guide);
        assertFalse(needed.isEmpty());
        for (StopLegConnector.LegPlan leg : plan.legs()) {
            if (!leg.existing()) {
                assertTrue(needed.stream().anyMatch(b -> b.contains(leg.from().way().getBBox().getCenter())
                    && b.contains(leg.to().way().getBBox().getCenter())),
                    "the roads between " + leg.from().name() + " and " + leg.to().name() + " are asked for");
            }
        }
    }

    /** Phase 2: the roads between the stops arrive; every leg joins up along the track, in the order of the stops. */
    @Test
    void phase2AfterTheDownloadsTheLegsFollowTheTrack() {
        Relation route = onlyStopWays();
        List<StopLegConnector.Anchor> anchors = StopLegConnector.anchors(route, guide);
        var api = RoutingHelperHarness.apiFrom(world, route.getDataSet());
        StopLegConnector.downloadsNeeded(route, anchors, guide).forEach(api);

        StopLegConnector.Plan plan = StopLegConnector.plan(route, guide);
        List<StopLegConnector.LegPlan> missing = plan.legs().stream().filter(l -> !l.found()).toList();
        assertTrue(missing.isEmpty(), "legs not found: " + missing.stream()
            .map(l -> l.from().name() + " -> " + l.to().name()).toList());
        assertFalse(plan.added().isEmpty());
        assertFollowsTheTrack(plan.chain());
        double reached = -1;
        for (StopLegConnector.Anchor a : plan.anchors()) {
            double progress = guide.track().progressMetres(a.way().getNode(a.way().getNodesCount() / 2).getCoor());
            assertTrue(progress >= reached - 100, "stops in the order of the track: " + a.name());
            reached = Math.max(reached, progress);
        }

        List<RelationMember> members = StopLegConnector.apply(route, plan, plan.newLegs(), plan.removed());
        assertFollowsTheTrack(StopLegConnector.routeWays(members));
        assertEquals(route.getMembers().stream().filter(m -> !m.isWay()).toList(),
            members.stream().filter(m -> !m.isWay()).toList(), "the stops stay as they are, in their order");
    }

    /**
     * Phase 3: the route as it was, with another itinerary between Hagelstein and Keerbergen, and everything
     * loaded. That part is proposed for removal, and the legs take the track instead.
     */
    @Test
    void phase3WaysLeavingTheTrackAreProposedForRemoval() {
        Relation route = loadedCopy(full, w -> true);
        var api = RoutingHelperHarness.apiFrom(world, route.getDataSet());
        StopLegConnector.downloadsNeeded(route, StopLegConnector.anchors(route, guide), guide).forEach(api);

        StopLegConnector.Plan plan = StopLegConnector.plan(route, guide);
        assertFalse(plan.offTrack().isEmpty(), "the other itinerary leaves the track");
        assertTrue(plan.offTrack().stream().anyMatch(w -> w.getUniqueId() == 520502066L),
            "Berlaarbaan, a third of it on the track, is proposed too");
        for (Way w : plan.offTrack()) {
            assertTrue(plan.removed().contains(w));
            assertTrue(guide.followShare(List.of(w)) < StopLegConnector.FOLLOW_SHARE
                || w.getLength() <= StopLegConnector.MAX_ISLAND_METRES, "off the track, or a short bit within: "
                + w.getUniqueId());
        }
        List<Way> before = StopLegConnector.routeWays(route.getMembers());
        long offBefore = before.stream().filter(w -> guide.followShare(List.of(w)) < StopLegConnector.FOLLOW_SHARE)
            .count();
        assertTrue(offBefore > 0);

        List<RelationMember> members = StopLegConnector.apply(route, plan, plan.newLegs(), plan.removed());
        assertFollowsTheTrack(StopLegConnector.routeWays(members));
    }
}
