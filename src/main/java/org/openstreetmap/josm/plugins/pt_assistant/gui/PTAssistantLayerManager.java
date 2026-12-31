// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.List;

import org.openstreetmap.josm.data.osm.DataSelectionListener;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.plugins.pt_assistant.editor.PtRouteEditorDialog;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxLayerHelper;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * PT assistant layer manager.
 */
public class PTAssistantLayerManager
    implements DataSelectionListener, PropertyChangeListener {

    public static final PTAssistantLayerManager PTLM = new PTAssistantLayerManager();
    private PTAssistantLayer layer;

    public PTAssistantLayer getLayer() {
        if (layer == null) {
            layer = new PTAssistantLayer();
        }
        return layer;
    }

    public void resetLayer() {
        layer = null;
    }

    /**
     * Listens to a selection change
     */
    @Override
    public void selectionChanged(SelectionChangeEvent event) {

        List<Relation> relations = event.getSelection().stream()
            .filter(Relation.class::isInstance).map(Relation.class::cast).toList();
        showSelected(relations);
        if (relations.stream().anyMatch(PTAssistantLayerManager::hasToAsk)) {
            NonPTRoutesInLayer.ask(MainApplication.getMainFrame(), () -> showSelected(relations));
        }
    }

    private void showSelected(List<Relation> relations) {
        List<OsmPrimitive> routes = relations.stream().filter(PTAssistantLayerManager::isHighlightableRoute)
            .map(OsmPrimitive.class::cast).toList();
        if (!routes.isEmpty()) {
            getLayer().setPrimitives(routes);
        }
    }

    /**
     * Listens to a focus change, sets the primitives attribute to the route
     * relation in the top Relation Editor and repaints the map. Shows the GPX track of that relation
     */
    @Override
    public void propertyChange(PropertyChangeEvent evt) {

        if (!"focusedWindow".equals(evt.getPropertyName())) {
            return;
        }
        if (evt.getNewValue() instanceof PtRouteEditorDialog editor) {
            GtfsGpxLayerHelper.showForFocusedEditor(editor.getRelation());
        } else if (evt.getNewValue() instanceof GenericRelationEditor editor) {
            Relation relation = editor.getRelation();
            GtfsGpxLayerHelper.showForFocusedEditor(relation);

            if (isHighlightableRoute(relation)) {
                getLayer().repaint(relation);
            } else if (hasToAsk(relation)) {
                NonPTRoutesInLayer.ask(editor, () -> getLayer().repaint(relation));
            }
        }
    }

    static boolean isHighlightableRoute(Relation relation) {
        return relation != null
            && (RouteUtils.isVersionTwoPTRoute(relation)
                || (NonPTRoutesInLayer.known() == NonPTRoutesInLayer.Choice.SHOW && RouteUtils.isBicycleFootOrHorseRoute(relation)));
    }

    private static boolean hasToAsk(Relation relation) {
        return NonPTRoutesInLayer.known() == NonPTRoutesInLayer.Choice.ASK && RouteUtils.isBicycleFootOrHorseRoute(relation);
    }
}
