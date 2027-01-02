// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.AbstractDatasetChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataChangedEvent;
import org.openstreetmap.josm.data.osm.event.DataSetListener;
import org.openstreetmap.josm.data.osm.event.NodeMovedEvent;
import org.openstreetmap.josm.data.osm.event.PrimitivesAddedEvent;
import org.openstreetmap.josm.data.osm.event.PrimitivesRemovedEvent;
import org.openstreetmap.josm.data.osm.event.RelationMembersChangedEvent;
import org.openstreetmap.josm.data.osm.event.TagsChangedEvent;
import org.openstreetmap.josm.data.osm.event.WayNodesChangedEvent;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;

/**
 * Removes errors of a route from the validator pane once what they report is gone, so that the mapper does not have
 * to validate again to see what is left. It watches the members and tags of PT route relations and the nodes and
 * tags of their ways. When one changes, each group of errors the layer still has for that route is checked again,
 * and the errors the check does not find any more are removed. It never adds an error.
 *
 * <p>A group of errors is a {@link Rule}: the codes of its errors, how to tell the same error in a new check, and
 * the check itself. Only checks that read nothing but the route and its ways can be a rule.</p>
 */
public class RouteErrorReevaluator implements DataSetListener, LayerChangeListener {

    /** How long the edits of a relation have to rest before its errors are looked at again, in milliseconds. */
    static final int DELAY_MS = 400;

    /**
     * A group of errors that a check can find again for one route.
     *
     * @param codes the error codes of the group
     * @param key what tells an error of the group from the others of the same route: two errors with an equal key
     *     are the same error
     * @param check the check: the errors it finds for a route now, or null if the route cannot be checked now
     */
    record Rule(Set<Integer> codes, Function<TestError, Object> key,
            Function<Relation, Collection<TestError>> check) {
    }

