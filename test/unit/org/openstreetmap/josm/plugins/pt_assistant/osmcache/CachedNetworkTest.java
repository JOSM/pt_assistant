// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedNetwork.CachedLine;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedNetwork.CachedWay;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedNetwork.LineRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedNetwork.Row;

/** The cached network map's lanes, colours and orientation, from cache rows. */
class CachedNetworkTest {

    private static String shape(double... lonLat) {
        List<LatLon> points = new java.util.ArrayList<>();
        for (int i = 0; i < lonLat.length; i += 2) {
            points.add(new LatLon(lonLat[i + 1], lonLat[i]));
        }
        return ShapeCodec.encode(points);
    }

    @Test
    void taggedColoursAreKeptAndLinesWithOneRefShareAFallback() {
        Map<String, CachedLine> lines = CachedNetwork.lines(List.of(
            new LineRow("m1", "10", "#ff0000"),
            new LineRow("r:2|a|n", "2", null),
            new LineRow("r:2|b|n", "2", null),
            new LineRow("r:3|a|n", "3", "bogus")));
        assertEquals(List.of("2", "2", "3", "10"), lines.values().stream().map(CachedLine::ref).toList());
        assertEquals(new Color(0xff0000), lines.get("m1").colour());
        assertEquals(lines.get("r:2|a|n").colour(), lines.get("r:2|b|n").colour());
        assertNotEquals(lines.get("r:2|a|n").colour(), lines.get("r:3|a|n").colour());
        assertNotEquals(new Color(0xff0000), lines.get("r:3|a|n").colour());
    }

    /** a -> b drawn forward; c drawn from b's end back to its own start: c is reversed, lines in ref order. */
    @Test
    void waysAreOrientedTogetherAndLanesFollowTheRefs() {
        Map<String, CachedLine> lines = CachedNetwork.lines(List.of(new LineRow("m1", "12", null),
            new LineRow("m2", "3", null)));
        String a = shape(4.0, 51.0, 4.001, 51.0);
        String c = shape(4.002, 51.0, 4.001, 51.0);
        List<CachedWay> ways = CachedNetwork.ways(List.of(new Row(1, a, "m1"), new Row(1, a, "m2"),
            new Row(2, c, "m1"), new Row(3, null, "m1"), new Row(4, a, "unknown")), lines);
        assertEquals(2, ways.size());
        CachedWay first = ways.get(0);
        assertEquals(1, first.wayId());
        assertFalse(first.reversed());
        assertEquals(List.of("3", "12"), first.lines().stream().map(CachedLine::ref).toList());
        assertTrue(ways.get(1).reversed());
        assertEquals(2, first.points().size());
    }
}
