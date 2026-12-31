// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.actions.DeleteAction;
import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.DeleteCommand;
import org.openstreetmap.josm.command.SelectCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.TagCollection;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.conflict.tags.CombinePrimitiveResolverDialog;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFixmeTodo;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.AlphanumComparator;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;
import org.openstreetmap.josm.tools.UserCancelException;

/**
 * Moves the details of a platform that is mapped as a node, such as a stop made from GTFS, to the platform that is
 * mapped as a way or an area. The way or area also takes the place of the node in the routes and stop areas.
 */
public class TransferToPlatformWayAction extends JosmAction {

    private static final String PUBLIC_TRANSPORT = "public_transport";
    private static final String PLATFORM = "platform";
    private static final String ROUTE_REF = "route_ref";
    /** Tells what kind of object the node is besides a stop: such a tag stays, and the node with it. */
    private static final Set<String> OTHER_FEATURES = Set.of("highway", "railway", "amenity", "shelter_type", "advertising",
        "barrier", "emergency", "historic", "leisure", "man_made", "natural", "power", "shop", "tourism");
    private static final Set<String> MODES = Set.of("bus", "coach", "trolleybus", "share_taxi", "tram", "light_rail",
        "subway", "train", "monorail", "ferry");

    /** The two selected objects. */
    record Pair(Node node, OsmPrimitive platform) {
    }

    /** Creates the action. */
    public TransferToPlatformWayAction() {
        super(tr("Transfer details of platform node to platform way or area"), "icons/transfertags",
            tr("Select a platform node, and the way or area of the same platform: moves the tags to the way or area, "
                + "which also takes the place of the node in the routes and stop areas"),
            Shortcut.registerShortcut("pt_assistant:transfertoplatformway",
                tr("Public Transport: {0}", tr("Transfer details of platform node to platform way or area")),
                KeyEvent.CHAR_UNDEFINED, Shortcut.NONE), true, "pt_assistant/transfertoplatformway", true);
    }

    @Override
    protected void updateEnabledState() {
        updateEnabledStateOnCurrentSelection();
    }

    @Override
    protected void updateEnabledState(Collection<? extends OsmPrimitive> selection) {
        setEnabled(pair(selection) != null);
    }

    /** Returns the platform node and the platform way or area, or null if something else is selected. */
    static Pair pair(Collection<? extends OsmPrimitive> selection) {
        if (selection == null || selection.size() != 2) {
            return null;
        }
        Node node = null;
        OsmPrimitive platform = null;
        for (OsmPrimitive p : selection) {
            if (p.isDeleted() || p.isIncomplete() || StopUtils.isStopPosition(p)) {
                return null;
            }
            if (p instanceof Node n) {
                node = StopUtils.verifyStopAreaPlatform(n) || n.hasTag("railway", "tram_stop") ? n : null;
            } else if (p instanceof Way || (p instanceof Relation r && r.isMultipolygon())) {
                platform = p.hasTag(PUBLIC_TRANSPORT, PLATFORM) || p.hasTag("highway", PLATFORM)
                    || p.hasTag("railway", PLATFORM) ? p : null;
            }
        }
        return node == null || platform == null ? null : new Pair(node, platform);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet ds = getLayerManager().getEditDataSet();
        Pair pair = ds == null ? null : pair(ds.getSelected());
        if (pair == null) {
            new Notification(tr("Select one platform that is a node, and one that is a way or an area.")).show();
            return;
        }
        try {
            Map<String, String> chosen = askForConflicts(pair);
            // objects that use the node may not have been downloaded: JOSM asks, as it does when deleting it by hand
            if (!pair.node().isNew() && isLeftOver(pair.node())
                && !DeleteAction.checkAndConfirmOutlyingDelete(Collections.singleton(pair.node()), null)) {
                return;
            }
            UndoRedoHandler.getInstance().add(transferCommand(pair, chosen, OpenRelationEditors.of(ds)));
        } catch (UserCancelException ex) {
            Logging.trace(ex);
        }
    }

