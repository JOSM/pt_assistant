// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheSeeder;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmStopBboxFetcher;

/**
 * For which operators of a feed the OSM cache is filled. The feed of a whole country has dozens, and a mapper mostly
 * works on the lines of one of them.
 */
final class GtfsAreaChoice {

    /** Areas are downloaded as one if that is at most this much larger than both together. */
    private static final double MERGE_FACTOR = 1.2;
    private static final int COLUMN_TICK = 0;
    private static final int COLUMN_STOPS = 2;
    private static final int COLUMN_AREA = 3;

    /**
     * An operator with stops in the feed.
     *
     * @param name the name; agencies with the same name are taken together
     * @param agencyIds its agency_ids
     * @param stops how many stops it calls at
     * @param inView how many of those are in the map view
     * @param area the area to download for it
     * @param last when all of that was last downloaded; null if it was not
     */
    record Operator(String name, Set<String> agencyIds, int stops, int inView, BBox area, Instant last) {
        Operator withLast(Instant downloaded) {
            return new Operator(name, agencyIds, stops, inView, area, downloaded);
        }
    }

    private final List<Operator> operators;
    private final BBox whole;
    private final boolean[] ticked;

    /**
     * Creates the choice. The operator with the most stops in the map view is ticked; if none has any, all are.
     *
     * @param operators the operators
     * @param whole the area of all of them
     */
    GtfsAreaChoice(List<Operator> operators, BBox whole) {
        this.operators = List.copyOf(operators);
        this.whole = whole;
        ticked = new boolean[operators.size()];
        Operator here = operators.stream().filter(o -> o.inView() > 0)
            .max(Comparator.comparingInt(Operator::inView)).orElse(null);
        for (int i = 0; i < ticked.length; i++) {
            ticked[i] = here == null || operators.get(i) == here;
        }
    }

    /**
     * Returns the operators of a feed, the one with the most stops first.
     *
     * @param stops the stops of the feed
     * @param stopAgencies the agency_ids by stop_id
     * @param names the names by agency_id
     * @param view the map view; null if there is no map
     * @return the operators that call at a stop with coordinates
     */
    static List<Operator> operators(Collection<GtfsStop> stops, Map<String, Set<String>> stopAgencies,
        Map<String, String> names, BBox view) {
        Map<String, Set<String>> ids = new LinkedHashMap<>();
        names.forEach((id, name) -> ids.computeIfAbsent(name.isBlank() ? id : name, n -> new HashSet<>()).add(id));
        Map<String, List<GtfsStop>> served = new LinkedHashMap<>();
        for (GtfsStop stop : stops) {
            if (stop.hasValidCoords()) {
                stopAgencies.getOrDefault(stop.getStopId(), Set.of()).stream()
                    .map(id -> names.getOrDefault(id, "").isBlank() ? id : names.get(id)).distinct()
                    .forEach(name -> served.computeIfAbsent(name, n -> new ArrayList<>()).add(stop));
            }
        }
        return served.entrySet().stream().map(e -> new Operator(e.getKey(), ids.getOrDefault(e.getKey(),
            Set.of(e.getKey())), e.getValue().size(), (int) e.getValue().stream().filter(s -> view != null
                && s.getLat() >= view.minLat() && s.getLat() <= view.maxLat()
                && s.getLon() >= view.minLon() && s.getLon() <= view.maxLon()).count(), area(e.getValue()), null))
            .sorted(Comparator.comparingInt(Operator::stops).reversed().thenComparing(Operator::name)).toList();
    }

    private static BBox area(List<GtfsStop> stops) {
        return OsmCacheSeeder.area(new BBox(
            stops.stream().mapToDouble(GtfsStop::getLat).min().orElseThrow(),
            stops.stream().mapToDouble(GtfsStop::getLon).min().orElseThrow(),
            stops.stream().mapToDouble(GtfsStop::getLat).max().orElseThrow(),
            stops.stream().mapToDouble(GtfsStop::getLon).max().orElseThrow()));
    }

