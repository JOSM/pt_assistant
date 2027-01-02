// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.stream.IntStream;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SelectCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmDataManager;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.IncompleteMembersDownloadRunnable;
import org.openstreetmap.josm.plugins.pt_assistant.data.BothDirections;
import org.openstreetmap.josm.plugins.pt_assistant.data.LastStopTurn;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteMembers;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;

/**
 * Public Transport Assistant tests.
 * Check if route relations are compatible with public transport version 2
 *
 * @author darya
 */
public class PTAssistantValidatorTest extends Test {

    public static final int ERROR_CODE_FROM_TO_ROUTE_TAG = 37_001;
    public static final int ERROR_CODE_FIRST_LAST_STOP_WAY_TAG = 37_002;
    public static final int ERROR_CODE_TRIVIAL_FIX = 37_010;
    public static final int ERROR_CODE_SORTING = 37_011;
    public static final int ERROR_CODE_PARTIAL_SORTING = 37_012;
    public static final int ERROR_CODE_ROAD_TYPE = 37_021;
    public static final int ERROR_CODE_CONSTRUCTION = 37_022;
    public static final int ERROR_CODE_DIRECTION = 37_031;
    public static final int ERROR_CODE_END_STOP = 37_041;
    public static final int ERROR_CODE_END_STOP_WAY = 37_044;
    public static final int ERROR_CODE_SPLIT_WAY = 37_042;
    public static final int ERROR_CODE_RELATION_MEMBER_ROLES = 37_043;
    public static final int ERROR_CODE_SOLITARY_STOP_POSITION = 37_051;
    public static final int ERROR_CODE_PLATFORM_PART_OF_HIGHWAY = 37_052;
    public static final int ERROR_CODE_STOP_NOT_SERVED = 37_053;
    public static final int ERROR_CODE_STOP_BY_STOP = 37_054;
    /** A stop_position on a road that is closed for buses. */
    public static final int ERROR_CODE_STOP_POSITION_CLOSED_ROAD = 37_055;
    public static final int ERROR_CODE_NOT_PART_OF_STOP_AREA = 37_061;
    public static final int ERROR_CODE_STOP_AREA_NO_STOPS = 37_062;
    public static final int ERROR_CODE_STOP_AREA_NO_PLATFORM = 37_063;
    public static final int ERROR_CODE_STOP_AREA_COMPARE_RELATIONS = 37_064;
    public static final int ERROR_CODE_ROUTE_REF = 37_065;
    public static final int ERROR_CODE_GPX_ITINERARY_DIVERGENCE = 37_070;
    public static final int ERROR_CODE_GPX_ITINERARY_REVERSED = 37_071;
    public static final int ERROR_CODE_GPX_STOP_MISMATCH = 37_072;
    public static final int ERROR_CODE_GTFS_MISSING_STOPS = 37_073;
    public static final int ERROR_CODE_GTFS_EXTRA_STOPS = 37_074;
    public static final int ERROR_CODE_GTFS_STOP_ORDER = 37_075;
    public static final int ERROR_CODE_STUB_GAP = 37_076;
    public static final int ERROR_CODE_ROUTE_MASTER_MEMBER = 37_077;
    public static final int ERROR_CODE_STOP_ORDER = 37_078;
    public static final int ERROR_CODE_BOTH_DIRECTIONS = 37_079;
    public static final int ERROR_CODE_NAME_TAG = 37_080;
    public static final int ERROR_CODE_VIA_TAG = 37_081;
    public static final int ERROR_CODE_SEVERAL_ROUTE_MASTERS = 37_082;
    public static final int ERROR_CODE_FORBIDDEN_TURN = 37_083;
    public static final int ERROR_CODE_STOP_ROLES = 37_084;
    public static final int ERROR_CODE_LAST_STOP_TURN = 37_085;
    /** The code of a gap in a route that no other error is about. */
    public static final int ERROR_CODE_GAP = 37_086;
    /** The code of a route without public_transport:version. */
    public static final int ERROR_CODE_NO_VERSION = 37_087;
    /** The code of ways with a role that version 2 does not have. */
    public static final int ERROR_CODE_WAY_ROLES = 37_088;
    /** The code of a route_master with members that are no routes. */
    public static final int ERROR_CODE_ROUTE_MASTER_CONTENT = 37_089;
    /** The code of a route without from or to. */
    public static final int ERROR_CODE_NO_FROM_TO = 37_090;
    /** The code of a roundtrip tag that is missing or does not fit the stops. */
    public static final int ERROR_CODE_ROUNDTRIP = 37_091;

