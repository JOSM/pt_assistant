// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.network.CorridorView;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;

/**
 * The network as the cache stores it, ready to draw like the spider view: per way of a cached route path its
 * simplified shape, the lines using it in lane order, and an orientation that keeps lanes on their side along a
 * corridor. Lines get their tagged colour, else a distinct fallback colour shared by lines with the same ref.
 */
public final class CachedNetwork {

    /** A line: a route_master, or routes with the same ref, operator and network. */
    public record CachedLine(String key, String ref, Color colour) {
    }

    /**
     * Holds a way of the cached network with its shape and the lines using it.
     *
     * @param points the way's simplified shape, in its own node order
     * @param reversed whether to draw it against that order
     * @param lines the lines using it, in lane order
     */
    public record CachedWay(long wayId, List<LatLon> points, boolean reversed, List<CachedLine> lines) {
    }

    /** One (way, line) pair as the cache returns it. */
    public record Row(long wayId, String shape, String lineKey) {
    }

    /** One line as the cache returns it; colour is the tagged value, may be null. */
    public record LineRow(String key, String ref, String colour) {
    }

    static final Comparator<CachedLine> LINE_ORDER = (a, b) -> {
        int c = CorridorView.compareRefs(a.ref(), b.ref());
        return c != 0 ? c : a.key().compareTo(b.key());
    };

    private CachedNetwork() {
        // static only
    }

    /** Returns the lines by key, each with its colour; fallback colours depend on all lines, not only those in view. */
    public static Map<String, CachedLine> lines(List<LineRow> rows) {
        List<LineRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(LineRow::ref, CorridorView::compareRefs).thenComparing(LineRow::key));
        Set<Color> used = new LinkedHashSet<>();
        Map<String, Color> tagged = new HashMap<>();
        for (LineRow r : sorted) {
            Color c = r.colour() == null || r.colour().isEmpty() ? null : LineColors.parseColor(r.colour());
            if (c != null) {
                tagged.put(r.key(), c);
                used.add(c);
            }
        }
        Map<String, CachedLine> lines = new LinkedHashMap<>();
        Map<String, Color> byRef = new HashMap<>();
        int fallback = 0;
        for (LineRow r : sorted) {
            Color c = tagged.get(r.key());
            boolean hasRef = r.ref() != null && !r.ref().isBlank();
            if (c == null && hasRef) {
                c = byRef.get(r.ref());
            }
            if (c == null) {
                c = LineColors.distinctFallback(fallback++, used);
                used.add(c);
                if (hasRef) {
                    byRef.put(r.ref(), c);
                }
            }
            lines.put(r.key(), new CachedLine(r.key(), r.ref(), c));
        }
        return lines;
    }

    /** Returns the ways of {@code rows} with their lanes, oriented together. */
    public static List<CachedWay> ways(List<Row> rows, Map<String, CachedLine> lines) {
        Map<Long, List<LatLon>> shapes = new LinkedHashMap<>();
        Map<Long, Set<CachedLine>> lanes = new HashMap<>();
        for (Row r : rows) {
            CachedLine line = lines.get(r.lineKey());
            if (line == null || r.shape() == null) {
                continue;
            }
            if (!shapes.containsKey(r.wayId())) {
                List<LatLon> points = ShapeCodec.decode(r.shape());
                if (points.size() < 2) {
                    continue;
                }
                shapes.put(r.wayId(), points);
            }
            lanes.computeIfAbsent(r.wayId(), k -> new LinkedHashSet<>()).add(line);
        }
        Map<Long, Boolean> reversed = CorridorView.orient(shapes.keySet(), id -> end(shapes.get(id), true),
            id -> end(shapes.get(id), false), id -> id);
        List<CachedWay> ways = new ArrayList<>(shapes.size());
        shapes.forEach((id, points) -> ways.add(new CachedWay(id, points, reversed.getOrDefault(id, false),
            lanes.get(id).stream().sorted(LINE_ORDER).toList())));
        return ways;
    }

    /** The first or last point, as the 1e-5 degree grid the shape is stored on: ways meeting at a node share it. */
    private static Object end(List<LatLon> points, boolean first) {
        LatLon p = points.get(first ? 0 : points.size() - 1);
        return List.of(Math.round(p.lat() * 1e5), Math.round(p.lon() * 1e5));
    }
}
