// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;

/** Reading what a report row points at, with the column lists of the real reports. */
class ReportJumpTest {

    private static final PrimitiveId R5 = new SimplePrimitiveId(5, OsmPrimitiveType.RELATION);

    private static ReportJump.Target of(List<String> columns, Object... row) {
        return ReportJump.of(columns, Arrays.asList(row));
    }

    @Test
    void routeRowsLoadTheRoute() {
        ReportJump.Target t = of(List.of("relation_id", "name", "ref", "stops", "unplaced"), "5", "Bus 1", "1", "9",
            "0");
        assertEquals(List.of(R5), t.load());
        assertEquals(List.of(R5), t.select());
    }

    @Test
    void extraStopLoadsTheRouteAndSelectsTheStop() {
        ReportJump.Target t = of(List.of("relation_id", "name", "ref", "osm_pos", "member_type", "member_id",
            "gtfs_stop_id", "stop_name", "reason"), "5", "Bus 1", "1", "3", "n", "77", "s1", "One", "x");
        assertEquals(List.of(R5), t.load());
        assertEquals(List.of(new SimplePrimitiveId(77, OsmPrimitiveType.NODE)), t.select());
    }

    @Test
    void stopRowsLoadTheStop() {
        ReportJump.Target t = of(List.of("feed_id", "osm_type", "osm_id", "osm_name", "osm_lat", "osm_lon",
            "lifecycle", "ref_key", "gtfs_stop_id", "gtfs_name", "gtfs_lat", "gtfs_lon", "distance_m"),
            "f", "w", "12", "Stop", "51", "4", "", "ref", "s1", "Stop", "51.001", "4", "111");
        assertEquals(List.of(new SimplePrimitiveId(12, OsmPrimitiveType.WAY)), t.load());
    }

    @Test
    void segmentsSelectTheirFirstAndLastWay() {
        List<String> cols = List.of("segment_id", "line_refs", "lines", "routes", "ways", "length_m", "first_way_id",
            "last_way_id");
        ReportJump.Target t = of(cols, "ab12", "1, 2", "2", "2", "2", "140", "101", "102");
        assertEquals(List.of(new SimplePrimitiveId(101, OsmPrimitiveType.WAY),
            new SimplePrimitiveId(102, OsmPrimitiveType.WAY)), t.select());
        assertEquals(1, of(cols, "ab12", "1", "1", "1", "1", "70", "101", "101").select().size());
    }

    @Test
    void sharedStreetGoesToTheRouteMaster() {
        List<String> cols = List.of("line", "other_line", "shared_ways", "shared_m", "pct_of_line",
            "pct_of_other_line", "line_key", "other_line_key");
        assertEquals(List.of(R5), of(cols, "1", "2", "3", "300", "10", "20", "m5", "m6").load());
        // a line without route_master has no object to show
        assertTrue(of(cols, "1", "2", "3", "300", "10", "20", "r:1|x|y", "m6").isEmpty());
    }

    @Test
    void gtfsStopsGoToTheirPositionOrAreLookedUp() {
        ReportJump.Target placed = of(List.of("feed_id", "stop_id", "stop_name", "lat", "lon", "stop_ref"),
            "f", "s1", "One", "51.0", "4.5", "s1");
        assertEquals(new LatLon(51.0, 4.5), placed.point());
        assertTrue(placed.load().isEmpty());

        ReportJump.Target hop = of(List.of("feed_id", "gtfs_route_id", "ref", "from_stop_id", "from_name",
            "to_stop_id", "to_name", "variants", "run_by_osm_lines"), "f", "R1", "1", "s1", "One", "s2", "Two", "1",
            null);
        assertNull(hop.point());
        assertEquals("f", hop.feedId());
        assertEquals("s1", hop.stopId());
    }

    @Test
    void summaryRowsNameNothing() {
        assertTrue(of(List.of("what", "n", "newest"), "routes", "3", null).isEmpty());
        assertTrue(of(List.of("relation_id"), (Object) null).isEmpty());
    }
}
