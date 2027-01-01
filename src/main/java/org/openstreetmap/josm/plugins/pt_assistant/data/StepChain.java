// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;

/**
 * Members of a route that follow on each other in the direction in which they are taken, wherever they are in the list.
 *
 * @param members the indices of the members, in the order in which they are taken
 * @param nodes the nodes between them, and those at the start and the end: the same one if it is a circle
 */
record StepChain(List<Integer> members, List<Node> nodes) {

    /**
     * Joins ways to chains. Where the directions touch on their way, those go on in each other that are next to each other in the list.
     *
     * @param steps the ways as they are taken, by the index of their member
     * @return the chains; none if it is not clear how they go on
     */
    static List<StepChain> of(Map<Integer, Step> steps) {
        Map<Node, List<Integer>> reaching = new HashMap<>();
        Map<Node, List<Integer>> leaving = new HashMap<>();
        for (Map.Entry<Integer, Step> entry : steps.entrySet()) {
            Step step = entry.getValue();
            // shortcut: a stretch with a ring in it is not understood, as it can be entered anywhere
            if (step.way().isClosed()) {
                return List.of();
            }
            reaching.computeIfAbsent(step.to(), n -> new ArrayList<>()).add(entry.getKey());
            leaving.computeIfAbsent(step.from(), n -> new ArrayList<>()).add(entry.getKey());
        }
        Map<Integer, Integer> next = new HashMap<>();
        for (Map.Entry<Node, List<Integer>> entry : reaching.entrySet()) {
            List<Integer> in = entry.getValue();
            List<Integer> out = leaving.getOrDefault(entry.getKey(), new ArrayList<>());
            if (in.size() > 1 && out.size() > 1) {
                for (int i : List.copyOf(in)) {
                    out.stream().filter(o -> Math.abs(o - i) == 1).findFirst().ifPresent(o -> {
                        next.put(i, o);
                        in.remove((Integer) i);
                        out.remove(o);
                    });
                }
            }
            if (in.size() > 1 || out.size() > 1) {
                return List.of();
            } else if (in.size() == 1 && out.size() == 1) {
                next.put(in.get(0), out.get(0));
            }
        }
        if (leaving.values().stream().anyMatch(out -> out.size() > 1)) {
            return List.of();
        }
        List<StepChain> chains = new ArrayList<>();
        Set<Integer> left = new LinkedHashSet<>(steps.keySet());
        // those that have a start first: what is left after them are circles
        steps.keySet().stream().filter(i -> !next.containsValue(i)).forEach(i -> chains.add(from(i, next, left, steps)));
        while (!left.isEmpty()) {
            chains.add(from(left.iterator().next(), next, left, steps));
        }
        return chains;
    }

    private static StepChain from(int first, Map<Integer, Integer> next, Set<Integer> left, Map<Integer, Step> steps) {
        List<Integer> members = new ArrayList<>();
        List<Node> nodes = new ArrayList<>(List.of(steps.get(first).from()));
        for (Integer i = first; i != null && left.remove(i); i = next.get(i)) {
            members.add(i);
            nodes.add(steps.get(i).to());
        }
        return new StepChain(members, nodes);
    }

    boolean isCircle() {
        return nodes.get(0).equals(nodes.get(nodes.size() - 1));
    }

    /** Returns the places in the chain of these nodes; the end of a circle is its start. */
    List<Integer> placesOf(Set<Node> wanted) {
        return IntStream.range(0, isCircle() ? members.size() : nodes.size()).filter(i -> wanted.contains(nodes.get(i))).boxed().toList();
    }

    /** Returns the members from one place to another; all of a circle if these are the same. */
    List<Integer> between(int from, int to) {
        if (!isCircle() || from < to) {
            return members.subList(from, to);
        }
        List<Integer> round = new ArrayList<>(members.subList(from, members.size()));
        round.addAll(members.subList(0, to));
        return round;
    }
}
