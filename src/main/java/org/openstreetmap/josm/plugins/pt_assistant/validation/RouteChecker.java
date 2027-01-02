// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.dialogs.relation.sort.RelationSorter;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType.Direction;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SortPTRouteMembersAction;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PlaceNames;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;
import org.openstreetmap.josm.tools.Pair;

/**
 * Performs tests of a route at the level of the whole route: sorting test
 *
 * @author darya
 *
 */
public class RouteChecker extends Checker {

    private boolean hasGap;

    List<RelationMember> sortedMembers;

    /* Manager of the PTStops and PTWays of the current route */
    private PTRouteDataManager manager;

    /* Assigns PTStops to nearest PTWays and stores that correspondence */
    private StopToWayAssigner assigner;

    public RouteChecker(Relation relation, Test test) {

        super(relation, test);

        this.hasGap = false;

    }

    //checks if sorting the members of the current relation could make it
    //continuous or it could reduce the number of gaps. if one of the previous
    //is true raises a warning
    protected void performSortingTest() {

        if (relation.hasTag("fixme:relation", "order members")) {
            TestError.Builder builder = TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_SORTING);
            builder.message(tr("PT: Route needs to be sorted, found tag fixme:relation=order members"));
            builder.primitives(relation);
            TestError e = builder.build();
            this.errors.add(e);
            return;
        }

        final List<RelationMember> waysToCheck = GapRepair.itinerary(relation.getMembers());
        if (waysToCheck.isEmpty()) {
            return;
        }

        List<Pair<Integer, Pair<Direction, Direction>>> gaps = getGaps(waysToCheck);
        int numOfGaps = gaps.size();

