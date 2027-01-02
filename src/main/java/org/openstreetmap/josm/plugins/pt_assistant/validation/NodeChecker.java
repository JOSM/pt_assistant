// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SelectCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.CreatePlatformNodeThroughReplaceAction;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/**
 * Performs tests of a route at the level of a node
 *
 * @author darya
 *
 */
public class NodeChecker extends Checker {

    /** The buttons for a platform that is part of a way, in their order in the dialog. */
    static final int EXTRACT = 0;
    static final int ONLY_TAG = 1;

    protected NodeChecker(Node node, Test test) {
        super(node, test);
    }

    /**
     * Checks if the given stop_position node belongs to any way
     */
    protected void performSolitaryStopPositionTest() {

        List<Way> ways = node.getParentWays();
        if (ways.stream().anyMatch(w -> RouteUtils.isWaySuitableForPublicTransport(w) || RouteUtils.isFerryOrAerialway(w))) {
            return;
        }
        // a stop_position on a road with bus=no is right, or the road has the wrong tag: it is no platform
        int code = ways.stream().anyMatch(NodeChecker::isClosedRoad)
            ? PTAssistantValidatorTest.ERROR_CODE_STOP_POSITION_CLOSED_ROAD
            : PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION;
        errors.add(TestError.builder(this.test, Severity.WARNING, code)
            .message(ways.stream().anyMatch(w -> w.hasKey("highway") || w.hasKey("railway"))
                ? tr("PT: Stop_position is on a way that public transport can not use")
                : tr("PT: Stop_position is not part of a way"))
            .primitives(node).highlight(ways).build());
    }

    /** Returns whether only the access tags of a road say that buses can not use it. */
    private static boolean isClosedRoad(Way way) {
        Way open = new Way();
        open.setKeys(way.getKeys());
        List.of("access", "vehicle", "motor_vehicle", "psv", "bus").forEach(open::remove);
        return RouteUtils.isWaySuitableForBuses(open);
    }

