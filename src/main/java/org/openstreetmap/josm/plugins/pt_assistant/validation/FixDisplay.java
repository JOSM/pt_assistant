// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.swing.Timer;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.RoutingAction;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;
import org.openstreetmap.josm.tools.Utils;

/**
 * Shows the mapper what a fix of the validator did: the objects it is about are selected and zoomed to, the relation
 * editor shows the route with those members selected, and a message says what changed. An editor that is already
 * open for the route comes to the front. Several errors can be fixed in one go, so this is done once, shortly after
 * the last fix.
 */
public final class FixDisplay {

    /** With more routes than this, no editors are opened: the routes are selected and named in the message. */
    static final int MAX_EDITORS = 3;
    /** How long to wait for another fix, in milliseconds. */
    static final int DELAY_MS = 300;

    /**
     * What a command did to the members of a route.
     *
     * @param rows the rows of the members that were added, moved or given another role
     * @param primitives those members, and the ones that were removed
     */
    record Difference(Set<Integer> rows, Set<OsmPrimitive> primitives, int added, int removed, int moved, int roles) {

        /** Compares the members before and after. */
        static Difference between(List<RelationMember> before, List<RelationMember> after) {
            int start = 0;
            while (start < before.size() && start < after.size() && before.get(start).equals(after.get(start))) {
                start++;
            }
            int endBefore = before.size();
            int endAfter = after.size();
            while (endBefore > start && endAfter > start && before.get(endBefore - 1).equals(after.get(endAfter - 1))) {
                endBefore--;
                endAfter--;
            }
            // the longest run of members that kept their order: the others are what changed
            int n = endBefore - start;
            int m = endAfter - start;
            int[][] same = new int[n + 1][m + 1];
            for (int i = n - 1; i >= 0; i--) {
                for (int k = m - 1; k >= 0; k--) {
                    same[i][k] = before.get(start + i).getMember() == after.get(start + k).getMember()
                        ? 1 + same[i + 1][k + 1] : Math.max(same[i + 1][k], same[i][k + 1]);
                }
            }
            Set<Integer> rows = new TreeSet<>();
            Set<OsmPrimitive> primitives = new LinkedHashSet<>();
            Map<OsmPrimitive, Integer> gone = new HashMap<>();
            List<Integer> fresh = new ArrayList<>();
            int roles = 0;
            int i = 0;
            int k = 0;
            while (i < n || k < m) {
                if (i < n && k < m && before.get(start + i).getMember() == after.get(start + k).getMember()) {
                    if (!before.get(start + i).equals(after.get(start + k))) {
                        roles++;
                        rows.add(start + k);
                        primitives.add(after.get(start + k).getMember());
                    }
                    i++;
                    k++;
                } else if (k >= m || (i < n && same[i + 1][k] >= same[i][k + 1])) {
                    gone.merge(before.get(start + i++).getMember(), 1, Integer::sum);
                } else {
                    fresh.add(start + k++);
                }
            }
            int added = 0;
            int moved = 0;
            for (int row : fresh) {
                OsmPrimitive p = after.get(row).getMember();
                rows.add(row);
                primitives.add(p);
                if (gone.getOrDefault(p, 0) > 0) {
                    moved++;
                    gone.merge(p, -1, Integer::sum);
                } else {
                    added++;
                }
            }
            int removed = 0;
            for (Map.Entry<OsmPrimitive, Integer> entry : gone.entrySet()) {
                if (entry.getValue() > 0) {
                    removed += entry.getValue();
                    primitives.add(entry.getKey());
                }
            }
            return new Difference(rows, primitives, added, removed, moved, roles);
        }

        /** Says what changed, in a few words. */
        String describe() {
            List<String> parts = new ArrayList<>();
            if (added > 0) {
                parts.add(trn("{0} member added", "{0} members added", added, added));
            }
            if (removed > 0) {
                parts.add(trn("{0} member removed", "{0} members removed", removed, removed));
            }
            if (moved > 0) {
                parts.add(trn("{0} member moved", "{0} members moved", moved, moved));
            }
            if (roles > 0) {
                parts.add(trn("{0} role changed", "{0} roles changed", roles, roles));
            }
            return parts.isEmpty() ? tr("nothing had to be changed") : String.join(", ", parts);
        }
    }

    /** What is to be shown of one route. */
    private static final class Entry {
        private final Set<OsmPrimitive> primitives = new LinkedHashSet<>();
        /** The members when the first fix began; null if no fix changed the route. */
        private List<RelationMember> before;
    }

    /** Only used on the event dispatch thread. */
    private static final Map<Relation, Entry> PENDING = new LinkedHashMap<>();
    /** The warnings that the routing helper is for, with the ways to start at. Only used on the event dispatch thread. */
    private static final Map<TestError, List<Way>> FOR_HELPER = new LinkedHashMap<>();
    private static final Timer TIMER = new Timer(DELAY_MS, event -> {
        flush();
        startHelper();
    });

