// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.Border;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.actions.ExpertToggleAction;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.BooleanProperty;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.ScrollViewport;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.MemberRoleCellEditor;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTable;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableLinkedCellRenderer;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableMemberCellRenderer;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.SelectionTable;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.MoveDownAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.MoveUpAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.ReverseAction;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.tagging.ac.AutoCompletionManager;
import org.openstreetmap.josm.gui.util.TableHelper;
import org.openstreetmap.josm.gui.widgets.PopupMenuLauncher;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ConvertToV2Action;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SortPTRouteMembersAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.TrackRoads;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorButton.Bar;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWays.Problem;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWays.Reason;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWays.Row;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceLookup;
import org.openstreetmap.josm.plugins.pt_assistant.gui.DirectionLook;
import org.openstreetmap.josm.plugins.pt_assistant.gui.LegLanePlanner;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopWayFetcher;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

/**
 * A tab in JOSM's relation editor for a PTv2 route, laid out as the first one, but with the ways and the stops in a
 * column of their own, each stop next to the way it is on. It works on the members of the editor, so both tabs show
 * the same changes, and OK, Apply and Cancel do what they always do.
 */
public final class StopsBesideWaysTab extends JPanel {
    private static final long serialVersionUID = 1L;

    /** Whether the tab was the last one that was used for a route, so that the next route opens with it. */
    static final BooleanProperty SHOWN = new BooleanProperty("pt_assistant.relation-editor.stops-beside-ways", false);

    private static final String LONG_ROLE = "platform_entry_only";
    private static final String ORIGINAL_ADD_ACTIONS = "AddSelected";
    /** How many stops are named in the tooltip for one reason. */
    private static final int MOST_NUMBERS = 10;
    private static final Color HIGHLIGHT = new Color(0xFF6D00);
    private static final int HIGHLIGHT_WIDTH = 3;
    private static final int HIGHLIGHT_MILLIS = 8000;

