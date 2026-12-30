// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IBaseDirectories;

/** Tests {@link StopForm}. The road runs from west to east along y = 0; x and y are in metres. */
class StopFormTest {

    private static final double LAT = 50.9;
    private static final double LON = 4.7;

    private DataSet ds;
    private Way road;

    @BeforeAll
    static void initProjection() {
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @BeforeEach
    void road() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ds = new DataSet();
        road = way(node(-300, 0), node(300, 0));
        road.put("highway", "tertiary");
    }

    private Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(Arrays.asList(nodes));
        ds.addPrimitive(way);
        return way;
    }

    private Node node(double x, double y, String... tags) {
        Node n = new Node(new LatLon(LAT + y / 111_320, LON + x / (111_320 * Math.cos(Math.toRadians(LAT)))));
        for (int i = 0; i < tags.length; i += 2) {
            n.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(n);
        return n;
    }

    private Relation stopArea(OsmPrimitive... members) {
        Relation r = new Relation();
        r.put("type", "public_transport");
        r.put("public_transport", "stop_area");
        r.setMembers(Arrays.stream(members).map(p -> new RelationMember("", p)).toList());
        ds.addPrimitive(r);
        return r;
    }

    private Map<OsmPrimitive, Map<String, String>> state() {
        return ds.allNonDeletedPrimitives().stream().collect(Collectors.toMap(p -> p, OsmPrimitive::getKeys));
    }

    /** Changes tags (an empty value removes one) and vehicles (yes or no). */
    private static StopForm.Values changed(StopForm form, boolean position, String... changes) {
        Map<String, String> tags = new LinkedHashMap<>(form.values().tags());
        Set<String> modes = new LinkedHashSet<>(form.values().modes());
        for (int i = 0; i < changes.length; i += 2) {
            if (!StopForm.MODES.contains(changes[i])) {
                tags.put(changes[i], changes[i + 1]);
            } else if ("yes".equals(changes[i + 1])) {
                modes.add(changes[i]);
            } else {
                modes.remove(changes[i]);
            }
        }
        tags.values().removeIf(String::isEmpty);
        return new StopForm.Values(tags, modes, false, position);
    }

    private void save(StopForm form, boolean position, String... changes) {
        Map<OsmPrimitive, Map<String, String>> before = state();
        Command command = form.command(changed(form, position, changes));
        assertEquals(before, state(), "asking for the command changes nothing");
        assertNotNull(command);
        command.executeCommand();
        command.undoCommand();
        assertEquals(before, state(), "one undo takes everything back");
        command.executeCommand();
    }

    @Test
    void savingWithoutAChangeDoesNothing() {
        Node platform = node(0, -5, "highway", "bus_stop", "bench", "no", "shelter", "separate");
        stopArea(platform, node(0, 0, "public_transport", "stop_position"), node(2, -6, "amenity", "bench"));
        StopForm form = StopForm.of(List.of(platform));
        assertEquals(Map.of("bench", "no", "shelter", "separate"), form.values().tags());
        assertEquals(Set.of("bus"), form.values().modes());
        assertNull(form.command(changed(form, false)));
        StopFormPanel panel = new StopFormPanel(form);
        StopForm.Values shown = panel.values();
        assertEquals(form.values().tags(), shown.tags());
        assertEquals(form.values().modes(), shown.modes());
        assertNull(form.command(new StopForm.Values(shown.tags(), shown.modes(), false, false)));
    }

    @Test
    void nothingComesFromTheStopBefore() {
        Node first = node(0, -5, "highway", "bus_stop", "public_transport", "platform");
        save(StopForm.of(List.of(first)), false, "name", "Kerk", "operator", "De Lijn", "network", "De Lijn");
        Node second = node(200, -5, "highway", "bus_stop", "public_transport", "platform");
        assertEquals(Map.of(), StopForm.of(List.of(second)).values().tags());
    }

    @Test
    void newNameGoesToTheWholeStopButNotToTheFurniture() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "bus", "yes");
        Node position = node(0, 0, "public_transport", "stop_position", "bus", "yes");
        Node bench = node(2, -6, "amenity", "bench");
        Relation area = stopArea(platform, position, bench);
        save(StopForm.of(List.of(position)), false, "name", "Kerk", "operator", "De Lijn", "bench", "yes");
        assertEquals("Kerk", platform.get("name"));
        assertEquals("Kerk", position.get("name"));
        assertEquals("Kerk", area.get("name"));
        assertNull(bench.get("name"));
        assertEquals("De Lijn", platform.get("operator"));
        assertNull(position.get("operator"));
        assertNull(area.get("operator"));
        assertEquals("yes", platform.get("bench"));
        assertNull(position.get("bench"));
    }

    @Test
    void changedNameIsChangedWhereItWas() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "name", "Kerk");
        Node position = node(0, 0, "public_transport", "stop_position", "name", "Kerkplein");
        Relation area = stopArea(platform, position);
        area.put("name", "Kerk");
        save(StopForm.of(List.of(platform)), false, "name", "Dorpskerk");
        assertEquals("Dorpskerk", platform.get("name"));
        assertEquals("Dorpskerk", area.get("name"));
        assertEquals("Kerkplein", position.get("name"), "another name stays");
    }

    @Test
    void stopAreaOfBothSidesKeepsItsName() {
        Node south = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "name", "Kerk");
        Node north = node(5, 5, "highway", "bus_stop", "public_transport", "platform", "name", "Kerk");
        Relation area = stopArea(south, north);
        area.put("name", "Kerk");
        save(StopForm.of(List.of(south)), false, "name", "Kerk perron 1");
        assertEquals("Kerk", area.get("name"));
        assertEquals("Kerk", north.get("name"));
    }

    @Test
    void emptiedFieldRemovesTheTag() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "bench", "no", "note", "x");
        save(StopForm.of(List.of(platform)), false, "bench", "");
        assertEquals(Map.of("highway", "bus_stop", "public_transport", "platform", "note", "x"), platform.getKeys());
    }

    @Test
    void anotherVehicle() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform");
        Node position = node(0, 0, "public_transport", "stop_position", "bus", "yes");
        save(StopForm.of(List.of(platform)), false, "tram", "yes");
        assertEquals("yes", platform.get("tram"));
        assertEquals("yes", position.get("tram"));
        assertEquals(Set.of("bus", "tram"), StopForm.of(List.of(platform)).values().modes());
        save(StopForm.of(List.of(platform)), false, "bus", "no");
        assertEquals(Map.of("public_transport", "platform", "tram", "yes"), platform.getKeys());
        assertEquals(Map.of("public_transport", "stop_position", "tram", "yes"), position.getKeys());
    }

    @Test
    void oldStopStaysAStopWithoutItsBus() {
        Node platform = node(0, -5, "highway", "bus_stop", "tram", "yes");
        save(StopForm.of(List.of(platform)), false, "bus", "no");
        assertEquals(Map.of("public_transport", "platform", "tram", "yes"), platform.getKeys());
    }

    @Test
    void version2IsAdded() {
        Node platform = node(0, -5, "highway", "bus_stop");
        StopForm form = StopForm.of(List.of(platform));
        assertTrue(form.lacksVersion2());
        assertNull(form.command(form.values()), "only if the mapper wants it");
        Command command = form.command(new StopForm.Values(form.values().tags(), form.values().modes(), true, false));
        command.executeCommand();
        assertEquals("platform", platform.get("public_transport"));
        assertNull(platform.get("bus"), "nobody asked for that");
        assertFalse(StopForm.of(List.of(platform)).lacksVersion2());
    }

    @Test
    void stopPositionIsAddedOnTheRoad() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "bus", "yes", "name", "Kerk");
        Relation area = stopArea(platform, node(2, -6, "amenity", "bench"));
        StopForm form = StopForm.of(List.of(platform));
        assertTrue(form.canAddPosition(Set.of("bus")));
        assertFalse(form.canAddPosition(Set.of("tram")), "no track");
        assertFalse(form.values().position(), "only if the mapper wants it");
        save(form, true);
        Node position = road.getNode(1);
        assertEquals(3, road.getNodesCount());
        assertEquals(Map.of("public_transport", "stop_position", "bus", "yes", "name", "Kerk"), position.getKeys());
        assertEquals("stop", area.getMember(2).getRole());
        assertEquals(position, area.getMember(2).getMember());
        assertFalse(StopForm.of(List.of(platform)).canAddPosition(Set.of("bus")));
    }

    @Test
    void downloadedStopPositionIsNotAddedAgain() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "bus", "yes");
        StopForm form = StopForm.of(List.of(platform));
        StopForm.Values values = changed(form, true, "bench", "yes");
        // what is downloaded after the mapper filled in the form
        node(0, 0, "public_transport", "stop_position", "bus", "yes");
        platform.put("shelter", "yes");
        form.refreshed().command(values).executeCommand();
        assertEquals(2, road.getNodesCount());
        assertEquals("yes", platform.get("bench"));
        assertEquals("yes", platform.get("shelter"), "the edit of someone else stays");
    }

    @Test
    void newStop() {
        Node n = node(0, -5);
        StopForm form = StopForm.of(List.of(n));
        assertTrue(form.isNew());
        save(form, false, "name", "Kerk", "shelter", "yes");
        assertEquals(Map.of("highway", "bus_stop", "public_transport", "platform", "bus", "yes", "name", "Kerk",
            "shelter", "yes"), n.getKeys());

        Way outline = way(node(20, -5), node(30, -5));
        save(StopForm.of(List.of(outline)), false, "bus", "no", "tram", "yes");
        assertEquals(Map.of("railway", "platform", "public_transport", "platform", "tram", "yes"), outline.getKeys());

        Node onRoad = road.getNode(0);
        save(StopForm.of(List.of(onRoad)), false);
        assertEquals(Map.of("public_transport", "stop_position", "bus", "yes"), onRoad.getKeys());
    }

    /** Where every feed of the area says so, a new bus stop gets no tags of PTv2. */
    @Test
    void newBusStopWithHighwayBusStopOnly(@TempDir File dir) throws IOException {
        IBaseDirectories before = Config.getDirs();
        Config.setBaseDirectoriesProvider(new IBaseDirectories() {
            @Override
            public File getPreferencesDirectory(boolean create) {
                return dir;
            }

            @Override
            public File getUserDataDirectory(boolean create) {
                return dir;
            }

            @Override
            public File getCacheDirectory(boolean create) {
                return dir;
            }
        });
        try {
            GtfsOperatorProfile one = GtfsOperatorProfile.GENERIC.asProfileFor("one", "One", "").withBusStopTagOnly(true);
            GtfsOperatorProfile two = GtfsOperatorProfile.GENERIC.asProfileFor("two", "Two", "");
            GtfsOperatorProfile.saveToUserDirectory(one);
            GtfsOperatorProfile.saveToUserDirectory(two);
            MappingAreas.use(List.of(new MappingArea("Here", new BBox(50, 4, 51, 5), StopAreaStyle.NONE,
                List.of("one", "two"), "")));
            Node n = node(0, -5);
            save(StopForm.of(List.of(n)), false, "name", "Kerk");
            assertEquals("platform", n.get("public_transport"), "one of the feeds does want it");

            GtfsOperatorProfile.saveToUserDirectory(two.withBusStopTagOnly(true));
            Node bus = node(50, -5);
            save(StopForm.of(List.of(bus)), false, "name", "Kerk");
            assertEquals(Map.of("highway", "bus_stop", "name", "Kerk"), bus.getKeys());
            Node both = node(100, -5);
            save(StopForm.of(List.of(both)), false, "tram", "yes");
            assertEquals(Map.of("highway", "bus_stop", "public_transport", "platform", "bus", "yes", "tram", "yes"),
                both.getKeys());
        } finally {
            MappingAreas.use(null);
            Config.setBaseDirectoriesProvider(before);
        }
    }

    @Test
    void wayPlatformGetsNoExtraNode() {
        Way outline = way(node(-10, -5), node(10, -5));
        outline.put("public_transport", "platform");
        outline.put("highway", "platform");
        int before = ds.allPrimitives().size();
        save(StopForm.of(List.of(outline)), false, "name", "Kerk", "bus", "yes");
        assertEquals(before, ds.allPrimitives().size());
        assertEquals("platform", outline.get("highway"));
    }

    /** The mode of the new stop position is the one in the form, not what the road suggests. */
    @Test
    void theStopPositionHasOnlyTheModesOfTheForm() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "trolleybus", "yes");
        save(StopForm.of(List.of(platform)), true, "name", "Kerk");
        Node position = ds.getNodes().stream().filter(n -> n.hasTag("public_transport", "stop_position")).findFirst()
            .orElseThrow();
        assertEquals(Map.of("public_transport", "stop_position", "trolleybus", "yes", "name", "Kerk"), position.getKeys());
    }

    @Test
    void onlyOneStopAtATime() {
        Node south = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "bus", "yes");
        Node position = node(0, 0, "public_transport", "stop_position", "bus", "yes");
        Node far = node(200, 5, "highway", "bus_stop", "public_transport", "platform", "bus", "yes");
        assertNotNull(StopForm.of(List.of(south, position)));
        assertNull(StopForm.of(List.of(south, far)));
        assertNull(StopForm.of(List.of()));
        assertNull(StopForm.of(List.of(road)));
        assertNull(StopForm.of(List.of(node(3, 3, "amenity", "bench"))));
    }

    @Test
    void formAndStopAreaAreOneCommand() {
        Node platform = node(0, -5, "highway", "bus_stop", "public_transport", "platform", "bus", "yes");
        StopForm form = StopForm.of(List.of(platform));
        Map<OsmPrimitive, Map<String, String>> before = state();
        Command command = StopAreaCreator.withArea(ds, form, changed(form, true, "name", "Kerk"),
            StopAreaStyle.PER_DIRECTION, doubts -> List.of());
        assertEquals(before, state());
        for (int i = 0; i < 2; i++) {
            command.executeCommand();
            Relation area = ds.getRelations().stream().filter(r -> !r.isDeleted()).findFirst().orElseThrow();
            assertEquals("Kerk", area.get("name"));
            assertEquals(Set.of(platform, road.getNode(1)), area.getMemberPrimitives());
            command.undoCommand();
            assertEquals(before, state());
            assertEquals(2, road.getNodesCount());
        }
        Command without = StopAreaCreator.withArea(ds, form, changed(form, false, "name", "Kerk"), null, d -> d);
        without.executeCommand();
        assertTrue(ds.getRelations().stream().allMatch(OsmPrimitive::isDeleted));
    }
}
