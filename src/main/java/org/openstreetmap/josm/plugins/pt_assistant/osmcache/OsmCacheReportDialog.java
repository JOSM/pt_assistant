// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;

import org.openstreetmap.josm.tools.Logging;

/**
 * Shows the views of the OSM cache that compare it with GTFS. Double-clicking a row (or "Show in JOSM") selects
 * and zooms to what the row is about, downloading it into the data layer first when it is not there.
 */
public final class OsmCacheReportDialog extends JDialog {

    private final JComboBox<String> viewCombo = new JComboBox<>(OsmCacheDb.REPORT_VIEWS.keySet().toArray(new String[0]));
    private final JLabel descriptionLabel = new JLabel(" ");
    private final JLabel statusLabel = new JLabel(OsmCacheStatus.get());
    private final DefaultTableModel model = new DefaultTableModel();
    private final Consumer<String> statusListener = statusLabel::setText;
    private final JTable table = new JTable(model);
    private List<String> columns = List.of();

    public OsmCacheReportDialog(Window owner) {
        super(owner, tr("OSM cache vs. GTFS"), ModalityType.MODELESS);
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel(tr("Report:")));
        top.add(viewCombo);
        JButton refresh = new JButton(tr("Refresh"));
        top.add(refresh);
        JButton map = new JButton(tr("Show cached network"));
        map.setToolTipText(tr("A map layer with the lines of all cached routes, also where no data is loaded"));
        map.addActionListener(e -> CachedNetworkLayer.show());
        top.add(map);
        top.add(descriptionLabel);
        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setToolTipText(tr("Double-click a row to show it in JOSM"));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.rowAtPoint(e.getPoint()) >= 0) {
                    showSelectedRow();
                }
            }
        });
        JButton show = new JButton(tr("Show in JOSM"));
        show.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(e -> show.setEnabled(table.getSelectedRow() >= 0));
        show.addActionListener(e -> showSelectedRow());
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(statusLabel, BorderLayout.CENTER);
        bottom.add(show, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        viewCombo.addActionListener(e -> load());
        refresh.addActionListener(e -> load());
        OsmCacheStatus.addListener(statusListener);
        setPreferredSize(new Dimension(1000, 500));
        pack();
        setLocationRelativeTo(owner);
        load();
    }

    @Override
    public void dispose() {
        OsmCacheStatus.removeListener(statusListener);
        super.dispose();
    }

    private void load() {
        String view = (String) viewCombo.getSelectedItem();
        if (view == null) {
            return;
        }
        descriptionLabel.setText(OsmCacheDb.REPORT_VIEWS.get(view));
        new SwingWorker<OsmCacheDb.Table, Void>() {
            @Override
            protected OsmCacheDb.Table doInBackground() throws SQLException {
                return OsmCacheDb.query(view);
            }

            @Override
            protected void done() {
                try {
                    OsmCacheDb.Table t = get();
                    columns = t.columns();
                    model.setDataVector(
                        t.rows().stream().map(List::toArray).toArray(Object[][]::new),
                        t.columns().toArray());
                    descriptionLabel.setText(OsmCacheDb.REPORT_VIEWS.get(view) + " — "
                        + trn("{0} row", "{0} rows", t.rows().size(), t.rows().size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    descriptionLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }

    // ------------------------------------------------------------------ jump to the row in JOSM

    private void showSelectedRow() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) {
            return;
        }
        int row = table.convertRowIndexToModel(viewRow);
        List<Object> values = new ArrayList<>();
        for (int c = 0; c < model.getColumnCount(); c++) {
            values.add(model.getValueAt(row, c));
        }
        JosmJump.show(ReportJump.of(columns, values), statusLabel::setText);
    }
}
