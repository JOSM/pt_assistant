// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas.Area;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.validation.GpxDivergenceFix.Place;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** The places where a route runs beside its GPX track, and the areas where the track is imprecise. */
@BasicPreferences
@Projection
class GpxDivergenceFixTest {
    private static final String OLD_PREF = "pt_assistant.gpx.false_positive_bboxes";
    private final DataSet ds = new DataSet();

    @BeforeEach
    void noAreas() {
        GpxImpreciseAreas.remove(GpxImpreciseAreas.list());
    }

    /** Returns the point this many metres east and north of the start. */
    private static LatLon at(double x, double y) {
        return new LatLon(50.85 + y / 111_200, 4.35 + x / 70_200);
    }

    /** Returns a bus route over the points, with a way between every two. */
    private Relation route(double... xy) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        Node before = null;
        for (int i = 0; i < xy.length; i += 2) {
            Node node = new Node(at(xy[i], xy[i + 1]));
            ds.addPrimitive(node);
            if (before != null) {
                Way way = new Way();
                way.setNodes(List.of(before, node));
                way.put("highway", "residential");
                ds.addPrimitive(way);
                route.addMember(new RelationMember("", way));
            }
            before = node;
        }
        ds.addPrimitive(route);
        return route;
    }

    private static TrackEntry straight(String name, String feed) {
        return new TrackEntry(name, List.of(at(0, 0), at(20_000, 0)), feed);
    }

    /** Two bends of 40 m, 2 km apart. */
    private Relation twoBends(double metres) {
        return route(0, 0, 1000, 0, 1050, metres, 1100, 0, 3000, 0, 3050, metres, 3100, 0, 4000, 0);
    }

    private static List<TestError> warnings(Relation route, TrackEntry track) {
        return GpxItineraryChecker.checkReferenceTrack(new PTAssistantValidatorTest(), route, track);
    }

    @Test
    void eachPlaceIsMarkedOnItsOwn() {
        Relation route = twoBends(40);
        TrackEntry track = straight("Bus 1", "be-delijn");
        List<Place> places = GpxItineraryChecker.places(route, track);
        assertEquals(List.of(2, 2), places.stream().map(place -> place.ways().size()).toList());
        assertEquals(40, places.get(0).metres(), 1);

        GpxImpreciseAreas.add(track, false, places.get(0).points());

        assertEquals(1, GpxImpreciseAreas.list().size());
        assertTrue(GpxImpreciseAreas.longestSide(GpxImpreciseAreas.list().get(0).box()) < 150);
        List<Place> left = GpxItineraryChecker.places(route, track);
        assertEquals(List.of(places.get(1).ways()), left.stream().map(Place::ways).toList());

        GpxImpreciseAreas.add(track, false, left.get(0).points());
        assertTrue(warnings(route, track).isEmpty());
        GpxImpreciseAreas.remove(GpxImpreciseAreas.list());
        assertEquals(1, warnings(route, track).size());
    }

    @Test
    void aMarkIsForTheTrackOrForItsFeed() {
        Relation route = route(0, 0, 1000, 0, 1050, 40, 1100, 0, 2000, 0);
        TrackEntry track = straight("Bus 1", "be-delijn");
        TrackEntry other = straight("Bus 2", "be-delijn");
        TrackEntry otherFeed = straight("Bus 3", "sweden");
        TrackEntry noFeed = straight("Bus 4", null);
        GpxImpreciseAreas.add(track, false, GpxItineraryChecker.places(route, track).get(0).points());
        assertTrue(warnings(route, track).isEmpty());
        assertFalse(warnings(route, other).isEmpty());

        GpxImpreciseAreas.add(track, true, GpxItineraryChecker.places(route, other).get(0).points());
        assertTrue(warnings(route, other).isEmpty());
        assertFalse(warnings(route, otherFeed).isEmpty());
        assertFalse(warnings(route, noFeed).isEmpty());
    }

    @Test
    void aRouteThatIsFartherOffIsStillReported() {
        TrackEntry track = straight("Bus 1", "be-delijn");
        GpxImpreciseAreas.add(track, true,
            GpxItineraryChecker.places(route(0, 0, 1000, 0, 1050, 40, 1100, 0, 2000, 0), track).get(0).points());

        assertTrue(warnings(route(0, 0, 1000, 0, 1050, 50, 1100, 0, 2000, 0), track).isEmpty());
        assertFalse(warnings(route(0, 0, 1000, 0, 1050, 300, 1100, 0, 2000, 0), track).isEmpty());
    }

    @Test
    void aLongStretchGetsSmallAreas() {
        double[] xy = new double[2 * 41];
        for (int i = 0; i <= 40; i++) {
            xy[2 * i] = i * 100;
            xy[2 * i + 1] = 30;
        }
        Relation route = route(xy);
        TrackEntry track = straight("Bus 1", "be-delijn");
        List<Place> places = GpxItineraryChecker.places(route, track);
        assertEquals(1, places.size());

        GpxImpreciseAreas.add(track, true, places.get(0).points());

        List<Area> areas = GpxImpreciseAreas.list();
        assertEquals(9, areas.size());
        assertTrue(areas.stream().allMatch(area -> GpxImpreciseAreas.longestSide(area.box()) < 620));
        assertTrue(warnings(route, track).isEmpty());
        GpxImpreciseAreas.add(track, true, places.get(0).points());
        assertEquals(areas, GpxImpreciseAreas.list(), "not twice");
    }

    @Test
    void smallAreasOfOlderVersionsAreKeptAndLargeOnesDropped() {
        LatLon from = at(980, -10);
        LatLon to = at(1120, 60);
        Config.getPref().putList(OLD_PREF, Arrays.asList(
            "Bus 1: A -> B (x:1)|" + from.lat() + "," + from.lon() + "," + to.lat() + "," + to.lon(),
            "Bus 2|50.8,4.3,50.9,4.5", "Bus 3|nonsense", "nonsense"));

        List<Area> areas = GpxImpreciseAreas.list();

        assertEquals(List.of("Bus 1: A -> B (x:1)"), areas.stream().map(Area::name).toList());
        assertTrue(Config.getPref().getList(OLD_PREF).isEmpty());
        assertEquals(areas, GpxImpreciseAreas.list());
        assertTrue(warnings(route(0, 0, 1000, 0, 1050, 40, 1100, 0, 2000, 0), straight("Bus 1: A -> B (x:1)", null))
            .isEmpty());
        assertFalse(warnings(route(0, 0, 1000, 0, 1050, 40, 1100, 0, 2000, 0), straight("Bus 2", null)).isEmpty());
    }

    @Test
    void theFixMarksNothingItself() {
        List<TestError> errors = warnings(twoBends(40), straight("Bus 1", null));
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).isFixable());
        assertNull(errors.get(0).getFix());
        assertTrue(GpxImpreciseAreas.list().isEmpty());
    }

    @Test
    void warningsAreReplacedByWhatIsFoundNow() {
        Relation first = twoBends(40);
        Relation second = twoBends(45);
        first.put("gtfs:shape_id", "x:1");
        second.put("gtfs:shape_id", "x:2");
        List<TrackEntry> tracks = List.of(straight("Bus 1 (x:1)", "be-delijn"), straight("Bus 2 (x:2)", "be-delijn"));
        List<TestError> errors = new ArrayList<>();
        assertFalse(GpxDivergenceFix.checkAgain(errors, List.of(), List.of(), tracks));
        // JOSM takes a warning off the list after its fix; it has to come back
        assertTrue(GpxDivergenceFix.checkAgain(errors, List.of(first, second), List.of(), tracks));
        assertEquals(2, errors.size());

        GpxItineraryChecker.places(first, tracks.get(0))
            .forEach(place -> GpxImpreciseAreas.add(tracks.get(0), true, place.points()));
        assertTrue(GpxDivergenceFix.checkAgain(errors, List.of(), List.of(), tracks));
        assertTrue(errors.isEmpty(), "the area is for the tracks of both routes");
    }
}
