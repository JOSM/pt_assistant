// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;

import org.openstreetmap.josm.actions.RenameLayerAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxConstants;
import org.openstreetmap.josm.data.gpx.IGpxTrack;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.dialogs.LayerListPopup;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTIcons;

/** A read-only reference to selected variants of one GTFS line. */
public final class GtfsReferenceLayer extends Layer {
    private static final String TRACK_REFERENCE_PREFIX = "pt_assistant:gtfs-reference:";
    private static final Color STOP_COLOR = new Color(28, 132, 167);
    private static final Color LABEL_BACKGROUND = new Color(255, 255, 255, 230);
    private volatile GtfsReferenceSnapshot snapshot;
    private volatile Map<GtfsStop, String> stopOrders;
    private volatile boolean showStopNames;
    private volatile boolean showStopOrder;

    public GtfsReferenceLayer(GtfsReferenceSnapshot snapshot) {
        super(tr("GTFS — {0}", snapshot.line().getDisplayLabel()));
        this.snapshot = snapshot;
        this.stopOrders = stopOrders(snapshot);
    }

    public GtfsReferenceSnapshot snapshot() {
        return snapshot;
    }

    /** Replace the captured selection on the EDT while keeping the layer name and position. */
    public void replaceSnapshot(GtfsReferenceSnapshot updated) {
        snapshot = Objects.requireNonNull(updated);
        stopOrders = stopOrders(updated);
        invalidate();
    }

    boolean isShowingStopNames() {
        return showStopNames;
    }

    boolean isShowingStopOrder() {
        return showStopOrder;
    }

    void setShowStopNames(boolean show) {
        showStopNames = show;
        invalidate();
    }

    void setShowStopOrder(boolean show) {
        showStopOrder = show;
        invalidate();
    }

    /** Locate the current GPX layer by track identity, independently of its display name. */
    public GpxLayer findGpxLayer(Entry entry) {
        GtfsReferenceSnapshot data = snapshot;
        String reference = trackReference(data.feedId(), entry.variant());
        List<GpxLayer> layers = MainApplication.getLayerManager().getLayersOfType(GpxLayer.class);
        GpxLayer linked = layers.stream()
            .filter(layer -> layer.data.getTracks().stream()
                .anyMatch(track -> reference.equals(track.getString(GpxConstants.GPX_DESC))))
            .findFirst().orElse(null);
        if (linked != null || entry.shape().size() < 2) {
            return linked;
        }

        String trackName = GtfsGpxBuilder.buildLayerName(entry.route(), entry.variant(), data.stops());
        List<GpxLayer> legacyMatches = layers.stream()
            .filter(layer -> layer.data.getTracks().stream()
                .anyMatch(track -> matchesLegacyTrack(track, trackName, entry.shape())))
            .limit(2).toList();
        return legacyMatches.size() == 1 ? legacyMatches.get(0) : null;
    }

    private static boolean matchesLegacyTrack(IGpxTrack track, String name, List<GtfsShapePoint> shape) {
        if (!name.equals(track.getString(GpxConstants.GPX_NAME))
            || track.getString(GpxConstants.GPX_DESC) != null || track.getSegments().size() != 1) {
            return false;
        }
        var points = track.getSegments().iterator().next().getWayPoints();
        if (points.size() != shape.size()) {
            return false;
        }
        var expected = shape.iterator();
        for (WayPoint point : points) {
            GtfsShapePoint shapePoint = expected.next();
            if (LatLon.roundToOsmPrecision(point.lat()) != LatLon.roundToOsmPrecision(shapePoint.getLat())
                || LatLon.roundToOsmPrecision(point.lon()) != LatLon.roundToOsmPrecision(shapePoint.getLon())) {
                return false;
            }
        }
        return true;
    }

    /** Open the existing GPX layer, or recreate it from the saved shape. Call on the EDT. */
    public GpxLayer openGpxLayer(Entry entry) {
        GpxLayer layer = findGpxLayer(entry);
        if (layer == null && entry.shape().size() >= 2) {
            GtfsReferenceSnapshot data = snapshot;
            layer = buildGpxLayer(data.feedId(), data.profile(), entry.route(), entry.variant(), entry.shape(),
                data.stops(), entry.serviceSummary());
            MainApplication.getLayerManager().addLayer(layer, false);
        }
        if (layer != null) {
            layer.setVisible(true);
            GtfsGpxLayerHelper.selectGpxLayer(layer);
        }
        return layer;
    }

    /** Build the normal GPX layer with a persistent reference in its track metadata. */
    public static GpxLayer buildGpxLayer(String feedId, GtfsOperatorProfile profile, GtfsRoute route,
        GtfsVariant variant, List<GtfsShapePoint> points, Map<String, GtfsStop> stops, String comment) {
        GpxLayer layer = GtfsGpxBuilder.buildGpxLayer(route, variant, points, stops, comment);
        GtfsGpxBuilder.setFeed(layer.data, profile);
        String reference = trackReference(feedId, variant);
        for (var track : layer.data.getTracks()) {
            track.put(GpxConstants.GPX_DESC, reference);
        }
        return layer;
    }

