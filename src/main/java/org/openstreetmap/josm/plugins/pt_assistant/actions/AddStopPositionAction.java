// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Cursor;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.actions.mapmode.MapMode;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.ChangeNodesCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.IWaySegment;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.WaySegment;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.Geometry;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * The AddStopPositionAction is a mapmode that allows users to add
 * new stop_positions or to convert already existing nodes.
 *
 * @author giacomo
 */
public class AddStopPositionAction extends MapMode {

    private static final String CROSSHAIR_IMAGE_FILENAME = "crosshair";
    private static final Cursor CURSOR_JOIN_NODE = ImageProvider.getCursor(CROSSHAIR_IMAGE_FILENAME, "joinnode");
    private static final Cursor CURSOR_JOIN_WAY = ImageProvider.getCursor(CROSSHAIR_IMAGE_FILENAME, "joinway");
    private static final Cursor CURSOR_BUS = ImageProvider.getCursor(CROSSHAIR_IMAGE_FILENAME, "bus");

    private final transient Set<OsmPrimitive> newHighlights = new HashSet<>();
    private final transient Set<OsmPrimitive> oldHighlights = new HashSet<>();

    /**
     * Creates a new AddStopPositionAction
     */
    public AddStopPositionAction() {
        super(
            tr("Add stop position"),
            "bus",
            tr("Add stop position"),
            Shortcut.registerShortcut("mapmode:stop_position", tr("Mode: {0}", tr("Add stop position")), KeyEvent.VK_K, Shortcut.CTRL_SHIFT),
            getCursor()
        );
        // CHECKSTYLE.ON: LineLength
    }