    private List<org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry> loadedGpxTracks =
        List.of();
    private List<GtfsReferenceChecker.Reference> loadedGtfsReferences = List.of();
    /** The route_masters and routes reported in this run, since both of a pair can be visited. */
    private final Set<Set<OsmPrimitive>> checkedRouteMasterMembers = new HashSet<>();

    public PTAssistantValidatorTest() {
        super(tr("Public Transport Assistant tests"),
                tr("Check if route relations are compatible with public transport version 2"));
    }

    @Override
    public void visit(Node n) {
        if (n.isIncomplete()) {
            return;
        }

        NodeChecker nodeChecker = new NodeChecker(n, this);

        // select only stop_positions
        if (StopUtils.isStopPosition(n)) {

            // check if stop positions are on a way:
            nodeChecker.performSolitaryStopPositionTest();

            if (PTProperties.STOP_AREA_TESTS.get()) {
                // check if stop positions are in any stop_area relation:
                nodeChecker.performNodePartOfStopAreaTest();
            }
            nodeChecker.performRouteRefMatchingTest(n);
        }

        // select only platforms
        if (n.hasTag("public_transport", "platform")) {

            // check that platforms are not part of any way:
            nodeChecker.performPlatformPartOfWayTest();

            if (PTProperties.STOP_AREA_TESTS.get()) {
                // check if platforms are in any stop_area relation:
                nodeChecker.performNodePartOfStopAreaTest();
            }
            nodeChecker.performRouteRefMatchingTest(n);
        }

        this.errors.addAll(nodeChecker.getErrors());

    }

    @Override
    public void visit(Relation r) {
        // Download incomplete members. If the download does not work, return
        // and do not do any testing.
        if (r.hasIncompleteMembers()) {

            boolean downloadSuccessful = this.downloadIncompleteMembers();
            if (!downloadSuccessful) {
                return;
            }
        }

        // Needs only the tags of the routes, not their members. A route is checked with its route_masters too: when
        // it changes to another line, the route_master it should leave has no changes, so an upload does not check it.
        for (TestError error : RouteMasterChecker.check(this, r)) {
            if (checkedRouteMasterMembers.add(Set.copyOf(error.getPrimitives()))) {
                this.errors.add(error);
            }
        }

        // Needs only the end of the route, so it is done too when the rest is not loaded
        this.errors.addAll(lastStopTurnErrors(this, r));

        if (r.hasIncompleteMembers()) {
            return;
        }

        // Do some testing on stop area relations
        if (PTProperties.STOP_AREA_TESTS.get() && StopUtils.isStopArea(r)) {

            StopChecker stopChecker = new StopChecker(r, this);

            // Check if stop area relation has one stop position.
            stopChecker.performStopAreaStopPositionTest();

            // Check if stop area relation has one platform.
            stopChecker.performStopAreaPlatformTest();

            // Check if stop position(s) belong the same route relation as
            // related platform(s)
            stopChecker.performStopAreaRelationsTest();

            // Attach thrown errors
            this.errors.addAll(stopChecker.getErrors());
        }

        this.errors.addAll(PtV2TagChecker.checkVersion(this, r));

        if (!RouteUtils.isVersionTwoPTRoute(r)) {
            return;
        }

        // Check individual ways using the oneway direction test and the road
        // type test:
        WayChecker wayChecker = new WayChecker(r, this);
        wayChecker.performDirectionTest();
        wayChecker.performRoadTypeTest();
        this.errors.addAll(wayChecker.getErrors());

        this.errors.addAll(GpxItineraryChecker.checkGeometry(this, r, loadedGtfsReferences, loadedGpxTracks));

        this.errors.addAll(bothDirectionsErrors(this, r));
        this.errors.addAll(RouteTagChecker.check(this, r));
        this.errors.addAll(TurnChecker.check(this, r));
        this.errors.addAll(stopRoleErrors(this, r));
        this.errors.addAll(PtV2TagChecker.checkWayRoles(this, r));
        this.errors.addAll(PtV2TagChecker.checkEnds(this, r));

        proceedWithSorting(r);

        // This allows to modify the route before the sorting and
        // SegmentChecker are carried out:
        // if (this.errors.isEmpty()) {
        // proceedWithSorting(r);
        // } else {
        // this.proceedAfterWayCheckerErrors(r);
        // }

    }

