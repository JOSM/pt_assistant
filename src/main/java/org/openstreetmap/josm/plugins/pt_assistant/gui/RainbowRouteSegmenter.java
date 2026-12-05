// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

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

    private static final Color UNATTACHED_COLOR = new Color(160, 160, 160, 200);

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
     * Segments {@code relation} into rainbow-colored stops and interpolated way segments between stops.
     */
    public static RainbowPlan segment(Relation relation) {
        if (relation == null) {
            return new RainbowPlan(List.of(), List.of());
        }

        List<RelationMember> stopMembers = new ArrayList<>();
        List<Way> ways = new ArrayList<>();
        for (RelationMember rm : relation.getMembers()) {
            if (PTStop.isPTStop(rm) && rm.getMember() != null && !rm.getMember().isIncomplete()) {
                stopMembers.add(rm);
            } else if (rm.isWay() && RouteUtils.isPTWay(rm) && rm.getWay() != null && !rm.getWay().isIncomplete()) {
                ways.add(rm.getWay());
            }
        }

        int totalStops = stopMembers.size();
        List<StopColor> stops = new ArrayList<>(totalStops);
        for (int i = 0; i < totalStops; i++) {
            RelationMember rm = stopMembers.get(i);
            stops.add(new StopColor(rm.getMember(), PTStop.isPTStopPosition(rm), i, stopColor(i, totalStops)));
        }

        if (ways.isEmpty()) {
            return new RainbowPlan(List.copyOf(stops), List.of());
        }
        if (totalStops < 2) {
            Color single = totalStops == 1 ? stops.get(0).color() : UNATTACHED_COLOR;
            List<WayColor> wayColors = ways.stream()
                .map(w -> new WayColor(w, 0, single))
                .toList();
            return new RainbowPlan(List.copyOf(stops), wayColors);
        }

        int[] wayInterval = new int[ways.size()];
        int currentStop = 0;
        for (int wIdx = 0; wIdx < ways.size(); wIdx++) {
            Way way = ways.get(wIdx);
            while (currentStop + 1 < totalStops && startsAtStop(way, stops.get(currentStop + 1).primitive())) {
                currentStop++;
            }
            wayInterval[wIdx] = Math.min(currentStop, totalStops - 2);
            while (currentStop + 1 < totalStops && isWayAtOrPastStop(way, stops.get(currentStop + 1).primitive())) {
                currentStop++;
            }
        }

        int[] countsPerInterval = new int[totalStops - 1];
        for (int interval : wayInterval) {
            countsPerInterval[interval]++;
        }

        int[] seenPerInterval = new int[totalStops - 1];
        List<WayColor> wayColors = new ArrayList<>(ways.size());
        for (int wIdx = 0; wIdx < ways.size(); wIdx++) {
            int interval = wayInterval[wIdx];
            int count = countsPerInterval[interval];
            int pos = seenPerInterval[interval]++;
            double t = count <= 1 ? 0.5 : (pos + 0.5) / count;
            Color c = interpolateColor(stops.get(interval).color(), stops.get(interval + 1).color(), t);
            wayColors.add(new WayColor(ways.get(wIdx), interval, c));
        }

        return new RainbowPlan(List.copyOf(stops), List.copyOf(wayColors));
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
