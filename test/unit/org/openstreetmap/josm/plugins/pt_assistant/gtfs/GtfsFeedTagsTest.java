// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedTags.Style;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/** Tests the tags that say which feed the GTFS ids of a route are from. */
class GtfsFeedTagsTest {
    private static final String CODE = "SE-Samtrafiken";
    private static final GtfsFeedTags SUFFIX = new GtfsFeedTags(Style.SUFFIX, CODE);
    private static final GtfsFeedTags FEED_TAG = new GtfsFeedTags(Style.FEED_TAG, CODE);
    private static final GtfsVariant VARIANT = new GtfsVariant("r1", List.of("a", "b"), 2, "s1", "B", List.of("t2", "t1"));

    private static Map<String, String> after(GtfsFeedTags tags, Map<String, String> before, GtfsVariant variant, boolean all) {
        Map<String, String> out = new TreeMap<>(before);
        tags.routeEdits(before, variant, all).forEach((k, v) -> {
            if (v.isEmpty()) {
                out.remove(k);
            } else {
                out.put(k, v);
            }
        });
        return out;
    }

    @Test
    void withoutACodeOnlyTheIdsAreWritten() {
        Map<String, String> ids = Map.of("gtfs:route_id", "r1", "gtfs:shape_id", "s1");
        assertEquals(ids, after(GtfsFeedTags.DEFAULT, Map.of(), VARIANT, true));
        assertEquals(ids, after(new GtfsFeedTags(Style.SUFFIX, ""), Map.of(), VARIANT, true));
        assertEquals(ids, after(new GtfsFeedTags(Style.SUFFIX, "sweden"), Map.of(), VARIANT, true));
        assertEquals(Map.of("gtfs:route_id", "r1"), after(GtfsFeedTags.DEFAULT, ids,
            new GtfsVariant("r1", List.of("a", "b"), 2, "", "B"), true));
    }

    @Test
    void withoutACodeTheKeysAMapperChoseStay() {
        assertEquals(Map.of("gtfs:route_id:SE-Samtrafiken", "r1", "gtfs:shape_id:SE-Samtrafiken", "s1"),
            after(GtfsFeedTags.DEFAULT, Map.of("gtfs:route_id:SE-Samtrafiken", "r1"), VARIANT, true));
    }

    @Test
    void theFeedGoesInItsOwnTagOrBehindTheKeys() {
        Map<String, String> plain = Map.of("gtfs:feed", CODE, "gtfs:route_id", "r1", "gtfs:shape_id", "s1",
            "gtfs:trip_id:sample", "t1");
        Map<String, String> behind = Map.of("gtfs:route_id:SE-Samtrafiken", "r1", "gtfs:shape_id:SE-Samtrafiken", "s1",
            "gtfs:trip_id:sample:SE-Samtrafiken", "t1");
        assertEquals(plain, after(FEED_TAG, Map.of(), VARIANT, true));
        assertEquals(behind, after(SUFFIX, Map.of(), VARIANT, true));
        // from one way to the other, without a mix of both
        assertEquals(behind, after(SUFFIX, plain, VARIANT, true));
        assertEquals(plain, after(FEED_TAG, behind, VARIANT, true));
        assertTrue(SUFFIX.routeEdits(behind, VARIANT, true).isEmpty());
        assertTrue(FEED_TAG.routeEdits(plain, VARIANT, true).isEmpty());
    }

    @Test
    void tagsOfAnotherFeedStay() {
        Map<String, String> other = Map.of("gtfs:feed", "SE-Other", "gtfs:route_id", "9", "gtfs:trip_id:sample", "x");
        for (GtfsFeedTags tags : List.of(SUFFIX, FEED_TAG)) {
            Map<String, String> out = after(tags, other, VARIANT, true);
            other.forEach((k, v) -> assertEquals(v, out.get(k)));
            assertEquals("r1", out.get("gtfs:route_id:SE-Samtrafiken"));
        }
    }