    /**
     * Finds whether a route has the stops of both directions.
     *
     * @param test the test that reports the error
     * @param route a route
     * @return one error, or none
     */
    static List<TestError> bothDirectionsErrors(Test test, Relation route) {
        return BothDirections.of(route).map(both -> TestError.builder(test, Severity.WARNING, ERROR_CODE_BOTH_DIRECTIONS)
            .message(tr("PT: Route has the stops of both directions"),
                tr("The button \"Convert to PTv2\" in the relation editor splits it into two routes"))
            .primitives(route).build()).stream().toList();
    }

    /**
     * Finds whether a route passes its last stop on the other side of the road, and does not turn around to get to it.
     *
     * @param test the test that reports the error
     * @param route a route
     * @return one error, or none
     */
    static List<TestError> lastStopTurnErrors(Test test, Relation route) {
        // a route that is mapped for both versions has its ways in one direction as well
        if (!RouteUtils.isVersionTwoPTRoute(route)
                && !(RouteUtils.isPTRoute(route) && route.hasTag("public_transport:version", "1+2"))) {
            return List.of();
        }
        return LastStopTurn.of(route).filter(turn -> !turn.missing().isEmpty())
            .map(turn -> TestError.builder(test, Severity.WARNING, ERROR_CODE_LAST_STOP_TURN)
                .message(tr("PT: The route does not turn around to get to its last stop"),
                    trn("The last stop is on the other side of the road: {0} way is missing to turn and come back to it",
                        "The last stop is on the other side of the road: {0} ways are missing to turn and come back to it",
                        turn.missing().size(), turn.missing().size()))
                .primitives(route).highlight(lastStopAndTurn(turn)).build()).stream().toList();
    }

    private static Set<OsmPrimitive> lastStopAndTurn(LastStopTurn turn) {
        Set<OsmPrimitive> shown = new LinkedHashSet<>(turn.missing());
        shown.add(turn.platform());
        shown.add(turn.position());
        return shown;
    }

    /** Returns the command that adds the ways to turn around at the end of the route, or null if it does not need them. */
    private static Command turnBeforeLastStop(Relation route) {
        LastStopTurn turn = LastStopTurn.of(route).orElse(null);
        if (turn == null || turn.missing().isEmpty()) {
            return null;
        }
        List<RelationMember> members = new ArrayList<>(route.getMembers());
        members.addAll(RouteMembers.itineraryInsertionIndex(members, RouteMembers.lastItineraryWay(members) + 1),
            turn.missing().stream().map(way -> new RelationMember("", way)).toList());
        return new ChangeMembersCommand(route, members);
    }

    /**
     * Downloads incomplete relation members in an extra thread (user input
     * required)
     *
     * @return true if successful, false if not successful
     */
    private boolean downloadIncompleteMembers() {

        if (PTProperties.DOWNLOAD_INCOMPLETE.get()) {
            IncompleteMembersDownloadRunnable runnable = new IncompleteMembersDownloadRunnable();
            runnable.run();
        }

        return true;

    }

    /**
     * Finds the stops of a route beside the road that have the role of a stop_position, or the other way around, and the
     * stops without a role.
     *
     * @param test the test that reports the error
     * @param r the PTv2 route
     * @return one error for all those stops, or none
     */
    static List<TestError> stopRoleErrors(Test test, Relation r) {
        List<RelationMember> members = r.getMembers();
        List<RelationMember> corrected = StopRoles.corrected(members);
        List<OsmPrimitive> stops = IntStream.range(0, members.size())
            .filter(i -> !members.get(i).equals(corrected.get(i))).mapToObj(i -> members.get(i).getMember()).distinct().toList();
        return stops.isEmpty() ? List.of() : List.of(TestError.builder(test, Severity.WARNING, ERROR_CODE_STOP_ROLES)
            .message(tr("PT: Stops of the route have the wrong role"),
                trn("{0} stop: a stop beside the road needs the role platform, a stop_position the role stop",
                    "{0} stops: a stop beside the road needs the role platform, a stop_position the role stop",
                    stops.size(), stops.size()))
            .primitives(r).highlight(stops).build());
    }

