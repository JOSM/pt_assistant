// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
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

        final List<RelationMember> waysToCheck = new ArrayList<>();
        for (RelationMember rm : relation.getMembers()) {

            if (RouteUtils.isPTWay(rm) && rm.getType().equals(OsmPrimitiveType.WAY)) {
                waysToCheck.add(rm);
            }
        }

        if (waysToCheck.isEmpty()) {
            return;
        }

        List<Pair<Integer, Pair<Direction, Direction>>> gaps = getGaps(waysToCheck);
        int numOfGaps = gaps.size();

        if (numOfGaps > 0) {

            this.hasGap = true;

            RelationSorter sorter = new RelationSorter();
            sortedMembers = sorter.sortMembers(waysToCheck);

            int numOfGapsAfterSort = countGaps(sortedMembers);

            if (numOfGapsAfterSort == 0) {
                TestError.Builder builder = TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_SORTING);
                builder.message(tr("PT: Route contains a gap that can be fixed by sorting"));
                builder.primitives(relation);
                TestError e = builder.build();
                this.errors.add(e);
            } else if (numOfGapsAfterSort < numOfGaps) {
                TestError.Builder builder = TestError.builder(this.test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING);
                builder.message(tr("PT: Route gaps can decrease by sorting members. Further validations will be required"));
                builder.primitives(relation);
                TestError e = builder.build();
                this.errors.add(e);
            } else {
                //if sorting doesn't help try to fix the gaps trivially
                //by adding one way
                for (Pair<Integer, Pair<Direction, Direction>> gap : gaps) {
                    Way before = waysToCheck.get(gap.a).getWay();
                    Way after = waysToCheck.get(gap.a + 1).getWay();

                    Way fix = findTrivialFix(before, gap.b.a, after, gap.b.b);
                    if (fix == null && !addStubError(waysToCheck, gap.a, numOfGaps)) {
                        openGaps.add(new Gap(before, after));
                    }
                    if (fix != null) {
                        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
                                PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX);
                        builder.message(tr("PT: Route gap can be closed by adding a single way"));
                        builder.primitives(relation, before, fix, after);
                        TestError e = builder.build();
                        this.errors.add(e);
                    }
                }
            }
        }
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

    /** The members of the route a gap can be closed by removing, by their place in the relation. */
    private record StubPlan(List<Integer> indices, List<Way> ways) {
    }

    private static final Map<TestError, StubPlan> STUBS = java.util.Collections.synchronizedMap(
        new java.util.WeakHashMap<>());

    /**
     * Raises a warning if removing one or two ways next to the gap makes the ways around them connect: a stub that
     * leaves the route and comes back to nothing.
     *
     * @return whether there is such a stub
     */
    private boolean addStubError(List<RelationMember> waysToCheck, int gapAfter, int gaps) {
        List<Way> stub = findStub(waysToCheck, gapAfter, gaps);
        if (stub.isEmpty()) {
            return false;
        }
        List<Integer> indices = new ArrayList<>();
        List<RelationMember> members = relation.getMembers();
        for (Way w : stub) {
            for (int k = 0; k < members.size(); k++) {
                if (members.get(k).getMember() == w && !indices.contains(k)) {
                    indices.add(k);
                    break;
                }
            }
        }
        if (indices.size() != stub.size()) {
            return false;
        }
        TestError.Builder builder = TestError.builder(this.test, Severity.WARNING,
            PTAssistantValidatorTest.ERROR_CODE_STUB_GAP);
        builder.message(stub.size() == 1 ? tr("PT: Route gap can be closed by removing a single way")
            : tr("PT: Route gap can be closed by removing two ways"));
        List<OsmPrimitive> primitives = new ArrayList<>();
        primitives.add(relation);
        primitives.addAll(stub);
        builder.primitives(primitives);
        TestError e = builder.build();
        STUBS.put(e, new StubPlan(indices, stub));
        this.errors.add(e);
        return true;
    }

    /**
     * Finds the neighbouring ways around a gap that can be removed.
     *
     * @param waysToCheck the ways of the route in order
     * @param gapAfter the index of the way right before the gap
     * @param gaps how many gaps the route has
     * @return one or two neighbouring ways around the gap whose removal leaves fewer gaps and no new ones; the
     * smallest such set, else empty
     */
    static List<Way> findStub(List<RelationMember> waysToCheck, int gapAfter, int gaps) {
        int[][] windows = {{gapAfter, gapAfter}, {gapAfter + 1, gapAfter + 1}, {gapAfter, gapAfter + 1},
            {gapAfter - 1, gapAfter}, {gapAfter + 1, gapAfter + 2}};
        List<Way> best = List.of();
        for (int[] w : windows) {
            if (closesGap(waysToCheck, w[0], w[1]) && (best.isEmpty() || w[1] - w[0] + 1 < best.size())) {
                best = new ArrayList<>();
                for (int k = w[0]; k <= w[1]; k++) {
                    best.add(waysToCheck.get(k).getWay());
                }
            }
        }
        return best;
    }

    /**
     * Tells whether taking out the given ways leaves fewer gaps.
     *
     * @param ways the ways of the route in order
     * @param from the first way to take out
     * @param to the last way to take out
     * @return whether taking them out leaves fewer gaps and joins the ways that were on either side of them: a way
     * is a stub only if the route goes on without it, so there must be ways before and after
     */
    static boolean closesGap(List<RelationMember> ways, int from, int to) {
        if (from < 1 || to >= ways.size() - 1 || to < from) {
            return false;
        }
        List<RelationMember> rest = new ArrayList<>(ways);
        for (int k = to; k >= from; k--) {
            rest.remove(k);
        }
        return getGaps(rest).stream().noneMatch(g -> g.a == from - 1) && countGaps(rest) < countGaps(ways);
    }

    /** Returns the command that removes the stub ways from the route. */
    protected static Command fixStubError(TestError testError) {
        StubPlan plan = STUBS.get(testError);
        if (plan == null || !(testError.getPrimitives().iterator().next() instanceof Relation original)) {
            return null;
        }
        List<RelationMember> members = new ArrayList<>(original.getMembers());
        for (int k = 0; k < plan.indices().size(); k++) {
            int at = plan.indices().get(k);
            if (at >= members.size() || members.get(at).getMember() != plan.ways().get(k)) {
                return null; // the route was changed since: do not guess
            }
        }
        // the ways may have been edited since: it must still be a stub that the route goes on without
        List<RelationMember> itinerary = new ArrayList<>();
        List<Integer> places = new ArrayList<>();
        for (int k = 0; k < members.size(); k++) {
            RelationMember m = members.get(k);
            if (RouteUtils.isPTWay(m) && m.getType().equals(OsmPrimitiveType.WAY)) {
                if (plan.indices().contains(k)) {
                    places.add(itinerary.size());
                }
                itinerary.add(m);
            }
        }
        if (places.size() != plan.indices().size()
                || places.get(places.size() - 1) - places.get(0) != places.size() - 1
                || !closesGap(itinerary, places.get(0), places.get(places.size() - 1))) {
            return null;
        }
        for (int k = plan.indices().size() - 1; k >= 0; k--) {
            members.remove((int) plan.indices().get(k));
        }
        Relation fixed = new Relation(original);
        fixed.setMembers(members);
        return new ChangeCommand(original, fixed);
    }

    //given two ways and the direction of the route on those two ways, it seeks
    //another way that connects the two given ones respecting the directions
    private Way findTrivialFix(Way before, Direction beforeDirection, Way after, Direction afterDirection) {
        Node startNode = beforeDirection == Direction.FORWARD ? before.lastNode() : before.firstNode();
        Node lastNode = afterDirection == Direction.FORWARD ? after.firstNode() : after.lastNode();
        List<Way> candidates = startNode.getParentWays();
        // a way the route's own mode can use: a tram track is no way for a bus route
        boolean known = relation.hasTag("route", "bus", "coach", "share_taxi", "tram", "subway", "light_rail", "rail",
            "train", "monorail", "trolleybus");
        candidates.removeIf(w -> known
            ? !org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder.isWaySuitableForMode(relation, w)
            : !RouteUtils.isWaySuitableForPublicTransport(w));

        for (Way candidate : candidates) {
            if (candidate.equals(before)) continue;
            if ((candidate.firstNode().equals(startNode) && candidate.lastNode().equals(lastNode))
                    || (candidate.lastNode().equals(startNode) && candidate.firstNode().equals(lastNode))) {
                return candidate;
            }
        }

        return null;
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
        return new ChangeCommand(originalRelation, sortedRelation);
    }

    //the trivial fix simply adds the right way (the one found during the
    //detection phase) in the gap in order to close it
    protected static Command fixTrivialError(TestError testError) {

        if (testError.getCode() != PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX) {
            return null;
        }

        List<OsmPrimitive> primitives = new ArrayList<>(testError.getPrimitives());
        Relation originalRelation = (Relation) primitives.get(0);
        Way before = (Way) primitives.get(1);
        Way fix = (Way) primitives.get(2);

        Way after = (Way) primitives.get(3);

        // the route can have the way before the gap more than once: only where the way after the gap follows is the gap
        int previous = -1;
        List<RelationMember> members = originalRelation.getMembers();
        for (int index = 0; index < members.size(); index++) {
            RelationMember member = members.get(index);
            if (!RouteUtils.isPTWay(member) || !member.isWay()) {
                continue;
            }
            if (previous >= 0 && members.get(previous).getMember().equals(before) && member.getMember().equals(after)) {
                Relation fixedRelation = new Relation(originalRelation);
                fixedRelation.addMember(previous + 1, new RelationMember(null, fix));
                return new ChangeCommand(originalRelation, fixedRelation);
            }
            previous = index;
        }
        return null; // the route was changed since: do not guess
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