    private static Cursor getCursor() {
        return CURSOR_BUS == null ? Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR) : CURSOR_BUS;
    }

    @Override
    public boolean layerIsSupported(Layer l) {
        return isEditableDataLayer(l);
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(getLayerManager().getEditLayer() != null);
    }

    @Override
    public void enterMode() {
        super.enterMode();
        MainApplication.getMap().mapView.addMouseListener(this);
        MainApplication.getMap().mapView.addMouseMotionListener(this);
    }

    @Override
    public void exitMode() {
        super.exitMode();
        MainApplication.getMap().mapView.removeMouseListener(this);
        MainApplication.getMap().mapView.removeMouseMotionListener(this);
    }

    @Override
    public void mouseMoved(MouseEvent e) {

        //while the mouse is moving, surroundings are checked
        //if anything is found, it will be highlighted.
        //priority is given to nodes
        Cursor newCurs = getCursor();

        Node n = MainApplication.getMap().mapView.getNearestNode(e.getPoint(), OsmPrimitive::isUsable);
        if (n != null) {
            newHighlights.add(n);
            newCurs = CURSOR_JOIN_NODE;
        } else {
            List<WaySegment> wss =
                MainApplication.getMap().mapView.getNearestWaySegments(e.getPoint(), OsmPrimitive::isSelectable);

            if (!wss.isEmpty()) {
                for (IWaySegment<?, Way> ws : wss) {
                    newHighlights.add(ws.getWay());
                }
                newCurs = CURSOR_JOIN_WAY;
            }
        }

        MainApplication.getMap().mapView.setCursor(newCurs);
        updateHighlights();
    }

    @Override
    public void mouseClicked(MouseEvent e) {
        DataSet ds = getLayerManager().getEditDataSet();
        if (ds == null) {
            return;
        }
        MapView mv = MainApplication.getMap().mapView;
        Node existing = mv.getNearestNode(e.getPoint(), OsmPrimitive::isUsable);
        List<WaySegment> segments = existing == null
            ? mv.getNearestWaySegments(e.getPoint(), OsmPrimitive::isSelectable) : List.of();
        StopPositionEdit edit = addStopPosition(ds, existing, mv.getEastNorth(e.getX(), e.getY()), segments,
            PTAssistantPluginPreferences.SPLITWAY_1.get(), PTAssistantPluginPreferences.SPLITWAY_2.get(),
            OpenRelationEditors.of(ds));
        if (edit != null) {
            // one step, so that one undo takes the whole stop position back
            UndoRedoHandler.getInstance().add(edit.command());
            ds.setSelected(edit.stopPosition());
        }
    }

    /**
     * What a click does: the stop position, and the command that makes it, not yet executed.
     *
     * @param stopPosition the node that becomes the stop position, new or existing
     * @param command the command that makes the stop position, to be executed by the caller
     */
    public record StopPositionEdit(Node stopPosition, Command command) { }

    /**
     * Makes a stop position as {@link #addStopPosition(DataSet, Node, EastNorth, List, boolean, boolean, List)} does,
     * with the relation editors that are open. On a way without a route the caller has to add the mode of transport.
     *
     * @param ds the data set to edit
     * @param existing the node that becomes the stop position, or null for a new node
     * @param at where it is
     * @param segments the way segments there, nearest first
     * @param addTags whether to tag the node public_transport=stop_position with the mode of transport
     * @param alwaysSplit whether to split the way even where it is not at an end of the itinerary
     * @return what to do, or null if there is nothing to do
     */
    public static StopPositionEdit addStopPosition(DataSet ds, Node existing, EastNorth at, List<WaySegment> segments,
            boolean addTags, boolean alwaysSplit) {
        return addStopPosition(ds, existing, at, segments, addTags, alwaysSplit, OpenRelationEditors.of(ds), false);
    }

    /**
     * Makes a stop position, as one command: a new node on the nearest way at {@code click} (or {@code existing}),
     * its tags, the split of the route way at it, and the route relations left without the piece past the stop.
     * Each step is executed as it is built, as the next one depends on it, and all are undone again before
     * returning: the command is left for the caller to execute, so that undo and redo treat it as one step.
     *
     * @param ds the data set to edit
     * @param existing the node clicked, or null for a new node
     * @param click where the user clicked
     * @param segments the way segments near the click, nearest first
     * @param addTags whether to tag the node public_transport=stop_position with the mode of transport
     * @param alwaysSplit whether to split the way even where it is not at an end of the itinerary
     * @param editors the open relation editors, whose members that were not applied yet get the pieces too
     * @return what to do, or null if there is nothing to do
     */
    static StopPositionEdit addStopPosition(DataSet ds, Node existing, EastNorth click, List<WaySegment> segments,
            boolean addTags, boolean alwaysSplit, List<OpenRelationEditors.Editor> editors) {
        return addStopPosition(ds, existing, click, segments, addTags, alwaysSplit, editors, true);
    }

    private static StopPositionEdit addStopPosition(DataSet ds, Node existing, EastNorth click, List<WaySegment> segments,
            boolean addTags, boolean alwaysSplit, List<OpenRelationEditors.Editor> editors, boolean guessMode) {
        List<Command> done = new ArrayList<>();
        Node stopPos = existing;
        if (stopPos == null) {
            WaySegment target = pickSegment(segments);
            stopPos = new Node(target == null ? click : Geometry.closestPointToSegment(
                target.getFirstNode().getEastNorth(), target.getSecondNode().getEastNorth(), click));
            execute(done, new AddCommand(ds, stopPos));
            if (target != null) {
                Node a = target.getFirstNode();
                Node b = target.getSecondNode();
                // every way that shares the segment gets the node, as JOSM's "join node to way" does
                Set<Way> joined = new HashSet<>();
                for (WaySegment ws : segments) {
                    if (isSameSegment(ws, a, b) && joined.add(ws.getWay())) {
                        List<Node> nodes = new ArrayList<>(ws.getWay().getNodes());
                        nodes.add(ws.getUpperIndex(), stopPos);
                        execute(done, new ChangeNodesCommand(ws.getWay(), nodes));
                    }
                }
            }
        }

        if (addTags) {
            Map<String, String> tags = new HashMap<>();
            for (Way w : stopPos.getParentWays()) {
                for (Relation r : WayUtils.findPTRouteParents(w)) {
                    if (r.hasKey("route")) {
                        tags.put(r.get("route"), "yes");
                    }
                }
            }
            if (guessMode && tags.isEmpty() && stopPos.keySet().stream().noneMatch(RouteUtils::isPTMode)) {
                modesWithoutRoute(stopPos.getParentWays(), editors).forEach(mode -> tags.put(mode, "yes"));
            }
            tags.put("public_transport", "stop_position");
            tags.entrySet().removeIf(t -> t.getValue().equals(existing == null ? null : existing.get(t.getKey())));
            if (!tags.isEmpty()) {
                execute(done, new ChangePropertyCommand(Collections.singleton(stopPos), tags));
            }
        }

        StopSplit split = splitAtStopPosition(stopPos, alwaysSplit, done, editors);

        if (done.isEmpty()) {
            return null;
        }
        for (int i = done.size() - 1; i >= 0; i--) {
            done.get(i).undoCommand();
        }
        if (split != null && !editors.isEmpty()) {
            done.add(OpenRelationEditors.splitCommand(editors, ds, split, !alwaysSplit));
        }
        return new StopPositionEdit(stopPos, done.size() == 1 ? done.get(0)
            : new SequenceCommand(tr("Add stop position"), done));
    }

    /**
     * Returns the modes of transport for a stop on ways that are in no route: those of the routes in the open relation
     * editors, or else the one the ways are made for. That is none if there is a choice, as where a road crosses a
     * railway or has tram tracks in it.
     */
    private static Set<String> modesWithoutRoute(List<Way> ways, List<OpenRelationEditors.Editor> editors) {
        Set<String> modes = OpenRelationEditors.modesFor(editors, ways);
        if (modes.isEmpty()) {
            for (Way w : ways) {
                boolean closed = w.hasTag("bus", "no") || (w.hasTag("psv", "no") && !w.hasKey("bus"));
                if (w.hasKey("highway") && !closed && WayUtils.isSuitableForBuses(w)) {
                    modes.add("bus");
                }
                if (w.hasTag("railway", "rail")) {
                    modes.add("train");
                } else if (w.hasTag("railway", "tram", "light_rail", "subway", "monorail")) {
                    modes.add(w.get("railway"));
                }
            }
            if (modes.size() > 1) {
                return Set.of();
            }
        }
        return modes;
    }

    private static void execute(List<Command> done, Command c) {
        c.executeCommand();
        done.add(c);
    }

    /** The nearest segment of a way in a public transport route, or else the nearest segment. */
    private static WaySegment pickSegment(List<WaySegment> segments) {
        for (WaySegment ws : segments) {
            if (!WayUtils.findPTRouteParents(ws.getWay()).isEmpty()) {
                return ws;
            }
        }
        return segments.isEmpty() ? null : segments.get(0);
    }

    private static boolean isSameSegment(WaySegment ws, Node a, Node b) {
        Node first = ws.getFirstNode();
        Node second = ws.getSecondNode();
        return (first == a && second == b) || (first == b && second == a);
    }

    /**
     * Splits the route way at the stop position, and takes the piece past the stop out of the routes that begin
     * or end there. If none does, the way is only split if that was asked for.
     *
     * @return the pieces, or null if the way was not split in two
     */
    private static StopSplit splitAtStopPosition(Node stopPos, boolean alwaysSplit, List<Command> done,
            List<OpenRelationEditors.Editor> editors) {
        Way affected = findSplittableParentWay(stopPos);
        if (affected == null) {
            return null;
        }
        Set<Relation> routes = new LinkedHashSet<>(WayUtils.findPTRouteParents(affected));
        routes.addAll(OpenRelationEditors.unsavedRoutesWith(editors, affected));
        SplitWayCommand result = SplitWayCommand.split(
                affected, Collections.singletonList(stopPos), Collections.emptyList());
        if (result == null) {
            return null;
        }
        execute(done, result);
        StopSplit split = result.getNewWays().size() != 1 ? null
            : new StopSplit(result.getOriginalWay(), result.getNewWays().get(0), stopPos);
        // which side of the stop a route goes on from only shows once there are two pieces
        if (!alwaysSplit && (split == null || routes.stream().noneMatch(
                route -> split.isEndOf(OpenRelationEditors.withBothPieces(editors, route, split))))) {
            result.undoCommand();
            done.remove(done.size() - 1);
            return null;
        }
        if (split == null) {
            return null;
        }
        List<Command> cmds = new ArrayList<>();
        for (Relation route : alwaysSplit ? Set.<Relation>of() : routes) {
            List<RelationMember> members = split.withoutStubs(route.getMembers());
            if (members.size() < route.getMembersCount()) {
                cmds.add(new ChangeMembersCommand(route, members));
            }
        }
        if (!cmds.isEmpty()) {
            execute(done, new SequenceCommand(tr("Update PT Relations"), cmds));
        }
        return split;
    }

    static Way findSplittableParentWay(Node stopPos) {
        if (stopPos == null) {
            return null;
        }
        Way fallback = null;
        for (Way w : stopPos.getParentWays()) {
            if (w == null || w.isFirstLastNode(stopPos)) {
                continue;
            }
            if (!WayUtils.findPTRouteParents(w).isEmpty()) {
                return w;
            }
            if (fallback == null) {
                fallback = w;
            }
        }
        return fallback;
    }

    /**
     * turn off what has been highlighted on last mouse move and highlight what has to be highlighted now
     */
    private synchronized void updateHighlights() {
        if (oldHighlights.isEmpty() && newHighlights.isEmpty()) {
            return;
        }
        oldHighlights.forEach(it -> it.setHighlighted(false));
        newHighlights.forEach(it -> it.setHighlighted(true));

        MainApplication.getLayerManager().getEditLayer().invalidate();

        oldHighlights.clear();
        oldHighlights.addAll(newHighlights);
        newHighlights.clear();
    }
}
