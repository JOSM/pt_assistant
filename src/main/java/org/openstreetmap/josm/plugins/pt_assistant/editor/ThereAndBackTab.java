// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellRenderer;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTable;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableRoleCellRenderer;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.util.TableHelper;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Problem;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Use;
import org.openstreetmap.josm.plugins.pt_assistant.editor.ThereAndBackRows.Kind;
import org.openstreetmap.josm.plugins.pt_assistant.editor.ThereAndBackRows.Row;
import org.openstreetmap.josm.plugins.pt_assistant.gui.DirectionLook;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * A tab in JOSM's relation editor for a bicycle, foot or horse route. Ways that are taken in both directions are in the
 * middle, over the whole width; where the directions part, the way there is on the left and the way back on the right. The members are
 * edited in the first tab, where the roles get the same colours.
 */
public final class ThereAndBackTab extends JPanel {
    private static final long serialVersionUID = 1L;
    /** Whether this tab was the last one that was chosen. */
    static final BooleanProperty SHOWN = new BooleanProperty("pt_assistant.relation-editor.there-and-back", false);

    private final transient IRelationEditorActionAccess access;
    private final MemberTable memberTable;
    private final MemberTableModel members;
    private final JLabel summary = new JLabel();
    private final JLabel explanation = new JLabel(" ");
    private final JButton sort = new JButton(tr("Put the ways in order"));
    private final Ways table;
    /** What was found out about the members; null when they were changed since. */
    private transient ThereAndBack route;
    private transient List<Row> rows = List.of();
    private boolean refreshing;
    private boolean selecting;

    /**
     * Adds the tab to an editor that is being made, if it is for a bicycle, foot or horse route, or else as soon as its
     * tags are those of one.
     *
     * @param access the editor
     */
    public static void addTo(IRelationEditorActionAccess access) {
        EditorTags.once(access, RouteUtils::isBicycleFootOrHorseRoute, () -> install(access));
    }

    static ThereAndBackTab install(IRelationEditorActionAccess access) {
        return MemberPage.install(access, SHOWN, tr("There and Back"),
            tr("Which ways are taken in both directions, and which only there or back"),
            () -> new ThereAndBackTab(access), ThereAndBackTab::refreshLater);
    }

