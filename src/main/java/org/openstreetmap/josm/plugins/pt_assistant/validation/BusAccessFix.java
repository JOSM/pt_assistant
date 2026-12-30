// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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

    /** Returns the ways among these that only {@code access=no} closes to buses. */
    static List<Way> closedRoads(Collection<Way> ways) {
        return ways.stream().filter(WayUtils::isClosedToBusesByAccessOnly).distinct().toList();
    }

    /** Returns the roads of a route that only {@code access=no} closes to buses. */
    static List<Way> closedRoads(Relation route) {
        return closedRoads(route.getMembers().stream().filter(RouteUtils::isPTWay).filter(RelationMember::isWay)
            .map(RelationMember::getWay).toList());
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
            open = BusAccessQuestion.show(List.copyOf(ROADS), all,
                new BusAccessQuestion.Answers(BusAccessFix::tag, others, BusAccessFix::forget));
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

    static void tag(Collection<Way> roads, String key) {
        // they can have been edited or deleted while the question was open
        List<Way> closed = closedRoads(roads.stream().filter(road -> road.getDataSet() != null && road.isUsable()).toList());
        if (!closed.isEmpty()) {
            UndoRedoHandler.getInstance().add(new ChangePropertyCommand(closed, key, "yes"));
        }
    }

    /** Returns what is said about such a road in the validator. */
    static String description() {
        return tr("access=no closes the road to buses. If the bus passes there, it needs bus=yes or psv=yes");
    }
}
