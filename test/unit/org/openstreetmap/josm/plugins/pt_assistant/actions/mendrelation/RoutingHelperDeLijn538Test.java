package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.LatLon;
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
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/**
 * The routing helper on a JOSM session of De Lijn 538: the roads along the GPX shapes of the four trips, and the
 * route relations as they were, one of them following another itinerary for part of the way.
 */
@BasicPreferences
class RoutingHelperDeLijn538Test {
    private static final String SESSION = "test/data/routing-helper-de-lijn-538.joz";
    /** Has another route's ways between Hagelstein and Keerbergen. */
    private static final long WRONG = 18497143L;
    /** Takes the shortcut, as its own GPX shape does. */
    private static final long RIGHT = 18497142L;

    @TempDir
    Path temp;

    private DataSet dataSet;
    private List<TrackEntry> tracks;

    @BeforeEach
    void loadSession() throws Exception {
        Config.setUrlsProvider(JosmUrls.getInstance());
        tracks = new ArrayList<>();
        try (ZipFile session = new ZipFile(SESSION)) {
            dataSet = RoutingHelperHarness.load(extract(session, "layers/02/data.osm"));
            for (String layer : new String[] {"03", "04", "05", "06"}) {
                tracks.addAll(GpxRouteComparison
                        .loadTracksFromFile(extract(session, "layers/" + layer + "/data.gpx").toFile()));
            }
        }
    }

    private Path extract(ZipFile session, String name) throws IOException {
        Path file = temp.resolve(name.replace('/', '-'));
        ZipEntry entry = session.getEntry(name);
        try (InputStream in = session.getInputStream(entry)) {
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    private Relation relation(long id) {
        return (Relation) dataSet.getPrimitiveById(id, OsmPrimitiveType.RELATION);
    }

    private static List<Way> routeWays(RoutingHelperHarness helper) {
        return helper.members.stream().filter(PublicTransportMendRelationAction::isRouteWayMember)
                .map(RelationMember::getWay).toList();
    }

    private static void assertContinuous(List<Way> ways) {
        for (int i = 1; i < ways.size(); i++) {
            Way previous = ways.get(i - 1);
            assertTrue(ways.get(i).getNodes().stream().anyMatch(previous::containsNode), "gap before way " + i);
        }
    }

    private static double metres(LatLon point, Way way) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 1; i < way.getNodesCount(); i++) {
            LatLon a = way.getNode(i - 1).getCoor();
            LatLon b = way.getNode(i).getCoor();
            for (int k = 0; k <= 20; k++) {
                best = Math.min(best, point.greatCircleDistance(new LatLon(
                        a.lat() + (b.lat() - a.lat()) * k / 20, a.lon() + (b.lon() - a.lon()) * k / 20)));
            }
        }
        return best;
    }

    @Test
    void replacesTheOtherItineraryByTheOneOnTheTrack() throws Exception {
        Relation relation = relation(WRONG);
        GpxGuide guide = GpxGuide.forRelation(relation, tracks);
        RoutingHelperHarness helper = RoutingHelperHarness.on(relation);
        helper.useGpx(guide.track());

        helper.startMending();

        assertTrue(helper.proposals.isEmpty() && helper.multiWayProposals.isEmpty(), "nothing is left to ask");
        List<Way> ways = routeWays(helper);
        assertContinuous(ways);
        assertEquals(ways.size(), new HashSet<>(ways).size(), "no way twice");
        double reached = 0;
        for (Way way : ways) {
            assertTrue(guide.followShare(List.of(way)) >= 0.5, "off the track: " + way.getUniqueId());
            double progress = guide.track().progressMetres(way.getNode(way.getNodesCount() / 2).getCoor());
            assertTrue(progress >= reached - 30, "goes back along the track at " + way.getUniqueId());
            reached = progress;
        }
        for (RelationMember member : helper.members) {
            if (member.getRole().startsWith("platform")) {
                LatLon stop = member.isNode() ? member.getNode().getCoor()
                        : new LatLon(member.getMember().getBBox().getCenter().lat(),
                                member.getMember().getBBox().getCenter().lon());
                assertTrue(ways.stream().anyMatch(way -> metres(stop, way) <= 40),
                        "stop not served: " + member.getMember().get("name"));
            }
        }
    }

    @Test
    void leavesTheRouteThatAlreadyFollowsItsTrackAlone() throws Exception {
        Relation relation = relation(RIGHT);
        RoutingHelperHarness helper = RoutingHelperHarness.on(relation);
        helper.useGpx(GpxGuide.forRelation(relation, tracks).track());
        List<Way> before = routeWays(helper);

        helper.startMending();

        assertEquals(before, routeWays(helper));
    }

    /** After leaving the roundabout, the next proposals have to start where the chosen exit ends. */
    @Test
    void goesOnFromTheFarEndOfTheExitOfARoundabout() throws Exception {
        Relation relation = relation(WRONG);
        List<RelationMember> members = new ArrayList<>(relation.getMembers());
        Set<Long> removed = Set.of(98590289L, 4992953L, 29387194L);
        members.removeIf(member -> member.isWay() && removed.contains(member.getMember().getUniqueId()));
        relation.setMembers(members);
        GpxGuide guide = GpxGuide.forRelation(relation, tracks);
        RoutingHelperHarness helper = RoutingHelperHarness.on(relation);
        helper.useGpx(guide.track());
        helper.callNextWay(0);

        // Nieuwstraat leaves the roundabout and is drawn away from it, Mechelsesteenweg follows it
        long exit = 4904090L;
        for (int step = 0; step < 24; step++) {
            List<List<Way>> options = helper.multiWayProposals.isEmpty() ? helper.proposals
                    : helper.multiWayProposals;
            List<Way> choice = options.stream()
                    .filter(option -> option.size() <= 3 && guide.followsPath(option)).findFirst().orElseThrow();
            helper.proposals.clear();
            helper.multiWayProposals.clear();
            helper.nextIndex = true;
            helper.getNextWayAfterSelection(choice);
            if (choice.get(choice.size() - 1).getUniqueId() == exit) {
                Way chosen = choice.get(choice.size() - 1);
                Node farEnd = chosen.lastNode();
                assertEquals(farEnd, helper.currentNode);
                List<List<Way>> next = helper.multiWayProposals.isEmpty() ? helper.proposals
                        : helper.multiWayProposals;
                assertTrue(!next.isEmpty() && next.stream().allMatch(option -> option.get(0).containsNode(farEnd)),
                        "proposals start at the end of the exit");
                return;
            }
        }
        throw new AssertionError("the exit of the roundabout was never chosen");
    }
}