    /**
     * Checks if the given platform node belongs to any way
     */
    protected void performPlatformPartOfWayTest() {

        List<OsmPrimitive> referrers = node.getReferrers();

        for (OsmPrimitive referrer : referrers) {
            List<Node> primitives = new ArrayList<>(1);
            primitives.add(node);
            if (referrer.getType().equals(OsmPrimitiveType.WAY)) {
                Way referringWay = (Way) referrer;
                if (RouteUtils.isWaySuitableForPublicTransport(referringWay)) {
                    TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                            PTAssistantValidatorTest.ERROR_CODE_PLATFORM_PART_OF_HIGHWAY);
                    builder.message(tr("PT: Platform should not be part of a way"));
                    builder.primitives(primitives);
                    TestError e = builder.build();
                    errors.add(e);
                    return;
                }
            }
        }
    }

    /**
     * Checks if the given stop_position node belongs to any stop_area relation
     */
    protected void performNodePartOfStopAreaTest() {

        if (!StopUtils.verifyIfMemberOfStopArea(node)) {

            List<OsmPrimitive> primitives = new ArrayList<>(1);
            primitives.add(node);
            TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_NOT_PART_OF_STOP_AREA);
            builder.message(tr("PT: Stop position or platform is not part of a stop area relation"));
            builder.primitives(primitives);
            TestError e = builder.build();
            errors.add(e);
        }
    }

    /**
     * Fixes errors: solitary stop position and platform which is part of a way.
     * Asks the user first.
     *
     * @param testError
     *            test error
     * @return fix command
     */
    protected static Command fixError(TestError testError) {

        if (testError.getCode() != PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION
                && testError.getCode() != PTAssistantValidatorTest.ERROR_CODE_PLATFORM_PART_OF_HIGHWAY) {
            return null;
        }

        Node problematicNode = (Node) testError.getPrimitives().iterator().next();

        final int[] userSelection = {
                JOptionPane.YES_OPTION };
        final TestError errorParameter = testError;
        if (SwingUtilities.isEventDispatchThread()) {

            userSelection[0] = showFixNodeTagDialog(errorParameter);

        } else {

            try {
                SwingUtilities.invokeAndWait(() -> userSelection[0] = showFixNodeTagDialog(errorParameter));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                org.openstreetmap.josm.tools.Logging.error(e);
                return null;
            } catch (InvocationTargetException e) {
                org.openstreetmap.josm.tools.Logging.error(e);
                return null;
            }
        }

        return fix(problematicNode, testError.getCode(), userSelection[0]);
    }

    /**
     * Returns what the choice in the dialog does.
     *
     * @param node the node with the error
     * @param code the code of the error
     * @param choice the index of the button
     * @return the command, or null to change nothing
     */
    static Command fix(Node node, int code, int choice) {
        String tag;
        if (code == PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION) {
            tag = choice == JOptionPane.YES_OPTION ? "platform" : null;
        } else if (choice == EXTRACT) {
            // while JOSM fixes errors, the window thread holds the lock of the data: another thread would wait for ever
            return GuiHelper.runInEDTAndWaitAndReturn(
                () -> CreatePlatformNodeThroughReplaceAction.createPlatformBesideRoad(node));
        } else {
            tag = choice == ONLY_TAG ? "stop_position" : null;
        }
        return tag == null ? null : new SequenceCommand(tr("Change the tag to public_transport={0}", tag),
            new ChangePropertyCommand(node, "public_transport", tag),
            new SelectCommand(node.getDataSet(), Collections.singleton(node)));
    }

    /**
     * Checks if the route_ref of a stop has the lines that call at it, whichever version their relations have
     *
     * @param primitive the stop
     */
    protected void performRouteRefMatchingTest(Node primitive) {
        String routeRef = ROUTE_REF_KEYS.stream().map(primitive::get).filter(Objects::nonNull).findFirst().orElse(null);
        if (routeRef == null) {
            return;
        }
        List<Relation> routes = primitive.referrers(Relation.class)
            .filter(r -> RouteUtils.isPTRoute(r) && !lines(r.get("ref")).isEmpty()).toList();
        Set<String> listed = lines(routeRef);
        Set<String> missing = new TreeSet<>();
        Set<String> withoutRoute = new LinkedHashSet<>(listed);
        for (Relation route : routes) {
            Set<String> names = namesOfLine(route);
            if (names.stream().noneMatch(listed::contains)) {
                missing.add(route.get("ref"));
            }
            withoutRoute.removeAll(names);
        }
        if (!missing.isEmpty()) {
            errors.add(routeRefError(primitive, marktr("These lines stop here, but are not in route_ref={0}: {1}"), routeRef,
                String.join(", ", missing)));
        }
        if (!withoutRoute.isEmpty()) {
            errors.add(routeRefError(primitive,
                marktr("These lines are in route_ref={0}, but no route of them has this stop: {1}"), routeRef,
                String.join(", ", withoutRoute)));
        }
    }

    /** The keys that list the lines at a stop; the first one that the stop has counts. */
    private static final List<String> ROUTE_REF_KEYS = List.of("route_ref", "route_ref:De_Lijn", "route_ref:TECB",
        "route_ref:TECH", "route_ref:TECC", "route_ref:TECN", "route_ref:TECL", "route_ref:TECX");

    /**
     * Builds the error of a stop whose route_ref is wrong.
     *
     * @param stop the stop
     * @param description what is wrong, a text for translation
     * @param routeRef the value of route_ref
     * @param lines the lines it is about
     * @return the error
     */
    private TestError routeRefError(Node stop, String description, String routeRef, String lines) {
        return TestError.builder(this.test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_ROUTE_REF)
            .message(tr("PT: Refs of the routes do not match with the route_ref tag of the primitive"), description,
                routeRef, lines)
            .primitives(stop).build();
    }

    /**
     * Returns the lines in a ref or route_ref, without differences in case and spaces, and what stands in brackets.
     *
     * @param ref the value of ref or route_ref
     * @return the lines in it
     */
    private static Set<String> lines(String ref) {
        return RouteUtils.listValues(ref == null ? null : ref.replaceAll("\\([^)]*\\)", ""), RouteUtils.REF_SEPARATORS);
    }

    /**
     * Returns what a route_ref can call the line of a route: its numbers, alone or with the network or operator before
     * them, such as UL806 for a route with ref=806 and network=UL.
     *
     * @param route the relation of a route
     * @return the names
     */
    private static Set<String> namesOfLine(Relation route) {
        Set<String> numbers = lines(route.get("ref"));
        Set<String> names = new LinkedHashSet<>(numbers);
        Stream.of("network", "operator").map(route::get).filter(Objects::nonNull).forEach(o ->
            numbers.forEach(number -> names.add(o.replaceAll("\\s+", "").toUpperCase(Locale.ROOT) + number)));
        return names;
    }

    private static int showFixNodeTagDialog(TestError e) {
        Node problematicNode = (Node) e.getPrimitives().iterator().next();
        // Main.map.mapView.zoomTo(problematicNode.getCoor());
        // zoom to problem:
        Collection<OsmPrimitive> primitives = new ArrayList<>(1);
        primitives.add(problematicNode);
        AutoScaleAction.zoomTo(primitives);

        String[] options;
        String message;
        if (e.getCode() == PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION) {
            options = new String[] {tr("Yes"), tr("No")};
            message = tr("Do you want to change the tag public_transport=stop_position to public_transport=platform?");
        } else {
            options = new String[] {tr("Extract the platform"), tr("Only change the tag"), tr("Cancel")};
            message = "<html><body width='400'>" + tr("This platform is part of a way.") + "<br><br>"
                + tr("<b>Extract the platform</b>: a new platform node is put beside the road, and takes its place in the "
                    + "routes. You can drag it to the right spot. This node becomes the stop_position.") + "<br><br>"
                + tr("<b>Only change the tag</b>: this node becomes the stop_position. For when the platform is already "
                    + "mapped separately.");
        }
        return JOptionPane.showOptionDialog(MainApplication.getMainFrame(), message, tr("PT_Assistant Message"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
    }

}
