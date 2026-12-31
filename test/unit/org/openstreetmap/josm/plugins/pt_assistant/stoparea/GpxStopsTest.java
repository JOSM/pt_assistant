// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.io.GpxReader;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.GpxStops.Mapped;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.GpxStops.Place;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link GpxStops}. The road runs from west to east along y = 0; x and y are in metres. */
class GpxStopsTest {
    private static final double LAT = 50.9;
    private static final double LON = 4.7;

    private DataSet ds;

    @BeforeAll
    static void initProjection() {
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void road() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        MappingAreas.use(List.of());
        ds = new DataSet();
        Way road = new Way();
        road.setNodes(List.of(node(-500, 0), node(500, 0)));
        road.put("highway", "tertiary");
        ds.addPrimitive(road);
    }

    private static LatLon at(double x, double y) {
        return new LatLon(LAT + GeometryUtils.latDeltaDegrees(y), LON + GeometryUtils.lonDeltaDegrees(x, LAT));
    }

    private Node node(double x, double y, String... tags) {
        Node n = new Node(at(x, y));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private static String point(String element, double x, double y, int second, String name) {
        LatLon p = at(x, y);
        return String.format(Locale.ROOT, "<%1$s lat=\"%2$.8f\" lon=\"%3$.8f\">%4$s%5$s</%1$s>", element, p.lat(), p.lon(),
            second < 0 ? "" : "<time>" + Instant.ofEpochSecond(1_700_000_000L + second) + "</time>",
            name == null ? "" : "<name><![CDATA[" + name + "]]></name>");
    }

    private static String stop(double x, double y, int second, String name) {
        return point("wpt", x, y, second, name);
    }

    /** A recording of a ride at 10 m/s along the road, from x = -400 at second 0, or back from x = 400. */
    private static GpxData ride(boolean east, boolean timed, String... waypoints) throws Exception {
        StringBuilder s = new StringBuilder("<?xml version=\"1.0\"?><gpx xmlns=\"http://www.topografix.com/GPX/1/1\" "
            + "version=\"1.1\" creator=\"OSMTracker for Android\">");
        Arrays.stream(waypoints).forEach(s::append);
        s.append("<trk><trkseg>");
        for (int t = 0; t <= 80; t++) {
            s.append(point("trkpt", (east ? 1 : -1) * (t * 10 - 400), 0, timed ? t : -1, null));
        }
        s.append("</trkseg></trk></gpx>");
        GpxReader reader = new GpxReader(new ByteArrayInputStream(s.toString().getBytes(StandardCharsets.UTF_8)));
        assertTrue(reader.parse(true));
        return reader.getGpxData();
    }

    private static List<String> names(List<Place> places) {
        return places.stream().map(p -> (p.stop() ? "+" : "-") + p.name()).toList();
    }

    @Test
    void whatWasRecordedAsAStopIsToldFromTheRest() throws Exception {
        String[] recorded = {"arrêt :cash ivoire", "plein", "Arrêt de bus", "arret : arrêt", "Bus stop (1.5m)",
            "Bushalte Kerkstraat (2,0m)", "Haltestelle: Rathaus", "Parada Mercado", "stop: Market", "Stop sign",
            "Stoppard Street", "Arrêté", "Arrêt sans indication", "START: Depot", ""};
        String[] waypoints = new String[recorded.length];
        for (int i = 0; i < recorded.length; i++) {
            waypoints[i] = stop(-380 + 50 * i, 0, 2 + 5 * i, recorded[i]);
        }

        assertEquals(List.of("+cash ivoire", "-plein", "+", "+", "+", "+Kerkstraat", "+Rathaus", "+Mercado", "+Market",
            "-Stop sign", "-Stoppard Street", "-Arrêté", "+"), names(GpxStops.read(List.of(ride(true, true, waypoints)))));
    }

    @Test
    void theSameStopOfSeveralRidesIsOnePlaceButTheOtherDirectionIsAnother() throws Exception {
        GpxData first = ride(true, true, stop(0, 0, 40, "Arrêt : Marché"));
        GpxData second = ride(true, true, stop(12, 3, 41, "arrêt"));
        GpxData third = ride(true, true, stop(24, 0, 42, "Arrêt : marché"));
        GpxData back = ride(false, true, stop(4, 0, 40, "Arrêt : Marché"));

        List<Place> places = GpxStops.read(List.of(first, second, third, back));

        assertEquals(List.of("+Marché", "+Marché"), names(places));
        assertEquals(3, places.get(0).times());
        assertEquals(1, places.get(1).times());
        assertEquals(1, places.get(0).heading().east(), 1e-6);
        assertEquals(-1, places.get(1).heading().east(), 1e-6);
        assertTrue(at(12, 1).greatCircleDistance(places.get(0).at()) < 1.5, "the middle");
    }

    @Test
    void thePlatformGoesBesideTheRoadWhereOneGetsOn() throws Exception {
        // recorded 2 m off the line of the road
        Place east = GpxStops.read(List.of(ride(true, true, stop(0, 2, 40, "arrêt")))).get(0);
        Place west = GpxStops.read(List.of(ride(false, true, stop(0, 2, 40, "arrêt")))).get(0);

        assertTrue(at(0, -5).greatCircleDistance(GpxStops.platformPlace(ds, east)) < 0.1);
        assertTrue(at(0, 5).greatCircleDistance(GpxStops.platformPlace(ds, west)) < 0.1);
        // without a road in the data: beside the waypoint
        assertTrue(at(0, -3).greatCircleDistance(GpxStops.platformPlace(new DataSet(), east)) < 0.1);
    }

    @Test
    void aRecordingWithoutTimesHasADirectionOnlyWhereItPassesOnce() throws Exception {
        assertNotNull(GpxStops.read(List.of(ride(true, false, stop(0, 0, -1, "arrêt")))).get(0).heading());

        GpxData there = ride(true, false, stop(0, 0, -1, "arrêt"));
        ride(false, false).getTracks().forEach(there::addTrack);
        Place unknown = GpxStops.read(List.of(there)).get(0);
        assertNull(unknown.heading());
        assertEquals(unknown.at(), GpxStops.platformPlace(ds, unknown), "it stays where it was recorded");
    }

    @Test
    void aStopThatIsMappedAlreadyIsFoundTheRightSideOfTheRoadFirst() throws Exception {
        Place place = GpxStops.read(List.of(ride(true, true, stop(0, 0, 40, "arrêt : Marché")))).get(0);
        assertNull(GpxStops.mapped(ds, place));

        Node across = node(2, 8, "highway", "bus_stop");
        Mapped far = GpxStops.mapped(ds, place);
        assertEquals(across, far.stop());
        assertTrue(far.otherSide());

        Node here = node(25, -8, "highway", "bus_stop", "name", "Marché");
        Mapped near = GpxStops.mapped(ds, place);
        assertEquals(here, near.stop());
        assertFalse(near.otherSide());
    }

    @Test
    void theTableProposesTheStopsThatAreNotMappedYet() throws Exception {
        node(-200, -6, "highway", "bus_stop");
        List<Place> places = GpxStops.read(List.of(ride(true, true, stop(-200, 0, 20, "arrêt : A"),
            stop(0, 0, 40, "arrêt : B"), stop(100, 0, 50, "Terminus C"))));
        List<Mapped> mapped = new ArrayList<>();
        places.forEach(p -> mapped.add(GpxStops.mapped(ds, p)));
        GpxStopsDialog.Model model = new GpxStopsDialog.Model(places, mapped);

        assertEquals(List.of("B"), model.chosen().stream().map(Place::name).toList());

        model.tick(new int[] {2}, true);
        model.setValueAt(" C ", 2, 1);
        assertEquals(List.of("B", "C"), model.chosen().stream().map(Place::name).toList());
        assertEquals(2, model.count());
        assertNotNull(GpxStopsDialog.panel(model, null));
    }

    @Test
    void theStopsAreAddedAsOneStepThatCanBeUndone() throws Exception {
        List<Place> places = GpxStops.read(List.of(ride(true, true, stop(0, 0, 40, "arrêt : Marché"), stop(200, 0, 60, "arrêt"))));
        int before = ds.allNonDeletedPrimitives().size();
        List<OsmPrimitive> added = new ArrayList<>();

        Command command = GpxStops.command(ds, places, added);
        assertEquals(before, ds.allNonDeletedPrimitives().size(), "asking for the command changes nothing");
        command.executeCommand();

        assertEquals(before + 2, ds.allNonDeletedPrimitives().size());
        OsmPrimitive named = added.get(0);
        assertEquals(ds, named.getDataSet());
        assertEquals("Marché", named.get("name"));
        assertEquals("bus_stop", named.get("highway"));
        assertEquals("platform", named.get("public_transport"));
        assertEquals("yes", named.get("bus"));
        assertFalse(added.get(1).hasKey("name"));

        command.undoCommand();
        assertEquals(before, ds.allNonDeletedPrimitives().size());
        command.executeCommand();
        assertEquals("Marché", named.get("name"));
        assertNull(GpxStops.command(ds, List.of(), new ArrayList<>()));
    }
}
