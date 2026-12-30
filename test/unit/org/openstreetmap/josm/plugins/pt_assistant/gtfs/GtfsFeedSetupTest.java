// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedSetup.Source;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.AgencyTags;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests what the {@link GtfsFeedWizard} suggests, and the profile that follows from it. */
class GtfsFeedSetupTest {

    private static final GtfsOperatorProfile DRAFT = GtfsOperatorProfile.GENERIC.asProfileFor("cordoba", "Cordoba", "");

    @BeforeAll
    static void initConfig() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private static List<GtfsStop> stops() {
        List<GtfsStop> out = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            out.add(new GtfsStop("NL:S:" + (100 + i), "", "Stop " + i, -31.4, -64.2 + i * 0.01, ""));
        }
        return out;
    }

    /** Makes an OSM stop at each of the stops, with these tags; # stands for the number and @ for the stop_id. */
    private static List<Node> osm(Map<String, String> tags) {
        return stops().stream().map(s -> {
            Node n = new Node(new LatLon(s.getLat(), s.getLon()));
            n.put("highway", "bus_stop");
            tags.forEach((k, v) -> n.put(k, v.replace("#", s.getStopId().substring(5)).replace("@", s.getStopId())));
            return n;
        }).toList();
    }

    private static GtfsFeedSurvey survey(Map<String, String> tags) {
        return GtfsFeedSurvey.of(stops(), tags.isEmpty() ? List.of() : osm(tags), Map.of("Coniferál", 3, "coniferal", 1),
            DRAFT, null, null);
    }

    private static Map<String, String> agencies() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("5", "Coniferal");
        out.put("6", "ERSA");
        return out;
    }

    @Test
    void newBusStopsCanGetHighwayBusStopOnly() throws Exception {
        GtfsFeedSetup setup = new GtfsFeedSetup(DRAFT, false, Map.of(), survey(Map.of()));
        assertFalse(setup.result().hasBusStopTagOnly());
        setup.busStopTagOnly = true;
        assertTrue(setup.changes().stream().anyMatch(c -> c.contains("highway=bus_stop")), setup.changes().toString());
        GtfsOperatorProfile p = GtfsOperatorProfile.fromJson(new java.io.ByteArrayInputStream(
            setup.result().toJsonString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(p.hasBusStopTagOnly());
        // it survives other changes
        p = p.withLeftHandTraffic(true).withStopMembers(GtfsOperatorProfile.StopMembers.BOTH).withDisappearedFixme("gone")
            .asProfileFor("y", "Y", "");

        GtfsStop stop = stops().get(0);
        Node bus = GtfsOsmIntegrator.newStopNode(stop, "bus", p, "7");
        assertEquals("bus_stop", bus.get("highway"));
        assertEquals("Stop 0", bus.get("name"));
        assertEquals("7", bus.get("route_ref"));
        assertFalse(bus.hasKey("public_transport"));
        assertFalse(bus.hasKey("bus"));
        Node tram = GtfsOsmIntegrator.newStopNode(stop, "tram", p, "");
        assertEquals("platform", tram.get("public_transport"));
        assertEquals("yes", tram.get("tram"));
        assertEquals("yes", GtfsOsmIntegrator.newStopNode(stop, "bus", p.withBusStopTagOnly(false), "").get("bus"));
    }

    @Test
    void severalAgenciesGetTheirOwnTagsWrittenAsInOsm() {
        GtfsFeedSetup setup = new GtfsFeedSetup(DRAFT, true, agencies(), survey(Map.of()));
        GtfsOperatorProfile p = setup.result();
        assertEquals(new AgencyTags("Coniferal", "Coniferál", "ref:Coniferál"), p.getAgencies().get("5"));
        assertEquals(new AgencyTags("ERSA", "ERSA", "ref:ERSA"), p.getAgencies().get("6"));
        assertNull(p.getStopRefRule());
        assertTrue(setup.changes().get(0).contains("Cordoba"), setup.changes().toString());

        // in ref: the agencies keep their operator only
        setup.ownKey = false;
        assertEquals("", setup.result().getAgencies().get("6").refKey());
        assertEquals("ERSA", setup.result().getAgencies().get("6").operator());
    }

    @Test
    void theOnlyAgencyIsTheOperatorOfTheProfile() {
        GtfsFeedSetup setup = new GtfsFeedSetup(DRAFT, true, Map.of("1", "ERSA"), survey(Map.of("ref:Ersa", "@")));
        GtfsOperatorProfile p = setup.result();
        assertTrue(p.getAgencies().isEmpty());
        assertEquals("ERSA", p.getOperatorTag());
        assertEquals("ref:Ersa", p.getOperatorRefKey());
        assertEquals("ref:Ersa", p.getStopRefKeys().get(0));
        // the tag has the whole stop_id
        assertEquals(Source.STOP_ID, setup.source);
        assertEquals("NL:S:100", p.stopRef(stops().get(0)));
    }

    @Test
    void aPartOfTheStopIdInRefIsRecognised() {
        // letters after the number, so that the digits at the end do not do
        List<GtfsStop> stops = stops().stream().map(s -> new GtfsStop(s.getStopId() + ":a", "", s.getStopName(),
            s.getLat(), s.getLon(), "")).toList();
        GtfsFeedSurvey survey = GtfsFeedSurvey.of(stops, osm(Map.of("ref", "#")), Map.of(), DRAFT, null, null);
        GtfsFeedSetup setup = new GtfsFeedSetup(DRAFT, true, Map.of("1", "ERSA"), survey);
        assertEquals(Source.RULE, setup.source);
        assertFalse(setup.ownKey);
        assertEquals("100", setup.result().stopRef(stops.get(0)));
        assertEquals("", setup.result().getOperatorRefKey());
    }

    @Test
    void aRuleThatIsNotValidIsLeftOutAndSaidSo() {
        GtfsFeedSetup setup = new GtfsFeedSetup(DRAFT, true, agencies(), survey(Map.of()));
        setup.source = Source.RULE;
        setup.pattern = "(";
        assertNull(setup.result().getStopRefRule());
        assertTrue(setup.ruleError() != null);
        assertTrue(setup.isChanged());
        setup.pattern = "NL:S:(.+)";
        assertNull(setup.ruleError());
        assertEquals("100", setup.result().stopRef(stops().get(0)));
    }

    @Test
    void aProfileThatIsSetUpStaysAsItIs() {
        for (GtfsOperatorProfile base : List.of(
                DRAFT.withOperator("ERSA", "ref:ERSA").withStopRefKeys(List.of("ref:ERSA", "ref")).withLeftHandTraffic(true),
                DRAFT.withOperator("ERSA", ""),
                DRAFT.withStopRefRule(GtfsStopRefRule.of("NL:(.+)", "$1")))) {
            GtfsFeedSetup setup = new GtfsFeedSetup(base, false, Map.of("1", "ERSA"), survey(Map.of()));
            assertEquals(List.of(), setup.changes());
            assertFalse(setup.isChanged());
        }
        GtfsOperatorProfile several = new GtfsFeedSetup(DRAFT, true, agencies(), survey(Map.of())).result();
        assertEquals(List.of(), new GtfsFeedSetup(several, false, agencies(), survey(Map.of())).changes());
    }

    @Test
    void aNewProfileDoesNotTakeTheIdOfAnother() {
        assertEquals("cordoba", GtfsBrowserDialog.newProfileId("Córdoba", Set.of()));
        assertEquals("gtfs-zip-3", GtfsBrowserDialog.newProfileId("gtfs.zip", Set.of("gtfs-zip", "gtfs-zip-2")));
        assertEquals("feed", GtfsBrowserDialog.newProfileId("...", Set.of()));
    }

    @Test
    void theBusiestSpotHasMostStops() {
        List<GtfsStop> stops = new ArrayList<>(stops());
        for (int i = 0; i < 9; i++) {
            stops.add(new GtfsStop("x" + i, "", "X", 10.01, 20.01, ""));
        }
        var spot = GtfsFeedSurvey.busiestSpot(stops);
        assertTrue(spot.minLat() <= 10.01 && 10.01 <= spot.maxLat() && spot.minLon() <= 20.01 && 20.01 <= spot.maxLon());
        assertNull(GtfsFeedSurvey.busiestSpot(List.of()));
    }

    @Test
    void theCodeOfTheChosenFeedIsFilledIn() {
        ChosenFeeds.Chosen chosen = new ChosenFeeds.Chosen("Coniferal", "AR-X-Coniferal");
        GtfsFeedSetup setup = new GtfsFeedSetup(DRAFT, true, agencies(), survey(Map.of()));
        setup.suggestFeedCode(null);
        assertEquals("", setup.feedTags.feedCode());
        setup.suggestFeedCode(chosen);
        assertEquals("AR-X-Coniferal", setup.result().getFeedTags().feedCode());
        assertEquals(DRAFT.getFeedTags().style(), setup.feedTags.style(), "the mapper chooses whether the tags get it");
        assertEquals("Coniferal", setup.codeFrom);

        // a code that is there already stays
        GtfsOperatorProfile base = DRAFT.withFeedTags(new GtfsFeedTags(GtfsFeedTags.Style.SUFFIX, "AR-X-Other"));
        GtfsFeedSetup other = new GtfsFeedSetup(base, false, agencies(), survey(Map.of()));
        other.suggestFeedCode(chosen);
        assertEquals("AR-X-Other", other.feedTags.feedCode());
    }
}
