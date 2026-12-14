// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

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

class GtfsStopKeyDetectorTest {

    @BeforeAll
    static void setUp() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private static List<GtfsStop> stops(int count) {
        List<GtfsStop> out = new ArrayList<>();
        for (int k = 0; k < count; k++) {
            out.add(new GtfsStop("S" + (1000 + k), String.valueOf(500 + k), "Stop " + k, -23.5 + k * 0.001, -46.6));
        }
        return out;
    }

    private static DataSet platforms(int count, String key, boolean code) {
        DataSet ds = new DataSet();
        for (int k = 0; k < count; k++) {
            Node node = new Node(new LatLon(-23.5 + k * 0.001, -46.6));
            node.put("highway", "bus_stop");
            node.put(key, code ? String.valueOf(500 + k) : "S" + (1000 + k));
            ds.addPrimitive(node);
        }
        return ds;
    }

    @Test
    void proposesTheTagThatHoldsTheStopIds() {
        DataSet ds = platforms(8, "gtfs_id", false);

        GtfsStopKeyDetector.Finding found = GtfsStopKeyDetector.propose(ds, stops(8), GtfsOperatorProfile.GENERIC);

        assertNotNull(found);
        assertEquals("gtfs_id", found.key());
        assertEquals(8, found.byStopId());
        assertEquals(0, found.byCode());
    }

    @Test
    void proposesAnOperatorRefThatHoldsTheStopCodes() {
        DataSet ds = platforms(6, "ref:SPTrans", true);

        GtfsStopKeyDetector.Finding found = GtfsStopKeyDetector.propose(ds, stops(6), GtfsOperatorProfile.GENERIC);

        assertNotNull(found);
        assertEquals("ref:SPTrans", found.key());
        assertEquals(6, found.byCode());
    }

    @Test
    void aTagTheProfileLooksAtAlreadyIsNotProposed() {
        assertNull(GtfsStopKeyDetector.propose(platforms(8, "ref", true), stops(8), GtfsOperatorProfile.GENERIC));
    }

    @Test
    void aFewChanceMatchesAreNotEnough() {
        assertNull(GtfsStopKeyDetector.propose(platforms(3, "gtfs_id", false), stops(8), GtfsOperatorProfile.GENERIC),
            "three platforms say little");

        DataSet mostlyOther = platforms(5, "gtfs_id", false);
        for (int k = 0; k < 20; k++) {
            Node node = new Node(new LatLon(-23.6, -46.6 + k * 0.001));
            node.put("highway", "bus_stop");
            node.put("gtfs_id", "other" + k);
            mostlyOther.addPrimitive(node);
        }
        assertNull(GtfsStopKeyDetector.propose(mostlyOther, stops(40), GtfsOperatorProfile.GENERIC),
            "the tag mostly holds something else");
    }

    @Test
    void notProposedWhenATagOfTheProfileMatchesAsWell() {
        DataSet ds = platforms(8, "gtfs_id", false);
        ds.getNodes().forEach(node -> node.put("gtfs:stop_id", node.get("gtfs_id")));

        assertNull(GtfsStopKeyDetector.propose(ds, stops(8), GtfsOperatorProfile.GENERIC));
    }

    @Test
    void tagsThatAreNoIdentifiersAndThingsThatAreNoPlatformsAreIgnored() {
        DataSet ds = platforms(8, "name", false);
        for (int k = 0; k < 8; k++) {
            Node node = new Node(new LatLon(-23.7, -46.6 + k * 0.001));
            node.put("public_transport", "stop_position");
            node.put("gtfs_id", "S" + (1000 + k));
            ds.addPrimitive(node);
        }

        assertEquals(List.of(), GtfsStopKeyDetector.scan(ds, stops(8)));
    }

    @Test
    void theProfileKeepsTheNewTagFirstAndSurvivesSaving() throws Exception {
        GtfsOperatorProfile updated = GtfsOperatorProfile.GENERIC
            .asProfileFor("sptrans", "SPTrans", "sp:").withStopRefKeys(List.of("gtfs_id", "ref"));

        GtfsOperatorProfile read = GtfsOperatorProfile.fromJson(
            new ByteArrayInputStream(updated.toJsonString().getBytes(StandardCharsets.UTF_8)));

        assertEquals("sptrans", read.getId());
        assertEquals(List.of("gtfs_id", "ref"), read.getStopRefKeys());
        assertNull(GtfsStopKeyDetector.propose(platforms(8, "gtfs_id", false), stops(8), read));
    }

    @Test
    void theCommonStartOfTheRouteIdsEndsAtASeparator() {
        assertEquals("gr:delijn:", GtfsOperatorProfile.commonRouteIdPrefix(List.of("gr:delijn:1", "gr:delijn:20", "gr:delijn:21")));
        assertEquals("", GtfsOperatorProfile.commonRouteIdPrefix(List.of("1012-10", "1015-10")));
        assertEquals("", GtfsOperatorProfile.commonRouteIdPrefix(List.of("only")));
    }
}
