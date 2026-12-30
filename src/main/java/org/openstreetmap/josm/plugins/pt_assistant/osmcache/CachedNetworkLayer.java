// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.Icon;
import javax.swing.Timer;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.actions.RenameLayerAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.dialogs.LayerListPopup;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbInstaller;
import org.openstreetmap.josm.plugins.pt_assistant.gui.SpiderOffsetCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.gui.SpiderOffsetCalculator.OffsetPoint;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedNetwork.CachedWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTIcons;
import org.openstreetmap.josm.tools.Logging;

/**
 * A read-only map layer drawing the lines of every route path in the OSM cache, one lane per line as in the spider
 * view, also where no data is loaded. Ways that a data layer has loaded are left to that layer. The ways in view are
 * read from the cache after each pan or zoom; hovering shows a way's lines, double-clicking one downloads it.
 */
public final class CachedNetworkLayer extends Layer {

    /** Above this many ways in view nothing is drawn: zoom in. */
    static final int MAX_WAYS = 20_000;
    private static final double LANE_SPACING_PX = 4;
    private static final float LANE_WIDTH_PX = 3f;
    private static final double HIT_PX = 6;

    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pt_assistant cached network");
        t.setDaemon(true);
        return t;
    });

    record Loaded(Bounds bounds, List<CachedWay> ways, boolean tooMany) {
    }

    /** A lane centre line as last painted, for hovering and double-clicking. */
    private record Drawn(CachedWay way, List<Point2D> points) {
    }

    private volatile Loaded loaded;
    private volatile Bounds wanted;
    private final AtomicInteger generation = new AtomicInteger();
    private final Timer debounce = new Timer(300, e -> load());
    private volatile List<Drawn> drawn = List.of();
    private final Consumer<String> cacheListener;
    private MapView hookedView;

    private void onCacheStatus(String status) {
        GuiHelper.runInEDT(this::cacheChanged);
    }
    private final MouseAdapter mouse = new MouseAdapter() {
        @Override
        public void mouseMoved(MouseEvent e) {
            hover(e);
        }

        @Override
        public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2) {
                jump(e);
            }
        }
    };

    /** The menu entry: {@link #show()}. */
    public static final class ShowAction extends JosmAction {
        public ShowAction() {
            super(tr("Show cached PT network"), (String) null,
                tr("A map layer with the lines of all cached routes, also where no data is loaded"), null, false,
                "pt_assistant/cachednetwork", true);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DuckDbInstaller.runWithDuckDb(tr("The cached PT network"), CachedNetworkLayer::show);
        }
    }

    public CachedNetworkLayer() {
        super(tr("PT network (OSM cache)"));
        cacheListener = this::onCacheStatus;
        debounce.setRepeats(false);
    }

    /** Adds the layer, or makes an existing one visible; zooms to the cached network when nothing else is shown. */
    public static void show() {
        CachedNetworkLayer existing = MainApplication.getLayerManager().getLayersOfType(CachedNetworkLayer.class)
            .stream().findFirst().orElse(null);
        if (existing != null) {
            existing.setVisible(true);
            MainApplication.getLayerManager().setActiveLayer(existing);
            return;
        }
        boolean alone = MainApplication.getLayerManager().getLayers().isEmpty();
        MainApplication.getLayerManager().addLayer(new CachedNetworkLayer());
        if (alone) {
            LOADER.submit(() -> {
                try {
                    List<String> r = OsmCacheDb.select("SELECT min(min_lat), min(min_lon), max(max_lat), max(max_lon) "
                        + "FROM osm_path_way").rows().get(0);
                    if (!r.get(0).isEmpty()) {
                        Bounds b = new Bounds(Double.parseDouble(r.get(0)), Double.parseDouble(r.get(1)),
                            Double.parseDouble(r.get(2)), Double.parseDouble(r.get(3)));
                        GuiHelper.runInEDT(() -> MainApplication.getMap().mapView.zoomTo(b));
                    }
                } catch (SQLException | RuntimeException e) {
                    Logging.warn(e);
                }
            });
        }
    }

    // ------------------------------------------------------------------ loading

    private void cacheChanged() {
        // the cache was written: read the view again
        loaded = null;
        if (wanted != null) {
            debounce.restart();
        }
    }

    private void load() {
        Bounds box = wanted;
        if (box == null) {
            return;
        }
        int gen = generation.incrementAndGet();
        LOADER.submit(() -> {
            if (gen != generation.get()) {
                return;
            }
            try {
                Loaded result = query(box);
                if (gen == generation.get()) {
                    loaded = result;
                    GuiHelper.runInEDT(this::invalidate);
                }
            } catch (SQLException | RuntimeException e) {
                Logging.warn(e);
            }
        });
    }

    static Loaded query(Bounds box) throws SQLException {
        Object[] inBox = {box.getMinLat(), box.getMaxLat(), box.getMinLon(), box.getMaxLon()};
        long count = Long.parseLong(OsmCacheDb.select("SELECT count(*) FROM (SELECT 1 FROM osm_path_way WHERE "
            + "max_lat >= ? AND min_lat <= ? AND max_lon >= ? AND min_lon <= ? LIMIT " + (MAX_WAYS + 1) + ")", inBox)
            .rows().get(0).get(0));
        if (count > MAX_WAYS) {
            return new Loaded(box, List.of(), true);
        }
        List<CachedNetwork.LineRow> lineRows = new ArrayList<>();
        for (List<String> r : OsmCacheDb.select("SELECT l.line_key, min(l.line_ref), min(l.colour) FROM v_route_line l "
            + "JOIN osm_trip_meta m ON m.relation_id = l.relation_id GROUP BY l.line_key").rows()) {
            lineRows.add(new CachedNetwork.LineRow(r.get(0), r.get(1), r.get(2)));
        }
        List<CachedNetwork.Row> rows = new ArrayList<>();
        for (List<String> r : OsmCacheDb.select("SELECT DISTINCT w.way_id, w.shape, l.line_key FROM osm_path_way w "
            + "JOIN osm_trip_way t ON t.way_id = w.way_id JOIN v_route_line l ON l.relation_id = t.relation_id "
            + "WHERE w.max_lat >= ? AND w.min_lat <= ? AND w.max_lon >= ? AND w.min_lon <= ?", inBox).rows()) {
            rows.add(new CachedNetwork.Row(Long.parseLong(r.get(0)), r.get(1), r.get(2)));
        }
        return new Loaded(box, CachedNetwork.ways(rows, CachedNetwork.lines(lineRows)), false);
    }

    /** Returns the area to load for a view: the view and half of it again on every side. */
    private static Bounds around(Bounds view) {
        double dLat = view.getHeight() / 2;
        double dLon = view.getWidth() / 2;
        return new Bounds(Math.max(-90, view.getMinLat() - dLat), Math.max(-180, view.getMinLon() - dLon),
            Math.min(90, view.getMaxLat() + dLat), Math.min(180, view.getMaxLon() + dLon));
    }

    private static boolean covers(Bounds outer, Bounds inner) {
        return outer.contains(inner.getMin()) && outer.contains(inner.getMax());
    }

    // ------------------------------------------------------------------ painting

    @Override
    public void paint(Graphics2D g, MapView mv, Bounds box) {
        Loaded data = loaded;
        // load again when the view leaves the loaded area, or is much smaller than it (more detail is worth it)
        boolean stale = data == null || !covers(data.bounds(), box)
            || (data.tooMany() && box.getArea() < data.bounds().getArea() / 9);
        if (stale) {
            Bounds want = around(box);
            if (wanted == null || !covers(wanted, box)) {
                wanted = want;
                debounce.restart();
            } else if (data == null && !debounce.isRunning()) {
                debounce.restart();
            }
        }
        if (data == null) {
            return;
        }
        if (data.tooMany()) {
            g.setColor(Color.DARK_GRAY);
            g.drawString(tr("Zoom in to see the cached PT network"), 10, 20);
            drawn = List.of();
            return;
        }
        List<DataSet> loadedData = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
            .map(OsmDataLayer::getDataSet).toList();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setStroke(new BasicStroke(LANE_WIDTH_PX, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        List<Drawn> painted = new ArrayList<>();
        for (CachedWay way : data.ways()) {
            if (isLoaded(loadedData, way.wayId()) || !intersects(box, way.points())) {
                continue;
            }
            List<OffsetPoint> centre = new ArrayList<>(way.points().size());
            List<Point2D> screen = new ArrayList<>(way.points().size());
            for (LatLon ll : way.points()) {
                Point2D p = mv.getPoint2D(ll);
                centre.add(new OffsetPoint(p.getX(), p.getY()));
                screen.add(p);
            }
            if (way.reversed()) {
                Collections.reverse(centre);
            }
            int n = way.lines().size();
            for (int i = 0; i < n; i++) {
                List<OffsetPoint> lane = SpiderOffsetCalculator.offsetPolyline(centre,
                    SpiderOffsetCalculator.laneOffset(i, n, LANE_SPACING_PX));
                Path2D path = new Path2D.Double();
                path.moveTo(lane.get(0).x(), lane.get(0).y());
                for (int k = 1; k < lane.size(); k++) {
                    path.lineTo(lane.get(k).x(), lane.get(k).y());
                }
                g.setColor(way.lines().get(i).colour());
                g.draw(path);
            }
            painted.add(new Drawn(way, screen));
        }
        drawn = painted;
    }

    private static boolean isLoaded(List<DataSet> sets, long wayId) {
        PrimitiveId id = new SimplePrimitiveId(wayId, OsmPrimitiveType.WAY);
        for (DataSet ds : sets) {
            OsmPrimitive p = ds.getPrimitiveById(id);
            if (p != null && !p.isIncomplete() && !p.isDeleted()) {
                return true;
            }
        }
        return false;
    }

    private static boolean intersects(Bounds box, List<LatLon> points) {
        double minLat = 90;
        double maxLat = -90;
        double minLon = 180;
        double maxLon = -180;
        for (LatLon p : points) {
            minLat = Math.min(minLat, p.lat());
            maxLat = Math.max(maxLat, p.lat());
            minLon = Math.min(minLon, p.lon());
            maxLon = Math.max(maxLon, p.lon());
        }
        return maxLat >= box.getMinLat() && minLat <= box.getMaxLat() && maxLon >= box.getMinLon()
            && minLon <= box.getMaxLon();
    }

    // ------------------------------------------------------------------ mouse

    @Override
    public void hookUpMapView() {
        super.hookUpMapView();
        if (MainApplication.getMap() != null) {
            hookedView = MainApplication.getMap().mapView;
            hookedView.addMouseListener(mouse);
            hookedView.addMouseMotionListener(mouse);
        }
        OsmCacheStatus.addListener(cacheListener);
    }

    @Override
    public synchronized void destroy() {
        OsmCacheStatus.removeListener(cacheListener);
        if (hookedView != null) {
            hookedView.removeMouseListener(mouse);
            hookedView.removeMouseMotionListener(mouse);
            hookedView.setToolTipText(null);
            hookedView = null;
        }
        debounce.stop();
        generation.incrementAndGet();
        super.destroy();
    }

    /** Returns the way drawn nearest to the mouse, within a few pixels, or null. */
    private CachedWay wayAt(MouseEvent e) {
        if (!isVisible()) {
            return null;
        }
        CachedWay best = null;
        double bestDistance = HIT_PX + LANE_SPACING_PX * 2;
        for (Drawn d : drawn) {
            double reach = HIT_PX + LANE_SPACING_PX * (d.way().lines().size() - 1) / 2.0;
            for (int i = 1; i < d.points().size(); i++) {
                double dist = Line2D.ptSegDist(d.points().get(i - 1).getX(), d.points().get(i - 1).getY(),
                    d.points().get(i).getX(), d.points().get(i).getY(), e.getX(), e.getY());
                if (dist <= reach && dist < bestDistance) {
                    best = d.way();
                    bestDistance = dist;
                }
            }
        }
        return best;
    }

    private String hoverText;

    private void hover(MouseEvent e) {
        CachedWay way = wayAt(e);
        String text = way == null ? null
            : tr("Cached lines: {0}", way.lines().stream().map(l -> l.ref() == null ? "?" : l.ref())
                .collect(Collectors.joining(", ")));
        if (hookedView != null && !java.util.Objects.equals(text, hoverText)) {
            hoverText = text;
            hookedView.setToolTipText(text);
        }
    }

    private void jump(MouseEvent e) {
        CachedWay way = wayAt(e);
        if (way == null) {
            return;
        }
        PrimitiveId id = new SimplePrimitiveId(way.wayId(), OsmPrimitiveType.WAY);
        JosmJump.show(new ReportJump.Target(List.of(id), List.of(id), null, null, null),
            text -> new Notification(text).setIcon(javax.swing.JOptionPane.INFORMATION_MESSAGE).show());
    }

    // ------------------------------------------------------------------ layer

    @Override
    public Icon getIcon() {
        return PTIcons.BUS.get();
    }

    @Override
    public String getToolTipText() {
        Loaded data = loaded;
        if (data == null) {
            return tr("PT network from the OSM cache");
        }
        return data.tooMany() ? tr("Zoom in to see the cached PT network")
            : trn("{0} way of cached routes around the view",
                "{0} ways of cached routes around the view", data.ways().size(), data.ways().size());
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
        Loaded data = loaded;
        if (data != null && !data.tooMany()) {
            visitor.visit(data.bounds());
        }
    }

    @Override
    public Object getInfoComponent() {
        return tr("The lines of every route in the OSM cache whose ways were all loaded when it was cached; "
            + "ways that a data layer has loaded are drawn by that layer instead.");
    }

    @Override
    public Action[] getMenuEntries() {
        LayerListDialog layers = LayerListDialog.getInstance();
        return new Action[] {
            layers.createShowHideLayerAction(), layers.createDeleteLayerAction(), new RenameLayerAction(null, this),
            SeparatorLayerAction.INSTANCE, new AbstractAction(tr("Reload from the cache")) {
                @Override
                public void actionPerformed(ActionEvent e) {
                    cacheChanged();
                    invalidate();
                }
            },
            SeparatorLayerAction.INSTANCE, new LayerListPopup.InfoAction(this)
        };
    }

}