    ThereAndBackTab(IRelationEditorActionAccess access) {
        super(new BorderLayout());
        this.access = access;
        this.memberTable = access.getMemberTable();
        this.members = access.getMemberTableModel();
        table = new Ways();
        summary.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        explanation.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        sort.setToolTipText(tr("Changes the order of the ways where the directions part; their roles stay as they are"));
        sort.addActionListener(e -> sortWays());
        JPanel top = new JPanel(new BorderLayout());
        top.add(summary, BorderLayout.CENTER);
        top.add(sort, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(explanation, BorderLayout.SOUTH);

        memberTable.getColumnModel().getColumn(0).setCellRenderer(new RoleRenderer());
        members.addTableModelListener(e -> {
            route = null;
            refreshLater();
        });
        access.getTagModel().addTableModelListener(e -> {
            // whether oneway streets count depends on the kind of route
            route = null;
            refreshLater();
        });
        members.getSelectionModel().addListSelectionListener(e -> showSelection());
        refresh();
        memberTable.repaint();
    }

    /** Several changes that follow on each other are shown at once. */
    private void refreshLater() {
        if (!refreshing) {
            refreshing = true;
            SwingUtilities.invokeLater(() -> {
                refreshing = false;
                refresh();
                memberTable.repaint();
            });
        }
    }

    /** Shows the members as they are now. */
    void refresh() {
        boolean isForThis = RouteUtils.isBicycleFootOrHorseRoute(EditorTags.of(access));
        rows = isForThis ? ThereAndBackRows.of(route()) : List.of();
        ((AbstractTableModel) table.getModel()).fireTableDataChanged();
        summary.setText(isForThis ? describe() : tr("This is no bicycle, foot or horse route."));
        sort.setVisible(isForThis && route().splits().stream().anyMatch(route()::isWrongOrder));
        showSelection();
    }

    /** Puts the ways where the directions part in the order in which they have to be listed. */
    private void sortWays() {
        List<RelationMember> sorted = route().inOrder();
        for (int i = 0; i < sorted.size(); i++) {
            members.setValue(i, sorted.get(i));
        }
        // setting a value tells nobody
        members.fireTableDataChanged();
    }

    JButton sortButton() {
        return sort;
    }

    /** Returns what there is to say about the whole route. */
    private String describe() {
        if (route().members().stream().noneMatch(RouteUtils::isRouteWayMember)) {
            return tr("The route has no ways yet.");
        }
        int splits = route().splits().size();
        int size = route().members().size();
        long problems = IntStream.range(0, size).filter(i -> isDownloaded(i) && !route().problems(i).isEmpty()).count();
        boolean complete = IntStream.range(0, size).allMatch(this::isDownloaded);
        List<String> parts = new ArrayList<>();
        if (!complete) {
            parts.add(tr("Not all ways are downloaded."));
        }
        if (splits > 0) {
            parts.add(trn("The directions part at {0} place.", "The directions part at {0} places.", splits, splits));
        } else if (complete && problems == 0) {
            parts.add(tr("All ways are taken in both directions."));
        }
        if (problems > 0) {
            parts.add(trn("{0} way needs attention.", "{0} ways need attention.", problems, problems));
        }
        return String.join("   ", parts);
    }

    String summary() {
        return summary.getText();
    }

    /** Returns what is known about the members as they are in the editor. */
    private ThereAndBack route() {
        if (route == null) {
            List<RelationMember> list = new ArrayList<>();
            for (int i = 0; i < members.getRowCount(); i++) {
                list.add(members.getValue(i));
            }
            route = ThereAndBack.of(EditorTags.of(access), list);
        }
        return route;
    }

    List<Row> rows() {
        return rows;
    }

    Ways table() {
        return table;
    }

    private void showSelection() {
        int[] selected = memberTable.getSelectedRows();
        int member = selected.length == 1 && selected[0] < route().members().size() ? selected[0] : -1;
        List<Problem> problems = member < 0 ? List.of() : route().problems(member);
        explanation.setText(problems.isEmpty() ? " " : DirectionLook.explanation(problems.get(0)));
        explanation.setToolTipText(problems.isEmpty() ? null : explanation.getText());
        if (member >= 0 && !selecting) {
            show(member);
        }
        table.repaint();
    }

    /** Scrolls to a member. */
    void show(int member) {
        for (int row = 0; row < rows.size() && row < table.getRowCount(); row++) {
            if (rows.get(row).left() == member || rows.get(row).right() == member) {
                table.scrollRectToVisible(table.getCellRect(row, 0, true));
                return;
            }
        }
    }

    /** Returns the text of a cell: the arrow, the name of the way, and what is wrong with it. */
    String text(int row, int column) {
        Row r = rows.get(row);
        if (r.kind() == Kind.PART) {
            return part(r.split());
        } else if (r.kind() == Kind.JOIN) {
            return join(r.split());
        }
        int member = r.member(column);
        if (member < 0) {
            return "";
        }
        OsmPrimitive p = route().members().get(member).getMember();
        if (!isDownloaded(member)) {
            return p.getUniqueId() + "  " + DirectionLook.brief(Problem.NOT_DOWNLOADED);
        }
        List<Problem> problems = route().problems(member);
        String arrow = DirectionLook.arrow(route().use(member));
        String name = route().use(member) == Use.OTHER ? p.getDisplayName(DefaultNameFormatter.getInstance())
            : arrow + (arrow.isEmpty() ? "" : " ") + RouteStripPanel.wayName(route().members().get(member).getWay());
        return problems.isEmpty() ? name : DirectionLook.withWarning(name, problems.get(0));
    }

    private String part(ThereAndBack.Split split) {
        if (split.back().isEmpty() && !route().isJoinHidden(split)) {
            return tr("Only in one direction from here");
        } else if (route().isPartHidden(split)) {
            return tr("A way that is not downloaded hides where the directions part");
        }
        return split.part() == null && route().isAtStart(split) ? tr("The route starts here with separate ways there and back")
            : tr("The directions part here");
    }

    private String join(ThereAndBack.Split split) {
        if (route().isJoinHidden(split)) {
            return tr("A way that is not downloaded hides where the directions join");
        } else if (split.back().isEmpty()) {
            return tr("The stretch in one direction ends here");
        } else if (route().endsInTwoPlaces(split)) {
            return tr("The route ends here with separate ways there and back");
        }
        return split.join() == null ? tr("The directions do not join here") : tr("The directions join here");
    }

    private boolean isDownloaded(int member) {
        return !route().problems(member).contains(Problem.NOT_DOWNLOADED);
    }

    /** The ways in two columns. */
    final class Ways extends JTable {
        private static final long serialVersionUID = 1L;
        private final transient Cell cell = new Cell();

        Ways() {
            super(new Cells());
            TableHelper.setFont(this, MemberTable.class);
            setRowHeight(memberTable.getRowHeight());
            setCellSelectionEnabled(true);
            setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            getTableHeader().setReorderingAllowed(false);
            setShowGrid(false);
            setIntercellSpacing(new Dimension(0, 0));
            setFillsViewportHeight(true);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    int row = rowAtPoint(e.getPoint());
                    if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2 && row >= 0) {
                        zoomTo(row, columnAtPoint(e.getPoint()));
                    }
                }
            });
        }

        private void zoomTo(int row, int column) {
            int member = rows.get(row).member(column);
            OsmPrimitive p = member < 0 ? null : route().members().get(member).getMember();
            if (p != null && p.getDataSet() != null && p.isUsable()) {
                p.getDataSet().setSelected(p);
                AutoScaleAction.zoomTo(List.of(p));
            }
        }

        /** Selects the members of these cells in the editor, for its buttons and for the map. The table only selects whole columns. */
        @Override
        public void changeSelection(int row, int column, boolean toggle, boolean extend) {
            super.changeSelection(row, column, toggle, extend);
            Set<Integer> chosen = new TreeSet<>();
            if (toggle) {
                Arrays.stream(memberTable.getSelectedRows()).forEach(chosen::add);
            }
            int fromRow = extend ? Math.max(0, getSelectionModel().getAnchorSelectionIndex()) : row;
            int fromColumn = extend ? Math.max(0, getColumnModel().getSelectionModel().getAnchorSelectionIndex()) : column;
            for (int r = Math.min(row, fromRow); r <= Math.max(row, fromRow) && r < rows.size(); r++) {
                for (int c = Math.min(column, fromColumn); c <= Math.max(column, fromColumn); c++) {
                    int member = rows.get(r).member(c);
                    if (member >= 0 && !chosen.add(member) && toggle && !extend) {
                        chosen.remove(member);
                    }
                }
            }
            selecting = true;
            try {
                members.setSelectedMembersIdx(chosen);
            } finally {
                selecting = false;
            }
        }

        @Override
        public TableCellRenderer getCellRenderer(int row, int column) {
            return cell;
        }
    }

    /** A cell; those of a row that is not divided each draw their part of one that is as wide as the row. */
    private final class Cell extends JLabel implements TableCellRenderer {
        private static final long serialVersionUID = 1L;
        private int from;
        private int whole;

        Cell() {
            setOpaque(true);
        }

        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            Row r = rows.get(row);
            int member = r.member(column);
            Use use = r.use(column, route());
            boolean place = r.kind() == Kind.PART || r.kind() == Kind.JOIN;
            boolean chosen = member >= 0 && members.getSelectionModel().isSelectedIndex(member);
            boolean known = member < 0 || isDownloaded(member);
            Color background = DirectionLook.tint(t.getBackground(), use);
            setBackground(chosen ? t.getSelectionBackground() : background);
            boolean wrong = known && member >= 0 && !route().problems(member).isEmpty();
            Color text = wrong ? DirectionLook.warning(background) : known ? t.getForeground() : Color.GRAY;
            setForeground(chosen ? t.getSelectionForeground() : text);
            setFont(place ? t.getFont().deriveFont(Font.ITALIC) : t.getFont());
            setHorizontalAlignment(r.isWhole() ? SwingConstants.CENTER : SwingConstants.LEADING);
            setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 5, 0, 0, use == Use.OTHER || !known ? t.getBackground() : DirectionLook.colour(use)),
                BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, t.getGridColor()),
                    BorderFactory.createEmptyBorder(0, 4, 0, 4))));
            setText(text(row, column));
            setToolTipText(member >= 0 ? tip(member) : null);
            from = r.isWhole() && column == 1 ? t.getColumnModel().getColumn(0).getWidth() : 0;
            whole = r.isWhole() ? t.getWidth() : 0;
            return this;
        }

        @Override
        public void paint(Graphics g) {
            if (whole == 0) {
                super.paint(g);
                return;
            }
            Dimension part = getSize();
            setSize(whole, part.height);
            Graphics shifted = g.create();
            shifted.translate(-from, 0);
            super.paint(shifted);
            shifted.dispose();
            setSize(part);
        }
    }

    /** Returns the role of a member and what it means, and what is wrong with it. */
    private String tip(int member) {
        List<String> lines = new ArrayList<>();
        RelationMember m = route().members().get(member);
        if (m.hasRole(ThereAndBack.FORWARD)) {
            lines.add(tr("Role forward: taken in the direction in which the way is drawn"));
        } else if (m.hasRole(ThereAndBack.BACKWARD)) {
            lines.add(tr("Role backward: taken against the direction in which the way is drawn"));
        } else if (route().use(member) == Use.BOTH && isDownloaded(member)) {
            lines.add(tr("No role: taken in both directions"));
        }
        route().problems(member).forEach(p -> lines.add(DirectionLook.explanation(p)));
        return lines.isEmpty() ? null : "<html><body width=300>" + String.join("<br>", lines) + "</body></html>";
    }

    private final class Cells extends AbstractTableModel {
        private static final long serialVersionUID = 1L;

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 2;
        }

        @Override
        public String getColumnName(int column) {
            return column == 0 ? tr("The way there") : tr("The way back");
        }

        @Override
        public Object getValueAt(int row, int column) {
            return text(row, column);
        }
    }

    /** Shows behind the role in the first tab whether the way is one of the way there or back. */
    private final class RoleRenderer extends MemberTableRoleCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(t, value, isSelected, hasFocus, row, column);
            if (value == null || row >= route().members().size() || !RouteUtils.isBicycleFootOrHorseRoute(EditorTags.of(access))) {
                return this;
            }
            Use use = route().use(row);
            if (use == Use.THERE || use == Use.BACK) {
                setText(value + "  " + DirectionLook.arrow(use) + ' ' + DirectionLook.word(use));
                if (!isSelected) {
                    setBackground(DirectionLook.tint(t.getBackground(), use));
                    setForeground(t.getForeground());
                }
            } else if (route().problems(row).contains(Problem.ROLE_MISSING)) {
                setText(DirectionLook.withWarning(value.toString(), Problem.ROLE_MISSING));
                if (!isSelected) {
                    setForeground(DirectionLook.warning(getBackground()));
                }
            }
            setToolTipText(tip(row));
            return this;
        }
    }
}
