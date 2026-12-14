// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTable;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.WayOccurrence;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFixmeTodo;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOsmIntegrator;
import org.openstreetmap.josm.spi.preferences.Config;

/** Edits only the occurrences covered by an identifiable GTFS stop interval. */
final class GtfsStopRepair {
    private static final String REMOVE_WAYS = "pt_assistant.gtfs.extra-stops.remove-ways";

    record Call(String id, List<Integer> rows) {
    }

    record Gap(Call before, Call after, List<String> missing, List<Call> extras) {
    }

    private record Section(int start, int end, List<WayOccurrence> ways) {
    }

    record Replacement(Section target, List<RelationMember> ways, List<RelationMember> stops, int removed) {
    }

    private final Relation relation;
    private final GtfsReferenceChecker.Reference reference;
    private final List<RelationMember> original;
    private final Map<String, String> tags;
    private final List<Call> calls;
    private final Set<Call> extra;
    private final Function<PTStop, String> identify;

    GtfsStopRepair(Relation relation, GtfsReferenceChecker.Reference reference, List<Call> calls,
            List<Call> extra, Function<PTStop, String> identify) {
        this.relation = relation;
        this.reference = reference;
        this.original = List.copyOf(relation.getMembers());
        this.tags = Map.copyOf(relation.getKeys());
        this.calls = calls;
        this.extra = Set.copyOf(extra);
        this.identify = identify;
    }

    static List<Call> calls(Relation route, Function<PTStop, String> identify) {
        List<Integer> rows = new ArrayList<>();
        for (int i = 0; i < route.getMembersCount(); i++) {
            if (PTStop.isPTStop(route.getMember(i))) {
                rows.add(i);
            }
        }
        List<Call> result = new ArrayList<>();
        int cursor = 0;
        for (PTStop stop : new PTRouteDataManager(route).getPTStops()) {
            while (cursor < rows.size() && route.getMember(rows.get(cursor)).getMember() != stop.getMember()) {
                cursor++;
            }
            if (cursor >= rows.size()) {
                break;
            }
            List<Integer> group = new ArrayList<>();
            group.add(rows.get(cursor++));
            if (stop.getPlatform() != null && stop.getStopPosition() != null && cursor < rows.size()) {
                OsmPrimitive other = stop.getMember() == stop.getPlatform() ? stop.getStopPosition() : stop.getPlatform();
                if (route.getMember(rows.get(cursor)).getMember() == other) {
                    group.add(rows.get(cursor++));
                }
            }
            result.add(new Call(identify.apply(stop), List.copyOf(group)));
        }
        return result;
    }

