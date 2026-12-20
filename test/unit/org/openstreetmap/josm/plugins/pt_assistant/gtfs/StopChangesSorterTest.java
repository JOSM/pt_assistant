// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.RowSorter.SortKey;
import javax.swing.SortOrder;
import javax.swing.table.AbstractTableModel;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.ChangeKind;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;

class StopChangesSorterTest {

    private static StopChangeRow row(long id, ChangeKind kind, String name, String ref, double dist) {
        CachedStopRow osm = new CachedStopRow("n", id, 1, 50.88, 4.70, "platform", name, ref, null,
            Map.of("name", name), Instant.now());
        return new StopChangeRow(kind, osm, null, false, false, false, false,
            name, name, "", "", "", "", ref, ref, dist, Double.NaN, Double.NaN, 0, Map.of(), Set.of(), "");
    }

    private static final class Model extends AbstractTableModel {
        private final List<StopChangeRow> rows;

        Model(List<StopChangeRow> rows) {
            this.rows = rows;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 11;
        }

        @Override
        public Object getValueAt(int row, int column) {
            // the text of a cell, which the sorter must not go by
            return "x";
        }
    }

    private static List<Long> order(StopChangesSorter sorter, Model model) {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < sorter.getViewRowCount(); i++) {
            ids.add(model.rows.get(sorter.convertRowIndexToModel(i)).osmStop().osmId());
        }
        return ids;
    }

    @Test
    void rowsComeByCategoryOfIssueThenByNameAndCanBeSortedByDistanceOrRef() {
        Model model = new Model(List.of(
            row(1, ChangeKind.TAG_CHANGE, "Aalst Station", "201000", 5),
            row(2, ChangeKind.DISAPPEARED, "Zele Kerk", "9", Double.NaN),
            row(3, ChangeKind.LIKELY_REF_CHANGE, "Hoeselt Klooster", "410776", 70),
            row(4, ChangeKind.DISAPPEARED, "Berchem Station", "10", 120),
            row(5, ChangeKind.TAG_CHANGE, "École", "", 40)));
        StopChangesSorter sorter = new StopChangesSorter(model, model.rows::get);

        // likely ref change, disappeared, tag change; by name within each
        assertEquals(List.of(3L, 4L, 2L, 1L, 5L), order(sorter, model));

        sorter.setSortKeys(List.of(new SortKey(StopChangesSorter.DISTANCE, SortOrder.ASCENDING)));
        assertEquals(List.of(1L, 5L, 3L, 4L, 2L), order(sorter, model), "by distance, without one last");

        sorter.setSortKeys(List.of(new SortKey(StopChangesSorter.REF, SortOrder.ASCENDING)));
        assertEquals(List.of(2L, 4L, 1L, 3L, 5L), order(sorter, model), "9 before 10, without a ref last");
    }

    @Test
    void refsAreComparedAsNumbersBeforeOtherRefs() {
        assertTrue(StopChangesSorter.compareRefs("9", "10") < 0);
        assertTrue(StopChangesSorter.compareRefs("010", "9") > 0);
        assertTrue(StopChangesSorter.compareRefs("999", "A1") < 0);
        assertTrue(StopChangesSorter.compareRefs("", "1") > 0);
        assertEquals(0, StopChangesSorter.compareRefs("007", "7"));
    }
}