        if (numOfGaps > 0) {

            this.hasGap = true;

            RelationSorter sorter = new RelationSorter();
            sortedMembers = sorter.sortMembers(waysToCheck);

            // the sorter does not look at oneway streets; it can also list the ways from the end to the start
            List<RelationMember> driven = new ArrayList<>(sortedMembers);
            if (waysToCheck.indexOf(driven.get(0)) > waysToCheck.indexOf(driven.get(driven.size() - 1))) {
                Collections.reverse(driven);
            }
            boolean goesAgainstOneway = RouteUtils.waysAgainstOneway(relation, driven).size()
                > RouteUtils.waysAgainstOneway(relation, waysToCheck).size();
            int numOfGapsAfterSort = goesAgainstOneway ? numOfGaps : countGaps(sortedMembers);

            if (numOfGapsAfterSort == 0) {
                TestError.Builder builder = TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_SORTING);
                builder.message(tr("PT: Route contains a gap that can be fixed by sorting"));
                builder.primitives(relation);
                TestError e = builder.build();
                this.errors.add(e);
                return;
            }
            // a few other ways at the gap; one change can close two gaps
            Set<Way> withStop = waysAtStops();
            Set<GapRepair.Change> repairs = new LinkedHashSet<>();
            List<Gap> open = new ArrayList<>();
            for (Pair<Integer, Pair<Direction, Direction>> gap : gaps) {
                GapRepair.find(relation, waysToCheck, gap.a, withStop).ifPresentOrElse(repairs::add,
                    () -> open.add(new Gap(waysToCheck.get(gap.a).getWay(), waysToCheck.get(gap.a + 1).getWay())));
            }
            // sorting can take a route apart that passes the same place twice: not if the changes close all gaps
            if (numOfGapsAfterSort < numOfGaps && !open.isEmpty()) {
                TestError.Builder builder = TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING);
                builder.message(tr("PT: Route gaps can decrease by sorting members. Further validations will be required"));
                builder.primitives(relation);
                TestError e = builder.build();
                this.errors.add(e);
                return;
            }
            openGaps.addAll(open);
            repairs.forEach(this::addRepairError);
        }
    }

    /** Returns the ways that the stops of the route are at. */
    private Set<Way> waysAtStops() {
        return manager == null || assigner == null ? Set.of()
            : manager.getPTStops().stream().map(assigner::get).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /**
     * A place where two ways that follow each other in the route do not meet.
     *
     * @param before the way before the gap
     * @param after the way after it
     */
    private record Gap(Way before, Way after) {
    }

    /** The gaps that neither sorting nor adding or removing a way or two can close. */
    private final List<Gap> openGaps = new ArrayList<>();

    /**
     * Returns an error for each gap that no other error of the route is about.
     *
     * @param wrongSegments the stretches between two stops that are reported already
     * @return the errors
     */
    List<TestError> openGapErrors(Collection<PTRouteSegment> wrongSegments) {
        if (relation.getMembers().stream().anyMatch(m -> m.isRelation() && RouteUtils.isPTWay(m))) {
            // the ways of that relation can be what lies between
            return List.of();
        }
        List<TestError> found = new ArrayList<>();
        for (Gap gap : new LinkedHashSet<>(openGaps)) {
            boolean reported = wrongSegments.stream().filter(s -> s.getRelation() == relation)
                .map(s -> s.getPTWays().stream().flatMap(w -> w.getWays().stream()).toList())
                .anyMatch(ways -> ways.contains(gap.before()) && ways.contains(gap.after()));
            if (!reported && !meetOnCircle(gap)) {
                found.add(TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_GAP)
                    .message(tr("PT: Route contains a gap"))
                    .primitives(relation)
                    .highlight(List.of(gap.before(), gap.after())).build());
            }
        }
        return found;
    }

    /**
     * Returns whether the ways meet on a closed one, which a route can enter and leave at any node.
     *
     * @param gap the gap
     * @return whether they do
     */
    private static boolean meetOnCircle(Gap gap) {
        Way a = gap.before();
        Way b = gap.after();
        return (a.isClosed() && (a.containsNode(b.firstNode()) || a.containsNode(b.lastNode())))
            || (b.isClosed() && (b.containsNode(a.firstNode()) || b.containsNode(a.lastNode())));
    }

    /**
     * Returns whether the last sorting test found a gap, and a way to close it.
     *
     * @return whether there are both
     */
    boolean hasGapWithFix() {
        return errors.stream().anyMatch(e -> GAPS_WITH_FIX.contains(e.getCode()));
    }

    /** The codes of the errors that say how to close a gap. */
    private static final Set<Integer> GAPS_WITH_FIX = Set.of(PTAssistantValidatorTest.ERROR_CODE_SORTING,
        PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING, PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX,
        PTAssistantValidatorTest.ERROR_CODE_STUB_GAP);

    private static final Map<TestError, GapRepair.Change> REPAIRS = Collections.synchronizedMap(new WeakHashMap<>());

    /** Raises a warning about a gap that a change of a few ways closes. */
    private void addRepairError(GapRepair.Change change) {
        List<OsmPrimitive> primitives = new ArrayList<>(List.of(relation));
        int code = PTAssistantValidatorTest.ERROR_CODE_STUB_GAP;
        String message;
        if (change.old().isEmpty() && change.added().size() == 1) {
            code = PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX;
            message = tr("PT: Route gap can be closed by adding a single way");
            primitives.addAll(List.of(change.before(), change.added().get(0), change.after()));
        } else {
            message = !change.isOnlyRemoval() ? tr("PT: Route gap can be closed by changing the ways around it")
                : change.removed().size() == 1 ? tr("PT: Route gap can be closed by removing a single way")
                : tr("PT: Route gap can be closed by removing two ways");
            primitives.addAll(change.isOnlyRemoval() ? change.removed()
                : Stream.concat(change.old().stream(), change.ways().stream()).distinct().toList());
        }
        TestError e = TestError.builder(this.test, Severity.WARNING, code).message(message).primitives(primitives).build();
        REPAIRS.put(e, change);
        errors.add(e);
    }

    /** Returns the command that closes a gap; null if the route was changed since, and the change does not fit any more. */
    static Command fixGap(TestError testError) {
        GapRepair.Change change = REPAIRS.get(testError);
        return change != null && testError.getPrimitives().iterator().next() instanceof Relation route
            ? GapRepair.command(route, change) : null;
    }

    /** Checks if the from and to tags of the route match the names of the first and last stops. */
    protected void performFromToTagsTest() {

        if (manager.getPTStopCount() == 0) {
            return;
        }

        if (!PTAssistantPluginPreferences.COMPARE_FROM_TAG.get() && !PTAssistantPluginPreferences.COMPARE_TO_TAG.get()
                && isFromToSwapped()) {
            errors.add(TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG)
                .message(tr("PT: The from and to tags of the route seem to be swapped"),
                    marktr("from is the name of the last stop, and to that of the first one"))
                .primitives(relation).build());
            return;
        }

        if (!PTAssistantPluginPreferences.COMPARE_FROM_TAG.get()) {
            String from = relation.get("from");
            if (from != null) {
                PTStop stop = manager.getFirstStop();
                OsmPrimitive primitive = checkPTStopName(stop, from);

                if (primitive != null) {
                    TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                            PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG);
                    builder.message(tr("PT: The name of the first stop does not match the \"from\" tag of the route relation"));
                    builder.primitives(primitive, relation);
                    TestError e = builder.build();
                    this.errors.add(e);
                }
            }
        }

        if (!PTAssistantPluginPreferences.COMPARE_TO_TAG.get()) {
            String to = relation.get("to");
            if (to != null) {
                PTStop stop = manager.getLastStop();
                OsmPrimitive primitive = checkPTStopName(stop, to);

                if (primitive != null) {
                    TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                            PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG);
                    builder.message(tr("PT: The name of the last stop does not match the \"to\" tag of the route relation"));
                    builder.primitives(primitive, relation);
                    TestError e = builder.build();
                    this.errors.add(e);
                }
            }
        }
    }

    /** Returns whether from and to both differ from the stop at their end, and are the name of the one at the other end. */
    private boolean isFromToSwapped() {
        String from = relation.get("from");
        String to = relation.get("to");
        PTStop first = manager.getFirstStop();
        PTStop last = manager.getLastStop();
        return from != null && to != null && checkPTStopName(first, from) != null && checkPTStopName(last, to) != null
            && checkPTStopName(first, to) == null && checkPTStopName(last, from) == null;
    }

    //checks if the first and last stop are assigned to the first and last way
    protected void performFirstLastWayStopTest() {

        if (manager.getPTStopCount() == 0 || manager.getPTWayCount() == 0) {
            return;
        }

        PTStop stop = manager.getFirstStop();
        Way way = manager.getFirstWay();
        // looked up once: a stop without a way nearby is searched for each time
        Way wayOfStop = way == null ? null : assigner.get(stop);
        if (way != null && !assigner.isOn(stop, way)) {
            TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_FIRST_LAST_STOP_WAY_TAG);
            builder.message(tr("PT: The first stop of the route does not match the first way"));
            List<OsmPrimitive> wayList = new ArrayList<>();
            wayList.add(relation);
            for (int i = 0; i < relation.getMembers().size(); i++) {
                RelationMember r = relation.getMembers().get(i);
                if (r.isWay()) {
                    if (r.getWay().equals(wayOfStop)) {
                        break;
                    } else {
                        wayList.add(r.getWay());
                    }
                }
            }
            List<OsmPrimitive> prims = new ArrayList<>(wayList);
            builder.primitives(prims);
            TestError e = builder.build();
            this.errors.add(e);
        }

        stop = manager.getLastStop();
        way = manager.getLastWay();
        wayOfStop = way == null ? null : assigner.get(stop);
        if (way != null && !assigner.isOn(stop, way)) {
            TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_FIRST_LAST_STOP_WAY_TAG);
            builder.message(tr("PT: The last stop of the route does not match the last way"));
            List<OsmPrimitive> wayList = new ArrayList<>();
            wayList.add(relation);
            boolean addWays = false;
            for (int i = 0; i < relation.getMembers().size(); i++) {
                    RelationMember r = relation.getMembers().get(i);
                    if (r.isWay()) {
                        if (r.getWay().equals(wayOfStop)) {
                            addWays = true;
                        } else if (addWays) {
                            wayList.add(r.getWay());
                        }
                    }
            }

            List<OsmPrimitive> prims = new ArrayList<>(wayList);
            builder.primitives(prims);
            TestError e = builder.build();
            this.errors.add(e);
        }
    }

    /**
     * Compares the from or to tag with the names of the stop at that end.
     *
     * @param stop the first or the last stop
     * @param name the value of from or to
     * @return the object of the stop that has another name; null if the names can be the same, or the stop has none
     */
    private OsmPrimitive checkPTStopName(PTStop stop, String name) {
        List<OsmPrimitive> named = Stream.of(stop.getPlatform(), stop.getStopPosition())
            .filter(p -> p != null && PlaceNames.of(p).findAny().isPresent()).toList();
        // the town that both ends are in does not tell them apart
        Set<String> shared = relation.hasKey("from") && relation.hasKey("to")
            ? PlaceNames.commonWords(relation.get("from"), relation.get("to")) : Set.of();
        return named.isEmpty() || named.stream().flatMap(PlaceNames::of).anyMatch(n -> PlaceNames.similar(n, name, shared))
            ? null : named.get(0);
    }

    /**
     * Counts how many gaps there are for a given list of ways.
     *
     * @param waysToCheck ways to check
     * @return number of gaps
     */
    private static int countGaps(List<RelationMember> waysToCheck) {
        return getGaps(waysToCheck).size();
    }

    /**
     * Finds the gaps (in the sense of continuity of ways in the Relation
     * Editor) in a given list of ways. It does not check if the way actually
     * stands for a public transport platform - that should be checked beforehand.
     *
     * @param waysToCheck ways to check
     * @return It returns a list of gaps. a gap is a pair of an index (the index
     * of the way right before the gap) and a pair of directions of the two ways
     * around the gap.
     */
    private static List<Pair<Integer, Pair<Direction, Direction>>> getGaps(List<RelationMember> waysToCheck) {

        WayConnectionTypeCalculator connectionTypeCalculator = new WayConnectionTypeCalculator();
        final List<WayConnectionType> links = connectionTypeCalculator.updateLinks(waysToCheck);
        List<Pair<Integer, Pair<Direction, Direction>>> gaps = new ArrayList<>();

        for (int i = 0; i < links.size() -1; i++) {
            WayConnectionType link = links.get(i);
            if (!link.linkNext) {
                gaps.add(new Pair<>(i, new Pair<>(link.direction, links.get(i+1).direction)));
            }
        }

        return gaps;
    }

    /** Returns whether the last sorting test found nothing that sorting the members can improve. */
    boolean areWaysInOrder() {
        return errors.stream().noneMatch(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_SORTING
            || e.getCode() == PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING);
    }

    public boolean getHasGap() {
        return this.hasGap;
    }

    protected static Command fixSortingError(TestError testError) {
        if (testError.getCode() != PTAssistantValidatorTest.ERROR_CODE_SORTING
                && testError.getCode() != PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING) {
            return null;
        }

        Collection<? extends OsmPrimitive> primitives = testError.getPrimitives();
        Relation originalRelation = (Relation) primitives.iterator().next();

        // create a new relation to pass to the command:
        Relation sortedRelation = new Relation(originalRelation);
        SortPTRouteMembersAction.sortPTRouteMembers(sortedRelation);
        if (RouteUtils.waysAgainstOneway(originalRelation, GapRepair.itinerary(sortedRelation.getMembers())).size()
                > RouteUtils.waysAgainstOneway(originalRelation, GapRepair.itinerary(originalRelation.getMembers())).size()) {
            return null; // connected, but in the wrong direction
        }
        return new ChangeCommand(originalRelation, sortedRelation);
    }

    /**
     * Fix a first/last way error. This should be run on the EDT.
     * @param testError The test error
     */
    protected static void fixFirstLastWayError(TestError testError) {
            List<? extends OsmPrimitive> primitiveList = new ArrayList<>(testError.getPrimitives());
            List<OsmPrimitive> ways = new ArrayList<>();
            Relation originalRelation = null;
        for (OsmPrimitive r : primitiveList) {
                if (r.getType().toString().equals("relation")) {
                    originalRelation = (Relation) r;
                }
                if (r.getType().toString().equals("way")) {
                    ways.add(r);
                }
            }

            if (originalRelation == null) {
                return;
            }

            FixDisplay.show(originalRelation, ways);
    }

    public void setManager(PTRouteDataManager manager) {
        this.manager = manager;
    }

    public void setAssigner(StopToWayAssigner assigner) {
        this.assigner = assigner;
    }
}