    Command addMissing() {
        return onEdt(() -> {
            OsmDataLayer layer = currentLayer();
            if (layer == null || existingEditor(layer) != null) {
                if (layer != null) {
                    message(tr("Close the relation editor before fixing missing GTFS stops."));
                }
                return null;
            }
            List<Gap> gaps = gaps();
            if (gaps == null) {
                message(tr("Put the existing stops in GTFS order before fixing missing stops."));
                return null;
            }
            List<Command> commands = new ArrayList<>();
            Map<Integer, List<RelationMember>> insertions = new HashMap<>();
            Map<Integer, Replacement> replacements = new HashMap<>();
            Set<OsmPrimitive> added = new LinkedHashSet<>();
            Map<String, Node> created = new HashMap<>();
            var snapshot = reference.snapshot();
            var platforms = GtfsOsmIntegrator.indexPlatformsByRef(layer.data, snapshot.profile());
            Route target = path(relation);
            boolean reviewItinerary = false;
            for (Gap gap : gaps) {
                if (gap.missing().isEmpty()) {
                    continue;
                }
                Replacement replacement = gap.extras().isEmpty() ? findReplacement(target, gap) : null;
                List<RelationMember> members = new ArrayList<>();
                if (replacement != null) {
                    members.addAll(replacement.stops());
                    addReplacement(replacements, replacement);
                } else {
                    for (String id : gap.missing()) {
                        Node position = existingPosition(target, id);
                        if (position != null) {
                            members.add(new RelationMember("stop", position));
                            continue;
                        }
                        GtfsStop stop = snapshot.stops().get(id);
                        OsmPrimitive platform = GtfsOsmIntegrator.findMatchingPlatform(stop, platforms, layer.data);
                        if (platform != null && !id.equals(identify.apply(new PTStop(new RelationMember("platform", platform))))) {
                            platform = null;
                        }
                        if (platform == null && stop != null && stop.hasValidCoords()) {
                            platform = created.computeIfAbsent(id, key -> {
                                Node node = new Node(new LatLon(stop.getLat(), stop.getLon()));
                                node.put("public_transport", "platform");
                                node.put(relation.get("route"), "yes");
                                node.put("gtfs:stop_id", key);
                                if (!stop.getStopName().isBlank()) {
                                    node.put("name", snapshot.profile().normalizeStopName(stop));
                                }
                                node.put("fixme", GtfsFixmeTodo.FIXME_POSITION);
                                commands.add(new AddCommand(layer.data, node));
                                return node;
                            });
                        }
                        if (platform == null) {
                            message(tr("A missing GTFS stop has no matching OSM stop or usable coordinates."));
                            return null;
                        }
                        members.add(new RelationMember("platform", platform));
                    }
                    reviewItinerary = true;
                }
                int at = gap.after() != null ? gap.after().rows().get(0)
                        : calls.isEmpty() ? 0 : lastRow(calls.get(calls.size() - 1)) + 1;
                insertions.computeIfAbsent(at, key -> new ArrayList<>()).addAll(members);
                members.forEach(member -> added.add(member.getMember()));
            }
            if (added.isEmpty()) {
                return null;
            }
            boolean needsReview = reviewItinerary;
            return edit(layer, tr("Add missing GTFS stops"), commands, rewrite(insertions, replacements), () -> {
                layer.data.setSelected(added);
                if (needsReview) {
                    message(tr("The missing stops were added and selected. Review the itinerary where no unique connecting route segment was found."));
                }
                GtfsFixmeTodo.offerLater(layer, created.values());
            });
        });
    }

    Command reviewExtra() {
        return onEdt(() -> {
            OsmDataLayer layer = currentLayer();
            if (layer == null) {
                return null;
            }
            Set<Integer> rows = new HashSet<>();
            extra.forEach(call -> rows.addAll(call.rows()));
            Map<Integer, Replacement> replacements = new HashMap<>();
            List<Gap> gaps = gaps();
            if (gaps != null && existingEditor(layer) == null) {
                Route target = path(relation);
                for (Gap gap : gaps) {
                    if (!gap.extras().isEmpty() && gap.missing().isEmpty()) {
                        Replacement replacement = findReplacement(target, gap);
                        if (replacement != null && replacement.removed() > 0) {
                            addReplacement(replacements, replacement);
                        }
                    }
                }
            }
            int removed = replacements.values().stream().mapToInt(Replacement::removed).sum();
            if (removed > 0 && confirmRemove(removed) && currentLayer() != null && existingEditor(layer) == null) {
                List<RelationMember> updated = rewrite(Map.of(), replacements);
                Set<Integer> updatedRows = new HashSet<>();
                for (int row : rows) {
                    int shift = replacements.values().stream().filter(r -> r.target().end() < row)
                            .mapToInt(r -> r.ways().size() - (r.target().end() - r.target().start() + 1)).sum();
                    updatedRows.add(row + shift);
                }
                return edit(layer, tr("Replace itinerary ways for extra GTFS stops"), new ArrayList<>(), updated,
                        () -> openEditor(layer, updated, updatedRows));
            }
            SwingUtilities.invokeLater(() -> openEditor(layer, original, rows));
            return null;
        });
    }

