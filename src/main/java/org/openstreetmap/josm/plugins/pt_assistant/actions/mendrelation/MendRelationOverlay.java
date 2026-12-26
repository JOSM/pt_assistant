// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.gui.layer.validation.PaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.gui.StripedSegment;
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
        List<ProposalLines.OnRoad> roads,
        Supplier<LatLon> askedStopAt
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                ProposalLines.drawOnRoad(g, roads, mv.getBounds(new java.awt.Rectangle()), mv::getPoint);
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

    /** The ways that can be removed, on the road, over the white way: nothing to go on along, so not beside the road. */
    static AbstractMapViewPaintable removeLayer(
        ProposalLines.OnRoad removal,
        Supplier<Way> currentWay,
        Color currentWayColor
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                new MendRelationPaintVisitor(g, mv).drawWay(currentWay.get(), currentWayColor);
                ProposalLines.drawOnRoad(g, List.of(removal), mv.getBounds(new java.awt.Rectangle()), mv::getPoint);
            }
        };
    }

    /** The ways to go on, which can share roads: beside the road and next to each other, over the white and the grey way. */
    static AbstractMapViewPaintable proposalsLayer(
        List<ProposalLines.Proposal> proposals,
        boolean leftHand,
        Supplier<List<Way>> currentEdge,
        Supplier<Way> wayToReachAfterGap,
        Color currentWayColor,
        Color nextWayColor
    ) {
        return new Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                MendRelationPaintVisitor visitor = new MendRelationPaintVisitor(g, mv);
                currentEdge.get().forEach(way -> visitor.drawWay(way, currentWayColor));
                visitor.drawWay(wayToReachAfterGap.get(), nextWayColor);
                ProposalLines.draw(g, proposals, leftHand, mv.getBounds(new java.awt.Rectangle()), mv::getPoint);
            }
        };
    }

    static final class MendRelationPaintVisitor extends PaintVisitor {
        private final Graphics2D g;
        private final MapView mv;

        MendRelationPaintVisitor(Graphics2D g, MapView mv) {
            super(g, mv);
            this.g = g;
            this.mv = mv;
        }

        /** Draws a way in one colour, if there is one. */
        void drawWay(Way way, Color color) {
            if (way != null) {
                drawSegmentsWithParallelLines(way.getNodePairs(false), color);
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

            StripedSegment.draw(g, mv.getPoint(n1), mv.getPoint(n2), colors);
        }
    }
}
