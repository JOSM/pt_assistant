// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.util.List;

import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.tagging.TagEditorModel;
import org.openstreetmap.josm.gui.tagging.TagModel;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteTagSuggestions;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteTagSuggestions.Suggestion;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Relation editor button: suggests from, to and name of a route in a table where the mapper ticks what to change. The
 * changes go in the tags of the editor, so they can still be edited, and are saved or dropped with it.
 */
public final class SuggestTagsAction extends AbstractRelationEditorAction implements EditorButton.Placed {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the button.
     *
     * @param editorAccess the editor
     */
    public SuggestTagsAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, EditorTags.EACH_CHANGE);
        putValue(NAME, tr("Suggest from, to and name"));
        putValue(SHORT_DESCRIPTION, tr("Suggest the from, to and name tags that follow from the first and the last stop"));
        new ImageProvider("dialogs/relation", "suggest_tags.svg").getResource().attachImageIcon(this, true);
        updateEnabledState();
    }

    @Override
    public EditorButton place() {
        return EditorButton.RELATION;
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(RouteUtils.isVersionTwoPTRoute(EditorTags.of(editorAccess)));
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        // as it is in the editor, with what was not applied yet
        Relation route = EditorTags.of(editorAccess);
        editorAccess.getMemberTableModel().applyToRelation(route);
        List<RelationMember> stops = route.getMembers().stream().filter(PTStop::isPTStop).toList();
        if (!stops.isEmpty() && (stops.get(0).getMember().isIncomplete()
                || stops.get(stops.size() - 1).getMember().isIncomplete())) {
            tell(tr("The first or the last stop is not downloaded yet. Download the members of the route first."));
            return;
        }
        RouteTagSuggestions suggestions = new RouteTagSuggestions(route, TransportNameFormat.ofOperator(route));
        if (suggestions.list().isEmpty()) {
            tell(tr("There is nothing to change in the from, to and name tags."));
            return;
        }
        JOptionPane pane = new JOptionPane(panel(suggestions), JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
        JDialog dialog = pane.createDialog((Component) editorAccess.getEditor(), tr("Suggested tags"));
        dialog.setResizable(true);
        dialog.setVisible(true);
        dialog.dispose();
        if (Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue())) {
            apply(suggestions.accepted(), editorAccess.getTagModel());
        }
    }

    private static void tell(String message) {
        new Notification(message).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
    }

    /** Puts the changes in the tags of the editor. */
    static void apply(List<Suggestion> changes, TagEditorModel tags) {
        for (Suggestion change : changes) {
            TagModel tag = tags.get(change.key());
            if (change.suggested().isEmpty()) {
                tags.delete(change.key());
            } else if (tag == null) {
                tags.add(change.key(), change.suggested());
            } else {
                tags.updateTagValue(tag, change.suggested());
            }
        }
    }

    private static JPanel panel(RouteTagSuggestions suggestions) {
        JTable table = new JTable(new Model(suggestions));
        table.setRowSelectionAllowed(false);
        table.getColumnModel().getColumn(0).setMaxWidth(70);
        table.getColumnModel().getColumn(1).setMaxWidth(90);
        table.getColumnModel().getColumn(2).setPreferredWidth(300);
        table.getColumnModel().getColumn(3).setPreferredWidth(300);
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.add(WizardDialog.text(tr("Tick the tags to change. They change in the relation editor, "
            + "and are saved when you apply the changes there.")), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(table);
        // room for from, to, name and note: the rows change with the ticks
        scroll.setPreferredSize(new Dimension(720, 34 + table.getRowHeight() * 5));
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    /** The suggestions, each with a tick. */
    static final class Model extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final transient RouteTagSuggestions suggestions;
        private transient List<Suggestion> rows;

        Model(RouteTagSuggestions suggestions) {
            this.suggestions = suggestions;
            this.rows = suggestions.list();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 4;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> tr("Change");
                case 1 -> tr("Tag");
                case 2 -> tr("Now");
                default -> tr("Suggested");
            };
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 0;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Suggestion s = rows.get(row);
            return switch (column) {
                case 0 -> suggestions.isAccepted(s.key());
                case 1 -> s.key();
                case 2 -> s.now();
                default -> s.suggested().isEmpty() ? tr("(remove the tag)") : s.suggested();
            };
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            suggestions.accept(rows.get(row).key(), Boolean.TRUE.equals(value));
            // the name follows from from and to
            rows = suggestions.list();
            fireTableDataChanged();
        }
    }
}
