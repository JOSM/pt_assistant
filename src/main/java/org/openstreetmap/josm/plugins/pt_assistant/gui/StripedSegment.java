// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.awt.Graphics;
import java.awt.Point;
import java.util.List;

/** Draws a thick segment of a way in one colour, or striped in the colours of all variants that use it. */
public final class StripedSegment {
    private static final int HALF_WIDTH = 9;
    private static final int STRIPE_LENGTH = 9;

    private StripedSegment() {
        // Hide default constructor
    }

    /**
     * Draws the segment with a round end at both points.
     * @param g what to draw on
     * @param from the first point
     * @param to the last point
     * @param colors the colours of the stripes, at least one
     */
    public static void draw(Graphics g, Point from, Point to, List<Color> colors) {
        double angle = Math.atan2((double) to.x - from.x, (double) to.y - from.y);
        double alongX = Math.sin(angle);
        double alongY = Math.cos(angle);
        double length = from.distance(to);
        int stripes = stripes(length, colors.size());

        g.setColor(colors.get(0));
        fillEnd(g, from);
        for (int i = 0; i < stripes; i++) {
            double start = (double) i * STRIPE_LENGTH;
            double end = i == stripes - 1 ? length : start + STRIPE_LENGTH;
            g.setColor(colors.get(i % colors.size()));
            fillStripe(g, from.x + start * alongX, from.y + start * alongY,
                from.x + end * alongX, from.y + end * alongY, HALF_WIDTH * alongY, HALF_WIDTH * alongX);
        }
        fillEnd(g, to);
    }

    /**
     * The number of stripes is known before drawing starts. Stepping until a coordinate has passed the last point
     * never ends for some vertical segments, because of rounding.
     */
    private static int stripes(double length, int colors) {
        return colors == 1 ? 1 : Math.max(1, (int) Math.ceil(length / STRIPE_LENGTH));
    }

    private static void fillStripe(Graphics g, double x1, double y1, double x2, double y2, double acrossX, double acrossY) {
        int[] xPoints = {(int) (x1 + acrossX), (int) (x2 + acrossX), (int) (x2 - acrossX), (int) (x1 - acrossX)};
        int[] yPoints = {(int) (y1 - acrossY), (int) (y2 - acrossY), (int) (y2 + acrossY), (int) (y1 + acrossY)};
        g.fillPolygon(xPoints, yPoints, 4);
    }

    private static void fillEnd(Graphics g, Point at) {
        g.fillOval(at.x - HALF_WIDTH, at.y - HALF_WIDTH, 2 * HALF_WIDTH, 2 * HALF_WIDTH);
    }
}
