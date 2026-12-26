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
        String log = h.journal().text();
        long legLines = h.journal().entries().stream().filter(entry -> entry.what().startsWith("Leg ")).count();
        assertTrue(legLines > 1, "each leg that was added has its own line, also those not asked about: " + log);
        assertTrue(log.contains("\"Add all\" at leg 1 of"), log);
        // the legs the mapper did not see come with the reason they were added; the one they accepted has no line
        assertTrue(log.contains("is served after"), log);
        assertFalse(log.contains("Leg 1 of"), log);
        assertFalse(log.contains("you "), log);
        assertTrue(h.bubbles.stream().anyMatch(bubble -> bubble.contains("without asking")), h.bubbles.toString());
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
     * The walk downloads only at a loose end: where no other suitable way joins the loaded roads. Data loaded by id,
     * as "Do all" does, records no downloaded area, so the ends count as not downloaded; an end that other ways join
     * needs nothing, and neither does one downloaded around already.
     */
    @Test
    void theWalkDownloadsOnlyWhereTheLoadedRoadsStop() {
        Relation route = onlyStopWays();
        Way way = StopLegConnector.routeWays(route.getMembers()).get(0);
        List<Node> ends = PublicTransportMendRelationAction.looseEnds(route, way, java.util.Set.of());
        assertFalse(ends.isEmpty(), "only the stops' ways are loaded: nothing joins them");
        assertTrue(PublicTransportMendRelationAction.looseEnds(route, way, new HashSet<>(ends)).isEmpty(),
            "not twice");
        BBox box = way.getBBox();
        route.getDataSet().addDataSource(new DataSource(new Bounds(box.getBottomRightLat() - 0.01,
            box.getTopLeftLon() - 0.01, box.getTopLeftLat() + 0.01, box.getBottomRightLon() + 0.01), "test"));
        assertTrue(PublicTransportMendRelationAction.looseEnds(route, way, java.util.Set.of()).isEmpty(),
            "downloaded around before");

        Relation all = loadedCopy(full, w -> true);
        RoutingHelperHarness.apiFrom(world, all.getDataSet()).accept(new Bounds(-89, -179, 89, 179));
        for (Way w : StopLegConnector.routeWays(all.getMembers())) {
            boolean deadEnd = w.firstNode().getParentWays().size() == 1 || w.lastNode().getParentWays().size() == 1;
            if (!deadEnd) {
                assertTrue(PublicTransportMendRelationAction.looseEnds(all, w, java.util.Set.of()).isEmpty(),
                    "the roads joining " + w.getUniqueId() + " are loaded: no download");
            }
        }
    }

    /**
     * A stop that the route does not pass yet, but with its road loaded (the stop on the other side of the road from
     * one downloaded around before, say), needs no download.
     */
    @Test
    void aStopWithItsRoadLoadedIsNotAskedAbout() {
        Relation route = onlyStopWays();
        RoutingHelperHarness.apiFrom(world, route.getDataSet()).accept(new Bounds(-89, -179, 89, 179));
        List<Node> without = PublicTransportMendRelationAction.stopsWithoutWays(route);
        Relation sparse = loadedCopy(full, w -> false);
        List<Node> nothingLoaded = PublicTransportMendRelationAction.stopsNeedingRoads(sparse);
        assertFalse(nothingLoaded.isEmpty(), "with no road loaded, the stops need a download");
        assertTrue(PublicTransportMendRelationAction.stopsNeedingRoads(route).size() < without.size()
            || without.isEmpty(), "with the roads loaded, fewer");
        for (Node stop : PublicTransportMendRelationAction.stopsNeedingRoads(route)) {
            RelationMember m = route.getMembers().stream().filter(x -> x.getMember() == stop).findFirst().orElseThrow();
            assertTrue(StopWayFinder.candidates(route, m, StopLegConnector.STOP_WAY_METRES).isEmpty(),
                stop.getName() + " has a road loaded");
        }
    }

    /** When the loaded roads already connect the stops, nothing is downloaded between them. */
    @Test
    void whatTheLoadedRoadsConnectNeedsNoDownload() {
        Relation route = onlyStopWays();
        RoutingHelperHarness.apiFrom(world, route.getDataSet()).accept(new Bounds(-89, -179, 89, 179));
        assertTrue(StopLegConnector.downloadsNeeded(route, guide).isEmpty());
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

        List<Bounds> needed = StopLegConnector.downloadsNeeded(route, guide);
        assertFalse(needed.isEmpty());
        for (StopLegConnector.LegPlan leg : plan.legs()) {
            if (!leg.found()) {
                for (StopLegConnector.Anchor end : List.of(leg.from(), leg.to())) {
                    assertTrue(needed.stream().anyMatch(box -> box.contains(end.stop().getBBox().getCenter())),
                        "the corridor of " + leg.from().name() + " -> " + leg.to().name() + " reaches " + end.name());
                }
            }
        }
        assertSmall(needed);
    }

    /** No download is much more than the corridor along the track: a piece of it with 30 m on either side. */
    private static void assertSmall(List<Bounds> downloads) {
        for (Bounds b : downloads) {
            double height = b.getHeight() * 111_320;
            double width = b.getWidth() * 111_320 * Math.cos(Math.toRadians(b.getCenter().lat()));
            assertTrue(height <= 250 && width <= 250, String.format("a small area, not %.0f x %.0f m", width, height));
        }
    }

    /**
     * As after "Do all": every way of the route is loaded, but no downloaded area is recorded. The helper asks for
     * the roads around the stops without a way (30 m), then for a narrow corridor along the track where the route
     * does not join its stops up: never a big area.
     */
    @Test
    void afterDoAllOnlySmallAreasAreDownloaded() throws Exception {
        Relation route = loadedCopy(full, w -> true);
        List<Node> missing = PublicTransportMendRelationAction.stopsWithoutWays(route);
        assertFalse(missing.isEmpty());
        RoutingHelperHarness h = helperOn(route);
        h.missingStops = missing;
        h.aroundMissingStops = true;
        h.downloadEntireArea();

        // the stops without a way, and the places where the track goes with no road loaded
        assertTrue(h.startDownloads().size() >= missing.size(), "first the stops without a way");
        assertSmall(h.apiDownloads);
        assertFollowsTheTrack(StopLegConnector.routeWays(h.members));
    }

    /** Without a GPX track, the roads go from stop to stop: small areas, and none for stops far apart. */
    @Test
    void withoutATrackTheDownloadsGoFromStopToStop() {
        Relation route = onlyStopWays();
        List<Bounds> needed = StopLegConnector.downloadsNeeded(route, null);
        assertFalse(needed.isEmpty());
        for (Bounds b : needed) {
            assertTrue(b.getMin().greatCircleDistance(b.getMax()) < 1200, b.toString());
        }
        // all of it downloaded: nothing is asked for again
        needed.forEach(b -> route.getDataSet().addDataSource(new DataSource(b, "test")));
        assertEquals(List.of(), StopLegConnector.downloadsNeeded(route, null));
    }

    /** Without a GPX track the helper connects the stops too: it downloads the roads between them and proposes legs. */
    @Test
    void withoutATrackTheRoutingHelperConnectsTheStops() throws Exception {
        Relation route = onlyStopWays();
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.onFly = true;
        h.apiSimulator = RoutingHelperHarness.apiFrom(world, route.getDataSet());
        int[] before = StopLegConnector.connectedLegs(route, route.getMembers(), Map.of());
        boolean[] walked = {false};
        h.connectStops(() -> walked[0] = true);

        assertTrue(walked[0], "the walk goes on afterwards");
        assertFalse(h.apiDownloads.isEmpty(), "the roads between the stops were downloaded");
        int[] after = StopLegConnector.connectedLegs(route, h.members, Map.of());
        assertTrue(after[0] > before[0], before[0] + " -> " + after[0]);
        // one of them only by a road that is not near the straight line between the stops
        assertEquals(after[1], after[0], "every stop is connected to the next one");
        assertTrue(h.journal().text().contains("further around"), h.journal().text());
        assertTrue(h.apiDownloads.size() <= 20, "downloads: " + h.apiDownloads.size());
        assertEquals(h.members, rows(h), "the editor's member list shows the same");
    }

    /** The mapper did not want the roads between the stops: they are not downloaded. */
    @Test
    void withoutATrackNothingIsDownloadedIfTheMapperDoesNotWantIt() throws Exception {
        RoutingHelperHarness h = RoutingHelperHarness.on(onlyStopWays());
        h.onFly = true;
        h.downloadBetweenStops = false;
        h.apiSimulator = RoutingHelperHarness.apiFrom(world, h.relation.getDataSet());
        h.connectStops(() -> { });
        assertTrue(h.apiDownloads.isEmpty());
    }

    /** Phase 2: the roads between the stops arrive; every leg joins up along the track, in the order of the stops. */
    @Test
    void phase2AfterTheDownloadsTheLegsFollowTheTrack() {
        Relation route = onlyStopWays();
        List<StopLegConnector.Anchor> anchors = StopLegConnector.anchors(route, guide);
        var api = RoutingHelperHarness.apiFrom(world, route.getDataSet());
        StopLegConnector.downloadsNeeded(route, guide).forEach(api);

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
        StopLegConnector.downloadsNeeded(route, guide).forEach(api);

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

    /**
     * As in the recording of 2026-12-13: the helper downloads the roads between the stops, the legs still do not join
     * up (here: nothing arrives), and the helper is started again. It must not download the same stretches again,
     * even though the legs, and so the pieces, are the same or cut differently.
     */
    @Test
    void aSecondStartDoesNotDownloadTheSameRoadsAgain() {
        Relation route = onlyStopWays();
        DataSet data = route.getDataSet();
        List<Bounds> first = StopLegConnector.downloadsNeeded(route, guide);
        assertFalse(first.isEmpty());
        // downloaded, so the areas count as loaded, but no roads came back
        first.forEach(b -> data.addDataSource(new DataSource(b, "test")));

        assertTrue(StopLegConnector.plan(route, guide).legs().stream().anyMatch(l -> !l.found()),
            "the legs are still not connected");
        assertEquals(List.of(), StopLegConnector.downloadsNeeded(route, guide), "nothing is downloaded twice");
    }

    /** Neighbouring legs share the stretch around their common stop: it is asked for once. */
    @Test
    void neighbouringLegsDoNotAskForTheSameStretchTwice() {
        Relation route = onlyStopWays();
        List<Bounds> pieces = StopLegConnector.downloadsNeeded(route, guide);
        for (int i = 0; i < pieces.size(); i++) {
            for (int k = i + 1; k < pieces.size(); k++) {
                assertFalse(pieces.get(i).equals(pieces.get(k)), "the same piece twice: " + pieces.get(i));
            }
        }
    }
}
