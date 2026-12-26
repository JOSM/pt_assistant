// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.data.osm.Node;

/**
 * The legs of a route as they run between its stops, each in a colour of its own and beside the road, on the side that
 * vehicles drive on. The two directions of a road are on either side of it. A road that is used again in the same
 * direction gets its next line further from the road.
 */
public final class LegLanePlanner {

    /** A leg's path, nodes in the direction of travel. */
    public record Leg(List<Node> nodes, boolean gap) {
    }

    /**
     * The lanes that a leg runs in.
     *
     * @param nodes the path of the leg in the direction of travel
     * @param lanes for each stretch between two neighbouring nodes, how many times the route used it before in the
     *        same direction: 0 is the lane next to the road
     */
    public record Lanes(List<Node> nodes, List<Integer> lanes, boolean gap) {
    }

    private LegLanePlanner() {
    }

    /** Returns the colour of the leg with this number; neighbours differ strongly, and the colours repeat late. */
    public static Color legColour(int number) {
        float hue = (float) ((number * 0.381966011) % 1.0);
        float brightness = number % 2 == 0 ? 0.85f : 0.95f;
        return Color.getHSBColor(hue, 0.8f, brightness);
    }

    /** Returns black or white, whichever can be read better on this colour. */
    public static Color readableOn(Color background) {
        double luminance = 0.2126 * background.getRed() + 0.7152 * background.getGreen() + 0.0722 * background.getBlue();
        return luminance > 150 ? Color.BLACK : Color.WHITE;
    }

    /** Returns the same hue, a little lighter: for the cache's version of a leg. */
    public static Color lighter(Color colour) {
        return new Color(colour.getRed() + (255 - colour.getRed()) * 55 / 100,
            colour.getGreen() + (255 - colour.getGreen()) * 55 / 100,
            colour.getBlue() + (255 - colour.getBlue()) * 55 / 100);
    }

    /** Returns a key for the stretch between two neighbouring nodes, the same in both directions. */
    static String edge(Node a, Node b) {
        long x = a.getUniqueId();
        long y = b.getUniqueId();
        return x < y ? x + ":" + y : y + ":" + x;
    }

    /**
     * Finds the lanes of all legs of a route.
     *
     * @param legs the legs in the order of the route
     * @return the lanes of each leg, in the same order
     */
    public static List<Lanes> plan(List<Leg> legs) {
        Map<List<Node>, Integer> used = new HashMap<>();
        List<Lanes> out = new ArrayList<>();
        for (Leg leg : legs) {
            List<Integer> lanes = new ArrayList<>();
            for (int k = 0; k + 1 < leg.nodes().size(); k++) {
                lanes.add(used.merge(List.of(leg.nodes().get(k), leg.nodes().get(k + 1)), 1, Integer::sum) - 1);
            }
            out.add(new Lanes(leg.nodes(), lanes, leg.gap()));
        }
        return out;
    }

    /**
     * Finds the lanes of legs that consist of whole ways. A leg can end and the next one start halfway along a way:
     * then both have that way, but it is only used once.
     *
     * @param <T> what a way is given as, different for its two directions
     * @param legs the ways of each leg, in the order of the route
     * @return the lane of each way of each leg
     */
    static <T> List<List<Integer>> planWays(List<List<T>> legs) {
        Map<T, Integer> used = new HashMap<>();
        List<List<Integer>> out = new ArrayList<>();
        T previous = null;
        for (List<T> leg : legs) {
            List<Integer> lanes = new ArrayList<>();
            for (int i = 0; i < leg.size(); i++) {
                T way = leg.get(i);
                boolean goesOn = i == 0 && way.equals(previous);
                lanes.add(goesOn ? used.get(way) - 1 : used.merge(way, 1, Integer::sum) - 1);
                previous = way;
            }
            out.add(lanes);
        }
        return out;
    }
}
