// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteMembers;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/**
 * Checks that the way a route starts on and the way it ends on are members of the route. The ways of a stop are the
 * ones its stop_position in the route is on, else the ones {@link StopAdjacency} finds next to it (the ones the OSM
 * cache stores for it); if none of them is in the
 * route, the way of the stop is missing at that end, and the fix adds it, next to the first or last way. The ways
 * in between are connected afterwards, for instance by the routing helper.
 */
final class EndStopWayChecker {

    /** What an error offers to add, and where. */
    private record Plan(Way way, boolean atStart, OsmPrimitive stop) {
    }

    private static final Map<TestError, Plan> PLANS = Collections.synchronizedMap(new WeakHashMap<>());

    private EndStopWayChecker() {
    }

    /**
     * Checks the first and the last stop of a route.
     *
     * @param test the test that reports the errors
     * @param relation the route
     * @param manager the route's model
     * @return an error for each end whose way is not in the route
     */
    static List<TestError> check(Test test, Relation relation, PTRouteDataManager manager) {
        List<TestError> errors = new ArrayList<>();
        PTStop first = manager.getFirstStop();
        PTStop last = manager.getLastStop();
        addIfMissing(test, relation, first, true, errors);
        if (last != first) {
            addIfMissing(test, relation, last, false, errors);
        }
        return errors;
    }

    private static void addIfMissing(Test test, Relation relation, PTStop stop, boolean atStart,
        List<TestError> errors) {
        Way way = missingWay(relation, stop, atStart);
        if (way == null) {
            return;
        }
        TestError.Builder builder = TestError.builder(test, Severity.WARNING,
            PTAssistantValidatorTest.ERROR_CODE_END_STOP_WAY);
        builder.message(atStart ? tr("PT: The way of the first stop is not in the route")
            : tr("PT: The way of the last stop is not in the route"));
        builder.primitives(List.of(relation));
        builder.highlight(List.of(stopOf(stop), way));
        TestError error = builder.build();
        PLANS.put(error, new Plan(way, atStart, stopOf(stop)));
        errors.add(error);
    }

    private static OsmPrimitive stopOf(PTStop stop) {
        return stop.getPlatform() != null ? stop.getPlatform() : stop.getStopPosition();
    }

    /** Returns the way to add for the stop, or null if the stop has none known or one of its ways is in the route. */
    static Way missingWay(Relation relation, PTStop stop, boolean atStart) {
        if (stop == null || stopOf(stop) == null || stopOf(stop).getDataSet() != relation.getDataSet()) {
            return null;
        }
        List<Way> inRoute = new ArrayList<>();
        for (RelationMember m : relation.getMembers()) {
            if (m.isWay()) {
                inRoute.add(m.getWay());
            }
        }
        // the validator can have put another node in the model: only one that the route lists tells the way
        Node listed = stop.getStopPosition();
        Node position = listed != null && relation.getMembers().stream().anyMatch(m -> m.getMember() == listed)
            ? listed : null;
        if ((position != null && isOnWayOf(position, inRoute)) || (stop.getPlatform() != null
                && hasStopPositionOn(stop.getPlatform(), inRoute))) {
            return null;
        }
        StopAdjacency.Result found = position == null ? null : StopAdjacency.of(position);
        if (found == null || found.chosen().isEmpty()) {
            found = StopAdjacency.of(stopOf(stop));
        }
        if (found == null || found.chosen().isEmpty()) {
            return null;
        }
        for (Way w : found.chosen()) {
            if (inRoute.contains(w)) {
                return null;
            }
        }
        // a route starts on the way it departs on, and ends on the way it arrives on
        Way wanted = atStart ? found.depart() : found.arrive();
        Way way = wanted != null ? wanted : found.chosen().get(0);
        return way.isUsable() && !way.isIncomplete() ? way : null;
    }

    private static boolean isOnWayOf(Node position, List<Way> ways) {
        return ways.stream().anyMatch(way -> way.containsNode(position));
    }

    /**
     * Returns whether one of the ways goes over a stop_position of the platform. A platform between two tracks has one
     * on each of them; which one is meant depends on the route.
     */
    private static boolean hasStopPositionOn(OsmPrimitive platform, List<Way> ways) {
        return platform.getReferrers().stream()
            .filter(area -> area instanceof Relation relation && !relation.isDeleted() && StopUtils.isStopArea(relation))
            .map(Relation.class::cast)
            .anyMatch(area -> area.getMembers().stream().filter(m -> m.isNode() && StopUtils.isStopPosition(m.getNode()))
                .map(RelationMember::getNode)
                .anyMatch(node -> isOnWayOf(node, ways) && !StopUtils.isOfAnotherPlatform(node, platform, area)));
    }

    /** Returns the command that adds the way of the stop to the route, or null if the error is not one of these. */
    static Command fix(TestError error) {
        Plan plan = PLANS.get(error);
        if (plan == null || !(error.getPrimitives().iterator().next() instanceof Relation relation)) {
            return null;
        }
        List<RelationMember> members = new ArrayList<>(relation.getMembers());
        int first = RouteMembers.firstItineraryWay(members);
        int last = RouteMembers.lastItineraryWay(members);
        // the first or last way of the itinerary, never a platform mapped as a way; and after all the stops
        int at = first < 0 ? members.size() : plan.atStart() ? first : last + 1;
        at = RouteMembers.itineraryInsertionIndex(members, at);
        members.add(at, new RelationMember("", plan.way()));
        return new AddWayCommand(relation, members, plan);
    }

    /**
     * Adds the way, and then shows what happened: the way and the stop are selected and zoomed to, the relation
     * editor opens on the route as it is now, and the routing helper's panel says what was added and why. This
     * happens once, not again when the command is redone.
     */
    private static final class AddWayCommand extends ChangeMembersCommand {
        private final Relation relation;
        private final Plan plan;
        private boolean shown;

        AddWayCommand(Relation relation, List<RelationMember> members, Plan plan) {
            super(relation, members);
            this.relation = relation;
            this.plan = plan;
        }

        @Override
        public boolean executeCommand() {
            boolean done = super.executeCommand();
            if (done && !shown) {
                shown = true;
                GuiHelper.runInEDT(this::show);
            }
            return done;
        }

        private void show() {
            HelperJournal journal = new HelperJournal().withRoute(relation);
            String name = TransportNameFormat.name(relation);
            String route = name != null ? name : String.valueOf(relation.getUniqueId());
            String stop = plan.stop().hasKey("name") ? plan.stop().get("name")
                : String.valueOf(plan.stop().getUniqueId());
            String way = RoutingHelperChoicePanel.describeWays(List.of(plan.way()));
            String what = plan.atStart() ? tr("Added {0} at the start of {1}", way, route)
                : tr("Added {0} at the end of {1}", way, route);
            journal.changed(HelperJournal.Kind.ADDED, 1, what, () -> plan.atStart()
                ? tr("the OSM cache has it as the way of the first stop, {0}; it still has to be connected to the "
                    + "rest of the route", stop)
                : tr("the OSM cache has it as the way of the last stop, {0}; it still has to be connected to the "
                    + "rest of the route", stop));
            RoutingHelperChoicePanel.showLogOnly(journal);
            FixDisplay.show(relation, List.of(plan.way(), plan.stop()));
        }
    }
}