    private final transient IRelationEditorActionAccess access;
    private final MemberTable memberTable;
    private final MemberTableModel members;
    private final transient Original original;
    private transient StopsBesideWays layout;
    private final ColumnTable ways;
    private final ColumnTable stops;
    private final JSplitPane vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT);
    private final JPanel left = new JPanel(new GridBagLayout());
    private final JSplitPane columns;
    private final JPanel rolePlace = new JPanel(new BorderLayout());
    /** The buttons for the relation as a whole, which are only there while this tab is shown. */
    private final JToolBar relationTools = new JToolBar();
    private final JSplitPane horizontal;
    /** The buttons of this tab. */
    private final List<JButton> copies = new ArrayList<>();
    /** Takes the frames around the buttons away again. */
    private transient Runnable endHighlight = () -> { };
    private boolean syncing;
    private boolean refreshing;
    private boolean placed;
    /** Whether it was looked at whether the ways end where the stops do. */
    private boolean endsChecked;
    /** The stop to go to once there is room to show it, whether it is the last one; null for none. */
    private transient Boolean endToShow;

    /** The parts of the first tab. */
    private record Original(JTabbedPane tabs, Component page, JSplitPane vertical, Component tags, JSplitPane horizontal,
        JPanel memberPanel, Component role, JToolBar memberTools, JToolBar selectionTools,
        JToolBar windowTools) {

        /** Finds the parts; null if this version of JOSM has another layout. */
        static Original of(IRelationEditorActionAccess access) {
            JSplitPane horizontal = ancestor(JSplitPane.class, access.getMemberTable());
            JSplitPane vertical = horizontal == null ? null : ancestor(JSplitPane.class, horizontal);
            MemberPage page = vertical == null ? null : MemberPage.of(vertical);
            JTabbedPane tabs = page == null ? null : page.tabs();
            Container role = access.getTextFieldRole().getParent();
            if (tabs == null || role == null || !(horizontal.getLeftComponent() instanceof JPanel panel)
                    || role.getParent() != panel || !(panel.getLayout() instanceof GridBagLayout)) {
                return null;
            }
            JToolBar tools = first(JToolBar.class, panel);
            JToolBar selectionTools = first(JToolBar.class, (Container) horizontal.getRightComponent());
            return tools == null || selectionTools == null ? null : new Original(tabs, page.page(), vertical,
                vertical.getTopComponent(), horizontal, panel, role, tools, selectionTools, EditorTopRow.of(tabs));
        }

        private static <T> T ancestor(Class<T> type, Component c) {
            return type.cast(SwingUtilities.getAncestorOfClass(type, c));
        }

        private static <T> T first(Class<T> type, Container in) {
            for (Component c : in.getComponents()) {
                T found = type.isInstance(c) ? type.cast(c) : c instanceof Container k ? first(type, k) : null;
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
    }

    /**
     * Adds the tab to an editor that is being made, if it is for a PTv2 route, or else as soon as its tags are those of
     * one.
     *
     * @param access the editor
     */
    public static void addTo(IRelationEditorActionAccess access) {
        EditorTags.once(access, RouteUtils::isVersionTwoPTRoute, () -> installWhileEditing(access));
    }

    /** Adds the tab; if the tags are being edited, that can go on when the tags move to the tab. */
    private static void installWhileEditing(IRelationEditorActionAccess access) {
        Component focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        StopsBesideWaysTab tab = install(access);
        if (tab != null && focused != null && SwingUtilities.isDescendingFrom(focused, tab)) {
            focused.requestFocusInWindow();
        }
    }

    static StopsBesideWaysTab install(IRelationEditorActionAccess access) {
        return MemberPage.install(access, SHOWN, tr("Ways and Stops"), tr("The stops next to the ways they are on"), () -> {
            Original original = Original.of(access);
            return original == null ? null : new StopsBesideWaysTab(access, original);
        }, StopsBesideWaysTab::takeParts);
    }

    /**
     * Shows the place in a relation editor where a tool is at work: in this tab, as far as there is room, with the
     * stop that the route served last and the next one. In the tab of JOSM only the member itself is shown.
     *
     * @param access the editor
     * @param member the index of a way or a stop among the members
     */
    public static void showPlace(IRelationEditorActionAccess access, int member) {
        MemberTable table = access.getMemberTable();
        if (member < 0 || member >= table.getRowCount()) {
            return;
        }
        JTabbedPane tabs = Original.ancestor(JTabbedPane.class, table);
        if (tabs != null && tabs.getSelectedComponent() instanceof StopsBesideWaysTab tab) {
            tab.showAround(member);
        } else if (tabs != null && tabs.getSelectedComponent() instanceof ThereAndBackTab tab) {
            tab.show(member);
        } else {
            table.makeMemberVisible(member);
        }
    }

    private void showAround(int member) {
        if (refreshing) {
            refresh(); // the rows are still those from before the last change
        }
        // each stays visible if there is room for the next one too: a leg can have more ways than there is room for
        for (int row : layout.around(member)) {
            stops.scrollRectToVisible(stops.getCellRect(row, 0, true));
        }
    }

    private StopsBesideWaysTab(IRelationEditorActionAccess access, Original original) {
        super(new BorderLayout());
        this.access = access;
        this.original = original;
        this.memberTable = access.getMemberTable();
        this.members = access.getMemberTableModel();
        this.layout = arrange();
        ways = new ColumnTable(false);
        stops = new ColumnTable(true);

        JScrollPane wayScroll = new JScrollPane(ways, JScrollPane.VERTICAL_SCROLLBAR_NEVER,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        JScrollPane stopScroll = new JScrollPane(stops, JScrollPane.VERTICAL_SCROLLBAR_ALWAYS,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        // the rows of both columns stay next to each other
        wayScroll.getVerticalScrollBar().setModel(stopScroll.getVerticalScrollBar().getModel());
        wayScroll.setWheelScrollingEnabled(false);
        wayScroll.addMouseWheelListener(e -> stopScroll.dispatchEvent(SwingUtilities.convertMouseEvent(wayScroll, e, stopScroll)));
        JToolBar stopTools = new JToolBar(SwingConstants.VERTICAL);
        JPanel stopSide = new JPanel(new BorderLayout());
        stopSide.add(stopScroll, BorderLayout.CENTER);
        stopSide.add(new ScrollViewport(stopTools, ScrollViewport.VERTICAL_DIRECTION), BorderLayout.EAST);
        columns = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, wayScroll, stopSide);
        columns.setResizeWeight(0.5);
        // below both columns, so that these stay equally high, but starting where the stops do
        columns.addPropertyChangeListener(JSplitPane.DIVIDER_LOCATION_PROPERTY, e -> placeRole());
        columns.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                placeRole();
                SwingUtilities.invokeLater(StopsBesideWaysTab.this::showEnd);
            }
        });

        JToolBar memberTools = new JToolBar(SwingConstants.VERTICAL);
        Map<Bar, List<AbstractButton>> buttons = buttons(original.memberTools(),
            List.of(new GapAction(false), new GapAction(true), new EndStopAction(false), new EndStopAction(true),
                new AddWaysAction()));
        boolean windowHasTools = original.windowTools() != null;
        if (windowHasTools) {
            relationTools.addSeparator();
            relationTools.setBorder(BorderFactory.createEmptyBorder());
            relationTools.setOpaque(false);
            relationTools.setVisible(false);
            EditorTopRow.add(original.windowTools(), relationTools);
        }
        fill(windowHasTools ? relationTools : memberTools, buttons.get(Bar.RELATION));
        if (!windowHasTools) {
            memberTools.addSeparator();
        }
        fill(memberTools, buttons.get(Bar.WAYS));
        memberTools.add(Box.createVerticalGlue());
        memberTools.addSeparator();
        fill(memberTools, buttons.get(Bar.WAYS_BOTTOM));
        fill(stopTools, buttons.get(Bar.STOPS));
        left.add(new JLabel(tr("Members")), at(0, 0, 2, 1, 1, 0));
        left.add(new ScrollViewport(memberTools, ScrollViewport.VERTICAL_DIRECTION), at(0, 1, 1, 2, 0, 1));
        left.add(columns, at(1, 1, 1, 1, 1, 1));
        left.add(rolePlace, at(1, 2, 1, 1, 1, 0));

        JToolBar selectionTools = new JToolBar(SwingConstants.VERTICAL);
        copy(original.selectionTools(), selectionTools);
        SelectionTable selection = new SelectionTable(access.getSelectionTableModel(), members);
        selection.setRowHeight(memberTable.getRowHeight());
        selection.setFocusable(false);
        JPanel right = new JPanel(new GridBagLayout());
        right.add(new JLabel(tr("Selection")), at(0, 0, 2, 1, 1, 0));
        right.add(new ScrollViewport(selectionTools, ScrollViewport.VERTICAL_DIRECTION), at(0, 1, 1, 1, 0, 1));
        right.add(new JScrollPane(selection), at(1, 1, 1, 1, 1, 1));

        horizontal = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        horizontal.setResizeWeight(0.75);
        vertical.setBottomComponent(horizontal);
        vertical.setOneTouchExpandable(true);
        setBorder(BorderFactory.createRaisedBevelBorder());
        add(vertical, BorderLayout.CENTER);

        members.addTableModelListener(e -> refreshLater());
        members.getSelectionModel().addListSelectionListener(e -> showSelection());
        members.addMemberModelListener(this::makeVisible);
        // which objects are selected on the map
        access.getSelectionTableModel().addTableModelListener(e -> repaint());
    }

    private void placeRole() {
        int from = columns.getDividerLocation() + columns.getDividerSize();
        // in a small window it needs a part of the place below the ways
        int most = columns.getWidth() - original.role().getPreferredSize().width;
        rolePlace.setBorder(BorderFactory.createEmptyBorder(0, Math.max(0, Math.min(from, most)), 0, 0));
        rolePlace.revalidate();
    }

    private static GridBagConstraints at(int x, int y, int width, int height, double weightX, double weightY) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = x;
        c.gridy = y;
        c.gridwidth = width;
        c.gridheight = height;
        c.weightx = weightX;
        c.weighty = weightY;
        c.fill = GridBagConstraints.BOTH;
        c.anchor = GridBagConstraints.NORTHWEST;
        return c;
    }

    // ------------------------------------------------------------------ the parts that both tabs have

    /**
     * Moves the tags and the field for the role to the tab that is shown. There is one of each, so that what was typed
     * but not confirmed is not lost.
     */
    private void takeParts() {
        boolean here = original.tabs().getSelectedComponent() == this;
        if (here == (original.tags().getParent() == vertical)) {
            return;
        }
        if (memberTable.isEditing()) {
            memberTable.getCellEditor().stopCellEditing();
        }
        ways.stopEditing();
        stops.stopEditing();
        relationTools.setVisible(here);
        int divider = here ? original.vertical().getDividerLocation() : vertical.getDividerLocation();
        if (here) {
            vertical.setTopComponent(original.tags());
            rolePlace.add(original.role(), BorderLayout.CENTER);
            placeRole();
            refresh();
            checkEnds();
            if (!placed) {
                placed = true;
                // this only works once the panes have a size
                SwingUtilities.invokeLater(() -> {
                    horizontal.setDividerLocation(0.75);
                    SwingUtilities.invokeLater(() -> columns.setDividerLocation(0.42));
                });
            }
        } else {
            original.vertical().setTopComponent(original.tags());
            GridBagConstraints c = at(1, 2, 1, 1, 1, 0);
            c.fill = GridBagConstraints.HORIZONTAL;
            c.anchor = GridBagConstraints.LAST_LINE_START;
            original.memberPanel().add(original.role(), c);
        }
        (here ? vertical : original.vertical()).setDividerLocation(divider);
        revalidate();
        repaint();
    }

    /** Returns the buttons of the first tab, also those of other plugins, for each bar in the order they get here. */
    private Map<Bar, List<AbstractButton>> buttons(JToolBar from, List<Action> more) {
        Map<Bar, List<AbstractButton>> found = new EnumMap<>(Bar.class);
        for (Bar bar : Bar.values()) {
            found.put(bar, new ArrayList<>());
        }
        for (Component c : from.getComponents()) {
            // this tab is only for routes that are PTv2 already: these are only converted if they have both directions
            if (c instanceof AbstractButton button && button.getAction() != null
                    && !(button.getAction() instanceof ConvertToV2Action convert && !convert.isEnabled())
                    // these are in the row at the top already, for all tabs
                    && !(original.windowTools() != null && GtfsReferenceLookup.isInTopRow(button.getAction()))) {
                found.get(EditorButton.of(button.getAction()).bar()).add(button);
            }
        }
        // these are missing if the editor was opened when this was not a public transport route yet
        for (Action own : List.of(new SortPTRouteMembersAction(access), new SuggestTagsAction(access))) {
            if (found.values().stream().flatMap(List::stream).noneMatch(b -> own.getClass().isInstance(b.getAction()))) {
                found.get(EditorButton.of(own).bar()).add(new JButton(own));
            }
        }
        more.forEach(action -> found.get(EditorButton.of(action).bar()).add(new JButton(action)));
        found.values().forEach(list -> list.sort(Comparator.comparing(b -> EditorButton.of(b.getAction()))));
        return found;
    }

    private void fill(JToolBar to, List<AbstractButton> buttons) {
        to.setFloatable(false);
        int group = -1;
        for (AbstractButton button : buttons) {
            int own = EditorButton.of(button.getAction()).group();
            if (group >= 0 && own != group) {
                to.addSeparator();
            }
            group = own;
            copy(button, to);
        }
    }

    /** Copies the buttons for the selection, without those that are at the top of the window already. */
    private void copy(JToolBar from, JToolBar to) {
        to.setFloatable(false);
        boolean gap = false;
        for (Component c : from.getComponents()) {
            if (c instanceof JToolBar.Separator) {
                gap = to.getComponentCount() > 0;
            } else if (c instanceof AbstractButton button && button.getAction() != null
                    && EditorButton.of(button.getAction()).bar() != Bar.RELATION) {
                if (gap) {
                    to.addSeparator();
                    gap = false;
                }
                copy(button, to);
            }
        }
    }

    private void copy(AbstractButton button, JToolBar to) {
        Action action = replacement(button.getAction());
        JButton copy = to.add(action);
        copies.add(copy);
        if (button.getAction() instanceof AbstractRelationEditorAction a && a.isExpertOnly()) {
            ExpertToggleAction.addVisibilitySwitcher(copy);
        }
        if (action.getValue(Action.ACCELERATOR_KEY) instanceof KeyStroke key) {
            bind(key, action);
        }
    }

    private void bind(KeyStroke key, Action action) {
        for (ColumnTable table : List.of(ways, stops)) {
            table.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, action);
            table.getActionMap().put(action, action);
        }
    }

    /** Returns an action of ours for the ones that would put stops among the ways or the other way round. */
    private Action replacement(Action action) {
        if (action instanceof MoveUpAction) {
            return new ColumnAction(action, true, () -> layout.canMove(selected(), -1));
        } else if (action instanceof MoveDownAction) {
            return new ColumnAction(action, true, () -> layout.canMove(selected(), 1));
        } else if (action instanceof ReverseAction) {
            return new ReverseColumns(action);
        }
        String name = action.getClass().getSimpleName();
        if (!name.startsWith(ORIGINAL_ADD_ACTIONS)) {
            return action;
        }
        return switch (name.substring(ORIGINAL_ADD_ACTIONS.length())) {
            case "AtStartAction" -> new AddAction(action, true, false,
                tr("Add the selected ways before the first way, and the selected stops before the first stop"));
            case "BeforeSelection" -> new AddAction(action, true, true,
                tr("Add the selected ways and stops to their column, before the first selected member"));
            case "AfterSelection" -> new AddAction(action, false, true,
                tr("Add the selected ways and stops to their column, after the last selected member"));
            case "AtEndAction" -> new AddAction(action, false, false,
                tr("Add the selected ways after the last way, and the selected stops after the last stop"));
            default -> action;
        };
    }

    /** An action of the first tab that is not always possible here. */
    private class ColumnAction extends AbstractAction {
        private static final long serialVersionUID = 1L;
        final transient Action wrapped;
        private final boolean needsSelection;
        private final transient java.util.function.BooleanSupplier possible;

        ColumnAction(Action wrapped, boolean needsSelection, java.util.function.BooleanSupplier possible) {
            this.wrapped = wrapped;
            this.needsSelection = needsSelection;
            this.possible = possible;
            for (String key : List.of(NAME, SHORT_DESCRIPTION, SMALL_ICON, LARGE_ICON_KEY, ACCELERATOR_KEY)) {
                putValue(key, wrapped.getValue(key));
            }
            PropertyChangeListener changed = e -> update();
            wrapped.addPropertyChangeListener(changed);
            members.getSelectionModel().addListSelectionListener(e -> update());
            // once the rows are those of the members as they are now
            ways.getModel().addTableModelListener(e -> update());
            update();
        }

        private void update() {
            setEnabled(wrapped.isEnabled() && possible.getAsBoolean()
                && (!needsSelection || !members.getSelectionModel().isSelectionEmpty()));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            refresh();
            if (possible.getAsBoolean()) {
                wrapped.actionPerformed(e);
            }
        }
    }

    /** Goes to the way before the next or the previous gap. */
    private final class GapAction extends AbstractAction implements EditorButton.Placed {
        private static final long serialVersionUID = 1L;
        private final boolean forward;

        GapAction(boolean forward) {
            this.forward = forward;
            putValue(NAME, forward ? tr("Next gap") : tr("Previous gap"));
            putValue(SHORT_DESCRIPTION, forward ? tr("Go to the next gap between the ways")
                : tr("Go to the previous gap between the ways"));
            new ImageProvider("dialogs/relation", forward ? "gap_next.svg" : "gap_previous.svg").getResource()
                .attachImageIcon(this, true);
            members.getSelectionModel().addListSelectionListener(e -> update());
            ways.getModel().addTableModelListener(e -> update());
            update();
        }

        @Override
        public EditorButton place() {
            return EditorButton.GAP;
        }

        private void update() {
            setEnabled(layout.nextGap(selected(), forward) >= 0);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            refresh();
            int way = layout.nextGap(selected(), forward);
            if (way >= 0) {
                members.setSelectedMembersIdx(List.of(way));
                ways.showWithNext(way);
            }
        }
    }

    /** Goes to the first or the last stop. */
    private final class EndStopAction extends AbstractAction implements EditorButton.Placed {
        private static final long serialVersionUID = 1L;
        private final boolean last;

        EndStopAction(boolean last) {
            this.last = last;
            putValue(NAME, last ? tr("Last stop") : tr("First stop"));
            putValue(SHORT_DESCRIPTION, last ? tr("Go to the last stop") : tr("Go to the first stop"));
            new ImageProvider("dialogs/relation", last ? "stop_last.svg" : "stop_first.svg").getResource()
                .attachImageIcon(this, true);
            ways.getModel().addTableModelListener(e -> update());
            update();
        }

        @Override
        public EditorButton place() {
            return EditorButton.END_STOP;
        }

        private void update() {
            setEnabled(!layout.endStop(last).isEmpty());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            refresh();
            members.setSelectedMembersIdx(layout.endStop(last));
            endToShow = last;
            // after JOSM has shown the selected members
            SwingUtilities.invokeLater(StopsBesideWaysTab.this::showEnd);
        }
    }

    /**
     * Goes to the first stop if there are too many or too few ways there, else to the last one if that is so there.
     * It does that once, when all members are known, and not if the editor was opened to show some members. Nothing
     * is selected, as the routing helper looks at that.
     */
    private void checkEnds() {
        if (endsChecked || !layout.allMembersKnown()) {
            return;
        }
        endsChecked = true;
        if (members.getSelectionModel().isSelectionEmpty()) {
            endToShow = layout.isEndWrong(false) ? Boolean.FALSE : layout.isEndWrong(true) ? Boolean.TRUE : null;
            SwingUtilities.invokeLater(this::showEnd);
        }
    }

    /** Shows the stop to go to in the middle, if there is room, so that what is before and after it can be seen too. */
    private void showEnd() {
        int height = stops.getVisibleRect().height;
        if (endToShow == null || !isShown() || height < 2 * stops.getRowHeight()) {
            return;
        }
        List<Integer> stop = layout.endStop(endToShow);
        endToShow = null;
        for (int row = 0; row < stops.getRowCount(); row++) {
            if (stop.contains(stops.memberAt(row))) {
                Rectangle place = stops.getCellRect(row, 0, true);
                place.grow(0, (height - place.height) / 2);
                stops.scrollRectToVisible(place);
                return;
            }
        }
    }

    /** Adds the ways next to the stops that are not at any way of the route yet. */
    private final class AddWaysAction extends AbstractAction implements EditorButton.Placed {
        private static final long serialVersionUID = 1L;
        private boolean busy;

        AddWaysAction() {
            putValue(NAME, tr("Add the ways next to the stops"));
            putValue(SHORT_DESCRIPTION, tr("Add the ways next to the stops that have none yet: "
                + "to the selected ones of these stops, or to all of them if none is selected"));
            new ImageProvider("dialogs/relation", "ways_at_stops.svg").getResource().attachImageIcon(this, true);
            ways.getModel().addTableModelListener(e -> update());
            update();
        }

        @Override
        public EditorButton place() {
            return EditorButton.ADD_WAYS;
        }

        private void update() {
            setEnabled(!busy && !layout.stopsWithoutWay(Set.of()).isEmpty());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            refresh();
            Relation route = access.getEditor().getRelation();
            if (route == null || route.getDataSet() == null) {
                return;
            }
            List<List<Integer>> without = layout.stopsWithoutWay(selected());
            Set<OsmPrimitive> chosen = new HashSet<>();
            without.forEach(stop -> stop.forEach(i -> chosen.add(layout.member(i).getMember())));
            List<LatLon> points = WaysAtStops.toDownload(route, currentMembers(), without);
            if (points.isEmpty()) {
                add(route, chosen);
                return;
            }
            busy = true;
            update();
            String mode = route.get("route");
            new Notification(trn("Downloading the ways next to {0} stop…", "Downloading the ways next to {0} stops…",
                without.size(), without.size())).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            MainApplication.worker.submit(() -> {
                DataSet fresh = null;
                try {
                    fresh = StopWayFetcher.fetch(points, mode, WaysAtStops.METRES);
                } catch (IOException | RuntimeException ex) {
                    Logging.warn(ex);
                }
                DataSet downloaded = fresh;
                SwingUtilities.invokeLater(() -> downloaded(route, chosen, downloaded));
            });
        }

        private void downloaded(Relation route, Set<OsmPrimitive> chosen, DataSet fresh) {
            busy = false;
            update();
            OsmDataLayer layer = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
                .filter(l -> l.getDataSet() == route.getDataSet()).findFirst().orElse(null);
            // the editor or the layer can be closed in the meantime
            if (layer == null || route.isDeleted() || !StopsBesideWaysTab.this.original.tabs().isShowing()) {
                return;
            }
            if (fresh == null) {
                new Notification(tr("Could not download the ways next to the stops, so only those that are loaded are used."))
                    .setIcon(JOptionPane.WARNING_MESSAGE).show();
            } else {
                layer.mergeFrom(fresh);
            }
            add(route, chosen);
        }

        /** Adds the ways to the members in the editor, where they are not saved yet. */
        private void add(Relation route, Set<OsmPrimitive> chosen) {
            // the members can be others than before the download
            refresh();
            List<List<Integer>> without = layout.stopsWithoutWay(Set.of()).stream()
                .filter(stop -> stop.stream().anyMatch(i -> chosen.contains(layout.member(i).getMember()))).toList();
            WaysAtStops.Result found = WaysAtStops.find(route, currentMembers(), without, TrackRoads.guideFor(route));
            Set<Way> added = new HashSet<>(found.added());
            List<Integer> places = IntStream.range(0, found.members().size())
                .filter(i -> found.members().get(i).isWay() && added.contains(found.members().get(i).getWay())).boxed().toList();
            // from the first one on, as each place is that among the members with the ones before it
            places.forEach(i -> members.addMembersBeforeIdx(List.of(found.members().get(i).getMember()), i));
            // JOSM may have taken a role from a preset
            members.updateRole(places.stream().mapToInt(Integer::intValue).toArray(), "");
            refresh();
            if (!places.isEmpty()) {
                members.setSelectedMembersIdx(places);
                ways.showWithNext(places.get(0));
            }
            new Notification(message(found)).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
        }

        private String message(WaysAtStops.Result found) {
            int count = found.added().size();
            List<String> text = new ArrayList<>();
            text.add(count == 0 ? tr("No ways were added.")
                : trn("Added {0} way. It is selected.", "Added {0} ways. They are selected.", count, count));
            if (found.guesses() > 0) {
                text.add(trn("For {0} stop it is a guess, as there is more than one way near it.",
                    "For {0} stops it is a guess, as there is more than one way near them.", found.guesses(), found.guesses()));
            }
            if (found.without() > 0) {
                text.add(trn("There is no suitable way near {0} stop.", "There is no suitable way near {0} stops.",
                    found.without(), found.without()));
            }
            return String.join(" ", text);
        }
    }

    /** Reverses the ways among the ways and the stops among the stops. */
    private final class ReverseColumns extends ColumnAction {
        private static final long serialVersionUID = 1L;

        ReverseColumns(Action wrapped) {
            super(wrapped, false, () -> !layout.toReverse(selected()).isEmpty());
            putValue(SHORT_DESCRIPTION,
                tr("Reverse the order of the selected members, or of all if less than two are selected"));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            refresh();
            Set<Integer> selected = selected();
            for (List<Integer> own : layout.toReverse(selected)) {
                members.setSelectedMembersIdx(own);
                wrapped.actionPerformed(e);
            }
            members.setSelectedMembersIdx(selected);
        }
    }

    /** Adds what is selected on the map, the ways to the ways and the stops to the stops. */
    private final class AddAction extends ColumnAction {
        private static final long serialVersionUID = 1L;
        private final boolean before;
        private final boolean atSelection;

        AddAction(Action wrapped, boolean before, boolean atSelection, String tooltip) {
            super(wrapped, atSelection, () -> true);
            this.before = before;
            this.atSelection = atSelection;
            putValue(SHORT_DESCRIPTION, tooltip);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            refresh();
            Collection<Integer> selected = atSelection ? selected() : Set.of();
            List<OsmPrimitive> newWays = new ArrayList<>();
            List<OsmPrimitive> newStops = new ArrayList<>();
            try {
                for (OsmPrimitive p : access.getSelectionTableModel().getSelection()) {
                    if (p == access.getEditor().getRelation() || (members.hasMembersReferringTo(Set.of(p))
                            && !GenericRelationEditor.confirmAddingPrimitive(p))) {
                        continue;
                    }
                    (StopsBesideWays.isStop(p) ? newStops : newWays).add(p);
                }
            } catch (GenericRelationEditor.AddAbortException ex) {
                Logging.trace(ex);
                return;
            }
            int wayAt = layout.insertAt(false, before, selected);
            int stopAt = layout.insertAt(true, before, selected);
            members.addMembersBeforeIdx(newWays, wayAt);
            int shift = stopAt > wayAt ? newWays.size() : 0;
            members.addMembersBeforeIdx(newStops, stopAt + shift);
        }
    }

    // ------------------------------------------------------------------ why the route is not ready

    private String whyNotReady(Map<Reason, List<Integer>> reasons) {
        if (reasons.isEmpty()) {
            return tr("The ways are connected from the first one to the last one, and all stops are at one of them");
        }
        List<String> lines = reasons.entrySet().stream().map(e -> explain(e.getKey(), e.getValue())).toList();
        return "<html>" + tr("This route is not ready yet:") + Utils.joinAsHtmlUnorderedList(lines)
            + (helpfulButtons().isEmpty() ? "" : tr("Click here to see which buttons help with this.")) + "</html>";
    }

    private String explain(Reason reason, List<Integer> about) {
        int count = about.size();
        return switch (reason) {
            case NO_WAYS -> tr("It has no ways.");
            case NO_STOPS -> tr("It has no stops.");
            case NOT_DOWNLOADED -> trn("{0} member is not downloaded, so more may be wrong.",
                "{0} members are not downloaded, so more may be wrong.", count, count);
            case OTHER_MEMBER -> trn("{0} member is neither a way nor a stop.",
                "{0} members are neither ways nor stops.", count, count);
            case GAP -> trn("There is {0} gap between the ways.", "There are {0} gaps between the ways.", count, count);
            case BEFORE_FIRST_STOP -> trn("There is {0} way before the first stop.",
                "There are {0} ways before the first stop.", count, count);
            case AFTER_LAST_STOP -> trn("There is {0} way after the last stop.",
                "There are {0} ways after the last stop.", count, count);
            case STOP_WITHOUT_WAY -> {
                List<Integer> stops = numbers(about);
                yield trn("No way of the route passes stop {1}.", "No way of the route passes these {0} stops: {1}.",
                    stops.size(), stops.size(), some(stops));
            }
            case STOP_ORDER -> {
                List<Integer> stops = numbers(about);
                yield trn("Stop {1} is listed earlier or later than the route passes it.",
                    "These {0} stops are listed earlier or later than the route passes them: {1}.",
                    stops.size(), stops.size(), some(stops));
            }
            case AGAINST_ONEWAY -> trn("{0} way is taken against its oneway direction.",
                "{0} ways are taken against their oneway direction.", count, count);
            case FORBIDDEN_TURN -> trn("{0} turn is forbidden by a turn restriction.",
                "{0} turns are forbidden by turn restrictions.", count, count);
            case SPLIT_AT_FIRST_STOP -> tr("The way at the first stop is not split at the stop.");
            case SPLIT_AT_LAST_STOP -> tr("The way at the last stop is not split at the stop.");
        };
    }

    /** Returns the numbers that these stops have in the column of the stops. */
    private List<Integer> numbers(List<Integer> stops) {
        return stops.stream().map(layout::number).distinct().sorted().toList();
    }

    /** Returns the first ones, as there can be too many for a tooltip. */
    private static String some(List<Integer> numbers) {
        return numbers.stream().limit(MOST_NUMBERS).map(String::valueOf).collect(Collectors.joining(", "))
            + (numbers.size() > MOST_NUMBERS ? ", \u2026" : "");
    }

    /** Returns whether a button helps with this. */
    private static boolean helps(Action action, Reason reason) {
        EditorButton button = EditorButton.of(action);
        return switch (reason) {
            case NO_WAYS, STOP_WITHOUT_WAY -> button == EditorButton.ADD_WAYS;
            case NO_STOPS -> button == EditorButton.ADD_STOPS;
            case NOT_DOWNLOADED -> button == EditorButton.DOWNLOAD;
            case OTHER_MEMBER -> false;
            case GAP -> button == EditorButton.GAP || button == EditorButton.ROUTING;
            case AGAINST_ONEWAY, FORBIDDEN_TURN -> button == EditorButton.ROUTING;
            case BEFORE_FIRST_STOP, SPLIT_AT_FIRST_STOP -> action instanceof EndStopAction end && !end.last;
            case AFTER_LAST_STOP, SPLIT_AT_LAST_STOP -> action instanceof EndStopAction end && end.last;
            case STOP_ORDER -> button == EditorButton.SORT_STOPS;
        };
    }

    /** Returns the buttons that can be pressed now and help to get the route ready. */
    List<JButton> helpfulButtons() {
        Set<Reason> reasons = layout.reasons().keySet();
        return copies.stream().filter(b -> b.isEnabled() && reasons.stream().anyMatch(r -> helps(b.getAction(), r))).toList();
    }

    /** Puts a frame around the buttons that help, for a while or until one of them is pressed. */
    private void highlightHelpfulButtons() {
        endHighlight.run();
        List<JButton> buttons = helpfulButtons();
        List<Border> borders = buttons.stream().map(JButton::getBorder).toList();
        Timer timer = new Timer(HIGHLIGHT_MILLIS, e -> endHighlight.run());
        timer.setRepeats(false);
        ActionListener pressed = e -> endHighlight.run();
        endHighlight = () -> {
            endHighlight = () -> { };
            timer.stop();
            for (int i = 0; i < buttons.size(); i++) {
                buttons.get(i).setBorder(borders.get(i));
                buttons.get(i).removeActionListener(pressed);
            }
        };
        for (JButton button : buttons) {
            // as wide as the border that it replaces, so that the buttons stay where they are
            Insets room = button.getInsets();
            button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(HIGHLIGHT, HIGHLIGHT_WIDTH),
                BorderFactory.createEmptyBorder(Math.max(0, room.top - HIGHLIGHT_WIDTH), Math.max(0, room.left - HIGHLIGHT_WIDTH),
                    Math.max(0, room.bottom - HIGHLIGHT_WIDTH), Math.max(0, room.right - HIGHLIGHT_WIDTH))));
            button.addActionListener(pressed);
            // the bar can be longer than the window is high
            button.scrollRectToVisible(new Rectangle(button.getSize()));
        }
        timer.start();
    }

    // ------------------------------------------------------------------ the two columns

    private StopsBesideWays arrange() {
        Relation route = access.getEditor().getRelation();
        // a new relation is not in the data before it is applied
        return new StopsBesideWays(route == null ? EditorTags.of(access) : route, currentMembers());
    }

    /** Returns the members as they are in the editor. */
    private List<RelationMember> currentMembers() {
        List<RelationMember> list = new ArrayList<>();
        for (int i = 0; i < members.getRowCount(); i++) {
            list.add(members.getValue(i));
        }
        return list;
    }

    /** Several changes that follow on each other are shown at once. */
    private void refreshLater() {
        if (!refreshing) {
            refreshing = true;
            SwingUtilities.invokeLater(() -> {
                if (refreshing && isShown()) {
                    refresh();
                    checkEnds();
                }
                refreshing = false;
            });
        }
    }

    private boolean isShown() {
        return original.tabs().getSelectedComponent() == this;
    }

    /** Shows the members as they are now. */
    void refresh() {
        refreshing = false;
        ways.stopEditing();
        stops.stopEditing();
        refreshing = false;
        layout = arrange();
        syncing = true;
        try {
            ((AbstractTableModel) ways.getModel()).fireTableDataChanged();
            ((AbstractTableModel) stops.getModel()).fireTableDataChanged();
            ways.fitRoles();
            stops.fitRoles();
            ways.getTableHeader().repaint();
        } finally {
            syncing = false;
        }
        showSelection();
    }

    /**
     * Returns the selected members that the layout has. While members are added, they are selected before the layout is
     * that of the new members.
     */
    private Set<Integer> selected() {
        Set<Integer> selected = new TreeSet<>();
        for (int i : memberTable.getSelectedRows()) {
            selected.add(i);
        }
        return layout.known(selected);
    }

    /** Selects the members of the selected cells in the editor, for its buttons and for the map. */
    private void useSelection() {
        if (syncing) {
            return;
        }
        syncing = true;
        try {
            Set<Integer> chosen = new TreeSet<>();
            for (ColumnTable table : List.of(ways, stops)) {
                for (int row : table.getSelectedRows()) {
                    if (table.memberAt(row) >= 0) {
                        chosen.add(table.memberAt(row));
                    }
                }
            }
            members.setSelectedMembersIdx(chosen);
        } finally {
            syncing = false;
        }
        repaint();
    }

    /** Selects the cells of the members that are selected in the editor. */
    private void showSelection() {
        if (syncing || refreshing || !isShown()) {
            return;
        }
        syncing = true;
        try {
            for (ColumnTable table : List.of(ways, stops)) {
                ListSelectionModel model = table.getSelectionModel();
                model.setValueIsAdjusting(true);
                model.clearSelection();
                for (int row = 0; row < table.getRowCount(); row++) {
                    int member = table.memberAt(row);
                    if (member >= 0 && members.getSelectionModel().isSelectedIndex(member)) {
                        model.addSelectionInterval(row, row);
                    }
                }
                model.setValueIsAdjusting(false);
            }
        } finally {
            syncing = false;
        }
        repaint();
    }

    private void makeVisible(int member) {
        if (syncing) {
            // it was selected here, so it is visible
            return;
        }
        SwingUtilities.invokeLater(() -> {
            for (int row = 0; isShown() && row < layout.rows().size(); row++) {
                if (layout.rows().get(row).way() == member || layout.rows().get(row).stop() == member) {
                    ColumnTable table = layout.rows().get(row).stop() == member ? stops : ways;
                    table.scrollRectToVisible(table.getCellRect(row, 0, true));
                    return;
                }
            }
        });
    }

    ColumnTable ways() {
        return ways;
    }

    ColumnTable stops() {
        return stops;
    }

    /** The ways, or the stops. */
    final class ColumnTable extends JTable {
        private static final long serialVersionUID = 1L;
        private final boolean ofStops;
        private final transient TableCellRenderer memberRenderer = new MemberTableMemberCellRenderer();
        private final transient TableCellRenderer linkRenderer = new MemberTableLinkedCellRenderer();

        ColumnTable(boolean ofStops) {
            this.ofStops = ofStops;
            setModel(new Cells(ofStops));
            TableHelper.setFont(this, MemberTable.class);
            setRowHeight(memberTable.getRowHeight());
            setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            getTableHeader().setReorderingAllowed(false);
            putClientProperty("terminateEditOnFocusLost", true);
            getColumnModel().getColumn(roleColumn()).setCellEditor(new MemberRoleCellEditor(
                AutoCompletionManager.of(access.getEditor().getLayer().getDataSet()), access.getEditor().getRelation()));
            // ways hardly ever have a role, those of stops can be long
            int role = ofStops ? roleWidth(LONG_ROLE) : 38;
            int[] widths = ofStops ? new int[] {32, role, 200} : new int[] {role, 260, 30};
            for (int i = 0; i < widths.length; i++) {
                getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            }
            getColumnModel().getColumn(ofStops ? 0 : 2).setMinWidth(widths[ofStops ? 0 : 2]);
            getColumnModel().getColumn(ofStops ? 0 : 2).setMaxWidth(45);
            getColumnModel().getColumn(roleColumn()).setMinWidth(38);
            getColumnModel().getColumn(roleColumn()).setMaxWidth(2 * roleWidth(LONG_ROLE));
            // see paintComponent()
            setShowGrid(false);
            setIntercellSpacing(new Dimension(0, 0));
            setFillsViewportHeight(true);
            if (!ofStops) {
                // one of its own, as what is set here would stay for the other columns
                TableCellRenderer header = new JTableHeader().getDefaultRenderer();
                getColumnModel().getColumn(2).setHeaderRenderer((t, value, isSelected, hasFocus, row, column) ->
                    lineHeader(header, column));
                getTableHeader().addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (SwingUtilities.isLeftMouseButton(e) && columnAtPoint(e.getPoint()) == 2) {
                            highlightHelpfulButtons();
                        }
                    }
                });
            }
            // the same keys as in the first tab, such as copy and paste
            for (int when : new int[] {WHEN_FOCUSED, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT}) {
                InputMap from = memberTable.getInputMap(when);
                for (KeyStroke key : from.keys() == null ? new KeyStroke[0] : from.keys()) {
                    getInputMap(when).put(key, from.get(key));
                }
            }
            getActionMap().put("historyAction", memberTable.getActionMap().get("historyAction"));
            getSelectionModel().addListSelectionListener(e -> useSelection());
            addMouseListener(new Mouse());
        }

        private int roleWidth(String role) {
            return getFontMetrics(getFont().deriveFont(Font.PLAIN)).stringWidth(role) + 10;
        }

        /** Keeps the column of the roles wide enough for those there are, also in a small window. */
        void fitRoles() {
            int needed = 38;
            for (int row = 0; row < getRowCount(); row++) {
                if (memberAt(row) >= 0) {
                    needed = Math.max(needed, roleWidth(String.valueOf(getValueAt(row, roleColumn()))));
                }
            }
            getColumnModel().getColumn(roleColumn()).setMinWidth(Math.min(needed, 2 * roleWidth(LONG_ROLE)));
        }

        private int roleColumn() {
            return ofStops ? 1 : 0;
        }

        /** Returns the index of the member in a row, or -1. */
        int memberAt(int row) {
            if (row < 0 || row >= layout.rows().size()) {
                return -1;
            }
            Row r = layout.rows().get(row);
            return ofStops ? r.stop() : r.way();
        }

        private void stopEditing() {
            if (isEditing() && !getCellEditor().stopCellEditing()) {
                getCellEditor().cancelCellEditing();
            }
        }

        @Override
        public void changeSelection(int row, int column, boolean toggle, boolean extend) {
            if (!toggle && !extend) {
                // a plain click or arrow key starts a new selection, for both columns
                boolean before = syncing;
                syncing = true;
                (ofStops ? ways : stops).clearSelection();
                syncing = before;
            }
            super.changeSelection(row, column, toggle, extend);
            // also if the row was the selected one already
            useSelection();
        }

        @Override
        public Component prepareRenderer(TableCellRenderer renderer, int row, int column) {
            if (!ofStops && column == 2) {
                return line(row);
            }
            int member = memberAt(row);
            Row r = layout.rows().get(row);
            boolean blank = member < 0 || (!ofStops && !r.first());
            // all rows of a way are shown as selected
            boolean isSelected = member >= 0 && members.getSelectionModel().isSelectedIndex(member);
            TableCellRenderer used = !blank && column == (ofStops ? 2 : 1) ? memberRenderer : renderer;
            // the renderers of JOSM only work for its own table
            Component c = used == renderer
                ? renderer.getTableCellRendererComponent(this, blank ? "" : getValueAt(row, column), isSelected, false, row, column)
                : used.getTableCellRendererComponent(memberTable, getValueAt(row, column), isSelected, false,
                    Math.min(member, Math.max(0, memberTable.getRowCount() - 1)), 1);
            if (used == renderer) {
                c.setForeground(isSelected ? getSelectionForeground() : getForeground());
                c.setBackground(isSelected ? getSelectionBackground() : getBackground());
                ((JComponent) c).setToolTipText(null);
            }
            if (r.problem() == Problem.NOT_LOADED) {
                if (!ofStops && column == 1 && c instanceof JLabel label) {
                    label.setText(tr("not downloaded"));
                    label.setForeground(Color.GRAY);
                }
            } else if (ofStops && r.problem() != Problem.NONE) {
                c.setForeground(DirectionLook.warning(c.getBackground()));
                ((JComponent) c).setToolTipText(r.problem() == Problem.NO_WAY
                    ? tr("None of the ways of this route was found to pass this stop")
                    : tr("The route passes this stop earlier or later than it is listed"));
            } else if (!ofStops && r.way() < 0 && column == 1 && c instanceof JLabel label) {
                label.setText(tr("no way for this stop"));
                label.setForeground(DirectionLook.warning(c.getBackground()));
            } else if (!ofStops && !blank && layout.beyondStops(member) != 0) {
                c.setForeground(DirectionLook.warning(c.getBackground()));
                ((JComponent) c).setToolTipText(layout.beyondStops(member) < 0
                    ? tr("This way comes before the first stop of the route")
                    : tr("This way comes after the last stop of the route"));
            } else if (!ofStops && !blank && layout.isAbout(Reason.AGAINST_ONEWAY, member)) {
                c.setForeground(DirectionLook.warning(c.getBackground()));
                ((JComponent) c).setToolTipText(tr("The route takes this way against its oneway direction"));
            } else if (!ofStops && !blank && layout.isAbout(Reason.FORBIDDEN_TURN, member)) {
                c.setForeground(DirectionLook.warning(c.getBackground()));
                ((JComponent) c).setToolTipText(tr("A turn restriction forbids the turn that the route makes after this way"));
            }
            if (ofStops && column == 0 && layout.leg(row) >= 0) {
                Color leg = LegLanePlanner.legColour(layout.leg(row));
                c.setBackground(leg);
                c.setForeground(LegLanePlanner.readableOn(leg));
            }
            return c;
        }

        /** Draws the borders of the cells that hold something; the rows of a way, and those between stops, have none. */
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics lines = g.create();
            lines.setColor(getGridColor());
            Rectangle clip = g.getClipBounds() == null ? getVisibleRect() : g.getClipBounds();
            int from = Math.max(0, rowAtPoint(clip.getLocation()) - 1);
            for (int row = from; row < getRowCount() && getCellRect(row, 0, true).y <= clip.y + clip.height; row++) {
                Rectangle cell = getCellRect(row, 0, true);
                int bottom = cell.y + cell.height - 1;
                if (hasBorderBelow(row)) {
                    lines.drawLine(0, bottom, getWidth(), bottom);
                }
                if (!ofStops || memberAt(row) >= 0) {
                    int x = -1;
                    for (int column = 0; column < getColumnCount(); column++) {
                        x += getColumnModel().getColumn(column).getWidth();
                        lines.drawLine(x, cell.y, x, bottom);
                    }
                }
            }
            lines.dispose();
        }

        private boolean hasBorderBelow(int row) {
            if (ofStops) {
                return memberAt(row) >= 0 || memberAt(row + 1) >= 0;
            }
            return memberAt(row) < 0 || memberAt(row + 1) != memberAt(row) || layout.rows().get(row + 1).first();
        }

        /** Shows a way and the one after it. */
        void showWithNext(int way) {
            for (int row = 0; row < getRowCount(); row++) {
                if (memberAt(row) == way) {
                    int next = row + 1;
                    while (next < getRowCount() - 1 && memberAt(next) < 0) {
                        next++;
                    }
                    Rectangle place = getCellRect(row, 0, true);
                    place.add(getCellRect(Math.min(next, getRowCount() - 1), 0, true));
                    scrollRectToVisible(place);
                    return;
                }
            }
        }

        /** Shows above the line how many gaps it has, or that the route is ready, and in the tooltip why it is not. */
        private Component lineHeader(TableCellRenderer renderer, int column) {
            Component c = renderer.getTableCellRendererComponent(this, "", false, false, -1, column);
            if (c instanceof JLabel label) {
                Map<Reason, List<Integer>> reasons = layout.reasons();
                int gaps = reasons.getOrDefault(Reason.GAP, List.of()).size();
                boolean ready = reasons.isEmpty();
                label.setHorizontalAlignment(SwingConstants.CENTER);
                label.setIcon(ready ? ImageProvider.get("misc", "green_check", ImageProvider.ImageSizes.SMALLICON) : null);
                label.setToolTipText(whyNotReady(reasons));
                if (!ready) {
                    label.setText(gaps > 0 ? String.valueOf(gaps) : reasons.containsKey(Reason.NOT_DOWNLOADED) ? "?" : "!");
                    label.setForeground(DirectionLook.warning(label.getBackground()));
                    label.setFont(label.getFont().deriveFont(Font.BOLD));
                }
            }
            return c;
        }

        /** Returns the line that shows how the ways are connected, which goes on over all rows of a way. */
        private Component line(int row) {
            int way = layout.wayOfLine(row);
            WayConnectionType whole = layout.connection(way);
            WayConnectionType part = layout.partOfLine(row, whole);
            boolean isSelected = memberAt(row) >= 0 && members.getSelectionModel().isSelectedIndex(memberAt(row));
            Component c = linkRenderer.getTableCellRendererComponent(memberTable,
                part == null ? new WayConnectionType() : part, isSelected, false, 0, 2);
            ((JComponent) c).setToolTipText(memberAt(row) < 0 || !whole.isValid() ? null : whole.getTooltip());
            return c;
        }

        /** Shows the menu of the first tab, and zooms to a member. */
        private final class Mouse extends MouseAdapter {
            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                popup(e);
            }

            private void popup(MouseEvent e) {
                int row = rowAtPoint(e.getPoint());
                if (!e.isPopupTrigger() || memberAt(row) < 0) {
                    return;
                }
                if (!isRowSelected(row)) {
                    changeSelection(row, 0, false, false);
                }
                for (java.awt.event.MouseListener l : memberTable.getMouseListeners()) {
                    if (l instanceof PopupMenuLauncher launcher) {
                        JPopupMenu menu = launcher.getMenu();
                        menu.show(ColumnTable.this, e.getX(), e.getY());
                        return;
                    }
                }
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                int member = memberAt(rowAtPoint(e.getPoint()));
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2 && member >= 0
                        && columnAtPoint(e.getPoint()) != roleColumn()) {
                    OsmPrimitive p = layout.member(member).getMember();
                    if (p.getDataSet() != null && p.isUsable()) {
                        p.getDataSet().setSelected(p);
                        AutoScaleAction.zoomTo(List.of(p));
                    }
                }
            }
        }
    }

    /** What is in the cells of a column. */
    private final class Cells extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final boolean ofStops;

        Cells(boolean ofStops) {
            this.ofStops = ofStops;
        }

        private int member(int row) {
            Row r = layout.rows().get(row);
            return ofStops ? r.stop() : r.first() ? r.way() : -1;
        }

        @Override
        public int getRowCount() {
            return layout.rows().size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            if (ofStops) {
                return column == 0 ? tr("No.") : column == 1 ? tr("Role") : tr("Stops");
            }
            return column == 0 ? tr("Role") : column == 1 ? tr("Ways") : "";
        }

        @Override
        public Object getValueAt(int row, int column) {
            int member = member(row);
            if (member < 0) {
                return null;
            }
            if (ofStops && column == 0) {
                int number = layout.number(member);
                return number == 0 ? "" : String.valueOf(number);
            } else if (column == (ofStops ? 1 : 0)) {
                return layout.member(member).getRole();
            } else if (!ofStops && column == 2) {
                // see line()
                return null;
            }
            return layout.member(member).getMember();
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == (ofStops ? 1 : 0) && member(row) >= 0;
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            int member = row < getRowCount() ? member(row) : -1;
            if (member >= 0 && member < members.getRowCount()
                    && members.getValue(member).getMember() == layout.member(member).getMember()) {
                members.setValueAt(value, member, 0);
            }
        }
    }
}
