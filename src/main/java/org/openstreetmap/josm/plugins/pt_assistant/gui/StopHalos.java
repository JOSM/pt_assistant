// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;

/**
 * The shading drawn around the platform and the stop_position of a stop in the network levels view, to show that
 * the model treats them as one stop. It follows their shape: the outline of a platform way, a node as a disc, and a
 * band between the two.
 */
final class StopHalos {

    /** Why the model has these two as one stop. */
    enum Link {
        /** both are members of the same stop_area relation */
        STOP_AREA,
        /** the route lists them next to each other, or they are one node, or share a name */
        LISTED
    }

    private StopHalos() {
    }

    /** Returns how the platform and the stop_position of the stop are linked, or null if it lacks one of them. */
    static Link linkOf(PtStop stop) {
        if (stop.platform() == null || stop.stopPosition() == null) {
            return null;
        }
        Relation area = stop.stopArea();
        if (area != null && isMember(area, stop.platform()) && isMember(area, stop.stopPosition())) {
            return Link.STOP_AREA;
        }
        return Link.LISTED;
    }

    private static boolean isMember(Relation area, OsmPrimitive p) {
        for (RelationMember m : area.getMembers()) {
            if (m.getMember() == p) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds the shaded area around a platform and a stop_position.
     *
     * @param toScreen the screen position of a node
     * @param radius how far the shading reaches beyond the shapes, in pixels
     * @return the shaded area around the platform and the stop_position and the band between them, or null if
     * nothing of them can be placed
     */
    static Area shape(OsmPrimitive platform, Node position, Function<Node, Point2D> toScreen, double radius) {
        return shape(platform, position, java.util.Set.of(), toScreen, radius);
    }

    /** How far along the ways of the stop the shading reaches, in radii. */
    static final double WAY_REACH = 5;

    /**
     * As {@link #shape(OsmPrimitive, Node, Function, double)}, with the one or two ways the routes use at the stop:
     * the stretch of each within {@value #WAY_REACH} radii of the stop_position is shaded too.
     *
     * @param ways the ways at the stop ({@link PtStop#ways})
     */
    static Area shape(OsmPrimitive platform, Node position, java.util.Collection<Way> ways,
        Function<Node, Point2D> toScreen, double radius) {
        Area area = new Area();
        Point2D at = position.isDrawable() ? toScreen.apply(position) : null;
        if (at != null) {
            area.add(new Area(new Ellipse2D.Double(at.getX() - radius, at.getY() - radius, 2 * radius, 2 * radius)));
        }
        Point2D nearest = null;
        List<Point2D> outline = platformPoints(platform, toScreen);
        if (platform instanceof Way way && outline.size() >= 2) {
            Path2D path = new Path2D.Double();
            path.moveTo(outline.get(0).getX(), outline.get(0).getY());
            for (Point2D p : outline.subList(1, outline.size())) {
                path.lineTo(p.getX(), p.getY());
            }
            if (way.isClosed()) {
                path.closePath();
                area.add(new Area(path));
            }
            area.add(new Area(stroke(path, 2 * radius)));
        } else if (!outline.isEmpty()) {
            Point2D c = outline.get(0);
            area.add(new Area(new Ellipse2D.Double(c.getX() - radius, c.getY() - radius, 2 * radius, 2 * radius)));
        }
        if (at != null) {
            for (Point2D p : outline) {
                if (nearest == null || p.distance(at) < nearest.distance(at)) {
                    nearest = p;
                }
            }
            if (nearest != null) {
                area.add(new Area(stroke(new Line2D.Double(at, nearestOnOutline(outline, at)), radius)));
            }
            Area reach = new Area(new Ellipse2D.Double(at.getX() - WAY_REACH * radius, at.getY() - WAY_REACH * radius,
                2 * WAY_REACH * radius, 2 * WAY_REACH * radius));
            for (Way way : ways) {
                List<Point2D> points = platformPoints(way, toScreen);
                if (points.size() >= 2) {
                    Path2D path = new Path2D.Double();
                    path.moveTo(points.get(0).getX(), points.get(0).getY());
                    for (Point2D p : points.subList(1, points.size())) {
                        path.lineTo(p.getX(), p.getY());
                    }
                    Area band = new Area(stroke(path, radius));
                    band.intersect(reach);
                    area.add(band);
                }
            }
        }
        return area.isEmpty() ? null : area;
    }

    /** How far the base of a triangle reaches along the way on each side of the point nearest the platform, in radii. */
    static final double TRIANGLE_HALF_BASE = 1.0;
    /** How round the corners of a triangle are, in pixels. */
    static final double TRIANGLE_CORNER = 3.0;

    /**
     * Builds the triangles that tie a platform without a stop_position to the one or two ways of the stop: one per
     * way, with its point at the platform and its base along the way, around the point of the way nearest the
     * platform. Where two ways meet there, each base runs along its own way only, so that the two fan out. The
     * corners are rounded off.
     *
     * @param platform the platform of the stop
     * @param ways the ways at the stop ({@link PtStop#ways})
     * @param toScreen the screen position of a node
     * @param radius the size of the halos, in pixels: the base reaches {@value #TRIANGLE_HALF_BASE} of it to each side
     * @return the triangles, or null if none can be drawn (no platform, no way, or the platform lies on the way)
     */
    static Area wayTriangles(OsmPrimitive platform, java.util.Collection<Way> ways, Function<Node, Point2D> toScreen,
        double radius) {
        List<Point2D> outline = platformPoints(platform, toScreen);
        if (outline.isEmpty()) {
            return null;
        }
        Point2D centre = centre(outline);
        Area area = new Area();
        for (Way way : ways) {
            List<Point2D> line = platformPoints(way, toScreen);
            if (line.size() < 2) {
                continue;
            }
            double foot = arcPosition(line, nearestOnOutline(line, centre));
            Point2D footPoint = pointAt(line, foot);
            Point2D apex = outline.size() == 1 ? outline.get(0) : nearestOnOutline(outline, footPoint);
            if (apex.distance(footPoint) < 2 * TRIANGLE_CORNER) {
                continue;
            }
            Point2D from = pointAt(line, foot - TRIANGLE_HALF_BASE * radius);
            Point2D to = pointAt(line, foot + TRIANGLE_HALF_BASE * radius);
            Path2D triangle = new Path2D.Double();
            triangle.moveTo(apex.getX(), apex.getY());
            triangle.lineTo(from.getX(), from.getY());
            triangle.lineTo(to.getX(), to.getY());
            triangle.closePath();
            area.add(new Area(triangle));
            area.add(new Area(stroke(triangle, 2 * TRIANGLE_CORNER)));
        }
        return area.isEmpty() ? null : area;
    }

    private static Point2D centre(List<Point2D> points) {
        double x = 0;
        double y = 0;
        for (Point2D p : points) {
            x += p.getX();
            y += p.getY();
        }
        return new Point2D.Double(x / points.size(), y / points.size());
    }

    /** Returns how far along the polyline {@code p} lies (a point on it), in pixels from its start. */
    private static double arcPosition(List<Point2D> line, Point2D p) {
        double along = 0;
        double best = 0;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i + 1 < line.size(); i++) {
            Line2D segment = new Line2D.Double(line.get(i), line.get(i + 1));
            double d = segment.ptSegDist(p);
            if (d < bestDistance) {
                bestDistance = d;
                best = along + line.get(i).distance(p);
            }
            along += line.get(i).distance(line.get(i + 1));
        }
        return best;
    }

    /** Returns the point at {@code along} pixels from the start of the polyline, kept within its ends. */
    private static Point2D pointAt(List<Point2D> line, double along) {
        double left = Math.max(0, along);
        for (int i = 0; i + 1 < line.size(); i++) {
            double length = line.get(i).distance(line.get(i + 1));
            if (left <= length && length > 0) {
                double t = left / length;
                return new Point2D.Double(line.get(i).getX() + t * (line.get(i + 1).getX() - line.get(i).getX()),
                    line.get(i).getY() + t * (line.get(i + 1).getY() - line.get(i).getY()));
            }
            left -= length;
        }
        return line.get(line.size() - 1);
    }

    /** Returns the point of the outline of the platform nearest {@code at}: on a segment, not only at a node. */
    private static Point2D nearestOnOutline(List<Point2D> outline, Point2D at) {
        Point2D best = outline.get(0);
        for (int i = 0; i + 1 < outline.size(); i++) {
            Line2D segment = new Line2D.Double(outline.get(i), outline.get(i + 1));
            double dx = segment.getX2() - segment.getX1();
            double dy = segment.getY2() - segment.getY1();
            double len2 = dx * dx + dy * dy;
            double t = len2 == 0 ? 0 : Math.max(0, Math.min(1,
                ((at.getX() - segment.getX1()) * dx + (at.getY() - segment.getY1()) * dy) / len2));
            Point2D candidate = new Point2D.Double(segment.getX1() + t * dx, segment.getY1() + t * dy);
            if (candidate.distance(at) < best.distance(at)) {
                best = candidate;
            }
        }
        for (Point2D p : outline) {
            if (p.distance(at) < best.distance(at)) {
                best = p;
            }
        }
        return best;
    }

    private static Shape stroke(Shape s, double width) {
        return new BasicStroke((float) width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(s);
    }

    /** Returns the screen points of the platform: its nodes (a way), its position (a node), else the centre. */
    private static List<Point2D> platformPoints(OsmPrimitive platform, Function<Node, Point2D> toScreen) {
        List<Point2D> points = new ArrayList<>();
        if (platform instanceof Way way) {
            for (Node n : way.getNodes()) {
                if (n.isDrawable()) {
                    points.add(toScreen.apply(n));
                }
            }
        } else if (platform instanceof Node n) {
            if (n.isDrawable()) {
                points.add(toScreen.apply(n));
            }
        } else if (platform != null && platform.getBBox() != null && platform.getBBox().getCenter() != null) {
            points.add(toScreen.apply(new Node(platform.getBBox().getCenter())));
        }
        return points;
    }

}
