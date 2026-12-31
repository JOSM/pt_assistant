// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.swing.Action;
import javax.swing.Icon;

import org.openstreetmap.josm.actions.RenameLayerAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.dialogs.LayerListPopup;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent;
import org.openstreetmap.josm.gui.layer.LayerPositionStrategy;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxLayerHelper;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Layer that visualizes the routes in a more convenient way
 *
 * @author darya
 *
 */
public final class PTAssistantLayer extends Layer implements LayerChangeListener {

    private List<OsmPrimitive> primitives = new ArrayList<>();
    private PTAssistantPaintVisitor paintVisitor;
    public String modeOfTravel = null;

    public PTAssistantLayer() {
        super(I18n.tr("pt_assistant layer"));
        MainApplication.getLayerManager().addLayerChangeListener(this);
        MainApplication.getLayerManager().addLayer(this);
    }

    /**
     * Clears all primitives (routes) from being displayed.
     */
    public void clear() {
        this.primitives.clear();
    }

    public void setPrimitives(List<OsmPrimitive> newPrimitives) {
        primitives = new ArrayList<>(newPrimitives);
        focused = null;
        invalidate();
    }

    /** Returns whether this route is drawn. */
    boolean shows(Relation relation) {
        return primitives.contains(relation);
    }

    /** The relation that has the focus in the relation editor, when it was the last thing to choose what is drawn. */
    private Relation focused;

    /**
     * Tells whether the route is selected or has the focus in the relation editor.
     *
     * @param relation a route that is drawn
     * @return whether it is selected, or has the focus in the relation editor: it gets an extra halo
     */
    public boolean isFocused(Relation relation) {
        return relation != null && (relation.isSelected() || relation == focused);
    }

    @Override
    public void paint(final Graphics2D g, final MapView mv, Bounds bounds) {
        GtfsGpxLayerHelper.paintHighlightedGpx(g, mv, primitives);

        paintVisitor = new PTAssistantPaintVisitor(g, mv);

        paintVisitor.visitPrimitives(primitives);
    }

    @Override
    public Icon getIcon() {
        return ImageProvider.get("layer", "osmdata_small");
    }

    @Override
    public Object getInfoComponent() {
        return getToolTipText();
    }

    @Override
    public Action[] getMenuEntries() {
        return new Action[] {LayerListDialog.getInstance().createShowHideLayerAction(),
                LayerListDialog.getInstance().createDeleteLayerAction(), SeparatorLayerAction.INSTANCE,
                new RenameLayerAction(null, this), SeparatorLayerAction.INSTANCE, new LayerListPopup.InfoAction(this) };
    }

    @Override
    public String getToolTipText() {
        return getName();
    }

    @Override
    public boolean isMergable(Layer arg0) {
        return false;
    }

    @Override
    public void mergeFrom(Layer arg0) {
        // do nothing

    }

    @Override
    public void visitBoundingBox(BoundingXYVisitor arg0) {
        // do nothing

    }

    @Override
    public LayerPositionStrategy getDefaultLayerPosition() {
        return LayerPositionStrategy.IN_FRONT;
    }

    /**
     * Repaints the layer in cases when there was no selection change
     *
     * @param relation
     *            relation
     */
    public void repaint(Relation relation) {
        // Fixes run on a worker thread while the UI thread holds the data set's write lock (JOSM's fix task does):
        // painting reads the data set, so it has to be done by the UI thread or it waits for that lock forever.
        GuiHelper.runInEDT(() -> repaintNow(relation));
    }

    private void repaintNow(Relation relation) {
        primitives.clear();
        primitives.add(relation);
        focused = relation;
        if (!MainApplication.getLayerManager().containsLayer(this)) {
            MainApplication.getLayerManager().addLayer(this);
        }

        if (paintVisitor == null) {
            MapView mv = MainApplication.getMap().mapView;
            paintVisitor = new PTAssistantPaintVisitor(mv.getGraphics(), mv);
        }

        paintVisitor.visitPrimitives(primitives);

        MainApplication.getMap().mapView.repaint();
        setModeOfTravel(relation);
    }

    private void setModeOfTravel(Relation relation) {
        if (relation.hasKey("route"))
            modeOfTravel = relation.get("route");
    }

    public String getModeOfTravel() {
        return modeOfTravel;
    }

    @Override
    public void layerAdded(LayerAddEvent arg0) {
        // do nothing
    }

    @Override
    public void layerOrderChanged(LayerOrderChangeEvent arg0) {
        // do nothing

    }

    @Override
    public void layerRemoving(LayerRemoveEvent event) {

        if (event.getRemovedLayer() instanceof OsmDataLayer) {
            primitives.clear();
            MainApplication.getMap().mapView.repaint();
        }

        if (event.getRemovedLayer() instanceof OsmDataLayer
                && event.getSource().getLayersOfType(OsmDataLayer.class).isEmpty())
            event.scheduleRemoval(Collections.singleton(this));

        if (event.getRemovedLayer() == this) {
            PTAssistantLayerManager.PTLM.resetLayer();
        }
    }

    @Override
    public synchronized void destroy() {
        MainApplication.getLayerManager().removeLayerChangeListener(this);
        super.destroy();
    }
}
