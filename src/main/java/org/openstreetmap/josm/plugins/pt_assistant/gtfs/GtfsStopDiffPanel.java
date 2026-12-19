// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.border.Border;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopAligner.AlignedGroup;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopAligner.ColumnKind;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopAligner.StopCell;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopAligner.StopColumn;

/**
 * Swing panel rendering direction-grouped, side-by-side aligned GTFS vs. OSM stop-sequence
 * diff tables with color-coded highlights and double-click-to-zoom on OSM platforms.
 */
public class GtfsStopDiffPanel extends JPanel {

    private static final Color GTFS_HEADER_BG = new Color(219, 234, 254);
    private static final Color OSM_HEADER_BG = new Color(220, 252, 231);
    private static final Color NEW_STOP_BG = new Color(254, 243, 199);
    private static final Color ADDED_BG = new Color(220, 252, 231);
    private static final Color ADDED_BORDER = new Color(22, 163, 74);
    private static final Color REMOVED_BG = new Color(254, 226, 226);
    private static final Color REMOVED_BORDER = new Color(220, 38, 38);
    private static final Color EMPTY_FG = new Color(160, 160, 160);

    private final JPanel groupsContainer = new JPanel();

    public GtfsStopDiffPanel() {
        super(new BorderLayout(6, 6));
        add(buildLegendBar(), BorderLayout.NORTH);

        groupsContainer.setLayout(new BoxLayout(groupsContainer, BoxLayout.Y_AXIS));
        groupsContainer.setBorder(BorderFactory.createEmptyBorder(4, 4, 8, 4));
        JScrollPane scroll = new JScrollPane(groupsContainer);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        add(scroll, BorderLayout.CENTER);
    }

    public void setGroups(List<AlignedGroup> groups) {
        groupsContainer.removeAll();
        if (groups == null || groups.isEmpty()) {
            JLabel empty = new JLabel(tr("Select a line and click Inspect to view aligned stop sequences."));
            empty.setBorder(BorderFactory.createEmptyBorder(16, 12, 16, 12));
            groupsContainer.add(empty);
        } else {
            for (AlignedGroup group : groups) {
                groupsContainer.add(buildGroupCard(group));
                groupsContainer.add(Box.createVerticalStrut(12));
            }
        }
        groupsContainer.revalidate();
        groupsContainer.repaint();
    }

    private static JPanel buildLegendBar() {
        JPanel legend = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        legend.add(swatch(GTFS_HEADER_BG, tr("GTFS variant")));
        legend.add(swatch(OSM_HEADER_BG, tr("OSM relation")));
        legend.add(swatch(NEW_STOP_BG, tr("New stop (not in OSM)")));
        legend.add(swatch(ADDED_BORDER, tr("In GTFS, missing in matched OSM")));
        legend.add(swatch(REMOVED_BORDER, tr("In OSM, missing in matched GTFS")));
        JLabel hint = new JLabel("  " + tr("(Double-click an OSM stop cell to select & zoom)"));
        hint.setForeground(Color.GRAY);
        legend.add(hint);
        return legend;
    }

    private static JLabel swatch(Color color, String text) {
        JLabel lbl = new JLabel("  " + text);
        lbl.setIcon(new javax.swing.Icon() {
            @Override
            public void paintIcon(Component c, java.awt.Graphics g, int x, int y) {
                g.setColor(color);
                g.fillRect(x, y + 1, 10, 10);
                g.setColor(Color.DARK_GRAY);
                g.drawRect(x, y + 1, 10, 10);
            }

            @Override
            public int getIconWidth() {
                return 11;
            }

            @Override
            public int getIconHeight() {
                return 12;
            }
        });
        return lbl;
    }

    private static JPanel buildGroupCard(AlignedGroup group) {
        JPanel card = new JPanel(new BorderLayout(4, 4));
        card.setBorder(BorderFactory.createTitledBorder(group.getDirectionLabel()));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        DiffTableModel model = new DiffTableModel(group);
        JTable table = new JTable(model);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(34);
        table.setShowGrid(true);
        table.setGridColor(new Color(220, 220, 220));
        table.getTableHeader().setReorderingAllowed(false);

        // Header renderer with blue/green tint for GTFS vs OSM columns.
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer(group));
        table.getTableHeader().setPreferredSize(new Dimension(0, 52));

        // Cell renderer with diff highlights.
        DiffCellRenderer cellRenderer = new DiffCellRenderer(group);
        for (int c = 0; c < table.getColumnCount(); c++) {
            table.getColumnModel().getColumn(c).setCellRenderer(cellRenderer);
        }
        autoSizeDiffColumns(table);

