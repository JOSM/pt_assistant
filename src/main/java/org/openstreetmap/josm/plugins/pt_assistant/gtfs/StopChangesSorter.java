// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.ToDoubleFunction;

import javax.swing.SortOrder;
import javax.swing.table.TableModel;
import javax.swing.table.TableRowSorter;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;

/**
 * Sorts the GTFS stop changes table by what the rows say rather than by the text shown in the cells: the status by
 * category of issue (as {@link GtfsStopChangeAnalyzer} orders them), distances and percentages as numbers, refs in
 * numeric order and names as a person reads them. The list starts sorted by status, then by name; a click on a
 * header sorts by that column first, keeping the earlier columns to break ties.
 */
final class StopChangesSorter extends TableRowSorter<TableModel> {

    static final int STATUS = 0;
    static final int KIND = 1;
    static final int OSM_ID = 2;
    static final int REF = 3;
    static final int NAME = 4;
    static final int OP_NAME = 5;
    static final int ROUTE_REF = 6;
    static final int DISTANCE = 7;
    static final int DIRECTION = 8;
    static final int ROUTE_REF_OVERLAP = 9;
    static final int NOTES = 10;

    /**
     * Creates the sorter.
     *
     * @param model the table model
     * @param rowAt the stop change shown in a row of the model
     */
    StopChangesSorter(TableModel model, IntFunction<StopChangeRow> rowAt) {
        super(model);
        // the comparators get the whole row, not the text of the cell
        setModelWrapper(new ModelWrapper<TableModel, Integer>() {
            @Override
            public TableModel getModel() {
                return model;
            }

            @Override
            public int getColumnCount() {
                return model.getColumnCount();
            }

            @Override
            public int getRowCount() {
                return model.getRowCount();
            }

            @Override
            public Object getValueAt(int row, int column) {
                return rowAt.apply(row);
            }

            @Override
            public Integer getIdentifier(int row) {
                return row;
            }
        });
        for (int column = 0; column < model.getColumnCount(); column++) {
            setComparator(column, comparator(column));
        }
        setSortKeys(List.of(new SortKey(STATUS, SortOrder.ASCENDING), new SortKey(NAME, SortOrder.ASCENDING)));
    }

    /** Returns how the rows are ordered by {@code column}. */
    static Comparator<StopChangeRow> comparator(int column) {
        Comparator<Object> text = Collator.getInstance();
        return switch (column) {
            case STATUS -> Comparator.comparingInt(r -> GtfsStopChangeAnalyzer.sortOrder(r.kind()));
            case KIND -> Comparator.comparing(r -> r.osmStop().kind(), text);
            case OSM_ID -> Comparator.comparing((StopChangeRow r) -> r.osmStop().osmType())
                .thenComparingLong(r -> r.osmStop().osmId());
            case REF -> Comparator.comparing(StopChangeRow::osmRef, StopChangesSorter::compareRefs)
                .thenComparing(StopChangeRow::proposedRef, StopChangesSorter::compareRefs);
            case NAME -> Comparator.comparing(StopChangeRow::osmName, text);
            case OP_NAME -> Comparator.comparing(StopChangeRow::osmOpName, text);
            case ROUTE_REF -> Comparator.comparing(StopChangeRow::osmRouteRef, text);
            case DISTANCE -> numbers(StopChangeRow::distanceMeters);
            case DIRECTION -> numbers(StopChangeRow::bearingDiffDeg);
            case ROUTE_REF_OVERLAP -> numbers(StopChangeRow::routeRefOverlap);
            default -> Comparator.comparing(StopChangeRow::note, text);
        };
    }

    /** Orders by a number; rows without one come after those with one. */
    private static Comparator<StopChangeRow> numbers(ToDoubleFunction<StopChangeRow> value) {
        return (a, b) -> {
            double x = value.applyAsDouble(a);
            double y = value.applyAsDouble(b);
            boolean nx = Double.isNaN(x);
            boolean ny = Double.isNaN(y);
            return nx || ny ? Boolean.compare(nx, ny) : Double.compare(x, y);
        };
    }

    /**
     * Orders refs as numbers where they are numbers ({@code 9} before {@code 10}), before the refs that are not;
     * a stop without a ref comes last.
     */
    static int compareRefs(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        if (x.isEmpty() || y.isEmpty()) {
            return Boolean.compare(x.isEmpty(), y.isEmpty());
        }
        boolean dx = isDigits(x);
        boolean dy = isDigits(y);
        if (dx && dy) {
            String sx = stripLeadingZeros(x);
            String sy = stripLeadingZeros(y);
            int byLength = Integer.compare(sx.length(), sy.length());
            return byLength != 0 ? byLength : sx.compareTo(sy);
        }
        return dx != dy ? Boolean.compare(dy, dx) : x.compareTo(y);
    }

    private static boolean isDigits(String s) {
        return s.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static String stripLeadingZeros(String s) {
        int i = 0;
        while (i < s.length() - 1 && s.charAt(i) == '0') {
            i++;
        }
        return s.substring(i);
    }
}
