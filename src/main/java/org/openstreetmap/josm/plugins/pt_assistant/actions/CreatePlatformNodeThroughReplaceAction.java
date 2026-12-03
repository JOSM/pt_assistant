// License: GPL. For details, see LICENSE file.

package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SelectCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.customizepublictransportstop.OSMTags;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTIcons;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * Creates a separate platform node near the selected stop.
 *
 * @author Biswesh
 *
 */
public class CreatePlatformNodeThroughReplaceAction extends JosmAction {

    private static final Set<String> PLATFORM_DETAIL_KEYS = Set.of(
            "name", "ref", "local_ref", "network", "operator", "wheelchair", "shelter", "bench", "covered", "bin",
            "bus", "tram", "trolleybus", "share_taxi", "train", "light_rail", "subway", "monorail", "ferry");

    /**
     * Creates a new PlatformAction
     */
    public CreatePlatformNodeThroughReplaceAction() {
        // CHECKSTYLE.OFF: LineLength
        super(
            tr("Shortcut action to Transfer details of stop to platform node"),
            null,
            tr("Shortcut action to Transfer details of stop to platform node"),
            Shortcut.registerShortcut("tools:createplatformthruoghreplace",
                tr("Public Transport: {0}", tr("Shortcut action to Transfer details of stop to platform node")), KeyEvent.VK_G, Shortcut.SHIFT),
            false
        );
        MainApplication.registerActionShortcut(
            this,
            Shortcut.registerShortcut("tools:createplatformthruoghreplace",
                tr("Public Transport: {0}", tr("Shortcut action to Transfer details of stop to platform node")), KeyEvent.VK_G, Shortcut.SHIFT));
        // CHECKSTYLE.ON: LineLength
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        final OsmDataLayer editLayer = getLayerManager().getEditLayer();
        if (editLayer != null) {
            final Optional<Node> stopPositionNode = getSelectedStopPosition(editLayer.getDataSet());
            if (stopPositionNode.isPresent()) {
                modify(new Node(computePastePosition(e)), stopPositionNode.get());
            } else {
                new Notification(I18n.tr("This action can only be performed if exactly one stop position node is selected."))
                    .setIcon(PTIcons.BUS.get())
                    .show();
            }
        }

    }

    protected EastNorth computePastePosition(ActionEvent e) {
        return computePastePosition(e, getValue(NAME));
    }

    static EastNorth computePastePosition(ActionEvent e, Object actionName) {
        // default to paste in center of map (pasted via menu or cursor not in MapView)
        MapView mapView = MainApplication.getMap().mapView;
        EastNorth mPosition = mapView.getCenter();
        // We previously checked for modifier to know if the action has been trigerred
        // via shortcut or via menu
        // But this does not work if the shortcut is changed to a single key (see #9055)
        // Observed behaviour: getActionCommand() returns Action.NAME when triggered via
        // menu, but shortcut text when triggered with it
        if (e != null && !actionName.equals(e.getActionCommand())) {
            final PointerInfo pointerInfo = MouseInfo.getPointerInfo();
            if (pointerInfo != null) {
                final Point mp = pointerInfo.getLocation();
                final Point tl = mapView.getLocationOnScreen();
                final Point pos = new Point(mp.x - tl.x, mp.y - tl.y);
                if (mapView.contains(pos)) {
                    mPosition = mapView.getEastNorth(pos.x, pos.y);
                }
            }
        }
        return mPosition;
    }

    public void modify(Node newNode, Node stopPositionNode) {
        createAndSelectPlatform(stopPositionNode, newNode);
    }

    static void createAndSelectPlatform(Node stopPosition, Node platform) {
        UndoRedoHandler.getInstance().add(createPlatformCommand(stopPosition, platform));
    }

    static Optional<Node> getSelectedStopPosition(DataSet dataSet) {
        if (dataSet == null) {
            return Optional.empty();
        }
        Collection<OsmPrimitive> selection = dataSet.getSelected();
        if (selection.size() != 1) {
            return Optional.empty();
        }
        OsmPrimitive selected = selection.iterator().next();
        return selected instanceof Node && StopUtils.isHighwayOrRailwayStopPosition((Node) selected)
                ? Optional.of((Node) selected) : Optional.empty();
    }

