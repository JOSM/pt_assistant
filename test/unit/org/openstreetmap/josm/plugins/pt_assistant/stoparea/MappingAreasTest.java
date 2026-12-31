// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IBaseDirectories;

/** Tests {@link MappingAreas} and {@link MapStyleProposal}. */
class MappingAreasTest {

    private static final MappingArea COUNTRY = new MappingArea("Country", new BBox(50, 3, 52, 6),
        StopAreaStyle.WHERE_UNCLEAR, List.of("national"), "");
    private static final MappingArea CITY = new MappingArea("City \"A\"", new BBox(50.8, 4.6, 51, 4.8),
        StopAreaStyle.GROUPED, List.of(), "city");

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @AfterEach
    void forget() {
        MappingAreas.use(null);
    }

    private static GtfsOperatorProfile profile(String json) throws IOException {
        return GtfsOperatorProfile.fromJson(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void theFileKeepsEverything() {
        MappingArea open = new MappingArea("Not asked", new BBox(-1, -2, 3, 4), null, List.of("a", "b"), "");
        List<MappingArea> all = List.of(COUNTRY, CITY, open);
        assertEquals(all, MappingAreas.fromJson(MappingAreas.toJson(all)));
    }

    @Test
    void aFileThatCannotBeReadIsNotWrittenOver(@TempDir File dir) throws IOException {
        IBaseDirectories before = Config.getDirs();
        Config.setBaseDirectoriesProvider(TestFiles.directories(dir));
        try {
            MappingAreas.use(null);
            MappingAreas.save(null, COUNTRY);
            Path file = dir.toPath().resolve("plugins/pt_assistant/mapping-areas.json");
            // as another JOSM does, after this one read the file
            Files.writeString(file, MappingAreas.toJson(List.of(COUNTRY, CITY)));
            MappingArea open = new MappingArea("Not asked", new BBox(-1, -2, 3, 4), null, List.of("a", "b"), "");
            MappingAreas.save(null, open);
            assertEquals(List.of(COUNTRY, CITY, open), MappingAreas.fromJson(Files.readString(file)));
            assertEquals(List.of(COUNTRY, CITY, open), MappingAreas.all());

            // the other JOSM adds a feed to the city, and this one, which still has it without, chooses a profile
            MappingArea theirs = CITY.withFeed("tram").withStopAreas(StopAreaStyle.NONE);
            Files.writeString(file, MappingAreas.toJson(List.of(COUNTRY, theirs)));
            MappingArea ours = new MappingArea(CITY.name(), CITY.bounds(), CITY.stopAreas(), List.of("bus"), "other");
            MappingAreas.save(CITY, ours);
            assertEquals(List.of(COUNTRY, new MappingArea(CITY.name(), CITY.bounds(), StopAreaStyle.NONE,
                List.of("tram", "bus"), "other")), MappingAreas.all());
            assertThrows(IOException.class, () -> MappingAreas.save(null, COUNTRY), "the name is taken");
            assertEquals(2, MappingAreas.fromJson(Files.readString(file)).size());

            Files.writeString(file, MappingAreas.toJson(List.of(CITY)));
            MappingAreas.reload();
            assertEquals(List.of(CITY), MappingAreas.all());

            String broken = Files.readString(file).substring(0, 100);
            Files.writeString(file, broken);
            MappingAreas.use(null);
            assertEquals(List.of(), MappingAreas.all());
            assertThrows(IOException.class, () -> MappingAreas.save(null, CITY));
            assertThrows(IOException.class, () -> MappingAreas.remove(CITY.name()));
            assertEquals(broken, Files.readString(file));
        } finally {
            Config.setBaseDirectoriesProvider(before);
        }
    }

    @Test
    void aStopGoesByTheFeedThatKnowsItThenByTheSmallestArea() throws IOException {
        MappingAreas.use(List.of(COUNTRY, CITY));
        GtfsOperatorProfile national = profile(
            "{\"id\":\"national\",\"name\":\"National\",\"operatorTag\":\"Rail\",\"operatorRefKey\":\"ref:Rail\"}");
        Map<String, GtfsOperatorProfile> profiles = Map.of("national", national);
        Node stop = new Node(new LatLon(50.9, 4.7));
        assertEquals(CITY, MappingAreas.of(stop, profiles));
        stop.put("operator", "Other;Rail");
        assertEquals(COUNTRY, MappingAreas.of(stop, profiles));
        stop.remove("operator");
        stop.put("ref:Rail", "7");
        assertEquals(COUNTRY, MappingAreas.of(stop, profiles));
        assertNull(MappingAreas.of(new Node(new LatLon(10, 10)), profiles));
    }

    @Test
    void aFeedSharesTheAreaThatHasItsStops() {
        List<LatLon> stops = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            stops.add(new LatLon(50.85 + i * 0.0005, 4.65 + i * 0.0005));
        }
        MappingAreas.use(List.of(COUNTRY));
        assertSame(COUNTRY, MappingAreas.ofFeed("bus", "Bus", stops));
        MappingAreas.use(List.of(COUNTRY, CITY));
        assertSame(CITY, MappingAreas.ofFeed("bus", "Bus", stops));
        assertSame(COUNTRY, MappingAreas.ofFeed("national", "Bus", stops));

        MappingAreas.use(List.of(new MappingArea("Bus", new BBox(0, 0, 1, 1), null, List.of(), "")));
        // one stop far away does not make the area any larger
        stops.add(new LatLon(0, 0));
        MappingArea fresh = MappingAreas.ofFeed("bus", "Bus", stops);
        assertEquals("Bus 2", fresh.name());
        assertNull(fresh.stopAreas());
        assertTrue(fresh.bounds().minLat() > 50.8, fresh.bounds().toString());
        assertNull(MappingAreas.ofFeed("bus", "Bus", List.of()));
    }

    @Test
    void aRouteWithoutAFeedGetsTheProfileOfItsArea() throws IOException {
        DataSet ds = new DataSet();
        Node stop = new Node(new LatLon(50.9, 4.7));
        ds.addPrimitive(stop);
        Relation route = new Relation();
        route.setMembers(List.of(new RelationMember("platform", stop)));
        ds.addPrimitive(route);
        GtfsOperatorProfile city = profile("{\"id\":\"city\",\"name\":\"City\",\"operatorTag\":\"X\"}");
        List<GtfsOperatorProfile> profiles = List.of(GtfsOperatorProfile.GENERIC, city);
        MappingAreas.use(List.of());
        assertSame(GtfsOperatorProfile.GENERIC, GtfsOperatorProfile.ofRoute(profiles, route));
        MappingAreas.use(List.of(COUNTRY, CITY));
        assertSame(city, GtfsOperatorProfile.ofRoute(profiles, route));
    }

    @Test
    void theMapStyleGoesWithTheChoice() {
        assertEquals(MapStyleProposal.TURN_OFF, MapStyleProposal.of(StopAreaStyle.WHERE_UNCLEAR, true, true));
        assertEquals(MapStyleProposal.TURN_OFF, MapStyleProposal.of(StopAreaStyle.NONE, true, true));
        assertEquals(MapStyleProposal.KEEP, MapStyleProposal.of(StopAreaStyle.NONE, true, false));
        assertEquals(MapStyleProposal.KEEP, MapStyleProposal.of(StopAreaStyle.NONE, false, false));
        assertEquals(MapStyleProposal.ADD, MapStyleProposal.of(StopAreaStyle.GROUPED, false, false));
        assertEquals(MapStyleProposal.TURN_ON, MapStyleProposal.of(StopAreaStyle.TOGETHER, true, false));
        assertEquals(MapStyleProposal.KEEP, MapStyleProposal.of(StopAreaStyle.PER_DIRECTION, true, true));
    }
}
