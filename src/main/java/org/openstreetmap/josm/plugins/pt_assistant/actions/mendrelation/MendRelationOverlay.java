// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.gui.layer.validation.PaintVisitor;
import org.openstreetmap.josm.tools.Pair;

/**
 * Temporary map overlays and parallel-line {@link PaintVisitor} used by the routing helper to highlight
 * candidate ways, current/target ways, and stop-way choices.
 */
final class MendRelationOverlay {

    private MendRelationOverlay() {
    }

    /** What a routing helper draws; JOSM and other actions have temporary layers too, such as the map grid. */
    abstract static class Drawing extends AbstractMapViewPaintable {
    }

    static AbstractMapViewPaintable stopWayLayer(
        Supplier<Map<Way, Color>> stopWayColors,
        Supplier<LatLon> askedStopAt
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                new MendRelationPaintVisitor(g, mv).drawWays(stopWayColors.get());
                LatLon atLatLon = askedStopAt.get();
                if (atLatLon != null) {
                    Point at = mv.getPoint(atLatLon);
                    int radius = 18;
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(Color.ORANGE);
                    g.setStroke(new java.awt.BasicStroke(4));
                    g.drawOval(at.x - radius, at.y - radius, 2 * radius, 2 * radius);
                }
            }
        };
    }

    static AbstractMapViewPaintable addLayer(
        Supplier<Map<Way, Character>> wayColoring,
        Supplier<Way> currentWay,
        Supplier<Way> wayToReachAfterGap,
        Map<Character, Color> characterColorMap,
        Color currentWayColor,
        Color nextWayColor
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                new MendRelationPaintVisitor(g, mv).drawFixVariantsWithParallelLines(
                    wayColoring.get(), currentWay.get(), wayToReachAfterGap.get(),
                    characterColorMap, currentWayColor, nextWayColor, true
                );
            }
        };
    }

    static AbstractMapViewPaintable removeLayer(
        Supplier<Map<Way, Character>> wayColoring,
        Supplier<Way> currentWay,
        Map<Character, Color> characterColorMap,
        Color currentWayColor,
        Color nextWayColor
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                new MendRelationPaintVisitor(g, mv).drawFixVariantsWithParallelLines(
                    wayColoring.get(), currentWay.get(), null,
                    characterColorMap, currentWayColor, nextWayColor, false
                );
            }
        };
    }

    static AbstractMapViewPaintable addMultipleLayer(
        Supplier<Map<Character, List<Way>>> wayListColoring,
        Supplier<List<Way>> currentEdge,
        Supplier<Way> wayToReachAfterGap,
        Map<Character, Color> characterColorMap,
        Color currentWayColor,
        Color nextWayColor
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                new MendRelationPaintVisitor(g, mv).drawMultipleVariants(
                    wayListColoring.get(), currentEdge.get(), wayToReachAfterGap.get(),
                    characterColorMap, currentWayColor, nextWayColor
                );
            }
        };
    }

    static final class MendRelationPaintVisitor extends PaintVisitor {
        private final Graphics2D g;
        private final MapView mv;
        private Map<Way, List<Character>> waysColoring;

        MendRelationPaintVisitor(Graphics2D g, MapView mv) {
            super(g, mv);
            this.g = g;
            this.mv = mv;
        }

        /** Draws each way in its colour, and nothing else. */
        void drawWays(Map<Way, Color> ways) {
            ways.forEach((way, color) -> drawSegmentsWithParallelLines(way.getNodePairs(false), color));
        }

        void drawMultipleVariants(
            Map<Character, List<Way>> fixVariants,
            List<Way> currentEdge,
            Way wayToReachAfterGap,
            Map<Character, Color> characterColorMap,
            Color currentWayColor,
            Color nextWayColor
        ) {
            waysColoring = new HashMap<>();
            addFixVariants(fixVariants);
            drawFixVariantsWithParallelLines(waysColoring, currentEdge, wayToReachAfterGap,
                characterColorMap, currentWayColor, nextWayColor);
        }

        void drawFixVariantsWithParallelLines(
            Map<Way, Character> wayColoring,
            Way currentWay,
            Way wayToReachAfterGap,
            Map<Character, Color> characterColorMap,
            Color currentWayColor,
            Color nextWayColor,
            boolean drawNextWay
        ) {
            wayColoring.entrySet().stream()
                .flatMap(entry -> entry.getKey().getNodePairs(false).stream()
                    .map(it -> Pair.create(characterColorMap.get(entry.getValue()), it)))
                .collect(Collectors.groupingBy(it -> it.a, Collectors.mapping(it -> it.b, Collectors.toList())))
                .forEach((color, nodePairs) -> drawSegmentsWithParallelLines(nodePairs, color));
            if (currentWay != null) {
                drawSegmentsWithParallelLines(currentWay.getNodePairs(false), currentWayColor);
            }
            if (drawNextWay && wayToReachAfterGap != null) {
                drawSegmentsWithParallelLines(wayToReachAfterGap.getNodePairs(false), nextWayColor);
            }
        }

        void drawFixVariantsWithParallelLines(
            Map<Way, List<Character>> waysColoring,
            List<Way> currentEdge,
            Way wayToReachAfterGap,
            Map<Character, Color> characterColorMap,
            Color currentWayColor,
            Color nextWayColor
        ) {
            for (Entry<Way, List<Character>> entry : waysColoring.entrySet()) {
                List<Color> wayColors = entry.getValue().stream().map(characterColorMap::get)
                    .collect(Collectors.toList());
                for (Pair<Node, Node> nodePair : entry.getKey().getNodePairs(false)) {
                    drawSegmentWithParallelLines(nodePair.a, nodePair.b, wayColors);
                }
            }
            drawSegmentsWithParallelLines(
                currentEdge.stream().flatMap(it -> it.getNodePairs(false).stream()).collect(Collectors.toList()),
                currentWayColor
            );
            if (wayToReachAfterGap != null) {
                drawSegmentsWithParallelLines(wayToReachAfterGap.getNodePairs(false), nextWayColor);
            }
        }

        private void drawSegmentsWithParallelLines(List<Pair<Node, Node>> nodePairs, Color color) {
            List<Color> colorList = Collections.singletonList(color);
            nodePairs.forEach(it -> drawSegmentWithParallelLines(it.a, it.b, colorList));
        }

        void drawSegmentWithParallelLines(Node n1, Node n2, List<Color> colors) {
            if (!n1.isDrawable() || !n2.isDrawable() || !isSegmentVisible(n1, n2)) {
                return;
            }

            Point p1 = mv.getPoint(n1);
            Point p2 = mv.getPoint(n2);
            double t = Math.atan2((double) p2.x - p1.x, (double) p2.y - p1.y);
            double cosT = 9 * Math.cos(t);
            double sinT = 9 * Math.sin(t);
            double heightCosT = 9 * Math.cos(t);
            double heightSinT = 9 * Math.sin(t);

            double prevPointX = p1.x;
            double prevPointY = p1.y;
            double nextPointX = p1.x + heightSinT;
            double nextPointY = p1.y + heightCosT;

            Color currentColor = colors.get(0);
            int i = 0;
            g.setColor(currentColor);
            g.fillOval(p1.x - 9, p1.y - 9, 18, 18);

            if (colors.size() == 1) {
                int[] xPoints = { (int) (p1.x + cosT), (int) (p2.x + cosT), (int) (p2.x - cosT), (int) (p1.x - cosT) };
                int[] yPoints = { (int) (p1.y - sinT), (int) (p2.y - sinT), (int) (p2.y + sinT), (int) (p1.y + sinT) };
                g.setColor(currentColor);
                g.fillPolygon(xPoints, yPoints, 4);
            } else if (colors.size() > 1) {
                boolean iterate = true;
                while (iterate) {
                    currentColor = colors.get(i % colors.size());

                    int[] xPoints = { (int) (prevPointX + cosT), (int) (nextPointX + cosT), (int) (nextPointX - cosT),
                            (int) (prevPointX - cosT) };
                    int[] yPoints = { (int) (prevPointY - sinT), (int) (nextPointY - sinT), (int) (nextPointY + sinT),
                            (int) (prevPointY + sinT) };
                    g.setColor(currentColor);
                    g.fillPolygon(xPoints, yPoints, 4);

                    prevPointX = prevPointX + heightSinT;
                    prevPointY = prevPointY + heightCosT;
                    nextPointX = nextPointX + heightSinT;
                    nextPointY = nextPointY + heightCosT;
                    i++;
                    if ((p1.x < p2.x && nextPointX >= p2.x) || (p1.x >= p2.x && nextPointX <= p2.x)) {
                        iterate = false;
                    }
                }

                int[] lastXPoints = { (int) (prevPointX + cosT), (int) (p2.x + cosT), (int) (p2.x - cosT),
                        (int) (prevPointX - cosT) };
                int[] lastYPoints = { (int) (prevPointY - sinT), (int) (p2.y - sinT), (int) (p2.y + sinT),
                        (int) (prevPointY + sinT) };
                g.setColor(currentColor);
                g.fillPolygon(lastXPoints, lastYPoints, 4);
            }

            g.setColor(currentColor);
            g.fillOval(p2.x - 9, p2.y - 9, 18, 18);
        }

        void addFixVariants(Map<Character, List<Way>> fixVariants) {
            for (Entry<Character, List<Way>> entry : fixVariants.entrySet()) {
                Character currentFixVariantLetter = entry.getKey();
                for (Way way : entry.getValue()) {
                    List<Character> letterList = waysColoring.computeIfAbsent(way, k -> new ArrayList<>());
                    if (!letterList.contains(currentFixVariantLetter)) {
                        letterList.add(currentFixVariantLetter);
                    }
                }
            }
        }
    }
}
