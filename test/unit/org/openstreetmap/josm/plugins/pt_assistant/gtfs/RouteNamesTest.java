// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.tagging.presets.TaggingPreset;
import org.openstreetmap.josm.gui.tagging.presets.TaggingPresets;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.GtfsStopKey;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.GtfsVariantInput;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.TripChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteNames.Layout;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteNames.NameTag;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedRouteRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedRouteStopMember;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** The names of routes, in the name tag and without it. */
@BasicPreferences
class RouteNamesTest {

    private static final RouteNames REMOVE = new RouteNames(NameTag.REMOVE, Layout.OPERATOR, "-", true, false);
    private static final Map<String, String> TAGS = Map.of("type", "route", "route", "bus", "ref", "5", "operator", "TestLines",
        "from", "Station", "to", "Market");

    private final TransportNameFormat format = new TransportNameFormat();

    @BeforeEach
    @AfterEach
    void readProfilesAgain() throws Exception {
        GtfsOperatorProfile.deleteUserOverride("testlines");
        GtfsOperatorProfile.deleteUserOverride("generic");
    }

    private static GtfsOperatorProfile profile(RouteNames names) {
        return GtfsOperatorProfile.GENERIC.asProfileFor("testlines", "Test Lines", "").withOperator("TestLines", "ref:TestLines")
            .withRouteNames(names);
    }

    private static Map<String, String> with(String... more) {
        Map<String, String> tags = new HashMap<>(TAGS);
        for (int i = 0; i < more.length; i += 2) {
            tags.put(more[i], more[i + 1]);
        }
        return tags;
    }

    private static Relation relation(Map<String, String> tags) {
        Relation r = new Relation();
        r.setKeys(tags);
        return r;
    }

    @Test
    void aNameFollowsFromTheOtherTags() {
        assertEquals("Bus 5: Station => Market", RouteNames.DEFAULT.compose(TAGS));
        assertEquals("TestLines - 5 - Station - Market", REMOVE.compose(TAGS));
        assertEquals("TestLines - 5 - Station - Hospital - Market", REMOVE.compose(with("via", "Hospital")));
        assertEquals("TestLines - 5 - Station → Hospital → Mill → Market",
            new RouteNames(NameTag.WRITE, Layout.OPERATOR, "→", true, false).compose(with("via", "Hospital;Mill")));
        assertEquals("Net - 5 - Station - Market", REMOVE.compose(with("operator", "", "network", "Net")));
        assertEquals("5 - Station - Market", REMOVE.compose(with("operator", "")));
        assertEquals("", REMOVE.compose(with("from", "")));
    }

    @Test
    void onlyANameThatRepeatsOtherTagsIsComposed() {
        for (String name : List.of("Bus 5: Station => Market", "Bus 5", "TestLines - 5 - Station - Market", "TestLines 5",
            "Station - Market", "Bus 5: Central Station -> Market Place", "Lijn 5 Station – Market", "5")) {
            assertTrue(RouteNames.isComposed(name, TAGS), name);
        }
        for (String name : List.of("Airport Express", "Airport Express 5", "Coast Tram 5: Station => Market",
            "Bus 5 Airport Express", "Bus 15: Old Town => Harbour")) {
            assertFalse(RouteNames.isComposed(name, TAGS), name);
        }
    }

    @Test
    void theProfileKeepsTheSetting() throws Exception {
        assertEquals(RouteNames.DEFAULT, read("{\"id\":\"x\",\"name\":\"X\"}").getRouteNames());
        GtfsOperatorProfile p = profile(REMOVE);
        assertEquals(REMOVE, read(p.toJsonString()).getRouteNames());
        assertEquals(REMOVE, p.withLeftHandTraffic(true).withOperator("Y", "").asProfileFor("z", "Z", "").getRouteNames());
        // a separator from elsewhere
        assertEquals("=>", new RouteNames(null, null, "~", false, false).separator());
    }