    /** Takes areas together that overlap so much that one is hardly more than both. */
    static List<BBox> merge(Collection<BBox> areas) {
        List<BBox> out = new ArrayList<>();
        for (BBox area : areas) {
            BBox next = area;
            for (int i = 0; i < out.size(); i++) {
                BBox other = out.get(i);
                BBox both = new BBox(Math.min(next.minLat(), other.minLat()), Math.min(next.minLon(), other.minLon()),
                    Math.max(next.maxLat(), other.maxLat()), Math.max(next.maxLon(), other.maxLon()));
                if (km2(both) <= MERGE_FACTOR * (km2(next) + km2(other))) {
                    next = both;
                    out.remove(i);
                    // the larger area may reach one that was passed already
                    i = -1;
                }
            }
            out.add(next);
        }
        return out;
    }

    private static double km2(BBox area) {
        return OsmStopBboxFetcher.estimateAreaKm2(area);
    }

    /** Returns the operators that are ticked. */
    List<Operator> chosen() {
        List<Operator> out = new ArrayList<>();
        for (int i = 0; i < ticked.length; i++) {
            if (ticked[i]) {
                out.add(operators.get(i));
            }
        }
        return out;
    }

    /** Returns the areas to download for the ticked operators; none if none is ticked. */
    List<BBox> areas() {
        List<Operator> chosen = chosen();
        return chosen.size() == operators.size() ? List.of(whole)
            : merge(chosen.stream().map(Operator::area).toList());
    }

    /** Returns the agency_ids of the ticked operators. */
    Set<String> agencyIds() {
        return chosen().stream().flatMap(o -> o.agencyIds().stream()).collect(Collectors.toSet());
    }

    /** Returns the size of the download in words. */
    String summary() {
        List<Operator> chosen = chosen();
        return chosen.isEmpty() ? tr("No operator is ticked: nothing is downloaded.")
            : trn("{0} operator, about {1} km²", "{0} operators, about {1} km²", chosen.size(), chosen.size(),
                Math.round(areas().stream().mapToDouble(GtfsAreaChoice::km2).sum()));
    }

    /** Makes the table with the operators, with the size of the download below it. */
    JPanel panel() {
        Model model = new Model();
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(COLUMN_TICK).setMaxWidth(80);
        table.getColumnModel().getColumn(1).setPreferredWidth(260);
        JLabel summary = new JLabel(summary());
        model.addTableModelListener(e -> summary.setText(summary()));
        JButton all = new JButton(tr("Tick all"));
        all.addActionListener(e -> model.tickAll(true));
        JButton none = new JButton(tr("Untick all"));
        none.addActionListener(e -> model.tickAll(false));
        JPanel below = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        below.add(all);
        below.add(none);
        below.add(summary);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(640, Math.min(300, 40 + operators.size() * table.getRowHeight())));
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(below, BorderLayout.SOUTH);
        return panel;
    }

    private final class Model extends AbstractTableModel {
        private final String[] columns = {tr("Download"), tr("Operator"), tr("Stops"), tr("Area (km²)"),
            tr("Last download")};

        void tickAll(boolean on) {
            java.util.Arrays.fill(ticked, on);
            fireTableRowsUpdated(0, ticked.length - 1);
        }

        @Override
        public int getRowCount() {
            return operators.size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int column) {
            return columns[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return switch (column) {
                case COLUMN_TICK -> Boolean.class;
                case COLUMN_STOPS -> Integer.class;
                case COLUMN_AREA -> Long.class;
                default -> String.class;
            };
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == COLUMN_TICK;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Operator o = operators.get(row);
            return switch (column) {
                case COLUMN_TICK -> ticked[row];
                case 1 -> o.name();
                case COLUMN_STOPS -> o.stops();
                case COLUMN_AREA -> Math.round(km2(o.area()));
                default -> o.last() == null ? "" : DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .withZone(ZoneId.systemDefault()).format(o.last());
            };
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            ticked[row] = Boolean.TRUE.equals(value);
            fireTableCellUpdated(row, column);
        }
    }
}
