// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsLineIdentity.Verdict;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.AgencyTags;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.LinePrefixes.Style;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsStopRow;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link RouteRefs} and {@link LinePrefixes}, with stops around Stockholm. */
class RouteRefsTest {

    private static final GtfsRoute UL_806 = new GtfsRoute("u806", "806", "", 3, "", "", "251");

    @BeforeEach
    void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
    }

    private static GtfsOperatorProfile sweden(Style style) {
        Map<String, AgencyTags> agencies = new LinkedHashMap<>();
        agencies.put("275", new AgencyTags("Storstockholms Lokaltrafik", "", "", "SL"));
        agencies.put("251", new AgencyTags("UL", "", "", "UL"));
        return GtfsOperatorProfile.GENERIC.asProfileFor("se", "Sverige", "").withAgencies(agencies)
            .withLinePrefixes(new LinePrefixes("", style));
    }

    private static String written(Style style, String osm, String feed) {
        return RouteRefs.of(osm == null ? "" : osm, feed, sweden(style)).value();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
        // the lines that are there stay as they are
        "579;UL801;UL806, SL|579;UL|801;UL|806, 579;UL801;UL806",
        "UL806, UL|806, UL806",
        "531;806, SL|531;UL|806, 531;806",
        "SL531;806, SL|531;UL|806, 806;SL531",
        "UL 806, UL|806, UL 806",
        // a new line is written as the others of its operator
        "579;UL801, SL|579;UL|801;UL|806, 579;UL801;UL806",
        "SL531;806, SL|531;UL|806;UL|808, 806;808;SL531",
        "UL806, UL|806;UL|808, UL806;UL808",
        // and otherwise by who is at home there
        "570;575, SL|570;SL|575;UL|183, 570;575;UL183",
        "806, UL|806;SL|531;SL|532;SL|533, 806;SL531;SL532;SL533",
        "-, SL|570;SL|575;UL|183, 570;575;UL183",
        "-, SL|531;UL|806, SL531;UL806",
        "-, UL|806;UL|808, 806;808",
        // a line that is gone goes, whichever way it is written
        "579;UL801;UL806, SL|579;UL|801, 579;UL801",
        // the same number twice
        "806, SL|806;UL|806, SL806;UL806",
        "806;UL806, SL|806;UL|806, 806;UL806",
        // an operator without abbreviation
        "-, 5;UL|806, 5;UL806"})
    void sharedStops(String osm, String feed, String expected) {
        assertEquals(expected, written(Style.SHARED_STOPS, osm, feed));
    }

    @Test
    void alwaysAndNeverAreNoReasonToChangeAStop() {
        assertEquals("SL579;UL801", written(Style.ALWAYS, "579;UL801", "SL|579;UL|801"));
        assertEquals("579;801", written(Style.NEVER, "579;UL801", "SL|579;UL|801"));
        for (Style style : List.of(Style.ALWAYS, Style.NEVER)) {
            RouteRefs.Result same = RouteRefs.of("579;UL801", "SL|579;UL|801", sweden(style));
            assertFalse(same.changes("579;UL801", false), "only written differently");
            assertTrue(same.changes("579;UL801", true), "the stop changes anyway");
            assertTrue(RouteRefs.of("579;UL801", "SL|579;UL|801;UL|806", sweden(style)).changes("579;UL801", false));
        }
        RouteRefs.Result shared = RouteRefs.of("579;UL801", "SL|579;UL|801", sweden(Style.SHARED_STOPS));
        assertFalse(shared.changes("579;UL801", true));
    }

    @Test
    void withoutAbbreviationsNothingChanges() {
        RouteRefs.Result r = RouteRefs.of("3;UL806", "3;5", GtfsOperatorProfile.GENERIC);
        assertEquals("3;5", r.value());
        assertTrue(r.changes("3;UL806", false));
        assertEquals("X52", RouteRefs.of("", "X|X52", GtfsOperatorProfile.GENERIC).value(), "it has it itself");
        assertFalse(GtfsOperatorProfile.GENERIC.toJsonString().contains("linePrefix"));
    }

    @Test
    void stopChanges() {
        assertEquals(List.of(), changes(Style.SHARED_STOPS, "Driftvägen", "579;UL801"));
        assertEquals(List.of(), changes(Style.ALWAYS, "Driftvägen", "579;UL801"));
        assertEquals(List.of("579;UL801"), changes(Style.SHARED_STOPS, "Driftvägen", "579"));
        assertEquals(List.of("579;801"), changes(Style.NEVER, "Old name", "579;UL801"));
        assertEquals(List.of("-"), changes(Style.SHARED_STOPS, "Old name", "579;UL801"));
    }

    /** Returns the new route_ref for each stop with changes; a dash if that stays. */
    private static List<String> changes(Style style, String osmName, String osmRouteRef) {
        Map<String, String> tags = new HashMap<>(Map.of("highway", "bus_stop", "name", osmName, "route_ref", osmRouteRef,
            "gtfs:stop_id", "s1", "ref", "1"));
        CachedStopRow osm = new CachedStopRow("n", 1, 1, 59.648, 17.942, "platform", osmName, "1", null, tags, Instant.now());
        GtfsStopRow gtfs = new GtfsStopRow("s1", "Driftvägen", "Driftvägen", 59.648, 17.942, "1", "SL|579;UL|801", 10, 0, "",
            "", true);
        return GtfsStopChangeAnalyzer.analyze(List.of(osm), List.of(gtfs), Map.of(), Map.of(),
            sweden(style), 100).rows().stream().map(r -> r.tagsToSet().getOrDefault("route_ref", "-")).toList();
    }

    @Test
    void aRouteIsFoundWithTheAbbreviationAndKeepsIt() {
        GtfsOperatorProfile p = sweden(Style.ALWAYS);
        assertEquals(Verdict.SAME, GtfsLineIdentity.compare("", "", "UL806", "", "x", "806", p.forRoute(UL_806)));
        assertEquals(Verdict.DIFFERENT, GtfsLineIdentity.compare("", "", "SL806", "", "x", "806", p.forRoute(UL_806)));
        assertEquals("UL806", p.forRoute(UL_806).getLinePrefixes().refOfRoute("UL806", "806"));
        assertEquals("806", p.forRoute(UL_806).getLinePrefixes().refOfRoute("805", "806"));

        DataSet ds = new DataSet();
        Relation master = new Relation();
        master.put("type", "route_master");
        master.put("route_master", "bus");
        master.put("ref", "UL806");
        ds.addPrimitive(master);
        GtfsVariant variant = new GtfsVariant("u806", List.of("s1", "s2"), 5, "sh", "B");
        GtfsOsmIntegrator.buildApplyLine(ds, GtfsLine.groupRoutes(List.of(UL_806), p).get(0),
            List.of(new GtfsOsmIntegrator.VariantApplySpec(UL_806, variant, null, null, List.of())),
            Map.of(), false, p, Map.of()).getCommand().executeCommand();
        assertEquals(2, ds.getRelations().size(), "the route_master is used");
        assertEquals("UL806", master.get("ref"));
        assertEquals("806", ds.getRelations().stream().filter(r -> r != master).findFirst().orElseThrow().get("ref"),
            "a new route never gets it");
    }

    @Test
    void newStopsAndTheProfileFile() throws Exception {
        GtfsOperatorProfile p = sweden(Style.ALWAYS);
        GtfsStop stop = new GtfsStop("s1", "", "Kistavägen", 59.401, 17.955, "");
        assertEquals("UL806", GtfsOsmIntegrator.newStopNode(stop, "bus", p, p.lineForRouteRef(UL_806)).get("route_ref"));
        GtfsOperatorProfile read = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            p.withLeftHandTraffic(true).toJsonString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(p.getAgencies(), read.getAgencies());
        assertEquals(p.getLinePrefixes(), read.getLinePrefixes());
        assertEquals("UL", read.forRoute(UL_806).getLinePrefixes().abbreviation());
    }

    @Test
    void theAbbreviationIsProposedWhereMappersUseIt() {
        List<Node> osm = List.of(stop("155;UL898"), stop("UL806"), stop("SL531;806"), stop("SL531"), stop("J42X;N602"),
            stop("J41"), stop("570"));
        GtfsFeedSurvey survey = GtfsFeedSurvey.of(List.of(), osm, Map.of(), GtfsOperatorProfile.GENERIC, null, null);
        assertEquals("SL", survey.propose("Storstockholms Lokaltrafik").abbreviation());
        assertEquals("UL", survey.propose("UL").abbreviation());
        assertEquals("", survey.propose("Västmanlands Lokaltrafik").abbreviation());
        assertEquals("", survey.propose("Jönköpings Länstrafik").abbreviation());
    }

    private static Node stop(String routeRef) {
        Node n = new Node(new LatLon(59.4, 17.9));
        n.put("highway", "bus_stop");
        n.put("route_ref", routeRef);
        return n;
    }
}