    /**
     * Finds the members of a route whose role does not match their tags.
     *
     * @param test the test that reports the errors
     * @param r the route
     * @param manager the route's model
     * @return an error for each such member
     */
    static List<TestError> memberRoleErrors(Test test, Relation r, PTRouteDataManager manager) {
        List<TestError> found = new ArrayList<>();
        for (RelationMember rm : manager.getFailedMembers()) {
            List<Relation> primitives = new ArrayList<>(1);
            primitives.add(r);
            List<OsmPrimitive> highlighted = new ArrayList<>(1);
            highlighted.add(rm.getMember());
            TestError.Builder builder = TestError.builder(test, Severity.WARNING,
                    ERROR_CODE_RELATION_MEMBER_ROLES);
            builder.message(tr("PT: Relation member roles do not match tags"));
            builder.primitives(primitives);
            builder.highlight(highlighted);
            found.add(builder.build());
        }
        return found;
    }

    /**
     * Carries out the second stage of the testing: sorting and segments
     *
     * @param r
     *            relation
     */
    private void proceedWithSorting(Relation r) {

        PTRouteDataManager manager = new PTRouteDataManager(r);
        StopToWayAssigner assigner = new StopToWayAssigner(manager.getPTWays());

        errors.addAll(memberRoleErrors(this, r, manager));

        // Check if the relation is correct, or only has a wrong sorting order:
        RouteChecker routeChecker = new RouteChecker(r, this);
        routeChecker.setManager(manager);
        routeChecker.setAssigner(assigner);
        routeChecker.performFromToTagsTest();
        routeChecker.performFirstLastWayStopTest();
        routeChecker.performSortingTest();
        this.errors.addAll(routeChecker.getErrors());

        if (routeChecker.areWaysInOrder()) {
            errors.addAll(StopOrderChecker.check(this, r));
        }

        SegmentChecker segmentChecker = new SegmentChecker(r, this);
        segmentChecker.setManager(manager);
        segmentChecker.setAssigner(assigner);
        segmentChecker.performFirstStopTest();
        segmentChecker.performLastStopTest();
        segmentChecker.performStopNotServedTest();

        if (!routeChecker.getHasGap()) {
            if (routeChecker.getErrors().isEmpty()) {
                // There are no errors => route is correct
                storeCorrectRouteSegments(r, segmentChecker.getManager(),
                        segmentChecker.getAssigner());
            }
        } else {
            if (!routeChecker.hasGapWithFix()) {
                // There are gaps that cannot be fixed by sorting => start
                // further test (stop-by-stop). What is wrong with the names or
                // the ends of the route does not matter for that.
                segmentChecker.performStopByStopTest();
                segmentChecker.findFixes();
            }
            this.errors.addAll(routeChecker.openGapErrors(SegmentChecker.wrongSegmentBuilders.values()));
        }

        List<TestError> endWayErrors = EndStopWayChecker.check(this, r, manager);
        List<TestError> segmentErrors = new ArrayList<>(segmentChecker.getErrors());
        // an end whose way is not in the route is reported as that, not as lacking a stop_position:
        segmentErrors.removeIf(e -> e.getCode() == ERROR_CODE_END_STOP && endWayErrors.stream()
            .anyMatch(w -> w.getHighlighted().stream().anyMatch(h -> e.getHighlighted().contains(h))));
        this.errors.addAll(endWayErrors);
        this.errors.addAll(segmentErrors);
    }