    /** The groups of errors that are checked again. */
    static final List<Rule> RULES = List.of(
        // a stop that no way serves, told by its platform and stop position
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED),
            error -> new HashSet<Object>(error.getHighlighted()), RouteErrorReevaluator::unservedStops),
        // gaps: the route can be sorted, a way closes the gap, or a stub of one or two ways can be removed; told by
        // their code and the primitives
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_SORTING, PTAssistantValidatorTest.ERROR_CODE_PARTIAL_SORTING,
                PTAssistantValidatorTest.ERROR_CODE_TRIVIAL_FIX, PTAssistantValidatorTest.ERROR_CODE_STUB_GAP),
            error -> List.of(error.getCode(), new HashSet<Object>(error.getPrimitives())),
            RouteErrorReevaluator::sortingErrors),
        // stops that are not in the order of the ways: there is one such error for a route, told by its message
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_ORDER), TestError::getMessage,
            RouteErrorReevaluator::stopOrderErrors),
        // a route that has the stops of both directions
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_BOTH_DIRECTIONS), TestError::getCode,
            route -> canCheck(route) ? PTAssistantValidatorTest.bothDirectionsErrors(new PTAssistantValidatorTest(), route)
                : null),
        // a way that is passed against its oneway direction, told by the ways it highlights
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_DIRECTION),
            error -> new HashSet<Object>(error.getHighlighted()), RouteErrorReevaluator::directionErrors),
        // the first and the last stop: no stop_position, a way that needs a split, or a way that is not in the route;
        // told by their code and what they highlight
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_END_STOP, PTAssistantValidatorTest.ERROR_CODE_SPLIT_WAY,
                PTAssistantValidatorTest.ERROR_CODE_END_STOP_WAY),
            error -> List.of(error.getCode(), new HashSet<Object>(error.getHighlighted())),
            RouteErrorReevaluator::endStopErrors),
        // a last stop that the route passes on the other side of the road
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_LAST_STOP_TURN), TestError::getCode,
            route -> PTAssistantValidatorTest.lastStopTurnErrors(new PTAssistantValidatorTest(), route)),
        // a way that does not suit the route type, or is under construction, told by the way
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_ROAD_TYPE, PTAssistantValidatorTest.ERROR_CODE_CONSTRUCTION),
            error -> List.of(error.getCode(), new HashSet<Object>(error.getHighlighted())),
            RouteErrorReevaluator::roadTypeErrors),
        // a stretch between two stops that is wrong, or another gap, told by their code and what they highlight
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_BY_STOP, PTAssistantValidatorTest.ERROR_CODE_GAP),
            error -> List.of(error.getCode(), new HashSet<Object>(error.getHighlighted())), RouteErrorReevaluator::stopByStopErrors),
        // a member whose role does not match its tags, told by the member
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_RELATION_MEMBER_ROLES),
            error -> new HashSet<Object>(error.getHighlighted()), RouteErrorReevaluator::roleErrors),
        // the stops with the role of the other kind: one error for the route
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_ROLES), TestError::getCode,
            route -> canCheck(route) ? PTAssistantValidatorTest.stopRoleErrors(new PTAssistantValidatorTest(), route) : null),
        // the from and to tags and the first and last stop and way, told by their code and primitives
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_FROM_TO_ROUTE_TAG,
                PTAssistantValidatorTest.ERROR_CODE_FIRST_LAST_STOP_WAY_TAG),
            error -> List.of(error.getCode(), new HashSet<Object>(error.getPrimitives()), error.getMessage()),
            RouteErrorReevaluator::fromToErrors),
        // the name against the other tags, and via against the stops, told by their code and what they say
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_NAME_TAG, PTAssistantValidatorTest.ERROR_CODE_VIA_TAG),
            error -> List.of(error.getCode(), String.valueOf(error.getDescription())),
            route -> canCheck(route) ? RouteTagChecker.check(new PTAssistantValidatorTest(), route) : null),
        // ways with a role: one error for the route
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_WAY_ROLES), TestError::getCode,
            route -> canCheck(route) ? PtV2TagChecker.checkWayRoles(new PTAssistantValidatorTest(), route) : null),
        // what the route does not say about its ends, told by their code and what they say
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_NO_FROM_TO, PTAssistantValidatorTest.ERROR_CODE_ROUNDTRIP),
            error -> List.of(error.getCode(), error.getMessage(), String.valueOf(error.getDescription())),
            route -> canCheck(route) ? PtV2TagChecker.checkEnds(new PTAssistantValidatorTest(), route) : null),
        // no version, told by whether the route looks like one of version 2
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_NO_VERSION), TestError::getMessage,
            route -> route.isDeleted() || route.hasIncompleteMembers() ? null
                : PtV2TagChecker.checkVersion(new PTAssistantValidatorTest(), route)),
        // the forbidden turns, told by the restriction and the ways
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_FORBIDDEN_TURN), error -> String.valueOf(error.getDescription()),
            route -> canCheck(route) ? TurnChecker.check(new PTAssistantValidatorTest(), route) : null),
        // a stop area without a stop position or a platform, told by their code
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_STOP_AREA_NO_STOPS,
                PTAssistantValidatorTest.ERROR_CODE_STOP_AREA_NO_PLATFORM),
            TestError::getCode, RouteErrorReevaluator::stopAreaErrors),
        // a route in the route_master of another line or in several, or a route_master with other members,
        // told by all of them; the relation is any of them
        new Rule(Set.of(PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_MEMBER,
                PTAssistantValidatorTest.ERROR_CODE_SEVERAL_ROUTE_MASTERS,
                PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_CONTENT),
            error -> List.of(error.getCode(), new HashSet<Object>(error.getPrimitives())),
            relation -> RouteMasterChecker.check(new PTAssistantValidatorTest(), relation)));

    /** The relations that changed, by data set. Only used on the event dispatch thread. */
    private final Map<DataSet, Set<Relation>> pending = new LinkedHashMap<>();
    /** The data sets whose node errors are to be checked again. Only used on the event dispatch thread. */
    private final Set<DataSet> pendingNodes = new LinkedHashSet<>();

    /** The error codes of the node errors: solitary stop position, platform in a way, no stop area, route ref. */
    private static final Set<Integer> NODE_CODES = Set.of(PTAssistantValidatorTest.ERROR_CODE_SOLITARY_STOP_POSITION,
        PTAssistantValidatorTest.ERROR_CODE_STOP_POSITION_CLOSED_ROAD,
        PTAssistantValidatorTest.ERROR_CODE_PLATFORM_PART_OF_HIGHWAY, PTAssistantValidatorTest.ERROR_CODE_NOT_PART_OF_STOP_AREA,
        PTAssistantValidatorTest.ERROR_CODE_ROUTE_REF);
    private final Timer timer = new Timer(DELAY_MS, event -> reevaluatePending());

    /** Creates the listener. */
    public RouteErrorReevaluator() {
        timer.setRepeats(false);
    }

    @Override
    public void layerAdded(LayerAddEvent e) {
        if (e.getAddedLayer() instanceof OsmDataLayer dataLayer) {
            dataLayer.data.addDataSetListener(this);
        }
    }

    @Override
    public void layerRemoving(LayerRemoveEvent e) {
        if (e.getRemovedLayer() instanceof OsmDataLayer dataLayer) {
            dataLayer.data.removeDataSetListener(this);
        }
    }

    @Override
    public void layerOrderChanged(LayerOrderChangeEvent e) {
        // Not needed
    }

    @Override
    public void relationMembersChanged(RelationMembersChangedEvent event) {
        schedule(event.getDataset(), List.of(event.getRelation()));
        scheduleNodes(event.getDataset());
    }

    @Override
    public void wayNodesChanged(WayNodesChangedEvent event) {
        Way way = event.getChangedWay();
        if (way != null) {
            schedule(event.getDataset(), OnewayValidationReevaluator.findAffectedPTRelations(List.of(way)));
        }
        scheduleNodes(event.getDataset());
    }

    /**
     * Has the node errors of a data set checked again. A node error depends on the nodes of the ways, the tags of
     * the ways and of the node, and the relations the node is in; the nodes that have an error are few, so they are
     * all checked.
     */
    private void scheduleNodes(DataSet ds) {
        if (ds == null || !hasNodeErrors(ds)) {
            return;
        }
        Runnable task = () -> {
            pendingNodes.add(ds);
            timer.restart();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    private static boolean hasNodeErrors(DataSet ds) {
        return MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
                .filter(layer -> layer.data == ds)
                .anyMatch(layer -> layer.validationErrors.stream().anyMatch(error -> NODE_CODES.contains(error.getCode())));
    }

    private void schedule(DataSet ds, Collection<Relation> relations) {
        if (ds == null || relations.isEmpty() || !hasErrorsToCheck(ds)) {
            return;
        }
        Runnable task = () -> {
            pending.computeIfAbsent(ds, key -> new LinkedHashSet<>()).addAll(relations);
            timer.restart();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }

    private static boolean hasErrorsToCheck(DataSet ds) {
        return MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
                .filter(layer -> layer.data == ds)
                .anyMatch(layer -> layer.validationErrors.stream()
                        .anyMatch(error -> RULES.stream().anyMatch(rule -> rule.codes().contains(error.getCode()))));
    }

    private void reevaluatePending() {
        Map<DataSet, Set<Relation>> work = new LinkedHashMap<>(pending);
        pending.clear();
        Set<DataSet> nodeWork = new LinkedHashSet<>(pendingNodes);
        pendingNodes.clear();
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            if (nodeWork.contains(layer.data) && clearResolvedNodeErrors(layer.validationErrors,
                    RouteErrorReevaluator::nodeErrors)) {
                OnewayValidationReevaluator.refreshValidatorPane(layer);
            }
        }
        for (Map.Entry<DataSet, Set<Relation>> entry : work.entrySet()) {
            for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
                if (layer.data == entry.getKey()
                        && clearResolvedErrors(layer.validationErrors, entry.getValue(), RULES)) {
                    OnewayValidationReevaluator.refreshValidatorPane(layer);
                }
            }
        }
    }

    /**
     * Whether a route can be checked now.
     *
     * @param route the route relation
     * @return false if it is deleted, incomplete or not a PT v2 route
     */
    private static boolean canCheck(Relation route) {
        return !route.isDeleted() && !route.hasIncompleteMembers() && RouteUtils.isVersionTwoPTRoute(route);
    }

    /**
     * Finds the stops of a route that no way serves now.
     *
     * @param route the route relation
     * @return the "Stop not served" errors; null if the route cannot be checked now
     */
    static Collection<TestError> unservedStops(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        PTRouteDataManager manager = new PTRouteDataManager(route);
        SegmentChecker checker = new SegmentChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performStopNotServedTest();
        return checker.getErrors();
    }

    /**
     * Finds the gaps of a route now.
     *
     * @param route the route relation
     * @return the sorting, trivial fix and stub errors; null if the route cannot be checked now
     */
    static Collection<TestError> sortingErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        RouteChecker checker = new RouteChecker(route, new PTAssistantValidatorTest());
        checker.performSortingTest();
        return checker.getErrors();
    }

    /**
     * Finds whether the stops of a route are in the order of its ways now.
     *
     * @param route the route relation
     * @return the stop order error; null if the route cannot be checked now, or its ways are not in order
     */
    static Collection<TestError> stopOrderErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        RouteChecker checker = new RouteChecker(route, test);
        checker.performSortingTest();
        return checker.areWaysInOrder() ? StopOrderChecker.check(test, route) : null;
    }

    /**
     * Finds the ways of a route that are passed against their oneway direction now.
     *
     * @param route the route relation
     * @return the direction errors; null if the route cannot be checked now
     */
    static Collection<TestError> directionErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        WayChecker checker = new WayChecker(route, new PTAssistantValidatorTest());
        checker.performDirectionTest();
        return checker.getErrors();
    }

    /**
     * Finds the errors of the first and the last stop of a route now, as the validator reports them: an end whose way
     * is not in the route is reported as that, and not also as lacking a stop_position.
     *
     * @param route the route relation
     * @return the end stop, split way and end stop way errors; null if the route cannot be checked now
     */
    static Collection<TestError> endStopErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        PTRouteDataManager manager = new PTRouteDataManager(route);
        SegmentChecker checker = new SegmentChecker(route, test);
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performFirstStopTest();
        checker.performLastStopTest();
        List<TestError> wayErrors = EndStopWayChecker.check(test, route, manager);
        List<TestError> errors = new ArrayList<>(checker.getErrors());
        errors.removeIf(e -> e.getCode() == PTAssistantValidatorTest.ERROR_CODE_END_STOP && wayErrors.stream()
            .anyMatch(w -> w.getHighlighted().stream().anyMatch(h -> e.getHighlighted().contains(h))));
        errors.addAll(wayErrors);
        return errors;
    }

    /**
     * Finds the ways of a route that do not suit its type or are under construction now.
     *
     * @param route the route relation
     * @return the road type and construction errors; null if the route cannot be checked now
     */
    static Collection<TestError> roadTypeErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        WayChecker checker = new WayChecker(route, new PTAssistantValidatorTest());
        checker.performRoadTypeTest();
        return checker.getErrors();
    }

    /**
     * Finds the wrong stretches between two stops of a route now, and the gaps outside them. The validator only looks
     * at the stretches when the route has a gap without an easy fix, so that is what is done here;
     * what it finds is not put in the collection that the validator builds its errors from.
     *
     * @param route the route relation
     * @return the stop by stop and gap errors; null if the route cannot be checked now
     */
    static Collection<TestError> stopByStopErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        PTRouteDataManager manager = new PTRouteDataManager(route);
        StopToWayAssigner assigner = new StopToWayAssigner(manager.getPTWays());
        RouteChecker routeChecker = new RouteChecker(route, test);
        routeChecker.setManager(manager);
        routeChecker.setAssigner(assigner);
        routeChecker.performSortingTest();
        if (!routeChecker.getHasGap()) {
            return List.of();
        }
        SegmentChecker checker = new SegmentChecker(route, test);
        checker.setManager(manager);
        checker.setAssigner(assigner);
        Map<TestError.Builder, PTRouteSegment> found = new LinkedHashMap<>();
        if (!routeChecker.hasGapWithFix()) {
            checker.performStopByStopTest(found);
        }
        List<TestError> errors = new ArrayList<>(routeChecker.openGapErrors(found.values()));
        for (TestError.Builder builder : found.keySet()) {
            // the validator gives these their message when its test ends; the message is not used here
            errors.add(builder.message("").build());
        }
        return errors;
    }

    /**
     * Finds the members of a route whose role does not match their tags now.
     *
     * @param route the route relation
     * @return the member role errors; null if the route cannot be checked now
     */
    static Collection<TestError> roleErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        return PTAssistantValidatorTest.memberRoleErrors(new PTAssistantValidatorTest(), route,
            new PTRouteDataManager(route));
    }

    /**
     * Finds the errors of the from and to tags, and of the first and last stop and way, as the validator reports
     * them.
     *
     * @param route the route relation
     * @return the from/to and first/last stop way errors; null if the route cannot be checked now
     */
    static Collection<TestError> fromToErrors(Relation route) {
        if (!canCheck(route)) {
            return null;
        }
        PTRouteDataManager manager = new PTRouteDataManager(route);
        RouteChecker checker = new RouteChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performFromToTagsTest();
        checker.performFirstLastWayStopTest();
        return checker.getErrors();
    }

    /**
     * Finds what a stop area lacks now.
     *
     * @param stopArea the stop area relation
     * @return the errors for no stop position and no platform; null if the relation cannot be checked now
     */
    static Collection<TestError> stopAreaErrors(Relation stopArea) {
        if (stopArea.isDeleted() || stopArea.hasIncompleteMembers() || !StopUtils.isStopArea(stopArea)
                || !PTProperties.STOP_AREA_TESTS.get()) {
            return null;
        }
        StopChecker checker = new StopChecker(stopArea, new PTAssistantValidatorTest());
        checker.performStopAreaStopPositionTest();
        checker.performStopAreaPlatformTest();
        return checker.getErrors();
    }

    /**
     * Finds the errors of a stop position or platform node now, as the validator reports them.
     *
     * @param node the node
     * @return the solitary stop position, platform in a way, no stop area and route ref errors; null if the node
     *     cannot be checked now
     */
    static Collection<TestError> nodeErrors(Node node) {
        if (node.isDeleted() || node.isIncomplete()) {
            return null;
        }
        NodeChecker checker = new NodeChecker(node, new PTAssistantValidatorTest());
        if (StopUtils.isStopPosition(node)) {
            checker.performSolitaryStopPositionTest();
            if (PTProperties.STOP_AREA_TESTS.get()) {
                checker.performNodePartOfStopAreaTest();
            }
            checker.performRouteRefMatchingTest(node);
        }
        if (node.hasTag("public_transport", "platform")) {
            checker.performPlatformPartOfWayTest();
            if (PTProperties.STOP_AREA_TESTS.get()) {
                checker.performNodePartOfStopAreaTest();
            }
            checker.performRouteRefMatchingTest(node);
        }
        return checker.getErrors();
    }

    /**
     * Removes the node errors that are gone now. An error is told by its code; the errors of a node that cannot be
     * checked now stay. Those about route_ref are replaced, as they say which lines are wrong.
     *
     * @param validationErrors the errors of the layer; changed in place
     * @param check the check of a node
     * @return whether the errors changed
     */
    static boolean clearResolvedNodeErrors(List<TestError> validationErrors,
            Function<Node, Collection<TestError>> check) {
        Map<Node, List<TestError>> byNode = new LinkedHashMap<>();
        for (TestError error : validationErrors) {
            if (NODE_CODES.contains(error.getCode()) && error.getPrimitives().size() == 1
                    && error.getPrimitives().iterator().next() instanceof Node node) {
                byNode.computeIfAbsent(node, key -> new ArrayList<>()).add(error);
            }
        }
        boolean removed = false;
        for (Map.Entry<Node, List<TestError>> entry : byNode.entrySet()) {
            Collection<TestError> found = check.apply(entry.getKey());
            if (found == null) {
                continue;
            }
            Set<Integer> stillThere = new HashSet<>();
            for (TestError error : found) {
                stillThere.add(error.getCode());
            }
            for (TestError error : entry.getValue()) {
                if (!stillThere.contains(error.getCode())) {
                    removed |= validationErrors.remove(error);
                }
            }
            removed |= replaceRouteRefErrors(validationErrors, entry.getValue(), found);
        }
        return removed;
    }

    /** Puts the route_ref errors of a node as they are now in the place of the old ones; returns whether they differ. */
    private static boolean replaceRouteRefErrors(List<TestError> validationErrors, List<TestError> old, Collection<TestError> found) {
        List<TestError> before = old.stream().filter(RouteErrorReevaluator::isAboutRouteRef).toList();
        List<TestError> now = found.stream().filter(RouteErrorReevaluator::isAboutRouteRef).toList();
        if (before.isEmpty() || now.isEmpty() || before.stream().map(TestError::getDescription).toList()
                .equals(now.stream().map(TestError::getDescription).toList())) {
            return false;
        }
        validationErrors.removeAll(before);
        validationErrors.addAll(now);
        return true;
    }

    private static boolean isAboutRouteRef(TestError error) {
        return error.getCode() == PTAssistantValidatorTest.ERROR_CODE_ROUTE_REF;
    }

    /**
     * Removes the errors of the given relations that the rules do not find any more. The errors of a relation that
     * cannot be checked now stay.
     *
     * @param validationErrors the errors of the layer; changed in place
     * @param relations the relations that changed
     * @param rules the groups of errors to check
     * @return whether an error was removed
     */
    static boolean clearResolvedErrors(List<TestError> validationErrors, Collection<Relation> relations,
            List<Rule> rules) {
        boolean removed = false;
        for (Relation relation : relations) {
            for (Rule rule : rules) {
                List<TestError> candidates = new ArrayList<>();
                for (TestError error : validationErrors) {
                    if (rule.codes().contains(error.getCode()) && error.getPrimitives().contains(relation)) {
                        candidates.add(error);
                    }
                }
                if (candidates.isEmpty()) {
                    continue;
                }
                Collection<TestError> found = rule.check().apply(relation);
                if (found == null) {
                    continue;
                }
                Set<Object> stillThere = new HashSet<>();
                for (TestError error : found) {
                    stillThere.add(rule.key().apply(error));
                }
                for (TestError error : candidates) {
                    if (!stillThere.contains(rule.key().apply(error))) {
                        removed |= validationErrors.remove(error);
                    }
                }
            }
        }
        return removed;
    }

    @Override
    public void primitivesAdded(PrimitivesAddedEvent event) {
        // Not needed
    }

    @Override
    public void primitivesRemoved(PrimitivesRemovedEvent event) {
        // Not needed
    }

    @Override
    public void tagsChanged(TagsChangedEvent event) {
        OsmPrimitive primitive = event.getPrimitive();
        if (primitive instanceof Relation relation
                && (changesKeys(event.getOriginalKeys(), relation.getKeys(), ROUTE_KEYS)
                    || changesKeys(event.getOriginalKeys(), relation.getKeys(), operatorRefKeys(event)))) {
            schedule(event.getDataset(), List.of(relation));
        } else if (primitive != null && !(primitive instanceof Relation)) {
            // the type of a road, whether it is under construction or oneway; the tags of a stop decide whether it
            // is one, and its name is compared with the from and to tags
            schedule(event.getDataset(), relationsOf(primitive));
        }
        if (primitive != null) {
            scheduleNodes(event.getDataset());
        }
    }

    /**
     * Finds the relations whose errors can depend on the tags of a way, node or area.
     *
     * @param primitive the primitive
     * @return the PT routes it is a member of, directly or through other relations, and the stop areas it is in
     */
    static Set<Relation> relationsOf(OsmPrimitive primitive) {
        Set<Relation> relations = new LinkedHashSet<>(
            OnewayValidationReevaluator.findAffectedPTRelations(List.of(primitive)));
        for (OsmPrimitive referrer : primitive.getReferrers()) {
            if (referrer instanceof Relation relation && StopUtils.isStopArea(relation)) {
                relations.add(relation);
            }
        }
        return relations;
    }

    /** The tags of a route that change which errors it has. */
    private static final Set<String> ROUTE_KEYS = Set.of("type", "route", "public_transport:version",
        "fixme:relation", "from", "to", "public_transport", "route_master", "ref", "name", "via", "roundtrip");

    /** Returns the ref:* keys of a primitive before and after a change of its tags. */
    private static Set<String> operatorRefKeys(TagsChangedEvent event) {
        Set<String> keys = new HashSet<>(event.getPrimitive().getKeys().keySet());
        if (event.getOriginalKeys() != null) {
            keys.addAll(event.getOriginalKeys().keySet());
        }
        keys.removeIf(key -> !key.startsWith("ref:"));
        return keys;
    }

    private static boolean changesKeys(Map<String, String> oldKeys, Map<String, String> newKeys, Set<String> keys) {
        for (String key : keys) {
            if (!Objects.equals(oldKeys == null ? null : oldKeys.get(key), newKeys == null ? null : newKeys.get(key))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void nodeMoved(NodeMovedEvent event) {
        // Not needed
    }

    @Override
    public void otherDatasetChange(AbstractDatasetChangedEvent event) {
        // Not needed
    }

    @Override
    public void dataChanged(DataChangedEvent event) {
        // Not needed
    }
}
