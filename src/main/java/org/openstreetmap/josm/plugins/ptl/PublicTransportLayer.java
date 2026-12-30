// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.ptl;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.Icon;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.data.osm.visitor.paint.StyledMapRenderer;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.mappaint.Cascade;
import org.openstreetmap.josm.gui.mappaint.Environment;
import org.openstreetmap.josm.gui.mappaint.MultiCascade;
import org.openstreetmap.josm.gui.mappaint.StyleKeys;
import org.openstreetmap.josm.gui.mappaint.styleelement.TextLabel;
import org.openstreetmap.josm.gui.mappaint.styleelement.placement.OnLineStrategy;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.ColorHelper;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.MultiMap;
import org.openstreetmap.josm.tools.Pair;

/**
 * Public transport layer.
 */
public class PublicTransportLayer extends Layer {
    private static final ImageProvider ICON = new ImageProvider("presets/misc", "route");
    private boolean doDrawArrows = true;
    private boolean doDrawRefLabels = true;
    private boolean geographicBusRoutes = true;
    private WeakReference<DataSet> cachedDataSet = new WeakReference<>(null);
    private final AtomicLong datasetVersion = new AtomicLong();
    private final DataSetListenerAdapter datasetListener = new DataSetListenerAdapter(
            event -> datasetVersion.incrementAndGet());
    private long cachedVersion = -1;
    private boolean cachedIncludeNonPt;
    private Set<Long> cachedSelectionIds = Collections.emptySet();
    private WeakReference<ComposedBusRoutes> cachedModel = new WeakReference<>(null);

    public PublicTransportLayer() {
        super(tr("Public transport routes"));
    }

    private synchronized void clearCache() {
        DataSet previous = cachedDataSet.get();
        if (previous != null) {
            previous.removeDataSetListener(datasetListener);
        }
        cachedDataSet = new WeakReference<>(null);
        cachedVersion = -1;
        cachedSelectionIds = Collections.emptySet();
        cachedModel = new WeakReference<>(null);
    }

    private static boolean selectionMatches(Set<Long> cachedIds, Collection<Relation> selectedRelations) {
        if (selectedRelations == null || selectedRelations.isEmpty()) {
            return cachedIds.isEmpty();
        }
        if (selectedRelations instanceof Set) {
            if (cachedIds.size() != selectedRelations.size()) {
                return false;
            }
            for (Relation relation : selectedRelations) {
                if (relation == null || !cachedIds.contains(relation.getUniqueId())) {
                    return false;
                }
            }
            return true;
        }
        Set<Long> seenIds = new HashSet<>();
        for (Relation relation : selectedRelations) {
            if (relation != null) {
                long id = relation.getUniqueId();
                if (!cachedIds.contains(id)) {
                    return false;
                }
                seenIds.add(id);
            }
        }
        return seenIds.size() == cachedIds.size();
    }

    synchronized ComposedBusRoutes cachedRoutes(DataSet data, Collection<Relation> selectedRelations) {
        boolean includeNonPt = PTProperties.INCLUDE_NON_PT_ROUTES.get();
        if (cachedDataSet.get() != data) {
            clearCache();
            if (data != null) {
                data.addDataSetListener(datasetListener);
                cachedDataSet = new WeakReference<>(data);
            }
        }
        long currentVersion = datasetVersion.get();
        ComposedBusRoutes model = cachedModel.get();
        if (model == null || currentVersion != cachedVersion || cachedIncludeNonPt != includeNonPt
                || !selectionMatches(cachedSelectionIds, selectedRelations)) {
            Collection<Relation> relations = selectedRelations == null ? Collections.emptyList() : selectedRelations;
            model = ComposedBusRoutes.buildForPainting(relations, includeNonPt);
            Set<Long> selectionIds;
            if (relations.isEmpty()) {
                selectionIds = Collections.emptySet();
            } else {
                selectionIds = new HashSet<>();
                for (Relation relation : relations) {
                    if (relation != null) {
                        selectionIds.add(relation.getUniqueId());
                    }
                }
            }
            cachedModel = new WeakReference<>(model);
            cachedVersion = currentVersion;
            cachedIncludeNonPt = includeNonPt;
            cachedSelectionIds = selectionIds.isEmpty() ? Collections.emptySet() : selectionIds;
        }
        return model;
    }

