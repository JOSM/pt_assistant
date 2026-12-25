// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.List;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopOrder;

/**
 * Checks that the platforms and stop_positions of a route are listed in the order in which its ways pass them, and
 * each stop_position next to its platform. The fix puts them in that order. It is what "Sort stops" of the PT route
 * editor does.
 */
final class StopOrderChecker {

    private StopOrderChecker() {
    }

    /**
     * Checks the stops of a route.
     *
     * @param test the test that reports the errors
     * @param route a PTv2 route whose ways are in order
     * @return one error, or none
     */
    static List<TestError> check(Test test, Relation route) {
        StopOrder order = StopOrder.of(route);
        if (order.state() == StopOrder.State.IN_ORDER) {
            return List.of();
        }
        List<OsmPrimitive> stops = order.misplaced().stream().map(i -> route.getMember(i).getMember()).distinct().toList();
        TestError.Builder builder = TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_STOP_ORDER)
            .primitives(route).highlight(stops);
        return List.of(switch (order.state()) {
            case WAYS_DIFFER ->
                builder.message(tr("PT: The ways run the wrong way past some of the stops of the route")).build();
            case PAIRS_APART ->
                builder.message(tr("PT: Stop position and platform of a stop are not next to each other in the route"))
                    .fix(() -> fix(route)).build();
            default -> builder.message(tr("PT: Stops are not in the order in which the route passes them"))
                    .fix(() -> fix(route)).build();
        });
    }

    /** Returns the command that puts the stops in order, or null if they are. */
    static Command fix(Relation route) {
        StopOrder order = StopOrder.of(route);
        List<RelationMember> sorted = order.sorted();
        if (order.state() == StopOrder.State.IN_ORDER || order.state() == StopOrder.State.WAYS_DIFFER
                || sorted.equals(route.getMembers())) {
            FixDisplay.nothingChanged(route);
            return null;
        }
        return FixDisplay.showAfter(new ChangeMembersCommand(route, sorted) {
            @Override
            public String getDescriptionText() {
                return tr("Sort stops along the route");
            }
        }, List.of(route));
    }
}
