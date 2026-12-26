// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Pure geometry and color helpers for rendering shared route line bundles as parallel spider lanes.
 */
public final class SpiderOffsetCalculator {
    public record OffsetPoint(double x, double y) {}


    private static final PTAssistantPaintVisitor.RefTagComparator REF_COMPARATOR =
        new PTAssistantPaintVisitor.RefTagComparator();

    private static final Comparator<Relation> ROUTE_ORDER = Comparator
        .comparing((Relation r) -> r.hasKey("ref") ? r.get("ref") : "", REF_COMPARATOR)
        .thenComparingLong(Relation::getUniqueId);

    private SpiderOffsetCalculator() {
    }

    /**
     * Computes the centered perpendicular screen offset in pixels for {@code laneIndex} out of {@code laneCount}.
     */
    public static double laneOffset(int laneIndex, int laneCount, double laneSpacingPx) {
        if (laneCount <= 1) {
            return 0.0;
        }
        return (laneIndex - (laneCount - 1) / 2.0) * laneSpacingPx;
    }

    /**
     * Returns whether {@code way} is at least {@code minLengthMeters} long in real-world meters.
     */
    public static boolean shouldShowWayForMinLength(Way way, double minLengthMeters) {
        if (way == null) {
            return false;
        }
        if (minLengthMeters <= 0.0) {
            return true;
        }
        return way.getLength() >= minLengthMeters;
    }

