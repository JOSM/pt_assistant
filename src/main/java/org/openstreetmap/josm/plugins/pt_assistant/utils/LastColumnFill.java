// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;

import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.TableColumnModelEvent;
import javax.swing.event.TableColumnModelListener;
import javax.swing.table.TableColumn;
import javax.swing.table.TableColumnModel;

/**
 * Keeps the columns of a table at their own width and lets the last one fill the rest of the visible width: when
 * the scroll pane is resized, and when the mapper drags the border of another column. Where the other columns leave
 * less than a minimum, the last column keeps that minimum and the table scrolls sideways. The built-in
 * {@link JTable#AUTO_RESIZE_LAST_COLUMN} cannot do this: it scales all columns when the table is resized.
 */
public final class LastColumnFill {

    private final JTable table;
    private final JScrollPane scrollPane;
    private final int minLastWidth;
    private boolean fitting;

    private LastColumnFill(JTable table, JScrollPane scrollPane, int minLastWidth) {
        this.table = table;
        this.scrollPane = scrollPane;
        this.minLastWidth = minLastWidth;
    }

    /**
     * Makes the last column of {@code table} fill the visible width of {@code scrollPane}, which shows the table.
     * Sets the table's auto resize mode to {@link JTable#AUTO_RESIZE_OFF}.
     *
     * @param minLastWidth the narrowest the last column gets; below that the table scrolls sideways
     * @return the installed fill
     */
    public static LastColumnFill install(JTable table, JScrollPane scrollPane, int minLastWidth) {
        LastColumnFill fill = new LastColumnFill(table, scrollPane, minLastWidth);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        scrollPane.getViewport().addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                fill.fit();
            }
        });
        table.getColumnModel().addColumnModelListener(new TableColumnModelListener() {
            @Override
            public void columnMarginChanged(ChangeEvent e) {
                // after the table has handled the change itself
                SwingUtilities.invokeLater(fill::fit);
            }

            @Override
            public void columnAdded(TableColumnModelEvent e) {
                SwingUtilities.invokeLater(fill::fit);
            }

            @Override
            public void columnRemoved(TableColumnModelEvent e) {
                SwingUtilities.invokeLater(fill::fit);
            }

            @Override
            public void columnMoved(TableColumnModelEvent e) {
                if (e.getFromIndex() != e.getToIndex()) {
                    SwingUtilities.invokeLater(fill::fit);
                }
            }

            @Override
            public void columnSelectionChanged(ListSelectionEvent e) {
                // the widths stay as they are
            }
        });
        return fill;
    }

    /** Sets the last column to the width the others leave, but not below the minimum. */
    void fit() {
        TableColumnModel columns = table.getColumnModel();
        int count = columns.getColumnCount();
        if (fitting || count == 0) {
            return;
        }
        TableColumn last = columns.getColumn(count - 1);
        if (table.getTableHeader() != null && table.getTableHeader().getResizingColumn() == last) {
            // the mapper is widening or narrowing the last column itself: leave it to them
            return;
        }
        int others = 0;
        for (int i = 0; i < count - 1; i++) {
            others += columns.getColumn(i).getWidth();
        }
        int width = Math.max(minLastWidth, scrollPane.getViewport().getExtentSize().width - others);
        if (last.getWidth() != width || last.getPreferredWidth() != width) {
            fitting = true;
            try {
                last.setPreferredWidth(width);
                last.setWidth(width);
            } finally {
                fitting = false;
            }
        }
    }
}
