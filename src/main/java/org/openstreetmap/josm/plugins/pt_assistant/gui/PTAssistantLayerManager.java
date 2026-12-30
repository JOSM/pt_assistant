// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;

import org.openstreetmap.josm.data.osm.DataSelectionListener;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPlugin;
import org.openstreetmap.josm.plugins.pt_assistant.editor.PtRouteEditorDialog;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxLayerHelper;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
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

        ArrayList<OsmPrimitive> routes = new ArrayList<>();

        for (OsmPrimitive primitive : event.getSelection()) {
            if (primitive.getType().equals(OsmPrimitiveType.RELATION)
                    && isHighlightableRoute((Relation) primitive)) {
                routes.add(primitive);
            }
        }

        if (!routes.isEmpty()) {
            getLayer().setPrimitives(routes);
            PTAssistantPlugin.clearHighlightedRelations();
            for (OsmPrimitive primitive : routes) {
                PTAssistantPlugin.addHighlightedRelation((Relation) primitive);
            }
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
            }
        }
    }

    static boolean isHighlightableRoute(Relation relation) {
        return relation != null
            && (RouteUtils.isVersionTwoPTRoute(relation)
                || (PTProperties.INCLUDE_NON_PT_ROUTES.get() && isNonPTRoute(relation)));
    }

    private static boolean isNonPTRoute(Relation relation) {
        return RouteUtils.isBicycleRoute(relation)
                || RouteUtils.isFootRoute(relation)
                || RouteUtils.isHorseRoute(relation);
    }
}