        // Double-click any OSM-linked stop cell to select & zoom in JOSM.
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int r = table.rowAtPoint(e.getPoint());
                    int c = table.columnAtPoint(e.getPoint());
                    if (r >= 0 && c >= 1) {
                        StopCell cell = group.getGrid()[r][c - 1];
                        if (cell != null && cell.getOsmPrimitive() != null) {
                            zoomToPrimitive(cell.getOsmPrimitive());
                        }
                    }
                }
            }
        });

        JScrollPane tableScroll = new JScrollPane(table);
        int visibleRows = Math.min(Math.max(group.getRowKeys().size(), 3), 24);
        int prefHeight = visibleRows * table.getRowHeight() + 72;
        tableScroll.setPreferredSize(new Dimension(900, prefHeight));
        card.add(tableScroll, BorderLayout.CENTER);
        return card;
    }

    private static void zoomToPrimitive(OsmPrimitive primitive) {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer != null) {
            layer.getDataSet().setSelected(primitive);
            AutoScaleAction.zoomTo(List.of(primitive));
        }
    }

    private static void autoSizeDiffColumns(JTable table) {
        if (table.getColumnCount() == 0) {
            return;
        }
        TableColumn idxCol = table.getColumnModel().getColumn(0);
        idxCol.setPreferredWidth(38);
        idxCol.setMaxWidth(48);

        for (int c = 1; c < table.getColumnCount(); c++) {
            int maxWidth = 170;
            TableCellRenderer renderer = table.getColumnModel().getColumn(c).getCellRenderer();
            int sampleRows = Math.min(table.getRowCount(), 80);
            for (int r = 0; r < sampleRows; r++) {
                Component comp = renderer.getTableCellRendererComponent(table, table.getValueAt(r, c), false, false, r, c);
                maxWidth = Math.max(maxWidth, comp.getPreferredSize().width + 18);
            }
            table.getColumnModel().getColumn(c).setPreferredWidth(Math.min(maxWidth, 280));
        }
    }

    private static final class DiffTableModel extends AbstractTableModel {
        private final AlignedGroup group;

        DiffTableModel(AlignedGroup group) {
            this.group = group;
        }

        @Override
        public int getRowCount() {
            return group.getRowKeys().size();
        }

        @Override
        public int getColumnCount() {
            return group.getColumns().size() + 1;
        }

        @Override
        public String getColumnName(int column) {
            if (column == 0) {
                return "#";
            }
            StopColumn col = group.getColumns().get(column - 1);
            return "<html><b>" + escapeHtml(col.getTitle()) + "</b><br><span style='font-size:9px'>"
                + escapeHtml(col.getMeta()) + " · " + col.getStops().size() + " stops</span></html>";
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            if (columnIndex == 0) {
                return rowIndex + 1;
            }
            return group.getGrid()[rowIndex][columnIndex - 1];
        }
    }

    private static final class HeaderRenderer extends DefaultTableCellRenderer {
        private final AlignedGroup group;

        HeaderRenderer(AlignedGroup group) {
            this.group = group;
            setOpaque(true);
            setBorder(BorderFactory.createMatteBorder(0, 0, 1, 1, Color.LIGHT_GRAY));
        }

        @Override
        public Component getTableCellRendererComponent(
            JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column
        ) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (column == 0) {
                setHorizontalAlignment(SwingConstants.RIGHT);
                setBackground(new Color(243, 244, 246));
            } else {
                setHorizontalAlignment(SwingConstants.LEFT);
                StopColumn col = group.getColumns().get(column - 1);
                setBackground(col.getKind() == ColumnKind.GTFS ? GTFS_HEADER_BG : OSM_HEADER_BG);
                setToolTipText(col.getTitle() + " — " + col.getSubtitle() + " (" + col.getMeta() + ")");
            }
            return this;
        }
    }

    private static final class DiffCellRenderer extends DefaultTableCellRenderer {
        private final AlignedGroup group;
        private final Border defaultBorder = BorderFactory.createEmptyBorder(2, 6, 2, 6);
        private final Border addedBorder = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 3, 0, 0, ADDED_BORDER),
            BorderFactory.createEmptyBorder(2, 4, 2, 6)
        );
        private final Border removedBorder = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 3, 0, 0, REMOVED_BORDER),
            BorderFactory.createEmptyBorder(2, 4, 2, 6)
        );

        DiffCellRenderer(AlignedGroup group) {
            this.group = group;
            setOpaque(true);
        }

        @Override
        public Component getTableCellRendererComponent(
            JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column
        ) {
            super.getTableCellRendererComponent(table, "", isSelected, hasFocus, row, column);
            setFont(table.getFont());
            setBorder(defaultBorder);
            setToolTipText(null);

            if (column == 0) {
                setText(String.valueOf(value));
                setHorizontalAlignment(SwingConstants.RIGHT);
                setForeground(Color.GRAY);
                if (!isSelected) {
                    setBackground(new Color(248, 249, 250));
                }
                return this;
            }

            setHorizontalAlignment(SwingConstants.LEFT);
            StopCell cell = (StopCell) value;
            if (cell == null) {
                setText("—");
                setHorizontalAlignment(SwingConstants.CENTER);
                setForeground(EMPTY_FG);
                if (!isSelected) {
                    setBackground(Color.WHITE);
                }
                return this;
            }

            StopColumn col = group.getColumns().get(column - 1);
            String refPart = cell.getRef().isEmpty() ? ""
                : "<br><span style='font-size:9px;color:#555'>ref: " + escapeHtml(cell.getRef()) + "</span>";
            String badge = cell.isNewStop()
                ? " <span style='font-size:9px;background:#FDE68A;padding:0 3px'>new</span>" : "";
            setText("<html>" + escapeHtml(cell.getName()) + badge + refPart + "</html>");
            setForeground(Color.BLACK);

            if (!isSelected) {
                if (cell.isNewStop()) {
                    setBackground(NEW_STOP_BG);
                } else if (col.getPairKeys() != null && !col.getPairKeys().contains(cell.getKey())) {
                    if (col.getKind() == ColumnKind.GTFS) {
                        setBackground(ADDED_BG);
                        setBorder(addedBorder);
                    } else {
                        setBackground(REMOVED_BG);
                        setBorder(removedBorder);
                    }
                } else {
                    setBackground(Color.WHITE);
                }
            }

            if (cell.getOsmPrimitive() != null) {
                setToolTipText(cell.getName() + " (" + cell.getKey() + ") — double-click to zoom in JOSM");
            } else {
                setToolTipText(cell.getName() + (cell.getRef().isEmpty() ? "" : " (ref: " + cell.getRef() + ")"));
            }
            return this;
        }
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
