// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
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

        List<OsmPrimitive> referrers = node.getReferrers();

        for (OsmPrimitive referrer : referrers) {
            if (referrer.getType().equals(OsmPrimitiveType.WAY)) {
                Way referrerWay = (Way) referrer;
                if (RouteUtils.isWaySuitableForPublicTransport(referrerWay) || RouteUtils.isFerryOrAerialway(referrerWay)) {
                    return;
                }

            }
        }

        List<OsmPrimitive> primitives = new ArrayList<>(1);
        primitives.add(node);
        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION);
        builder.message(tr("PT: Stop_position is not part of a way"));
        builder.primitives(primitives);
        TestError e = builder.build();
        errors.add(e);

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

    protected void performRouteRefMatchingTest(Node primitive) {
        // the ref values of all parent routes:
        List<String> parentsLabelList = new ArrayList<>();
        for (OsmPrimitive parent : primitive.getReferrers()) {
            if (parent.getType().equals(OsmPrimitiveType.RELATION)) {
                Relation relation = (Relation) parent;
                // route_ref lists all lines that call at the stop, whichever version their relations have
                if (RouteUtils.isPTRoute(relation) && relation.get("ref") != null
                        && !relation.get("ref").equals("")) {

                    boolean stringFound = false;
                    for (String s : parentsLabelList) {
                        if (s.equals(relation.get("ref"))) {
                            stringFound = true;
                        }
                    }
                    if (!stringFound) {
                        parentsLabelList.add(relation.get("ref"));
                    }

                }
            }
        }

        parentsLabelList.sort(new PTAssistantPaintVisitor.RefTagComparator());
        String route_ref = null;
        if (primitive.hasTag("route_ref")) route_ref = primitive.get("route_ref");
        else if (primitive.hasTag("route_ref:De_Lijn")) route_ref = primitive.get("route_ref:De_Lijn");
        else if (primitive.hasTag("route_ref:TECB")) route_ref = primitive.get("route_ref:TECB");
        else if (primitive.hasTag("route_ref:TECH")) route_ref = primitive.get("route_ref:TECH");
        else if (primitive.hasTag("route_ref:TECC")) route_ref = primitive.get("route_ref:TECC");
        else if (primitive.hasTag("route_ref:TECN")) route_ref = primitive.get("route_ref:TECN");
        else if (primitive.hasTag("route_ref:TECL")) route_ref = primitive.get("route_ref:TECL");
        else if (primitive.hasTag("route_ref:TECX")) route_ref = primitive.get("route_ref:TECX");

        if (route_ref != null) {
            String[] splitted = withoutPrefixes(route_ref.trim().split("\\s*[|;]\\s*"), primitive);
            if (splitted.length != parentsLabelList.size()) {
                TestError.Builder builder = TestError.builder(this.test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_ROUTE_REF);
            builder.message(tr("PT: Refs of the routes do not match with the route_ref tag of the primitive"));
            builder.primitives(primitive);
            TestError e = builder.build();
            this.errors.add(e);

            } else {
                for (String s : splitted) {
                    if (!parentsLabelList.contains(s)) {
                        TestError.Builder builder = TestError.builder(this.test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_ROUTE_REF);
                        builder.message(tr("Refs of the routes do not match with the route_ref tag of the primitive"));
                        builder.primitives(primitive);
                        TestError e = builder.build();
                        this.errors.add(e);
                        break;
                    }
                }
            }
        }
    }

    /**
     * Returns the lines of a route_ref with only the number of those that have the network or operator of their route
     * before it, such as UL806 for a route with ref=806 and network=UL.
     */
    private static String[] withoutPrefixes(String[] lines, Node stop) {
        Set<String> numbers = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            String number = stop.referrers(Relation.class).filter(RouteUtils::isPTRoute)
                .filter(r -> r.hasKey("ref") && Stream.of("network", "operator").map(r::get).filter(Objects::nonNull)
                    .anyMatch(o -> line.equals(o + r.get("ref")) || line.equals(o + " " + r.get("ref"))))
                .map(r -> r.get("ref")).findFirst().orElse(null);
            if (number == null) {
                out.add(line);
            } else {
                numbers.add(number);
            }
        }
        // two operators can have a line with the same number
        numbers.removeAll(out);
        out.addAll(numbers);
        return out.toArray(new String[0]);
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
