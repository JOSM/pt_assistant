// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests the rule that turns a stop_id into the reference in OSM, and finding it in the data. */
class GtfsStopRefRuleTest {

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private static GtfsStopRefRuleDetector.Finding propose(int count, String key, IntFunction<String> stopId,
            IntFunction<String> ref) {
        List<GtfsStop> stops = new ArrayList<>();
        DataSet ds = new DataSet();
        for (int k = 0; k < count; k++) {
            stops.add(new GtfsStop(stopId.apply(k), "c" + k, "Stop " + k, 50 + k * 0.01, 4));
            Node node = new Node(new LatLon(50.0001 + k * 0.01, 4));
            node.put("highway", "bus_stop");
            node.put(key, ref.apply(k));
            ds.addPrimitive(node);
        }
        return GtfsStopRefRuleDetector.propose(ds, stops, GtfsOperatorProfile.GENERIC);
    }

    private static void assertRule(String pattern, String replacement, GtfsStopRefRuleDetector.Finding found) {
        assertNotNull(found);
        assertEquals(pattern, found.rule().getPattern());
        assertEquals(replacement, found.rule().getReplacement());
    }

    @Test
    void theRefIsThePartOfTheStopIdAfterAFixedText() {
        GtfsStopRefRuleDetector.Finding found = propose(8, "ref", k -> "NL:S:" + (1230 + k) + "_x", k -> "" + (1230 + k));
        assertRule("NL:S:(.+)_x", "$1", found);
        assertEquals(8, found.matches());
        assertEquals("NL:S:" + found.ref() + "_x", found.stopId());
    }

    @Test
    void whatVariesAroundTheRefIsGeneralised() {
        assertRule("\\p{L}+:\\d+:(\\d+):\\d+", "$1",
            propose(8, "ref:Operator", k -> "be:" + (10 + k) + ":" + (4560 + k) + ":" + k, k -> "" + (4560 + k)));
    }

    @Test
    void leadingZerosAreLeftOut() {
        GtfsStopRefRuleDetector.Finding found = propose(8, "ref", k -> String.format("%06d", 97 + k), k -> "" + (97 + k));
        assertRule("0*(.+)", "$1", found);
        assertEquals("100", found.rule().apply("000100"));
    }

    @Test
    void theRefMayAlsoHoldTheWholeStopIdWithSomethingAround() {
        GtfsStopRefRuleDetector.Finding found = propose(8, "ref", k -> "a" + (100 + k), k -> "X$-a" + (100 + k));
        assertEquals(8, found.matches());
        assertEquals("X$-a100", found.rule().apply("a100"));
    }

    @Test
    void notProposedForTheSameValueAFewStopsOrStopsFarAway() {
        assertNull(propose(8, "ref", k -> "S" + (100 + k), k -> "S" + (100 + k)), "the same");
        assertNull(propose(4, "ref", k -> "S:" + (100 + k) + "a", k -> "" + (100 + k)), "too few");
        assertNull(propose(8, "ref", k -> "S:" + (100 + k) + "a", k -> "" + (100 + (k + 1) % 8)),
            "each holds the number of another stop");
        assertNull(propose(8, "name", k -> "S:" + (100 + k) + "a", k -> "" + (100 + k)), "no identifier");
    }

    @Test
    void notProposedOnceTheProfileHasTheRule() {
        GtfsStop stop = new GtfsStop("S:123a", "c", "Stop", 50, 4);
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withStopRefRule(GtfsStopRefRule.of("S:(\\d+)a", "$1"));
        assertEquals("123", profile.stopRef(stop));

        DataSet ds = new DataSet();
        List<GtfsStop> stops = new ArrayList<>();
        for (int k = 0; k < 8; k++) {
            stops.add(new GtfsStop("S:" + (100 + k) + "a", "c" + k, "Stop", 50 + k * 0.01, 4));
            Node node = new Node(new LatLon(50 + k * 0.01, 4));
            node.put("highway", "bus_stop");
            node.put("ref", "" + (100 + k));
            ds.addPrimitive(node);
        }
        assertNotNull(GtfsStopRefRuleDetector.propose(ds, stops, GtfsOperatorProfile.GENERIC));
        assertNull(GtfsStopRefRuleDetector.propose(ds, stops, profile));
    }

    @Test
    void stopsAreMatchedByTheRule() {
        GtfsStop stop = new GtfsStop("S:123a", "77", "Stop", 50, 4);
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withStopRefRule(GtfsStopRefRule.of("S:(\\d+)a", ""));
        DataSet ds = new DataSet();
        // too far to be found by distance, near enough for a reference
        Node node = new Node(new LatLon(50.0009, 4));
        node.put("highway", "bus_stop");
        node.put("ref", "123");
        ds.addPrimitive(node);
        assertSame(node, GtfsOsmIntegrator.findMatchingPlatform(stop, GtfsOsmIntegrator.indexPlatformsByRef(ds, profile),
            ds, profile));
        assertNull(GtfsOsmIntegrator.findMatchingPlatform(stop,
            GtfsOsmIntegrator.indexPlatformsByRef(ds, GtfsOperatorProfile.GENERIC), ds, GtfsOperatorProfile.GENERIC));
        assertEquals("123", GtfsOsmIntegrator.newStopNode(stop, "bus", profile, "").get("ref"));
    }

    @Test
    void aStopTheRuleDoesNotFitKeepsItsStopCode() {
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withStopRefRule(GtfsStopRefRule.of("S:(\\d+)", "$1"));
        assertEquals("77", profile.stopRef(new GtfsStop("T:123", "77", "Stop", 50, 4)));
    }

    @Test
    void theRuleIsSavedWithTheProfileAndKeptByItsCopies() throws Exception {
        GtfsStopRefRule rule = GtfsStopRefRule.of("S:(\\d+)", "B$1");
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withStopRefRule(rule)
            .asProfileFor("x", "X", "").withStopRefKeys(List.of("ref")).withLeftHandTraffic(true);
        GtfsOperatorProfile read = GtfsOperatorProfile.fromJson(
            new ByteArrayInputStream(profile.toJsonString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(rule, read.getStopRefRule());
        assertNull(GtfsOperatorProfile.fromJson(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)))
            .getStopRefRule());
    }

    @Test
    void aRuleThatCannotWorkIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> GtfsStopRefRule.of("S:(", "$1"));
        assertThrows(IllegalArgumentException.class, () -> GtfsStopRefRule.of("S:\\d+", "$1"));
        assertNull(GtfsStopRefRule.of(" ", "$1"));
    }
}
