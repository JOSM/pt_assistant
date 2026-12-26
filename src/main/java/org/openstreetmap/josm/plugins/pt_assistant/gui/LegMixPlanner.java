// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.openstreetmap.josm.data.osm.Node;

/**
 * The legs of a route as they run between its stops, each in a colour of its own. Where legs run over the same
 * stretch of road, which happens when a way is used twice with a stop in between, the stretch gets the mix of their
 * colours and is drawn once.
 */
public final class LegMixPlanner {

    /** A leg's path, nodes in the direction of travel. */
    public record Leg(List<Node> nodes, boolean gap) {
    }

    /**
     * A stretch of road with the same legs on it.
     *
     * @param legs the numbers (0 based, in the order of the route) of the legs that run over it
     */
    public record Run(List<Node> nodes, List<Integer> legs, Color colour, boolean gap) {
    }

    private LegMixPlanner() {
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

    /** Returns the average of the colours: the legs together on one stretch. */
    public static Color mix(List<Color> colours) {
        int r = 0;
        int g = 0;
        int b = 0;
        for (Color c : colours) {
            r += c.getRed();
            g += c.getGreen();
            b += c.getBlue();
        }
        int n = Math.max(1, colours.size());
        return new Color(r / n, g / n, b / n);
    }

    /** Returns a key for the stretch between two neighbouring nodes, the same in both directions. */
    static String edge(Node a, Node b) {
        long x = a.getUniqueId();
        long y = b.getUniqueId();
        return x < y ? x + ":" + y : y + ":" + x;
    }

    public static List<Run> plan(List<Leg> legs) {
        Map<String, TreeSet<Integer>> on = new HashMap<>();
        for (int i = 0; i < legs.size(); i++) {
            List<Node> nodes = legs.get(i).nodes();
            for (int k = 0; k + 1 < nodes.size(); k++) {
                on.computeIfAbsent(edge(nodes.get(k), nodes.get(k + 1)), key -> new TreeSet<>()).add(i);
            }
        }
        List<Run> runs = new ArrayList<>();
        for (int i = 0; i < legs.size(); i++) {
            List<Node> nodes = legs.get(i).nodes();
            List<Node> current = new ArrayList<>();
            TreeSet<Integer> currentLegs = null;
            for (int k = 0; k + 1 < nodes.size(); k++) {
                TreeSet<Integer> here = on.get(edge(nodes.get(k), nodes.get(k + 1)));
                // a stretch shared with earlier legs was drawn with them
                boolean mine = here.first() == i;
                if (!mine || !here.equals(currentLegs)) {
                    flush(runs, current, currentLegs, legs.get(i).gap());
                    current = new ArrayList<>();
                    currentLegs = mine ? here : null;
                    if (mine) {
                        current.add(nodes.get(k));
                    }
                }
                if (mine) {
                    current.add(nodes.get(k + 1));
                }
            }
            flush(runs, current, currentLegs, legs.get(i).gap());
        }
        return runs;
    }

    private static void flush(List<Run> runs, List<Node> nodes, Set<Integer> legs, boolean gap) {
        if (legs == null || nodes.size() < 2) {
            return;
        }
        List<Integer> numbers = new ArrayList<>(legs);
        runs.add(new Run(nodes, numbers, mix(numbers.stream().map(LegMixPlanner::legColour).toList()), gap));
    }
}
