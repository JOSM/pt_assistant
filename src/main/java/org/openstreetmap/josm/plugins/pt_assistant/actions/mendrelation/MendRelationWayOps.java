// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.data.TravelMode;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.Geometry;

/**
 * Way-splitting, join-node geometry, roundabout splitting, and oneway-exception command helpers
 * for the routing helper.
 */
final class MendRelationWayOps {

    private MendRelationWayOps() {
    }

    /**
     * Asks to split the parts of a roundabout where the route would leave or join them in the middle, and splits them.
     * Every route that has such a part gets the new parts next to it (what splitting a way does for its relations).
     *
     * @return the parts that each split way resulted in, the original way among them (empty if none could be split);
     *         null if the mapper declined
     */
    static Map<Way, List<Way>> splitRoundabouts(
        Relation relation,
        List<StopLegConnector.Cut> cuts,
        Function<List<Way>, String> describeWays
    ) {
        Map<Way, List<Node>> byWay = new LinkedHashMap<>();
        for (StopLegConnector.Cut cut : cuts) {
            byWay.computeIfAbsent(cut.way(), w -> new ArrayList<>()).add(cut.node());
        }
        List<Way> shown = new ArrayList<>(byWay.keySet());
        if (relation.getDataSet() != null) {
            relation.getDataSet().setSelected(shown);
        }
        AutoScaleAction.zoomTo(new ArrayList<>(shown));
        int routes = (int) shown.stream().flatMap(w -> w.getReferrers().stream()).filter(Relation.class::isInstance)
            .distinct().count();
        String message = trn("The route leaves or joins the roundabout in the middle of one of its ways.",
            "The route leaves or joins the roundabout in the middle of {0} of its ways.", shown.size(), shown.size())
            + "\n" + trn("Split {0} at {1} place, so the route can follow the roundabout up to there?",
                "Split {0} at {1} places, so the route can follow the roundabout up to there?",
                cuts.size(),
                describeWays.apply(shown), cuts.size())
            + (routes == 0 ? "" : "\n" + trn("{0} relation has this part of the roundabout: it gets the new parts next to it.",
                "{0} relations have this part of the roundabout: they get the new parts next to it.", routes, routes));
        int choice = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), message, tr("Split the roundabout"),
            JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
            return null;
        }
        Map<Way, List<Way>> parts = new LinkedHashMap<>();
        // each way is split at all of its nodes at once; the ways that result are not split again
        for (Map.Entry<Way, List<Node>> e : byWay.entrySet()) {
            SplitWayCommand split = SplitWayCommand.split(e.getKey(), e.getValue(), Collections.emptyList());
            if (split == null) {
                continue;
            }
            UndoRedoHandler.getInstance().add(split);
            parts.put(e.getKey(), Stream.concat(Stream.of(split.getOriginalWay()), split.getNewWays().stream())
                .collect(Collectors.toList()));
        }
        return parts;
    }

    /**
     * The node where {@code white} and {@code grey} meet without being joined end to end: a node both contain,
     * where at least one of them does not end. Walking from {@code entry} along {@code white}, the first such node.
     *
     * @return null if they share no node, or are already joined at an end node of both, or one of them is closed
     */
    static Node sharedJoinNode(Way white, Way grey, Node entry) {
        if (white == null || grey == null || white == grey || white.isClosed() || grey.isClosed()
                || WayUtils.findNumberOfCommonFirstLastNodes(white, grey) > 0) {
            return null;
        }
        List<Node> nodes = new ArrayList<>(white.getNodes());
        if (entry != null && entry.equals(white.lastNode())) {
            Collections.reverse(nodes);
        }
        return nodes.stream().filter(grey::containsNode).findFirst().orElse(null);
    }

    /**
     * Of the parts a way was split into at {@code split}, the one that leads to {@code target}: the one that a target
     * way joins, even if that part runs on further, or else the one whose other end is nearest to it.
     *
     * @return null if there is no target or no part
     */
    static Way partReaching(List<Way> parts, Node split, OsmPrimitive target) {
        if (target == null) {
            return null;
        }
        if (target instanceof Way way) {
            List<Way> joined = parts.stream()
                .filter(part -> part.getNodes().stream().anyMatch(n -> !n.equals(split) && way.containsNode(n)))
                .toList();
            if (joined.size() == 1) {
                return joined.get(0);
            }
        }
        Way best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Way part : parts) {
            Node far = split.equals(part.firstNode()) ? part.lastNode() : part.firstNode();
            double d = Geometry.getDistance(far, target);
            if (!Double.isNaN(d) && d < bestDistance) {
                bestDistance = d;
                best = part;
            }
        }
        return best;
    }

    static String onewayExceptionKey(Relation relation) {
        TravelMode travel = TravelMode.of(relation);
        if (travel != null) {
            return travel.onewayKey();
        } else if (relation != null) {
            String mode = relation.get("route");
            if (mode != null && !mode.isBlank()) {
                return "oneway:" + mode;
            }
        }
        return "oneway:bus";
    }

    static Command createOnewayExceptionCommand(Relation relation, Collection<Way> ways) {
        return new ChangePropertyCommand(ways, onewayExceptionKey(relation), "no");
    }

    static Command createBusOnewayExceptionCommand(Collection<Way> ways) {
        return new ChangePropertyCommand(ways, "oneway:bus", "no");
    }
}
