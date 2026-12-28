// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.openstreetmap.josm.data.SystemOfMeasurement;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

/**
 * What sets the choices of the routing helper apart from each other.
 */
final class ChoiceDifferences {

    private ChoiceDifferences() {
    }

    /**
     * Returns what to add to the text of each choice, so that the mapper can tell it from the others: that it is only
     * the start of another one, or, where several have the same text, a road that only this one takes and its length.
     *
     * @param texts the texts of the choices
     * @param choices the ways of each choice
     * @param paths the nodes that each choice runs through
     * @param firstKey the key of the first choice; the others have the keys after it
     * @return a text for each choice, empty where nothing has to be added
     */
    static List<String> notes(List<String> texts, List<List<Way>> choices, List<List<Node>> paths, char firstKey) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            int whole = startOf(paths, i);
            if (whole >= 0) {
                out.add(" \u00b7 " + tr("only the start of {0}", String.valueOf((char) (firstKey + whole))));
            } else if (Collections.frequency(texts, texts.get(i)) > 1) {
                String via = ownRoad(texts, choices, i);
                String length = SystemOfMeasurement.getSystemOfMeasurement().getDistText(ProposalLines.length(paths.get(i)));
                out.add(" \u00b7 " + (via == null ? length : tr("via {0}, {1}", via, length)));
            } else {
                out.add("");
            }
        }
        return out;
    }

    /** Returns the first choice that starts with the whole of choice {@code i} and goes on after it; -1 if none does. */
    private static int startOf(List<List<Node>> paths, int i) {
        List<Node> path = paths.get(i);
        for (int k = 0; k < paths.size(); k++) {
            List<Node> other = paths.get(k);
            if (path.size() >= 2 && other.size() > path.size() && other.subList(0, path.size()).equals(path)) {
                return k;
            }
        }
        return -1;
    }

    /** Returns the name of the first road that no other choice with the same text takes; null if there is none. */
    private static String ownRoad(List<String> texts, List<List<Way>> choices, int i) {
        return choices.get(i).stream().map(way -> way.get("name")).filter(Objects::nonNull)
            .filter(name -> {
                for (int k = 0; k < choices.size(); k++) {
                    if (k != i && texts.get(k).equals(texts.get(i))
                            && choices.get(k).stream().anyMatch(way -> name.equals(way.get("name")))) {
                        return false;
                    }
                }
                return true;
            }).findFirst().orElse(null);
    }

    /**
     * Returns the first choice and the one that has most in common with it, as those are the hardest to tell apart.
     *
     * @param paths the nodes that each choice runs through
     * @return the two of them; an empty list if no other choice starts or ends along the same road as the first one
     */
    static List<List<Node>> hardestToTellApart(List<List<Node>> paths) {
        List<List<Node>> best = List.of();
        int most = 0;
        for (int k = 1; k < paths.size(); k++) {
            List<List<Node>> pair = List.of(paths.get(0), paths.get(k));
            int prefix = PublicTransportMendRelationAction.sharedPrefix(pair);
            int common = prefix + PublicTransportMendRelationAction.sharedSuffix(pair, prefix);
            if (common > most) {
                most = common;
                best = pair;
            }
        }
        return best;
    }
}
