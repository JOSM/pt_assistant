// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.BusAccessQuestion;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;

/**
 * Fixes roads of a route that {@code access=no} closes to buses. Several errors that are fixed together are one
 * question. Only used on the event dispatch thread, apart from {@link #ask}.
 */
final class BusAccessFix {

    /** The roads the open question is about, and the routes that go over them. */
    private static final Set<Way> ROADS = new LinkedHashSet<>();
    private static final Set<Relation> ROUTES = new LinkedHashSet<>();
    /** Takes the open question off the map; null if there is none. */
    private static Runnable open;
    /** Shows other ways for the route of one of the errors, or null. */
    private static Runnable others;

    private BusAccessFix() {
    }

    /** Returns the ways among these that only {@code access=no} closes to the vehicles of one of the routes. */
    static List<Way> closedRoads(Collection<Way> ways, Collection<Relation> routes) {
        return ways.stream().filter(way -> routes.stream().anyMatch(route -> WayUtils.isClosedByAccessOnly(way,
            RouteUtils.vehicles(route.get(RouteUtils.TAG_ROUTE))))).distinct().toList();
    }

    /** Returns the roads of a route that only {@code access=no} closes to its vehicles. */
    static List<Way> closedRoads(Relation route) {
        return closedRoads(route.getMembers().stream().filter(RouteUtils::isPTWay).filter(RelationMember::isWay)
            .map(RelationMember::getWay).toList(), List.of(route));
    }

    /** Returns the keys that open a road to the vehicles of all these routes: {@code bus=yes} does not for a share taxi. */
    static List<String> keys(Collection<Relation> routes) {
        return Stream.of("bus", "share_taxi", "psv")
            .filter(key -> routes.stream().allMatch(r -> RouteUtils.vehicles(r.get(RouteUtils.TAG_ROUTE)).contains(key))).toList();
    }

    /**
     * Asks whether the bus really passes there, and adds the tag that says so. Roads of a question that is still open
     * are asked about again together with these.
     *
     * @param otherWays shows other ways for the route, or null if there are none to show
     */
    static void ask(Relation route, Collection<Way> roads, Runnable otherWays) {
        GuiHelper.runInEDT(() -> {
            if (open == null) {
                forget();
            }
            SegmentChecker.closeChoice();
            GpxDivergenceFix.close();
            Runnable before = open;
            open = null;
            if (MainApplication.getMap() == null) {
                return;
            }
            if (before != null) {
                before.run();
            }
            ROADS.removeIf(road -> road.getDataSet() != route.getDataSet());
            ROUTES.removeIf(other -> other.getDataSet() != route.getDataSet());
            ROADS.addAll(roads);
            ROUTES.add(route);
            if (otherWays != null) {
                others = otherWays;
            }
            Set<Way> all = new LinkedHashSet<>(ROADS);
            ROUTES.forEach(other -> all.addAll(closedRoads(other)));
            List<Relation> routes = List.copyOf(ROUTES);
            open = BusAccessQuestion.show(List.copyOf(ROADS), all, keys(routes),
                new BusAccessQuestion.Answers((ways, key) -> tag(ways, key, routes), others, BusAccessFix::forget));
        });
    }

    /** Takes the open question off the map. */
    static void close() {
        Runnable close = open;
        forget();
        if (close != null && MainApplication.getMap() != null) {
            close.run();
        }
    }

    private static void forget() {
        open = null;
        others = null;
        ROADS.clear();
        ROUTES.clear();
    }

    static void tag(Collection<Way> roads, String key, Collection<Relation> routes) {
        // they can have been edited or deleted while the question was open
        List<Way> closed = closedRoads(roads.stream().filter(road -> road.getDataSet() != null && road.isUsable()).toList(), routes);
        if (!closed.isEmpty()) {
            UndoRedoHandler.getInstance().add(new ChangePropertyCommand(closed, key, "yes"));
        }
    }

    /** Returns what is said about such a road in the validator, a text for translation. */
    static String description(Relation route) {
        return keys(List.of(route)).contains("bus")
            ? marktr("access=no closes the road to buses. If the bus passes there, it needs bus=yes or psv=yes")
            : marktr("access=no closes the road to share taxis. If they pass there, it needs share_taxi=yes or psv=yes");
    }
}