    @Override
    public void startTest(ProgressMonitor progressMonitor) {
        super.startTest(progressMonitor);

        // reset the static collections in SegmentChecker:
        SegmentChecker.reset();
        checkedRouteMasterMembers.clear();
        loadedGpxTracks = GpxItineraryChecker.collectLoadedGpxTracks();
        loadedGtfsReferences = GtfsReferenceChecker.collectLoadedReferences();
    }

    /**
     * Method is called after all primitives has been visited, overrides the
     * method of the superclass.
     */
    @Override
    public void endTest() {

        // modify the error messages for the stop-by-stop test:
        SegmentChecker.modifyStopByStopErrorMessages();

        // add the stop-by-stop errors with modified messages:
        Map<TestError, PTRouteSegment> found = new HashMap<>();
        for (Entry<TestError.Builder, PTRouteSegment> entry : SegmentChecker.wrongSegmentBuilders.entrySet()) {
            TestError error = entry.getKey().build();
            found.put(error, entry.getValue());
            this.errors.add(error);
        }
        SegmentChecker.keepForFixes(found);

        loadedGpxTracks = List.of();
        loadedGtfsReferences = List.of();
        super.endTest();

    }

    /**
     * Creates the PTRouteSegments of a route that has been found correct and
     * stores them in the list of correct route segments
     *
     * @param r
     *            route relation
     * @param manager route data manager
     * @param assigner stop to way assigner
     */
    public void storeCorrectRouteSegments(Relation r,
            PTRouteDataManager manager, StopToWayAssigner assigner) {
        if (manager.getPTStops().size() > 1) {
            for (int i = 1; i < manager.getPTStops().size(); i++) {
                PTStop startStop = manager.getPTStops().get(i - 1);
                PTStop endStop = manager.getPTStops().get(i);
                Way startWay = assigner.get(startStop);
                Way endWay = assigner.get(endStop);
                //if no startway and endway for this segment are found, don't store it
                if (startWay == null || endWay == null)
                    continue;
                List<PTWay> waysBetweenStops = manager.getPTWaysBetween(startWay, endWay);
                SegmentChecker.addCorrectSegment(
                        new PTRouteSegment(startStop, endStop, waysBetweenStops, r));
            }
        }
    }

    /**
     * Checks if the test error is fixable
     */
    @Override
    public boolean isFixable(TestError testError) {
        if (testError.getCode() == ERROR_CODE_DIRECTION
                || testError.getCode() == ERROR_CODE_ROAD_TYPE
                || testError.getCode() == ERROR_CODE_CONSTRUCTION
                || testError.getCode() == ERROR_CODE_SORTING
                || testError.getCode() == ERROR_CODE_PARTIAL_SORTING
                || testError.getCode() == ERROR_CODE_TRIVIAL_FIX
                || testError.getCode() == ERROR_CODE_STUB_GAP
                || testError.getCode() == ERROR_CODE_END_STOP
                || testError.getCode() == ERROR_CODE_END_STOP_WAY
                || testError.getCode() == ERROR_CODE_SOLITARY_STOP_POSITION
                || testError.getCode() == ERROR_CODE_PLATFORM_PART_OF_HIGHWAY
                || testError.getCode() == ERROR_CODE_FIRST_LAST_STOP_WAY_TAG
                || testError.getCode() == ERROR_CODE_STOP_NOT_SERVED
                || testError.getCode() == ERROR_CODE_STOP_ROLES
                || testError.getCode() == ERROR_CODE_LAST_STOP_TURN) {
            return true;
        }

        return testError.getCode() == ERROR_CODE_STOP_BY_STOP && SegmentChecker.isFixable(testError);
    }