    static {
        TIMER.setRepeats(false);
    }

    private FixDisplay() {
    }

    /**
     * Has the result of a command shown after it is executed for the first time; not when it is redone.
     *
     * @param command the command, may be null
     * @param routes the routes it changes
     * @return the command to execute instead, or null if there was none
     */
    static Command showAfter(Command command, Collection<Relation> routes) {
        return command == null ? null : new ShownCommand(command, routes);
    }

    /** A command that shows what it did. */
    private static final class ShownCommand extends SequenceCommand {
        private final List<Relation> routes;
        private boolean shown;

        ShownCommand(Command command, Collection<Relation> routes) {
            super(command.getAffectedDataSet(), command.getDescriptionText(), List.of(command), false);
            this.routes = List.copyOf(routes);
        }

        @Override
        public boolean executeCommand() {
            Map<Relation, List<RelationMember>> before = new LinkedHashMap<>();
            if (!shown) {
                routes.forEach(route -> before.put(route, route.getMembers()));
            }
            boolean done = super.executeCommand();
            if (done && !shown) {
                shown = true;
                GuiHelper.runInEDT(() -> before.forEach((route, members) -> {
                    Entry entry = PENDING.computeIfAbsent(route, key -> new Entry());
                    if (entry.before == null) {
                        entry.before = members;
                    }
                    TIMER.restart();
                }));
            }
            return done;
        }
    }

    /** Shows a route in the relation editor, and selects and zooms to the given objects. */
    static void show(Relation route, Collection<? extends OsmPrimitive> primitives) {
        GuiHelper.runInEDT(() -> {
            PENDING.computeIfAbsent(route, key -> new Entry()).primitives.addAll(primitives);
            TIMER.restart();
        });
    }

    /** Shows the route of a warning in the relation editor with these ways selected, and starts the routing helper there. */
    static void startHelper(TestError error, Collection<Way> ways) {
        // in the queue behind the task of JOSM that fixes the warnings: that may have others to fix, and takes them off the list
        MainApplication.worker.submit(() -> GuiHelper.runInEDT(() -> {
            FOR_HELPER.put(error, List.copyOf(ways));
            TIMER.restart();
        }));
    }

    private static void startHelper() {
        Map<TestError, List<Way>> waiting = new LinkedHashMap<>(FOR_HELPER);
        FOR_HELPER.clear();
        waiting.keySet().removeIf(error -> !routeOf(error).isUsable() || layerOf(routeOf(error)) == null);
        if (waiting.isEmpty()) {
            return;
        }
        putBack(waiting.keySet());
        // with several warnings of a route: at the first one
        Map.Entry<TestError, List<Way>> first = waiting.entrySet().iterator().next();
        String problem = waiting.keySet().stream().map(FixDisplay::routeOf).distinct().count() > 1
            ? tr("The routing helper was not started, as it works on one route at a time. Fix the routes one by one.")
            : startHelper(routeOf(first.getKey()), first.getValue());
        if (problem != null) {
            new Notification(problem).show();
        }
    }

    /** Puts warnings back on the list, as nothing is fixed yet. {@link RouteErrorReevaluator} takes them off when it is. */
    private static void putBack(Collection<TestError> errors) {
        Set<OsmDataLayer> layers = new LinkedHashSet<>();
        for (TestError error : errors) {
            OsmDataLayer layer = layerOf(routeOf(error));
            error.updateIgnored();
            if (!layer.validationErrors.contains(error)) {
                layer.validationErrors.add(error);
            }
            layers.add(layer);
        }
        layers.forEach(OnewayValidationReevaluator::refreshValidatorPane);
    }

    private static Relation routeOf(TestError error) {
        return (Relation) error.getPrimitives().iterator().next();
    }

    /** Starts the routing helper in the editor of a route; returns what the mapper has to know if that is not possible. */
    private static String startHelper(Relation route, List<Way> ways) {
        List<Way> there = ways.stream().filter(way -> way.isUsable() && way.getDataSet() == route.getDataSet()).toList();
        openEditor(layerOf(route), route, SegmentChecker.memberRows(route, there));
        select(route.getDataSet(), there.isEmpty() ? List.of(route) : there);
        RelationEditor editor = RelationDialogManager.getRelationDialogManager().getEditorForRelation(layerOf(route), route);
        if (editor == null || editor.isDirtyEditor()) {
            return tr("The relation editor of {0} has changes that are not applied yet. Apply or cancel them, and then start "
                + "the routing helper there.", name(route));
        }
        return RoutingAction.startIn(editor) ? null : tr("The routing helper cannot be used for {0}.", name(route));
    }

