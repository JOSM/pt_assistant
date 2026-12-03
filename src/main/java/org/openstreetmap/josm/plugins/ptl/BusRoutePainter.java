// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.ptl;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.tools.ColorHelper;
import org.openstreetmap.josm.tools.Logging;

/** Paints the composed bus routes on their geographic paths. */
final class BusRoutePainter {
    private static final float LINE_WIDTH = 3;
    private static final double LINE_SPACING = 5;
    private static final Color[] FALLBACK_COLORS = {
        new Color(0x1464BF), new Color(0xC62A39), new Color(0x167342),
        new Color(0x7F3DA8), new Color(0x9B4A13), new Color(0x007878)
    };

    private BusRoutePainter() {
    }

    static void paint(Graphics2D graphics, Function<Node, Point2D> project, Rectangle viewport,
            ComposedBusRoutes model, boolean arrows, boolean labels) {
        List<Route> routes = new ArrayList<>(model.routes());
        routes.sort(Comparator.comparingLong(route -> route.relation().getUniqueId()));
        Map<List<Long>, Edge> edges = new HashMap<>();
        Map<Route, List<WayOccurrence>> paths = new LinkedHashMap<>();
        for (Route route : routes) {
            List<WayOccurrence> occurrences = route.path().stream()
                    .flatMap(entry -> entry.ways().stream()).collect(Collectors.toList());
            paths.put(route, occurrences);
            for (WayOccurrence way : occurrences) {
                List<Node> nodes = geometry(way);
                for (int i = 1; i < nodes.size(); i++) {
                    Node first = nodes.get(i - 1);
                    Node last = nodes.get(i);
                    Edge edge = edges.computeIfAbsent(edgeKey(way, first, last), key -> new Edge(first));
                    edge.routes.add(route.relation().getUniqueId());
                }
            }
        }

        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(LINE_WIDTH, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            List<StopMarker> stops = new ArrayList<>();
            for (Map.Entry<Route, List<WayOccurrence>> path : paths.entrySet()) {
                paintRoute(g, project, viewport, edges, path.getKey(), path.getValue(), arrows, labels, stops);
            }
            for (StopMarker stop : stops) {
                Shape marker = new Ellipse2D.Double(stop.point.getX() - 3, stop.point.getY() - 3, 6, 6);
                g.setColor(Color.WHITE);
                g.fill(marker);
                g.setColor(stop.color);
                g.setStroke(new BasicStroke(1.5f));
                g.draw(marker);
            }
        } finally {
            g.dispose();
        }
    }

    private static List<Node> geometry(WayOccurrence way) {
        if (way.nodes().isEmpty() && !way.way().isIncomplete() && !way.way().isClosed()) {
            return way.way().getNodes();
        }
        return way.nodes();
    }

    private static List<Long> edgeKey(WayOccurrence way, Node first, Node last) {
        long a = first.getUniqueId();
        long b = last.getUniqueId();
        return Arrays.asList(way.way().getUniqueId(), Math.min(a, b), Math.max(a, b));
    }

