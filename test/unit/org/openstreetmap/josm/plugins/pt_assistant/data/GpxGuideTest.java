// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;

@BasicPreferences
class GpxGuideTest {
    /** A track going east along latitude 50 for roughly 1.4 km. */
    private static TrackEntry eastwardTrack() {
        return new TrackEntry("track", List.of(new LatLon(50.0, 4.0), new LatLon(50.0, 4.01), new LatLon(50.0, 4.02)));
    }

    @Test
    void measuresHowCloselyAWayFollowsTheTrack() {
        DataSet data = new DataSet();
        Node junction = node(data, 50.0, 4.0);
        Way along = way(data, junction, node(data, 50.0, 4.002));
        Way away = way(data, junction, node(data, 50.002, 4.0));
        GpxGuide guide = new GpxGuide(eastwardTrack());

        assertTrue(guide.deviation(along, junction) < 1.0);
        assertTrue(guide.follows(along, junction));
        assertFalse(guide.follows(away, junction));
        assertTrue(guide.deviation(away, junction) > 50.0);
    }

    @Test
    void measuresFromTheEntryNodeInEitherDirection() {
        DataSet data = new DataSet();
        Node farEnd = node(data, 50.01, 4.0);
        Node entry = node(data, 50.0, 4.0);
        Way way = way(data, farEnd, entry);

        assertTrue(new GpxGuide(eastwardTrack()).deviation(way, entry) > 50.0);
        assertTrue(new GpxGuide(eastwardTrack()).deviation(way, null) > 100.0);
    }

    @Test
    void tellsWhetherAWayGoesAlongOrAgainstTheTrack() {
        DataSet data = new DataSet();
        Node west = node(data, 50.0, 4.0);
        Node east = node(data, 50.0, 4.002);
        Way way = way(data, west, east);
        GpxGuide guide = new GpxGuide(eastwardTrack());

        assertEquals(1, guide.travelDirection(way, west));
        assertEquals(-1, guide.travelDirection(way, east));
        // a way that is off the track says nothing about the direction
        Way away = way(data, node(data, 50.002, 4.0), node(data, 50.002, 4.002));
        assertEquals(0, guide.travelDirection(away, away.firstNode()));
    }

    @Test
    void judgesWholePathsAgainstTheTrack() {
        DataSet data = new DataSet();
        Way on = way(data, node(data, 50.0, 4.0), node(data, 50.0, 4.005));
        Way off = way(data, node(data, 50.003, 4.0), node(data, 50.003, 4.005));
        GpxGuide guide = new GpxGuide(eastwardTrack());

        assertTrue(guide.followsPath(List.of(on)));
        assertFalse(guide.followsPath(List.of(on, off)));
        assertFalse(guide.followsPath(List.of(off)));
    }

    @Test
    void choosesTheVariantWhoseStopsTheRelationHasNotTheOneThatMerelyRunsNearby() {
        DataSet data = new DataSet();
        Relation relation = new Relation();
        data.addPrimitive(relation);
        // the relation takes the shortcut straight east, with a stop in the middle
        relation.addMember(new org.openstreetmap.josm.data.osm.RelationMember("",
                way(data, node(data, 50.0, 4.0), node(data, 50.0, 4.02))));
        relation.addMember(new org.openstreetmap.josm.data.osm.RelationMember("stop", node(data, 50.0, 4.01)));
        TrackEntry shortcut = new TrackEntry("shortcut", List.of(new LatLon(50.0, 4.0), new LatLon(50.0, 4.02)));
        // the other variant makes a detour to the north and does not pass the stop
        TrackEntry loop = new TrackEntry("loop", List.of(new LatLon(50.0, 4.0), new LatLon(50.01, 4.005),
                new LatLon(50.01, 4.015), new LatLon(50.0, 4.02)));

        assertEquals(shortcut, GpxGuide.forRelation(relation, List.of(loop, shortcut)).track());
        assertEquals(shortcut, GpxGuide.forRelation(relation, List.of(shortcut, loop)).track());
    }

