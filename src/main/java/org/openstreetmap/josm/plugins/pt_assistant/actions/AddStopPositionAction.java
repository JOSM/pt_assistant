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
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

import org.openstreetmap.josm.actions.mapmode.MapMode;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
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
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.WaySegment;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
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
            PTAssistantPluginPreferences.SPLITWAY_1.get(), PTAssistantPluginPreferences.SPLITWAY_2.get());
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
    record StopPositionEdit(Node stopPosition, Command command) { }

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
     * @return what to do, or null if there is nothing to do
     */
    static StopPositionEdit addStopPosition(DataSet ds, Node existing, EastNorth click, List<WaySegment> segments,
            boolean addTags, boolean alwaysSplit) {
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
            tags.put("public_transport", "stop_position");
            tags.entrySet().removeIf(t -> t.getValue().equals(existing == null ? null : existing.get(t.getKey())));
            if (!tags.isEmpty()) {
                execute(done, new ChangePropertyCommand(Collections.singleton(stopPos), tags));
            }
        }

        splitAtStopPosition(stopPos, alwaysSplit, done);

        if (done.isEmpty()) {
            return null;
        }
        for (int i = done.size() - 1; i >= 0; i--) {
            done.get(i).undoCommand();
        }
        return new StopPositionEdit(stopPos, done.size() == 1 ? done.get(0)
            : new SequenceCommand(tr("Add stop position"), done));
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
     * or end on that way.
     */
    private static void splitAtStopPosition(Node stopPos, boolean alwaysSplit, List<Command> done) {
        Way affected = findSplittableParentWay(stopPos);
        if (affected == null) {
            return;
        }
        Map<Relation, Boolean> needPostProcess = getAffectedRelation(affected, alwaysSplit);

        SplitWayCommand result = SplitWayCommand.split(
                affected, Collections.singletonList(stopPos), Collections.emptyList());
        if (result == null) {
            return;
        }
        execute(done, result);

        Way originalPiece = result.getOriginalWay();
        Way newPiece = result.getNewWays().isEmpty() ? null : result.getNewWays().get(0);
        List<Command> cmds = new ArrayList<>();
        for (Entry<Relation, Boolean> route : needPostProcess.entrySet()) {
            if (route.getValue() != null) {
                Relation r = new Relation(route.getKey());
                if (removeStubFromRoute(r, originalPiece, newPiece, route.getValue())) {
                    cmds.add(new ChangeCommand(route.getKey(), r));
                }
            }
        }
        if (!cmds.isEmpty()) {
            execute(done, new SequenceCommand(tr("Update PT Relations"), cmds));
        }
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
     * Takes out of {@code r} whichever of the two pieces of a split way does not reach the route's next way (its
     * previous way when {@code atStart} is false). The next way may continue from the end of the piece or pass
     * through it. Leaves {@code r} as it is when that does not tell the pieces apart.
     *
     * @return whether a piece was taken out
     */
    static boolean removeStubFromRoute(Relation r, Way piece1, Way piece2, boolean atStart) {
        if (r == null || piece1 == null || piece2 == null) {
            return false;
        }
        Way neighbor = atStart
                ? findFirstRouteWayExcluding(r, piece1, piece2)
                : findLastRouteWayExcluding(r, piece1, piece2);
        if (neighbor == null) {
            return false;
        }
        boolean p1Connects = reaches(piece1, piece2, neighbor);
        boolean p2Connects = reaches(piece2, piece1, neighbor);
        if (p1Connects == p2Connects) {
            return false;
        }
        removeWayMember(r, p1Connects ? piece2 : piece1);
        return true;
    }

    /** Whether the end of {@code piece} away from {@code other}, the other piece, is on {@code neighbor}. */
    private static boolean reaches(Way piece, Way other, Way neighbor) {
        for (Node end : List.of(piece.firstNode(), piece.lastNode())) {
            if (!other.isFirstLastNode(end) && neighbor.containsNode(end)) {
                return true;
            }
        }
        return false;
    }

    private static Way findFirstRouteWayExcluding(Relation r, Way ex1, Way ex2) {
        for (int i = 0; i < r.getMembersCount(); i++) {
            RelationMember rm = r.getMember(i);
            if (rm.getType() == OsmPrimitiveType.WAY && !PTStop.isPTPlatform(rm)) {
                Way w = rm.getWay();
                if (w != null && !w.equals(ex1) && !w.equals(ex2)) {
                    return w;
                }
            }
        }
        return null;
    }

    private static Way findLastRouteWayExcluding(Relation r, Way ex1, Way ex2) {
        for (int i = r.getMembersCount() - 1; i >= 0; i--) {
            RelationMember rm = r.getMember(i);
            if (rm.getType() == OsmPrimitiveType.WAY && !PTStop.isPTPlatform(rm)) {
                Way w = rm.getWay();
                if (w != null && !w.equals(ex1) && !w.equals(ex2)) {
                    return w;
                }
            }
        }
        return null;
    }

    private static void removeWayMember(Relation r, Way target) {
        for (int i = r.getMembersCount() - 1; i >= 0; i--) {
            if (r.getMember(i).getMember().equals(target)) {
                r.removeMember(i);
                return;
            }
        }
    }

    private static Map<Relation, Boolean> getAffectedRelation(Way affected, boolean bool) {
        Map<Relation, Boolean> ret = new HashMap<>();
        if (!bool) {
            for (Relation route : WayUtils.findPTRouteParents(affected)) {
                if (isFirstMember(affected, route)) {
                    ret.put(route, true);
                } else if (isLastMember(affected, route)) {
                    ret.put(route, false);
                }
            }
        } else {
            for (Relation route : WayUtils.findPTRouteParents(affected)) {
                ret.put(route, null);
            }
        }
        return ret;
    }

    private static boolean isFirstMember(Way affected, Relation route) {
        for (int i = 0; i < route.getMembersCount(); i++) {
            RelationMember rm = route.getMember(i);
            if (rm.getMember().equals(affected)) {
                return true;
            } else if (rm.getType() == OsmPrimitiveType.WAY &&
                    !PTStop.isPTPlatform(rm)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLastMember(Way affected, Relation route) {
        for (int i = route.getMembersCount() - 1; i >= 0; i--) {
            RelationMember rm = route.getMember(i);
            if (rm.getMember().equals(affected)) {
                return true;
            } else if (rm.getType() == OsmPrimitiveType.WAY &&
                    !PTStop.isPTPlatform(rm)) {
                return false;
            }
        }

        return true;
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