    static Command createPlatformCommand(Node stopPosition, Node platform) {
        Map<String, String> platformTags = new HashMap<>();
        stopPosition.getKeys().forEach((key, value) -> {
            if (PLATFORM_DETAIL_KEYS.contains(key) || key.startsWith("name:") || key.startsWith("ref:")) {
                platformTags.put(key, value);
            }
        });
        platformTags.put(OSMTags.PUBLIC_TRANSPORT_TAG, OSMTags.PLATFORM_TAG_VALUE);

        Map<String, String> stopTags = new HashMap<>();
        stopTags.put(OSMTags.PUBLIC_TRANSPORT_TAG, OSMTags.STOP_POSITION_TAG_VALUE);
        boolean busStop = stopPosition.hasTag(OSMTags.HIGHWAY_TAG, OSMTags.BUS_STOP_TAG_VALUE);
        boolean tramStop = stopPosition.hasTag(OSMTags.RAILWAY_TAG, OSMTags.TRAM_STOP_TAG_VALUE);
        if (busStop || stopPosition.hasTag(OSMTags.BUS_TAG, OSMTags.YES_TAG_VALUE)) {
            platformTags.put(OSMTags.HIGHWAY_TAG, OSMTags.BUS_STOP_TAG_VALUE);
            platformTags.put(OSMTags.BUS_TAG, OSMTags.YES_TAG_VALUE);
            stopTags.put(OSMTags.BUS_TAG, OSMTags.YES_TAG_VALUE);
        }
        if (tramStop || stopPosition.hasTag(OSMTags.TRAM_TAG, OSMTags.YES_TAG_VALUE)) {
            platformTags.put(OSMTags.RAILWAY_TAG, OSMTags.TRAM_STOP_TAG_VALUE);
            platformTags.put(OSMTags.TRAM_TAG, OSMTags.YES_TAG_VALUE);
            stopTags.put(OSMTags.TRAM_TAG, OSMTags.YES_TAG_VALUE);
        }
        if (busStop) {
            stopTags.put(OSMTags.HIGHWAY_TAG, null);
        }
        if (tramStop) {
            stopTags.put(OSMTags.RAILWAY_TAG, null);
        }

        List<Command> commands = new ArrayList<>();
        if (platform.getDataSet() == null) {
            platform.setKeys(platformTags);
            commands.add(new AddCommand(stopPosition.getDataSet(), platform));
        } else {
            commands.add(new ChangePropertyCommand(Collections.singleton(platform), platformTags));
        }
        commands.add(new ChangePropertyCommand(Collections.singleton(stopPosition), stopTags));
        commands.addAll(getReplaceGeometryCommand(stopPosition, platform));
        commands.add(new SelectCommand(stopPosition.getDataSet(), Collections.singleton(platform)));
        return new SequenceCommand(tr("Extract platform node"), commands);
    }

    static List<Command> getReplaceGeometryCommand(OsmPrimitive firstObject, OsmPrimitive secondObject) {
        List<Command> commands = new ArrayList<>();
        for (OsmPrimitive referrer : firstObject.getReferrers()) {
            if (!(referrer instanceof Relation)) {
                continue;
            }
            Relation relation = (Relation) referrer;
            boolean stopArea = StopUtils.isStopArea(relation);
            if (!stopArea && !(relation.hasTag("type", "route")
                    && (RouteUtils.isPTRoute(relation) || relation.hasTag("route", "monorail", "ferry")))) {
                continue;
            }
            List<RelationMember> members = relation.getMembers();
            Map<String, Integer> unpairedPlatforms = countUnpairedPlatforms(members, firstObject, secondObject, stopArea);
            List<RelationMember> updatedMembers = new ArrayList<>();
            for (int i = 0; i < members.size(); i++) {
                RelationMember member = members.get(i);
                if (!member.refersTo(firstObject)) {
                    updatedMembers.add(member);
                } else if (isPlatformRole(member)) {
                    updatedMembers.add(new RelationMember(member.getRole(), secondObject));
                } else {
                    updatedMembers.add(member);
                    String platformRole = matchingPlatformRole(member);
                    if (platformRole != null && (stopArea || !hasFollowingPlatform(members, i, platformRole))) {
                        int existingCount = unpairedPlatforms.getOrDefault(platformRole, 0);
                        if (existingCount == 0) {
                            updatedMembers.add(new RelationMember(platformRole, secondObject));
                            if (stopArea) {
                                unpairedPlatforms.put(platformRole, 1);
                            }
                        } else if (!stopArea) {
                            unpairedPlatforms.put(platformRole, existingCount - 1);
                        }
                    }
                }
            }
            if (!members.equals(updatedMembers)) {
                Relation updated = new Relation(relation);
                updated.setMembers(updatedMembers);
                commands.add(new ChangeCommand(relation, updated));
            }
        }
        return commands;
    }

    private static Map<String, Integer> countUnpairedPlatforms(List<RelationMember> members,
            OsmPrimitive stop, OsmPrimitive platform, boolean stopArea) {
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < members.size(); i++) {
            RelationMember member = members.get(i);
            if ((member.refersTo(stop) || member.refersTo(platform)) && isPlatformRole(member)) {
                // A platform immediately after this stop is already reserved for that visit.
                if (!stopArea && i > 0) {
                    RelationMember previous = members.get(i - 1);
                    if (previous.refersTo(stop) && member.getRole().equals(matchingPlatformRole(previous))) {
                        continue;
                    }
                }
                counts.merge(member.getRole(), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static boolean hasFollowingPlatform(List<RelationMember> members, int index, String platformRole) {
        return index + 1 < members.size() && members.get(index + 1).hasRole(platformRole);
    }

    private static boolean isPlatformRole(RelationMember member) {
        return member.hasRole("platform", "platform_entry_only", "platform_exit_only");
    }

    private static String matchingPlatformRole(RelationMember member) {
        switch (member.getRole()) {
            case "stop":
                return "platform";
            case "stop_entry_only":
                return "platform_entry_only";
            case "stop_exit_only":
                return "platform_exit_only";
            default:
                return null;
        }
    }

}
