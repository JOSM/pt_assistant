// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Assigns rainbow hues to ordered route stops and interpolates colors for the ways between them.
 */
public final class RainbowRouteSegmenter {
    public record StopColor(OsmPrimitive primitive, boolean isStopPosition, int index, Color color) {}

    public record WayColor(Way way, int intervalIndex, Color color) {}

    public record RainbowPlan(List<StopColor> stops, List<WayColor> ways) {}

    private record RouteWay(Way way, Relation sourceSegment) {}

    private static final Color UNATTACHED_COLOR = new Color(160, 160, 160, 200);
    private static final Color ALTERNATING_EVEN = new Color(0x00897B);
    private static final Color ALTERNATING_ODD = new Color(0xD81B60);
    private static final float GOLDEN_CONJUGATE = 0.38196602f;

    private RainbowRouteSegmenter() {
    }

    /**
     * Computes a rainbow color for stop {@code index} out of {@code totalStops} (red to violet).
     */
    public static Color stopColor(int index, int totalStops) {
        if (totalStops <= 1) {
            return Color.getHSBColor(0.0f, 0.9f, 0.9f);
        }
        float hue = (float) (index * 0.85 / (totalStops - 1));
        return Color.getHSBColor(hue, 0.9f, 0.9f);
    }

    /**
     * Linearly interpolates RGB channels between two colors for {@code t} in {@code [0, 1]}.
     */
    public static Color interpolateColor(Color c1, Color c2, double t) {
        double clamped = Math.max(0.0, Math.min(1.0, t));
        int r = (int) Math.round(c1.getRed() + (c2.getRed() - c1.getRed()) * clamped);
        int g = (int) Math.round(c1.getGreen() + (c2.getGreen() - c1.getGreen()) * clamped);
        int b = (int) Math.round(c1.getBlue() + (c2.getBlue() - c1.getBlue()) * clamped);
        int a = (int) Math.round(c1.getAlpha() + (c2.getAlpha() - c1.getAlpha()) * clamped);
        return new Color(r, g, b, a);
    }

