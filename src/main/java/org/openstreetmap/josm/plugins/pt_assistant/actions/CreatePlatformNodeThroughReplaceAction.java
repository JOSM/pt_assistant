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
import org.openstreetmap.josm.data.coor.LatLon;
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
            "bus", "coach", "tram", "trolleybus", "share_taxi", "train", "light_rail", "subway", "monorail", "ferry");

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
                tellWhatToSelect();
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

    /** Tells which node has to be selected, when the selection is something else. */
    static void tellWhatToSelect() {
        new Notification(tr("Select one node first: a stop, or a platform that is part of a way."))
            .setIcon(PTIcons.BUS.get())
            .show();
    }

    /** Returns the selected node if it is the only one selected and a platform can be made from it. */
    static Optional<Node> getSelectedStopPosition(DataSet dataSet) {
        if (dataSet == null) {
            return Optional.empty();
        }
        Collection<OsmPrimitive> selection = dataSet.getSelected();
        if (selection.size() != 1) {
            return Optional.empty();
        }
        OsmPrimitive selected = selection.iterator().next();
        return selected instanceof Node n && (StopUtils.isHighwayOrRailwayStopPosition(n) || StopUtils.isPlatformOnWay(n))
                ? Optional.of(n) : Optional.empty();
    }

    /**
     * Returns the command that makes a platform beside the road from a node on it.
     *
     * @param stop the node, which stays in the way as the stop_position
     * @return the command, or null if the node is not part of a way
     */
    public static Command createPlatformBesideRoad(Node stop) {
        LatLon place = RoadsidePlace.of(stop);
        return place == null ? null : createPlatformCommand(stop, new Node(place));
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
        for (String key : List.of(OSMTags.HIGHWAY_TAG, OSMTags.RAILWAY_TAG)) {
            if (stopPosition.hasTag(key, OSMTags.PLATFORM_TAG_VALUE)) {
                platformTags.put(key, OSMTags.PLATFORM_TAG_VALUE);
                stopTags.put(key, null);
            }
        }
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

    /**
     * Puts the new platform in the relations of the stop: in its stop_areas next to the stop, and in the public
     * transport routes instead of it.
     *
     * @param stop the node on the road
     * @param platform its new platform
     * @return the commands, one for each relation that changes
     */
    static List<Command> getReplaceGeometryCommand(OsmPrimitive stop, OsmPrimitive platform) {
        List<Command> commands = new ArrayList<>();
        for (OsmPrimitive referrer : stop.getReferrers()) {
            if (!(referrer instanceof Relation relation)) {
                continue;
            }
            List<RelationMember> members = relation.getMembers();
            List<RelationMember> updatedMembers;
            if (StopUtils.isStopArea(relation)) {
                updatedMembers = inStopArea(members, stop, platform);
            } else if (relation.hasTag("type", "route")
                    && (RouteUtils.isPTRoute(relation) || relation.hasTag("route", "monorail", "ferry"))) {
                updatedMembers = inRoute(members, stop, platform);
            } else {
                continue;
            }
            if (!members.equals(updatedMembers)) {
                Relation updated = new Relation(relation);
                updated.setMembers(updatedMembers);
                commands.add(new ChangeCommand(relation, updated));
            }
        }
        return commands;
    }

    /** Returns the members of a stop_area with both: the stop, not as a platform any more, and once the platform. */
    private static List<RelationMember> inStopArea(List<RelationMember> members, OsmPrimitive stop, OsmPrimitive platform) {
        boolean hasStop = members.stream().anyMatch(m -> m.refersTo(stop) && !isPlatformRole(m));
        boolean hasPlatform = members.stream().anyMatch(m -> m.refersTo(platform));
        List<RelationMember> updated = new ArrayList<>();
        for (RelationMember member : members) {
            if (!member.refersTo(stop)) {
                updated.add(member);
                continue;
            }
            if (!isPlatformRole(member)) {
                updated.add(member);
            } else if (!hasStop) {
                updated.add(new RelationMember("stop", stop));
                hasStop = true;
            }
            if (!hasPlatform) {
                updated.add(new RelationMember("platform", platform));
                hasPlatform = true;
            }
        }
        return updated;
    }

    /**
     * Returns the members of a route with the platform instead of the stop, once for each time the route calls there.
     * Where the stop comes with another platform already, both stay.
     */
    private static List<RelationMember> inRoute(List<RelationMember> members, OsmPrimitive stop, OsmPrimitive platform) {
        Map<String, Integer> unpairedPlatforms = countUnpairedPlatforms(members, stop, platform);
        List<RelationMember> updated = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            RelationMember member = members.get(i);
            if (!member.refersTo(stop)) {
                updated.add(member);
                continue;
            }
            String role = platformRole(member);
            if (!isPlatformRole(member) && i + 1 < members.size() && members.get(i + 1).hasRole(role)) {
                RelationMember next = members.get(i + 1);
                if (!next.refersTo(stop) && !next.refersTo(platform)) {
                    updated.add(member);
                }
                // else the next member is the platform of this visit
                continue;
            }
            if (!isPlatformRole(member) && unpairedPlatforms.getOrDefault(role, 0) > 0) {
                // the platform of this visit is elsewhere in the list
                unpairedPlatforms.merge(role, -1, Integer::sum);
                continue;
            }
            updated.add(new RelationMember(role, platform));
        }
        return updated;
    }

    private static Map<String, Integer> countUnpairedPlatforms(List<RelationMember> members,
            OsmPrimitive stop, OsmPrimitive platform) {
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < members.size(); i++) {
            RelationMember member = members.get(i);
            if ((member.refersTo(stop) || member.refersTo(platform)) && isPlatformRole(member)) {
                // A platform immediately after this stop is already reserved for that visit.
                if (i > 0) {
                    RelationMember previous = members.get(i - 1);
                    if (previous.refersTo(stop) && !isPlatformRole(previous) && member.hasRole(platformRole(previous))) {
                        continue;
                    }
                }
                counts.merge(member.getRole(), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static boolean isPlatformRole(RelationMember member) {
        return member.getRole().contains("platform");
    }

    /** Returns the role of the platform that takes the place of a member: stop_exit_only gives platform_exit_only. */
    private static String platformRole(RelationMember member) {
        return member.hasRole() ? member.getRole().replace("stop", "platform") : "platform";
    }

}