    private static void paintRoute(Graphics2D g, Function<Node, Point2D> project, Rectangle viewport,
            Map<List<Long>, Edge> edges, Route route, List<WayOccurrence> ways, boolean arrows, boolean labels,
            List<StopMarker> stops) {
        Relation relation = route.relation();
        Color color = color(relation);
        long routeId = relation.getUniqueId();
        Path2D line = new Path2D.Double();
        Path2D direction = new Path2D.Double();
        Map<Integer, Point2D[]> positions = new HashMap<>();
        Node previous = null;
        Point2D labelPosition = null;
        double longestVisibleEdge = 0;
        for (WayOccurrence way : ways) {
            List<Node> nodes = geometry(way);
            boolean directed = !way.nodes().isEmpty();
            if (!directed) {
                previous = null;
            }
            if (nodes.isEmpty()) {
                continue;
            }

            Point2D[] wayPositions = new Point2D[nodes.size()];
            positions.put(way.memberIndex(), wayPositions);
            for (int i = 1; i < nodes.size(); i++) {
                Node first = nodes.get(i - 1);
                Node last = nodes.get(i);
                if (!first.isLatLonKnown() || !last.isLatLonKnown()) {
                    previous = null;
                    continue;
                }
                Edge edge = edges.get(edgeKey(way, first, last));
                Point2D a = project.apply(first);
                Point2D b = project.apply(last);
                double length = a.distance(b);
                if (length == 0) {
                    continue;
                }

                double offset = edge.offset(routeId, first);
                double dx = (b.getX() - a.getX()) / length;
                double dy = (b.getY() - a.getY()) / length;
                double startX = a.getX() - dy * offset;
                double startY = a.getY() + dx * offset;
                double endX = b.getX() - dy * offset;
                double endY = b.getY() + dx * offset;
                if (first.equals(previous)) {
                    line.lineTo(startX, startY);
                } else {
                    line.moveTo(startX, startY);
                }
                line.lineTo(endX, endY);
                previous = last;

                double midX = (startX + endX) / 2;
                double midY = (startY + endY) / 2;
                if (length >= 45 && arrows && directed) {
                    direction.moveTo(midX - 5 * dx + 3 * dy, midY - 5 * dy - 3 * dx);
                    direction.lineTo(midX, midY);
                    direction.lineTo(midX - 5 * dx - 3 * dy, midY - 5 * dy + 3 * dx);
                }
                if (labels && length > longestVisibleEdge && viewport.contains(midX, midY)) {
                    longestVisibleEdge = length;
                    labelPosition = new Point2D.Double(midX, midY);
                }
                wayPositions[i - 1] = new Point2D.Double(startX, startY);
                wayPositions[i] = new Point2D.Double(endX, endY);
            }
            if (!directed) {
                previous = null;
            }
        }
        g.setColor(color);
        g.draw(line);
        g.setColor(Color.WHITE);
        g.draw(direction);
        String ref = relation.get("ref");
        if (labelPosition != null && ref != null && !ref.isEmpty()) {
            drawLabel(g, color, ref, labelPosition);
        }
        Set<Point2D> markedPositions = new HashSet<>();
        route.stops().forEach(call -> {
            Point2D[] wayPositions = positions.get(call.wayMemberIndex());
            int node = call.nodeIndex();
            if (wayPositions != null && node >= 0 && node < wayPositions.length && wayPositions[node] != null
                    && markedPositions.add(wayPositions[node])) {
                stops.add(new StopMarker(wayPositions[node], color));
            }
        });
    }

    private static void drawLabel(Graphics2D g, Color color, String ref, Point2D position) {
        int width = g.getFontMetrics().stringWidth(ref);
        int height = g.getFontMetrics().getHeight();
        int x = (int) position.getX() - width / 2;
        int y = (int) position.getY() - 5;
        g.setColor(Color.WHITE);
        g.fillRoundRect(x - 3, y - height, width + 6, height, 4, 4);
        g.setColor(color.darker());
        g.drawString(ref, x, y - g.getFontMetrics().getDescent());
    }

    private static Color color(Relation relation) {
        String tag = relation.get("colour");
        if (tag != null) {
            try {
                Color color = ColorHelper.html2color(tag);
                if (color != null) {
                    return color;
                }
            } catch (RuntimeException e) {
                Logging.trace(e);
            }
        }
        return FALLBACK_COLORS[Math.floorMod(Long.hashCode(relation.getUniqueId()), FALLBACK_COLORS.length)];
    }

    private static final class Edge {
        private final Node first;
        private final TreeSet<Long> routes = new TreeSet<>();

        Edge(Node first) {
            this.first = first;
        }

        double offset(long route, Node start) {
            double offset = (routes.headSet(route).size() - (routes.size() - 1) / 2.0) * LINE_SPACING;
            return start.equals(first) ? offset : -offset;
        }
    }

    private static final class StopMarker {
        private final Point2D point;
        private final Color color;

        StopMarker(Point2D point, Color color) {
            this.point = point;
            this.color = color;
        }
    }
}