    /** Selects objects, and zooms to them if their layer is the one that is edited. */
    private static void select(DataSet data, Collection<? extends OsmPrimitive> primitives) {
        data.setSelected(primitives);
        if (MainApplication.isDisplayingMapView() && data == MainApplication.getLayerManager().getEditDataSet()) {
            AutoScaleAction.zoomTo(primitives);
        }
    }

    /** Tells the mapper that a fix did nothing, because the route is not any more as it was validated. */
    static void nothingChanged(Relation route) {
        GuiHelper.runInEDT(() -> new Notification(tr("{0} was not changed: it is no longer as it was when it was "
            + "validated. Validate it again.", name(route))).show());
    }

    private static void flush() {
        Map<Relation, Entry> work = new LinkedHashMap<>(PENDING);
        PENDING.clear();
        work.keySet().removeIf(route -> !route.isUsable() || layerOf(route) == null);
        Map<DataSet, Set<OsmPrimitive>> selection = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        boolean open = work.size() <= MAX_EDITORS;
        work.forEach((route, entry) -> {
            Set<OsmPrimitive> primitives = new LinkedHashSet<>(entry.primitives);
            Set<Integer> rows = new TreeSet<>();
            if (entry.before != null) {
                Difference difference = Difference.between(entry.before, route.getMembers());
                primitives.addAll(difference.primitives());
                rows.addAll(difference.rows());
                lines.add(tr("{0}: {1}", name(route), difference.describe()));
            }
            rows.addAll(SegmentChecker.memberRows(route, entry.primitives));
            primitives.removeIf(p -> !p.isUsable() || p.getDataSet() != route.getDataSet());
            Set<OsmPrimitive> selected = selection.computeIfAbsent(route.getDataSet(), key -> new LinkedHashSet<>());
            selected.addAll(primitives);
            if (!open || primitives.isEmpty()) {
                selected.add(route);
            }
            if (open && !openEditor(layerOf(route), route, rows)) {
                lines.add(tr("The relation editor of {0} has changes that are not applied yet, so it does not show what "
                    + "the fix changed.", name(route)));
            }
            PTAssistantLayerManager.PTLM.getLayer().repaint(route);
        });
        selection.forEach(FixDisplay::select);
        if (!lines.isEmpty()) {
            new Notification("<html>" + String.join("<br>", summary(lines)) + "</html>").show();
        }
    }

    /** Returns the lines as HTML, not more than fit in a message. */
    private static List<String> summary(List<String> lines) {
        int most = 10;
        List<String> out = new ArrayList<>(lines.stream().limit(most).map(Utils::escapeReservedCharactersHTML).toList());
        int more = lines.size() - most;
        if (more > 0) {
            out.add(trn("and {0} more", "and {0} more", more, more));
        }
        return out;
    }

    /**
     * Opens the relation editor of a route with members selected, or brings the one that is open to the front.
     *
     * @param layer the layer of the route
     * @param route the route
     * @param rows the rows of the members to select
     * @return false if the editor has changes that are not applied: it then keeps showing those
     */
    static boolean openEditor(OsmDataLayer layer, Relation route, Set<Integer> rows) {
        return openEditor(layer, route, rows, true);
    }

    /**
     * Opens the relation editor of a route with members selected, or brings the one that is open to the front.
     *
     * @param layer the layer of the route
     * @param route the route
     * @param rows the rows of the members to select
     * @param focus whether the editor gets the keyboard
     * @return false if the editor has changes that are not applied: it then keeps showing those
     */
    public static boolean openEditor(OsmDataLayer layer, Relation route, Set<Integer> rows, boolean focus) {
        RelationEditor editor = RelationDialogManager.getRelationDialogManager().getEditorForRelation(layer, route);
        boolean unapplied = false;
        if (editor == null) {
            editor = RelationEditor.getEditor(layer, route, rows.stream().map(route::getMember).toList());
        } else if (editor.isDirtyRelation()) {
            // the route is not as it was when the editor was filled
            unapplied = editor.isDirtyEditor();
            if (!unapplied) {
                editor.reloadDataFromRelation();
            }
        }
        boolean autoFocus = editor.isAutoRequestFocus();
        editor.setAutoRequestFocus(focus);
        editor.setVisible(true);
        editor.toFront();
        editor.setAutoRequestFocus(autoFocus);
        if (focus) {
            editor.requestFocus();
        }
        GtfsStopRepair.selectRows(editor, route, rows, true);
        return !unapplied;
    }

    /** Returns the data layer of the route, or null. */
    public static OsmDataLayer layerOf(Relation route) {
        return MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
            .filter(layer -> layer.data == route.getDataSet()).findFirst().orElse(null);
    }

    private static String name(Relation route) {
        String name = route.hasKey("name") ? route.get("name") : route.get("ref");
        return name == null ? tr("Relation {0}", Long.toString(route.getUniqueId())) : name;
    }
}
