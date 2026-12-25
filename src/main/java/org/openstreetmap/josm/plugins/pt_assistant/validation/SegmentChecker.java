// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPlugin;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;
import org.openstreetmap.josm.tools.Logging;

/**
 * Performs tests of a route at the level of route segments (the stop-by-stop
 * approach).
 *
 * @author darya
 *
 */
public class SegmentChecker extends Checker {

    /* PTRouteSegments that have been validated and are correct */
    private static List<PTRouteSegment> correctSegments = new ArrayList<>();
    private static final Map<String, List<PTRouteSegment>> correctSegmentsByEndpoints = new HashMap<>();
    /**
     * The correct segments whose first or last way is new: that way gets a server id when it is uploaded, so the key it
     * was filed under in {@code correctSegmentsByEndpoints} no longer says where an equal segment is looked for.
     */
    private static final List<PTRouteSegment> correctSegmentsOnNewWays = new ArrayList<>();
    private static KeyListener fixVariantListener;
    private static final Map<DataSet, EligibilityLookup> ELIGIBILITY_LOOKUPS = new WeakHashMap<>();

    /* PTRouteSegments that are wrong, stored in case the user calls the fix */
    protected static HashMap<TestError, PTRouteSegment> wrongSegments = new HashMap<>();
    protected static HashMap<TestError.Builder, PTRouteSegment> wrongSegmentBuilders = new HashMap<>();

    /* Manager of the PTStops and PTWays of the current route */
    private PTRouteDataManager manager;

    /* Assigns PTStops to nearest PTWays and stores that correspondence */
    private StopToWayAssigner assigner;

    public SegmentChecker(Relation relation, Test test) {

        super(relation, test);
    }

    /**
     * Returns the number of route segments that have been already successfully
     * verified
     *
     * @return the number of route segments
     */
    public static int getCorrectSegmentCount() {
        return correctSegments.size();
    }

    /**
     * Returns the key under which a segment is stored by its endpoints.
     *
     * @param segment a route segment
     * @return the key of the bucket in {@code correctSegmentsByEndpoints} that holds the segments with the same first
     *         and last way: segments that are equal ({@link PTRouteSegment#equalsRouteSegment}) have the same key
     */
    private static String segmentEndpointKey(PTRouteSegment segment) {
        long firstId = segment.getFirstWay() != null ? segment.getFirstWay().getUniqueId() : 0L;
        long lastId = segment.getLastWay() != null ? segment.getLastWay().getUniqueId() : 0L;
        return firstId + ":" + lastId;
    }

    /**
     * Adds the given correct segment to the list of correct segments without
     * checking its correctness. A segment that is equal to one in the list is not added again.
     *
     * @param segment to add to the list of correct segments
     */
    public static synchronized void addCorrectSegment(PTRouteSegment segment) {
        String key = segmentEndpointKey(segment);
        List<PTRouteSegment> bucket = correctSegmentsByEndpoints.computeIfAbsent(key, k -> new ArrayList<>());
        for (PTRouteSegment correctSegment : bucket) {
            if (correctSegment.equalsRouteSegment(segment)) {
                return;
            }
        }
        // equal by the ways' current ids, also where an end way got its server id after the segment was filed
        for (PTRouteSegment correctSegment : correctSegmentsOnNewWays) {
            if (correctSegment.equalsRouteSegment(segment)) {
                return;
            }
        }
        bucket.add(segment);
        correctSegments.add(segment);
        if (isOnNewWay(segment.getFirstWay()) || isOnNewWay(segment.getLastWay())) {
            correctSegmentsOnNewWays.add(segment);
        }
    }

    private static boolean isOnNewWay(Way way) {
        return way != null && way.isNew();
    }

    /**
     * Used for unit tests
     *
     * @param error
     *            test error
     * @return wrong route segment
     */
    protected static PTRouteSegment getWrongSegment(TestError error) {
        return wrongSegments.get(error);
    }

    public void performFirstStopTest() {

        performEndStopTest(getManager().getFirstStop());

    }

    public void performLastStopTest() {

        performEndStopTest(getManager().getLastStop());

    }

