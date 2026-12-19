// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.openstreetmap.josm.data.osm.DataSet;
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
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;

/**
 * Removes "Stop not served" errors from the validator pane once the stop is served, so that the mapper does not have
 * to validate again to see what is left. It watches the members of PT route relations and the nodes of their ways;
 * it only ever removes errors and never adds any.
 */
public class StopNotServedReevaluator implements DataSetListener, LayerChangeListener {

    /** How long the edits of a relation have to rest before its stops are looked at again, in milliseconds. */
    static final int DELAY_MS = 400;

    /** The relations that changed, by data set. Only used on the event dispatch thread. */
    private final Map<DataSet, Set<Relation>> pending = new LinkedHashMap<>();
    private final Timer timer = new Timer(DELAY_MS, event -> reevaluatePending());

    /** Creates the listener. */
    public StopNotServedReevaluator() {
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
    }

    @Override
    public void wayNodesChanged(WayNodesChangedEvent event) {
        Way way = event.getChangedWay();
        if (way != null) {
            schedule(event.getDataset(), OnewayValidationReevaluator.findAffectedPTRelations(List.of(way)));
        }
    }

    private void schedule(DataSet ds, Collection<Relation> relations) {
        if (ds == null || relations.isEmpty() || !hasStopNotServedErrors(ds)) {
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

    private static boolean hasStopNotServedErrors(DataSet ds) {
        return MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
                .filter(layer -> layer.data == ds)
                .anyMatch(layer -> layer.validationErrors.stream()
                        .anyMatch(error -> error.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED));
    }

    private void reevaluatePending() {
        Map<DataSet, Set<Relation>> work = new LinkedHashMap<>(pending);
        pending.clear();
        for (Map.Entry<DataSet, Set<Relation>> entry : work.entrySet()) {
            for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
                if (layer.data == entry.getKey()
                        && clearServedStopErrors(layer.validationErrors, entry.getValue(),
                                StopNotServedReevaluator::unservedStops)) {
                    OnewayValidationReevaluator.refreshValidatorPane(layer);
                }
            }
        }
    }

    /**
     * Finds the stops of a route that no way serves now.
     *
     * @param route the route relation
     * @return for each stop that is not served, the primitives the error highlights (its platform and stop
     *     position); null if the route cannot be checked now, because it is incomplete or not a PT v2 route
     */
    static Set<Set<?>> unservedStops(Relation route) {
        if (route.isDeleted() || route.hasIncompleteMembers() || !RouteUtils.isVersionTwoPTRoute(route)) {
            return null;
        }
        PTRouteDataManager manager = new PTRouteDataManager(route);
        SegmentChecker checker = new SegmentChecker(route, new PTAssistantValidatorTest());
        checker.setManager(manager);
        checker.setAssigner(new StopToWayAssigner(manager.getPTWays()));
        checker.performStopNotServedTest();
        Set<Set<?>> unserved = new HashSet<>();
        for (TestError error : checker.getErrors()) {
            unserved.add(new HashSet<Object>(error.getHighlighted()));
        }
        return unserved;
    }

    /**
     * Removes the "Stop not served" errors of the given relations whose stop is served now. The errors of a
     * relation that cannot be checked now stay.
     *
     * @param validationErrors the errors of the layer; changed in place
     * @param relations the relations that changed
     * @param unserved for a relation, what {@link #unservedStops} returns for it
     * @return whether an error was removed
     */
    static boolean clearServedStopErrors(List<TestError> validationErrors, Collection<Relation> relations,
            Function<Relation, Set<? extends Set<?>>> unserved) {
        boolean removed = false;
        for (Relation relation : relations) {
            List<TestError> candidates = new ArrayList<>();
            for (TestError error : validationErrors) {
                if (error.getCode() == PTAssistantValidatorTest.ERROR_CODE_STOP_NOT_SERVED
                        && error.getPrimitives().contains(relation)) {
                    candidates.add(error);
                }
            }
            if (candidates.isEmpty()) {
                continue;
            }
            Set<? extends Set<?>> stillUnserved = unserved.apply(relation);
            if (stillUnserved == null) {
                continue;
            }
            for (TestError error : candidates) {
                if (!stillUnserved.contains(new HashSet<Object>(error.getHighlighted()))) {
                    removed |= validationErrors.remove(error);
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
        // Not needed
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
