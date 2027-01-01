// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trc;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.data.preferences.StringProperty;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.DiagramStop;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Kind;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.PlacePos;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Style;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Variant;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.VariantPath;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsLineVariants;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gui.DirectionLook;
import org.openstreetmap.josm.plugins.pt_assistant.network.GtfsVariantRef;
import org.openstreetmap.josm.plugins.pt_assistant.network.Line;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.LineBadges;
import org.openstreetmap.josm.tools.Logging;

/**
 * A window drawing all variants of a line (the routes of a route_master, and the GTFS variants that have no route of
 * their own) as a schematic diagram.
 */
public final class LineDiagramDialog extends JDialog {
    private static final long serialVersionUID = 1L;

    private static final StringProperty STYLE = new StringProperty("pt_assistant.line-diagram.style", Style.FOLDED.name());
    private static final BooleanProperty PORTRAIT = new BooleanProperty("pt_assistant.line-diagram.portrait", false);
    private static final Map<String, LineDiagramDialog> OPEN = new HashMap<>();

    /** Distinct colours for the variants of one line. */
    private static final Color[] VARIANT_COLOURS = {
        new Color(0x1E88E5), new Color(0xE53935), new Color(0x43A047), new Color(0xFB8C00), new Color(0x8E24AA),
        new Color(0x00ACC1), new Color(0x6D4C41), new Color(0xD81B60), new Color(0x7CB342), new Color(0x3949AB),
    };

    private final DataSet dataSet;
    private final String lineKey;
    private final JComboBox<Style> style = new JComboBox<>(Style.values());
    private final JCheckBox portrait = new JCheckBox(trc("page orientation, as opposed to landscape", "Portrait"));
    private final JCheckBox showGtfs = new JCheckBox(tr("GTFS variants without a route"), true);
    private final JLabel status = new JLabel();
    private final DiagramPanel diagram = new DiagramPanel();
    private final DefaultListModel<Variant> legendModel = new DefaultListModel<>();
    private final JList<Variant> legend = new JList<>(legendModel);
    private final DataSetListenerAdapter dataListener = new DataSetListenerAdapter(e -> scheduleRebuild());
    private boolean rebuildScheduled;
    private List<Variant> gtfsVariants = List.of();
    private Line line;

    /** Opens the diagram of a route_master. */
    public static void open(Relation routeMaster) {
        if (routeMaster.getDataSet() == null) {
            return;
        }
        PtNetwork network = PtNetwork.forDataSet(routeMaster.getDataSet());
        network.lines().stream().filter(l -> l.info().routeMaster() == routeMaster).findFirst()
            .ifPresent(l -> open(routeMaster.getDataSet(), l));
    }

    /** Opens the diagram of a line, or brings it to the front. */
    public static void open(DataSet dataSet, Line line) {
        String key = System.identityHashCode(dataSet) + "/" + line.key();
        LineDiagramDialog dialog = OPEN.get(key);
        if (dialog == null) {
            dialog = new LineDiagramDialog(dataSet, line);
            OPEN.put(key, dialog);
        }
        dialog.setVisible(true);
        dialog.toFront();
    }