    @Test
    void choosesTheTrackClosestToTheRelation() {
        DataSet data = new DataSet();
        Relation relation = new Relation();
        data.addPrimitive(relation);
        relation.addMember(new org.openstreetmap.josm.data.osm.RelationMember("",
                way(data, node(data, 50.0001, 4.0), node(data, 50.0001, 4.01))));
        TrackEntry far = new TrackEntry("far", List.of(new LatLon(51.0, 4.0), new LatLon(51.0, 4.02)));
        TrackEntry near = eastwardTrack();

        assertEquals(near, GpxGuide.forRelation(relation, List.of(far, near)).track());
        assertNull(GpxGuide.forRelation(relation, List.of(far)));
        assertNull(GpxGuide.forRelation(relation, List.of()));
    }

    @Test
    void cutsTheTrackIntoPiecesThatCoverAllOfIt() {
        List<Bounds> pieces = new GpxGuide(eastwardTrack()).downloadPieces(null, 500, 50);

        assertTrue(pieces.size() >= 3, "a 1.4 km track in 500 m pieces: " + pieces.size());
        for (LatLon point : eastwardTrack().points()) {
            assertTrue(pieces.stream().anyMatch(piece -> piece.contains(point)));
        }
        for (Bounds piece : pieces) {
            assertTrue((piece.getMaxLon() - piece.getMinLon()) * 71_000 < 700, "piece is small: " + piece);
        }
    }

    @Test
    void doesNotDownloadWhatIsAlreadyThere() {
        Area covered = new Area(new Rectangle2D.Double(3.99, 49.99, 0.015, 0.02));
        List<Bounds> pieces = new GpxGuide(eastwardTrack()).downloadPieces(covered, 500, 50);

        assertNotNull(pieces);
        assertTrue(pieces.stream().noneMatch(piece -> piece.getMaxLon() < 4.004), "the western part is covered");
        assertFalse(pieces.isEmpty(), "the eastern part is not");
        assertTrue(new GpxGuide(eastwardTrack()).downloadPieces(new Area(new Rectangle2D.Double(3.9, 49.9, 0.2, 0.2)),
                500, 50).isEmpty());
    }

    private static Node node(DataSet data, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        data.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet data, Node from, Node to) {
        Way way = new Way();
        way.setNodes(List.of(from, to));
        data.addPrimitive(way);
        return way;
    }

    /** A second run, with the pieces cut differently, asks for nothing that the first one downloaded. */
    @Test
    void aSecondRunWithOtherPiecesDownloadsNothingTwice() {
        GpxGuide guide = new GpxGuide(eastwardTrack());
        List<Bounds> first = guide.downloadPieces(null, 0, 1400, 150, 30);
        assertFalse(first.isEmpty());
        Area covered = new Area();
        first.forEach(b -> covered.add(new Area(b.asRect())));

        assertTrue(guide.downloadPieces(covered, 0, 1400, 100, 30).isEmpty(), "other piece lengths");
        assertTrue(guide.downloadPieces(covered, 230, 870, 150, 30).isEmpty(), "another stretch inside it");
        List<Bounds> beyond = guide.downloadPieces(covered, 0, 2000, 150, 30);
        assertTrue(beyond.isEmpty(), "the track ends at about 1.4 km, so nothing is left: " + beyond);
    }

    /** Only the stretch that is not downloaded yet is asked for, not a piece that is mostly there already. */
    @Test
    void onlyTheMissingStretchIsDownloaded() {
        GpxGuide guide = new GpxGuide(eastwardTrack());
        Area covered = new Area();
        guide.downloadPieces(null, 0, 700, 150, 30).forEach(b -> covered.add(new Area(b.asRect())));

        List<Bounds> rest = guide.downloadPieces(covered, 0, 1400, 150, 30);
        assertFalse(rest.isEmpty());
        for (Bounds b : rest) {
            assertTrue(b.getMinLon() > 4.0085, "starts near 700 m, not at the start: " + b);
        }
    }
}