    private Node existingPosition(Route target, String id) {
        if (target == null) {
            return null;
        }
        List<Node> matches = target.path().stream().flatMap(entry -> entry.ways().stream())
                .flatMap(way -> way.way().getNodes().stream()).distinct()
                .filter(node -> {
                    RelationMember member = new RelationMember("stop", node);
                    return PTStop.isPTStopPosition(member) && id.equals(identify.apply(new PTStop(member)));
                }).limit(2).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private List<Gap> gaps() {
        if (calls.stream().anyMatch(call -> call.id() == null)) {
            return null;
        }
        List<String> expected = reference.entry().variant().getStopIds();
        List<Gap> gaps = new ArrayList<>();
        List<Call> extras = new ArrayList<>();
        Call before = null;
        int cursor = 0;
        for (Call call : calls) {
            if (extra.contains(call)) {
                extras.add(call);
                continue;
            }
            int index = expected.subList(cursor, expected.size()).indexOf(call.id());
            if (index < 0) {
                return null;
            }
            gaps.add(new Gap(before, call, expected.subList(cursor, cursor + index), List.copyOf(extras)));
            extras.clear();
            cursor += index + 1;
            before = call;
        }
        gaps.add(new Gap(before, null, expected.subList(cursor, expected.size()), List.copyOf(extras)));
        return gaps;
    }

    Replacement findReplacement(Route target, Gap gap) {
        if (target == null || (gap.before() == null && gap.after() == null)) {
            return null;
        }
        Section old = section(target, gap.before(), gap.after(), false);
        if (old == null) {
            return null;
        }
        // Every other known stop must remain served by the untouched portion or a retained boundary way.
        Set<Call> covered = new HashSet<>(gap.extras());
        covered.add(gap.before());
        covered.add(gap.after());
        for (Call call : calls) {
            if (!covered.contains(call)) {
                int stopWay = stopWay(target, call);
                boolean removedFromInterior = (gap.before() == null ? stopWay >= old.start() : stopWay > old.start())
                        && (gap.after() == null ? stopWay <= old.end() : stopWay < old.end());
                if (stopWay < 0 || removedFromInterior) {
                    return null;
                }
            }
        }
        List<String> ids = new ArrayList<>();
        if (gap.before() != null) {
            ids.add(gap.before().id());
        }
        ids.addAll(gap.missing());
        if (gap.after() != null) {
            ids.add(gap.after().id());
        }
        Replacement result = null;
        for (Relation donor : relation.getDataSet().getRelations()) {
            if (donor == relation || !donor.isUsable() || donor.hasIncompleteMembers()
                    || !donor.hasTag("type", "route") || !donor.hasTag("route", relation.get("route"))) {
                continue;
            }
            List<Call> donorCalls = calls(donor, identify);
            for (int i = 0; i + ids.size() <= donorCalls.size(); i++) {
                int end = i + ids.size();
                if (gap.before() == null && i != 0 || (gap.after() == null && end != donorCalls.size())
                        || !donorCalls.subList(i, end).stream().map(Call::id).toList().equals(ids)) {
                    continue;
                }
                Route donorPath = path(donor);
                Section candidate = section(donorPath, gap.before() == null ? null : donorCalls.get(i),
                        gap.after() == null ? null : donorCalls.get(end - 1), true);
                if (candidate == null || !sameBoundary(old, candidate, gap)) {
                    continue;
                }
                List<RelationMember> stops = new ArrayList<>();
                boolean served = true;
                for (Call call : donorCalls.subList(i + (gap.before() == null ? 0 : 1), end - (gap.after() == null ? 0 : 1))) {
                    int way = stopWay(donorPath, call);
                    served &= way >= candidate.start() && way <= candidate.end();
                    call.rows().forEach(row -> stops.add(donor.getMember(row)));
                }
                if (!served) {
                    continue;
                }
                List<RelationMember> ways = donor.getMembers().subList(candidate.start(), candidate.end() + 1);
                int removed = old.ways().size();
                List<RelationMember> retained = new ArrayList<>(ways);
                for (WayOccurrence way : old.ways()) {
                    if (retained.remove(original.get(way.memberIndex()))) {
                        removed--;
                    }
                }
                if (!gap.extras().isEmpty() && gap.extras().stream().noneMatch(call -> {
                    int way = stopWay(target, call);
                    return way >= old.start() && way <= old.end() && !ways.contains(original.get(way));
                })) {
                    continue;
                }
                Replacement choice = new Replacement(old, List.copyOf(ways), List.copyOf(stops), removed);
                if (result != null && !result.equals(choice)) {
                    return null;
                }
                result = choice;
            }
        }
        return result;
    }

    static Route path(Relation relation) {
        return ComposedBusRoutes.buildAllPtRoutes(List.of(relation)).routes().stream().findFirst().orElse(null);
    }

    private static int stopWay(Route route, Call call) {
        return route.stops().stream().filter(stop -> call.rows().contains(stop.memberIndex()))
                .mapToInt(stop -> stop.wayMemberIndex()).filter(index -> index >= 0).findFirst().orElse(-1);
    }

    private static Section section(Route route, Call before, Call after, boolean requireConnected) {
        if (route == null) {
            return null;
        }
        List<WayOccurrence> ways = route.path().stream().flatMap(entry -> entry.ways().stream()).toList();
        if (ways.isEmpty()) {
            return null;
        }
        int start = before == null ? ways.get(0).memberIndex() : stopWay(route, before);
        int end = after == null ? ways.get(ways.size() - 1).memberIndex() : stopWay(route, after);
        List<WayOccurrence> slice = ways.stream().filter(way -> way.memberIndex() >= start && way.memberIndex() <= end).toList();
        if (start < 0 || end < start || slice.size() != end - start + 1
                || (requireConnected && slice.stream().anyMatch(way -> way.nodes().size() < 2))) {
            return null;
        }
        for (int i = 1; requireConnected && i < slice.size(); i++) {
            List<Node> previous = slice.get(i - 1).nodes();
            if (!previous.get(previous.size() - 1).equals(slice.get(i).nodes().get(0))) {
                return null;
            }
        }
        return new Section(start, end, slice);
    }

    private static boolean sameBoundary(Section old, Section candidate, Gap gap) {
        return (gap.before() == null || sameWay(old.ways().get(0), candidate.ways().get(0)))
                && (gap.after() == null || sameWay(old.ways().get(old.ways().size() - 1),
                        candidate.ways().get(candidate.ways().size() - 1)));
    }

    private static boolean sameWay(WayOccurrence first, WayOccurrence second) {
        return first.way() == second.way() && first.nodes().equals(second.nodes())
                && !first.way().isClosed();
    }

    /** Preserve shared boundary members so adjacent repairs can meet on the same way. */
    private void addReplacement(Map<Integer, Replacement> replacements, Replacement replacement) {
        int start = replacement.target().start();
        int end = replacement.target().end();
        List<RelationMember> ways = replacement.ways();
        int first = 0;
        int last = ways.size();
        while (start <= end && first < last && original.get(start).equals(ways.get(first))) {
            start++;
            first++;
        }
        while (start <= end && first < last && original.get(end).equals(ways.get(last - 1))) {
            end--;
            last--;
        }
        if (start <= end || first < last) {
            replacements.put(start, new Replacement(new Section(start, end, List.of()), ways.subList(first, last),
                    replacement.stops(), replacement.removed()));
        }
    }

    private List<RelationMember> rewrite(Map<Integer, List<RelationMember>> insertions, Map<Integer, Replacement> replacements) {
        List<RelationMember> result = new ArrayList<>();
        for (int i = 0; i <= original.size(); i++) {
            result.addAll(insertions.getOrDefault(i, List.of()));
            Replacement replacement = replacements.get(i);
            if (replacement != null) {
                result.addAll(replacement.ways());
                if (replacement.target().end() >= i) {
                    i = replacement.target().end();
                    continue;
                }
            }
            if (i < original.size()) {
                result.add(original.get(i));
            }
        }
        return result;
    }

    private Command edit(OsmDataLayer layer, String title, List<Command> commands, List<RelationMember> members, Runnable after) {
        Relation updated = new Relation(relation);
        updated.setMembers(members);
        commands.add(new ChangeCommand(relation, updated));
        return new SequenceCommand(title, commands) {
            private boolean applied;

            @Override
            public boolean executeCommand() {
                if ((!applied && (currentLayer() != layer) || existingEditor(layer) != null) || !super.executeCommand()) {
                    return false;
                }
                if (!applied) {
                    applied = true;
                    SwingUtilities.invokeLater(after);
                }
                return true;
            }
        };
    }

    private OsmDataLayer currentLayer() {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null || relation.getDataSet() != layer.data || !relation.isUsable()) {
            return null;
        }
        if (!relation.getMembers().equals(original) || !relation.getKeys().equals(tags)) {
            return null;
        }
        return layer;
    }

