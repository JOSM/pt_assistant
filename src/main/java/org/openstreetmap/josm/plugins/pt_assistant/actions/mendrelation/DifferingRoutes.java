// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.validation.FixDisplay;

/** The other routes that do not go the way that the mapper chose between two stops: they probably need fixing. */
final class DifferingRoutes {

    /** More relation editors than this do not open for one choice. */
    static final int MOST = 5;

    private DifferingRoutes() {
    }

    /**
     * Finds the other routes that do not have the chosen solution.
     *
     * @param solutions the solutions there were to choose from
     * @param chosen the number of the chosen one
     * @param ends the ways at both ends, for a route that has no ways of its own between them
     * @return for each of these routes the ways that it has instead
     */
    static Map<Relation, Set<Way>> without(List<LegSolutions.Solution> solutions, int chosen, List<Way> ends) {
        LegSolutions.Solution right = solutions.get(chosen);
        Map<Relation, Set<Way>> out = new LinkedHashMap<>();
        for (LegSolutions.Solution solution : solutions) {
            Set<Way> different = new LinkedHashSet<>(solution.ways());
            different.removeAll(new HashSet<>(right.ways()));
            if (different.isEmpty()) {
                different.addAll(solution.ways().isEmpty() ? ends : solution.ways());
            }
            for (Relation route : solution.routes()) {
                if (!right.routes().contains(route)) {
                    out.computeIfAbsent(route, k -> new LinkedHashSet<>()).addAll(different);
                }
            }
        }
        return out;
    }

    /** Returns the rows of a route's members that are one of these ways. */
    static Set<Integer> rows(Relation route, Collection<Way> ways) {
        Set<Integer> rows = new TreeSet<>();
        for (int i = 0; i < route.getMembersCount(); i++) {
            if (route.getMember(i).isWay() && ways.contains(route.getMember(i).getWay())) {
                rows.add(i);
            }
        }
        return rows;
    }

    /**
     * Opens the relation editors of these routes with the ways selected. The keyboard stays where it is, as the
     * next question can be on the map already.
     */
    static void open(Map<Relation, Set<Way>> routes) {
        routes.entrySet().stream().limit(MOST).forEach(entry -> {
            OsmDataLayer layer = FixDisplay.layerOf(entry.getKey());
            if (layer != null) {
                FixDisplay.openEditor(layer, entry.getKey(), rows(entry.getKey(), entry.getValue()), false);
            }
        });
        List<Relation> more = routes.keySet().stream().skip(MOST).toList();
        if (!more.isEmpty()) {
            new Notification(trn("{0} more route does not go this way either, its relation editor was not opened: {1}",
                "{0} more routes do not go this way either, their relation editors were not opened: {1}",
                more.size(), more.size(), LegSolutions.lines(more))).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
        }
    }
}
