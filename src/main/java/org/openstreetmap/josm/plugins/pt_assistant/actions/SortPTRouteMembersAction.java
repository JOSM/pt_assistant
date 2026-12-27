// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

import org.openstreetmap.josm.actions.relation.DownloadSelectedIncompleteMembersAction;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.DownloadRelationMemberTask;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.gui.dialogs.relation.sort.RelationSorter;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.customizepublictransportstop.OSMTags;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorTags;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopOrder;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteNames;
import org.openstreetmap.josm.plugins.pt_assistant.utils.DialogUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopToWayAssigner;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Pair;
import org.openstreetmap.josm.tools.RightAndLefthandTraffic;
import org.openstreetmap.josm.tools.Utils;

/**
 * Sorts the members of a PT route. It orders first the ways, then the stops
 * according to the assigned ways
 *
 * @author giacomo, Polyglot
 *
 */
public class SortPTRouteMembersAction extends AbstractRelationEditorAction {

    private static final long serialVersionUID = 1L;

    private final GenericRelationEditor editor;
    public static boolean zooming = true;
    public static HashMap<Long, String> stopOrderMap = new HashMap<>();
    public static LatLon locat = null;
    public static boolean rightSide = true;

    /**
     * Creates a new SortPTRouteMembersAction
     *
     * @param editorAccess access to relation editor
     */
    public SortPTRouteMembersAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION, EditorTags.EACH_CHANGE);
        putValue(NAME, tr("Sort PT route members"));
        putValue(SHORT_DESCRIPTION, tr("Sort PT Route Members Relation Editor"));
        new ImageProvider("icons", "sortptroutemembers").getResource().attachImageIcon(this, true);
        editor = (GenericRelationEditor) editorAccess.getEditor();
        updateEnabledState();
    }

    @Override
    public void actionPerformed(ActionEvent e) {

        Relation rel = editor.getRelation();
        editor.apply();

        if (!collectIncompletePrimitives(rel).isEmpty()) {
            if (
                DialogUtils.showYesNoQuestion(
                    MainApplication.getMainFrame(),
                    tr("Not all members are downloaded"),
                    tr("The relation has incomplete members.\nDo you want to download them and continue with the sorting?")
                )
            ) {
                downloadIncompleteAndContinue(rel, () -> continueAfterDownload(rel));
            }
        } else {
            continueAfterDownload(rel);
        }
    }

    /**
     * Collects all incomplete members of {@code rel}, recursively descending into child relations
     * (such as platform multipolygons) and checking platform/route ways for incomplete nodes.
     */
    static Set<OsmPrimitive> collectIncompletePrimitives(Relation rel) {
        Set<OsmPrimitive> incomplete = new LinkedHashSet<>();
        collectIncompletePrimitives(rel, new LinkedHashSet<>(), incomplete, new LinkedHashSet<>());
        return incomplete;
    }

    private static void collectIncompletePrimitives(
        Relation rel,
        Set<Relation> visited,
        Set<OsmPrimitive> incompletePrimitives,
        Set<Relation> parentsWithIncomplete
    ) {
        if (rel == null || !visited.add(rel)) {
            return;
        }
        for (RelationMember rm : rel.getMembers()) {
            OsmPrimitive member = rm.getMember();
            if (member == null) {
                continue;
            }
            if (member.isIncomplete()) {
                incompletePrimitives.add(member);
                parentsWithIncomplete.add(rel);
            } else if (member instanceof Way way && way.hasIncompleteNodes()) {
                incompletePrimitives.add(way);
                parentsWithIncomplete.add(rel);
            } else if (member instanceof Relation childRel) {
                collectIncompletePrimitives(childRel, visited, incompletePrimitives, parentsWithIncomplete);
            }
        }
    }

    static void downloadIncompleteAndContinue(Relation rel, Runnable onComplete) {
        MainApplication.worker.submit(() -> {
            try {
                for (int pass = 0; pass < 3; pass++) {
                    Set<OsmPrimitive> incomplete = new LinkedHashSet<>();
                    Set<Relation> parents = new LinkedHashSet<>();
                    collectIncompletePrimitives(rel, new LinkedHashSet<>(), incomplete, parents);
                    if (incomplete.isEmpty()) {
                        break;
                    }
                    Future<?> future = MainApplication.worker.submit(new DownloadRelationMemberTask(
                        new ArrayList<>(parents),
                        incomplete,
                        MainApplication.getLayerManager().getEditLayer()
                    ));
                    future.get();
                }
                if (!collectIncompletePrimitives(rel).isEmpty()) {
                    GuiHelper.runInEDT(() -> JOptionPane.showMessageDialog(
                        MainApplication.getMainFrame(),
                        tr("Some members (such as platform ways or multipolygon relations) remain incomplete; sorting aborted."),
                        tr("Incomplete Members"),
                        JOptionPane.WARNING_MESSAGE
                    ));
                    return;
                }
                GuiHelper.runInEDT(onComplete);
            } catch (InterruptedException | ExecutionException e1) {
                Logging.error(e1);
            }
        });
    }

    private void continueAfterDownload(Relation rel) {
        Relation newRel = new Relation(rel);
        boolean ask_to_create_return_route_and_routeMaster = false;

        if (!RouteUtils.isVersionTwoPTRoute(newRel)) {
            if (
                DialogUtils.showYesNoQuestion(
                    MainApplication.getMainFrame(),
                    tr("This is not a PT v2 relation"),
                    tr("""
                        This relation is not PT version 2. Sorting its stops wouldn''t make sense.

                        Would you like to set ''public_transport:version=2''?

                        There will still be some extra work needed,

                        but PT_Assistant can help prepare the
                        ''route'' and ''route_master'' relations.""")
                )
            ) {
                RouteUtils.setPTRouteVersion(newRel, "2");
                ask_to_create_return_route_and_routeMaster = true;
                if (
                    DialogUtils.showYesNoQuestion(
                        MainApplication.getMainFrame(),
                        tr("Remove oneway and split roundabout ways?"),
                        tr("""
                            To prepare for conversion to PT v2

                            it may help to remove oneway and split roundabout ways?

                            Would you like to do this automatically?

                            When asked to remove stops that cannot be served,
                            answer ''no'' and use the button to sort the stops
                            once more after adding the ways once again
                            by using the routing helper""")
                    )
                ) {
                    RouteUtils.removeOnewayAndSplitRoundaboutWays(newRel);
                    RouteUtils.addWayMembersAdjacentToPlatforms(newRel);
                }
            } else {
                return;
            }
        }
        for (RelationMember rm : newRel.getMembers()) {
            if (rm.getType() == OsmPrimitiveType.WAY) {
                locat = rm.getWay().firstNode().getCoor();
                break;
            }
        }
        // Create a route relation for the other direction
        // so we can already perform some actions on it
        // The question whether the user actually wants this, will be asked further along
        Relation otherDirRel = new Relation(newRel);
        otherDirRel.clearOsmMetadata();
        otherDirRel.put("from", newRel.get("to"));
        otherDirRel.put("to", newRel.get("from"));

        RouteUtils.removeMembersWithRoles(newRel, "backward_stop", "backward_platform");
        RouteUtils.removeMembersWithRoles(otherDirRel, "forward_stop", "forward_platform");

        rightSide = RightAndLefthandTraffic.isRightHandTraffic(locat);

        sortPTRouteMembers(newRel);
        newRel.setMembers(EndStopRoles.afterChange(rel, newRel.getMembers(),
            GtfsOperatorProfile.wantsEndStopRoles()));
        if (!newRel.getMembers().equals(rel.getMembers()) || !newRel.getKeys().equals(rel.getKeys())) {
            UndoRedoHandler.getInstance().add(new ChangeCommand(rel, newRel));
        }
        editor.reloadDataFromRelation();

        final PTRouteDataManager route_manager = new PTRouteDataManager(rel);

        final String from = route_manager.get("from");
        Optional.ofNullable(route_manager.getFirstStop()).map(PTStop::getName).map(GtfsModels::singleSpaced)
                .filter(name -> !name.isEmpty()).ifPresent(name -> {
                    if (
                        (from.isEmpty() && DialogUtils.showYesNoQuestion(
                            MainApplication.getMainFrame(),
                            tr("Set from tag?"),
                            tr("''from'' tag not set. Set it to\n{0} ?", name)
                        )) ||
                        (!name.equals(from) && DialogUtils.showYesNoQuestion(
                            MainApplication.getMainFrame(),
                            tr("Change from tag?"),
                            tr("''from''={0}.\nChange it to\n''{1}''\n instead?", from, name)
                        ))
                    ) {
                        route_manager.set("from", name);
                    }
                });

        Optional.ofNullable(route_manager.getLastStop()).map(PTStop::getName).map(GtfsModels::singleSpaced)
                .filter(name -> !name.isEmpty()).ifPresent(name -> {
                    final String to = route_manager.get("to");
                    if (
                        (to.isEmpty() && DialogUtils.showYesNoQuestion(
                            MainApplication.getMainFrame(),
                            tr("Set to tag?"),
                            tr("''to'' tag not set. Set it to\n{0} ?", name)
                        )) ||
                        (!name.equals(to) && DialogUtils.showYesNoQuestion(
                            MainApplication.getMainFrame(),
                            tr("Change to tag?"),
                            tr("''to''={0}.\nChange it to\n''{1}''\n instead?", to, name)
                        ))
                    ) {
                        route_manager.set("to", name);
                    }
                });

        RouteNames names = TransportNameFormat.ofOperator(rel);
        String proposedRelationName = names == null ? route_manager.getComposedName() : route_manager.getComposedName(names);
        boolean hasOtherName = !proposedRelationName.isEmpty()
            && !Objects.equals(proposedRelationName, route_manager.get("name"));
        if (
            hasOtherName && DialogUtils.showYesNoQuestion(
                MainApplication.getMainFrame(),
                tr("Change name tag?"),
                tr("Change name to\n''{0}''\n?", proposedRelationName)
            )
        ) {
            route_manager.set("name", proposedRelationName);
        }
        route_manager.writeTagsToRelation();
        editor.reloadDataFromRelation();

        if (hasOtherName) {
            OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
            Relation routeMaster;

            if (
                ask_to_create_return_route_and_routeMaster &&
                DialogUtils.showYesNoQuestion(
                    MainApplication.getMainFrame(),
                    tr("Opposite itinerary?"),
                    tr("Create ''route'' relation for opposite direction of travel?")
                )
            ) {

                // Reverse order of members in new route relation
                final PTRouteDataManager return_route_manager = new PTRouteDataManager(otherDirRel);

                final List<PTStop> stops_reversed = return_route_manager.getPTStops();
                Collections.reverse(stops_reversed);
                stops_reversed.forEach(stopMember -> {
                    otherDirRel.removeMembersFor(stopMember.getMember());
                    otherDirRel.addMember(stopMember);
                });

                final List<PTWay> ways_reversed = return_route_manager.getPTWays();
                Collections.reverse(ways_reversed);
                ways_reversed.forEach(wayMember -> {
                    otherDirRel.removeMembersFor(wayMember.getMember());
                    otherDirRel.addMember(wayMember);
                });

                UndoRedoHandler.getInstance()
                        .add(new AddCommand(MainApplication.getLayerManager().getActiveDataSet(), otherDirRel));
                sortPTRouteMembers(otherDirRel);

                RelationEditor editor = RelationDialogManager.getRelationDialogManager().getEditorForRelation(layer,
                        otherDirRel);
                if (editor == null) {
                    editor = RelationEditor.getEditor(layer, otherDirRel, null);
                    editor.setVisible(true);
                }
                editor.reloadDataFromRelation();

                final Optional<Relation> rmr = rel.getReferrers().stream()
                        .map(it -> it instanceof Relation r ? r : null)
                        .filter(it -> it != null
                                && OSMTags.VALUE_TYPE_ROUTE_MASTER.equals(it.get(OSMTags.KEY_RELATION_TYPE)))
                        .findFirst();

                if (rmr.isPresent()) {
                    routeMaster = rmr.get();
                } else if (
                    DialogUtils.showYesNoQuestion(
                        MainApplication.getMainFrame(),
                        tr("Create a route_master?"),
                        tr("Create ''route_master'' relation and add these route relations to it?")
                    )
                ) {
                    routeMaster = new Relation();
                    routeMaster.put(OSMTags.KEY_RELATION_TYPE, OSMTags.VALUE_TYPE_ROUTE_MASTER);
                    if (rel.hasKey(OSMTags.KEY_ROUTE)) {
                        routeMaster.put(OSMTags.KEY_ROUTE_MASTER, rel.get(OSMTags.KEY_ROUTE));

                        List<String> tagslist = Arrays.asList("name", "ref", "operator", "network", "colour");
                        for (String key : tagslist) {
                            if (rel.hasKey(key)) {
                                routeMaster.put(key, rel.get(key));
                            }
                        }
                    }

                    routeMaster.addMember(new RelationMember("", rel));
                    UndoRedoHandler.getInstance()
                            .add(new AddCommand(MainApplication.getLayerManager().getActiveDataSet(), routeMaster));
                } else {
                    return;
                }

                Relation newRouteMaster = new Relation(routeMaster);
                newRouteMaster.addMember(new RelationMember("", otherDirRel));

                UndoRedoHandler.getInstance().add(new ChangeCommand(routeMaster, newRouteMaster));
                editor.reloadDataFromRelation();


                RelationEditor editorRM = RelationDialogManager.getRelationDialogManager().getEditorForRelation(layer,
                        routeMaster);
                if (editorRM == null) {
                    editorRM = RelationEditor.getEditor(layer, routeMaster, null);
                    editorRM.setVisible(true);
                    editorRM.toBack();
                    return;
                }
                editor.reloadDataFromRelation();
            }
        }
    }

    public static Node getOtherNode(Way way, Node currentNode) {
        return WayUtils.getOtherNode(way, currentNode);
    }

    /***
     * Sort the members of the PT route.
     *
     * @param rel route to be sorted
     */
    public static void sortPTRouteMembers(Relation rel) {
        if (!RouteUtils.isVersionTwoPTRoute(rel)) {
            return;
        }

        if (rel.hasTag("fixme:relation", "order members")) {
            rel.remove("fixme:relation");
        }
        computeRefs(rel);

        // first loop trough all the members and remove the roles
        List<RelationMember> members = new ArrayList<>();
        List<RelationMember> oldMembers = rel.getMembers();
        for (RelationMember rm : oldMembers) {
            if (!PTStop.isPTPlatform(rm) && !PTStop.isPTStopPosition(rm))
                members.add(new RelationMember("", rm.getMember()));
            else
                members.add(rm);
            rel.removeMember(0);
        }

        // sort the members with the built in sorting function in order to get
        // increased continuity of the ways. In a route with loops it can break up ways that are connected.
        List<RelationMember> sortedMembers = new RelationSorter().sortMembers(members);
        if (countGaps(sortedMembers) < countGaps(members)) {
            members = sortedMembers;
        }

        // divide stops and ways
        List<RelationMember> stops = new ArrayList<>();
        List<RelationMember> wayMembers = new ArrayList<>();
        List<Way> ways = new ArrayList<>();
        List<RelationMember> others = new ArrayList<>();

        for (RelationMember rm : members) {
            if (PTStop.isPTPlatform(rm) || PTStop.isPTStopPosition(rm))
                stops.add(rm);
            else {
                if (rm.getType() == OsmPrimitiveType.WAY) {
                    // Some code depends upon all of these being ways
                    wayMembers.add(rm);
                    ways.add(rm.getWay());
                } else {
                    others.add(rm);
                }
            }
        }
        // If there are no ways/one way, we cannot really sort them.
        if (ways.size() <= 1) {
            rel.setMembers(oldMembers);
            return;
        }
        Optional<List<RelationMember>> alongWays = sortedAlongWays(rel, oldMembers, wayMembers, others);
        if (alongWays.isPresent()) {
            rel.setMembers(alongWays.get());
            return;
        }
        // couple together stop positions and platforms that are part of the same
        // stop. the only way used to determine whether they are part of the same
        // stop or not is the name. this should be improved by using also the distance
        Map<String, List<PTStop>> stopsByName = new HashMap<>();
        List<PTStop> unnamed = new ArrayList<>();
        stops.forEach(rm -> {
            String name = getStopName(rm.getMember());
            if (name != null) {
                if (!stopsByName.containsKey(name))
                    stopsByName.put(name, new ArrayList<>());
                List<PTStop> ls = stopsByName.get(name);
                if (ls.isEmpty()) {
                    ls.add(new PTStop(rm));
                } else {
                    PTStop stp = ls.get(ls.size() - 1);
                    if (!stp.addStopElement(rm)) {
                        ls.add(new PTStop(rm));
                    }
                }
            } else {
                unnamed.add(new PTStop(rm));
            }
        });

        // assign to each stop the corresponding way. if none is found add already
        // the stop to the relation since it is not possible to reason on the order
        StopToWayAssigner assigner = new StopToWayAssigner(ways);
        List<PTStop> ptstops = new ArrayList<>();

        removeWrongSideStops(wayMembers);
        stopsByName.values().forEach(ptstops::addAll);

        Map<Way, List<PTStop>> wayStop = new HashMap<>();

        ptstops.forEach(stop -> {
            Way way = assigner.get(stop);
            if (way == null) {
                addStopToRelation(rel, stop);
            }
            if (!wayStop.containsKey(way))
                wayStop.put(way, new ArrayList<>());
            wayStop.get(way).add(stop);
        });

        unnamed.forEach(stop -> {
            Way way = assigner.get(stop);
            if (way == null) {
                addStopToRelation(rel, stop);
            }
            if (!wayStop.containsKey(way))
                wayStop.put(way, new ArrayList<>());
            wayStop.get(way).add(stop);
        });
        HashMap<Way, ArrayList<PTStop>> RightSideStops = new HashMap<>();
        HashMap<Way, ArrayList<PTStop>> LeftSideStops = new HashMap<>();
        HashMap<Way, Integer> wayAlreadyThere = new HashMap<>();
        HashMap<PTStop, Integer> StopHasBeenChecked = new HashMap<>();
        Way prev1 = null;
        Node strt;
        Node endn = null;
        Node tempstrt;
        Node tempend;
        for (int in = 0; in < ways.size(); in++) {
            Way w = ways.get(in);
            wayAlreadyThere.put(w, 0);
            if (prev1 == null) {
                Way nex = ways.get(in + 1);
                if (w.firstNode().equals(nex.firstNode()) || w.firstNode().equals(nex.lastNode())) {
                    endn = w.firstNode();
                    tempstrt = w.lastNode();
                    tempend = w.firstNode();
                } else {
                    endn = w.lastNode();
                    tempstrt = w.firstNode();
                    tempend = w.lastNode();
                }
            } else {
                strt = endn;
                endn = getOtherNode(w, strt);
                tempstrt = strt;
                tempend = endn;
            }
            if (wayStop.containsKey(w)) {
                for (PTStop pts : wayStop.get(w)) {
                    Node centroidNode;
                    if (pts.isNode()) {
                        centroidNode = pts.getNode();
                    } else {
                        centroidNode = new Node(pts.getMember().getBBox().getCenter());
                    }
                    Pair<Node, Node> segment = GeometryUtils.findNearestSegment(w.getNodePairs(false), centroidNode).map(GeometryUtils.NearestSegment::getSegment).orElse(null);
                    Node node1 = segment.a;
                    Node node2 = segment.b;
                    //if the end (it is not a link at this point) is the starting point of the way nodes
                    if (w.getNodes().get(0).equals(endn)) {
                        for (int i = 0; i < w.getNodes().size() - 1; i++) {
                            if (w.getNodes().get(i) == node1 && w.getNodes().get(i + 1) == node2) {
                                tempend = node1;
                                tempstrt = node2;
                            } else if (w.getNodes().get(i) == node2 && w.getNodes().get(i) == node1) {
                                tempend = node2;
                                tempstrt = node1;
                            }
                        }
                    } else {
                        for (int i = w.getNodes().size() - 1; i > 0; i--) {
                            if (w.getNodes().get(i) == node1 && w.getNodes().get(i - 1) == node2) {
                                tempend = node1;
                                tempstrt = node2;
                            } else if (w.getNodes().get(i) == node2 && w.getNodes().get(i - 1) == node1) {
                                tempend = node2;
                                tempstrt = node1;
                            }
                        }
                    }
                    if (rightSide) {
                        if (GeometryUtils.direction(Pair.create(tempstrt, tempend), pts) <= 0) {
                            if (!RightSideStops.containsKey(w)) {
                                RightSideStops.put(w, new ArrayList<>());
                            }
                            if (StopHasBeenChecked.get(pts) == null) {
                                RightSideStops.get(w).add(pts);
                            }
                        } else {
                            if (!LeftSideStops.containsKey(w)) {
                                LeftSideStops.put(w, new ArrayList<>());
                            }
                            if (StopHasBeenChecked.get(pts) == null) {
                                LeftSideStops.get(w).add(pts);
                            }
                        }
                    } else {
                        if (GeometryUtils.direction(Pair.create(tempstrt, tempend), pts) >= 0) {
                            if (!RightSideStops.containsKey(w)) {
                                RightSideStops.put(w, new ArrayList<>());
                            }
                            if (StopHasBeenChecked.get(pts) == null) {
                                RightSideStops.get(w).add(pts);
                            }
                        } else {
                            if (!LeftSideStops.containsKey(w)) {
                                LeftSideStops.put(w, new ArrayList<>());
                            }
                            if (StopHasBeenChecked.get(pts) == null) {
                                LeftSideStops.get(w).add(pts);
                            }
                        }
                    }
                    StopHasBeenChecked.put(pts, 1);
                }
            }
            prev1 = w;
        }
        // based on the order of the ways, add the stops to the relation
        //my solution
        Map<Way, Boolean> checkValidityOfWrongStops = wayCanBeTraversedAgain(wayMembers);
        for (int i = 0; i < wayMembers.size(); i++) {
            RelationMember wm = wayMembers.get(i);
            Way prev = null;
            Way next = null;
            if (i > 0) {
                RelationMember wmp = wayMembers.get(i - 1);
                if (wmp.getType() == OsmPrimitiveType.WAY)
                    prev = wmp.getWay();
            }
            if (i < wayMembers.size() - 1) {
                RelationMember wmn = wayMembers.get(i + 1);
                if (wmn.getType() == OsmPrimitiveType.WAY)
                    next = wmn.getWay();
            }

            if (wm.getType() == OsmPrimitiveType.WAY) {
                Way curr = wm.getWay();
                if (wayAlreadyThere.get(curr) == 0) {
                    List<PTStop> stps;
                    stps = RightSideStops.get(curr);
                    if (stps != null) {
                        // if for one way there are more than one stop assigned to it,
                        // another sorting step is needed
                        if (stps.size() > 1)
                            stps = sortSameWayStops(stps, curr, prev, next);
                        stps.forEach(stop -> {
                            if (stop != null) {
                                addStopToRelation(rel, stop);
                            }
                        });
                    }
                    wayAlreadyThere.put(curr, 1);
                    if (checkValidityOfWrongStops.get(curr) == null && zooming) {
                        List<PTStop> stp;
                        stp = LeftSideStops.get(curr);
                        if (stp != null) {
                            Collection<Node> pt = new ArrayList<>();
                            if (stp.size() > 1)
                                stp = sortSameWayStops(stp, curr, prev, next);
                            stp.forEach(stop -> {
                                if (stop != null) {
                                    OsmPrimitive shown = stop.getPlatform() != null ? stop.getPlatform() : stop.getNode();
                                    if (!askToRemove(shown, stop.getUniqueId(), pt)) {
                                        addStopToRelation(rel, stop);
                                    }
                                }
                            });
                        }
                    }
                } else {
                    List<PTStop> stps;
                    stps = LeftSideStops.get(curr);
                    if (stps != null) {
                        // if for one way there are more than one stop assigned to it,
                        // another sorting step is needed
                        if (stps.size() > 1)
                            stps = sortSameWayStops(stps, curr, prev, next);
                        stps.forEach(stop -> {
                            if (stop != null) {
                                addStopToRelation(rel, stop);
                            }
                        });
                    }
                }
            }
        }

        wayMembers.forEach(rel::addMember);
        others.forEach(rel::addMember);
    }

    /** Returns how many times a way of the route is not connected to the way before it. */
    private static long countGaps(List<RelationMember> members) {
        List<RelationMember> ways = members.stream()
            .filter(rm -> rm.isWay() && !PTStop.isPTPlatform(rm) && !PTStop.isPTStopPosition(rm)).toList();
        return new WayConnectionTypeCalculator().updateLinks(null, ways).stream().skip(1)
            .filter(link -> !link.linkPrev).count();
    }

    /**
     * Sorts the stops starting from the order they are listed in, where that has to be done: a stop that the route
     * serves more than once has to stay as often as it is listed, and stops that are in the order in which the ways
     * pass them have to stay as they are.
     *
     * @param route the route, for its tags
     * @param listed the members as they were listed
     * @param ways the sorted ways
     * @param others the members that are neither ways nor stops
     * @return the members, or empty if the stops have to be sorted by their ways alone
     */
    private static Optional<List<RelationMember>> sortedAlongWays(Relation route, List<RelationMember> listed,
            List<RelationMember> ways, List<RelationMember> others) {
        List<RelationMember> stops = listed.stream()
            .filter(rm -> PTStop.isPTPlatform(rm) || PTStop.isPTStopPosition(rm)).toList();
        List<RelationMember> members = new ArrayList<>(stops);
        members.addAll(ways);
        members.addAll(others);
        Relation copy = new Relation(route);
        copy.setMembers(members);
        StopOrder order = StopOrder.of(copy);
        boolean repeats = stops.stream().map(RelationMember::getMember).distinct().count() < stops.size();
        boolean inOrder = order.state() == StopOrder.State.IN_ORDER || order.state() == StopOrder.State.PAIRS_APART;
        if (!repeats && !inOrder) {
            return Optional.empty();
        }
        List<RelationMember> sorted = new ArrayList<>(order.sorted());
        if (zooming && order.state() != StopOrder.State.WAYS_DIFFER) {
            Collection<Node> asked = new ArrayList<>();
            Set<OsmPrimitive> seen = new LinkedHashSet<>();
            for (List<RelationMember> stop : order.stops()) {
                RelationMember last = stop.get(stop.size() - 1);
                if (isOnWrongSide(order, last) && seen.add(last.getMember())
                        && askToRemove(last.getMember(), last.getUniqueId(), asked)) {
                    // the stop_position can also belong to the platform across the road, so only where they are together
                    for (int at = Collections.indexOfSubList(sorted, stop); at >= 0; at = Collections.indexOfSubList(sorted, stop)) {
                        sorted.subList(at, at + stop.size()).clear();
                    }
                }
            }
        }
        return Optional.of(sorted);
    }

    /**
     * Shows a stop that the route cannot serve, and asks whether to remove it from the route.
     *
     * @param stop the platform or stop_position
     * @param id the id by which {@link #stopOrderMap} knows the stop
     * @param shown the places of the stops asked about before; the place of this one is added
     * @return whether the mapper wants it removed
     */
    private static boolean askToRemove(OsmPrimitive stop, long id, Collection<Node> shown) {
        shown.add(stop instanceof Node node ? node : new Node(stop.getBBox().getCenter()));
        BoundingXYVisitor bboxCalculator = new BoundingXYVisitor();
        bboxCalculator.computeBoundingBox(shown);
        for (int idx = 0; idx < 7; idx++) {
            bboxCalculator.enlargeBoundingBox();
        }
        var map = MainApplication.getMap();
        if (map != null && map.mapView != null) {
            map.mapView.zoomTo(bboxCalculator);
        }
        final JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(0, 10, 10, 10));
        panel.add(new JLabel(tr("{0} can not be served in this route relation, do you want to remove it?",
            stopOrderMap.get(id))), GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        return JOptionPane.showConfirmDialog(null, panel) == JOptionPane.YES_OPTION;
    }

    /** Whether the route only passes the stop on the side of the road where one cannot get on. */
    private static boolean isOnWrongSide(StopOrder order, RelationMember stop) {
        List<StopOrder.Place> places = order.places(stop.getMember());
        return !places.isEmpty() && places.stream().allMatch(place -> place.side() < 0);
    }

    private static void computeRefs(Relation r) {
        // in the end, draw labels of the given route r:
        int stopCount = 1;

        for (RelationMember rm : r.getMembers()) {
            if (PTStop.isPTPlatform(rm) || PTStop.isPTStopPosition(rm)) {

                StringBuilder sb = new StringBuilder();

                final Integer innerCount = stopCount;
                stopOrderMap.computeIfPresent(rm.getUniqueId(),
                        (x, y) -> sb.append(y).append(";").append(innerCount).toString());
                stopOrderMap.computeIfAbsent(rm.getUniqueId(), y -> sb
                        .append(r.hasKey("ref") ? r.get("ref") : (r.hasKey("name") ? r.get("name") : I18n.trc("abbreviation of not available: the route has no ref and no name", "NA")))
                        .append("-").append(innerCount).toString());

                stopCount++;
            }
        }
    }

    static Node findFirstCommonNode(Way w1, Way w2) {
        return WayUtils.findCommonFirstLastNode(w1, w2).orElse(null);
    }

    private static void addStopToRelation(Relation rel, PTStop stop) {
        if (stop.getStopPositionRM() != null)
            rel.addMember(stop.getStopPositionRM());
        if (stop.getPlatformRM() != null)
            rel.addMember(stop.getPlatformRM());
    }

    private static Map<Way, Boolean> wayCanBeTraversedAgain(List<RelationMember> wayMembers) {
        Way prev;
        Way next;
        HashMap<Way, Boolean> setWay = new HashMap<>();
        HashMap<Way, Pair<Node, Node>> checkWay = new HashMap<>();
        for (int i = 0; i < wayMembers.size(); i++) {
            Node node1 = null;
            Node node2 = null;
            Way curr = wayMembers.get(i).getWay();
            if (i > 0) {
                prev = wayMembers.get(i - 1).getWay();
                node1 = findFirstCommonNode(curr, prev);
            }
            if (i < wayMembers.size() - 1) {
                next = wayMembers.get(i + 1).getWay();
                node2 = findFirstCommonNode(curr, next);
            }
            Pair<Node, Node> par = checkWay.get(curr);
            if (par != null) {
                if (node1 != null) {
                    if (par.b != null) {
                        if (par.b.equals(node1)) {
                            setWay.put(curr, true);
                        }
                    }
                } else if (node2 != null) {
                    if (par.a != null) {
                        if (par.a.equals(node2)) {
                            setWay.put(curr, true);
                        }
                    }
                }
            } else {
                par = new Pair<>(node1, node2);
                checkWay.put(curr, par);
            }
        }
        return setWay;
    }

    // sorts the stops that are assigned to the same way. this is done based on
    // the distance from the previous way.
    public static List<PTStop> sortSameWayStops(List<PTStop> stps, Way way, Way prev, Way next) {
        Map<Node, List<PTStop>> closeNodes = new HashMap<>();
        List<PTStop> noLocationStops = new ArrayList<>();
        List<Node> nodes = way.getNodes();
        for (PTStop stop : stps) {
            Node closest = findClosestNode(stop, nodes);
            if (closest == null) {
                noLocationStops.add(stop);
                continue;
            }
            if (!closeNodes.containsKey(closest)) {
                closeNodes.put(closest, new ArrayList<>());
            }
            closeNodes.get(closest).add(stop);
        }

        boolean reverse = false;

        if (prev != null) {
            reverse = prev.firstNode().equals(way.lastNode()) || prev.lastNode().equals(way.lastNode());
        } else if (next != null) {
            reverse = next.firstNode().equals(way.firstNode()) || next.lastNode().equals(way.firstNode());
        }

        if (reverse)
            Collections.reverse(nodes);

        List<PTStop> ret = getSortedStops(nodes, closeNodes);
        ret.addAll(noLocationStops);
        return ret;
    }

    private static List<PTStop> getSortedStops(List<Node> nodes, Map<Node, List<PTStop>> closeNodes) {
        List<PTStop> ret = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            Node prevNode = i > 0 ? nodes.get(i - 1) : n;
            List<PTStop> stops = closeNodes.get(n);
            if (stops != null) {
                if (stops.size() > 1) {
                    stops.sort((s1, s2) -> {
                        Double d1 = Objects.requireNonNull(stopEastNorth(s1)).distance(prevNode.getEastNorth());
                        Double d2 = Objects.requireNonNull(stopEastNorth(s2)).distance(prevNode.getEastNorth());
                        return d1.compareTo(d2);
                    });
                }
                ret.addAll(stops);
            }
        }

        return ret;
    }

    private static Node findClosestNode(PTStop stop, List<Node> nodes) {
        EastNorth stopEN = stopEastNorth(stop);
        if (stopEN == null)
            return null;
        double minDist = Double.MAX_VALUE;
        Node closest = null;
        for (Node node : nodes) {
            double dist = node.getEastNorth().distance(stopEN);
            if (dist < minDist) {
                minDist = dist;
                closest = node;
            }
        }
        return closest;
    }

    private static EastNorth stopEastNorth(PTStop stop) {
        if (stop.getStopPosition() != null)
            return stop.getStopPosition().getEastNorth();
        OsmPrimitive prim = stop.getPlatform();
        if (prim.getType() == OsmPrimitiveType.WAY)
            return ((Way) prim).firstNode().getEastNorth();
        else if (prim.getType() == OsmPrimitiveType.NODE)
            return ((Node) prim).getEastNorth();
        else
            return null;
    }

    private static String getStopName(OsmPrimitive p) {
        for (Relation ref : Utils.filteredCollection(p.getReferrers(), Relation.class)) {
            if (ref.hasTag("type", "public_transport") && StopUtils.isStopArea(ref) && ref.getName() != null) {
                return ref.getName();
            }
        }
        return p.getName();
    }

    private static void removeWrongSideStops(List<RelationMember> wayMembers) {
        for (int i = 0; i < wayMembers.size(); i++) {
            RelationMember wm = wayMembers.get(i);
            Way prev = null;
            Way next = null;
            if (i > 0) {
                RelationMember wmp = wayMembers.get(i - 1);
                if (wmp.getType() == OsmPrimitiveType.WAY)
                    prev = wmp.getWay();
            }
            if (i < wayMembers.size() - 1) {
                RelationMember wmn = wayMembers.get(i + 1);
                if (wmn.getType() == OsmPrimitiveType.WAY)
                    next = wmn.getWay();
            }
            if (wm.getType() == OsmPrimitiveType.WAY) {
                Way curr = wm.getWay();

                final Optional<Node> firstNode = WayUtils.findFirstCommonNode(curr, prev);
                final Optional<Node> lastNode = WayUtils.findFirstCommonNode(curr, next);
                Logging.info(String.valueOf(i));
                if (firstNode.isPresent() && firstNode.get().equals(curr.getNode(0))) {
                    Logging.info("Front Way 1 == " + curr.getName());
                } else if (firstNode.isPresent() && firstNode.get().equals(curr.getNode(curr.getNodesCount() - 1))) {
                    Logging.info("Back Way 2 == " + curr.getName());
                } else if (lastNode.isPresent() && lastNode.get().equals(curr.getNode(0))) {
                    Logging.info("Back Way 3 == " + curr.getName());
                } else if (lastNode.isPresent() && lastNode.get().equals(curr.getNode(curr.getNodesCount() - 1))) {
                    Logging.info("Front Way 4 == " + curr.getName());
                }
            }
        }
    }

    @Override
    protected void updateEnabledState() {
        setEnabled(editor != null && editor.getRelation() != null && RouteUtils.isPTRoute(EditorTags.of(editorAccess)));
    }
}
