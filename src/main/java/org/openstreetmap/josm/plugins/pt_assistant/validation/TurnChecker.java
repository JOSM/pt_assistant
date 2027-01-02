// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Finds the turns of a route that a turn restriction forbids to its vehicles. There is no fix: the route, the
 * restriction or its {@code except=*} can be wrong. Restrictions that only count at certain times are left out, and
 * so are turns at a place that is not clear, for example at a gap.
 */
public final class TurnChecker {

    /**
     * A turn that a route makes and that is forbidden.
     *
     * @param restriction the turn restriction
     * @param value the kind of restriction, such as no_left_turn
     * @param ways the ways from the one before the turn to the one after it
     */
    public record ForbiddenTurn(Relation restriction, String value, List<Way> ways) {
    }

    private TurnChecker() {
    }

    /**
     * Checks the turns of a route.
     *
     * @param test the test that reports the errors
     * @param route a route whose ways are in driving order
     * @return an error for each forbidden turn
     */
    static List<TestError> check(Test test, Relation route) {
        return forbiddenTurns(route).stream().map(turn ->
            TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_FORBIDDEN_TURN)
                .message(tr("PT: The route makes a turn that a turn restriction forbids"),
                    marktr("{0} (relation {1}): from {2} to {3}"), turn.value(), Long.toString(turn.restriction().getUniqueId()),
                    name(turn.ways().get(0)), name(turn.ways().get(turn.ways().size() - 1)))
                .primitives(route).highlight(new LinkedHashSet<>(turn.ways())).build()).toList();
    }

    /**
     * Returns the turns of a route that are forbidden.
     *
     * @param route a route whose ways are in driving order
     * @return each forbidden turn once
     */
    public static List<ForbiddenTurn> forbiddenTurns(Relation route) {
        List<Way> ways = route.getMembers().stream().filter(RouteUtils::isPTWay)
            .flatMap(m -> m.isWay() ? Stream.of(m) : m.getRelation().getMembers().stream())
            .filter(RelationMember::isWay).map(RelationMember::getWay).toList();
        if (ways.stream().anyMatch(w -> w.isIncomplete() || w.getNodesCount() < 2)) {
            return List.of();
        }
        List<Node> turns = turns(ways);
        List<ForbiddenTurn> forbidden = new ArrayList<>();
        Set<List<OsmPrimitive>> found = new HashSet<>();
        for (int i = 0; i < turns.size(); i++) {
            Way from = ways.get(i);
            for (Relation restriction : from.getReferrers().stream().filter(Relation.class::isInstance)
                    .map(Relation.class::cast).toList()) {
                String value = value(restriction, from, route.get("route"));
                int to = value == null || !ways(restriction, "from").contains(from) ? -1 : afterVia(restriction, ways, turns, i);
                if (to >= 0 && isForbidden(value, ways(restriction, "to"), ways.get(to))
                        && found.add(List.of(restriction, from, ways.get(to)))) {
                    forbidden.add(new ForbiddenTurn(restriction, value, ways.subList(i, to + 1)));
                }
            }
        }
        return forbidden;
    }

    private static String name(Way way) {
        return way.getDisplayName(DefaultNameFormatter.getInstance());
    }

    private static boolean isForbidden(String value, List<Way> to, Way next) {
        return !to.isEmpty() && value.startsWith("no_") == to.contains(next);
    }

    /** Returns the index of the way the route takes after the via of the restriction, or -1 if it does not pass it all. */
    private static int afterVia(Relation restriction, List<Way> ways, List<Node> turns, int from) {
        List<OsmPrimitive> via = restriction.getMembers().stream().filter(m -> m.hasRole("via")).map(RelationMember::getMember)
            .toList();
        if (via.size() == 1 && via.get(0) instanceof Node) {
            return via.get(0).equals(turns.get(from)) ? from + 1 : -1;
        }
        int to = from + via.size() + 1;
        return !via.isEmpty() && to < ways.size() && new HashSet<>(ways.subList(from + 1, to)).equals(new HashSet<>(via))
            && !turns.subList(from, to).contains(null) ? to : -1;
    }

    private static List<Way> ways(Relation restriction, String role) {
        return restriction.getMembers().stream().filter(m -> m.hasRole(role) && m.isWay()).map(RelationMember::getWay).toList();
    }

    /** Returns the kind of the restriction, such as no_left_turn, or null if it does not count for the vehicle. */
    private static String value(Relation restriction, Way from, String mode) {
        String type = restriction.get("type");
        if (type == null || !type.startsWith("restriction")) {
            return null;
        }
        List<String> vehicles = RouteUtils.vehicles(mode);
        String value = vehicles.stream().map(v -> restriction.get("restriction:" + v)).filter(v -> v != null).findFirst()
            .orElse(null);
        if (value == null && (type.equals("restriction") || vehicles.contains(type.substring(type.indexOf(':') + 1)))
                && Arrays.stream(restriction.hasKey("except") ? restriction.get("except").split(";") : new String[0])
                    .map(String::trim).noneMatch(vehicles::contains)
                && !restriction.hasKey("hour_on") && !restriction.hasKey("day_on")
                // the signs along a road are not for the trams in it
                && (from.hasKey("highway") ? vehicles.contains("psv") && !"tram".equals(mode) : from.hasKey("railway"))) {
            value = restriction.get("restriction");
        }
        return value != null && (value.startsWith("no_") || value.startsWith("only_")) ? value : null;
    }

    /** Returns the node where the route goes from each way to the next one, null where that is not clear. */
    private static List<Node> turns(List<Way> ways) {
        List<Node> turns = new ArrayList<>();
        for (int i = 0; i + 1 < ways.size(); i++) {
            Set<Node> shared = shared(ways.get(i), ways.get(i + 1));
            if (i > 0 && (shared.size() > 1 || !ways.get(i).isClosed())) {
                // a way is not left where it was entered; where it seems so, a piece of road was left in the route
                shared.remove(turns.get(i - 1));
            }
            if (shared.size() > 1 && i + 2 < ways.size()) {
                Set<Node> next = shared(ways.get(i + 1), ways.get(i + 2));
                if (next.size() == 1) {
                    shared.removeAll(next);
                }
            }
            turns.add(shared.size() == 1 ? shared.iterator().next() : null);
        }
        return turns;
    }

    private static Set<Node> shared(Way a, Way b) {
        Set<Node> shared = WayUtils.entrances(a);
        shared.retainAll(WayUtils.entrances(b));
        return shared;
    }
}