    /** Lets the mapper choose where both have another value. Returns the choice, with an empty value for a tag to remove. */
    private static Map<String, String> askForConflicts(Pair pair) throws UserCancelException {
        Map<String, Set<String>> conflicts = conflicts(pair);
        if (conflicts.isEmpty()) {
            return Map.of();
        }
        // copies with only these tags, and without the relations, about which there is nothing to choose
        Node one = new Node();
        Node other = new Node();
        conflicts.keySet().forEach(key -> {
            one.put(key, pair.node().get(key));
            other.put(key, pair.platform().get(key));
        });
        List<OsmPrimitive> both = List.of(one, other);
        List<Command> commands = CombinePrimitiveResolverDialog.launchIfNecessary(
            TagCollection.unionOfAllPrimitives(both), both, List.of(pair.platform()));
        Map<String, String> chosen = new HashMap<>();
        for (Command c : commands) {
            if (c instanceof ChangePropertyCommand change) {
                change.getTags().forEach((k, v) -> chosen.put(k, v == null ? "" : v));
            }
        }
        // one that is not there would be the value the platform had already
        conflicts.keySet().forEach(key -> chosen.putIfAbsent(key, pair.platform().get(key)));
        return chosen;
    }

    /** Returns the tags of the node that belong to the stop, so that they go to the platform. */
    private static Map<String, String> movedTags(Node node) {
        Map<String, String> tags = new TreeMap<>(node.getKeys());
        tags.keySet().removeAll(OTHER_FEATURES);
        tags.remove(PUBLIC_TRANSPORT);
        tags.remove("fixme", GtfsFixmeTodo.FIXME_POSITION);
        return tags;
    }

    /** Returns the tags of the node that say something about another thing than the stop, and stay. */
    private static Map<String, String> stayingTags(Node node) {
        Map<String, String> tags = new TreeMap<>(node.getKeys());
        tags.keySet().retainAll(OTHER_FEATURES);
        tags.remove("highway", "bus_stop");
        tags.remove("highway", PLATFORM);
        tags.remove("railway", "tram_stop");
        tags.remove("railway", PLATFORM);
        return tags;
    }

    /** Returns whether nothing is left of the node once its stop is elsewhere. */
    static boolean isLeftOver(Node node) {
        return stayingTags(node).isEmpty() && node.getReferrers().stream()
            .allMatch(p -> p.isDeleted() || (p instanceof Relation r && !r.isMultipolygon()));
    }

    /** Returns whether the node is on the road or track itself, where the vehicles stop. */
    private static boolean isOnRoad(Node node) {
        return node.getParentWays().stream().anyMatch(w -> !w.isDeleted()
            && (RouteUtils.isWaySuitableForPublicTransport(w) || RouteUtils.isFerryOrAerialway(w)));
    }

    /** Returns the tags of which both have another value. The line numbers are no conflict: those are put together. */
    static Map<String, Set<String>> conflicts(Pair pair) {
        Map<String, Set<String>> out = new TreeMap<>();
        movedTags(pair.node()).forEach((key, value) -> {
            String there = pair.platform().get(key);
            if (there != null && !there.equals(value) && !ROUTE_REF.equals(key)) {
                out.put(key, Set.of(value, there));
            }
        });
        return out;
    }

    /**
     * Returns the command that moves everything from the node to the platform.
     *
     * @param pair the node and the platform
     * @param chosen the values for the {@link #conflicts}, empty to remove a tag
     * @param editors the open relation editors, of which the members that were not applied yet are changed too
     * @return the command
     */
    static Command transferCommand(Pair pair, Map<String, String> chosen, List<OpenRelationEditors.Editor> editors) {
        Node node = pair.node();
        OsmPrimitive platform = pair.platform();
        DataSet ds = node.getDataSet();
        boolean onRoad = isOnRoad(node);

        Map<String, String> tags = movedTags(node);
        String lines = platform.get(ROUTE_REF);
        if (lines != null && tags.containsKey(ROUTE_REF)) {
            tags.put(ROUTE_REF, together(lines, tags.get(ROUTE_REF)));
        }
        for (String key : conflicts(pair).keySet()) {
            if (!chosen.containsKey(key)) {
                throw new IllegalArgumentException("No value chosen for " + key);
            }
            tags.put(key, chosen.get(key));
        }
        tags.put(PUBLIC_TRANSPORT, PLATFORM);

        List<Command> commands = new ArrayList<>();
        commands.add(new ChangePropertyCommand(List.of(platform), tags));
        for (Relation relation : node.referrers(Relation.class).filter(r -> !r.isDeleted() && !r.isMultipolygon())
            .toList()) {
            List<RelationMember> members = replaced(relation, relation.getMembers(), node, platform, onRoad);
            if (!members.equals(relation.getMembers())) {
                commands.add(new ChangeMembersCommand(relation, members));
            }
        }
        commands.add(OpenRelationEditors.replaceCommand(editors, ds, node,
            (relation, members) -> replaced(relation, members, node, platform, onRoad)));
        if (isLeftOver(node)) {
            commands.add(new DeleteCommand(ds, node));
        } else {
            commands.add(new ChangePropertyCommand(List.of(node), tagsOfRest(node, onRoad)));
        }
        commands.add(new SelectCommand(ds, Collections.singleton(platform)));
        return new SequenceCommand(tr("Transfer details of platform node to platform way or area"), commands);
    }