    private static String trackReference(String feedId, GtfsVariant variant) {
        StringBuilder key = new StringBuilder();
        appendKeyPart(key, feedId);
        appendKeyPart(key, variant.getRouteId());
        appendKeyPart(key, variant.getShapeId());
        variant.getStopIds().forEach(id -> appendKeyPart(key, id));
        return TRACK_REFERENCE_PREFIX + UUID.nameUUIDFromBytes(key.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void appendKeyPart(StringBuilder key, String part) {
        key.append(part.length()).append(':').append(part);
    }

    @Override
    public void paint(Graphics2D graphics, MapView mapView, Bounds bounds) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            boolean showLabels = showStopNames || showStopOrder;
            List<Rectangle> occupied = showLabels ? new ArrayList<>() : List.of();
            List<MapLabel> labels = showLabels ? new ArrayList<>() : List.of();
            for (GtfsStop stop : stopOrders.keySet()) {
                if (stop.hasValidCoords()) {
                    LatLon location = new LatLon(stop.getLat(), stop.getLon());
                    if (bounds.contains(location)) {
                        Point point = mapView.getPoint(location);
                        g.setColor(Color.WHITE);
                        g.fillOval(point.x - 4, point.y - 4, 8, 8);
                        g.setColor(STOP_COLOR);
                        g.fillOval(point.x - 3, point.y - 3, 6, 6);
                        if (showLabels) {
                            occupied.add(new Rectangle(point.x - 4, point.y - 4, 8, 8));
                            String label = stopLabel(stop);
                            if (!label.isBlank()) {
                                labels.add(new MapLabel(point, label));
                            }
                        }
                    }
                }
            }
            if (showLabels) {
                Rectangle viewport = new Rectangle(mapView.getWidth(), mapView.getHeight());
                for (MapLabel label : labels) {
                    paintStopLabel(g, viewport, occupied, label.point(), label.text());
                }
            }
        } finally {
            g.dispose();
        }
    }

    private static Map<GtfsStop, String> stopOrders(GtfsReferenceSnapshot snapshot) {
        Map<String, Set<Integer>> positions = new HashMap<>();
        for (Entry entry : snapshot.entries()) {
            List<String> stops = entry.variant().getStopIds();
            for (int i = 0; i < stops.size(); i++) {
                positions.computeIfAbsent(stops.get(i), key -> new TreeSet<>()).add(i + 1);
            }
        }
        Map<GtfsStop, String> labels = new LinkedHashMap<>();
        snapshot.stops().values().stream().sorted(Comparator.comparing(GtfsStop::getStopId)).forEach(stop ->
            labels.put(stop, positions.getOrDefault(stop.getStopId(), Set.of()).stream()
                .map(String::valueOf).collect(Collectors.joining(", "))));
        return Collections.unmodifiableMap(labels);
    }

    String stopLabel(GtfsStop stop) {
        String order = stopOrders.getOrDefault(stop, "");
        String name = showStopNames ? stop.getRawStopName() : "";
        if (!showStopOrder || order.isEmpty()) {
            return name;
        }
        return name.isBlank() ? order : order + " · " + name;
    }

    private static void paintStopLabel(Graphics2D g, Rectangle viewport, List<Rectangle> occupied, Point point,
            String label) {
        FontMetrics font = g.getFontMetrics();
        int width = font.stringWidth(label) + 6;
        int height = font.getHeight() + 2;
        Rectangle box = new Rectangle(point.x + 6, point.y - height / 2, width, height);
        if (!fitsLabel(box, viewport, occupied)) {
            box.x = point.x - width - 6;
            if (!fitsLabel(box, viewport, occupied)) {
                return;
            }
        }
        g.setColor(LABEL_BACKGROUND);
        g.fillRoundRect(box.x, box.y, width, height, 4, 4);
        g.setColor(Color.BLACK);
        g.drawString(label, box.x + 3, box.y + font.getAscent() + 1);
        occupied.add(box);
    }

    private static boolean fitsLabel(Rectangle box, Rectangle viewport, List<Rectangle> occupied) {
        return viewport.contains(box) && occupied.stream().noneMatch(box::intersects);
    }

    private record MapLabel(Point point, String text) {
    }

    @Override
    public Icon getIcon() {
        return PTIcons.BUS.get();
    }

    @Override
    public String getToolTipText() {
        int count = snapshot.entries().size();
        return trn("{0} GTFS variant", "{0} GTFS variants", count, count);
    }

    @Override
    public boolean isMergable(Layer other) {
        return false;
    }