    @Test
    void aSampleTripStaysAsLongAsItIsRight() {
        Map<String, String> tags = Map.of("gtfs:route_id:SE-Samtrafiken", "r1", "gtfs:shape_id:SE-Samtrafiken", "s1",
            "gtfs:trip_id:sample:SE-Samtrafiken", "t2", "gtfs:release_date:SE-Samtrafiken", "2026-12-01");
        assertTrue(SUFFIX.routeEdits(tags, VARIANT, true).isEmpty());
        GtfsVariant later = new GtfsVariant("r1", List.of("a", "b"), 1, "s1", "B", List.of("t9"));
        assertTrue(SUFFIX.routeEdits(tags, later, false).isEmpty());
        // the release was that of the old trip
        assertEquals(Map.of("gtfs:trip_id:sample:SE-Samtrafiken", "t9", "gtfs:release_date:SE-Samtrafiken", ""),
            SUFFIX.routeEdits(tags, later, true));
    }

    @Test
    void theRouteMasterNamesTheRoutesOfItsLine() {
        assertTrue(GtfsFeedTags.DEFAULT.masterEdits(Map.of(), List.of("r1"), List.of("r1")).isEmpty());
        assertEquals(Map.of("gtfs:feed", CODE, "gtfs:route_id", "r1;r2"),
            FEED_TAG.masterEdits(Map.of(), List.of("r1", "r2", "r1"), List.of("r1", "r2")));
        assertEquals(Map.of("gtfs:route_id:SE-Samtrafiken", "r2;r1"), SUFFIX.masterEdits(
            Map.of("gtfs:route_id:SE-Samtrafiken", "gone;r2"), List.of("r1"), List.of("r1", "r2")));
    }

    @Test
    void onlyIdsOfThisFeedAreRead() {
        Relation route = new Relation();
        route.put("gtfs:route_id:SE-Samtrafiken", "r1");
        assertEquals("r1", SUFFIX.get(route, "gtfs:route_id"));
        assertEquals("r1", FEED_TAG.get(route.getKeys(), "gtfs:route_id"));
        assertEquals("", GtfsFeedTags.DEFAULT.get(route, "gtfs:route_id"));
        assertEquals("", new GtfsFeedTags(Style.SUFFIX, "SE-Other").get(route, "gtfs:route_id"));
        assertEquals("r1", GtfsFeedTags.ofAnyFeed(route, "gtfs:route_id"));
        assertNull(GtfsFeedTags.ofAnyFeed(route, "gtfs:shape_id"));

        Relation plain = new Relation();
        plain.put("gtfs:route_id", "r1");
        assertEquals("r1", SUFFIX.get(plain, "gtfs:route_id"));
        plain.put("gtfs:feed", "SE-Other");
        assertEquals("", SUFFIX.get(plain, "gtfs:route_id"));
        assertEquals("r1", GtfsFeedTags.DEFAULT.get(plain, "gtfs:route_id"));
    }

    @Test
    void theProfileKeepsTheChoice() throws Exception {
        GtfsOperatorProfile p = GtfsOperatorProfile.GENERIC.withFeedTags(SUFFIX).withOperator("SL", "ref:SL")
            .withLeftHandTraffic(true);
        assertEquals(SUFFIX, p.getFeedTags());
        assertEquals(SUFFIX, GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            p.toJsonString().getBytes(StandardCharsets.UTF_8))).getFeedTags());
        assertEquals(GtfsFeedTags.DEFAULT, GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            "{\"id\":\"x\",\"name\":\"X\"}".getBytes(StandardCharsets.UTF_8))).getFeedTags());
    }

    @Test
    void codesAndLinks() {
        assertTrue(GtfsFeedTags.isCode("DE-BY-MVV"));
        assertFalse(GtfsFeedTags.isCode("sweden"));
        assertEquals("https://ptna.openstreetmap.de/gtfs/compare-routes.php?feed=SE-Samtrafiken&route_id=a%3Ab&relation=5",
            PtnaLinks.route(CODE, "a:b", 5));
        assertEquals("https://ptna.openstreetmap.de/gtfs/SE/trips.php?feed=SE-Samtrafiken&route_id=9", PtnaLinks.route(CODE, "9", 0));
    }
}