    private RelationEditor existingEditor(OsmDataLayer layer) {
        return RelationDialogManager.getRelationDialogManager().getEditorForRelation(layer, relation);
    }

    private void openEditor(OsmDataLayer layer, List<RelationMember> members, Set<Integer> rows) {
        if (MainApplication.getLayerManager().getEditLayer() != layer || !relation.getMembers().equals(members)) {
            return;
        }
        List<RelationMember> selected = rows.stream().sorted().map(members::get).toList();
        layer.data.setSelected(selected.stream().map(RelationMember::getMember).toList());
        RelationEditor editor = existingEditor(layer);
        if (editor == null) {
            editor = RelationEditor.getEditor(layer, relation, selected);
        }
        selectRows(editor, relation, rows);
        editor.setVisible(true);
        editor.toFront();
    }

    private static void selectRows(Container container, Relation relation, Set<Integer> rows) {
        selectRows(container, relation, rows, true);
    }

    /** Selects {@code rows} in the member table of the relation editor {@code container}. */
    static void selectRows(Container container, Relation relation, Set<Integer> rows, boolean replace) {
        for (Component component : container.getComponents()) {
            if (component instanceof MemberTable table) {
                if (table.getModel() instanceof MemberTableModel model && model.hasSameMembersAs(relation)) {
                    if (replace) {
                        table.clearSelection();
                    }
                    rows.forEach(row -> table.addRowSelectionInterval(row, row));
                    rows.stream().min(Integer::compareTo).ifPresent(table::makeMemberVisible);
                }
            } else if (component instanceof Container child) {
                selectRows(child, relation, rows, replace);
            }
        }
    }