    private LineDiagramDialog(DataSet dataSet, Line line) {
        super(MainApplication.getMainFrame(), false);
        org.openstreetmap.josm.plugins.pt_assistant.utils.LetterIcons.apply(this, "PT",
            org.openstreetmap.josm.plugins.pt_assistant.utils.LetterIcons.PT);
        this.dataSet = dataSet;
        this.line = line;
        this.lineKey = line.key();
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        String ref = line.info().ref();
        setTitle(tr("Line {0}", ref != null ? ref : line.key()));

        try {
            style.setSelectedItem(Style.valueOf(STYLE.get()));
        } catch (IllegalArgumentException e) {
            style.setSelectedItem(Style.FOLDED);
        }
        JLabel styleRenderer = new JLabel();
        style.setRenderer((list, value, index, selected, focus) -> {
            styleRenderer.setText(styleName(value));
            return styleRenderer;
        });
        portrait.setSelected(PORTRAIT.get());
        style.addActionListener(e -> {
            STYLE.put(((Style) style.getSelectedItem()).name());
            relayout();
        });
        portrait.addActionListener(e -> {
            PORTRAIT.put(portrait.isSelected());
            relayout();
        });
        showGtfs.addActionListener(e -> relayout());

        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT));
        options.add(LineBadges.badge(line.info()));
        options.add(new JLabel(tr("Style:")));
        options.add(style);
        options.add(portrait);
        options.add(showGtfs);
        options.add(status);

        JLabel legendRenderer = new JLabel();
        legendRenderer.setOpaque(true);
        legendRenderer.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        Font legendPlainFont = legendRenderer.getFont();
        Font legendItalicFont = legendPlainFont.deriveFont(Font.ITALIC);
        legend.setCellRenderer((list, value, index, selected, focus) -> {
            legendRenderer.setText(value.label());
            legendRenderer.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            legendRenderer.setForeground(value.colour());
            legendRenderer.setFont(value.kind() != Kind.ROUTE ? legendItalicFont : legendPlainFont);
            return legendRenderer;
        });
        legend.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                diagram.highlight(legend.getSelectedValue());
            }
        });
        legend.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                Variant v = legend.getSelectedValue();
                if (e.getClickCount() == 2 && v != null && v.source() instanceof Trip trip) {
                    PtRouteEditorDialog.open(trip.relation());
                }
            }
        });
        diagram.onVariantActivated(v -> {
            if (v.source() instanceof Trip trip) {
                PtRouteEditorDialog.open(trip.relation());
            }
        });
        diagram.onPlaceClicked(this::selectPlace);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(legend), new JScrollPane(diagram));
        split.setDividerLocation(260);
        JPanel content = new JPanel(new BorderLayout());
        content.add(options, BorderLayout.NORTH);
        content.add(split, BorderLayout.CENTER);
        JLabel hint = new JLabel(tr("Dashed: GTFS variants with no route relation of their own. Double-click a route "
            + "to open it. Ctrl+wheel zooms."));
        hint.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        content.add(hint, BorderLayout.SOUTH);
        setContentPane(content);

        dataSet.addDataSetListener(dataListener);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                dataSet.removeDataSetListener(dataListener);
                OPEN.values().remove(LineDiagramDialog.this);
            }
        });
        setSize(new Dimension(1200, 720));
        setLocationRelativeTo(getOwner());
        relayout();
        loadGtfs();
    }

    private static String styleName(Style s) {
        if (s == null) {
            return "";
        }
        return switch (s) {
            case PER_DIRECTION -> tr("one diagram per direction");
            case PER_VARIANT -> tr("one row per variant");
            default -> tr("folded metro map");
        };
    }

    // ------------------------------------------------------------------ data

    private static DiagramStop diagramStop(PtStop stop) {
        return new DiagramStop(stop.name(), center(stop.primitive()), stop, stop.stopArea());
    }

    private static LatLon center(OsmPrimitive p) {
        return org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.primitiveCenter(p);
    }

    private static String routeLabel(Trip trip) {
        Relation r = trip.relation();
        String name = r.get("name");
        if (name != null) {
            return name;
        }
        String from = r.get("from");
        String to = r.get("to");
        return from != null || to != null ? (from == null ? "?" : from) + " → " + (to == null ? "?" : to)
            : tr("route #{0}", r.getUniqueId());
    }

    private List<Variant> routeVariants() {
        List<Variant> out = new ArrayList<>();
        int i = 0;
        for (Trip trip : line.trips()) {
            List<DiagramStop> stops = trip.visits().stream().map(StopVisit::stop).map(LineDiagramDialog::diagramStop)
                .toList();
            out.add(new Variant(trn("{0}  ({1} stop)", "{0}  ({1} stops)", stops.size(), routeLabel(trip), stops.size()), Kind.ROUTE,
                VARIANT_COLOURS[i++ % VARIANT_COLOURS.length], stops, trip));
        }
        return out;
    }

    private void loadGtfs() {
        java.util.concurrent.Callable<List<GtfsLineVariants.Found>> task = GtfsLineVariants.prepare(line.info());
        status.setText(tr("looking for GTFS variants…"));
        new SwingWorker<List<GtfsLineVariants.Found>, Void>() {
            @Override
            protected List<GtfsLineVariants.Found> doInBackground() throws Exception {
                return task.call();
            }

            @Override
            protected void done() {
                try {
                    List<GtfsLineVariants.Found> found = get();
                    gtfsVariants = gtfsOnly(found);
                    status.setText(found.isEmpty() ? tr("no GTFS feed with this line is loaded in the GTFS browser")
                        : gtfsVariants.isEmpty() ? tr("every GTFS variant has a route")
                        : trn("{0} GTFS variant without a route of their own", "{0} GTFS variants without a route of their own",
                        gtfsVariants.size(), gtfsVariants.size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    status.setText(tr("could not read the GTFS feed: {0}", e.getMessage()));
                }
                relayout();
            }
        }.execute();
    }

    /** The GTFS variants that no route relation of the line runs from start to end. */
    private List<Variant> gtfsOnly(List<GtfsLineVariants.Found> found) {
        List<Variant> out = new ArrayList<>();
        int colour = line.trips().size();
        for (GtfsLineVariants.Found f : found) {
            for (GtfsVariant variant : f.variants()) {
                GtfsLineVariants.Found single = new GtfsLineVariants.Found(f.feedId(), f.line(), List.of(variant),
                    f.stops(), f.profile());
                boolean whole = false;
                Trip partOf = null;
                GtfsVariantRef part = null;
                for (Trip trip : line.trips()) {
                    for (GtfsVariantRef ref : single.linker().link(trip)) {
                        if (ref.whole(trip)) {
                            whole = true;
                        } else if (part == null || ref.toVisit() - ref.fromVisit() > part.toVisit() - part.fromVisit()) {
                            part = ref;
                            partOf = trip;
                        }
                    }
                }
                if (whole) {
                    continue;
                }
                String headsign = variant.getHeadsign().isEmpty() ? tr("(no headsign)") : variant.getHeadsign();
                Color c = VARIANT_COLOURS[colour++ % VARIANT_COLOURS.length];
                if (partOf != null) {
                    List<DiagramStop> stops = partOf.visits().subList(part.fromVisit(), part.toVisit() + 1).stream()
                        .map(StopVisit::stop).map(LineDiagramDialog::diagramStop).toList();
                    out.add(new Variant(trn("GTFS → {0}, {1} trip: part of {2}", "GTFS → {0}, {1} trips: part of {2}",
                        variant.getTripCount(), headsign, variant.getTripCount(), routeLabel(partOf)), Kind.GTFS_PART, c, stops, variant));
                } else {
                    List<DiagramStop> stops = new ArrayList<>();
                    for (String id : variant.getStopIds()) {
                        GtfsStop s = f.stops().get(id);
                        stops.add(new DiagramStop(s == null ? id : s.getStopName(),
                            s == null ? null : new LatLon(s.getLat(), s.getLon()), "gtfs:" + f.feedId() + ":" + id, null));
                    }
                    out.add(new Variant(trn("GTFS → {0}, {1} trip: no route", "GTFS → {0}, {1} trips: no route",
                        variant.getTripCount(), headsign, variant.getTripCount()),
                        Kind.GTFS_UNMAPPED, c, stops, variant));
                }
            }
        }
        return out;
    }

    private void scheduleRebuild() {
        if (!rebuildScheduled) {
            rebuildScheduled = true;
            SwingUtilities.invokeLater(() -> {
                rebuildScheduled = false;
                Optional<Line> current = PtNetwork.forDataSet(dataSet).lines().stream()
                    .filter(l -> l.key().equals(lineKey)).findFirst();
                if (current.isEmpty()) {
                    dispose();
                    return;
                }
                line = current.get();
                relayout();
            });
        }
    }

    private void relayout() {
        List<Variant> variants = new ArrayList<>(routeVariants());
        if (showGtfs.isSelected()) {
            variants.addAll(gtfsVariants);
        }
        legendModel.clear();
        variants.forEach(legendModel::addElement);
        diagram.setLayoutResult(LineDiagramLayout.layout(variants, (Style) style.getSelectedItem(),
            portrait.isSelected()));
    }

    private void selectPlace(PlacePos place) {
        // select the OSM stops merged into the place
        List<OsmPrimitive> primitives = new ArrayList<>();
        for (Trip trip : line.trips()) {
            for (StopVisit v : trip.visits()) {
                if (v.stop().name().equals(place.place().name()) && v.stop().primitive() != null) {
                    primitives.add(v.stop().primitive());
                }
            }
        }
        if (!primitives.isEmpty()) {
            dataSet.setSelected(primitives);
        }
    }

    // ------------------------------------------------------------------ drawing

    /** Paints a {@link LineDiagramLayout.Result}. */
    private static final class DiagramPanel extends JComponent {
        private static final long serialVersionUID = 1L;
        private static final double ALONG = 54;
        private static final double ACROSS = 34;
        private static final int MARGIN = 120;

        private LineDiagramLayout.Result result;
        private Variant highlighted;
        private double zoom = 1;
        private java.util.function.Consumer<Variant> variantActivated = v -> { };
        private java.util.function.Consumer<PlacePos> placeClicked = p -> { };

        DiagramPanel() {
            setOpaque(true);
            setBackground(UIManager.getColor("Panel.background"));
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    PlacePos place = placeAt(e.getX(), e.getY());
                    if (place != null) {
                        placeClicked.accept(place);
                        return;
                    }
                    VariantPath path = pathAt(e.getX(), e.getY());
                    if (path != null) {
                        highlight(path.variant());
                        if (e.getClickCount() == 2) {
                            variantActivated.accept(path.variant());
                        }
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    PlacePos place = placeAt(e.getX(), e.getY());
                    VariantPath path = place == null ? pathAt(e.getX(), e.getY()) : null;
                    setToolTipText(place != null ? place.place().name() : path != null ? path.variant().label() : null);
                }

                @Override
                public void mouseWheelMoved(java.awt.event.MouseWheelEvent e) {
                    if (e.isControlDown()) {
                        zoom = Math.max(0.3, Math.min(3, zoom * (e.getWheelRotation() < 0 ? 1.15 : 1 / 1.15)));
                        revalidate();
                        repaint();
                    } else {
                        getParent().dispatchEvent(SwingUtilities.convertMouseEvent(DiagramPanel.this, e, getParent()));
                    }
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addMouseWheelListener(mouse);
        }

        void onVariantActivated(java.util.function.Consumer<Variant> listener) {
            variantActivated = listener;
        }

        void onPlaceClicked(java.util.function.Consumer<PlacePos> listener) {
            placeClicked = listener;
        }

        void setLayoutResult(LineDiagramLayout.Result result) {
            this.result = result;
            revalidate();
            repaint();
        }

        void highlight(Variant variant) {
            highlighted = variant;
            repaint();
        }

        private double unitX() {
            return (result != null && result.portrait() ? ACROSS : ALONG) * zoom;
        }

        private double unitY() {
            return (result != null && result.portrait() ? ALONG : ACROSS) * zoom;
        }

        private int px(double x) {
            return (int) Math.round(MARGIN + x * unitX());
        }

        private int py(double y) {
            return (int) Math.round(MARGIN + y * unitY());
        }

        @Override
        public Dimension getPreferredSize() {
            if (result == null) {
                return new Dimension(400, 300);
            }
            return new Dimension(px(result.width()) + MARGIN + 200, py(result.height()) + MARGIN + 60);
        }

        private PlacePos placeAt(int x, int y) {
            if (result == null) {
                return null;
            }
            for (PlacePos p : result.places()) {
                if (Math.abs(px(p.x()) - x) <= 7 && Math.abs(py(p.y()) - y) <= 7) {
                    return p;
                }
            }
            return null;
        }

        private VariantPath pathAt(int x, int y) {
            if (result == null) {
                return null;
            }
            for (VariantPath path : result.paths()) {
                List<PlacePos> pts = path.points();
                for (int i = 1; i < pts.size(); i++) {
                    java.awt.geom.Line2D.Double seg = new java.awt.geom.Line2D.Double(px(pts.get(i - 1).x()),
                        py(pts.get(i - 1).y()), px(pts.get(i).x()), py(pts.get(i).y()));
                    if (seg.ptSegDist(x, y) <= 4) {
                        return path;
                    }
                }
            }
            return null;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setColor(getBackground());
                g.fillRect(0, 0, getWidth(), getHeight());
                if (result == null) {
                    return;
                }
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                List<VariantPath> paths = result.paths();
                // where variants share tracks, each distinct path gets its own lane beside the others
                Map<List<PlacePos>, Integer> lanes = new java.util.LinkedHashMap<>();
                paths.forEach(p -> lanes.putIfAbsent(p.points(), lanes.size()));
                boolean shared = result.style() != Style.PER_VARIANT && lanes.size() > 1;
                double spacing = Math.min(3, 18.0 / Math.max(1, lanes.size() - 1)) * zoom;
                for (VariantPath path : paths) {
                    double offset = shared ? (lanes.get(path.points()) - (lanes.size() - 1) / 2.0) * spacing : 0;
                    paintPath(g, path, offset);
                }
                boolean header = result.style() != Style.FOLDED;
                for (PlacePos p : result.places()) {
                    paintPlace(g, p, !header);
                }
                if (header) {
                    paintNameHeader(g);
                }
            } finally {
                g.dispose();
            }
        }

        private void paintPath(Graphics2D g, VariantPath path, double offset) {
            Variant v = path.variant();
            boolean dim = highlighted != null && highlighted != v;
            Color c = v.colour();
            g.setColor(dim ? new Color(c.getRed(), c.getGreen(), c.getBlue(), 60) : c);
            float width = (float) ((highlighted == v ? 5 : 3) * zoom);
            g.setStroke(v.kind() == Kind.ROUTE ? new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                : new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f,
                    v.kind() == Kind.GTFS_UNMAPPED ? new float[] {6f, 5f} : new float[] {2f, 4f}, 0f));
            List<PlacePos> pts = path.points();
            boolean portrait = result.portrait();
            for (int i = 1; i < pts.size(); i++) {
                int x1 = px(pts.get(i - 1).x());
                int y1 = py(pts.get(i - 1).y());
                int x2 = px(pts.get(i).x());
                int y2 = py(pts.get(i).y());
                int ox = (int) Math.round(portrait ? offset : 0);
                int oy = (int) Math.round(portrait ? 0 : offset);
                g.drawLine(x1 + ox, y1 + oy, x2 + ox, y2 + oy);
                if (i == pts.size() / 2 || i == 1) {
                    paintArrow(g, x1 + ox, y1 + oy, x2 + ox, y2 + oy);
                }
            }
        }

        private void paintArrow(Graphics2D g, int x1, int y1, int x2, int y2) {
            double angle = Math.atan2(y2 - y1, x2 - x1);
            int mx = (x1 + x2) / 2;
            int my = (y1 + y2) / 2;
            AffineTransform saved = g.getTransform();
            g.translate(mx, my);
            g.rotate(angle);
            g.setStroke(new BasicStroke(2f));
            g.drawLine(-5, -4, 1, 0);
            g.drawLine(-5, 4, 1, 0);
            g.setTransform(saved);
        }

        /**
         * With one row per direction or variant, the same stops appear in every row: name each column once,
         * above the rows (beside them in portrait), with a faint guide line through the column.
         */
        private void paintNameHeader(Graphics2D g) {
            boolean portrait = result.portrait();
            Map<Integer, java.util.Set<String>> names = new java.util.TreeMap<>();
            int edge = portrait ? Integer.MIN_VALUE : Integer.MAX_VALUE;
            int far = portrait ? Integer.MAX_VALUE : Integer.MIN_VALUE;
            for (PlacePos p : result.places()) {
                int column = portrait ? py(p.y()) : px(p.x());
                names.computeIfAbsent(column, k -> new java.util.LinkedHashSet<>()).add(p.place().name());
                int across = portrait ? px(p.x()) : py(p.y());
                edge = portrait ? Math.max(edge, across) : Math.min(edge, across);
                far = portrait ? Math.min(far, across) : Math.max(far, across);
            }
            int r = (int) Math.round(6 * zoom);
            g.setFont(getFont().deriveFont(Font.PLAIN, (float) (11 * zoom)));
            for (Map.Entry<Integer, java.util.Set<String>> e : names.entrySet()) {
                int column = e.getKey();
                g.setColor(new Color(0, 0, 0, 30));
                g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {2f, 3f},
                    0f));
                if (portrait) {
                    g.drawLine(far, column, edge, column);
                } else {
                    g.drawLine(column, edge, column, far);
                }
                g.setColor(UIManager.getColor("Label.foreground"));
                String name = String.join(" / ", e.getValue());
                AffineTransform saved = g.getTransform();
                if (portrait) {
                    g.drawString(name, edge + r + 6, column + 4);
                } else {
                    g.translate(column + 3, edge - r - 3);
                    g.rotate(-Math.PI / 4);
                    g.drawString(name, 0, 0);
                }
                g.setTransform(saved);
            }
        }

        private void paintPlace(Graphics2D g, PlacePos p, boolean withName) {
            int x = px(p.x());
            int y = py(p.y());
            int r = (int) Math.round(6 * zoom);
            g.setStroke(new BasicStroke(2f));
            boolean oneDirection = p.forward() != p.backward() && result.style() == Style.FOLDED;
            g.setColor(Color.WHITE);
            g.fillOval(x - r, y - r, 2 * r, 2 * r);
            g.setColor(oneDirection ? DirectionLook.PROBLEM : Color.BLACK);
            g.drawOval(x - r, y - r, 2 * r, 2 * r);
            if (!withName) {
                return;
            }
            g.setColor(UIManager.getColor("Label.foreground"));
            g.setFont(getFont().deriveFont(Font.PLAIN, (float) (11 * zoom)));
            String name = p.place().name() + (oneDirection ? (p.forward() ? " →" : " ←") : "");
            AffineTransform saved = g.getTransform();
            if (result.portrait()) {
                g.drawString(name, x + r + 4, y + 4);
            } else {
                g.translate(x + 3, y - r - 3);
                g.rotate(-Math.PI / 4);
                g.drawString(name, 0, 0);
            }
            g.setTransform(saved);
        }

    }
}
