// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gui.LegLanePlanner;
import org.openstreetmap.josm.plugins.pt_assistant.gui.SpiderOffsetCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.gui.SpiderOffsetCalculator.OffsetPoint;

/**
 * The proposals of the routing helper as lines beside the road, on the side that vehicles drive on. Proposals that use
 * the same road are next to each other, and each one ends in a disc with the key that chooses it.
 */
final class ProposalLines {

    /**
     * One of the ways to go on.
     *
     * @param key what to press to choose it
     * @param path its nodes in the direction of travel
     */
    record Proposal(char key, Color colour, List<Node> path) {
    }

    /**
     * What a choice is about, where no direction of travel is known or meant.
     *
     * @param key what to press to choose it
     * @param paths the nodes of each of its ways
     */
    record OnRoad(char key, Color colour, List<List<Node>> paths) {
    }

    private static final float WIDTH = 7f;
    private static final float BORDER = 1.5f;
    /** How far the lines stay from the middle of the road, so that the way remains visible. */
    private static final float ROAD = 4f;
    private static final int DISC_RADIUS = 10;
    private static final Color BORDER_COLOUR = new Color(40, 40, 40);

    private ProposalLines() {
    }

    /**
     * Finds the lane of each proposal: 0 is the one next to the road. A proposal has the same lane from its start to
     * its end. The longest ones are next to the road, so that a shorter one ends on the outside, where it can be seen.
     *
     * @param paths the nodes of each proposal, in the direction of travel
     * @return the lane of each proposal, in the same order
     */
    static List<Integer> lanes(List<List<Node>> paths) {
        List<Set<List<Node>>> stretches = paths.stream().map(ProposalLines::stretches).toList();
        List<Integer> longestFirst = IntStream.range(0, paths.size()).boxed()
            .sorted(Comparator.comparingDouble((Integer i) -> -length(paths.get(i)))).toList();
        List<Integer> lanes = new ArrayList<>(Collections.nCopies(paths.size(), -1));
        for (int i : longestFirst) {
            Set<Integer> taken = new HashSet<>();
            for (int other = 0; other < paths.size(); other++) {
                if (lanes.get(other) >= 0 && !Collections.disjoint(stretches.get(i), stretches.get(other))) {
                    taken.add(lanes.get(other));
                }
            }
            int lane = 0;
            while (taken.contains(lane)) {
                lane++;
            }
            lanes.set(i, lane);
        }
        return lanes;
    }

    private static Set<List<Node>> stretches(List<Node> path) {
        Set<List<Node>> out = new HashSet<>();
        for (int k = 0; k + 1 < path.size(); k++) {
            out.add(List.of(path.get(k), path.get(k + 1)));
        }
        return out;
    }

    private static double length(List<Node> path) {
        double sum = 0;
        for (int k = 0; k + 1 < path.size(); k++) {
            if (path.get(k).isLatLonKnown() && path.get(k + 1).isLatLonKnown()) {
                sum += path.get(k).greatCircleDistance((ILatLon) path.get(k + 1));
            }
        }
        return sum;
    }

