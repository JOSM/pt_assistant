// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import javax.swing.Action;

import org.openstreetmap.josm.gui.dialogs.relation.actions.DownloadIncompleteMembersAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.DownloadSelectedIncompleteMembersAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.EditAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.MoveDownAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.MoveUpAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.RemoveAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.ReverseAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.SortAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.SortBelowAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ExtractRelationMembersToNewRelationAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.RoutingAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SortPTRouteMembersAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SuggestStopsAction;

/**
 * Where the buttons for the members go in the tab with the ways and the stops, in the order in which they are shown.
 */
public enum EditorButton {
    /** Downloads members. */
    DOWNLOAD(Bar.RELATION, 0),
    /** Shows the GPX track of the route. */
    GPX(Bar.RELATION, 1),
    /** Something else that is about the relation as a whole. */
    RELATION(Bar.RELATION, 2),

    /** Moves the selected members. */
    MOVE(Bar.WAYS, 0),
    /** Goes to a gap between the ways. */
    GAP(Bar.WAYS, 1),
    /** The routing helper. */
    ROUTING(Bar.WAYS, 1),
    /** Sorts from the selected member on. */
    SORT_BELOW(Bar.WAYS, 1),
    /** Changes the ways with the GPX track. */
    WAYS_ALONG_GPX(Bar.WAYS, 1),
    /** Reverses the selected members. */
    REVERSE(Bar.WAYS, 2),
    /** Puts the selected members in another relation. */
    EXTRACT(Bar.WAYS, 2),
    /** A button that is not known here, such as that of another plugin. */
    OTHER(Bar.WAYS, 3),

    /** Removes the selected members. */
    REMOVE(Bar.WAYS_BOTTOM, 0),
    /** Sorts all members. */
    SORT_ALL(Bar.WAYS_BOTTOM, 0),
    /** Edits a member that is a relation. */
    EDIT(Bar.WAYS_BOTTOM, 0),

    /** Goes to the first or the last stop. */
    END_STOP(Bar.STOPS, 0),
    /** Sorts the stops, and the ways too. */
    SORT_STOPS(Bar.STOPS, 1),
    /** Adds stops along the ways. */
    ADD_STOPS(Bar.STOPS, 1),
    /** Adds the ways next to the stops. */
    ADD_WAYS(Bar.STOPS, 1),
    /** Changes the stops with the timetable. */
    UPDATE_STOPS(Bar.STOPS, 1);

    /** The bars with buttons. */
    enum Bar {
        /** At the top of the window. */
        RELATION,
        /** Left of the ways. */
        WAYS,
        /** Left of the ways, at the bottom. */
        WAYS_BOTTOM,
        /** Right of the stops. */
        STOPS
    }

    /** An action that knows where its button goes. */
    @FunctionalInterface
    public interface Placed {
        /**
         * Returns where the button goes.
         *
         * @return the place
         */
        EditorButton place();
    }

    private final Bar bar;
    private final int group;

    EditorButton(Bar bar, int group) {
        this.bar = bar;
        this.group = group;
    }

    Bar bar() {
        return bar;
    }

    /** Returns the number of the group in the bar; there is a gap between two groups. */
    int group() {
        return group;
    }

    static EditorButton of(Action action) {
        if (action instanceof Placed placed) {
            return placed.place();
        } else if (action instanceof DownloadIncompleteMembersAction || action instanceof DownloadSelectedIncompleteMembersAction) {
            return DOWNLOAD;
        } else if (action instanceof OpenPtEditorAction) {
            return RELATION;
        } else if (action instanceof MoveUpAction || action instanceof MoveDownAction) {
            return MOVE;
        } else if (action instanceof RoutingAction) {
            return ROUTING;
        } else if (action instanceof SortBelowAction) {
            return SORT_BELOW;
        } else if (action instanceof ReverseAction) {
            return REVERSE;
        } else if (action instanceof ExtractRelationMembersToNewRelationAction) {
            return EXTRACT;
        } else if (action instanceof SortAction) {
            return SORT_ALL;
        } else if (action instanceof EditAction) {
            return EDIT;
        } else if (action instanceof RemoveAction) {
            return REMOVE;
        } else if (action instanceof SortPTRouteMembersAction) {
            return SORT_STOPS;
        } else if (action instanceof SuggestStopsAction) {
            return ADD_STOPS;
        }
        return OTHER;
    }
}
