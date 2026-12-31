package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.GridBagLayout;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.NodePair;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.WayBackFinder.Piece;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionSorter;
import org.openstreetmap.josm.plugins.pt_assistant.data.DirectionSorter.Repair;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.editor.DrivingSide;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Pair;
import org.openstreetmap.josm.tools.Utils;

/**
 * Mend the relations for buses, walking and horses by going through each way,
 * sorting them and proposing fixes for the gaps that are found
 *
 * @author Ashish Singh and sudhanshu2
 */
public class PersonalTransportMendRelationAction extends PublicTransportMendRelationAction {
    private static final String FORWARD = ThereAndBack.FORWARD;
    private static final String BACKWARD = ThereAndBack.BACKWARD;
    private static final String ROUTE = "route";
    private static final String ROUNDABOUT = "roundabout";
    private static final String JUNCTION = "junction";
    private static final String BICYCLE = "bicycle";
    /** For how many places at once the roads are downloaded, the nearest ones first. */
    private static final int MOST_PLACES = 300;

    ////////////////////////Assigning Variables///////////////

    Way lastForWay;
    Way lastBackWay;
    /** What the mapper answered about the way back. */
    private Answers answers;
    /** The way back that was added last. */
    private Added added;
    /** The ways of the stretches where the directions part that were sorted in this walk. */
    private Set<Set<Way>> sorted;
    /** The ways that have a role, but not the other direction next to them: with the node where people enter them. */
    private Map<Way, Node> open;
    HashMap<Node, Integer> isThere = new HashMap<>();
    HashMap<Way, Integer> isWaythere = new HashMap<>();
    List<WayConnectionType> links;
    WayConnectionType link;
    WayConnectionType prelink;
    List<List<Way>> directroutes;
    WayConnectionTypeCalculator connectionTypeCalculator = new WayConnectionTypeCalculator();

    /////////////Editor Access To Bicycle Routing Helper//////////////

    public PersonalTransportMendRelationAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess);
    }

    /////////////on action call initialise()/////////////

    @Override
    public void initialise() {
        save();
        sortBelow(super.relation.getMembers());
        super.members = super.editor.getRelation().getMembers();
        super.members.removeIf(m -> !m.isWay());
        updateLinks();
        if (!super.halt) {
            updateStates();
            getListOfAllWays();
            makepanelanddownloadArea();
        } else {
            super.halt = false;
            callNextWay(super.currentIndex);
        }
    }

    @Override
    List<RelationMember> editorMembers() {
        List<RelationMember> ways = editorRows();
        ways.removeIf(m -> !m.isWay());
        return ways;
    }

    /** The editor also lists the nodes of the route, such as guideposts, which are not in {@link #members}. */
    @Override
    int row(int index) {
        return IntStream.range(0, super.memberTableModel.getRowCount())
            .filter(i -> super.memberTableModel.getValue(i).isWay()).skip(index).findFirst().orElseThrow();
    }

    @Override
    protected String getOverpassApiWaySelectorString() {
        return "[\"highway\"][\"highway\"!=\"motorway\"]";
    }

    ////////calling the nextway /////////
    //this function has to iterate over all super.members of relation table doesn't matter they are broken or not
    //so after every filtering this function has to be called with super.currentIndex+1
    @Override
    public void callNextWay(int idx) {
        save();
        Logging.debug("Index + " + idx);
        super.downloadCounter++;
        int current = sortDirections(idx);
        if (passesSplit(current) || offersWayBack(current)) {
            return;
        }
        if (!super.abort && current < super.members.size() && current == endOfLine() - 1 && current < super.members.size() - 1) {
            passed(super.members.get(current).getWay());
            deleteExtraWays();
            return;
        }
        walkFrom(current);
    }

    private void walkFrom(int idx) {
        if (idx < super.members.size() && isRouteWayMember(super.members.get(idx))) {
            if (super.currentNode == null)
                super.noLinkToPreviousWay = true;

            int nexidx = getNextWayIndex(idx);
            if (nexidx >= super.members.size()) {
                deleteExtraWays();
                makeNodesZeros();
                return;
            }

            link = links.get(nexidx);
            prelink = links.get(idx);

            if (prelink.isOnewayLoopBackwardPart) {
                lastBackWay = super.members.get(idx).getWay();
            }
            if (prelink.isOnewayLoopForwardPart) {
                lastForWay = super.members.get(idx).getWay();
            }

            Way way = super.members.get(idx).getWay();
            passed(way);
            super.wayToReachAfterGap = super.members.get(nexidx).getWay();
            Node node = checkVaildityOfWays(way, nexidx);
            if (super.abort || super.nextIndex) {
                super.nextIndex = false;
                return;
            } else {
                super.nextIndex = true;
            }
            if (super.noLinkToPreviousWay) {
                if (node == null) {
                    super.currentWay = way;
                    super.nextIndex = false;
                    findNextWayBeforeDownload(way, way.firstNode(), way.lastNode());
                } else {
                    super.noLinkToPreviousWay = false;
                    super.previousWay = way;
                    super.currentNode = getOtherNode(super.wayToReachAfterGap, node);
                    super.nextIndex = false;
                    downloadAreaAroundWay(way);
                }
            } else {
                if (node == null) {
                    if (super.members.get(super.currentIndex).getRole().equals(FORWARD)
                            && prelink.isOnewayLoopBackwardPart) {
                        node = way.lastNode();
                    } else if (super.members.get(super.currentIndex).getRole().equals(BACKWARD)
                            && prelink.isOnewayLoopForwardPart) {
                        node = way.lastNode();
                    } else {
                        if (super.currentIndex - 1 >= 0) {
                            Way prevw = super.members.get(super.currentIndex - 1).getWay();
                            if (Objects.equals(prevw.firstNode(), way.lastNode()) || Objects.equals(prevw.lastNode(), way.lastNode())) {
                                node = way.lastNode();
                            } else {
                                node = way.firstNode();
                            }
                        }
                    }
                    if (link.isOnewayLoopBackwardPart) {
                        super.previousWay = way;
                        super.nextIndex = false;
                        if (isThere.get(way.firstNode()) != null && isThere.get(way.firstNode()) != 0) {
                            node = way.firstNode();
                        } else {
                            node = way.lastNode();
                        }
                        downloadAreaAroundWay(way);
                    } else {
                        super.currentNode = getOtherNode(way, node);
                        super.currentWay = way;
                        super.nextIndex = false;
                        findNextWayBeforeDownload(way, super.currentNode);
                    }
                } else {
                    super.previousWay = way;
                    super.currentNode = getOtherNode(super.wayToReachAfterGap, node);
                    super.nextIndex = false;
                    downloadAreaAroundWay(way);
                }
            }

        }
        if (super.abort)
            return;

        if (idx >= super.members.size() - 1) {
            deleteExtraWays();
            makeNodesZeros();
        } else if (super.nextIndex) {
            callNextWay(++super.currentIndex);
        }
    }

    @Override
    boolean checkOneWaySatisfiability(Way way, Node node) {
        if (!answers().bothWays.contains(way) && !open().getOrDefault(way, node).equals(node)) {
            return false;
        }
        String[] acceptedTags = new String[] { "yes", "designated" };

        if ((link.isOnewayLoopBackwardPart && super.relation.hasTag(ROUTE, BICYCLE))
                || prelink.isOnewayLoopBackwardPart) {
            return true;
        }

        if (way.hasTag("oneway:bicycle", acceptedTags) && Objects.equals(way.lastNode(), node)
                && relation.hasTag(ROUTE, BICYCLE))
            return false;

        if (!WayUtils.isNonSplitRoundAbout(way) && way.hasTag(JUNCTION, ROUNDABOUT) && Objects.equals(node, way.lastNode())) {
            return false;
        }

        if (RouteUtils.isOnewayForBicycles(way) == 0)
            return true;
        else if (RouteUtils.isOnewayForBicycles(way) == 1 && Objects.equals(way.lastNode(), node))
            return false;
        else if (RouteUtils.isOnewayForBicycles(way) == -1 && Objects.equals(way.firstNode(), node))
            return false;

        return true;
    }

    private Node checkVaildityOfWays(Way way, int nexidx) { // TODO: Fix typo: vaildity → validity
        boolean nexWayDelete = false;
        Node node = null;
        super.nextIndex = false;
        super.notice = null;
        final NodePair commonEndNodes = WayUtils.findCommonFirstLastNodes(super.wayToReachAfterGap, way);
        if (commonEndNodes.getA() != null && commonEndNodes.getB() != null) {
            nexWayDelete = true;
            super.notice = "Multiple common nodes found between current and next way";
        } else if (commonEndNodes.getA() != null) {
            node = commonEndNodes.getA();
        } else if (commonEndNodes.getB() != null) {
            node = commonEndNodes.getB();
        } else {
            // the nodes can be one of the intermediate nodes
            for (Node n : super.wayToReachAfterGap.getNodes()) {
                if (way.getNodes().contains(n)) {
                    node = n;
                    super.currentNode = n;
                }
            }
        }
        if (node != null && isRestricted(super.wayToReachAfterGap, way, node)) {
            nexWayDelete = true;
        }
        if (WayUtils.isNonSplitRoundAbout(way)) {
            nexWayDelete = false;
            for (Node n : way.getNodes()) {
                if (Objects.equals(super.wayToReachAfterGap.firstNode(), n) || Objects.equals(super.wayToReachAfterGap.lastNode(), n)) {
                    node = n;
                    super.currentNode = n;
                }
            }
        }

        if (WayUtils.isNonSplitRoundAbout(super.wayToReachAfterGap)) {
            nexWayDelete = false;
        }

        if (node != null && !checkOneWaySatisfiability(super.wayToReachAfterGap, node)) {
            nexWayDelete = true;
            super.notice = "vehicle travels against oneway restriction";
        }
        if (nexWayDelete) {
            super.currentWay = way;
            super.nextIndex = true;
            removeWay(nexidx, "vehicle travels against oneway restriction".equals(super.notice) ? node : null);
            return null;
        }

        super.nextIndex = false;
        return node;

    }

    @Override
    void findNextWayAfterDownload(Way way, Node node1, Node node2) {
        // TODO Auto-generated method stub
        super.currentWay = way;
        if (super.abort)
            return;
        List<Way> parentWays = findNextWay(way, node1);

        if (node2 != null) {
            parentWays.addAll(findNextWay(way, node2));
        }
        directroutes = getDirectRouteBetweenWaysByLookingAtOtherRouteRelations(super.currentWay, super.wayToReachAfterGap);
        if (directroutes == null || directroutes.isEmpty()) {
            super.showOption0 = false;
        } else {
            super.showOption0 = true;
        }
        if (directroutes != null && !directroutes.isEmpty() && !super.shorterRoutes && !parentWays.isEmpty()
                && super.notice == null) {
            displayFixVariantsWithOverlappingWays(directroutes);
            return;
        }
        if (parentWays.size() == 1) {
            goToNextWays(parentWays.get(0), way, new ArrayList<>());
        } else if (parentWays.size() > 1) {
            super.nextIndex = false;
            displayFixVariants(parentWays);
        } else {
            super.nextIndex = true;
            if (super.currentIndex >= super.members.size() - 1) {
                deleteExtraWays();
                makeNodesZeros();
            } else {
                callNextWay(++super.currentIndex);
            }
        }
    }

    @Override
    List<List<Way>> getDirectRouteBetweenWaysByLookingAtOtherRouteRelations(Way current, Way next) {
        //trying to find the other route relations which can connect these ways
        List<List<Way>> list = new ArrayList<>();
        List<Relation> r1;
        List<Relation> r2;
        try {
            r1 = new ArrayList<>(Utils.filteredCollection(current.getReferrers(), Relation.class));
            r2 = new ArrayList<>(Utils.filteredCollection(next.getReferrers(), Relation.class));
        } catch (Exception e) {
            Logging.error(e);
            return list;
        }

        List<Relation> rel = new ArrayList<>();
        //checking whether relations you are getting are bicycle routes or not
        String value = super.relation.get(ROUTE);

        for (Relation R1 : r1) {
            if (r2.contains(R1) && value.equals(R1.get(ROUTE)))
                rel.add(R1);
        }
        rel.remove(super.relation);

        for (Relation r : rel) {
            List<Way> lst = searchWayFromOtherRelations(r, current, next, false);
            boolean alreadyPresent = false;
            if (lst != null) {
                for (List<Way> l : list) {
                    if (l.containsAll(lst)) {
                        alreadyPresent = true;
                        break;
                    }
                }
                if (!alreadyPresent)
                    list.add(lst);
            }
            lst = searchWayFromOtherRelations(r, current, next, true);

            if (lst != null) {
                alreadyPresent = false;
                for (List<Way> l : list) {
                    if (l.containsAll(lst)) {
                        alreadyPresent = true;
                        break;
                    }
                }
                if (!alreadyPresent)
                    list.add(lst);
            }
        }

        return list;
    }

    List<Way> searchWayFromOtherRelations(Relation r, Way current, Way next, boolean reverse) {
        List<RelationMember> member = r.getMembers();
        List<Way> lst = new ArrayList<>();
        boolean canAdd = false;
        Way prev = null;
        for (RelationMember relationMember : member) {
            if (relationMember.isWay()) {
                Way w = relationMember.getWay();
                if (!reverse) {
                    if (w.equals(current)) {
                        lst.clear();
                        canAdd = true;
                        prev = w;
                    } else if (w.equals(next) && !lst.isEmpty()) {
                        return lst;
                    } else if (canAdd) {
                        if (findNumberOfCommonNodes(w, prev) != 0) {
                            lst.add(w);
                            prev = w;
                        } else {
                            break;
                        }
                    }
                } else {
                    if (w.equals(next)) {
                        lst.clear();
                        canAdd = true;
                        prev = w;
                    } else if (w.equals(current) && !lst.isEmpty()) {
                        Collections.reverse(lst);
                        return lst;
                    } else if (canAdd) {
                        // not valid in reverse if it is oneway or part of roundabout
                        if (findNumberOfCommonNodes(w, prev) != 0 && RouteUtils.isOnewayForBicycles(w) == 0
                                && !WayUtils.isPartOfSplitRoundAbout(w)) {
                            lst.add(w);
                            prev = w;
                        } else {
                            break;
                        }
                    }
                }
            }
        }
        return null;
    }

    @Override
    List<Way> removeInvalidWaysFromParentWays(List<Way> parentWays, Node node, Way way) {
        parentWays.remove(way);
        if (super.abort)
            return null;
        List<Way> waysToBeRemoved = new ArrayList<>();
        // check if any of the way is joining with its intermediate nodes
        List<Way> waysToBeAdded = new ArrayList<>();
        for (Way w : parentWays) {
            if (node != null && !w.isFirstLastNode(node)) {
                Way w1 = new Way();
                Way w2 = new Way();

                List<Node> lst1 = new ArrayList<>();
                List<Node> lst2 = new ArrayList<>();
                boolean firsthalf = true;

                for (Pair<Node, Node> nodePair : w.getNodePairs(false)) {
                    if (firsthalf) {
                        lst1.add(nodePair.a);
                        lst1.add(nodePair.b);
                        if (nodePair.b.equals(node))
                            firsthalf = false;
                    } else {
                        lst2.add(nodePair.a);
                        lst2.add(nodePair.b);
                    }
                }

                w1.setNodes(lst1);
                w2.setNodes(lst2);

                w1.setKeys(w.getKeys());
                w2.setKeys(w.getKeys());

                if (!w.hasTag(JUNCTION, ROUNDABOUT)) {
                    waysToBeRemoved.add(w);
                    waysToBeAdded.add(w1);
                    waysToBeAdded.add(w2);
                }
                // if(IsWaythere.get(w))
            }
        }

        // check if one of the way's intermediate node equals the first or last node of next way,
        // if so then break it(finally split in method getNextWayAfterSelection if the way is chosen)
        for (Way w : parentWays) {
            Node nextWayNode = null;
            if (w.getNodes().contains(super.wayToReachAfterGap.firstNode()) && !w.isFirstLastNode(super.wayToReachAfterGap.firstNode())) {
                nextWayNode = super.wayToReachAfterGap.firstNode();
            } else if (w.getNodes().contains(super.wayToReachAfterGap.lastNode())
                    && !w.isFirstLastNode(super.wayToReachAfterGap.lastNode())) {
                nextWayNode = super.wayToReachAfterGap.lastNode();
            }

            if (nextWayNode != null) {
                Way w1 = new Way();
                Way w2 = new Way();

                List<Node> lst1 = new ArrayList<>();
                List<Node> lst2 = new ArrayList<>();
                boolean firsthalf = true;

                for (Pair<Node, Node> nodePair : w.getNodePairs(false)) {
                    if (firsthalf) {
                        lst1.add(nodePair.a);
                        lst1.add(nodePair.b);
                        if (nodePair.b.equals(nextWayNode))
                            firsthalf = false;
                    } else {
                        lst2.add(nodePair.a);
                        lst2.add(nodePair.b);
                    }
                }

                w1.setNodes(lst1);
                w2.setNodes(lst2);

                w1.setKeys(w.getKeys());
                w2.setKeys(w.getKeys());

                if (!w.hasTag(JUNCTION, ROUNDABOUT)) {
                    waysToBeRemoved.add(w);
                    if (w1.containsNode(node))
                        waysToBeAdded.add(w1);
                    if (w2.containsNode(node))
                        waysToBeAdded.add(w2);
                }
            }
        }
        parentWays.addAll(waysToBeAdded);
        // one way direction doesn't match
        parentWays.stream().filter(it -> WayUtils.isOneWay(it) && !checkOneWaySatisfiability(it, node))
                .forEach(waysToBeRemoved::add);

        parentWays.removeAll(waysToBeRemoved);
        waysToBeRemoved.clear();

        for (Way w : parentWays) {
            if (WayUtils.findNumberOfCommonFirstLastNodes(way, w) != 1 && !w.hasTag(JUNCTION, ROUNDABOUT)) {
                waysToBeRemoved.add(w);
            }
        }

        // check if any of them belong to roundabout, if yes then show ways accordingly
        parentWays.stream()
                .filter(it -> it.hasTag(JUNCTION, ROUNDABOUT)
                        && WayUtils.findNumberOfCommonFirstLastNodes(way, it) == 1 && it.lastNode().equals(node))
                .forEach(waysToBeRemoved::add);

        // check mode of transport, also check if there is no loop
        if (super.relation.hasTag(ROUTE, BICYCLE)) {
            parentWays.stream().filter(it -> !WayUtils.isSuitableForBicycle(it)).forEach(waysToBeRemoved::add);
        }

        parentWays.stream().filter(it -> it.equals(super.previousWay)).forEach(waysToBeRemoved::add);

        parentWays.removeAll(waysToBeRemoved);
        waysToBeRemoved.clear();

        // check restrictions
        parentWays.stream().filter(it -> isRestricted(it, way, node)).forEach(waysToBeRemoved::add);
        for (Way w : parentWays) {
            if (isWaythere.get(w) != null) {
                waysToBeRemoved.add(w);
            }
        }
        parentWays.removeAll(waysToBeRemoved);
        return parentWays;
    }

    @Override
    public void backTrack(Way way, int idx) {
        if (idx >= super.backNodes.size() - 1) {
            super.currentNode = previousCurrentNode;
            callNextWay(super.currentIndex);
            return;
        }
        Node nod = super.backNodes.get(idx);
        if (way.isInnerNode(nod)) {
            List<Way> fixVariants = new ArrayList<>();
            List<Way> allWays = nod.getParentWays();
            if (allWays != null) {
                for (Way w : allWays) {
                    if (!w.equals(super.currentWay)) {
                        if (!WayUtils.isOneWay(w)) {
                            if (relation.hasTag(ROUTE, "bus")) {
                                if (WayUtils.isSuitableForBuses(w)) {
                                    fixVariants.add(w);
                                }
                            } else if (relation.hasTag(ROUTE, BICYCLE)) {
                                if (WayUtils.isSuitableForBicycle(w)) {
                                    fixVariants.add(w);
                                }
                            }
                        } else {
                            if (w.firstNode().equals(nod)) {
                                if (relation.hasTag(ROUTE, "bus")) {
                                    if (WayUtils.isSuitableForBuses(w)) {
                                        fixVariants.add(w);
                                    }
                                } else if (relation.hasTag(ROUTE, BICYCLE)) {
                                    if (WayUtils.isSuitableForBicycle(w)) {
                                        fixVariants.add(w);
                                    }
                                }
                            } else {
                                if (relation.hasTag(ROUTE, "bus")) {
                                    if (RouteUtils.isOnewayForPublicTransport(w) == 0) {
                                        fixVariants.add(w);
                                    }
                                } else if (relation.hasTag(ROUTE, BICYCLE)) {
                                    if (RouteUtils.isOnewayForBicycles(w) == 0) {
                                        fixVariants.add(w);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            super.currentNode = nod;
            if (!fixVariants.isEmpty()) {
                displayBacktrackFixVariant(fixVariants, idx);
            } else {
                backTrack(way, idx + 1);
            }
        }
    }

    @Override
    void removeMembers(Collection<Integer> indexes) {
        super.removeMembers(indexes);
        updateLinks();
    }

    @Override
    void insertMembers(List<RelationMember> added, int index) {
        super.insertMembers(added, index);
        updateLinks();
    }

    @Override
    void getNextWayAfterSelection(List<Way> ways) {
        if (ways != null) {
            /*
             * check if the selected way is not a complete way but rather a part of a parent
             * way, then split the actual way (the partial way was created in method
             * removeViolatingWaysFromParentWays but here we are finally splitting the
             * actual way and adding to the relation) here there can be 3 cases - 1) if the
             * current node is the node splitting a certain way 2) if next way's first node
             * is splitting the way 3) if next way's last node is splitting the way
             */
            Logging.debug("Number of ways " + ways.size());
            int ind = super.currentIndex;
            Way prev = super.currentWay;
            for (int i = 0; i < ways.size(); i++) {
                Way w = ways.get(i);
                if (w.isNew()) {
                    Way added = addPiece(w, prev, ind);
                    if (added != null) {
                        prev = added;
                        ind++;
                    }
                } else {
                    addNewWays(Collections.singletonList(w), ind);
                    prev = w;
                    ind++;
                    if (findNextWay(w, super.currentNode).size() >= 2) {
                        break;
                    }
                }
            }
            Way way = super.members.get(super.currentIndex).getWay();
            Way nextw = super.members.get(super.currentIndex + 1).getWay();
            Node n = WayUtils.findCommonFirstLastNode(nextw, way, super.currentNode).orElse(null);
            if (n != null) {
                super.currentNode = getOtherNode(nextw, n);
            } else {
                Node node1 = super.currentWay.firstNode();
                Node node2 = super.currentWay.lastNode();
                if (nextw.firstNode().equals(node1) || nextw.lastNode().equals(node1)) {
                    super.currentNode = getOtherNode(nextw, node1);
                } else {
                    super.currentNode = getOtherNode(nextw, node2);
                }
            }
            if (isThere.get(super.currentNode) != null && isThere.get(super.currentNode) >= 3
                    && closeCircle(super.currentIndex + 1, super.currentNode)) {
                return;
            }
            save();
        } else {
            super.currentNode = null;
        }
        super.previousWay = super.currentWay;
        if (super.currentIndex < super.members.size() - 1) {
            callNextWay(++super.currentIndex);
        } else {
            deleteExtraWays();
            makeNodesZeros();
        }
    }

    @Override
    void addNewWays(List<Way> ways, int i) {
        if (ways.isEmpty()) {
            return;
        }
        try {
            Way w = ways.get(0);
            for (int k = 0; k < ways.size(); k++) {
                // check if the way that is getting added is already present or not
                if (!super.waysAlreadyPresent.containsKey(ways.get(k)) && isWaythere.get(ways.get(k)) == null) {
                    super.waysAlreadyPresent.put(ways.get(k), 1);
                    passed(ways.get(k));
                } else {
                    deleteWayAfterIndex(ways.get(k), i);
                }
            }
            insertMembers(withoutRole(ways), i);
            noteAdded(ways);
            save();
            super.currentNode = getOtherNode(w, super.currentNode);
        } catch (Exception e) {
            Logging.error(e);
        }
    }

    // ------------------------------------------------------------------ the ways that the route has already

    /**
     * Gives the ways after a member their roles and their order where the directions part, as far as that follows from the
     * ways that the route has. What the mapper took back is not done again.
     *
     * @param idx the index of the current member
     * @return its index after that
     */
    private int sortDirections(int idx) {
        if (super.abort || idx >= super.members.size() || !RouteUtils.isBicycleRoute(super.relation) || isRoundTrip()) {
            return idx;
        }
        int current = idx;
        removeCopies(current);
        Repair repair = nextRepair(current);
        while (repair != null) {
            sorted().add(repair.ways());
            int count = repair.count();
            int first = repair.first();
            int before = (int) repair.elsewhere().stream().filter(i -> i < first).count();
            List<Integer> removed = new ArrayList<>(repair.elsewhere());
            IntStream.range(first, first + count).forEach(removed::add);
            removeMembers(removed);
            insertMembers(repair.members(), first - before - 1);
            noteDirections(repair.members());
            int walked = idx;
            current -= (int) repair.elsewhere().stream().filter(i -> i < walked).count();
            super.currentIndex = current;
            save();
            repair = nextRepair(current);
        }
        current = putStraysAtEnd(current);
        open = DirectionSorter.open(super.relation, super.members);
        updateLinks();
        return current;
    }

    /** Takes out ways that the route has twice, where they interrupt it. */
    private void removeCopies(int current) {
        List<Integer> copies = DirectionSorter.copies(super.relation, super.members).stream().filter(i -> i > current).toList();
        if (!copies.isEmpty()) {
            noteRemoved(copies.stream().map(i -> super.members.get(i).getWay()).toList(),
                () -> tr("the route has the way in another place as well, and was interrupted here"));
            removeMembers(copies);
            save();
        }
    }

    /**
     * Ways that lead away from the route, or lie loose, can be a part of the other direction somewhere. They go to the end of
     * the list, so that the route is not interrupted; the helper uses them when it looks for the other direction.
     */
    private int putStraysAtEnd(int current) {
        List<Integer> between = DirectionSorter.strays(super.relation, super.members).between();
        List<RelationMember> strays = between.stream().filter(i -> i > current).map(super.members::get).toList();
        Set<Way> ways = strays.stream().map(RelationMember::getWay).collect(Collectors.toSet());
        if (!strays.isEmpty() && sorted().add(ways)) {
            removeMembers(between.stream().filter(i -> i > current).toList());
            insertMembers(strays, super.members.size() - 1);
            journal().changed(HelperJournal.Kind.REORDERED, ways.size(), trn("Put {0} way at the end of the list: {1}",
                "Put {0} ways at the end of the list: {1}", ways.size(), ways.size(), names(ways)),
                () -> tr("the route was interrupted there, and goes on without it"));
            save();
        }
        return current;
    }

    /** Returns the ways that the route has already, but that are not on its line. */
    Set<Way> strays() {
        DirectionSorter.Strays found = DirectionSorter.strays(super.relation, super.members);
        Set<Way> ways = new HashSet<>(found.apart());
        found.between().forEach(i -> ways.add(super.members.get(i).getWay()));
        super.members.subList(super.members.size() - found.atEnd(), super.members.size()).forEach(m -> ways.add(m.getWay()));
        return ways;
    }

    /** Returns the index after the last member on the line of the route: after it, the list can have ways that lead away from it. */
    private int endOfLine() {
        return super.members.size() - (RouteUtils.isBicycleRoute(super.relation) && !isRoundTrip()
            ? DirectionSorter.strays(super.relation, super.members).atEnd() : 0);
    }

    private void updateLinks() {
        // a role without the other direction next to it does not make a loop
        links = connectionTypeCalculator.updateLinks(super.members.stream()
            .map(m -> m.isWay() && open().containsKey(m.getWay()) ? new RelationMember("", m.getMember()) : m).toList());
    }

    private Map<Way, Node> open() {
        return open == null ? Map.of() : open;
    }

    /** Returns a stretch, and the ones that go on over the next ways of the route that people can take in both directions. */
    List<WayBack.Stretch> longer(WayBack.Stretch stretch, int most) {
        List<WayBack.Stretch> all = new ArrayList<>(List.of(stretch));
        List<Step> steps = new ArrayList<>(stretch.steps());
        for (int i = stretch.first() + steps.size(); i < super.members.size() && all.size() <= most; i++) {
            RelationMember member = super.members.get(i);
            Node at = steps.get(steps.size() - 1).to();
            if (!stretch.known().isOpen(member) || member.getWay().isClosed() || !member.getWay().isFirstLastNode(at)
                    || steps.stream().anyMatch(s -> s.way().equals(member.getWay()))) {
                break;
            }
            Step step = new Step(member.getWay(), at);
            if (stretch.isOneDirection(step)) {
                break;
            }
            steps.add(step);
            all.add(new WayBack.Stretch(stretch.first(), List.copyOf(steps), stretch.known()));
        }
        return all;
    }

    private Repair nextRepair(int current) {
        return DirectionSorter.repairs(super.relation, super.members).stream()
            .filter(r -> r.first() > current && !r.elsewhere().contains(current) && !sorted().contains(r.ways()))
            .findFirst().orElse(null);
    }

    /** Returns the stretches that were sorted in this walk. */
    Set<Set<Way>> sorted() {
        if (sorted == null) {
            sorted = new HashSet<>();
        }
        return sorted;
    }

    /** Goes past the stretch after a member where the directions part and join, if nothing is wrong with it. */
    private boolean passesSplit(int idx) {
        if (super.abort || !RouteUtils.isBicycleRoute(super.relation) || idx >= super.members.size()) {
            return false;
        }
        int next = getNextWayIndex(idx);
        if (next >= super.members.size() || super.members.get(next).getRole().isEmpty()) {
            return false;
        }
        ThereAndBack read = ThereAndBack.of(super.relation, super.members);
        ThereAndBack.Split split = read.splits().stream().filter(s -> s.part() != null && s.join() != null
            && !s.back().isEmpty() && s.there().get(0) == next).findFirst().orElse(null);
        if (split == null || Stream.concat(split.there().stream(), split.back().stream()).anyMatch(i -> !read.problems(i).isEmpty())) {
            return false;
        }
        int last = Math.max(split.there().get(split.there().size() - 1), split.back().get(split.back().size() - 1));
        super.members.subList(idx, last + 1).stream().filter(RelationMember::isWay).map(RelationMember::getWay).forEach(this::passed);
        super.noLinkToPreviousWay = false;
        super.previousWay = null;
        super.currentIndex = last;
        super.currentWay = super.members.get(last).getWay();
        super.currentNode = split.join();
        goOnFrom(split.join());
        return true;
    }

    /** Tells that ways got the roles and the order that they need. */
    private void noteDirections(List<RelationMember> members) {
        List<Way> only = members.stream().filter(m -> !m.getRole().isEmpty()).map(RelationMember::getWay).toList();
        journal().changed(HelperJournal.Kind.REORDERED, only.size(), trn("Gave {0} way the role it needs, and put it in its place: {1}",
            "Gave {0} ways the roles they need, and put them in order: {1}", only.size(), only.size(), names(only)),
            () -> trn("it is only taken there or only back; the role tells whether that is in the direction in which it is drawn",
                "they are only taken there or only back; the role tells whether that is in the direction in which they are drawn",
                only.size()));
    }

    // ------------------------------------------------------------------ the way back

    /**
     * Gives the ways of a circle that was drawn their roles. It went there and back in one go: the place where the route
     * goes on is the one that is nearest to the next way of the route.
     *
     * @param last the index of the last way of the circle
     * @param part where it is closed, and where it started
     * @return whether it is a circle; the walk goes on after it then
     */
    boolean closeCircle(int last, Node part) {
        if (isRoundTrip()) {
            return false;
        }
        List<Step> steps = new ArrayList<>();
        Node to = part;
        int first = last + 1;
        do {
            first--;
            Way way = first < 0 ? null : super.members.get(first).getWay();
            if (way == null || way.isClosed() || !way.isFirstLastNode(to) || !super.members.get(first).getRole().isEmpty()) {
                return false;
            }
            to = getOtherNode(way, to);
            steps.add(0, new Step(way, to));
        } while (!to.equals(part));
        Way next = getNextWayIndex(last) < super.members.size() ? super.members.get(getNextWayIndex(last)).getWay()
            : super.wayToReachAfterGap;
        int there = 1 + IntStream.range(0, steps.size() - 1).boxed()
            .min(Comparator.comparingDouble(i -> WayUtils.calcDistanceSqToFirstOrLastWayNode(steps.get(i).to(), next))).orElse(0);
        replaceStretch(new WayBack.Stretch(first, steps, new WayBack.Directions(Set.of(), Map.of())),
            ThereAndBack.arrange(steps.subList(0, there), steps.subList(there, steps.size())), steps.get(there - 1).to(),
            steps.stream().map(Step::way).toList());
        return true;
    }

    /** Returns whether people ride the route in one direction, and end where they started. */
    private boolean isRoundTrip() {
        return super.relation.hasTag("roundtrip", "yes");
    }

    /** Returns the ways without a role up to the white one. */
    private WayBack.Stretch stretch() {
        return stretch(super.currentIndex, super.currentNode);
    }

    /** Returns the ways without a role up to a member; null if there are none, or people do not ride back. */
    private WayBack.Stretch stretch(int last, Node end) {
        if (!RouteUtils.isBicycleRoute(super.relation) || isRoundTrip()) {
            return null;
        }
        return WayBack.stretch(super.members, last, end, new WayBack.Directions(answers().bothWays, open()));
    }

    @Override
    List<ChoiceOption> choicesOfMode() {
        mapKeyActions().remove(WayBack.KEY);
        WayBack.Stretch there = stretch();
        return there == null ? List.of() : List.of(new ChoiceOption(WayBack.KEY, tr("Way back"), null,
            () -> new WayBack(this, there, () -> callNextWay(super.currentIndex)).propose()));
    }

    @Override
    String hintOfMode() {
        return WayBack.hint(stretch());
    }

    /**
     * Asks for the way back where a stretch that people cannot ride back along may be over: the next way can be taken in
     * both directions.
     *
     * @return whether the question is shown; the walk goes on when it is answered
     */
    private boolean offersWayBack(int idx) {
        if (idx >= endOfLine() - 1 || super.abort) {
            return false;
        }
        WayBack.Stretch there = stretch(idx, null);
        RelationMember next = super.members.get(idx + 1);
        if (there == null || !there.known().isOpen(next) || !next.getWay().isFirstLastNode(there.end())
                || there.isOneDirection(new Step(next.getWay(), there.end())) || RouteUtils.isOnewayForBicycles(next.getWay()) != 0) {
            return false;
        }
        List<Way> ways = there.oneDirection();
        if (ways.isEmpty() || answers().later.containsAll(ways) || answers().notAfter.contains(there.lastWay())) {
            return false;
        }
        Runnable goOn = () -> callNextWay(idx);
        askForWayBack(there, noOtherWay(ways),
            List.of(new ChoiceOption('G', trn("Keep it, only for the way there. Go to the next way, and ask again there",
                "Keep them, only for the way there. Go to the next way, and ask again there", ways.size()), null, () -> {
                    answers().notAfter.add(there.lastWay());
                    goOn.run();
                }), new ChoiceOption('N', tr("Go on, and ask again at the end of the route"), null, () -> {
                answers().later.addAll(ways);
                goOn.run();
            })), goOn);
        return true;
    }

    private static String noOtherWay(List<Way> ways) {
        return trn("The white way ({0}) is oneway for bicycles, and the route has no other way to ride back. "
                + "Which way do people ride back?",
            "The white ways ({0}) are oneway for bicycles, and the route has no other way to ride back. "
                + "Which way do people ride back?", ways.size(), names(ways));
    }

    /** Ways that people can only take back belong in the route: it needs a way there next to them. */
    @Override
    void removeWay(int j, Node entry) {
        Runnable remove = () -> super.removeWay(j, entry);
        WayBack.Stretch before = stretch(super.currentIndex, entry);
        if (entry == null || before == null || j != super.currentIndex + 1 || !entry.equals(before.end())) {
            remove.run();
            return;
        }
        List<Step> steps = new ArrayList<>(before.steps());
        Node at = entry;
        for (int i : againstOnewayRun(j, entry)) {
            Way way = super.members.get(i).getWay();
            if (i != before.first() + steps.size() || !before.known().isOpen(super.members.get(i)) || !way.isFirstLastNode(at)) {
                remove.run();
                return;
            }
            steps.add(new Step(way, at));
            at = getOtherNode(way, at);
        }
        new WayThere(this, new WayBack.Stretch(before.first(), steps, before.known()), before.steps().size(), remove).propose();
    }

    /**
     * Asks for the way back, and shows the ones there are.
     *
     * @param there the way there
     * @param question what is asked
     * @param others the answers that only belong to this question
     * @param goOn asks again what still has to be asked, and goes on
     */
    private void askForWayBack(WayBack.Stretch there, String question, List<ChoiceOption> others, Runnable goOn) {
        List<Way> ways = there.oneDirection();
        super.currentWay = there.lastWay();
        List<ChoiceOption> options = new ArrayList<>(others);
        options.add(new ChoiceOption('K', trn("People do ride both ways along it: leave it as it is",
            "People do ride both ways along them: leave them as they are", ways.size()),
            null, () -> {
                answers().bothWays.addAll(ways);
                goOn.run();
            }));
        options.add(new ChoiceOption('X', removeLabel(ways.size()), null,
            () -> removeOneDirection(there)));
        options.add(new ChoiceOption('\u238B', tr("Cancel"), null, this::pause));
        new WayBack(this, there, goOn).propose(question, there.sinceOneDirection(), options);
    }

    /** Takes the ways out that people cannot ride back along, and goes on before the first of them. */
    private void removeOneDirection(WayBack.Stretch there) {
        List<Way> ways = there.oneDirection();
        List<Integer> indices = IntStream.range(0, there.steps().size())
            .filter(i -> ways.contains(there.steps().get(i).way())).map(i -> there.first() + i).boxed().toList();
        int before = indices.get(0) - 1;
        removeByMapper(indices);
        save();
        super.notice = null;
        super.currentNode = before < there.first() ? null : there.steps().get(before - there.first()).to();
        super.noLinkToPreviousWay = super.currentNode == null;
        super.currentIndex = Math.max(0, before);
        callNextWay(super.currentIndex);
    }

    /** What the mapper answered to the questions about the way back. */
    private static final class Answers {
        /** The ways that people take in both directions, whatever their tags say. */
        private final Set<Way> bothWays = new HashSet<>();
        /** The ways that people cannot ride back along, for which the question comes again at the end of the route. */
        private final Set<Way> later = new LinkedHashSet<>();
        /** The ways after which the directions do not join. */
        private final Set<Way> notAfter = new HashSet<>();
        /** Those that stay without a way back. */
        private final Set<Way> left = new HashSet<>();

        /** Forgets what is only for one walk along the route. */
        void newWalk() {
            later.clear();
            notAfter.clear();
            left.clear();
        }
    }

    private Answers answers() {
        if (answers == null) {
            answers = new Answers();
        }
        return answers;
    }

    /** Before the walk ends: the last ways of the route may need a way back too, and those that were left for later. */
    @Override
    void deleteExtraWays() {
        int last = endOfLine() - 1;
        WayBack.Stretch end = super.abort ? null : stretch(last, null);
        if (needsWayBack(end)) {
            List<Way> ways = end.oneDirection();
            askAtEnd(end, trn("The route ends here, but people cannot ride back along the white way ({0}).",
                "The route ends here, but people cannot ride back along the white ways ({0}).", ways.size(), names(ways)));
            return;
        }
        WayBack.Stretch there = super.abort ? null : IntStream.rangeClosed(0, last)
            .filter(i -> answers().later.contains(super.members.get(i).getWay()))
            .mapToObj(i -> stretch(i, null)).filter(this::needsWayBack).findFirst().orElse(null);
        if (there == null) {
            askAboutStrays(last + 1);
        } else {
            super.currentIndex = there.first() + there.steps().size() - 1;
            askAtEnd(there, noOtherWay(there.oneDirection()));
        }
    }

    /** Asks what to do with the ways at the end of the list that lead away from the route; ends the walk if there are none. */
    private void askAboutStrays(int first) {
        List<RelationMember> strays = super.abort ? List.of() : List.copyOf(super.members.subList(first, super.members.size()));
        List<Way> ways = strays.stream().map(RelationMember::getWay).toList();
        if (ways.isEmpty()) {
            super.deleteExtraWays();
            return;
        }
        ask(trn("The white way ({0}) is in the route, but the route does not go on over it.",
            "The white ways ({0}) are in the route, but the route does not go on over them.", ways.size(), names(ways)),
            ways, List.of(), number -> { }, List.of(
                new ChoiceOption('X', removeLabel(ways.size()), null, () -> {
                    removeByMapper(IntStream.range(first, super.members.size()).boxed().toList());
                    save();
                    super.deleteExtraWays();
                }),
                new ChoiceOption('N', trn("Leave it at the end of the list", "Leave them at the end of the list", ways.size()), null,
                    super::deleteExtraWays),
                new ChoiceOption('\u238B', tr("Cancel"), null, this::pause)));
    }

    private static String removeLabel(int ways) {
        return trn("Remove it from the route", "Remove them from the route", ways);
    }

    private boolean needsWayBack(WayBack.Stretch there) {
        return there != null && !answers().left.containsAll(there.oneDirection());
    }

    private void askAtEnd(WayBack.Stretch there, String question) {
        askForWayBack(there, question, List.of(new ChoiceOption('N', tr("Leave it without a way back"), null, () -> {
            answers().left.addAll(there.oneDirection());
            deleteExtraWays();
        })), this::deleteExtraWays);
    }

    /**
     * Downloads the ways at those of these nodes that lie where nothing was downloaded yet.
     *
     * @param nodes the nodes, the nearest first
     * @param asked those that were asked for before; the others are added
     * @param next what to do after the download
     * @return whether there is something to download
     */
    boolean downloadsFirst(Collection<Node> nodes, Set<Node> asked, Runnable next) {
        List<Node> unknown = super.onFly ? undownloaded(super.relation.getDataSet(), nodes, asked).stream()
            .limit(MOST_PLACES).toList() : List.of();
        if (unknown.isEmpty()) {
            return false;
        }
        asked.addAll(unknown);
        downloadParentWays(unknown, tr("Roads for the other direction"), next);
        return true;
    }

    /**
     * Lets the mapper choose between paths, or do something else.
     *
     * @param question what is asked
     * @param white the ways up to here, which are drawn in white
     * @param paths the paths, which are drawn on the map
     * @param chosen gets the number of the path that is chosen, from 0
     * @param actions what else can be chosen; the last one is also done when Escape is pressed
     */
    void ask(String question, List<Way> white, List<List<Piece>> paths, IntConsumer chosen, List<ChoiceOption> actions) {
        removeTemporarylayers();
        if (super.abort) {
            return;
        }
        super.downloadCounter = 0;
        List<List<Node>> lines = paths.stream().map(WayBackFinder::nodes).toList();
        SolutionComparison shown = SolutionComparison.open(MendRelationOverlay.proposalsLayer(SolutionComparison.proposals(lines),
            DrivingSide.isLeftHand(super.relation), () -> white, () -> null, CURRENT_WAY_COLOR, NEXT_WAY_COLOR));
        if (lines.isEmpty()) {
            zoomCloseTo(white);
            IntStream.range(0, super.members.size()).filter(i -> white.contains(super.members.get(i).getMember())).findFirst()
                .ifPresent(this::showInEditor);
        } else {
            BoundingXYVisitor area = new BoundingXYVisitor();
            lines.forEach(line -> line.forEach(area::visit));
            // not by a fixed distance: a short piece of road would then be hard to find
            area.enlargeBoundingBoxLogarithmically();
            MainApplication.getMap().mapView.zoomTo(area);
        }
        shown.ask(question, SolutionComparison.variants(paths.stream().map(WayBack::label).toList(), chosen), actions, journal());
        super.choiceKeys = shown.keys();
        super.temporaryLayer = shown.layer();
    }

    /**
     * A way back that was added, with the way there next to it.
     *
     * @param members the members
     * @param without the ways as they are without it, which have no role
     * @param end the place from which the route goes on
     */
    private record Added(List<RelationMember> members, List<Way> without, Node end) {
    }

    /**
     * Puts other members in the place of a stretch of the route, and goes on from there.
     *
     * @param old the stretch
     * @param members what comes instead of it
     * @param end the place from which the route goes on
     * @param without the ways that come back, without a role, if the mapper removes this
     */
    void replaceStretch(WayBack.Stretch old, List<RelationMember> members, Node end, List<Way> without) {
        replace(old.first(), old.steps().size(), members, end);
        added = new Added(members, without, end);
        noteDirections(members);
        goOnFrom(end);
    }

    /** Goes on after the current member, from a place where both directions use the same way again. */
    private void goOnFrom(Node end) {
        int next = getNextWayIndex(super.currentIndex);
        if (next >= endOfLine()) {
            deleteExtraWays();
            makeNodesZeros();
        } else if (super.members.get(next).getWay().containsNode(end)) {
            super.currentIndex = next;
            super.currentNode = getOtherNode(super.members.get(next).getWay(), end);
            callNextWay(next);
        } else {
            super.wayToReachAfterGap = super.members.get(next).getWay();
            super.nextIndex = false;
            super.notice = null;
            findNextWayBeforeDownload(super.currentWay, end);
        }
    }

    /** Puts members in the place of others; the last one becomes the current one. */
    private void replace(int first, int count, List<RelationMember> members, Node end) {
        super.members.subList(first, first + count).forEach(m -> forget(m.getWay()));
        removeMembers(IntStream.range(first, first + count).boxed().toList());
        insertMembers(members, first - 1);
        // the route may have had some of these ways already, in a place where they do not belong
        List<Integer> loose = DirectionSorter.leftovers(super.members, first, members.size(),
            members.stream().map(RelationMember::getWay).toList());
        noteRemoved(loose.stream().map(i -> super.members.get(i).getWay()).toList(),
            () -> tr("the way is in another place of the route now, and where it was listed it did not join both its neighbours"));
        removeMembers(loose);
        int start = first - (int) loose.stream().filter(i -> i < first).count();
        for (RelationMember member : members) {
            // the walk does not offer them any more
            passed(member.getWay());
            super.waysAlreadyPresent.put(member.getWay(), 1);
        }
        save();
        super.noLinkToPreviousWay = false;
        super.previousWay = null;
        super.currentIndex = start + members.size() - 1;
        super.currentWay = super.members.get(super.currentIndex).getWay();
        super.currentNode = end;
    }

    /** Takes back the way back if it was added just before the current place; the mapper can then choose again. */
    private boolean removeWayBack() {
        int first = added == null ? -1 : super.currentIndex + 1 - added.members().size();
        if (first < 0 || !super.members.subList(first, super.currentIndex + 1).equals(added.members())) {
            return false;
        }
        added.members().forEach(m -> super.waysAlreadyPresent.remove(m.getWay()));
        replace(first, added.members().size(), withoutRole(added.without()), added.end());
        added = null;
        callNextWay(super.currentIndex);
        return true;
    }

    /** Remembers that the walk passed a way and its nodes. */
    private void passed(Way way) {
        if (isWaythere.put(way, 1) == null) {
            way.getNodes().forEach(node -> isThere.merge(node, 1, Integer::sum));
        }
    }

    /** Forgets that the walk passed a way and its nodes: they can be offered again. */
    private void forget(Way way) {
        if (isWaythere.put(way, null) != null) {
            way.getNodes().forEach(node -> isThere.computeIfPresent(node, (n, times) -> times - 1));
        }
    }

    @Override
    void backtrackCurrentEdge() {
        if (!removeWayBack()) {
            super.backtrackCurrentEdge();
        }
    }

    @Override
    void removeCurrentEdge() {
        if (removeWayBack()) {
            return;
        }
        int j = super.currentIndex;
        Way curr = super.currentWay;
        Node n = null;
        forget(curr);

        int prevInd = getPreviousWayIndex(j);

        removeMembers(List.of(j));

        save();

        if (prevInd >= 0) {
            super.currentIndex = prevInd;
            Way w = super.members.get(super.currentIndex).getWay();
            if (super.currentIndex - 1 >= 0) {
                Way prevw = super.members.get(super.currentIndex - 1).getWay();
                if (prevw.firstNode().equals(w.lastNode()) || prevw.lastNode().equals(w.lastNode())) {
                    n = w.lastNode();
                } else {
                    n = w.firstNode();
                }
            }
            super.currentNode = n;

            forget(w);
            callNextWay(super.currentIndex);
        } else {
            super.notice = null;
            deleteExtraWays();
        }
    }

    /** Also forgets that the walk passed the ways and their nodes: they can be offered again. */
    @Override
    void removeByMapper(List<Integer> wayIndices) {
        for (int i : wayIndices) {
            forget(super.members.get(i).getWay());
        }
        super.removeByMapper(wayIndices);
    }

    @Override
    boolean addOnewayException(List<Way> ways) {
        List<Command> commands = new ArrayList<>();
        for (Way w : ways) {
            commands.add(new ChangePropertyCommand(List.of(w), "oneway:bicycle", "no"));
        }
        UndoRedoHandler.getInstance().add(new SequenceCommand(tr("Add tags"), commands));
        journal().changed(HelperJournal.Kind.TAGS, ways.size(), tr("Set oneway:bicycle=no on {0}", names(ways)),
            HelperJournal.BY_MAPPER);
        return true;
    }

    public void updateStates() {
        answers().newWalk();
        added = null;
        sorted().clear();
        super.downloadCounter = 0;
        super.waysAlreadyPresent = new HashMap<>();
        super.extraWaysToBeDeleted = new ArrayList<>();
        setEnable = false;
        super.previousWay = null;
        super.currentWay = null;
        super.wayToReachAfterGap = null;
        super.noLinkToPreviousWay = true;
        super.nextIndex = true;
        super.shorterRoutes = false;
        super.showOption0 = false;
        super.currentIndex = 0;
    }

    /////////make panel////////////
    public void makepanelanddownloadArea() {
        final JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(0, 10, 10, 10));
        final JCheckBox button1 = new JCheckBox(tr("Around Stops"));
        final JCheckBox button2 = new JCheckBox(tr("Around Gaps"));
        final JCheckBox button3 = new JCheckBox(tr("On the fly"));
        button3.setSelected(true);
        panel.add(new JLabel(tr("How would you want the download to take place?")), GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(button1, GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(button2, GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(button3, GBC.eol().fill(GBC.HORIZONTAL));

        int i = JOptionPane.showConfirmDialog(null, panel);
        if (i == JOptionPane.OK_OPTION) {
            if (button1.isSelected()) {
                super.aroundStops = true;
            }
            if (button2.isSelected()) {
                super.aroundGaps = true;
            }
            if (button3.isSelected()) {
                super.onFly = true;
            }
            downloadEntireArea();
        }
    }

    void makeNodesZeros() {
        for (int i = 0; i < super.members.size(); i++) {
            Way n = super.members.get(i).getWay();
            Node f = n.firstNode();
            Node l = n.lastNode();
            isThere.put(f, 0);
            isThere.put(l, 0);
            isWaythere.put(n, null);
        }
    }
}
