// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;

class OsmCacheUpdaterTest {

    private static final OsmCacheDb.BBox BOX = new OsmCacheDb.BBox(50.5, 2.5, 51.5, 6.0);

    @Test
    void queryIsLimitedToTheFeedBox() {
        String q = OsmCacheUpdater.buildQuery(BOX, java.util.Map.of("ref:De_Lijn", Set.of("101", "102"),
            "gtfs:stop_id", Set.of("101", "102")), Set.of("R1"), List.of("12"), false);
        String box = "(50.500000,2.500000,51.500000,6.000000);";
        // the box limits the searches by tag only: a global [bbox] would drop the route_masters
        assertTrue(q.startsWith("[out:xml][timeout:180];"), q);
        assertTrue(q.contains("rel(br.routes)[\"type\"=\"route_master\"]->.masters;"), q);
        assertTrue(q.contains("node(w.allways);"), q);
        assertTrue(q.contains("nwr[\"ref:De_Lijn\"~\"^(101|102)$\"]" + box), q);
        assertTrue(q.contains("nwr[\"gtfs:stop_id\"~\"^(101|102)$\"]" + box), q);
        assertTrue(q.contains("rel[\"type\"=\"route\"][\"gtfs:route_id\"~\"^(R1)$\"]" + box), q);
        // OSM routes rarely have gtfs:route_id: also the routes through the stops with the line number
        assertTrue(q.contains("way(r.routes)->.routeways;"), q);
        assertTrue(q.contains("rel(bn.stops)[\"type\"=\"route\"][\"ref\"~\"(^|;) *(12) *(;|$)\",i];"), q);
    }

    @Test
    void manyStopsAreFetchedByKey() {
        String q = OsmCacheUpdater.buildQuery(BOX, java.util.Map.of("ref:De_Lijn", Set.of("1")), Set.of(), List.of(), true);
        assertTrue(q.contains("nwr[\"ref:De_Lijn\"](50.500000,2.500000,51.500000,6.000000);"), q);
        assertFalse(q.contains("\"ref:De_Lijn\"~"), q);
        assertFalse(q.contains(".routes"), q);
        // the roads and stop_positions next to the stops come along
        assertTrue(q.contains("(.stops;)->.near;"), q);
        assertTrue(q.contains("way(around.near:20)[highway][highway!~"), q);
        assertTrue(q.contains("node(around.near:30)[public_transport=stop_position]->.nearpos;"), q);
        assertTrue(q.contains(".nearways; .nearrails; .nearpos; .areapos;)->.all;"), q);
    }