    @Override
    public void mergeFrom(Layer other) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void visitBoundingBox(BoundingXYVisitor visitor) {
        GtfsReferenceSnapshot data = snapshot;
        for (GtfsStop stop : data.stops().values()) {
            if (stop.hasValidCoords()) {
                visitor.visit(new LatLon(stop.getLat(), stop.getLon()));
            }
        }
        for (Entry entry : data.entries()) {
            for (GtfsShapePoint point : entry.shape()) {
                visitor.visit(new LatLon(point.getLat(), point.getLon()));
            }
        }
    }

    @Override
    public boolean isInfoResizable() {
        return true;
    }

    @Override
    public Object getInfoComponent() {
        GtfsReferenceSnapshot data = snapshot;
        JList<Entry> entries = new JList<>(data.entries().toArray(Entry[]::new));
        entries.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        entries.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(JList<?> list, Object value,
                int index, boolean selected, boolean hasFocus) {
                Entry entry = (Entry) value;
                String name = GtfsGpxBuilder.buildLayerName(entry.route(), entry.variant(), data.stops());
                putClientProperty("html.disable", true);
                return super.getListCellRendererComponent(list, name, index, selected, hasFocus);
            }
        });

        JTextArea details = new JTextArea();
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        JButton gpx = new JButton(new AbstractAction(tr("Show GPX layer")) {
            @Override
            public void actionPerformed(ActionEvent event) {
                openGpxLayer(entries.getSelectedValue());
            }
        });
        entries.addListSelectionListener(event -> {
            Entry entry = entries.getSelectedValue();
            details.setText(describe(data, entry));
            details.setCaretPosition(0);
            gpx.setEnabled(entry != null && (entry.shape().size() >= 2 || findGpxLayer(entry) != null));
        });
        if (data.entries().isEmpty()) {
            details.setText(describe(data, null));
            gpx.setEnabled(false);
        } else {
            entries.setSelectedIndex(0);
        }

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(entries), new JScrollPane(details));
        split.setResizeWeight(0.30);
        split.setPreferredSize(new Dimension(560, 390));
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.add(split);
        panel.add(gpx, BorderLayout.SOUTH);
        return panel;
    }

    private static String describe(GtfsReferenceSnapshot data, Entry entry) {
        StringBuilder text = new StringBuilder(tr("Feed: {0}", data.feedSource()))
            .append('\n').append(tr("Operator profile: {0}", data.profile().getName()))
            .append('\n').append(tr("Line: {0}", data.line().getLineId()));
        if (entry == null) {
            return text.toString();
        }
        text.append('\n').append(tr("GTFS route: {0}", entry.variant().getRouteId()));
        if (!entry.variant().getShapeId().isEmpty()) {
            text.append('\n').append(tr("GTFS shape: {0}", entry.variant().getShapeId()));
        }
        if (!entry.serviceSummary().isBlank()) {
            text.append('\n').append(entry.serviceSummary());
        }
        text.append("\n\n").append(tr("Stops in travel order"));
        for (String id : entry.variant().getStopIds()) {
            GtfsStop stop = data.stops().get(id);
            text.append('\n').append(stop == null ? id : stop.getStopName() + " (" + id + ")");
        }
        if (!entry.tripIds().isEmpty()) {
            text.append("\n\n").append(tr("Trip IDs")).append('\n').append(String.join(", ", entry.tripIds()));
        }
        return text.toString();
    }

    @Override
    public Action[] getMenuEntries() {
        LayerListDialog layers = LayerListDialog.getInstance();
        return new Action[] {
            layers.createShowHideLayerAction(), layers.createDeleteLayerAction(), new RenameLayerAction(null, this),
            SeparatorLayerAction.INSTANCE,
            new StopLabelAction(tr("Show GTFS stop names"), this::isShowingStopNames, this::setShowStopNames),
            new StopLabelAction(tr("Show GTFS stop order"), this::isShowingStopOrder, this::setShowStopOrder),
            SeparatorLayerAction.INSTANCE,
            new LayerListPopup.InfoAction(this)
        };
    }

    private static final class StopLabelAction extends AbstractAction implements LayerAction {
        private final BooleanSupplier isShown;
        private final Consumer<Boolean> setShown;

        StopLabelAction(String name, BooleanSupplier isShown, Consumer<Boolean> setShown) {
            super(name);
            this.isShown = isShown;
            this.setShown = setShown;
            putValue(SELECTED_KEY, isShown.getAsBoolean());
        }

        @Override
        public void actionPerformed(ActionEvent event) {
            boolean shown = !isShown.getAsBoolean();
            setShown.accept(shown);
            putValue(SELECTED_KEY, shown);
        }

        @Override
        public boolean supportLayers(List<Layer> layers) {
            return layers.size() == 1;
        }

        @Override
        public Component createMenuComponent() {
            return new JCheckBoxMenuItem(this);
        }
    }
}