    @Override
    public void paint(Graphics2D g, MapView mv, Bounds box) {
        if (mv == null || mv.getLayerManager().getEditLayer() == null) {
            clearCache();
            return;
        }
        final DataSet data = mv.getLayerManager().getEditLayer().data;
        if (data.selectionEmpty()) {
            return;
        }
        final StyledMapRenderer renderer = new StyledMapRenderer(g, mv, false);
        renderer.getSettings(false);

        final Collection<Relation> selectedRelations = data.getSelectedRelations();
        if (geographicBusRoutes) {
            BusRoutePainter.paint(g, mv::getPoint2D, new Rectangle(mv.getSize()),
                    cachedRoutes(data, selectedRelations), doDrawArrows, doDrawRefLabels);
        }
        final MultiMap<Pair<Node, Node>, String> segmentRefs = new MultiMap<>();
        final boolean includeNonPt = PTProperties.INCLUDE_NON_PT_ROUTES.get();
        for (final Relation relation : selectedRelations) {
            if (geographicBusRoutes && relation.hasTag("type", "route")
                    && (RouteUtils.isBusRoute(relation)
                            || (includeNonPt && relation.hasTag("route", "bicycle", "foot", "horse")))) {
                continue;
            }
            if (relation.isIncomplete() || relation.hasIncompleteMembers()
                    || !relation.hasTag("type", "route") || !relation.hasTag("public_transport:version", "2")) {
                continue;
            }

            final Way way = new Way();
            Node previousNode = null;
            for (final RelationMember member : relation.getMembers()) {
                if (OsmPrimitiveType.NODE.equals(member.getType()) && "stop".equals(member.getRole())) {
                    way.addNode(member.getNode());
                    if (previousNode != null) {
                        segmentRefs.put(Pair.create(previousNode, member.getNode()), relation.get("ref"));
                    }
                    previousNode = member.getNode();
                }
            }

            Color color = Color.GREEN;
            try {
                color = ColorHelper.html2color(relation.get("colour"));
            } catch (RuntimeException ignore) {
                Logging.trace(ignore);
            }
            renderer.drawWay(way, color, new BasicStroke(1), null, null, 0, doDrawArrows, false, false, false);
        }

        if (doDrawRefLabels) {
            drawRefLabels(renderer, segmentRefs);
        }
    }

    protected void drawRefLabels(StyledMapRenderer renderer, MultiMap<Pair<Node, Node>, String> segmentRefs) {
        Environment env = new Environment();
        env.mc = new MultiCascade();
        Cascade c = env.mc.getOrCreateCascade("default");
        c.put(StyleKeys.FONT_FAMILY, "SansSerif");
        c.put(StyleKeys.FONT_SIZE, 16);

        for (Pair<Node, Node> nodePair : segmentRefs.keySet()) {
            final String label = String.join(", ", new TreeSet<>(segmentRefs.get(nodePair)));
            c.put(StyleKeys.TEXT, label);
            final TextLabel text = TextLabel.create(env, ColorPalette.REF_LABEL_COLOR, false);
            final Way way = new Way();
            way.addNode(nodePair.a);
            way.addNode(nodePair.b);
            renderer.drawText(way, text, OnLineStrategy.INSTANCE);
        }
    }

    @Override
    public Icon getIcon() {
        return ICON.setMaxSize(ImageProvider.ImageSizes.LAYER).get();
    }

    @Override
    public String getToolTipText() {
        return "";
    }

    @Override
    public void mergeFrom(Layer from) {
    }

    @Override
    public boolean isMergable(Layer other) {
        return false;
    }

    @Override
    public void visitBoundingBox(BoundingXYVisitor v) {
    }

    @Override
    public Object getInfoComponent() {
        return null;
    }

    @Override
    public synchronized void destroy() {
        clearCache();
        super.destroy();
    }

    @Override
    public Action[] getMenuEntries() {
        return new Action[]{
                new AbstractAction(tr("Toggle geographic bus routes")) {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        geographicBusRoutes = !geographicBusRoutes;
                        MainApplication.getMap().repaint();
                    }
                },
                new AbstractAction(tr("Toggle direction arrows")) {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        doDrawArrows = !doDrawArrows;
                        MainApplication.getMap().repaint();
                    }
                },
                new AbstractAction(tr("Toggle reference labels")) {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        doDrawRefLabels = !doDrawRefLabels;
                        MainApplication.getMap().repaint();
                    }
                }
        };
    }

    public static class AddLayerAction extends JosmAction {
        public AddLayerAction() {
            super(tr("Visualize public transport routes"), ICON,
                    tr("Displays the paths and stops of selected public transport routes"),
                    null, false, "pt_assistant/visualizeroutes", false);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            MainApplication.getLayerManager().addLayer(new PublicTransportLayer());
        }
    }
}

