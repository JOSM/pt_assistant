// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Collections;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbGtfsFeed.RawTableResult;
import org.openstreetmap.josm.tools.Logging;

/**
 * TransitLens-style linked raw GTFS table inspector.
 * Supports browsing, searching, and sorting {@code routes}, {@code stops}, {@code trips},
 * {@code stop_times}, etc., with double-click drill-down between linked tables.
 */
public class GtfsRawTablesPanel extends JPanel {

    private final JComboBox<String> tableCombo = new JComboBox<>();
    private final JTextField searchField = new JTextField(20);
    private final JLabel filterBadge = new JLabel("");
    private final JButton clearFilterBtn = new JButton(tr("Clear Link"));
    private final JLabel statusLabel = new JLabel(tr("Load a GTFS feed to browse raw tables."));
    private final RawTableModel tableModel = new RawTableModel();
    private final JTable table = new JTable(tableModel);

    private DuckDbGtfsFeed feed;
    private String activeFilterCol;
    private String activeFilterVal;
    private long queryGeneration;
    private boolean suppressComboEvent;

    public GtfsRawTablesPanel() {
        super(new BorderLayout(6, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.add(new JLabel(tr("Table:")));
        top.add(tableCombo);
        top.add(new JLabel(tr("Search:")));
        top.add(searchField);
        JButton loadBtn = new JButton(tr("Query"));
        loadBtn.addActionListener(e -> runQueryAsync());
        searchField.addActionListener(e -> runQueryAsync());
        top.add(loadBtn);
        clearFilterBtn.setVisible(false);
        clearFilterBtn.addActionListener(e -> {
            activeFilterCol = null;
            activeFilterVal = null;
            updateFilterBadge();
            runQueryAsync();
        });
        top.add(filterBadge);
        top.add(clearFilterBtn);

        tableCombo.addActionListener(e -> {
            if (suppressComboEvent) {
                return;
            }
            activeFilterCol = null;
            activeFilterVal = null;
            updateFilterBadge();
            runQueryAsync();
        });

        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(22);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    handleDoubleClick(table.convertRowIndexToModel(table.getSelectedRow()));
                }
            }
        });

        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);
    }

    public void setFeed(DuckDbGtfsFeed feed) {
        this.feed = feed;
        this.activeFilterCol = null;
        this.activeFilterVal = null;
        this.queryGeneration++;
        updateFilterBadge();
        tableModel.setResult(new RawTableResult(List.of(), List.of()));

        suppressComboEvent = true;
        try {
            tableCombo.removeAllItems();
            if (feed != null) {
                for (String t : feed.listAvailableTables()) {
                    tableCombo.addItem(t);
                }
            }
        } finally {
            suppressComboEvent = false;
        }
        if (tableCombo.getItemCount() > 0) {
            tableCombo.setSelectedIndex(0);
            runQueryAsync();
        } else {
            statusLabel.setText(tr("Load a GTFS feed to browse raw tables."));
        }
    }

    private void handleDoubleClick(int modelRow) {
        String currentTable = (String) tableCombo.getSelectedItem();
        if (currentTable == null) {
            return;
        }
        String targetTable = null;
        String targetCol = null;
        if ("routes".equals(currentTable)) {
            targetTable = "trips";
            targetCol = "route_id";
        } else if ("trips".equals(currentTable)) {
            targetTable = "stop_times";
            targetCol = "trip_id";
        } else if ("stop_times".equals(currentTable)) {
            targetTable = "stops";
            targetCol = "stop_id";
        }
        if (targetTable == null) {
            return;
        }
        int colIdx = tableModel.findColumn(targetCol);
        if (colIdx < 0) {
            return;
        }
        String val = String.valueOf(tableModel.getValueAt(modelRow, colIdx)).trim();
        if (val.isEmpty()) {
            return;
        }
        jumpTo(targetTable, targetCol, val);
    }

    private void jumpTo(String targetTable, String filterCol, String filterVal) {
        suppressComboEvent = true;
        try {
            tableCombo.setSelectedItem(targetTable);
        } finally {
            suppressComboEvent = false;
        }
        if (!targetTable.equals(tableCombo.getSelectedItem())) {
            return;
        }
        this.activeFilterCol = filterCol;
        this.activeFilterVal = filterVal;
        updateFilterBadge();
        runQueryAsync();
    }

    private void updateFilterBadge() {
        if (activeFilterCol != null && activeFilterVal != null) {
            filterBadge.setText("[" + activeFilterCol + " = " + activeFilterVal + "]");
            clearFilterBtn.setVisible(true);
        } else {
            filterBadge.setText("");
            clearFilterBtn.setVisible(false);
        }
    }

    private void runQueryAsync() {
        DuckDbGtfsFeed feedSnap = this.feed;
        String tbl = (String) tableCombo.getSelectedItem();
        if (feedSnap == null || tbl == null) {
            return;
        }
        final long myGen = ++queryGeneration;
        final String fCol = activeFilterCol;
        final String fVal = activeFilterVal;
        final String q = searchField.getText();
        statusLabel.setText(tr("Querying {0}...", tbl));

        new SwingWorker<RawTableResult, Void>() {
            @Override
            protected RawTableResult doInBackground() throws Exception {
                return feedSnap.queryRawTable(tbl, fCol, fVal, q, 500);
            }

            @Override
            protected void done() {
                if (myGen != queryGeneration) {
                    return;
                }
                try {
                    RawTableResult res = get();
                    tableModel.setResult(res);
                    for (int c = 0; c < table.getColumnCount(); c++) {
                        table.getColumnModel().getColumn(c).setPreferredWidth(140);
                    }
                    statusLabel.setText(tr("{0}: {1} row(s) shown (limit 500). Double-click routes/trips/stop_times to drill down.",
                        tbl, res.getRows().size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    statusLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    private static final class RawTableModel extends AbstractTableModel {
        private List<String> columns = Collections.emptyList();
        private List<List<String>> rows = Collections.emptyList();

        void setResult(RawTableResult res) {
            this.columns = res != null ? res.getColumns() : List.of();
            this.rows = res != null ? res.getRows() : List.of();
            fireTableStructureChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return columns.get(column);
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            List<String> row = rows.get(rowIndex);
            return columnIndex < row.size() ? row.get(columnIndex) : "";
        }
    }
}