    @Test
    void longIdListsAreSplit() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < OsmCacheUpdater.IDS_PER_REGEX * 2 + 1; i++) {
            ids.add("id" + i);
        }
        assertEquals(3, OsmCacheUpdater.regexChunks(ids).size());
    }

    @Test
    void refreshQueryAsksByIdWithoutBox() {
        List<OsmCacheDb.ObjRef> refs = new ArrayList<>();
        for (long i = 1; i <= OsmCacheUpdater.IDS_PER_STATEMENT + 1; i++) {
            refs.add(new OsmCacheDb.ObjRef("n", i));
        }
        refs.add(new OsmCacheDb.ObjRef("w", 7));
        refs.add(new OsmCacheDb.ObjRef("r", 9));
        String q = OsmCacheUpdater.buildRefreshQuery(refs);
        assertFalse(q.contains("bbox"), q);
        assertEquals(2, q.split("node\\(id:", -1).length - 1, "node ids split into two statements");
        assertTrue(q.contains("way(id:7);"), q);
        assertTrue(q.contains("rel(id:9);"), q);
        assertTrue(q.contains("node(w.allways);"), q);
        assertFalse(q.contains("way(r.all)"), q);
        assertTrue(OsmCacheUpdater.buildRefreshQuery(refs, true).contains("(.all; way(r.all);)->.all;"));
    }

    @Test
    void escaping() {
        assertEquals("a\\\\.b", OsmCacheUpdater.escapeForOverpassRegex("a.b"));
        assertEquals("a\\\"b", OsmCacheUpdater.escapeForOverpassRegex("a\"b"));
        assertEquals("k\\\"x", OsmCacheUpdater.escapeForOverpassString("k\"x"));
    }

    @Test
    void remarkErrorsAreDetected() {
        assertNull(OsmCacheUpdater.remarkError("<osm><node id=\"1\"/></osm>"));
        assertEquals("runtime error: Query timed out in \"query\" at line 3 after 180 seconds.",
            OsmCacheUpdater.remarkError("<osm><remark> runtime error: Query timed out in \"query\" at line 3 "
                + "after 180 seconds. </remark></osm>"));
    }
    /** After Overpass failed once in the session it is not asked again: the callers go to the OSM API at once. */
    @Test
    void overpassIsNotAskedAgainAfterItFailedInThisSession() {
        OverpassStatus.failed("HTTP 502: Bad Gateway");
        try {
            java.io.IOException e = assertThrows(java.io.IOException.class,
                () -> OsmCacheUpdater.runOverpass("[out:xml];node(1);out;"));
            assertTrue(e.getMessage().contains("HTTP 502"), e.getMessage());
        } finally {
            OverpassStatus.reset();
        }
    }
    @Test
    void aServersErrorPageBecomesOneShortLine() {
        String page = "ResponseCode=502, Error Body=<html>\n<head><title>502 Bad Gateway</title></head>\n<body>"
            + "<h1>Gateway Timeout</h1>\n</body></html>";
        assertEquals("ResponseCode=502, Error Body= 502 Bad Gateway Gateway Timeout",
            OverpassStatus.shortMessage(page).replaceAll("\\s+", " "));
        assertTrue(OverpassStatus.shortMessage("x".repeat(500)).length() <= 160);
    }

    @Test
    void whatAnAnswerLacksOrHasAnOlderVersionOfIsAskedAgain() {
        java.time.LocalDate today = java.time.LocalDate.now();
        List<OsmCacheDb.CachedObject> cached = List.of(
            new OsmCacheDb.CachedObject("n", 1, 3, 51.0, 4.0, "{}", today, List.of(), List.of()),
            new OsmCacheDb.CachedObject("n", 2, 3, 51.0, 4.0, "{}", today, List.of(), List.of()),
            new OsmCacheDb.CachedObject("n", 3, 3, 51.0, 4.0, "{}", today, List.of(), List.of()),
            new OsmCacheDb.CachedObject("r", 4, 2, Double.NaN, Double.NaN, "{}", today, List.of(), List.of()));
        org.openstreetmap.josm.data.osm.DataSet answer = new org.openstreetmap.josm.data.osm.DataSet();
        // the same version, and a newer one: current
        answer.addPrimitive(node(1, 3));
        answer.addPrimitive(node(2, 5));
        // the server that answered has not seen the last upload yet
        answer.addPrimitive(node(3, 2));
        // relation 4 is not in the answer at all: deleted, or uploaded just now

        assertEquals(List.of(new OsmCacheDb.ObjRef("n", 3), new OsmCacheDb.ObjRef("r", 4)),
            OsmCacheUpdater.behind(cached, answer));
    }

    private static org.openstreetmap.josm.data.osm.Node node(long id, int version) {
        org.openstreetmap.josm.data.osm.Node n = new org.openstreetmap.josm.data.osm.Node(id, version);
        n.setCoor(new org.openstreetmap.josm.data.coor.LatLon(51.0, 4.0));
        return n;
    }

    @Test
    void aLineIsAlsoFoundByItsOperatorAndNumberInTheBoxAroundItsStops() {
        OsmCacheDb.BBox box = OsmCacheUpdater.boxAround(List.of(new double[] {51.0, 4.2}, new double[] {50.9, 4.5},
            new double[] {51.1, 4.4}));
        assertEquals(new OsmCacheDb.BBox(50.9, 4.2, 51.1, 4.5), box);
        assertNull(OsmCacheUpdater.boxAround(List.of()));

        String q = OsmCacheUpdater.buildQuery(box, java.util.Map.of("gtfs:stop_id", Set.of("101")), Set.of("R1"),
            List.of("12"), false, "De \"Lijn\"");
        assertTrue(q.contains("rel[\"type\"=\"route\"][\"operator\"=\"De \\\"Lijn\\\"\"]"
            + "[\"ref\"~\"(^|;) *(12) *(;|$)\",i](50.900000,4.200000,51.100000,4.500000);"), q);
        // without an operator the query is as before
        assertFalse(OsmCacheUpdater.buildQuery(box, java.util.Map.of("gtfs:stop_id", Set.of("101")), Set.of("R1"),
            List.of("12"), false).contains("operator"));
    }

    @Test
    void platformsWithoutAReferenceAreAskedForByPlace() {
        String q = OsmCacheUpdater.buildQuery(BOX, java.util.Map.of("gtfs:stop_id", Set.of("101")), Set.of("R1"),
            List.of("12"), false, "De Lijn", List.of(new double[] {51.0, 4.2}, new double[] {51.1, 4.25}), 50);
        assertTrue(q.contains("nwr[\"highway\"=\"bus_stop\"](50.500000,2.500000,51.500000,6.000000); "), q);
        assertTrue(q.contains("  nwr.platforms(around:50,51.000000,4.200000);\n"
            + "  nwr.platforms(around:50,51.100000,4.250000);\n)->.stops;"), q);
        // so that the routes of any operator with that number are found through them
        assertTrue(q.contains("rel(bn.stops)[\"type\"=\"route\"][\"ref\"~"), q);
        // also if no stop has a reference to look for
        assertTrue(OsmCacheUpdater.buildQuery(BOX, java.util.Map.of(), Set.of("R1"), List.of("12"), false, "De Lijn",
            List.of(new double[] {51.0, 4.2}), 50).contains(")->.stops;"));
    }

    @Test
    void everySearchByTagIsLimitedToTheBox() {
        for (String operator : new String[] {null, "", "De Lijn"}) {
            for (boolean allStops : new boolean[] {true, false}) {
                String q = OsmCacheUpdater.buildQuery(BOX, java.util.Map.of("gtfs:stop_id", Set.of("101")),
                    Set.of("R1"), List.of("12"), allStops, operator, List.of(new double[] {51.0, 4.2}), 50);
                for (String statement : q.split(";\\s")) {
                    // one that starts with a tag filter searches the whole world without a box
                    if (statement.strip().matches("\\(?(node|way|rel|nwr)\\[.*")) {
                        assertTrue(statement.contains("](50.500000,2.500000,51.500000,6.000000)"), statement + " in " + q);
                    }
                }
            }
        }
    }

    @Test
    void looseStopPositionsOfADownloadDoNotGoToTheLayer() {
        org.openstreetmap.josm.data.osm.DataSet answer = new org.openstreetmap.josm.data.osm.DataSet();
        org.openstreetmap.josm.data.osm.Node onWay = stopPosition(answer, 1);
        org.openstreetmap.josm.data.osm.Node other = node(2, 1);
        answer.addPrimitive(other);
        org.openstreetmap.josm.data.osm.Way road = new org.openstreetmap.josm.data.osm.Way(10, 1);
        road.setNodes(List.of(onWay, other));
        road.put("highway", "residential");
        answer.addPrimitive(road);
        org.openstreetmap.josm.data.osm.Node inRoute = stopPosition(answer, 3);
        org.openstreetmap.josm.data.osm.Relation route = new org.openstreetmap.josm.data.osm.Relation(20, 1);
        route.put("type", "route");
        route.addMember(new org.openstreetmap.josm.data.osm.RelationMember("stop", inRoute));
        answer.addPrimitive(route);
        org.openstreetmap.josm.data.osm.Node inArea = stopPosition(answer, 4);
        org.openstreetmap.josm.data.osm.Relation area = new org.openstreetmap.josm.data.osm.Relation(21, 1);
        area.put("type", "public_transport");
        area.put("public_transport", "stop_area");
        area.addMember(new org.openstreetmap.josm.data.osm.RelationMember("stop", inArea));
        answer.addPrimitive(area);
        stopPosition(answer, 5);

        org.openstreetmap.josm.data.osm.DataSet shown = OsmCacheUpdater.forLayer(answer);
        org.openstreetmap.josm.data.osm.OsmPrimitiveType node = org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE;
        // on a way of the download, or a member of one of its routes: shown
        assertFalse(shown.getPrimitiveById(1, node).isIncomplete());
        assertFalse(shown.getPrimitiveById(3, node).isIncomplete());
        // only in a stop area: the area keeps its member, but the node is not loaded
        assertTrue(shown.getPrimitiveById(4, node).isIncomplete());
        assertEquals(1, ((org.openstreetmap.josm.data.osm.Relation) shown.getPrimitiveById(21,
            org.openstreetmap.josm.data.osm.OsmPrimitiveType.RELATION)).getMembersCount());
        // on its own: not there at all
        assertNull(shown.getPrimitiveById(5, node));
        // the download itself, which the cache reads, is as it came
        assertEquals(5, answer.getNodes().stream().filter(n -> !n.isIncomplete()).count());

        // a node the layer has already stays as it is there
        org.openstreetmap.josm.data.osm.DataSet layer = new org.openstreetmap.josm.data.osm.DataSet();
        stopPosition(layer, 4);
        new org.openstreetmap.josm.data.osm.DataSetMerger(layer, shown).merge();
        assertFalse(layer.getPrimitiveById(4, node).isIncomplete());
        assertNull(layer.getPrimitiveById(5, node));
    }

    private static org.openstreetmap.josm.data.osm.Node stopPosition(org.openstreetmap.josm.data.osm.DataSet ds,
        long id) {
        org.openstreetmap.josm.data.osm.Node n = node(id, 1);
        n.put("public_transport", "stop_position");
        ds.addPrimitive(n);
        return n;
    }
}