    /**
     * Fixes the given error
     */
    @Override
    public Command fixError(TestError testError) {

        // repaint the relation in the pt_assistant layer:
        if (testError.getPrimitives().iterator().next().getType().equals(OsmPrimitiveType.RELATION)) {
            Relation relationToBeFixed = (Relation) testError.getPrimitives().iterator().next();
            PTAssistantLayerManager.PTLM.getLayer().repaint(relationToBeFixed);
        }

        List<Command> commands = new ArrayList<>();

        List<Way> closedRoads = testError.getCode() == ERROR_CODE_ROAD_TYPE
            && testError.getPrimitives().iterator().next() instanceof Relation route && !RouteUtils.isRailRoute(route)
            ? BusAccessFix.closedRoads(testError.getHighlighted().stream().filter(Way.class::isInstance).map(Way.class::cast).toList(),
                List.of(route)) : List.of();
        if (!closedRoads.isEmpty()) {
            // the route is right: it is the road that needs a tag
            BusAccessFix.ask((Relation) testError.getPrimitives().iterator().next(), closedRoads, null);
            return null;
        }

        if (testError.getCode() == ERROR_CODE_ROAD_TYPE
                || testError.getCode() == ERROR_CODE_CONSTRUCTION
                || testError.getCode() == ERROR_CODE_DIRECTION
                || testError.getCode() == ERROR_CODE_END_STOP) {
            commands.add(Checker.fixErrorByZooming(testError));
        }

        if (testError.getCode() == ERROR_CODE_END_STOP_WAY) {
            Command addWay = EndStopWayChecker.fix(testError);
            if (addWay != null) {
                commands.add(addWay);
            } else {
                FixDisplay.nothingChanged((Relation) testError.getPrimitives().iterator().next());
            }
        }

        if (testError.getCode() == ERROR_CODE_STOP_ROLES) {
            Relation route = (Relation) testError.getPrimitives().iterator().next();
            commands.add(new ChangeMembersCommand(route, StopRoles.corrected(route.getMembers())));
        }

        if (testError.getCode() == ERROR_CODE_LAST_STOP_TURN) {
            commands.add(shown(testError, turnBeforeLastStop((Relation) testError.getPrimitives().iterator().next())));
        }

        if (testError.getCode() == ERROR_CODE_STUB_GAP || testError.getCode() == ERROR_CODE_TRIVIAL_FIX) {
            commands.add(shown(testError, RouteChecker.fixGap(testError)));
        }

        if (testError.getCode() == ERROR_CODE_SORTING
                || testError.getCode() == ERROR_CODE_PARTIAL_SORTING) {
            commands.add(shown(testError, RouteChecker.fixSortingError(testError)));
        }

        if (testError.getCode() == ERROR_CODE_FIRST_LAST_STOP_WAY_TAG) {
            GuiHelper.runInEDTAndWait(() -> RouteChecker.fixFirstLastWayError(testError));
        }

        if (testError.getCode() == ERROR_CODE_SOLITARY_STOP_POSITION
                || testError.getCode() == ERROR_CODE_PLATFORM_PART_OF_HIGHWAY) {
            Command retag = NodeChecker.fixError(testError);
            if (retag != null) {
                commands.add(retag);
            }
        }

        if (testError.getCode() == ERROR_CODE_STOP_NOT_SERVED) {
            // opens the relation editor with the stop selected, and zooms to it
            FixDisplay.show((Relation) testError.getPrimitives().iterator().next(),
                testError.getHighlighted().stream().map(OsmPrimitive.class::cast).toList());
        }

        if (testError.getCode() == ERROR_CODE_STOP_BY_STOP) {
            // null if the mapper has to pick a variant first
            Command repair = SegmentChecker.fixError(testError);
            commands.add(repair == null ? null : shown(testError, repair));
            // make sure the primitives of this testError are selected:
            Collection<OsmPrimitive> primitivesToSelect = new ArrayList<>();
            for (Object obj : testError.getPrimitives()) {
                primitivesToSelect.add((OsmPrimitive) obj);
            }
            SelectCommand selectCommand = new SelectCommand(OsmDataManager.getInstance().getEditDataSet(), primitivesToSelect);
            SwingUtilities.invokeLater(selectCommand::executeCommand);
        }

        commands.removeIf(java.util.Objects::isNull);

        if (commands.isEmpty()) {
            return null;
        }

        if (commands.size() == 1) {
            return commands.get(0);
        }

        return new SequenceCommand(tr("Fix error"), commands);
    }

    /** Has the mapper see what the fix does to the route of the error, or that it does nothing. */
    private static Command shown(TestError testError, Command fix) {
        Relation route = (Relation) testError.getPrimitives().iterator().next();
        if (fix == null) {
            FixDisplay.nothingChanged(route);
        }
        return FixDisplay.showAfter(fix, List.of(route));
    }
}
