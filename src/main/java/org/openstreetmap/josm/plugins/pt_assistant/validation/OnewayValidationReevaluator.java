// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.osm.DataSet;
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
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.dialogs.ValidatorDialog;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Listens for oneway-related tag edits on ways and reevaluates PT direction
 * validation errors in the validator pane for all affected PT route relations.
 */
public class OnewayValidationReevaluator implements DataSetListener, LayerChangeListener {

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
    public void tagsChanged(TagsChangedEvent event) {
        if (event == null || !(event.getPrimitive() instanceof Way way)) {
            return;
        }
        if (!hasRelevantOnewayTagChange(event.getOriginalKeys(), way.getKeys())) {
            return;
        }
        Set<Relation> affected = findAffectedPTRelations(List.of(way));
        if (affected.isEmpty()) {
            return;
        }
        DataSet ds = event.getDataset();
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            if (layer.data == ds && reevaluateDirectionErrors(layer.validationErrors, affected)) {
                refreshValidatorPane(layer);
            }
        }
    }

    static boolean hasRelevantOnewayTagChange(Map<String, String> oldKeys, Map<String, String> newKeys) {
        Set<String> allKeys = new HashSet<>();
        if (oldKeys != null) {
            allKeys.addAll(oldKeys.keySet());
        }
        if (newKeys != null) {
            allKeys.addAll(newKeys.keySet());
        }
        for (String key : allKeys) {
            if (isRelevantOnewayTagKey(key)) {
                String oldVal = oldKeys != null ? oldKeys.get(key) : null;
                String newVal = newKeys != null ? newKeys.get(key) : null;
                if (!Objects.equals(oldVal, newVal)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isRelevantOnewayTagKey(String key) {
        if (key == null) {
            return false;
        }
        return "oneway".equals(key)
            || key.startsWith("oneway:")
            || "busway".equals(key)
            || key.startsWith("busway:")
            || "junction".equals(key)
            || "highway".equals(key)
            || "trolley_wire".equals(key)
            || "psv".equals(key)
            || "bus".equals(key)
            || "trolleybus".equals(key)
            || "tram".equals(key);
    }

    static Set<Relation> findAffectedPTRelations(Collection<? extends OsmPrimitive> ways) {
        Set<Relation> result = new LinkedHashSet<>();
        if (ways == null || ways.isEmpty()) {
            return result;
        }
        Set<OsmPrimitive> visited = new HashSet<>();
        for (OsmPrimitive way : ways) {
            if (way != null) {
                collectParentPTRelations(way, visited, result);
            }
        }
        return result;
    }

    private static void collectParentPTRelations(
            OsmPrimitive primitive, Set<OsmPrimitive> visited, Set<Relation> result) {
        for (OsmPrimitive referrer : primitive.getReferrers()) {
            if (referrer instanceof Relation rel && visited.add(rel)) {
                if (RouteUtils.isPTRoute(rel) && !rel.isDeleted() && !rel.hasIncompleteMembers()) {
                    result.add(rel);
                }
                collectParentPTRelations(rel, visited, result);
            }
        }
    }

    static boolean reevaluateDirectionErrors(List<TestError> validationErrors, Set<Relation> affectedRelations) {
        if (validationErrors == null || validationErrors.isEmpty()
                || affectedRelations == null || affectedRelations.isEmpty()) {
            return false;
        }
        boolean removed = validationErrors.removeIf(error ->
                error.getCode() == PTAssistantValidatorTest.ERROR_CODE_DIRECTION
                && error.getPrimitives().stream().anyMatch(affectedRelations::contains));

        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        List<TestError> replacementErrors = new ArrayList<>();
        for (Relation rel : affectedRelations) {
            if (rel.isDeleted() || rel.hasIncompleteMembers()) {
                continue;
            }
            WayChecker checker = new WayChecker(rel, test);
            checker.performDirectionTest();
            for (TestError err : checker.getErrors()) {
                if (err.getCode() == PTAssistantValidatorTest.ERROR_CODE_DIRECTION) {
                    replacementErrors.add(err);
                }
            }
        }
        validationErrors.addAll(replacementErrors);
        return removed || !replacementErrors.isEmpty();
    }

    static void refreshValidatorPane(OsmDataLayer layer) {
        Runnable task = () -> {
            MapFrame map = MainApplication.getMap();
            if (map != null && map.validatorDialog != null && map.validatorDialog.tree != null) {
                map.validatorDialog.tree.setErrors(new ArrayList<>(layer.validationErrors));
            }
            ValidatorDialog.invalidateValidatorLayers();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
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
    public void nodeMoved(NodeMovedEvent event) {
        // Not needed
    }

    @Override
    public void wayNodesChanged(WayNodesChangedEvent event) {
        // Not needed
    }

    @Override
    public void relationMembersChanged(RelationMembersChangedEvent event) {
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