    /**
     * Offsets a polyline perpendicularly by {@code offsetPx} in screen space.
     */
    public static List<OffsetPoint> offsetPolyline(List<OffsetPoint> points, double offsetPx) {
        if (points.size() < 2 || Math.abs(offsetPx) < 1e-6) {
            return List.copyOf(points);
        }
        int n = points.size();
        List<OffsetPoint> segNormals = new ArrayList<>(n - 1);
        for (int i = 0; i < n - 1; i++) {
            double dx = points.get(i + 1).x() - points.get(i).x();
            double dy = points.get(i + 1).y() - points.get(i).y();
            double len = Math.hypot(dx, dy);
            if (len < 1e-6) {
                segNormals.add(new OffsetPoint(0.0, 0.0));
            } else {
                segNormals.add(new OffsetPoint(-dy / len, dx / len));
            }
        }

        List<OffsetPoint> result = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            double nx;
            double ny;
            if (i == 0) {
                nx = segNormals.get(0).x();
                ny = segNormals.get(0).y();
            } else if (i == n - 1) {
                nx = segNormals.get(n - 2).x();
                ny = segNormals.get(n - 2).y();
            } else {
                OffsetPoint nPrev = segNormals.get(i - 1);
                OffsetPoint nNext = segNormals.get(i);
                double sx = nPrev.x() + nNext.x();
                double sy = nPrev.y() + nNext.y();
                double slen = Math.hypot(sx, sy);
                if (slen < 1e-6) {
                    nx = nPrev.x();
                    ny = nPrev.y();
                } else {
                    nx = sx / slen;
                    ny = sy / slen;
                }
            }
            OffsetPoint p = points.get(i);
            result.add(new OffsetPoint(p.x() + nx * offsetPx, p.y() + ny * offsetPx));
        }
        return result;
    }

    /** Stretches shorter than this on the screen, in pixels, are left out: beside the line they only make it wild. */
    private static final double SHORTEST_PX = 2;
    /** At a corner the line is at most this many times further away than beside the stretches there. */
    private static final double LONGEST_CORNER = 1.5;

    /**
     * Returns the line beside a polyline, which can be at another distance for each of its stretches. It stays at
     * that distance in a bend, and goes around the end where the polyline turns back.
     *
     * @param points the points of the polyline
     * @param offsets for each stretch, how far beside it the line is in pixels: to the right on the screen, seen in the
     *        direction of the polyline, or to the left if negative
     * @return the points of the line beside it
     */
    public static List<OffsetPoint> offsetStretches(List<OffsetPoint> points, List<Double> offsets) {
        List<OffsetPoint> kept = new ArrayList<>();
        List<Double> keptOffsets = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            OffsetPoint p = points.get(i);
            OffsetPoint last = kept.isEmpty() ? null : kept.get(kept.size() - 1);
            if (last != null && Math.hypot(p.x() - last.x(), p.y() - last.y()) < SHORTEST_PX) {
                continue;
            }
            kept.add(p);
            if (last != null) {
                keptOffsets.add(offsets.get(i - 1));
            }
        }
        List<OffsetPoint> out = new ArrayList<>();
        for (int i = 0; i < kept.size() && kept.size() > 1; i++) {
            OffsetPoint p = kept.get(i);
            OffsetPoint before = i == 0 ? null : normal(kept.get(i - 1), p);
            OffsetPoint after = i == kept.size() - 1 ? null : normal(p, kept.get(i + 1));
            OffsetPoint corner = before == null || after == null ? null
                : corner(before, keptOffsets.get(i - 1), after, keptOffsets.get(i));
            if (corner != null) {
                out.add(new OffsetPoint(p.x() + corner.x(), p.y() + corner.y()));
                continue;
            }
            if (before != null) {
                double d = keptOffsets.get(i - 1);
                out.add(new OffsetPoint(p.x() + before.x() * d, p.y() + before.y() * d));
            }
            if (after != null) {
                double d = keptOffsets.get(i);
                out.add(new OffsetPoint(p.x() + after.x() * d, p.y() + after.y() * d));
            }
        }
        return out;
    }

    /**
     * Returns where the lines beside two stretches meet, as seen from the point between the stretches.
     *
     * @return null if they do not meet, or too far away
     */
    private static OffsetPoint corner(OffsetPoint before, double beforeOffset, OffsetPoint after, double afterOffset) {
        double turn = before.x() * after.y() - before.y() * after.x();
        boolean straight = Math.abs(turn) < 0.2 && before.x() * after.x() + before.y() * after.y() > 0;
        if (straight) {
            double x = (before.x() + after.x()) / 2;
            double y = (before.y() + after.y()) / 2;
            double scale = beforeOffset / (x * x + y * y);
            return beforeOffset == afterOffset ? new OffsetPoint(x * scale, y * scale) : null;
        }
        double x = (beforeOffset * after.y() - afterOffset * before.y()) / turn;
        double y = (afterOffset * before.x() - beforeOffset * after.x()) / turn;
        return Math.hypot(x, y) <= LONGEST_CORNER * Math.max(Math.abs(beforeOffset), Math.abs(afterOffset))
            ? new OffsetPoint(x, y) : null;
    }

    /** Returns the vector of length 1 that points to the right of the way from one point to another. */
    private static OffsetPoint normal(OffsetPoint from, OffsetPoint to) {
        double dx = to.x() - from.x();
        double dy = to.y() - from.y();
        double length = Math.hypot(dx, dy);
        return new OffsetPoint(-dy / length, dx / length);
    }

    /**
     * Collects the sorted list of route relations traversing each {@link Way}.
     */
    public static Map<Way, List<Relation>> collectWayBundles(Collection<Relation> routes) {
        List<Relation> sortedRoutes = routes.stream()
            .filter(r -> r != null && !r.isDeleted())
            .distinct()
            .sorted(ROUTE_ORDER)
            .toList();

        Map<Way, Set<Relation>> raw = new LinkedHashMap<>();
        for (Relation route : sortedRoutes) {
            List<Way> ways = new ArrayList<>();
            collectRouteWays(route, new LinkedHashSet<>(), ways);
            for (Way way : ways) {
                raw.computeIfAbsent(way, k -> new LinkedHashSet<>()).add(route);
            }
        }

        Map<Way, List<Relation>> bundles = new LinkedHashMap<>(raw.size());
        raw.forEach((way, rels) -> bundles.put(way, List.copyOf(rels)));
        return bundles;
    }

    /**
     * Collects the distinct colors each {@link Way} segment must render for the given route relations.
     * Duplicate colors required by multiple relations on the same way are collapsed to a single entry.
     */
    public static Map<Way, List<Color>> collectWayColors(Collection<Relation> routes) {
        Map<Way, List<Relation>> bundles = collectWayBundles(routes);
        List<Relation> orderedRoutes = new ArrayList<>();
        Set<Relation> seenRoutes = new LinkedHashSet<>();
        for (List<Relation> rels : bundles.values()) {
            for (Relation rel : rels) {
                if (seenRoutes.add(rel)) {
                    orderedRoutes.add(rel);
                }
            }
        }

        Map<Relation, Color> routeColors = new LinkedHashMap<>(orderedRoutes.size());
        Set<Color> usedColors = new LinkedHashSet<>();
        Map<String, Color> refFallbackColors = new LinkedHashMap<>();
        int fallbackIdx = 0;

        for (Relation rel : orderedRoutes) {
            Color explicit = resolveExplicitColor(rel);
            if (explicit != null) {
                routeColors.put(rel, explicit);
                usedColors.add(explicit);
            }
        }
        for (Relation rel : orderedRoutes) {
            if (routeColors.containsKey(rel)) {
                continue;
            }
            String ref = rel.hasKey("ref") ? rel.get("ref") : null;
            if (ref != null && !ref.isBlank() && refFallbackColors.containsKey(ref)) {
                routeColors.put(rel, refFallbackColors.get(ref));
                continue;
            }
            Color fallback = nextDistinctFallbackColor(fallbackIdx++, usedColors);
            usedColors.add(fallback);
            routeColors.put(rel, fallback);
            if (ref != null && !ref.isBlank()) {
                refFallbackColors.put(ref, fallback);
            }
        }

        Map<Way, List<Color>> wayColors = new LinkedHashMap<>(bundles.size());
        for (Map.Entry<Way, List<Relation>> entry : bundles.entrySet()) {
            Set<Color> distinct = new LinkedHashSet<>();
            for (Relation rel : entry.getValue()) {
                Color color = routeColors.get(rel);
                if (color != null) {
                    distinct.add(color);
                }
            }
            wayColors.put(entry.getKey(), List.copyOf(distinct));
        }
        return wayColors;
    }

    private static Color resolveExplicitColor(Relation relation) {
        return LineColors.explicitColor(relation);
    }

    private static Color nextDistinctFallbackColor(int startIndex, Set<Color> usedColors) {
        return LineColors.distinctFallback(startIndex, usedColors);
    }

    private static void collectRouteWays(Relation relation, Set<Relation> visited, List<Way> out) {
        if (relation == null || relation.isDeleted() || relation.isIncomplete() || !visited.add(relation)) {
            return;
        }
        for (RelationMember rm : relation.getMembers()) {
            if (rm.isWay() && RouteUtils.isPTWay(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                out.add(rm.getWay());
            } else if (rm.isRelation() && RouteUtils.isPTWay(rm) && rm.getRelation() != null) {
                collectRouteWays(rm.getRelation(), visited, out);
            }
        }
    }

    /**
     * Resolves a route's OSM {@code colour} tag or falls back to a distinct HSB color.
     */
    public static Color resolveRouteColor(Relation relation, int fallbackIndex, int totalRoutes) {
        if (relation != null && relation.hasKey("colour")) {
            Color parsed = parseColor(relation.get("colour"));
            if (parsed != null) {
                return parsed;
            }
        }
        int denom = Math.max(1, totalRoutes);
        float hue = (float) ((fallbackIndex % denom) / (double) denom);
        return Color.getHSBColor(hue, 0.85f, 0.85f);
    }

    static Color parseColor(String raw) {
        return LineColors.parseColor(raw);
    }
}
