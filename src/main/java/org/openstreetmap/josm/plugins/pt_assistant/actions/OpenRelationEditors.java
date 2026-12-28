// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Window;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.IntStream;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * The relation editors that are open. The members in an editor that were not applied yet are not in the data set, so
 * a command that splits a way leaves them as they are: the editor goes on with one of the pieces, which can be the
 * wrong one. {@link #splitCommand} brings those members in line. An editor without changes of its own is left alone,
 * as JOSM loads its relation again.
 */
public final class OpenRelationEditors {

    /** What has to be known of an editor. */
    interface Editor {
        /** Returns the data set of the relation, or null once the editor is closed. */
        DataSet dataSet();

        /** Returns the relation as it is in the data set, or null for one that is new. */
        Relation relation();

        /** Returns whether it has changes that were not applied. */
        boolean isDirty();

        MemberTableModel members();
    }

    private record JosmEditor(IRelationEditorActionAccess access) implements Editor {
        @Override
        public DataSet dataSet() {
            MemberTableModel model = access.getMemberTableModel();
            return model == null || model.getLayer() == null
                || !(access.getEditor() instanceof Window w) || !w.isDisplayable() ? null : model.getLayer().getDataSet();
        }

        @Override
        public Relation relation() {
            return access.getEditor().getRelation();
        }

        @Override
        public boolean isDirty() {
            return access.getEditor().isDirtyEditor();
        }

        @Override
        public MemberTableModel members() {
            return access.getMemberTableModel();
        }
    }

    /** The editors that were opened, as long as they are in use. */
    private static final Set<IRelationEditorActionAccess> OPENED = Collections.newSetFromMap(new WeakHashMap<>());

    private OpenRelationEditors() {
    }

    /**
     * Notes an editor that is being made.
     *
     * @param access the editor
     */
    public static void add(IRelationEditorActionAccess access) {
        OPENED.add(access);
    }

    /** Returns the editors that are open on a relation of the data set. */
    static List<Editor> of(DataSet ds) {
        List<Editor> out = new ArrayList<>();
        for (IRelationEditorActionAccess access : OPENED) {
            Editor editor = new JosmEditor(access);
            if (editor.dataSet() == ds) {
                out.add(editor);
            }
        }
        return out;
    }

    /**
     * Returns the command that gives the editors the pieces of a split way.
     *
     * @param editors the editors
     * @param ds the data set the way is in
     * @param split the split
     * @param dropStubs whether a route that starts or ends at the stop position gets only the piece it drives on
     */
    static Command splitCommand(List<Editor> editors, DataSet ds, StopSplit split, boolean dropStubs) {
        return new SplitCommand(editors, ds, split, dropStubs);
    }

    /** Returns the routes that have the way only in an open editor, where that was not applied yet, or in both. */
    static List<Relation> unsavedRoutesWith(List<Editor> editors, Way way) {
        return editors.stream().filter(e -> e.dataSet() == way.getDataSet() && e.isDirty() && e.relation() != null
            && RouteUtils.isPTRoute(e.relation()) && members(e).stream().anyMatch(m -> m.getMember().equals(way)))
            .map(Editor::relation).toList();
    }

    /** Returns the members of the route with both pieces: those in its open editor, if that has changes, else the saved ones. */
    static List<RelationMember> withBothPieces(List<Editor> editors, Relation route, StopSplit split) {
        return split.withBothPieces(editors.stream()
            .filter(e -> e.dataSet() == route.getDataSet() && e.isDirty() && route.equals(e.relation())).findFirst()
            .map(OpenRelationEditors::members).orElseGet(route::getMembers));
    }

    private static List<RelationMember> members(Editor editor) {
        MemberTableModel model = editor.members();
        return IntStream.range(0, model.getRowCount()).mapToObj(model::getValue).toList();
    }

    private static final class SplitCommand extends Command {
        private final List<Editor> editors;
        private final StopSplit split;
        private final boolean dropStubs;
        /** The members of each editor before and after the split, for an undo that brings back exactly the first. */
        private final Map<Editor, List<List<RelationMember>>> changed = new IdentityHashMap<>();

        SplitCommand(List<Editor> editors, DataSet ds, StopSplit split, boolean dropStubs) {
            super(ds);
            this.editors = List.copyOf(editors);
            this.split = split;
            this.dropStubs = dropStubs;
        }

        @Override
        public boolean executeCommand() {
            changed.clear();
            for (Editor editor : editors) {
                if (!isToChange(editor)) {
                    continue;
                }
                List<RelationMember> before = members(editor);
                List<RelationMember> after = split.withBothPieces(before);
                Relation relation = editor.relation();
                if (dropStubs && relation != null && RouteUtils.isPTRoute(relation)) {
                    after = split.withoutStubs(after);
                }
                if (!after.equals(before)) {
                    set(editor, after);
                    changed.put(editor, List.of(before, after));
                }
            }
            return true;
        }

        @Override
        public void undoCommand() {
            for (Editor editor : editors) {
                if (!isToChange(editor)) {
                    continue;
                }
                List<RelationMember> now = members(editor);
                List<List<RelationMember>> known = changed.get(editor);
                List<RelationMember> before = known != null && now.equals(known.get(1)) ? known.get(0) : split.joined(now);
                if (!before.equals(now)) {
                    set(editor, before);
                }
            }
            changed.clear();
        }

        private boolean isToChange(Editor editor) {
            return editor.dataSet() == getAffectedDataSet() && editor.isDirty()
                && members(editor).stream().anyMatch(m -> m.getMember().equals(split.original())
                    || m.getMember().equals(split.added()));
        }

        private static void set(Editor editor, List<RelationMember> members) {
            MemberTableModel model = editor.members();
            Collection<RelationMember> selected = model.getSelectedMembers();
            Relation carrier = new Relation();
            carrier.setMembers(members);
            model.populate(carrier);
            carrier.setMembers(null);
            model.setSelectedMembers(selected);
        }

        @Override
        public void fillModifiedData(Collection<OsmPrimitive> modified, Collection<OsmPrimitive> deleted,
            Collection<OsmPrimitive> added) {
            // only what is in the editors changes
        }

        @Override
        public Collection<? extends OsmPrimitive> getParticipatingPrimitives() {
            return List.of();
        }

        @Override
        public String getDescriptionText() {
            return tr("Update the members in the open relation editors");
        }

        @Override
        public int hashCode() {
            return Objects.hash(super.hashCode(), split, dropStubs);
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj;
        }
    }
}