    /** Returns the change of the tags of a node that stays: where it is on the road, the vehicles still stop there. */
    private static Map<String, String> tagsOfRest(Node node, boolean onRoad) {
        Map<String, String> staying = stayingTags(node);
        Map<String, String> change = new HashMap<>();
        for (String key : node.getKeys().keySet()) {
            if (!staying.containsKey(key) && !(onRoad && MODES.contains(key))) {
                change.put(key, null);
            }
        }
        if (onRoad) {
            change.put(PUBLIC_TRANSPORT, "stop_position");
            if (node.hasTag("highway", "bus_stop")) {
                change.put("bus", "yes");
            }
            if (node.hasTag("railway", "tram_stop")) {
                change.put("tram", "yes");
            }
        }
        return change;
    }

    /** Returns the lines of both, each once. */
    private static String together(String one, String other) {
        Set<String> all = new TreeSet<>(AlphanumComparator.getInstance());
        Stream.of(one, other).flatMap(s -> Arrays.stream(s.split(";"))).map(String::trim).filter(s -> !s.isEmpty())
            .forEach(all::add);
        return all.stream().collect(Collectors.joining(";"));
    }

    /**
     * Returns the members with the platform in the place of the node.
     *
     * @param relation the relation, or null if it is a new one of which the tags are not known
     */
    private static List<RelationMember> replaced(Relation relation, List<RelationMember> members, Node node,
        OsmPrimitive platform, boolean onRoad) {
        if (StopUtils.isStopArea(relation)) {
            return onRoad ? CreatePlatformNodeThroughReplaceAction.inStopArea(members, node, platform)
                : inStopArea(members, node, platform);
        }
        if (relation != null && !RouteUtils.isPTRoute(relation) && !relation.hasTag("route", "monorail", "ferry")) {
            return members.stream().map(m -> m.refersTo(node) ? new RelationMember(m.getRole(), platform) : m).toList();
        }
        return inRoute(members, node, platform);
    }

    private static List<RelationMember> inStopArea(List<RelationMember> members, Node node, OsmPrimitive platform) {
        boolean present = members.stream().anyMatch(m -> m.refersTo(platform));
        List<RelationMember> out = new ArrayList<>();
        for (RelationMember m : members) {
            if (!m.refersTo(node)) {
                out.add(m);
            } else if (!present) {
                out.add(new RelationMember(PLATFORM, platform));
                present = true;
            }
        }
        return out;
    }

    /** Replaces the node at each visit, but only once where the route has the platform there already. */
    private static List<RelationMember> inRoute(List<RelationMember> members, Node node, OsmPrimitive platform) {
        List<RelationMember> out = new ArrayList<>();
        // the last platform in the list, which is at the same visit if it is the same one
        int last = -1;
        boolean lastIsReplaced = false;
        for (RelationMember m : members) {
            boolean replaced = m.refersTo(node);
            RelationMember now = replaced
                ? new RelationMember(CreatePlatformNodeThroughReplaceAction.platformRole(m), platform) : m;
            if (!CreatePlatformNodeThroughReplaceAction.isPlatformRole(now)) {
                out.add(now);
                continue;
            }
            if (last >= 0 && now.refersTo(platform) && out.get(last).refersTo(platform) && (replaced || lastIsReplaced)) {
                // the role that tells more stays: platform_entry_only
                if (now.getRole().length() > out.get(last).getRole().length()) {
                    out.set(last, now);
                }
                lastIsReplaced |= replaced;
                continue;
            }
            last = out.size();
            lastIsReplaced = replaced;
            out.add(now);
        }
        return out;
    }
}
