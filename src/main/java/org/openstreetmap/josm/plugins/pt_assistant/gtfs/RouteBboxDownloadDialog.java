// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.sql.SQLException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.StopBboxDownloadDialog.Action;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.StopBboxDownloadDialog.BBoxOption;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.StopBboxDownloadDialog.Choice;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmStopBboxFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.tools.Logging;

/**
 * Asks the user for explicit permission before downloading all PT {@code route} and {@code route_master} relations
 * for a bounding box from Overpass, while showing whether cached routes already cover the area.
 */
public final class RouteBboxDownloadDialog extends JDialog {

    private static final DateTimeFormatter DATE_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final JComboBox<BBoxOption> bboxCombo;
    private final JLabel coordsLabel = new JLabel();
    private final JLabel areaLabel = new JLabel();
    private final JLabel cacheLabel = new JLabel();
    private final JButton useCacheBtn = new JButton(tr("Use Cached Routes"));
    private final JButton downloadBtn = new JButton(tr("Download from Overpass"));

    private final java.util.Set<String> modes;
    private Action chosenAction = Action.CANCEL;

    private RouteBboxDownloadDialog(Window owner, List<BBoxOption> options, java.util.Set<String> modes) {
        super(owner, tr("Download Routes for Bounding Box (Overpass)"), ModalityType.APPLICATION_MODAL);
        this.modes = modes;
        this.bboxCombo = new JComboBox<>(options.toArray(new BBoxOption[0]));

        setLayout(new BorderLayout(10, 10));
        JPanel content = new JPanel(new GridBagLayout());
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 6, 12));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;

        JTextArea info = new JTextArea(tr(
            "To build the trip/route changes list, all public transport route and route_master relations "
                + "inside the chosen bounding box are needed (using the cached stops to match stop sequences).\n\n"
                + "Downloading from Overpass ({0}) does not need to be done often: downloaded relations are "
                + "kept in the persistent OSM cache and reused across the plugin.",
            OverpassServer.name()));
        info.setEditable(false);
        info.setLineWrap(true);
        info.setWrapStyleWord(true);
        info.setOpaque(false);
        info.setColumns(52);

        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        content.add(info, gbc);

        gbc.gridwidth = 1;
        gbc.gridy++;
        gbc.weightx = 0.0;
        content.add(new JLabel(tr("Area (bbox):")), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        content.add(bboxCombo, gbc);

        gbc.gridx = 0;
        gbc.gridy++;
        gbc.weightx = 0.0;
        content.add(new JLabel(tr("Coordinates:")), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        content.add(coordsLabel, gbc);

        gbc.gridx = 0;
        gbc.gridy++;
        gbc.weightx = 0.0;
        content.add(new JLabel(tr("Estimated size:")), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        content.add(areaLabel, gbc);

        gbc.gridx = 0;
        gbc.gridy++;
        gbc.weightx = 0.0;
        content.add(new JLabel(tr("Cache status:")), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        content.add(cacheLabel, gbc);

        add(content, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton cancelBtn = new JButton(tr("Cancel"));
        useCacheBtn.addActionListener(e -> {
            chosenAction = Action.USE_CACHE;
            dispose();
        });
        downloadBtn.addActionListener(e -> {
            chosenAction = Action.DOWNLOAD_OVERPASS;
            dispose();
        });
        cancelBtn.addActionListener(e -> {
            chosenAction = Action.CANCEL;
            dispose();
        });
        buttons.add(useCacheBtn);
        buttons.add(downloadBtn);
        buttons.add(cancelBtn);
        add(buttons, BorderLayout.SOUTH);

        bboxCombo.addActionListener(e -> updateBboxDetails());
        updateBboxDetails();
        pack();
        setLocationRelativeTo(owner);
    }

    private void updateBboxDetails() {
        BBoxOption opt = (BBoxOption) bboxCombo.getSelectedItem();
        if (opt == null || opt.bbox() == null) {
            coordsLabel.setText("—");
            areaLabel.setText("—");
            cacheLabel.setText("—");
            downloadBtn.setEnabled(false);
            useCacheBtn.setEnabled(false);
            return;
        }
        OsmCacheDb.BBox b = opt.bbox();
        downloadBtn.setEnabled(true);
        useCacheBtn.setEnabled(true);
        coordsLabel.setText(String.format(Locale.ROOT, "%.5f, %.5f, %.5f, %.5f",
            b.minLat(), b.minLon(), b.maxLat(), b.maxLon()));
        double areaKm2 = OsmStopBboxFetcher.estimateAreaKm2(b);
        areaLabel.setText(String.format(Locale.ROOT, "~%.1f km²", areaKm2));

        try {
            OsmCacheDb.RouteBboxFetch cached = OsmCacheDb.latestCoveringRouteBboxFetch(b, modes);
            if (cached != null) {
                cacheLabel.setForeground(new Color(22, 101, 52));
                cacheLabel.setText(trn(
                    "Covered by cached snapshot from {0} ({1} route)",
                    "Covered by cached snapshot from {0} ({1} routes)",
                    cached.routeCount(), DATE_FMT.format(cached.fetchedAt()), cached.routeCount()));
                getRootPane().setDefaultButton(useCacheBtn);
            } else {
                cacheLabel.setForeground(new Color(146, 64, 14));
                cacheLabel.setText(tr("No complete cached route snapshot covers this bbox yet."));
                getRootPane().setDefaultButton(downloadBtn);
            }
        } catch (SQLException e) {
            Logging.warn(e);
            cacheLabel.setForeground(Color.GRAY);
            cacheLabel.setText(tr("Cache status unavailable."));
        }
    }

    /** Shows the modal permission dialog for a feed with routes of these modes and returns the user's choice. */
    public static Choice showDialog(Window owner, List<BBoxOption> options, java.util.Set<String> modes) {
        if (options == null || options.isEmpty()) {
            return new Choice(Action.CANCEL, null);
        }
        RouteBboxDownloadDialog dlg = new RouteBboxDownloadDialog(owner, new ArrayList<>(options), modes);
        dlg.setVisible(true);
        BBoxOption opt = (BBoxOption) dlg.bboxCombo.getSelectedItem();
        return new Choice(dlg.chosenAction, opt == null ? null : opt.bbox());
    }
}