    private void performEndStopTest(PTStop endStop) {

        if (endStop == null) {
            return;
        }

        /*
         * This test checks: (1) that a stop position exists; (2) that it is the
         * first or last node of its parent ways which belong to this route.
         */

        if (Boolean.FALSE.equals(PTAssistantPluginPreferences.CHECK_START_END.get())) {
                if (endStop.getStopPosition() == null) {

                    List<Node> potentialStopPositionList = endStop.findPotentialStopPositions();
                    List<Node> stopPositionsOfThisRoute = new ArrayList<>();
                    boolean containsAtLeastOneStopPositionAsFirstOrLastNode = false;

                    for (Node potentialStopPosition : potentialStopPositionList) {

                        int belongsToWay = belongsToAWayOfThisRoute(potentialStopPosition);

                        if (belongsToWay == 0) {
                            stopPositionsOfThisRoute.add(potentialStopPosition);
                            containsAtLeastOneStopPositionAsFirstOrLastNode = true;
                        }

                        if (belongsToWay == 1) {
                            stopPositionsOfThisRoute.add(potentialStopPosition);
                        }
                    }

                    if (stopPositionsOfThisRoute.isEmpty()) {
                        List<Relation> primitives = new ArrayList<>(1);
                        primitives.add(relation);
                        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                            PTAssistantValidatorTest.ERROR_CODE_END_STOP);
                        builder.message(tr("PT: Route should start and end with a stop_position"));
                        builder.primitives(primitives);
                        Optional.ofNullable(endStop.getPlatform()).map(Collections::singletonList)
                                .ifPresent(builder::highlight);
                        TestError e = builder.build();
                        this.errors.add(e);
                        return;
                    }

                    if (stopPositionsOfThisRoute.size() == 1) {
                        endStop.setStopPosition(stopPositionsOfThisRoute.get(0));
                    }

                    // At this point, there is at least one stop_position for this endStop:
                    if (!containsAtLeastOneStopPositionAsFirstOrLastNode) {
                        List<Relation> primitives = new ArrayList<>(1);
                        primitives.add(relation);
                        List<OsmPrimitive> highlighted = new ArrayList<>(stopPositionsOfThisRoute);

                        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                        PTAssistantValidatorTest.ERROR_CODE_SPLIT_WAY);
                        builder.message(tr("PT: First or last way needs to be split"));
                        builder.primitives(primitives);
                        builder.highlight(highlighted);
                        TestError e = builder.build();
                        this.errors.add(e);
                    }

                } else {

                    // if the stop_position is known:
                    int belongsToWay = this.belongsToAWayOfThisRoute(endStop.getStopPosition());

                    if (belongsToWay == 1) {

                        List<Relation> primitives = new ArrayList<>(1);
                        primitives.add(relation);
                        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                        PTAssistantValidatorTest.ERROR_CODE_SPLIT_WAY);
                        builder.message(tr("PT: First or last way needs to be split"));
                        builder.primitives(primitives);
                        Optional.ofNullable(endStop.getStopPosition()).map(Collections::singletonList)
                                .ifPresent(builder::highlight);
                        TestError e = builder.build();
                        this.errors.add(e);
                    }
                }
        }

    }

    /**
     * Checks if the given node belongs to the ways of this route.
     *
     * @param node
     *            Node to be checked
     * @return 1 if belongs only as an inner node, 0 if belongs as a first or
     *         last node for at least one way, -1 if does not belong to any way.
     */
    private int belongsToAWayOfThisRoute(Node node) {

        boolean contains = false;

        List<PTWay> ptways = getManager().getPTWays();
        for (PTWay ptway : ptways) {
            List<Way> ways = ptway.getWays();
            for (Way way : ways) {
                if (way.containsNode(node)) {

                    if (way.firstNode().equals(node) || way.lastNode().equals(node)) {
                        return 0;
                    }

                    contains = true;
                }
            }
        }

        if (contains) {
            return 1;
        }

        return -1;
    }

    public void performStopNotServedTest() {
        for (PTStop stop : getManager().getPTStops()) {
            Way way = getAssigner().get(stop);
            if (way == null) {
                createStopError(stop);
            }
        }
    }

    /**
     * Performs the stop-by-stop test by visiting each segment between two
     * consecutive stops and checking if the ways between them are correct
     */
    public void performStopByStopTest() {
        performStopByStopTest(wrongSegmentBuilders);
    }

    /**
     * Checks each segment between two stops.
     *
     * @param sink where the errors are put, with the segment each one is about; the validator uses the static
     *     collection that its end of the test builds the errors from, and a check that only looks must not touch it
     */
    void performStopByStopTest(Map<TestError.Builder, PTRouteSegment> sink) {

        if (getManager().getPTStopCount() < 2) {
            return;
        }

        List<OsmPrimitive> lastCreatedBuilderHighlighted = null;

        // Check each route segment:
        for (int i = 1; i < getManager().getPTStopCount(); i++) {

            PTStop startStop = getManager().getPTStops().get(i - 1);
            PTStop endStop = getManager().getPTStops().get(i);

            Way startWay = getAssigner().get(startStop);
            Way endWay = getAssigner().get(endStop);
            if (startWay == null || endWay == null || (startWay == endWay && startWay == getManager().getLastWay())) {
                continue;
            }

            List<PTWay> segmentWays = getManager().getPTWaysBetween(startWay, endWay);

            Node firstNode = findFirstNodeOfRouteSegmentInDirectionOfTravel(segmentWays.get(0));

            if (firstNode == null) {
                // check if this error has just been reported:
                if (sink.isEmpty() && lastCreatedBuilderHighlighted != null && lastCreatedBuilderHighlighted.size() == 1
                        && lastCreatedBuilderHighlighted.get(0) == startWay) {
                    // do nothing, this error has already been reported in
                    // the previous route segment
                } else {
                    List<Relation> primitives = new ArrayList<>(1);
                    primitives.add(relation);
                    TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                            PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP);
                    builder.primitives(primitives);
                    builder.highlight(Collections.singletonList(startWay));
                    PTRouteSegment routeSegment = new PTRouteSegment(startStop, endStop, segmentWays, relation);
                    sink.put(builder, routeSegment);
                }
                continue;
            }

            PTWay wronglySortedPtway = existingWaySortingIsWrong(segmentWays.get(0), firstNode,
                    segmentWays.get(segmentWays.size() - 1));
            if (wronglySortedPtway != null) {  // i.e. if the sorting is wrong:
                PTRouteSegment routeSegment = new PTRouteSegment(startStop, endStop, segmentWays, relation);
                List<Relation> primitives = new ArrayList<>(1);
                primitives.add(relation);
                List<OsmPrimitive> highlighted = new ArrayList<>();
                Optional.ofNullable(startStop.getStopPosition()).ifPresent(highlighted::add);
                Optional.ofNullable(endStop.getStopPosition()).ifPresent(highlighted::add);
                TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                        PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP);
                builder.primitives(primitives);
                builder.highlight(highlighted);
                lastCreatedBuilderHighlighted = highlighted;
                sink.put(builder, routeSegment);
            }
        }
    }

    /**
     * Creates a TestError and adds it to the list of errors for a stop that is
     * not served.
     *
     * @param stop
     *            stop
     */
    private void createStopError(PTStop stop) {
        List<Relation> primitives = new ArrayList<>(1);
        primitives.add(relation);
        List<OsmPrimitive> stopPrimitives = Stream.<OsmPrimitive>of(stop.getPlatform(), stop.getStopPosition())
                .filter(Objects::nonNull).collect(Collectors.toList());
        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED);
        builder.message(tr("PT: Stop not served"));
        builder.primitives(primitives);
        if (!stopPrimitives.isEmpty()) {
            builder.highlight(stopPrimitives);
        }
        TestError e = builder.build();
        this.errors.add(e);
    }

    /** The rows of the relation that hold one of {@code primitives}. */
    static Set<Integer> memberRows(Relation relation, Collection<?> primitives) {
        return IntStream.range(0, relation.getMembersCount())
                .filter(row -> primitives.contains(relation.getMember(row).getMember()))
                .boxed().collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Opens the relation editor with the stop of a "stop not served" error selected. When the editor is already
     * open the stop is added to its selection, so that fixing several of these errors selects all their stops.
     */
    static void showUnservedStop(TestError testError) {
        Relation relation = (Relation) testError.getPrimitives().iterator().next();
        Collection<?> stop = testError.getHighlighted();
        SwingUtilities.invokeLater(() -> {
            OsmDataLayer layer = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
                    .filter(candidate -> candidate.data == relation.getDataSet()).findFirst().orElse(null);
            Set<Integer> rows = relation.isUsable() ? memberRows(relation, stop) : Collections.emptySet();
            if (layer == null || rows.isEmpty()) {
                return;
            }
            RelationEditor editor = RelationDialogManager.getRelationDialogManager()
                    .getEditorForRelation(layer, relation);
            boolean alreadyOpen = editor != null;
            if (!alreadyOpen) {
                editor = RelationEditor.getEditor(layer, relation,
                        rows.stream().map(relation::getMember).collect(Collectors.toList()));
            }
            editor.setVisible(true);
            editor.toFront();
            GtfsStopRepair.selectRows(editor, relation, rows, !alreadyOpen);
        });
    }

    private Node findFirstNodeOfRouteSegmentInDirectionOfTravel(PTWay startWay) {

        // 1) at first check if one of the first or last node of the first ptway
        // is a deadend node:
        Node[] startWayEndnodes = startWay.getEndNodes();
        if (isDeadendNode(startWayEndnodes[0])) {
            return startWayEndnodes[0];
        }
        if (isDeadendNode(startWayEndnodes[1])) {
            return startWayEndnodes[1];
        }

        // 2) failing that, check which node this startWay shares with the
        // following way:
        PTWay nextWay = getManager().getNextPTWay(startWay);
        if (nextWay == null) {
            return null;
        }
        PTWay wayAfterNext = getManager().getNextPTWay(nextWay);
        Node[] nextWayEndnodes = nextWay.getEndNodes();
        if ((startWayEndnodes[0] == nextWayEndnodes[0] && startWayEndnodes[1] == nextWayEndnodes[1])
                || (startWayEndnodes[0] == nextWayEndnodes[1] && startWayEndnodes[1] == nextWayEndnodes[0])) {
            // if this is a split roundabout:
            Node[] wayAfterNextEndnodes = wayAfterNext.getEndNodes();
            if (startWayEndnodes[0] == wayAfterNextEndnodes[0] || startWayEndnodes[0] == wayAfterNextEndnodes[1]) {
                return startWayEndnodes[0];
            }
            if (startWayEndnodes[1] == wayAfterNextEndnodes[0] || startWayEndnodes[1] == wayAfterNextEndnodes[1]) {
                return startWayEndnodes[1];
            }
        }

        if (startWayEndnodes[0] == nextWayEndnodes[0] || startWayEndnodes[0] == nextWayEndnodes[1]) {
            return startWayEndnodes[1];
        }
        if (startWayEndnodes[1] == nextWayEndnodes[0] || startWayEndnodes[1] == nextWayEndnodes[1]) {
            return startWayEndnodes[0];
        }

        return null;

    }

    private boolean isDeadendNode(Node node) {
        int count = 0;
        for (PTWay ptway : getManager().getPTWays()) {
            List<Way> ways = ptway.getWays();
            for (Way way : ways) {
                if (way.firstNode() == node || way.lastNode() == node) {
                    count++;
                }
            }
        }
        return count == 1;
    }

    /**
     * Finds the deadend node closest to the given node represented by its
     * coordinates
     *
     * @param coord
     *            coordinates of the givenn node
     * @param deadendNodes
     *            dead end nodes
     * @return the closest deadend node
     */
    @SuppressWarnings("unused")
    private static Node findClosestDeadendNode(LatLon coord, List<Node> deadendNodes) {

        Node closestDeadendNode = null;
        double minSqDistance = Double.MAX_VALUE;
        for (Node deadendNode : deadendNodes) {
            double distanceSq = coord.distanceSq(deadendNode.getCoor());
            if (distanceSq < minSqDistance) {
                minSqDistance = distanceSq;
                closestDeadendNode = deadendNode;
            }
        }
        return closestDeadendNode;

    }

    /**
     * Checks if the existing sorting of the given route segment is correct
     *
     * @param start
     *            PTWay assigned to the first stop of the segment
     * @param startWayPreviousNodeInDirectionOfTravel
     *            Node if the start way which is furthest away from the rest of
     *            the route
     * @param end
     *            PTWay assigned to the end stop of the segment
     * @return null if the sorting is correct, or the wrongly sorted PTWay
     *         otherwise.
     */
    private PTWay existingWaySortingIsWrong(PTWay start, Node startWayPreviousNodeInDirectionOfTravel, PTWay end) {

        if (start == end) {
            // if both PTStops are on the same PTWay
            // return true;
            return null;
        }

        PTWay current = start;
        Node currentNode = startWayPreviousNodeInDirectionOfTravel;

        while (!current.equals(end)) {
            // "equals" is used here instead of "==" because when the same way
            // is passed multiple times by the bus, the algorithm should stop no
            // matter which of the geometrically equal PTWays it finds

            PTWay nextPTWayAccortingToExistingSorting = getManager().getNextPTWay(current);

            // if current contains an unsplit roundabout:
            if (current.containsUnsplitRoundabout()) {
                currentNode = getManager().getCommonNode(current, nextPTWayAccortingToExistingSorting);
                if (currentNode == null) {

                    return current;

                }
            } else {
                // if this is a regular way, not an unsplit roundabout

                // find the next node in direction of travel (which is part of
                // the PTWay start):
                currentNode = getOppositeEndNode(current, currentNode);

                List<PTWay> nextWaysInDirectionOfTravel = this.findNextPTWaysInDirectionOfTravel(current, currentNode);

                if (!nextWaysInDirectionOfTravel.contains(nextPTWayAccortingToExistingSorting)) {
                    return current;

                }
            }

            current = nextPTWayAccortingToExistingSorting;

        }

        return null;
    }

    /**
     * Will return the same node if the way is an unsplit roundabout
     *
     * @param way
     *            way
     * @param node
     *            node
     * @return the same node if the way is an unsplit roundabout
     */
    private static Node getOppositeEndNode(Way way, Node node) {

        if (node == way.firstNode()) {
            return way.lastNode();
        }

        if (node == way.lastNode()) {
            return way.firstNode();
        }

        return null;
    }

    /**
     * Does not work correctly for unsplit roundabouts
     *
     * @param ptway
     *            way
     * @param node
     *            node
     * @return node
     */
    private static Node getOppositeEndNode(PTWay ptway, Node node) {
        if (ptway.isWay()) {
            return getOppositeEndNode(ptway.getWays().get(0), node);
        }

        Way firstWay = ptway.getWays().get(0);
        Way lastWay = ptway.getWays().get(ptway.getWays().size() - 1);
        Node oppositeNode = node;
        if (firstWay.firstNode() == node || firstWay.lastNode() == node) {
            for (int i = 0; i < ptway.getWays().size(); i++) {
                oppositeNode = getOppositeEndNode(ptway.getWays().get(i), oppositeNode);
            }
            return oppositeNode;
        } else if (lastWay.firstNode() == node || lastWay.lastNode() == node) {
            for (int i = ptway.getWays().size() - 1; i >= 0; i--) {
                oppositeNode = getOppositeEndNode(ptway.getWays().get(i), oppositeNode);
            }
            return oppositeNode;
        }

        return null;

    }

    /**
     * Finds the next ways for the route stop-by-stop parsing procedure
     *
     * @param currentWay
     *            current way
     * @param nextNodeInDirectionOfTravel
     *            next node in direction of travel
     * @return the next ways for the route stop-by-stop parsing procedure
     */
    private List<PTWay> findNextPTWaysInDirectionOfTravel(PTWay currentWay, Node nextNodeInDirectionOfTravel) {

        List<PTWay> nextPtways = new ArrayList<>();

        List<PTWay> ptways = getManager().getPTWays();

        for (PTWay ptway : ptways) {

            if (ptway != currentWay) {
                for (Way way : ptway.getWays()) {
                    if (way.containsNode(nextNodeInDirectionOfTravel)) {
                        nextPtways.add(ptway);
                    }
                }
            }
        }

        return nextPtways;

    }

    protected static boolean isFixable(TestError testError) {

        /*-
         * When is an error fixable (outdated)?
         * - if there is a correct segment
         * - if it can be fixed by sorting
         * - if the route is compete even without some ways
         * - if simple routing closes the gap
         */

        if (testError.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP) {
            if (!tr("PT: Problem in the route segment with no automatic fix").equals(testError.getMessage())) {
                return true;
            }
            PTRouteSegment segment = wrongSegments.get(testError);
            return hasComposedRepair(segment);
        }

        return false;

    }

    @SuppressWarnings("unused")
    private static boolean isFixableByUsingCorrectSegment(TestError testError) {
        PTRouteSegment wrongSegment = wrongSegments.get(testError);
        PTRouteSegment correctSegment = null;
        for (PTRouteSegment segment : correctSegments) {
            if (wrongSegment.getFirstStop().equalsStop(segment.getFirstStop())
                    && wrongSegment.getLastStop().equalsStop(segment.getLastStop())) {
                correctSegment = segment;
                break;
            }
        }
        return correctSegment != null;
    }

    @SuppressWarnings("unused")
    private static boolean isFixableBySortingAndRemoval(TestError testError) {
        PTRouteSegment wrongSegment = wrongSegments.get(testError);
        List<List<PTWay>> fixVariants = wrongSegment.getFixVariants();
        return !fixVariants.isEmpty();
    }

    /**
     * Finds fixes using sorting and removal.
     */
    protected void findFixes() {

        for (Map.Entry<TestError.Builder, PTRouteSegment> entry : wrongSegmentBuilders.entrySet()) {
            if (entry.getValue().getRelation() == this.relation) {
                findFix(entry.getKey());
            }
        }
    }

    /**
     * Modifies the error messages of the stop-by-stop test errors depending on how many fixes each of them has.
     */
    protected static void modifyStopByStopErrorMessages() {

        for (Entry<TestError.Builder, PTRouteSegment> entry : SegmentChecker.wrongSegmentBuilders.entrySet()) {

            // change the error code based on the availability of fixes:
            TestError.Builder builder = entry.getKey();
            PTRouteSegment wrongSegment = entry.getValue();
            Relation relation = wrongSegment.getRelation();
            ComposedRouteRepair repair = RouteUtils.isBusRoute(relation)
                    ? getOrBuildRepair(relation.getDataSet())
                    : null;
            boolean indexed = repair != null && repair.target(wrongSegment) != null;
            List<PTRouteSegment> correctSegmentsForThisError = new ArrayList<>();
            for (PTRouteSegment segment : indexed ? Collections.<PTRouteSegment>emptyList() : correctSegments) {
                if (wrongSegment.getFirstWay().getUniqueId() == segment.getFirstWay().getUniqueId()
                        && wrongSegment.getLastWay().getUniqueId() == segment.getLastWay().getUniqueId()) {
                    correctSegmentsForThisError.add(segment);
                }
            }

            int numberOfFixes = indexed ? repair.findDonors(wrongSegment).size() : correctSegmentsForThisError.size();

            if (numberOfFixes == 0) {
                numberOfFixes = wrongSegment.getFixVariants().size();
            }
            if (numberOfFixes == 0 && !indexed) {
                for (PTRouteSegment segment : correctSegments) {
                    if (wrongSegment.getFirstStop().equalsStop(segment.getFirstStop())
                            && wrongSegment.getLastStop().equalsStop(segment.getLastStop())) {
                        correctSegmentsForThisError.add(segment);
                    }
                }
                numberOfFixes = correctSegmentsForThisError.size();
            }

            // change the error message:
            if (numberOfFixes == 0) {
                builder.message(tr("PT: Problem in the route segment with no automatic fix"));
            } else if (numberOfFixes == 1) {
                builder.message(tr("PT: Problem in the route segment with one automatic fix"));
            } else {
                builder.message(tr("PT: Problem in the route segment with several automatic fixes"));
            }

        }

    }

    /**
     * This method assumes that the first and the second ways of the route
     * segment are correctly connected. If they are not, the error will be
     * marked as not fixable.
     * @param builder error builder
     */
    @SuppressWarnings("CollectionIncompatibleType") // This is a false positive from error_prone 2.22
    private void findFix(TestError.Builder builder) {

        PTRouteSegment wrongSegment = wrongSegmentBuilders.get(builder);
        PTWay startPTWay = wrongSegment.getFirstPTWay();
        PTWay endPTWay = wrongSegment.getLastPTWay();

        Node previousNode = findFirstNodeOfRouteSegmentInDirectionOfTravel(startPTWay);
        if (previousNode == null) {
            return;
        }

        List<List<PTWay>> initialFixes = new ArrayList<>();
        List<PTWay> initialFix = new ArrayList<>();
        initialFix.add(startPTWay);
        initialFixes.add(initialFix);

        List<List<PTWay>> allFixes = findWaysForFix(initialFixes, initialFix, previousNode, endPTWay);
        for (List<PTWay> fix : allFixes) {
            if (!fix.isEmpty() && fix.get(fix.size() - 1).equals(endPTWay)) {
                wrongSegment.addFixVariant(fix);
            }
        }

    }

    /**
     * Recursive method to parse the route segment
     *
     * @param allFixes
     *            all fixes
     * @param currentFix
     *            current fix
     * @param previousNode
     *            previous node
     * @param endWay
     *            end way
     * @return list of list of ways
     */
    private List<List<PTWay>> findWaysForFix(List<List<PTWay>> allFixes, List<PTWay> currentFix, Node previousNode,
            PTWay endWay) {

        PTWay currentWay = currentFix.get(currentFix.size() - 1);
        Node nextNode = getOppositeEndNode(currentWay, previousNode);

        List<PTWay> nextWays = this.findNextPTWaysInDirectionOfTravel(currentWay, nextNode);

        if (nextWays.size() > 1) {
            for (int i = 1; i < nextWays.size(); i++) {
                List<PTWay> newFix = new ArrayList<>();
                newFix.addAll(currentFix);
                newFix.add(nextWays.get(i));
                allFixes.add(newFix);
                if (!nextWays.get(i).equals(endWay) && !currentFix.contains(nextWays.get(i))) {
                    allFixes = findWaysForFix(allFixes, newFix, nextNode, endWay);
                }
            }
        }

        if (!nextWays.isEmpty()) {
            boolean contains = currentFix.contains(nextWays.get(0));
            currentFix.add(nextWays.get(0));
            if (!nextWays.get(0).equals(endWay) && !contains) {
                allFixes = findWaysForFix(allFixes, currentFix, nextNode, endWay);
            }
        }

        return allFixes;
    }

    /**
     * Fixes the error by first searching in the list of correct segments and
     * then trying to sort and remove existing route relation members
     *
     * @param testError
     *            test error
     * @return fix command
     */
    protected static Command fixError(TestError testError) {

        // if fix options for another route are displayed in the pt_assistant
        // layer, clear them:
        ((PTAssistantValidatorTest) testError.getTester()).clearFixVariants();
        if (fixVariantListener != null && MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.removeKeyListener(fixVariantListener);
            fixVariantListener = null;
        }

        PTRouteSegment wrongSegment = wrongSegments.get(testError);
        if (wrongSegment == null) {
            return null;
        }
        ComposedRouteRepair repair = buildComposedRepair(wrongSegment);
        boolean indexed = repair != null && repair.target(wrongSegment) != null;
        if (indexed) {
            List<ComposedRouteRepair.Donor> donors = repair.findDonors(wrongSegment);
            if (!donors.isEmpty()) {
                displayComposedVariants(testError, donors, repair.target(wrongSegment), 0);
                return null;
            }
        }

        // 1) try to fix by using the correct segment:
        List<PTRouteSegment> correctSegmentsForThisError = new ArrayList<>();
        for (PTRouteSegment segment : indexed ? Collections.<PTRouteSegment>emptyList() : correctSegments) {
            if (wrongSegment.getFirstWay().getUniqueId() == segment.getFirstWay().getUniqueId()
                    && wrongSegment.getLastWay().getUniqueId() == segment.getLastWay().getUniqueId()) {
                correctSegmentsForThisError.add(segment);
            }
        }

        // if no correct segment found, apply less strict criteria to look for
        // one:
        if (!indexed && correctSegmentsForThisError.isEmpty() && wrongSegment.getFixVariants().isEmpty()) {
            for (PTRouteSegment segment : correctSegments) {
                if (wrongSegment.getFirstStop().equalsStop(segment.getFirstStop())
                        && wrongSegment.getLastStop().equalsStop(segment.getLastStop())) {
                    correctSegmentsForThisError.add(segment);
                }
            }
            if (!correctSegmentsForThisError.isEmpty()) {
                // display the notification:
                if (SwingUtilities.isEventDispatchThread()) {
                    Notification notification = new Notification(
                            tr("Warning: the displayed fix variants are based on less strict criteria"));
                    notification.show();
                } else {
                    SwingUtilities.invokeLater(() -> {
                        Notification notification = new Notification(
                                tr("Warning: the displayed fix variants are based on less strict criteria"));
                        notification.show();
                    });
                }
            }
        }

        if (!correctSegmentsForThisError.isEmpty()) {

            if (correctSegmentsForThisError.size() > 1) {
                List<List<PTWay>> fixVariants = new ArrayList<>();
                for (PTRouteSegment segment : correctSegmentsForThisError) {
                    fixVariants.add(segment.getPTWays());
                }
                displayFixVariants(fixVariants, testError);
                return null;
            }

            return carryOutSingleFix(testError, correctSegmentsForThisError.get(0));

        } else if (!wrongSegment.getFixVariants().isEmpty()) {
            // 2) try to fix using the sorting and removal of existing ways
            // of the wrong segment:
            if (wrongSegment.getFixVariants().size() > 1) {
                displayFixVariants(wrongSegment.getFixVariants(), testError);
                return null;
            }

            PTRouteSegment fix = new PTRouteSegment(wrongSegment.getFirstStop(), wrongSegment.getLastStop(),
                    wrongSegment.getFixVariants().get(0), wrongSegment.getRelation());
            return carryOutSingleFix(testError, fix);
        }

        // if there is no fix:
        return fixErrorByZooming(testError);

    }

    private static final int FIX_VARIANTS_PER_PAGE = 5;
    /**
     * This is largely a copy of the displayFixVariants() method, adapted for
     * use with the key listener
     * @param fixVariants fix variants
     * @param testError test error
     */
    private static void displayFixVariants(List<List<PTWay>> fixVariants, TestError testError) {
        displayFixVariants(fixVariants, testError, null, null, null);
    }

    private static void displayComposedVariants(TestError testError, List<ComposedRouteRepair.Donor> donors,
            ComposedRouteRepair.Target target, int start) {
        int end = Math.min(donors.size(), start + FIX_VARIANTS_PER_PAGE);
        List<ComposedRouteRepair.Donor> page = donors.subList(start, end);
        List<List<PTWay>> variants = page.stream().map(donor -> target.replacementWays(donor.path))
                .collect(Collectors.toList());
        Runnable nextPage = donors.size() <= FIX_VARIANTS_PER_PAGE ? null
                : () -> displayComposedVariants(testError, donors, target, end == donors.size() ? 0 : end);
        displayFixVariants(variants, testError, page, target, nextPage);
    }

    private static void displayFixVariants(List<List<PTWay>> fixVariants, TestError testError,
            List<ComposedRouteRepair.Donor> donors, ComposedRouteRepair.Target previewTarget, Runnable nextPage) {

        // zoom to problem:
        final Collection<OsmPrimitive> waysToZoom = new ArrayList<>();

        for (List<PTWay> variants : fixVariants) {
            for (PTWay variant : variants) {
                waysToZoom.add(variant.getWay());
            }
        }

        if (SwingUtilities.isEventDispatchThread()) {
            AutoScaleAction.zoomTo(waysToZoom);
        } else {
            SwingUtilities.invokeLater(() -> AutoScaleAction.zoomTo(waysToZoom));
        }

        // display the fix variants:
        final PTAssistantValidatorTest test = (PTAssistantValidatorTest) testError.getTester();
        test.addFixVariants(fixVariants);
        PTAssistantLayerManager.PTLM.getLayer().repaint((Relation) testError.getPrimitives().iterator().next());

        // prepare the variables for the key listener:
        final TestError testErrorParameter = testError;

        // // add the key listener:
        MainApplication.getMap().mapView.requestFocus();
        fixVariantListener = new KeyListener() {

            @Override
            public void keyTyped(KeyEvent e) {
                // TODO Auto-generated method stub
            }

            @Override
            public void keyPressed(KeyEvent e) {
                char typedKey = e.getKeyChar();
                int index = typedKey - '1';
                boolean picked = index >= 0 && index < Math.min(fixVariants.size(), FIX_VARIANTS_PER_PAGE);
                boolean next = nextPage != null && (typedKey == 'n' || typedKey == 'N');
                if (!picked && !next && e.getKeyCode() != KeyEvent.VK_ESCAPE) {
                    return;
                }
                MainApplication.getMap().mapView.removeKeyListener(this);
                fixVariantListener = null;
                test.clearFixVariants();
                if (picked) {
                    if (donors == null) {
                        carryOutSelectedFix(testErrorParameter, fixVariants.get(index));
                    } else {
                        applyComposedRepair(testErrorParameter, previewTarget, donors.get(index));
                    }
                } else if (next) {
                    nextPage.run();
                }
            }

            @Override
            public void keyReleased(KeyEvent e) {
                // TODO Auto-generated method stub
            }
        };
        MainApplication.getMap().mapView.addKeyListener(fixVariantListener);

        String message = tr("Type the number of the fix variant or press Escape to cancel");
        if (donors != null) {
            List<String> labels = new ArrayList<>();
            for (int i = 0; i < fixVariants.size(); i++) {
                String routes = donors.get(i).relations.stream().map(SegmentChecker::routeLabel)
                        .collect(Collectors.joining(", "));
                labels.add(tr("{0} from {1}", i + 1, routes));
            }
            message = message + " (" + String.join("; ", labels) + ")";
        }
        if (nextPage != null) {
            message = tr("{0}. Press N for more paths", message);
        }
        String notification = message;
        if (SwingUtilities.isEventDispatchThread()) {
            new Notification(notification).show();
        } else {
            SwingUtilities.invokeLater(() -> new Notification(notification).show());
        }
    }

    private static DataSet busRouteData(PTRouteSegment segment) {
        return segment != null && RouteUtils.isBusRoute(segment.getRelation()) ? segment.getRelation().getDataSet()
                : null;
    }

    private static ComposedRouteRepair getOrBuildRepair(DataSet data) {
        return data == null ? null : lookupFor(data).repair(data);
    }

    private static EligibilityLookup lookupFor(DataSet data) {
        synchronized (ELIGIBILITY_LOOKUPS) {
            return ELIGIBILITY_LOOKUPS.computeIfAbsent(data, EligibilityLookup::new);
        }
    }

    private static ComposedRouteRepair buildComposedRepair(PTRouteSegment segment) {
        return getOrBuildRepair(busRouteData(segment));
    }

    private static boolean hasComposedRepair(PTRouteSegment segment) {
        DataSet data = busRouteData(segment);
        return data != null && lookupFor(data).hasDonors(data, segment);
    }

    /**
     * The validator queries fixability repeatedly while displaying its tree. Reuse
     * those results until a dataset change, including an applied fix or undo.
     */
    private static final class EligibilityLookup {
        private final AtomicLong datasetVersion = new AtomicLong();
        private final Map<PTRouteSegment, Boolean> results = new WeakHashMap<>();
        // A route snapshot indirectly references its dataset.
        private WeakReference<ComposedBusRoutes> routes = new WeakReference<>(null);
        private WeakReference<ComposedRouteRepair> lookup = new WeakReference<>(null);
        private long checkedVersion = -1;

        EligibilityLookup(DataSet data) {
            data.addDataSetListener(new DataSetListenerAdapter(event -> datasetVersion.incrementAndGet()));
        }

        private void invalidateIfStale() {
            long version = datasetVersion.get();
            if (version != checkedVersion) {
                results.clear();
                routes.clear();
                lookup.clear();
                checkedVersion = version;
            }
        }

        synchronized ComposedRouteRepair repair(DataSet data) {
            invalidateIfStale();
            ComposedRouteRepair repair = lookup.get();
            if (repair == null) {
                ComposedBusRoutes model = routes.get();
                if (model == null) {
                    model = ComposedBusRoutes.forDataSet(data);
                    routes = new WeakReference<>(model);
                }
                repair = new ComposedRouteRepair(model);
                lookup = new WeakReference<>(repair);
            }
            return repair;
        }

        synchronized boolean hasDonors(DataSet data, PTRouteSegment segment) {
            ComposedRouteRepair repair = repair(data);
            Boolean cached = results.get(segment);
            if (cached == null) {
                cached = !repair.findDonors(segment).isEmpty();
                results.put(segment, cached);
            }
            return cached;
        }
    }

    private static void applyComposedRepair(TestError primary, ComposedRouteRepair.Target previewTarget,
            ComposedRouteRepair.Donor previewDonor) {
        PTRouteSegment segment = wrongSegments.get(primary);
        ComposedRouteRepair repair = buildComposedRepair(segment);
        if (repair == null || !previewTarget.snapshot.equals(previewTarget.relation.getMembers())) {
            showChangedRepair();
            return;
        }
        ComposedRouteRepair.Donor donor = currentDonor(repair, segment, previewDonor);
        if (donor == null) {
            showChangedRepair();
            return;
        }

        Map<TestError, ComposedRouteRepair.Target> eligible = new LinkedHashMap<>();
        eligible.put(primary, repair.target(segment));
        wrongSegments.entrySet().stream()
                .filter(entry -> entry.getKey() != primary)
                .sorted(Comparator.comparingLong(entry -> entry.getValue().getRelation().getUniqueId()))
                .forEach(entry -> {
                    ComposedRouteRepair.Target target = repair.target(entry.getValue());
                    if (target != null && target.accepts(donor.path)) {
                        eligible.put(entry.getKey(), target);
                    }
                });

        List<TestError> selected = promptForRepairTargets(primary, eligible);
        if (selected.isEmpty()) {
            return;
        }

        // Recreate the donor after the modal preview and verify every selected target before editing.
        ComposedRouteRepair current = buildComposedRepair(segment);
        ComposedRouteRepair.Donor confirmedDonor = current == null ? null : currentDonor(current, segment, donor);
        if (confirmedDonor == null) {
            showChangedRepair();
            return;
        }
        List<ComposedRouteRepair.Target> targets = new ArrayList<>();
        for (TestError error : selected) {
            PTRouteSegment wrong = wrongSegments.get(error);
            ComposedRouteRepair.Target target = wrong == null ? null : current.target(wrong);
            if (target == null || !eligible.get(error).snapshot.equals(target.snapshot)
                    || !target.accepts(confirmedDonor.path)) {
                showChangedRepair();
                return;
            }
            targets.add(target);
        }

        Optional<Command> command = ComposedRouteRepair.createCommand(targets, confirmedDonor);
        if (command.isEmpty()) {
            showChangedRepair();
            return;
        }
        UndoRedoHandler.getInstance().add(command.get());
        selected.forEach(wrongSegments::remove);
        if (MainApplication.getMap() != null && MainApplication.getMap().validatorDialog != null) {
            List<TestError> remaining = new ArrayList<>(MainApplication.getMap().validatorDialog.tree.getErrors());
            remaining.removeAll(selected);
            MainApplication.getMap().validatorDialog.tree.setErrors(remaining);
        }
    }

    private static ComposedRouteRepair.Donor currentDonor(ComposedRouteRepair repair, PTRouteSegment segment,
            ComposedRouteRepair.Donor previous) {
        return repair.findDonors(segment).stream().filter(candidate -> candidate.samePath(previous))
                .findFirst().orElse(null);
    }

    private static List<TestError> promptForRepairTargets(TestError primary,
            Map<TestError, ComposedRouteRepair.Target> eligible) {
        if (eligible.size() == 1) {
            return new ArrayList<>(List.of(primary));
        }
        JList<TestError> additionalRoutes = new JList<>(eligible.keySet().stream()
                .filter(error -> error != primary).toArray(TestError[]::new));
        DefaultListCellRenderer renderer = new DefaultListCellRenderer();
        additionalRoutes.setCellRenderer((list, error, index, selected, focused) -> {
            ComposedRouteRepair.Target target = eligible.get(error);
            String label = tr("{0}, way members {1}–{2}", routeLabel(target.relation),
                    target.first.memberIndex() + 1, target.last.memberIndex() + 1);
            return renderer.getListCellRendererComponent(list, label, index, selected, focused);
        });
        Object[] preview = {tr("Repair {0}. Select any other routes to repair with the same path.",
                routeLabel(eligible.get(primary).relation)), new JScrollPane(additionalRoutes)};
        if (JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), preview, tr("Repair shared bus route section"),
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
            return new ArrayList<>();
        }
        List<TestError> selected = new ArrayList<>();
        selected.add(primary);
        selected.addAll(additionalRoutes.getSelectedValuesList());
        return selected;
    }

    private static String routeLabel(Relation route) {
        String name = TransportNameFormat.name(route);
        if (name == null) {
            name = route.get("ref");
        }
        return name == null ? tr("Relation {0}", Long.toString(route.getUniqueId())) : name;
    }

    private static void showChangedRepair() {
        new Notification(tr("Route members changed or overlap. Validate the routes and choose the repair again.")).show();
    }

    /**
     * Carries out the fix (i.e. modifies the route) after the user has picked
     * the fix from several fix variants.
     *
     * @param testError
     *            test error to be fixed
     * @param fix
     *            the fix variant to be adopted
     */
    private static void carryOutSelectedFix(TestError testError, List<PTWay> fix) {
        // modify the route:
        Relation originalRelation = (Relation) testError.getPrimitives().iterator().next();
        PTRouteSegment wrongSegment = wrongSegments.get(testError);
        if (wrongSegment == null) {
            return;
        }
        Optional<List<RelationMember>> members = getModifiedRelationMembers(originalRelation,
                wrongSegment.getPTWays(), fix);
        if (members.isEmpty()) {
            return;
        }
        Relation modifiedRelation = new Relation(originalRelation);
        modifiedRelation.setMembers(members.get());
        ChangeCommand changeCommand = new ChangeCommand(originalRelation, modifiedRelation);
        UndoRedoHandler.getInstance().addNoRedraw(changeCommand);
        UndoRedoHandler.getInstance().afterAdd(changeCommand);
        wrongSegments.remove(testError);
        wrongSegment.setPTWays(fix);
        addCorrectSegment(wrongSegment);
        PTAssistantPlugin.setLastFixNoGui(wrongSegment);

        // get ways for the fix:
        List<Way> primitives = new ArrayList<>();
        for (PTWay ptway : fix) {
            primitives.addAll(ptway.getWays());
        }

        // get layer:
        OsmDataLayer layer = null;
        List<OsmDataLayer> listOfLayers = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class);
        for (OsmDataLayer osmDataLayer : listOfLayers) {
            if (osmDataLayer.data == originalRelation.getDataSet()) {
                layer = osmDataLayer;
                break;
            }
        }

        // create editor:
        GenericRelationEditor editor = (GenericRelationEditor) RelationEditor.getEditor(layer, originalRelation,
                originalRelation.getMembersFor(primitives));

        // open editor:
        editor.setVisible(true);

    }

    /**
     * Carries out the fix (i.e. modifies the route) when there is only one fix
     * variant.
     *
     * @param testError
     *            test error
     * @param fix
     *            fix
     * @return fix command
     */
    private static Command carryOutSingleFix(TestError testError, PTRouteSegment fix) {
        // Zoom to the problematic ways:
        final Collection<OsmPrimitive> waysToZoom = new ArrayList<>();
        for (Object highlightedPrimitive : testError.getHighlighted()) {
            waysToZoom.add((OsmPrimitive) highlightedPrimitive);
        }
        if (SwingUtilities.isEventDispatchThread()) {
            AutoScaleAction.zoomTo(waysToZoom);
        } else {
            SwingUtilities.invokeLater(() -> AutoScaleAction.zoomTo(waysToZoom));
        }

        // modify the route:
        Relation originalRelation = (Relation) testError.getPrimitives().iterator().next();
        PTRouteSegment wrongSegment = wrongSegments.get(testError);
        if (wrongSegment == null) {
            return null;
        }
        Optional<List<RelationMember>> members = getModifiedRelationMembers(originalRelation,
                wrongSegment.getPTWays(), fix.getPTWays());
        if (members.isEmpty()) {
            return null;
        }
        Relation modifiedRelation = new Relation(originalRelation);
        modifiedRelation.setMembers(members.get());
        wrongSegments.remove(testError);
        PTAssistantPlugin.setLastFix(fix);
        return new ChangeCommand(originalRelation, modifiedRelation);
    }

    /**
     * Builds the member list for a repair with exactly one matching range.
     * @param route relation whose members will be repaired
     * @param original validated sequence of members to replace
     * @param fix replacement sequence
     * @return updated members, or empty if the match is missing or ambiguous
     */
    static Optional<List<RelationMember>> getModifiedRelationMembers(Relation route, List<PTWay> original,
            List<PTWay> fix) {
        List<RelationMember> members = new ArrayList<>(route.getMembers());
        List<RelationMember> expected = original.stream().map(RelationMember::new).collect(Collectors.toList());
        int start = Collections.indexOfSubList(members, expected);
        if (expected.isEmpty() || start < 0 || start != Collections.lastIndexOfSubList(members, expected)) {
            return Optional.empty();
        }

        members.subList(start, start + expected.size()).clear();
        members.addAll(start, fix.stream().map(RelationMember::new).collect(Collectors.toList()));
        return Optional.of(members);
    }

    public static void carryOutRepeatLastFix(PTRouteSegment segment) {

        List<TestError> wrongSegmentsToRemove = new ArrayList<>();
        // the repaired copy of each relation: later repairs in the same relation are matched against it, so that
        // two ranges of one relation do not overwrite each other
        Map<Relation, Relation> repaired = new LinkedHashMap<>();

        // find all wrong ways that have the same segment:
        for (Map.Entry<TestError, PTRouteSegment> entry : wrongSegments.entrySet()) {
            TestError testError = entry.getKey();
            PTRouteSegment wrongSegment = entry.getValue();
            if (wrongSegment.getFirstWay() == segment.getFirstWay()
                    && wrongSegment.getLastWay() == segment.getLastWay()) {
                // modify the route:
                Relation originalRelation = wrongSegment.getRelation();
                Relation modifiedRelation = repaired.computeIfAbsent(originalRelation, rel -> new Relation(rel));
                Optional<List<RelationMember>> members = getModifiedRelationMembers(modifiedRelation,
                        wrongSegment.getPTWays(), segment.getPTWays());
                if (members.isEmpty()) {
                    continue;
                }
                modifiedRelation.setMembers(members.get());
                wrongSegmentsToRemove.add(testError);
            }
        }
        List<Command> commands = new ArrayList<>();
        repaired.forEach((original, modified) -> {
            if (!modified.getMembers().equals(original.getMembers())) {
                commands.add(new ChangeCommand(original, modified));
            }
        });
        if (!commands.isEmpty()) {
            UndoRedoHandler.getInstance().add(new SequenceCommand(tr("Repeat last fix"), commands));
        }

        // update the errors displayed in the validator dialog:
        MapFrame map = MainApplication.getMap();
        if (map != null && map.validatorDialog != null && map.validatorDialog.tree != null) {
            List<TestError> modifiedValidatorTestErrors = new ArrayList<>();
            for (TestError validatorTestError : map.validatorDialog.tree.getErrors()) {
                if (!wrongSegmentsToRemove.contains(validatorTestError)) {
                    modifiedValidatorTestErrors.add(validatorTestError);
                }
            }
            map.validatorDialog.tree.setErrors(modifiedValidatorTestErrors);
        }

        // update wrong segments:
        for (TestError testError : wrongSegmentsToRemove) {
            wrongSegments.remove(testError);
        }

    }

    /**
     * Resets the static list variables (used for unit tests and in Test.startTest() method)
     */
    protected static synchronized void reset() {
        correctSegments.clear();
        correctSegmentsByEndpoints.clear();
        correctSegmentsOnNewWays.clear();
        wrongSegments.clear();
        wrongSegmentBuilders.clear();
    }

    public PTRouteDataManager getManager() {
        return manager;
    }

    public void setManager(PTRouteDataManager manager) {
        this.manager = manager;
    }

    public StopToWayAssigner getAssigner() {
        return assigner;
    }

    public void setAssigner(StopToWayAssigner assigner) {
        this.assigner = assigner;
    }

}