    /**
     * Returns a contrasting color in the opposite hue (+180 degrees on the color wheel) to {@code color}.
     */
    public static Color oppositeContrastColor(Color color) {
        float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), null);
        float oppositeHue = (hsb[0] + 0.5f) % 1.0f;
        Color rgb = Color.getHSBColor(oppositeHue, Math.max(0.8f, hsb[1]), Math.max(0.85f, hsb[2]));
        return new Color(rgb.getRed(), rgb.getGreen(), rgb.getBlue(), color.getAlpha());
    }

    /**
     * Returns alternating high-contrast colors for consecutive segments.
     */
    public static Color alternatingSegmentColor(int index) {
        return (index % 2 == 0) ? ALTERNATING_EVEN : ALTERNATING_ODD;
    }

    /**
     * Segments {@code relation} into rainbow-colored stops and way segments using the opposite-hue strategy.
     */
    public static RainbowPlan segment(Relation relation) {
        return segment(relation, RainbowSegmentStyle.OPPOSITE_TO_STOPS);
    }

    /**
     * Segments {@code relation} into rainbow-colored stops and way segments using {@code style}.
     */
    public static RainbowPlan segment(Relation relation, RainbowSegmentStyle style) {
        return segment(relation, style, null);
    }

    /**
     * Segments {@code relation} into rainbow-colored stops and way segments using {@code style}
     * and optional multi-route {@code wayBundles} for bundle-segment alternation.
     */
    public static RainbowPlan segment(
            Relation relation, RainbowSegmentStyle style, Map<Way, List<Relation>> wayBundles) {
        RainbowSegmentStyle resolvedStyle = style == null ? RainbowSegmentStyle.OPPOSITE_TO_STOPS : style;
        if (relation == null) {
            return new RainbowPlan(List.of(), List.of());
        }

        List<RelationMember> stopMembers = new ArrayList<>();
        List<RouteWay> routeWays = new ArrayList<>();
        Set<Relation> visitedSegments = new LinkedHashSet<>();
        visitedSegments.add(relation);
        for (RelationMember rm : relation.getMembers()) {
            if (PTStop.isPTStop(rm) && rm.getMember() != null && !rm.getMember().isIncomplete()) {
                stopMembers.add(rm);
            } else if (rm.isWay() && RouteUtils.isPTWay(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                routeWays.add(new RouteWay(rm.getWay(), null));
            } else if (rm.isRelation() && RouteUtils.isPTWay(rm) && rm.getRelation() != null) {
                expandSegmentWays(rm.getRelation(), rm.getRelation(), visitedSegments, routeWays);
            }
        }

        int totalStops = stopMembers.size();
        List<StopColor> stops = new ArrayList<>(totalStops);
        for (int i = 0; i < totalStops; i++) {
            RelationMember rm = stopMembers.get(i);
            stops.add(new StopColor(rm.getMember(), PTStop.isPTStopPosition(rm), i, stopColor(i, totalStops)));
        }

        if (routeWays.isEmpty()) {
            return new RainbowPlan(List.copyOf(stops), List.of());
        }

        Map<Relation, Color> segmentColors = new LinkedHashMap<>();
        Map<Relation, Integer> segmentIndices = new LinkedHashMap<>();
        int segmentOrder = 0;
        for (RouteWay rw : routeWays) {
            if (rw.sourceSegment() != null && !segmentColors.containsKey(rw.sourceSegment())) {
                float hue = (segmentOrder * GOLDEN_CONJUGATE) % 1.0f;
                segmentColors.put(rw.sourceSegment(), Color.getHSBColor(hue, 0.9f, 0.9f));
                segmentIndices.put(rw.sourceSegment(), segmentOrder);
                segmentOrder++;
            }
        }

        if (totalStops < 2) {
            Color single = totalStops == 1
                    ? oppositeContrastColor(stops.get(0).color())
                    : UNATTACHED_COLOR;
            List<WayColor> wayColors = new ArrayList<>(routeWays.size());
            for (RouteWay rw : routeWays) {
                Color c;
                if (resolvedStyle == RainbowSegmentStyle.ALTERNATING) {
                    c = rw.sourceSegment() != null
                            ? alternatingSegmentColor(segmentIndices.get(rw.sourceSegment()))
                            : alternatingSegmentColor(0);
                } else {
                    c = rw.sourceSegment() != null ? segmentColors.get(rw.sourceSegment()) : single;
                }
                wayColors.add(new WayColor(rw.way(), 0, c));
            }
            return new RainbowPlan(List.copyOf(stops), List.copyOf(wayColors));
        }

        int[] wayInterval = new int[routeWays.size()];
        int currentStop = 0;
        for (int wIdx = 0; wIdx < routeWays.size(); wIdx++) {
            Way way = routeWays.get(wIdx).way();
            while (currentStop + 1 < totalStops && startsAtStop(way, stops.get(currentStop + 1).primitive())) {
                currentStop++;
            }
            wayInterval[wIdx] = Math.min(currentStop, totalStops - 2);
            while (currentStop + 1 < totalStops && isWayAtOrPastStop(way, stops.get(currentStop + 1).primitive())) {
                currentStop++;
            }
        }

        int[] countsPerInterval = new int[totalStops - 1];
        for (int wIdx = 0; wIdx < routeWays.size(); wIdx++) {
            if (routeWays.get(wIdx).sourceSegment() == null) {
                countsPerInterval[wayInterval[wIdx]]++;
            }
        }

        int[] bundleSegments = computeBundleSegmentIndices(routeWays, wayBundles);

        int[] seenPerInterval = new int[totalStops - 1];
        List<WayColor> wayColors = new ArrayList<>(routeWays.size());
        for (int wIdx = 0; wIdx < routeWays.size(); wIdx++) {
            RouteWay rw = routeWays.get(wIdx);
            int interval = wayInterval[wIdx];
            Color c;
            if (resolvedStyle == RainbowSegmentStyle.ALTERNATING) {
                if (rw.sourceSegment() != null) {
                    c = alternatingSegmentColor(segmentIndices.get(rw.sourceSegment()));
                } else if (bundleSegments != null) {
                    c = alternatingSegmentColor(bundleSegments[wIdx]);
                } else {
                    c = alternatingSegmentColor(interval);
                }
            } else if (rw.sourceSegment() != null) {
                c = segmentColors.get(rw.sourceSegment());
            } else {
                int count = countsPerInterval[interval];
                int pos = seenPerInterval[interval]++;
                double t = count <= 1 ? 0.5 : (pos + 0.5) / count;
                c = oppositeContrastColor(
                        interpolateColor(stops.get(interval).color(), stops.get(interval + 1).color(), t));
            }
            wayColors.add(new WayColor(rw.way(), interval, c));
        }

        return new RainbowPlan(List.copyOf(stops), List.copyOf(wayColors));
    }

    private static int[] computeBundleSegmentIndices(
            List<RouteWay> routeWays, Map<Way, List<Relation>> wayBundles) {
        if (wayBundles == null || wayBundles.isEmpty() || routeWays.isEmpty()) {
            return null;
        }
        int[] indices = new int[routeWays.size()];
        int seg = 0;
        List<Relation> prevBundle = null;
        boolean sawMultipleBundles = false;
        for (int i = 0; i < routeWays.size(); i++) {
            List<Relation> bundle = wayBundles.getOrDefault(routeWays.get(i).way(), List.of());
            if (i > 0 && !bundle.equals(prevBundle)) {
                seg++;
                sawMultipleBundles = true;
            }
            indices[i] = seg;
            prevBundle = bundle;
        }
        return sawMultipleBundles ? indices : null;
    }

    private static void expandSegmentWays(
        Relation segment,
        Relation rootSegment,
        Set<Relation> visited,
        List<RouteWay> out
    ) {
        if (segment == null || segment.isDeleted() || segment.isIncomplete() || !visited.add(segment)) {
            return;
        }
        for (RelationMember rm : segment.getMembers()) {
            if (rm.isWay() && RouteUtils.isPTWay(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                out.add(new RouteWay(rm.getWay(), rootSegment));
            } else if (rm.isRelation() && RouteUtils.isPTWay(rm) && rm.getRelation() != null) {
                expandSegmentWays(rm.getRelation(), rootSegment, visited, out);
            }
        }
    }

    private static boolean startsAtStop(Way way, OsmPrimitive stopPrimitive) {
        return stopPrimitive instanceof Node stopNode && way.getNodesCount() > 0 && way.firstNode().equals(stopNode);
    }

    private static boolean isWayAtOrPastStop(Way way, OsmPrimitive stopPrimitive) {
        if (stopPrimitive instanceof Node stopNode) {
            return way.containsNode(stopNode);
        }
        ILatLon center = stopPrimitive.getBBox().getCenter();
        if (center == null || way.getNodesCount() == 0) {
            return false;
        }
        double firstDist = way.firstNode().greatCircleDistance(center);
        double lastDist = way.lastNode().greatCircleDistance(center);
        return firstDist < 30.0 && firstDist <= lastDist;
    }
}