    private static int lastRow(Call call) {
        return call.rows().get(call.rows().size() - 1);
    }

    private static boolean confirmRemove(int count) {
        String preference = Config.getPref().get(REMOVE_WAYS, "ask");
        if (!"ask".equals(preference)) {
            return "yes".equals(preference);
        }
        JCheckBox remember = new JCheckBox(tr("Remember this choice"));
        Object[] contents = {
            trn("A GTFS variant segment bypasses {0} itinerary way member. Replace that section of the route?",
                "A GTFS variant segment bypasses {0} itinerary way members. Replace that section of the route?",
                count, count),
            remember
        };
        int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), contents,
                tr("Extra GTFS stops"), JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (remember.isSelected() && (answer == JOptionPane.YES_OPTION || answer == JOptionPane.NO_OPTION)) {
            Config.getPref().put(REMOVE_WAYS, answer == JOptionPane.YES_OPTION ? "yes" : "no");
        }
        return answer == JOptionPane.YES_OPTION;
    }

    private static void message(String text) {
        JOptionPane.showMessageDialog(MainApplication.getMainFrame(), text, tr("GTFS stop repair"),
                JOptionPane.INFORMATION_MESSAGE);
    }

    private static Command onEdt(Supplier<Command> action) {
        AtomicReference<Command> result = new AtomicReference<>();
        GuiHelper.runInEDTAndWait(() -> result.set(action.get()));
        return result.get();
    }
}
