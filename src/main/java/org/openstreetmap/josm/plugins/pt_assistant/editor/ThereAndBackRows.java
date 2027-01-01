// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Split;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Use;

/** The rows in which the ways there and back are next to each other. */
final class ThereAndBackRows {
    /** What is in a row. */
    enum Kind {
        /** One member, which is not of one direction only. */
        BOTH,
        /** A way there, a way back, or one of each. */
        SPLIT,
        /** The place where the directions part. */
        PART,
        /** The place where they join again. */
        JOIN
    }

    /**
     * A row.
     *
     * @param kind what is in it
     * @param left the index of the member that is taken both ways or there; -1 for none
     * @param right the index of the member that is taken back; -1 for none
     * @param split the stretch where the directions are not the same; null outside of these
     */
    record Row(Kind kind, int left, int right, Split split) {
        /** Returns the member in a column, -1 for none. */
        int member(int column) {
            return column == 0 || kind == Kind.BOTH ? left : right;
        }

        /** Returns in which direction the ways in a column are taken. */
        Use use(int column, ThereAndBack route) {
            if (member(column) >= 0) {
                return route.use(member(column));
            }
            return isWhole() ? Use.OTHER : column == 0 ? Use.THERE : Use.BACK;
        }

        /** Returns whether the row is not divided in two columns. */
        boolean isWhole() {
            return kind != Kind.SPLIT;
        }
    }

    private ThereAndBackRows() {
        // only static methods
    }

    /** Arranges the members in rows. */
    static List<Row> of(ThereAndBack route) {
        List<Row> rows = new ArrayList<>();
        int next = 0;
        for (Split split : route.splits()) {
            int first = Math.min(first(split.there()), first(split.back()));
            int last = Math.max(last(split.there()), last(split.back()));
            addWhole(rows, next, first);
            rows.add(new Row(Kind.PART, -1, -1, split));
            for (int i = 0; i < Math.max(split.there().size(), split.back().size()); i++) {
                rows.add(new Row(Kind.SPLIT, get(split.there(), i), get(split.back(), i), split));
            }
            // members that are no ways of the route, such as guideposts, can be listed between those
            for (int i = first; i <= last; i++) {
                if (route.use(i) == Use.OTHER) {
                    rows.add(new Row(Kind.BOTH, i, -1, null));
                }
            }
            rows.add(new Row(Kind.JOIN, -1, -1, split));
            next = last + 1;
        }
        addWhole(rows, next, route.members().size());
        return rows;
    }

    private static void addWhole(List<Row> rows, int from, int to) {
        for (int i = from; i < to; i++) {
            rows.add(new Row(Kind.BOTH, i, -1, null));
        }
    }

    private static int first(List<Integer> members) {
        return members.isEmpty() ? Integer.MAX_VALUE : members.get(0);
    }

    private static int last(List<Integer> members) {
        return members.isEmpty() ? -1 : members.get(members.size() - 1);
    }

    private static int get(List<Integer> members, int i) {
        return i < members.size() ? members.get(i) : -1;
    }
}