    /**
     * Draws the proposals.
     *
     * @param leftHand whether vehicles drive on the left
     * @param view what can be seen of the map
     * @param onScreen gives the place of a node on the map view
     */
    static void draw(Graphics2D g, List<Proposal> proposals, boolean leftHand, Rectangle view,
            Function<Node, Point> onScreen) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
        List<Integer> lanes = lanes(proposals.stream().map(Proposal::path).toList());
        List<Integer> insideFirst = IntStream.range(0, lanes.size()).boxed().sorted(Comparator.comparing(lanes::get)).toList();
        List<List<OffsetPoint>> ends = new ArrayList<>();
        for (int i : insideFirst) {
            double offset = (leftHand ? -1 : 1) * (ROAD + WIDTH / 2 + lanes.get(i) * (WIDTH + BORDER));
            List<OffsetPoint> road = onScreen(proposals.get(i).path(), onScreen);
            List<OffsetPoint> line = line(road, onScreen(nodesAfter(proposals.get(i).path(), proposals), onScreen), offset);
            if (line.size() >= 2) {
                drawLine(g2, line, solid(proposals.get(i).colour()));
                ends.add(discAt(road, line, view));
            } else {
                ends.add(List.of());
            }
        }
        // after all the lines, so that no line runs over a disc
        List<OffsetPoint> discs = new ArrayList<>();
        for (int k = 0; k < ends.size(); k++) {
            if (!ends.get(k).isEmpty()) {
                Proposal proposal = proposals.get(insideFirst.get(k));
                drawDisc(g2, proposal.key(), proposal.colour(), ends.get(k).get(0), ends.get(k).get(1), discs);
            }
        }
        g2.dispose();
    }

    /**
     * Draws choices as lines on the road itself, each with one disc, on the longest of its ways, in the middle of what
     * can be seen of it.
     *
     * @param view what can be seen of the map
     * @param onScreen gives the place of a node on the map view
     */
    static void drawOnRoad(Graphics2D g, List<OnRoad> choices, Rectangle view, Function<Node, Point> onScreen) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
        List<List<List<OffsetPoint>>> lines = new ArrayList<>();
        for (OnRoad choice : choices) {
            List<List<OffsetPoint>> own = choice.paths().stream().map(path -> onScreen(path, onScreen))
                .filter(line -> line.size() >= 2).toList();
            own.forEach(line -> drawLine(g2, line, solid(choice.colour())));
            lines.add(own);
        }
        List<OffsetPoint> discs = new ArrayList<>();
        for (int k = 0; k < choices.size(); k++) {
            OnRoad choice = choices.get(k);
            lines.get(k).stream().max(Comparator.comparingDouble(ProposalLines::pixels)).ifPresent(line -> {
                Line2D at = middle(line, view);
                drawDisc(g2, choice.key(), choice.colour(), new OffsetPoint(at.getX1(), at.getY1()),
                    new OffsetPoint(at.getX2(), at.getY2()), discs);
            });
        }
        g2.dispose();
    }

    /**
     * Returns where the disc of a line goes: at its end, or in the middle of what can be seen of it if its end cannot
     * be seen.
     *
     * @return the place, after a point that says in which direction it can make place for others
     */
    private static List<OffsetPoint> discAt(List<OffsetPoint> road, List<OffsetPoint> line, Rectangle view) {
        OffsetPoint end = line.get(line.size() - 1);
        if (view.contains(end.x(), end.y())) {
            return List.of(road.get(road.size() - 1), end);
        }
        Line2D at = middle(line, view);
        return List.of(new OffsetPoint(at.getX1(), at.getY1()), new OffsetPoint(at.getX2(), at.getY2()));
    }

    private static double pixels(List<OffsetPoint> line) {
        double sum = 0;
        for (int k = 0; k + 1 < line.size(); k++) {
            sum += Math.hypot(line.get(k + 1).x() - line.get(k).x(), line.get(k + 1).y() - line.get(k).y());
        }
        return sum;
    }

    /**
     * Returns the middle of the part of a line that can be seen, or of the whole line if nothing of it can.
     *
     * @return a line of one pixel that ends there, across the line: the direction in which a disc can make place
     */
    static Line2D middle(List<OffsetPoint> line, Rectangle view) {
        double step = Math.max(1e-6, pixels(line) / 400);
        List<Line2D> all = new ArrayList<>();
        double next = 0;
        double done = 0;
        for (int k = 0; k + 1 < line.size(); k++) {
            OffsetPoint a = line.get(k);
            OffsetPoint b = line.get(k + 1);
            double length = Math.hypot(b.x() - a.x(), b.y() - a.y());
            for (; length > 0 && next <= done + length; next += step) {
                double part = (next - done) / length;
                double x = a.x() + part * (b.x() - a.x());
                double y = a.y() + part * (b.y() - a.y());
                all.add(new Line2D.Double(x + (b.y() - a.y()) / length, y - (b.x() - a.x()) / length, x, y));
            }
            done += length;
        }
        if (all.isEmpty()) {
            OffsetPoint only = line.get(0);
            return new Line2D.Double(only.x(), only.y() - 1, only.x(), only.y());
        }
        List<Line2D> seen = all.stream().filter(at -> view.contains(at.getP2())).toList();
        List<Line2D> from = seen.isEmpty() ? all : seen;
        return from.get(from.size() / 2);
    }

    private static List<OffsetPoint> onScreen(List<Node> nodes, Function<Node, Point> onScreen) {
        return nodes.stream().filter(Node::isDrawable).map(onScreen).map(p -> new OffsetPoint(p.x, p.y)).toList();
    }

    /** Returns the nodes that the other proposals go to from the end of this path, where they share the end of it. */
    private static List<Node> nodesAfter(List<Node> path, List<Proposal> proposals) {
        int size = path.size();
        if (size < 2) {
            return List.of();
        }
        List<Node> end = path.subList(size - 2, size);
        List<Node> out = new ArrayList<>();
        for (Proposal other : proposals) {
            int at = Collections.indexOfSubList(other.path(), end);
            if (at >= 0 && at + 2 < other.path().size()) {
                out.add(other.path().get(at + 2));
            }
        }
        return out;
    }

    /**
     * Returns the line beside a road. Where other proposals turn off to the side of the line at the end of the road, it
     * ends before their lines, instead of across them.
     *
     * @param road the points of the road
     * @param after where the other proposals go from its end
     * @param offset how far to the right of the road the line is, or to the left if negative
     */
    static List<OffsetPoint> line(List<OffsetPoint> road, List<OffsetPoint> after, double offset) {
        List<OffsetPoint> plain = SpiderOffsetCalculator.offsetStretches(road, Collections.nCopies(road.size(), offset));
        if (plain.size() < 2) {
            return plain;
        }
        OffsetPoint end = plain.get(plain.size() - 1);
        OffsetPoint before = plain.get(plain.size() - 2);
        double shortest = 0;
        List<OffsetPoint> best = plain;
        for (OffsetPoint next : after) {
            List<OffsetPoint> further = new ArrayList<>(road);
            further.add(next);
            List<OffsetPoint> line = SpiderOffsetCalculator.offsetStretches(further,
                Collections.nCopies(further.size(), offset));
            if (line.size() != plain.size() + 1) {
                continue; // too sharp a turn for the lines to meet
            }
            OffsetPoint corner = line.get(line.size() - 2);
            double along = (corner.x() - end.x()) * (end.x() - before.x()) + (corner.y() - end.y()) * (end.y() - before.y());
            if (along < shortest) {
                shortest = along;
                best = line.subList(0, line.size() - 1);
            }
        }
        return best;
    }

    private static void drawLine(Graphics2D g, List<OffsetPoint> line, Color colour) {
        Path2D shape = new Path2D.Double();
        shape.moveTo(line.get(0).x(), line.get(0).y());
        line.stream().skip(1).forEach(p -> shape.lineTo(p.x(), p.y()));
        g.setColor(BORDER_COLOUR);
        g.setStroke(new BasicStroke(WIDTH + 2 * BORDER, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        g.draw(shape);
        g.setColor(colour);
        g.setStroke(new BasicStroke(WIDTH, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        g.draw(shape);
    }

    /**
     * Draws the disc at the end of a line. Where several lines end at the same place it goes further from the road,
     * with a line towards it.
     */
    private static void drawDisc(Graphics2D g, char key, Color lineColour, OffsetPoint road, OffsetPoint end,
            List<OffsetPoint> discs) {
        OffsetPoint at = discPlace(road, end, discs);
        discs.add(at);
        Color colour = solid(lineColour);
        if (!at.equals(end)) {
            g.setColor(colour);
            g.setStroke(new BasicStroke(3f));
            g.draw(new Line2D.Double(end.x(), end.y(), at.x(), at.y()));
        }
        Ellipse2D disc = new Ellipse2D.Double(at.x() - DISC_RADIUS, at.y() - DISC_RADIUS, 2 * DISC_RADIUS, 2 * DISC_RADIUS);
        g.setColor(colour);
        g.fill(disc);
        g.setColor(BORDER_COLOUR);
        g.setStroke(new BasicStroke(BORDER));
        g.draw(disc);
        g.setColor(LegLanePlanner.readableOn(colour));
        String text = String.valueOf(key);
        FontMetrics metrics = g.getFontMetrics();
        g.drawString(text, (float) (at.x() - metrics.stringWidth(text) / 2.0),
            (float) (at.y() + (metrics.getAscent() - metrics.getDescent()) / 2.0));
    }

    /** Returns the first place from the end of a line away from the road where a disc does not cover another one. */
    static OffsetPoint discPlace(OffsetPoint road, OffsetPoint end, List<OffsetPoint> discs) {
        double dx = end.x() - road.x();
        double dy = end.y() - road.y();
        double length = Math.max(1e-6, Math.hypot(dx, dy));
        OffsetPoint at = end;
        for (int step = 1; step <= 100 && touches(at, discs); step++) {
            at = new OffsetPoint(end.x() + dx / length * step, end.y() + dy / length * step);
        }
        return at;
    }

    private static boolean touches(OffsetPoint at, List<OffsetPoint> discs) {
        return discs.stream().anyMatch(d -> Math.hypot(d.x() - at.x(), d.y() - at.y()) < 2 * DISC_RADIUS + 1);
    }

    private static Color solid(Color colour) {
        return new Color(colour.getRed(), colour.getGreen(), colour.getBlue());
    }
}
