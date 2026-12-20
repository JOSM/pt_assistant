// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Dimension;

import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;

import org.junit.jupiter.api.Test;

class LastColumnFillTest {

    private static void width(JTable table, int col, int width) {
        TableColumn c = table.getColumnModel().getColumn(col);
        c.setPreferredWidth(width);
        c.setWidth(width);
    }

    @Test
    void theLastColumnFillsWhatTheOthersLeaveButNotBelowItsMinimum() throws Exception {
        // on the event thread, as in JOSM: the fill's listeners run there too
        SwingUtilities.invokeAndWait(LastColumnFillTest::fillsTheRest);
    }

    private static void fillsTheRest() {
        JTable table = new JTable(new DefaultTableModel(new Object[] {"a", "b", "notes"}, 3));
        JScrollPane pane = new JScrollPane(table);
        LastColumnFill fill = LastColumnFill.install(table, pane, 80);
        assertEquals(JTable.AUTO_RESIZE_OFF, table.getAutoResizeMode());
        width(table, 0, 100);
        width(table, 1, 50);

        pane.getViewport().setSize(new Dimension(400, 200));
        fill.fit();
        assertEquals(250, table.getColumnModel().getColumn(2).getWidth());
        assertEquals(250, table.getColumnModel().getColumn(2).getPreferredWidth());
        // the other columns keep their width
        assertEquals(100, table.getColumnModel().getColumn(0).getWidth());
        assertEquals(50, table.getColumnModel().getColumn(1).getWidth());

        // another column made wider: the last one gives way
        width(table, 0, 150);
        fill.fit();
        assertEquals(200, table.getColumnModel().getColumn(2).getWidth());

        // too narrow for all: the last column keeps its minimum, the table scrolls sideways
        pane.getViewport().setSize(new Dimension(200, 200));
        fill.fit();
        assertEquals(80, table.getColumnModel().getColumn(2).getWidth());
    }
}
