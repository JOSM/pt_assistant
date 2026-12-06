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
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Pure geometry and color helpers for rendering shared route line bundles as parallel spider lanes.
 */
public final class SpiderOffsetCalculator {
    public record OffsetPoint(double x, double y) {}

    private static final Map<String, Color> NAMED_COLORS = Map.ofEntries(
        Map.entry("red", new Color(0xE53935)),
        Map.entry("blue", new Color(0x1E88E5)),
        Map.entry("green", new Color(0x43A047)),
        Map.entry("yellow", new Color(0xFDD835)),
        Map.entry("orange", new Color(0xFB8C00)),
        Map.entry("purple", new Color(0x8E24AA)),
        Map.entry("magenta", new Color(0xD81B60)),
        Map.entry("cyan", new Color(0x00ACC1)),
        Map.entry("brown", new Color(0x6D4C41)),
        Map.entry("black", new Color(0x212121)),
        Map.entry("grey", new Color(0x757575)),
        Map.entry("gray", new Color(0x757575))
    );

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
     * Returns whether a spider-bundled way with {@code laneCount} lanes fits within {@code maxOffsetMeters}
     * at the given map scale ({@code metersPerPixel}).
     */
    public static boolean shouldShowWayForMaxOffset(
            int laneCount, double laneSpacingPx, double metersPerPixel, double maxOffsetMeters) {
        if (laneCount <= 1) {
            return true;
        }
        double maxOffsetPx = ((laneCount - 1) / 2.0) * laneSpacingPx;
        double maxOffsetM = maxOffsetPx * Math.max(0.0, metersPerPixel);
        return maxOffsetM <= maxOffsetMeters;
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
        if (relation == null) {
            return null;
        }
        if (relation.hasKey("colour")) {
            Color parsed = parseColor(relation.get("colour"));
            if (parsed != null) {
                return parsed;
            }
        }
        for (var ref : relation.getReferrers()) {
            if (ref instanceof Relation master && !master.isDeleted()
                    && master.hasTag("type", "route_master") && master.hasKey("colour")) {
                Color parsed = parseColor(master.get("colour"));
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private static Color nextDistinctFallbackColor(int startIndex, Set<Color> usedColors) {
        int attempt = startIndex;
        for (int tries = 0; tries < 32; tries++) {
            float hue = (attempt * 0.38196602f) % 1.0f;
            Color candidate = Color.getHSBColor(hue, 0.85f, 0.85f);
            if (!isVisuallyCloseToAny(candidate, usedColors)) {
                return candidate;
            }
            attempt++;
        }
        return Color.getHSBColor((startIndex * 0.38196602f) % 1.0f, 0.85f, 0.85f);
    }

    private static boolean isVisuallyCloseToAny(Color candidate, Set<Color> usedColors) {
        for (Color existing : usedColors) {
            int dr = candidate.getRed() - existing.getRed();
            int dg = candidate.getGreen() - existing.getGreen();
            int db = candidate.getBlue() - existing.getBlue();
            if (dr * dr + dg * dg + db * db < 3600) {
                return true;
            }
        }
        return false;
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
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        Color named = NAMED_COLORS.get(trimmed);
        if (named != null) {
            return named;
        }
        if (trimmed.startsWith("#")) {
            String hex = trimmed.substring(1);
            try {
                if (hex.length() == 6) {
                    return new Color(Integer.parseInt(hex, 16));
                }
                if (hex.length() == 3) {
                    int r = Integer.parseInt(hex.substring(0, 1), 16) * 17;
                    int g = Integer.parseInt(hex.substring(1, 2), 16) * 17;
                    int b = Integer.parseInt(hex.substring(2, 3), 16) * 17;
                    return new Color(r, g, b);
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