    private static GtfsOperatorProfile read(String json) throws Exception {
        return GtfsOperatorProfile.fromJson(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static Relation apply(RouteNames names, Map<String, String> existingTags) {
        GtfsRoute bus = new GtfsRoute("r1", "5", "", 3, "", "");
        GtfsVariant variant = new GtfsVariant("r1", List.of("s1", "s2", "s3"), 20, "", "Market");
        Map<String, GtfsStop> stops = Map.of("s1", new GtfsStop("s1", "1", "Station", 51.21, 4.40),
            "s2", new GtfsStop("s2", "2", "Hospital", 51.22, 4.41), "s3", new GtfsStop("s3", "3", "Market", 51.23, 4.42));
        DataSet ds = new DataSet();
        Relation existing = null;
        if (existingTags != null) {
            existing = relation(existingTags);
            ds.addPrimitive(existing);
        }
        GtfsOperatorProfile p = profile(names);
        assertTrue(GtfsOsmIntegrator.buildApplyLine(ds, GtfsLine.groupRoutes(List.of(bus), p).get(0),
            List.of(new GtfsOsmIntegrator.VariantApplySpec(bus, variant, null, existing, List.of(), List.of("Hospital"))),
            stops, true, p, Map.of()).getCommand().executeCommand());
        return ds.getRelations().stream().filter(r -> "route".equals(r.get("type"))).findFirst().orElseThrow();
    }

    @Test
    void aRouteGetsTheNameAndTheViaThatTheProfileAsksFor() {
        Relation route = apply(RouteNames.DEFAULT, null);
        assertEquals("Bus 5: Station => Market", route.get("name"));
        assertNull(route.get("via"));

        route = apply(new RouteNames(NameTag.WRITE, Layout.OPERATOR, "-", true, false), null);
        assertEquals("TestLines - 5 - Station - Hospital - Market", route.get("name"));
        assertEquals("Hospital", route.get("via"));

        route = apply(REMOVE, null);
        assertNull(route.get("name"));
        assertEquals("Hospital", route.get("via"));
    }

    @Test
    void whatTheMapperWroteStays() {
        Relation route = apply(REMOVE, with("name", "Airport Express", "via", "Mill"));
        assertEquals("Airport Express", route.get("name"));
        assertEquals("Mill", route.get("via"));
        assertNull(apply(REMOVE, with("name", "Bus 5: Station => Market")).get("name"));
        assertEquals("Bus 5", apply(new RouteNames(NameTag.KEEP, Layout.MODE, "=>", false, false), with("name", "Bus 5")).get("name"));
    }

    @Test
    void theNameCanGoInTheNote() {
        RouteNames names = new RouteNames(NameTag.NOTE, Layout.OPERATOR, "-", true, true);
        String composed = "TestLines - 5 - Station - Hospital - Market";
        Relation route = apply(names, null);
        assertNull(route.get("name"));
        assertEquals(composed, route.get("note"));
        route = apply(names, with("name", "Bus 5: Station => Market", "note", "Bus 5: Station => Elsewhere"));
        assertNull(route.get("name"));
        assertEquals(composed, route.get("note"));
        // what a mapper wrote stays
        route = apply(names, with("name", "Airport Express", "note", "Check the stops at the station"));
        assertEquals("Airport Express", route.get("name"));
        assertEquals("Check the stops at the station", route.get("note"));

        TripChangeRow row = analyze(names, with("gtfs:route_id", "r1", "name", "Bus 5: Station => Market"));
        assertEquals(Set.of("name"), row.tagsToRemove());
        assertEquals(composed, row.tagsToSet().get("note"));
        row = analyze(names, with("gtfs:route_id", "r1", "via", "Hospital", "note", composed));
        assertTrue(row == null || !row.tagsToSet().containsKey("note"));
    }

    @Test
    void theMapperSaysHowThePlatformNumberIsShown() {
        assertEquals("Station (3)", TransportNameFormat.withPlatform("Station", "3"));
        TransportNameFormat.PLATFORM_FORMAT.put("P_{0}");
        try {
            assertEquals("Station P_3", TransportNameFormat.withPlatform("Station", "3"));
        } finally {
            TransportNameFormat.PLATFORM_FORMAT.remove();
        }
    }

    private static TripChangeRow analyze(RouteNames names, Map<String, String> tags) {
        List<String> stops = List.of("Station", "Hospital", "Market");
        List<CachedRouteStopMember> members = stops.stream().map(s -> new CachedRouteStopMember(stops.indexOf(s) + 1, "n",
            1000L + stops.indexOf(s), "platform", s, 50.88 + stops.indexOf(s) * 0.001, 4.7, Map.of("ref:TestLines", s, "name", s)))
            .toList();
        CachedRouteRow osm = new CachedRouteRow(10, 1, tags.get("name"), "5", "bus", "Station", "Market", "TestLines", "",
            "r1", "", tags, Instant.now(), null, Map.of(), members);
        GtfsVariantInput input = new GtfsVariantInput(new GtfsRoute("r1", "5", "", 3, "", ""),
            new GtfsVariant("r1", stops, 20, "", "Market"), stops.stream().map(s -> new GtfsStopKey(s, s, s)).toList(), false, "",
            "", List.of("Hospital"));
        return GtfsTripChangeAnalyzer.analyze(List.of(osm), List.of(input), profile(names), Set.of("r1"), Set.of()).rows()
            .stream().filter(r -> r.osmRoute() != null).findFirst().orElse(null);
    }

    @Test
    void theComparisonWithTheFeedFollowsTheProfile() {
        TripChangeRow row = analyze(REMOVE, with("gtfs:route_id", "r1", "name", "Bus 5: Station => Market"));
        assertEquals(Set.of("name"), row.tagsToRemove());
        assertEquals("Hospital", row.tagsToSet().get("via"));
        assertFalse(row.tagsToSet().containsKey("name"));

        row = analyze(new RouteNames(NameTag.WRITE, Layout.OPERATOR, "->", true, false), with("gtfs:route_id", "r1", "name", "Bus 5"));
        assertEquals("TestLines - 5 - Station -> Hospital -> Market", row.tagsToSet().get("name"));

        // a via and a name of the mapper's own
        row = analyze(REMOVE, with("gtfs:route_id", "r1", "name", "Airport Express", "via", "Mill"));
        assertTrue(row == null || !row.tagsToRemove().contains("name") && !row.tagsToSet().containsKey("via"));
    }

    @Test
    void josmShowsTheNameWithoutANameTag() throws Exception {
        GtfsOperatorProfile.saveToUserDirectory(profile(REMOVE));
        DefaultNameFormatter.registerFormatHook(format);
        try {
            assertEquals("TestLines - 5 - Station - Market (0 members)", shown(TAGS));
            // by the reference key, where the operator is written in another way
            assertEquals("Test - 5 - Station - Market (0 members)", shown(with("operator", "Test", "ref:TestLines", "5")));
            // no known feed
            assertEquals("Bus 5: Station => Market (0 members)", shown(with("operator", "Other")));

            assertFalse(shown(with("name", "Airport Express")).contains("Station"));
            assertFalse(shown(with("route", "hiking")).contains("Station"));
            assertFalse(shown(with("type", "route_master")).contains("Station"));

            GtfsOperatorProfile.saveToUserDirectory(profile(new RouteNames(NameTag.KEEP, Layout.OPERATOR, "-", false, true)));
            assertEquals("TestLines - 5 - Station - Market (0 members)", shown(with("name", "Bus 5")));
            assertEquals("TestLines - 5 - Station - Market", TransportNameFormat.name(relation(with("name", "Bus 5"))));
        } finally {
            DefaultNameFormatter.unregisterFormatHook(format);
        }
        assertEquals("Bus 5", TransportNameFormat.name(relation(with("operator", "Other", "name", "Bus 5"))));
        assertNull(TransportNameFormat.name(relation(Map.of("type", "route", "route", "bus"))));
    }

    @Test
    void aPresetOfTheMapperGivesTheNameUntilTheMapperChooses() throws Exception {
        TaggingPreset preset = new TaggingPreset();
        preset.setType("relation");
        preset.setName_template("Preset {ref}");
        preset.setName_template_filter("route=bus");
        TaggingPresets.addTaggingPresets(List.of(preset));
        DefaultNameFormatter.registerFormatHook(format);
        try {
            assertEquals("Preset 5 (0 members)", shown(TAGS));
            RouteNamesPage page = new RouteNamesPage();
            assertEquals(List.of(), page.getChanges());
            page.choose(REMOVE);
            page.getChanges().forEach(change -> change.apply().run());
            assertEquals("TestLines - 5 - Station - Market (0 members)", shown(TAGS));
        } finally {
            DefaultNameFormatter.unregisterFormatHook(format);
            TaggingPresets.destroy();
            // JOSM collects the templates again when presets are added
            TaggingPresets.addTaggingPresets(List.of(new TaggingPreset()));
            TaggingPresets.destroy();
        }
    }

    private static String shown(Map<String, String> tags) {
        return relation(tags).getDisplayName(DefaultNameFormatter.getInstance());
    }

    @Test
    void josmShowsThePlatformNumberBehindTheNameOfAStop() {
        DefaultNameFormatter.registerFormatHook(format);
        try {
            assertEquals("Station (3)", node("name", "Station", "local_ref", "3", "highway", "bus_stop"));
            assertEquals("Station (B)", node("name", "Station", "local_ref", "B", "public_transport", "platform"));
            assertEquals("Station 3", node("name", "Station 3", "local_ref", "3", "highway", "bus_stop"));
            assertEquals("Station 13 (3)", node("name", "Station 13", "local_ref", "3", "highway", "bus_stop"));
            assertEquals("Station", node("name", "Station", "highway", "bus_stop"));
            assertEquals("Shop", node("name", "Shop", "local_ref", "3", "shop", "yes"));
            Way platform = new Way();
            platform.setKeys(Map.of("name", "Station", "local_ref", "3", "public_transport", "platform"));
            assertTrue(platform.getDisplayName(DefaultNameFormatter.getInstance()).contains("Station (3)"));
        } finally {
            DefaultNameFormatter.unregisterFormatHook(format);
        }
    }

    private static String node(String... tags) {
        Node node = new Node(new LatLon(50, 4));
        for (int i = 0; i < tags.length; i += 2) {
            node.put(tags[i], tags[i + 1]);
        }
        // the coordinates can come behind it
        return node.getDisplayName(DefaultNameFormatter.getInstance()).split(" \u200E")[0];
    }

    @Test
    void theSetupWizardSavesTheChoice() {
        GtfsFeedSetup setup = new GtfsFeedSetup(profile(RouteNames.DEFAULT), false, Map.of(),
            new GtfsFeedSurvey(List.of(), 0, List.of(), null, Map.of(), Map.of(), Map.of(), null, null, null));
        assertFalse(setup.changes().stream().anyMatch(c -> c.contains("via")));
        setup.routeNames = REMOVE;
        assertEquals(REMOVE, setup.result().getRouteNames());
        assertTrue(setup.changes().stream().anyMatch(c -> c.contains(" - 5 - A - B - C")), setup.changes().toString());
    }

    @Test
    void aComposedNameHasNoDoubleSpaces() {
        Map<String, String> tags = new HashMap<>(TAGS);
        tags.put("from", "Rodovia  Station");
        tags.put("via", "Old \u00a0Bridge ;  Park");
        assertEquals("TestLines - 5 - Rodovia Station - Old Bridge - Park - Market", REMOVE.compose(tags));
        assertTrue(RouteNames.isComposed("TestLines  5 Rodovia  Station", tags));
        assertFalse(RouteNames.isComposed("TestLines 5 Rodovia  Station  Express", tags));
    }
}
