// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
     * Joins ways to chains.
     *
     * @param steps the ways as they are taken, by the index of their member
     * @return the chains; none if that can be done in more than one way
     */
    static List<StepChain> of(Map<Integer, Step> steps) {
        Map<Node, Integer> leaving = new HashMap<>();
        Set<Node> reached = new HashSet<>();
        for (Map.Entry<Integer, Step> entry : steps.entrySet()) {
            Step step = entry.getValue();
            // shortcut: a stretch with a ring in it is not understood, as it can be entered anywhere
            if (step.way().isClosed() || leaving.put(step.from(), entry.getKey()) != null || !reached.add(step.to())) {
                return List.of();
            }
        }
        List<StepChain> chains = new ArrayList<>();
        // those that have a start first: what is left after them are circles
        steps.values().stream().map(Step::from).filter(n -> !reached.contains(n)).forEach(n -> chains.add(from(n, leaving, steps)));
        for (Step step : steps.values()) {
            if (leaving.containsKey(step.from())) {
                chains.add(from(step.from(), leaving, steps));
            }
        }
        return chains;
    }

    private static StepChain from(Node start, Map<Node, Integer> leaving, Map<Integer, Step> steps) {
        List<Integer> members = new ArrayList<>();
        List<Node> nodes = new ArrayList<>(List.of(start));
        for (Integer next = leaving.remove(start); next != null; next = leaving.remove(nodes.get(nodes.size() - 1))) {
            members.add(next);
            nodes.add(steps.get(next).to());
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
