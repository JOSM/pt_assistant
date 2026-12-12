// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.sql.SQLException;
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

/** Shows the views of the OSM cache that compare it with GTFS. */
public final class OsmCacheReportDialog extends JDialog {

    private final JComboBox<String> viewCombo = new JComboBox<>(OsmCacheDb.REPORT_VIEWS.keySet().toArray(new String[0]));
    private final JLabel descriptionLabel = new JLabel(" ");
    private final JLabel statusLabel = new JLabel(OsmCacheStatus.get());
    private final DefaultTableModel model = new DefaultTableModel();
    private final Consumer<String> statusListener = statusLabel::setText;

    public OsmCacheReportDialog(Window owner) {
        super(owner, tr("OSM cache vs. GTFS"), ModalityType.MODELESS);
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel(tr("Report:")));
        top.add(viewCombo);
        JButton refresh = new JButton(tr("Refresh"));
        top.add(refresh);
        top.add(descriptionLabel);
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(statusLabel, BorderLayout.CENTER);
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
                    model.setDataVector(
                        t.rows().stream().map(List::toArray).toArray(Object[][]::new),
                        t.columns().toArray());
                    descriptionLabel.setText(OsmCacheDb.REPORT_VIEWS.get(view) + " — "
                        + tr("{0} row(s)", t.rows().size()));
                } catch (Exception e) {
                    Logging.warn(e);
                    descriptionLabel.setText(tr("Query failed: {0}", e.getMessage()));
                }
            }
        }.execute();
    }
}
