package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trc;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Area;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedList;
import java.util.PriorityQueue;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.actions.downloadtasks.DownloadOsmTask;
import org.openstreetmap.josm.actions.downloadtasks.DownloadParams;
import org.openstreetmap.josm.actions.relation.DownloadSelectedIncompleteMembersAction;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SplitWayCommand;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.SystemOfMeasurement;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.NodePair;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.DownloadRelationMemberTask;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.gui.dialogs.relation.sort.RelationSorter;
import org.openstreetmap.josm.gui.layer.AbstractMapViewPaintable;
import org.openstreetmap.josm.gui.layer.MapViewPaintable;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.layer.validation.PaintVisitor;
import org.openstreetmap.josm.io.OverpassDownloadReader;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ConvertToV2Action;
import org.openstreetmap.josm.plugins.pt_assistant.data.BothDirections;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide;
import org.openstreetmap.josm.plugins.pt_assistant.data.LastStopTurn;
import org.openstreetmap.josm.plugins.pt_assistant.data.TurningLoop;
import org.openstreetmap.josm.plugins.pt_assistant.editor.DrivingSide;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWaysTab;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GpxQuestion;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantPaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.BoundsUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;
import org.openstreetmap.josm.plugins.pt_assistant.utils.DialogUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.NotificationUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassStatus;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteMembers;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.WayUtils;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

/**
 * Mend the bus, tram and other public transport relations by going through each way,
 * sorting them and proposing fixes for the gaps that are found
 *
 * @author Biswesh and sudhanshu2
 */
public class PublicTransportMendRelationAction extends AbstractMendRelation {
    private static final DownloadParams DEFAULT_DOWNLOAD_PARAMS = new DownloadParams();
    private static final String ONEWAY_CONFLICT = "vehicle travels against oneway restriction";

    private static final Color CURRENT_WAY_COLOR = new Color(255, 255, 255, 190);
    private static final Color NEXT_WAY_COLOR = new Color(169, 169, 169, 210);

    Relation relation;
    MemberTableModel memberTableModel;
    GenericRelationEditor editor;
    HashMap<Way, Integer> waysAlreadyPresent = null;
    List<RelationMember> members = null;
    Way previousWay;
    Way currentWay;
    Way wayToReachAfterGap;
    List<Integer> extraWaysToBeDeleted = null;
    Node currentNode = null;
    boolean noLinkToPreviousWay = true;
    int currentIndex;
    int downloadCounter;
    boolean nextIndex = true;
    boolean setEnable = true;
    boolean firstCall = true;
    boolean halt = false;
    volatile boolean abort = false;
    boolean showOption0 = false;
    /**
     * Option 0 / W chose turn by turn: the ways of other routes are not proposed as longer stretches. Stays so until
     * the mapper chooses the longer proposals again with the same option; only a new start of the helper resets it.
     */
    boolean turnByTurn = false;

    /** Option 0 / W: switches between the longer proposals (from other routes) and turn by turn. */
    void toggleTurnByTurn() {
        turnByTurn = !turnByTurn;
        boolean now = turnByTurn;
        journal().reasoned(HelperJournal.Kind.DECISION, () -> now
            ? tr("Turn by turn: the longer proposals from other routes are left out until Longer is chosen")
            : tr("Longer proposals: the ways other routes use between these ways are proposed again"));
    }
    boolean onFly = false;
    boolean aroundGaps = false;
    boolean aroundStops = false;
    /** Whether to download around {@link #missingStops}: the stops that have no way of the route yet. */
    boolean aroundMissingStops = false;
    List<Node> missingStops = List.of();
    Node previousCurrentNode = null;
    AbstractMapViewPaintable temporaryLayer = null;
    /** The listener for the keys of the choices that are shown, or that were shown last. */
    private KeyListener choiceKeys;
    /** Whether the relation editor was closed: from then on the helper shows nothing any more. */
    private boolean editorClosed;
    String notice = null;
    List<Node> backNodes = new ArrayList<>();
    private final Set<Node> downloadedFrontiers = new HashSet<>();
    /** The ways with a turning loop that the mapper was asked about. */
    private final Set<Way> loopsAsked = new HashSet<>();
    private final Set<Way> mendedWays = new LinkedHashSet<>();
    private final Map<Way, Way> previewSources = new HashMap<>();
    /** The GPX track of this route, if one is loaded; guides the ranking of the choices. */
    private GpxGuide gpxGuide;
    /** Whether the roads along the whole GPX track are downloaded before starting. */
    private boolean downloadAlongTrack = false;
    /** Whether the roads along the track between stops that the loaded roads do not connect may be downloaded. */
    boolean downloadBetweenStops = true;
    /** Ways after which the helper removed off-track members itself, so that it fills the gap without asking. */
    private final Set<Way> autoFillAfter = new HashSet<>();
    /** The node each candidate of the latest ranking is entered at. */
    private final Map<Way, Node> candidateEntries = new HashMap<>();
    private List<Way> pendingSplitParts = Collections.emptyList();
    /** Turn proposals found further back in the route, keyed by their full path. */
    private final Map<List<Way>, Integer> lookBackAnchors = new HashMap<>();
    private final Map<List<Way>, Integer> bypassedMembers = new HashMap<>();
    /** What this run did to the data and why. Use {@link #journal()}: the tests make the helper without its constructor. */
    HelperJournal journal;
    /** Why the ways that {@link #addNewWays} adds from now on are added; null when no reason is known. */
    private Supplier<String> addReason;
    /** Whether the choice being applied is the helper's own: the path along the GPX track where it removed ways. */
    private boolean autoFilling;

    /** Returns the record of what this run did to the data, and why. */
    public final HelperJournal journal() {
        if (journal == null) {
            journal = new HelperJournal();
        }
        return journal;
    }

    /** Returns the names of the ways for the journal: the first three, then how many more there are. */
    static String names(Collection<Way> ways) {
        List<String> shown = ways.stream().filter(Objects::nonNull).limit(3)
            .map(way -> RoutingHelperChoicePanel.describeWays(Collections.singletonList(way)))
            .collect(Collectors.toList());
        String joined = String.join(", ", shown);
        int more = ways.size() - shown.size();
        return more > 0 ? trn("{0} and {1} more", "{0} and {1} more", more, joined, more) : joined;
    }

    /** Writes a download in the journal, when it starts. */
    private void noteDownload(String label, int areas, boolean overpass, Supplier<String> why) {
        journal().changed(HelperJournal.Kind.DOWNLOAD, 1, overpass
            ? tr("Downloading from Overpass: {0}", label)
            : trn("Downloading from the OSM API, {0} small area: {1}", "Downloading from the OSM API, {0} small areas: {1}",
                areas, areas, label), why);
    }

    /** Returns the name of the route whose ways between the same two stops the leg takes. */
    private String learnedRouteName(StopLegConnector.LegPlan leg) {
        OsmPrimitive other = relation.getDataSet() == null ? null
            : relation.getDataSet().getPrimitiveById(leg.learnedFrom(), OsmPrimitiveType.RELATION);
        return other == null ? tr("Another route") : other.getDisplayName(DefaultNameFormatter.getInstance());
    }

    /** Sets why the ways that {@link #addNewWays} adds from now on are added to the route; null to forget it. */
    final void because(Supplier<String> why) {
        addReason = why;
    }

    /** Writes in the journal that the ways were added to the route. */
    final void noteAdded(Collection<Way> ways) {
        Supplier<String> why = addReason;
        if (!ways.isEmpty()) {
            journal().changed(HelperJournal.Kind.ADDED, ways.size(), tr("Added to the route: {0}", names(ways)), why);
        }
    }

    /** Writes in the journal that the ways were taken out of the route. */
    final void noteRemoved(Collection<Way> ways, Supplier<String> why) {
        if (!ways.isEmpty()) {
            journal().changed(HelperJournal.Kind.REMOVED, ways.size(), tr("Removed from the route: {0}", names(ways)),
                why);
        }
    }

    /**
     * Returns how many relations other than the route hold the way. A split changes them as well, so ask before
     * splitting.
     */
    final int otherRelationsOf(Way way) {
        return (int) way.getReferrers().stream()
            .filter(r -> r instanceof Relation && r != relation && !r.isDeleted()).distinct().count();
    }

    /**
     * Writes a split in the journal, with the other relations it changed.
     *
     * @param way the way that was split
     * @param others what {@link #otherRelationsOf} gave before the split
     * @param why the reason for the split
     */
    final void noteSplit(Way way, int others, Supplier<String> why) {
        HelperJournal j = journal();
        String name = names(Collections.singletonList(way));
        j.batch(tr("Split {0}", name));
        j.changed(HelperJournal.Kind.SPLIT, 1, tr("Split {0}", name), why);
        if (others > 0) {
            j.changed(HelperJournal.Kind.OTHER_RELATIONS, others, trn("{0} other relation that uses {1} now holds both parts",
                "{0} other relations that use {1} now hold both parts", others, others, name),
                () -> tr("JOSM keeps every relation of a split way complete"));
        }
        j.endBatch();
    }

    /** Writes in the journal that the last {@code count} splits were taken back. */
    final void noteSplitsUndone(int count) {
        journal().changed(HelperJournal.Kind.SPLIT, -count, trn("Took back the last split", "Took back the last {0} splits",
            count, count), () -> tr("the parts did not fit in the route after all; other relations are as before"));
    }

    /** Writes in the journal that the oneway exception of the route was set on the ways. */
    final void noteOnewayException(Collection<Way> ways) {
        journal().changed(HelperJournal.Kind.TAGS, ways.size(), tr("Set {0}=no on {1}", onewayExceptionKey(relation),
            names(ways)), HelperJournal.BY_MAPPER);
    }

    public PublicTransportMendRelationAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION);
        editor = (GenericRelationEditor) editorAccess.getEditor();
        memberTableModel = editorAccess.getMemberTableModel();
        relation = editor.getRelation();
        editor.addWindowListener(new PublicTransportMendRelationAction.WindowEventHandler());
    }

    protected String getOverpassApiWaySelectorString() {
        return "[\"highway\"][\"highway\"!=\"footway\"][\"highway\"!=\"path\"][\"highway\"!=\"cycleway\"]";
    }

    /** How far around each point the Overpass query looks for roads. */
    static final int OVERPASS_AROUND_METRES = 50;

    /** Returns the points around which the Overpass query looks for roads: the gaps and/or the stops. */
    final List<Node> overpassNodes() {
        return Stream.concat(
            aroundGaps ? getBrokenNodes().stream() : Stream.empty(),
            aroundStops ? members.stream().filter(RelationMember::isNode).map(RelationMember::getNode)
                : aroundMissingStops ? missingStops.stream() : Stream.empty()
        ).filter(Objects::nonNull).toList();
    }

    public final String getOverpassAPIQuery() {
        final String waySelectionLines = overpassNodes().stream()
            .map(it -> String.format(Locale.ENGLISH, "  way(around:%d,%.6f,%.6f)%s;", OVERPASS_AROUND_METRES,
                it.lat(), it.lon(), getOverpassApiWaySelectorString()))
            .collect(Collectors.joining("\n"));

        if (waySelectionLines.isEmpty()) {
            // there are no nodes around which we could download
            return null;
        }

        return "[timeout:100];\n(\n" + waySelectionLines + "\n);\n(._;<;);\n(._;>;);\nout meta;";
    }

    List<Node> getBrokenNodes() {
        List<Node> lst = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            if (isRouteWayMember(members.get(i))) {
                int j = getNextWayIndex(i);
                if (j < members.size()) {
                    Way w = members.get(i).getWay();
                    Way v = members.get(j).getWay();
                    if (findNumberOfCommonNodes(w, v) != 1) {
                        lst.add(w.firstNode());
                        lst.add(w.lastNode());
                    }
                }
            }
        }
        return lst;
    }

    @Override
    protected void updateEnabledState() {
        final Relation curRel = relation;

        setEnabled(curRel != null && setEnable
                && ((RouteUtils.isBusRoute(curRel) && curRel.hasTag("public_transport:version", "2"))
                        || (RouteUtils.isPTRoute(curRel) && !RouteUtils.isBusRoute(curRel))));
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        turnByTurn = false;
        if (relation.hasIncompleteMembers()) {
            downloadIncompleteRelations();
            new Notification(tr("Downloading incomplete relation members. Please wait until the download has finished."))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(3600).show();
        } else {
            initialise();
        }
    }

    public void initialise() {
        List<Way> selection = halt || wholeRouteNext ? List.of() : selectedWays();
        boolean started = !halt && !wholeRouteNext;
        // going on with the whole route after the selected part: what was repaired there is still to be reviewed
        Set<Way> repairedBefore = wholeRouteNext ? new LinkedHashSet<>(mendedWays) : Set.of();
        wholeRouteNext = false;
        save();
        if (started && !goOnWithBothDirections()) {
            return;
        }
        sortBelow(relation.getMembers());
        members = editor.getRelation().getMembers();

        // halt is true indicates the action was paused
        if (!halt) {
            downloadCounter = 0;
            firstCall = false;
            waysAlreadyPresent = new HashMap<>();
            getListOfAllWays();
            extraWaysToBeDeleted = new ArrayList<>();
            setEnable = false;
            previousWay = null;
            currentWay = null;
            wayToReachAfterGap = null;
            noLinkToPreviousWay = true;
            nextIndex = true;
            shorterRoutes = false;
            showOption0 = false;
            partFrom = null;
            partTo = null;
            selectionFirst = false;
            currentIndex = 0;
            downloadedFrontiers.clear();
            loopsAsked.clear();
            turnOffer = null;
            turnDownloaded = false;
            mendedWays.clear();
            mendedWays.addAll(repairedBefore);
            previewSources.clear();
            candidateEntries.clear();
            autoFillAfter.clear();
            cachedRoutes = null;
            stretchWaysAsked = null;
            gpxGuide = null;
            aroundStops = false;
            aroundMissingStops = false;
            stopsConnected = false;
            aroundGaps = false;
            onFly = false;
            downloadBetweenStops = true;
            offerShapeGpx();
            offerVisibleGpx();
            SelectedGap gap = selectedGap(relation, members, selection, findGuide());
            if (gap != null) {
                Way from = members.get(gap.from()).getWay();
                Way to = members.get(gap.to()).getWay();
                PartAnswer answer = askOnlyThisPart(gap, from, to);
                if (answer == PartAnswer.CANCEL) {
                    return;
                }
                if (answer == PartAnswer.ONLY_THIS_PART) {
                    // nothing but this part: no downloads for the rest of the route, only what the walk needs here
                    fixOnlyPart(from, to);
                    onFly = true;
                    downloadAlongTrack = false;
                    missingStops = List.of();
                    downloadEntireArea();
                    return;
                }
            }
            int[] stretch = gap == null ? selectedStretch(members, selection) : null;
            if (stretch != null) {
                // the mapper points at these ways: they come first, the rest of the route only if asked for after
                fixSelectedPartFirst(members.get(stretch[0]).getWay(), members.get(stretch[1]).getWay());
                onFly = true;
                downloadAlongTrack = false;
                missingStops = List.of();
                List<Way> chosen = selection.stream().distinct().filter(way -> members.stream()
                    .anyMatch(member -> isRouteWayMember(member) && member.getWay() == way)).toList();
                journal().reasoned(HelperJournal.Kind.DECISION, () -> tr("Started at {0}, not at the start of the "
                    + "route: these ways were selected when the helper was started", names(chosen)));
                downloadEntireArea();
                return;
            }
            missingStops = stopsNeedingRoads(relation);
            GpxGuide startGuide = findGuide();
            // the pieces (along the track if there is one) the stop-by-stop connection would download: asked for,
            // not just done
            int betweenStops = StopLegConnector.downloadsNeeded(
                StopLegConnector.plan(relation, members, startGuide), relation.getDataSet(), startGuide).size();

            if (missingStops.isEmpty() && betweenStops == 0) {
                // nothing to download first: only "On the fly" would be ticked, so start without asking
                onFly = true;
                downloadAlongTrack = false;
                downloadEntireArea();
                return;
            }

            final JPanel panel = new JPanel(new GridBagLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(0, 10, 10, 10));
            final JCheckBox button1 = new JCheckBox(tr("Around Stops"));
            final JCheckBox button2 = new JCheckBox(tr("Around Gaps"));
            final JCheckBox button3 = new JCheckBox(tr("On the fly"));
            final JCheckBox missing = new JCheckBox(trn(
                "Download the roads around the stop that has no way of the route yet",
                "Download the roads around the {0} stops that have no way of the route yet",
                missingStops.size(), missingStops.size()), true);
            button3.setSelected(true);
            panel.add(new JLabel(tr("How would you want the download to take place?")), GBC.eol().fill(GBC.HORIZONTAL));
            panel.add(new JLabel("<html><br></html>"), GBC.eol().fill(GBC.HORIZONTAL));
            if (!missingStops.isEmpty()) {
                panel.add(missing, GBC.eol().fill(GBC.HORIZONTAL));
            } else {
                missing.setSelected(false);
            }
            panel.add(button1, GBC.eol().fill(GBC.HORIZONTAL));
            panel.add(button2, GBC.eol().fill(GBC.HORIZONTAL));
            panel.add(button3, GBC.eol().fill(GBC.HORIZONTAL));
            // one offer for the track: the whole of it. That can be a lot, so it is only done when the mapper ticks it
            final JCheckBox alongTrack = new JCheckBox(tr("Download the roads along the GPX track"));
            if (startGuide != null) {
                panel.add(alongTrack, GBC.eol().fill(GBC.HORIZONTAL));
                panel.add(new JLabel(tr("Follows the track {0}", startGuide.track().name())),
                    GBC.eol().fill(GBC.HORIZONTAL));
            }
            // without a track: also when a stop has no way yet, as only then it is known what connects it
            final JCheckBox connect = new JCheckBox(
                tr("Download the roads between the stops that the loaded roads do not connect"), true);
            if (startGuide == null) {
                panel.add(connect, GBC.eol().fill(GBC.HORIZONTAL));
            }

            int i = JOptionPane.showConfirmDialog(null, panel);
            if (i == JOptionPane.OK_OPTION) {
                if (button1.isSelected()) {
                    aroundStops = true;
                }
                aroundMissingStops = missing.isSelected();
                // unticked: nothing is downloaded along the track, not the missing stretches between stops either
                downloadBetweenStops = startGuide == null ? connect.isSelected()
                    : betweenStops == 0 || alongTrack.isSelected();
                if (button2.isSelected()) {
                    aroundGaps = true;
                }
                if (button3.isSelected()) {
                    onFly = true;
                }
                downloadAlongTrack = startGuide != null && alongTrack.isSelected();
                downloadEntireArea();
            }
        } else {
            halt = false;
            callNextWay(currentIndex);
        }
    }

    /** How far a platform may be from a way of the route and still count as served by it. */
    static final double STOP_WAY_METRES = 30;

    /** Returns whether the route has a stop or platform node that no way of the route passes. */
    static boolean hasStopsWithoutWays(Relation route) {
        return !stopsWithoutWays(route).isEmpty();
    }

    /**
     * Returns the route's stop and platform nodes that no way of the route passes: a stop_position that is not a node
     * of a route way, or a platform further than {@link #STOP_WAY_METRES} from every route way.
     */
    static List<Node> stopsWithoutWays(Relation route) {
        List<Node> out = new ArrayList<>();
        List<Way> ways = route.getMembers().stream().filter(PublicTransportMendRelationAction::isRouteWayMember)
            .map(RelationMember::getWay).filter(w -> !w.isIncomplete() && w.getNodesCount() > 1).toList();
        for (RelationMember rm : route.getMembers()) {
            if (!rm.isNode() || !(rm.getRole().startsWith("stop") || rm.getRole().startsWith("platform"))) {
                continue;
            }
            Node n = rm.getNode();
            if (n.isIncomplete() || !n.isLatLonKnown()) {
                continue;
            }
            boolean served = rm.getRole().startsWith("stop")
                ? n.getParentWays().stream().anyMatch(ways::contains)
                : ways.stream().anyMatch(w -> StopWayFinder.distanceMetres(n.getCoor(), w) <= STOP_WAY_METRES);
            if (!served && !out.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    /**
     * Returns those of {@link #stopsWithoutWays} that have no suitable road within {@link #STOP_WAY_METRES} loaded
     * yet, nor were downloaded around before: only for those is a download worth its cost. A stop on the other side
     * of the road from one downloaded already, say, has its road.
     */
    static List<Node> stopsNeedingRoads(Relation route) {
        List<Node> without = stopsWithoutWays(route);
        if (without.isEmpty() || route.getDataSet() == null) {
            return without;
        }
        Area done = route.getDataSet().getDataSourceArea();
        List<Node> out = new ArrayList<>();
        for (RelationMember rm : route.getMembers()) {
            if (!rm.isNode() || !without.contains(rm.getNode()) || out.contains(rm.getNode())) {
                continue;
            }
            Node stop = rm.getNode();
            boolean roadLoaded = StopWayFinder.candidates(route, rm, STOP_WAY_METRES).stream()
                .anyMatch(c -> c.distanceMetres() <= STOP_WAY_METRES);
            boolean downloaded = done != null
                && done.contains(boxesAround(List.of(stop), STOP_BOX_METRES).get(0).asRect());
            if (!roadLoaded && !downloaded) {
                out.add(stop);
            }
        }
        return out;
    }

    static boolean isRouteWayMember(RelationMember rm) {
        return RouteMembers.isItineraryWay(rm);
    }

    private boolean hasRouteWays() {
        return members.stream().anyMatch(PublicTransportMendRelationAction::isRouteWayMember);
    }

    private Optional<Bounds> stopDownloadBounds() {
        BBox bbox = null;
        for (RelationMember member : members) {
            if (!PTStop.isPTStop(member)) {
                continue;
            }
            OsmPrimitive primitive = member.getMember();
            if (primitive != null && primitive.isUsable() && primitive.getBBox().isValid()) {
                if (bbox == null) {
                    bbox = new BBox(primitive.getBBox());
                } else {
                    bbox.add(primitive.getBBox());
                }
            }
        }
        return BoundsUtils.createBoundsWithPadding(bbox, .1);
    }

    /** The way the mapper chose for a stop where the nearest road would be a guess; null: the stop gets no way. */
    private Map<OsmPrimitive, Way> stopWays;
    /** Whether the mapper said to stop asking about the roads at stops and to take the nearest. */
    private boolean nearestRoadAtStops;

    /** Counts the places to show in the relation editor, so that only the last one is shown. */
    private int placesShown;

    /**
     * Lets the relation editor show the member that the helper is at, with its stop, also where nothing is added. This
     * waits until the step is done: the helper passes many ways without stopping, and what a step adds makes the
     * editor show that.
     *
     * @param member the index of the way or the stop among the members
     */
    void showInEditor(int member) {
        if (editorAccess == null) {
            return;
        }
        int place = ++placesShown;
        SwingUtilities.invokeLater(() -> {
            if (place == placesShown && !editorClosed) {
                StopsBesideWaysTab.showPlace(editorAccess, row(member));
            }
        });
    }

    /** Returns the index of the first member that is this object, -1 if there is none. */
    private int memberIndex(OsmPrimitive primitive) {
        return IntStream.range(0, members.size()).filter(i -> members.get(i).getMember() == primitive).findFirst().orElse(-1);
    }

    /** Returns the ways the mapper chose for stops, by stop; made on first use, as the tests skip the constructor. */
    final Map<OsmPrimitive, Way> stopWays() {
        if (stopWays == null) {
            stopWays = new HashMap<>();
        }
        return stopWays;
    }

    /**
     * An answer to the question which road a stop is served on.
     *
     * @param way the road; null for none of those offered
     * @param stopAsking whether to take the nearest road for the stops still to come, without asking
     */
    record StopWayAnswer(Way way, boolean stopAsking) {
    }

    /** Returns how the road is described where the mapper chooses between the roads at a stop. */
    private String roadAtStopLabel(StopWayFinder.Candidate candidate) {
        Way way = candidate.way();
        String label = tr("{0} — highway={1}, {2} m from the stop", names(Collections.singletonList(way)),
            String.valueOf(way.get("highway")), Math.round(candidate.distanceMetres()));
        label += usedBadge(way);
        return StopWayFinder.isDeadEnd(relation, way) ? tr("{0}, dead end", label) : label;
    }

    private static String stopName(RelationMember stop) {
        OsmPrimitive primitive = stop.getMember();
        String name = primitive.getName();
        return name != null ? name
            : primitive.getDisplayName(org.openstreetmap.josm.data.osm.DefaultNameFormatter.getInstance());
    }

    private static String doubtText(StopWayFinder.Doubt doubt) {
        return switch (doubt) {
            case DEAD_END -> tr("The nearest road is a dead end, and no other route uses a road here.");
            case SERVICE_ROAD -> tr("The nearest road is a service road, and no other route uses a road here.");
            default -> tr("Two roads are about as near.");
        };
    }

    /** Where the stop that is asked about lies; an orange circle is drawn around it while the question is open. */
    private LatLon askedStopAt;

    /**
     * Shows the stop and the roads near it, each in the colour of its choice, and asks in the helper's panel which
     * one the route uses there. The map stays free: the mapper can zoom in or look at the imagery before answering.
     *
     * @param then gets the answer
     */
    void askStopWay(RelationMember stop, List<StopWayFinder.Candidate> candidates, StopWayFinder.Doubt doubt,
            java.util.function.Consumer<StopWayAnswer> then) {
        removeTemporarylayers();
        showInEditor(memberIndex(stop.getMember()));
        DataSet data = relation.getDataSet();
        List<OsmPrimitive> shown = new ArrayList<>();
        shown.add(stop.getMember());
        candidates.forEach(candidate -> shown.add(candidate.way()));
        if (GuidedZoom.enabled() && !candidates.isEmpty()) {
            // close up on the green way and the stop, and no zooming out: the question is where the stop is served
            GuidedZoom.start(List.of(candidates.get(0).way(), stop.getMember()), 0);
        } else {
            AutoScaleAction.zoomTo(shown);
        }
        if (data != null) {
            data.setSelected(stop.getMember());
        }
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        List<StopWayFinder.Candidate> offered = candidates.subList(0, Math.min(candidates.size(), ColorPalette.FIVE_COLORS.size()));
        List<ProposalLines.OnRoad> roads = new ArrayList<>();
        for (int k = 0; k < offered.size(); k++) {
            roads.add(new ProposalLines.OnRoad((char) ((numeric ? '1' : 'A') + k), ColorPalette.FIVE_COLORS.get(k),
                List.of(offered.get(k).way().getNodes())));
        }
        askedStopAt = stop.getMember().getBBox().isValid() ? stop.getMember().getBBox().getCenter() : null;
        temporaryLayer = MendRelationOverlay.stopWayLayer(roads, () -> askedStopAt);
        MapView mapView = MainApplication.getMap().mapView;
        mapView.addTemporaryLayer(temporaryLayer);

        KeyListener[] holder = new KeyListener[1];
        java.util.function.Consumer<StopWayAnswer> answer = given -> {
            removeKeyListenerAndTemporaryLayer(holder[0]);
            askedStopAt = null;
            if (data != null) {
                data.clearSelection();
            }
            then.accept(given);
        };
        char first = numeric ? '1' : 'A';
        char noneKey = numeric ? '8' : 'N';
        char nearestKey = numeric ? '9' : 'X';
        List<ChoiceOption> variants = new ArrayList<>();
        for (int k = 0; k < offered.size(); k++) {
            Way way = offered.get(k).way();
            variants.add(new ChoiceOption((char) (first + k), roadAtStopLabel(offered.get(k)), ColorPalette.FIVE_COLORS.get(k),
                () -> answer.accept(new StopWayAnswer(way, false))));
        }
        List<ChoiceOption> actions = new ArrayList<>();
        actions.add(new ChoiceOption(noneKey, tr("None of these"), null, () -> answer.accept(new StopWayAnswer(null, false))));
        actions.add(new ChoiceOption(nearestKey, tr("Stop asking, take the likeliest road"), null,
            () -> answer.accept(new StopWayAnswer(offered.get(0).way(), true))));
        actions.add(new ChoiceOption('⎋', tr("Cancel"), null, () -> onEscapeKeyPressed(holder[0])));
        holder[0] = new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (abort) {
                    removeKeyListenerAndTemporaryLayer(this);
                    return;
                }
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    e.consume();
                    onEscapeKeyPressed(this);
                    return;
                }
                char typed = Character.toUpperCase(e.getKeyChar());
                Stream.concat(variants.stream(), actions.stream())
                    .filter(option -> option.key() == typed).findFirst().ifPresent(option -> {
                        e.consume();
                        option.onSelect().run();
                    });
            }
        };
        listenForChoice(holder[0]);
        RoutingHelperChoicePanel.showOnMap(new RoutingHelperChoicePanel(
            tr("Which road does the route use at the stop {0}? {1}", stopName(stop), doubtText(doubt)),
            variants, actions, journal(), ColorPalette.ROUTING_HELPER_STOP_WAY_BACKGROUND));
    }

    /** Remembers the answer about a stop for the rest of the run, and writes it in the journal. */
    private void noteStopWay(RelationMember stop, StopWayFinder.Doubt doubt, StopWayAnswer answer, boolean asked) {
        nearestRoadAtStops |= answer.stopAsking();
        stopWays().put(stop.getMember(), answer.way());
        if (!asked) {
            // what the mapper answered themselves is no news to them
            journal().reasoned(HelperJournal.Kind.DECISION, () -> tr("Stop {0}: took the likeliest road, {1}, "
                + "without asking. {2}", stopName(stop), names(Collections.singletonList(answer.way())),
                doubtText(doubt)));
        }
    }

    /** Returns the road as the mapper sees it where they choose: with what speaks for it. */
    private String usedBadge(Way way) {
        return StopWayFinder.isUsedByOtherRoute(relation, way) ? " · " + tr("other routes use it") : "";
    }

    /**
     * Settles, one stop after the other, the road of each stop where the nearest one would be a guess: asks the
     * mapper, unless they said to stop asking, and remembers the answers for the rest of the run. Then runs
     * {@code then}, unless the helper was stopped.
     */
    void decideStopWays(List<StopLegConnector.StopDoubt> doubts, int from, Runnable then) {
        for (int k = from; k < doubts.size(); k++) {
            if (abort) {
                return;
            }
            StopLegConnector.StopDoubt stop = doubts.get(k);
            if (stopWays().containsKey(stop.member().getMember())) {
                continue;
            }
            if (nearestRoadAtStops) {
                noteStopWay(stop.member(), stop.doubt(), new StopWayAnswer(stop.candidates().get(0).way(), true), false);
                continue;
            }
            // a road the route runs over already, or that another of its stops lies on: the bus plainly serves
            // this stop from it too
            Set<Way> served = servedWays();
            Way same = stop.candidates().stream().map(StopWayFinder.Candidate::way).filter(served::contains)
                .findFirst().orElse(null);
            if (same != null) {
                stopWays().put(stop.member().getMember(), same);
                journal().reasoned(HelperJournal.Kind.DECISION, () -> tr("Stop {0}: took {1} without asking, the "
                    + "route runs over that road for another stop already", stopName(stop.member()),
                    names(Collections.singletonList(same))));
                continue;
            }
            int next = k + 1;
            askStopWay(stop.member(), stop.candidates(), stop.doubt(), answer -> {
                noteStopWay(stop.member(), stop.doubt(), answer, true);
                decideStopWays(doubts, next, then);
            });
            return;
        }
        if (!abort) {
            then.run();
        }
    }

    /** The roads of stops that needed no question; filled when a route without ways gets its first ones. */
    private Set<Way> settledStopWays;

    /** Returns the roads the route is known to use: its own ways, and those settled or chosen for its stops. */
    private Set<Way> servedWays() {
        Set<Way> served = new HashSet<>(StopLegConnector.routeWays(members));
        stopWays().values().stream().filter(Objects::nonNull).forEach(served::add);
        if (settledStopWays != null) {
            served.addAll(settledStopWays);
        }
        return served;
    }

    /** Returns the stops of a route without ways whose road would be a guess, with the roads near each. */
    List<StopLegConnector.StopDoubt> seedDoubts() {
        GpxGuide guide = gpxGuide != null ? gpxGuide : findGuide();
        List<StopLegConnector.StopDoubt> out = new ArrayList<>();
        settledStopWays = new HashSet<>();
        for (RelationMember member : relation.getMembers()) {
            if (!PTStop.isPTStop(member)) {
                continue;
            }
            Way certain = StopWayFinder.certain(relation, member);
            if (certain != null) {
                settledStopWays.add(certain);
                continue;
            }
            List<StopWayFinder.Candidate> near = StopWayFinder.candidates(relation, member,
                StopWayFinder.MAX_DISTANCE_METRES);
            LatLon stopAt = StopLegConnector.position(member.getMember());
            StopWayFinder.Pick plain = StopWayFinder.pick(relation, near);
            StopWayFinder.Pick pick = TrackRoads.pick(relation, guide, stopAt, near);
            if (pick.way() != null && pick.way() != plain.way()) {
                Way onTrack = pick.way();
                journal().reasoned(HelperJournal.Kind.DECISION, () -> tr("Stop {0}: took {1}, the road the GPX track "
                    + "runs on, and not {2}, the road {3}", stopName(member), names(Collections.singletonList(onTrack)),
                    plain.way() == null ? trc("there is no way", "none") : names(Collections.singletonList(plain.way())),
                    plain.way() == null ? tr("nearest") : tr("that the stop would otherwise be put on")));
            }
            if (pick.doubt() == null && pick.way() != null) {
                settledStopWays.add(pick.way());
            }
            if (pick.doubt() != null) {
                // the road that would be taken comes first
                List<StopWayFinder.Candidate> choice = new ArrayList<>(near);
                choice.sort(Comparator.comparingInt(c -> c.way() == pick.way() ? 0 : 1));
                out.add(new StopLegConnector.StopDoubt(member, choice, pick.doubt()));
            }
        }
        return out;
    }

    /**
     * The road at each stop of a route that has no ways yet, in the order of the stops: the one the mapper chose
     * where they were asked, else the one the stop is known to be on, else the nearest.
     */
    List<Way> seedWays() {
        List<Way> seeded = new ArrayList<>();
        List<RelationMember> all = relation.getMembers();
        GpxGuide guide = gpxGuide != null ? gpxGuide : findGuide();
        for (int i = 0; i < all.size(); i++) {
            RelationMember member = all.get(i);
            if (!PTStop.isPTStop(member)) {
                continue;
            }
            Way chosen = stopWays().containsKey(member.getMember()) ? stopWays().get(member.getMember())
                : StopWayFinder.certain(relation, member);
            if (chosen == null && !stopWays().containsKey(member.getMember())) {
                chosen = TrackRoads.pick(relation, guide,
                    StopLegConnector.position(member.getMember()), StopWayFinder.candidates(relation, member,
                    StopWayFinder.MAX_DISTANCE_METRES)).way();
            }
            chosen = StopLegConnector.endWay(relation, all, i, chosen, guide);
            if (chosen != null && (seeded.isEmpty() || !seeded.get(seeded.size() - 1).equals(chosen))) {
                seeded.add(chosen);
            }
        }
        return seeded;
    }

    private void seedWaysAndStart() {
        if (abort) {
            return;
        }
        downloadTrackRoads(() -> decideStopWays(seedDoubts(), 0, this::seedAndStart));
    }

    /**
     * Downloads, from the OSM API and into the route's layer, a small area around each stop that the GPX track
     * passes where no road the track runs on is loaded yet, so that this road is among those proposed. Then runs
     * {@code then}.
     */
    void downloadTrackRoads(Runnable then) {
        GpxGuide guide = gpxGuide != null ? gpxGuide : findGuide();
        List<Bounds> boxes = abort || relation == null ? List.of() : TrackRoads.downloadsNeeded(relation, guide);
        if (boxes.isEmpty()) {
            then.run();
            return;
        }
        noteDownload(tr("Roads at the stops along GPX track {0}", guide.track().name()), boxes.size(), false,
            () -> tr("the track passes these stops where no road it runs on is loaded, so that road could not be "
                + "proposed"));
        downloadBounds(boxes, tr("Roads at the stops along GPX track {0}", guide.track().name()), then);
    }

    private void seedAndStart() {
        List<Way> seeded = seedWays();
        if (seeded.isEmpty()) {
            new Notification(tr("No suitable ways found near the stops.")).show();
            setEnable = true;
            setEnabled(true);
            return;
        }
        int insertAfter = members.size() - 1;
        because(() -> tr("the route had no ways yet; these are the roads next to its stops"));
        addNewWays(seeded, insertAfter);
        because(null);
        save();
        currentIndex = insertAfter + 1;
        withCachedRoutes(() -> callNextWay(currentIndex));
    }

    static List<Way> seedWaysFromStops(Relation relation) {
        if (relation == null || relation.getDataSet() == null) {
            return new ArrayList<>();
        }
        List<Way> seeded = new ArrayList<>();
        for (RelationMember member : relation.getMembers()) {
            if (!PTStop.isPTStop(member)) {
                continue;
            }
            Way chosen = StopWayFinder.find(relation, member);
            if (chosen != null && (seeded.isEmpty() || !seeded.get(seeded.size() - 1).equals(chosen))) {
                seeded.add(chosen);
            }
        }
        return seeded;
    }

    private static double distanceToWay(LatLon point, Way way) {
        return StopWayFinder.distanceMetres(point, way);
    }

    private static BBox unionOf(BBox box, BBox other) {
        BBox union = new BBox(box);
        union.add(other);
        return union;
    }

    /**
     * The track the helper follows: a loaded GPX layer that matches the route, otherwise the shape named by the
     * route's {@code gtfs:shape_id} in a feed loaded in the GTFS browser. Without either the helper can only go by
     * the loaded roads and other routes, which may lead it along the very streets the route should not take.
     */
    static GpxGuide guideFor(Relation relation) {
        GpxGuide guide = GpxGuide.forRelation(relation, GpxItineraryChecker.collectLoadedGpxTracks());
        if (guide != null || relation == null) {
            return guide;
        }
        org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry shape =
            org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceLookup.shapeTrack(relation.get("gtfs:shape_id"));
        return shape == null ? null : new GpxGuide(shape);
    }

    /**
     * The GPX layer of the route is loaded but hidden: offers to show it, or to show only it and hide the other GPX
     * layers, so that the track the helper follows is the one the mapper sees.
     */
    private void offerVisibleGpx() {
        org.openstreetmap.josm.gui.layer.GpxLayer layer =
            org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxLayerHelper.findGpxLayer(relation);
        if (layer == null || layer.isVisible()) {
            return;
        }
        Map<GpxQuestion.Show, String> options = new LinkedHashMap<>();
        for (GpxQuestion.Show option : List.of(GpxQuestion.Show.SHOW, GpxQuestion.Show.ONLY, GpxQuestion.Show.NO)) {
            options.put(option, option.toString());
        }
        GpxQuestion.Show answer = GpxQuestion.ask(GpxQuestion.SHOW, GpxQuestion.Show.ASK, tr("Show the GPX track?"),
            tr("The GPX track {0} of this route is hidden.", layer.getName()) + "\n"
                + tr("Show it, so that you see the track the routing helper follows?"), options);
        if (answer == GpxQuestion.Show.SHOW) {
            layer.setVisible(true);
        } else if (answer == GpxQuestion.Show.ONLY) {
            layer.setVisible(true);
            org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxLayerHelper.showOnlyGpxLayer(layer);
        }
    }

    /**
     * A route that names a GTFS shape ({@code gtfs:shape_id}) whose GPX track is not loaded: offers to load it, so
     * that the helper follows it. The shape comes from a GTFS reference layer, which keeps it, or else, with its whole
     * line, from a feed that was opened before. Asked once per start, unless the mapper answered for good.
     */
    private void offerShapeGpx() {
        String shapeId = relation == null ? null : relation.get("gtfs:shape_id");
        if (shapeId == null || shapeId.isBlank() || GpxQuestion.LOAD.get() == GpxQuestion.Load.NO
            || GpxGuide.forRelation(relation, GpxItineraryChecker.collectLoadedGpxTracks()) != null) {
            return;
        }
        org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceLookup.UnloadedShape shape =
            org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceLookup.unloadedShape(shapeId);
        if (shape == null) {
            // no layer has it: its line can be in a feed that was opened before
            org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsShapeOffer.propose(relation);
            return;
        }
        Map<GpxQuestion.Load, String> options = new LinkedHashMap<>();
        options.put(GpxQuestion.Load.ROUTE, tr("Load it"));
        options.put(GpxQuestion.Load.NO, GpxQuestion.Load.NO.toString());
        GpxQuestion.Load answer = GpxQuestion.ask(GpxQuestion.LOAD, GpxQuestion.Load.ASK, tr("Load the GPX track of the GTFS shape?"),
            tr("This route refers to the GTFS shape {0}, but its GPX track is not loaded.", shapeId) + "\n"
                + tr("Load it, so that the routing helper follows the track?"), options);
        if (answer == GpxQuestion.Load.ROUTE || answer == GpxQuestion.Load.LINE) {
            shape.load();
        }
    }

    /** Returns the GPX track of the route: a loaded GPX layer, or else its GTFS shape; null if there is none. */
    GpxGuide findGuide() {
        return guideFor(relation);
    }

    void downloadEntireArea() {
        if (abort)
            return;

        gpxGuide = findGuide();
        journal().reasoned(HelperJournal.Kind.DECISION, () -> gpxGuide == null
            ? tr("No loaded GPX track or GTFS shape matches the route: the choices are ranked by the loaded roads and "
                + "by other routes only")
            : tr("The track {0} guides this run: choices along it come first, and members that leave it are "
                + "proposed for removal", gpxGuide.track().name()));
        if (gpxGuide == null) {
            downloadAreaForRoute();
        } else if (!downloadAlongTrack) {
            downloadTrackGaps(this::downloadAreaForRoute);
        } else {
            downloadAlongGpx(gpxGuide, () -> downloadTrackGaps(this::downloadAreaForRoute));
        }
    }

    /** The places along the track asked for already in this run: where nothing came of it, nothing is there. */
    private Set<String> trackGapsTried = new HashSet<>();
    /** The ways whose surroundings were downloaded when the mapper chose to go back along them. */
    private Set<Way> parentsDownloaded = new HashSet<>();

    /**
     * Downloads, from the OSM API, where the GPX track goes and no road is loaded: whatever the layer says was
     * downloaded, the road the track turns into has to be there. Then runs {@code then}.
     */
    void downloadTrackGaps(Runnable then) {
        if (trackGapsTried == null) {
            trackGapsTried = new HashSet<>();
        }
        List<Bounds> boxes = abort || relation == null || relation.getDataSet() == null ? List.of()
            : TrackRoads.gapsAlongTrack(gpxGuide, relation.getDataSet(), trackGapsTried);
        if (boxes.isEmpty()) {
            then.run();
            return;
        }
        noteDownload(tr("Roads where the GPX track {0} goes", gpxGuide.track().name()), boxes.size(), false,
            () -> tr("the track goes where no road is loaded, and the road it follows has to be there"));
        downloadBounds(boxes, tr("Roads where the GPX track {0} goes", gpxGuide.track().name()), then, false);
    }

    /**
     * Downloads, one piece after the other, everywhere the GPX track goes (skipping what is downloaded already),
     * and then continues with {@code next}.
     */
    private void downloadAlongGpx(GpxGuide guide, Runnable next) {
        DataSet dataSet = relation.getDataSet();
        List<Bounds> pieces = guide.downloadPieces(dataSet == null ? null : dataSet.getDataSourceArea());
        if (pieces.isEmpty()) {
            next.run();
            return;
        }
        noteDownload(tr("Roads along GPX track {0}", guide.track().name()), pieces.size(), false,
            () -> tr("these parts of the track are not downloaded yet, and the route can only follow roads that are"));
        downloadBounds(pieces, tr("Roads along GPX track {0}", guide.track().name()), next);
    }

    /**
     * How far around a stop that has no way of the route yet is downloaded: as far as a platform may be from its
     * road ({@link #STOP_WAY_METRES}), no more.
     */
    static final double STOP_BOX_METRES = STOP_WAY_METRES;

    /** Areas to download that lie no further apart than this are fetched as one. */
    static final double JOIN_GAP_METRES = 100;
    /** Joined areas stay within this width and height, so that the OSM API does not refuse them as too big. */
    static final double MAX_AREA_METRES = 1500;

    /**
     * Joins the areas that overlap or lie within {@link #JOIN_GAP_METRES} of each other, as long as the result stays
     * within {@link #MAX_AREA_METRES}: a few larger downloads instead of many very small ones that overlap.
     */
    static List<Bounds> joinAreas(List<Bounds> pieces) {
        return MendRelationDownloader.joinAreas(pieces, JOIN_GAP_METRES, MAX_AREA_METRES);
    }

    /** Returns a square of about {@code 2 * metres} around each node, for a download from the OSM API. */
    static List<Bounds> boxesAround(List<Node> nodes, double metres) {
        return MendRelationDownloader.boxesAround(nodes, metres);
    }

    /**
     * Downloads the {@code pieces} from the OSM API one after the other into the route's own layer, and then runs
     * {@code next} on the event dispatch thread unless the helper was stopped. Pieces that fail are reported; the
     * others still count, and the helper downloads on demand anyway.
     */
    void downloadBounds(List<Bounds> pieces, String label, Runnable next) {
        downloadBounds(pieces, label, next, true);
    }

    /**
     * Downloads the given pieces of map, optionally joining pieces that are close to each other.
     *
     * @param join whether pieces close to each other are downloaded as one area; false keeps each piece small
     */
    void downloadBounds(List<Bounds> pieces, String label, Runnable next, boolean join) {
        journal().downloading(true);
        MendRelationDownloader.downloadBounds(pieces, label, join, JOIN_GAP_METRES, MAX_AREA_METRES,
            DEFAULT_DOWNLOAD_PARAMS, () -> abort, this::activateRouteLayer, () -> {
                journal().downloading(false);
                next.run();
            });
    }

    private static void reportDownload(String label, List<String> errors) {
        MendRelationDownloader.reportDownload(label, errors);
    }

    private void downloadAreaForRoute() {
        if (abort)
            return;
        if (aroundMissingStops && !aroundStops && missingStops != null && !missingStops.isEmpty()) {
            // small boxes from the OSM API around just those stops, then go on with what else was chosen
            List<Bounds> boxes = boxesAround(missingStops, STOP_BOX_METRES);
            aroundMissingStops = false;
            noteDownload(trn("Roads around {0} stop without a way", "Roads around {0} stops without a way",
                missingStops.size(), missingStops.size()), boxes.size(), false,
                () -> tr("no road the route can use is loaded within {0} m of these stops", (int) STOP_BOX_METRES));
            downloadBounds(boxes, trn("Roads around {0} stop without a way", "Roads around {0} stops without a way",
                missingStops.size(), missingStops.size()), this::downloadAreaForRoute);
            return;
        }

        List<Way> wayList = getListOfAllWays();
        final String query = getOverpassAPIQuery();
        Logging.debug(query);

        if (!hasRouteWays()) {
            Optional<Bounds> stopArea = stopDownloadBounds();
            if ((aroundStops || aroundMissingStops || aroundGaps) && query != null && stopArea.isPresent()) {
                downloadQuery(stopArea.get(), query, overpassNodes(), tr("Around the stops"), this::seedWaysAndStart);
            } else {
                seedWaysAndStart();
            }
            return;
        }

        if ((aroundStops || aroundMissingStops || aroundGaps) && query != null) {
            BBox areaBox = null;
            for (Way way : wayList) {
                if (way.getBBox().isValid()) {
                    areaBox = areaBox == null ? new BBox(way.getBBox()) : unionOf(areaBox, way.getBBox());
                }
            }
            if (aroundStops || aroundMissingStops) {
                for (RelationMember member : members) {
                    OsmPrimitive stop = member.getMember();
                    if (PTStop.isPTStop(member) && stop != null && stop.isUsable() && stop.getBBox().isValid()
                            && (aroundStops || missingStops.contains(stop))) {
                        areaBox = areaBox == null ? new BBox(stop.getBBox()) : unionOf(areaBox, stop.getBBox());
                    }
                }
            }
            Optional<Bounds> area = BoundsUtils.createBoundsWithPadding(areaBox, .1);
            if (area.isPresent()) {
                downloadQuery(area.get(), query, overpassNodes(), aroundStops || aroundMissingStops
                    ? tr("Around the stops") : tr("Around the gaps"), this::startMending);
            } else {
                startMending();
            }
        } else {
            startMending();
        }

    }

    /**
     * Downloads what the Overpass {@code query} returns into the route's own data layer, then runs {@code then} on the
     * event dispatch thread unless the helper was stopped. If Overpass fails, or failed earlier in this session, the
     * roads around {@code around} come from the OSM API instead, in small areas.
     */
    void downloadQuery(Bounds area, String query, List<Node> around, String label, Runnable then) {
        List<Bounds> boxes = boxesAround(around, OVERPASS_AROUND_METRES);
        if (!OverpassStatus.usable()) {
            noteDownload(label, boxes.size(), false,
                () -> tr("Overpass failed earlier in this session, so the roads come from the OSM API"));
            downloadBounds(boxes, label, then);
            return;
        }
        noteDownload(label, 1, true, HelperJournal.BY_MAPPER);
        overpassDownload(area, query, label, errors -> {
            if (errors.isEmpty()) {
                reportDownload(label, errors);
                then.run();
                return;
            }
            OverpassStatus.failed(errors.get(0));
            new Notification(tr("<html>Overpass failed: {0}<br>Downloading from the OSM API instead, for the rest "
                    + "of this session.</html>", org.openstreetmap.josm.tools.Utils.escapeReservedCharactersHTML(
                    errors.get(0)))).setIcon(JOptionPane.WARNING_MESSAGE).setDuration(Notification.TIME_LONG).show();
            noteDownload(label, boxes.size(), false, () -> tr("Overpass failed: {0}", errors.get(0)));
            downloadBounds(boxes, label, then);
        });
    }

    /**
     * Runs the Overpass {@code query} into the route's own data layer, then hands the errors (none if it worked) to
     * {@code done} on the event dispatch thread, unless the helper was stopped.
     */
    void overpassDownload(Bounds area, String query, String label, java.util.function.Consumer<List<String>> done) {
        journal().downloading(true);
        MendRelationDownloader.overpassDownload(area, query, label, DEFAULT_DOWNLOAD_PARAMS,
            () -> abort, this::activateRouteLayer, errors -> {
                journal().downloading(false);
                done.accept(errors);
            });
    }

    /**
     * Makes the layer holding the route the active one. JOSM merges a download into the active data layer, so
     * without this the roads would land in another layer when that one is active, and the route would not see them.
     */
    void activateRouteLayer() {
        DataSet routeData = relation == null ? null : relation.getDataSet();
        if (routeData == null || MainApplication.getLayerManager() == null) {
            return;
        }
        OsmDataLayer edit = MainApplication.getLayerManager().getEditLayer();
        if (edit != null && edit.getDataSet() == routeData) {
            return;
        }
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            if (layer.getDataSet() == routeData) {
                journal().reasoned(HelperJournal.Kind.VIEW, () -> tr("Made layer \"{0}\" the active one — "
                    + "JOSM puts a download in the active layer, and the route is in this one", layer.getName()));
                MainApplication.getLayerManager().setActiveLayer(layer);
                return;
            }
        }
    }

    /** Whether the stops were connected leg by leg already in this run of the helper. */
    private boolean stopsConnected;

    /**
     * Starts walking the relation, after connecting its stops leg by leg and bringing its members in line with the
     * GPX track if there is one.
     */
    /** The part of the route that is fixed when the mapper chose to fix only that; null: the whole route. */
    private Way partFrom;
    private Way partTo;
    /** The route ways that came after {@link #partTo} at the start, should that way itself be split or replaced. */
    private int partTail;

    /** The mapper's answer to the question whether only the selected part is to be fixed. */
    enum PartAnswer {
        ONLY_THIS_PART, WHOLE_ROUTE, CANCEL
    }

    /**
     * Two ways of the route that do not join up, and the stops around them.
     *
     * @param from the index of the first of the two in the member list
     * @param to the index of the second of the two in the member list
     * @param stopBefore the last stop of the route that lies on its ways up to {@code from}, or null
     * @param nextStop the stop that the relation lists after {@code stopBefore}, or null
     */
    record SelectedGap(int from, int to, StopLegConnector.Anchor stopBefore, StopLegConnector.Anchor nextStop) {
    }

    /** Returns the ways that are selected in the relation editor's member table, else those selected on the map. */
    private List<Way> selectedWays() {
        List<Way> ways = new ArrayList<>();
        if (memberTableModel != null) {
            for (RelationMember member : memberTableModel.getSelectedMembers()) {
                if (isRouteWayMember(member)) {
                    ways.add(member.getWay());
                }
            }
        }
        if (ways.isEmpty() && relation != null && relation.getDataSet() != null) {
            ways = new ArrayList<>(relation.getDataSet().getSelectedWays());
        }
        return ways;
    }

    /**
     * Finds the gap that the selected ways make in the route.
     *
     * @param selected the ways the mapper selected
     * @return the gap they selected: exactly two ways of the route, between which the route does not join up, with
     * the stop before them and the next stop of the route; null if the selection is anything else
     */
    static SelectedGap selectedGap(Relation route, List<RelationMember> members, Collection<Way> selected,
            GpxGuide guide) {
        List<Way> two = selected.stream().distinct().toList();
        if (two.size() != 2) {
            return null;
        }
        // where a way is in the route more than once: the two occurrences nearest to each other
        int from = -1;
        int to = -1;
        for (int i = 0; i < members.size(); i++) {
            if (!isRouteWayMember(members.get(i)) || !two.contains(members.get(i).getWay())) {
                continue;
            }
            for (int j = i + 1; j < members.size(); j++) {
                if (isRouteWayMember(members.get(j)) && two.contains(members.get(j).getWay())
                        && members.get(j).getWay() != members.get(i).getWay() && (from < 0 || j - i < to - from)) {
                    from = i;
                    to = j;
                }
            }
        }
        if (from < 0) {
            return null;
        }
        List<Way> stretch = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            if (isRouteWayMember(members.get(i))) {
                stretch.add(members.get(i).getWay());
            }
        }
        if (StopLegConnector.continuous(stretch)) {
            return null;
        }
        List<StopLegConnector.Anchor> anchors = StopLegConnector.anchors(route, members, guide);
        StopLegConnector.Anchor before = null;
        StopLegConnector.Anchor next = null;
        for (int k = 0; k < anchors.size(); k++) {
            int at = anchors.get(k).routeIndex();
            // at: the index of the stop's way among the members
            if (at >= 0 && at <= from) {
                before = anchors.get(k);
                next = k + 1 < anchors.size() ? anchors.get(k + 1) : null;
            }
        }
        return new SelectedGap(from, to, before, next);
    }

    /**
     * Finds the part of the route to start with for the selected ways.
     *
     * @param selected the ways the mapper selected
     * @return the part of the route to start with for that selection: the member index of the route way before the
     * first selected way of the route and that of the route way after the last one (the selected ones themselves
     * at the ends of the route); null if no way of the route is selected, or the selection spans the whole route
     */
    static int[] selectedStretch(List<RelationMember> members, Collection<Way> selected) {
        Set<Way> chosen = new HashSet<>(selected);
        Set<Way> seen = new HashSet<>();
        int first = -1;
        int last = -1;
        int firstWay = -1;
        int lastWay = -1;
        for (int i = 0; i < members.size(); i++) {
            if (!isRouteWayMember(members.get(i))) {
                continue;
            }
            firstWay = firstWay < 0 ? i : firstWay;
            lastWay = i;
            // a way the route passes more than once: where it passes first
            if (chosen.contains(members.get(i).getWay()) && seen.add(members.get(i).getWay())) {
                first = first < 0 ? i : first;
                last = i;
            }
        }
        if (first < 0) {
            return null;
        }
        int from = first;
        for (int i = first - 1; i >= 0 && from == first; i--) {
            from = isRouteWayMember(members.get(i)) ? i : from;
        }
        int to = last;
        for (int i = last + 1; i < members.size() && to == last; i++) {
            to = isRouteWayMember(members.get(i)) ? i : to;
        }
        return from == firstWay && to == lastWay ? null : new int[] {from, to};
    }

    /** Whether the part that is fixed is what the mapper had selected, to be followed by the question for the rest. */
    private boolean selectionFirst;
    /** Set for the start that follows the selected part: the selection is not looked at again. */
    private boolean wholeRouteNext;

    /** Only the part from {@code from} to {@code to} is walked, and then the mapper is asked about the rest. */
    void fixSelectedPartFirst(Way from, Way to) {
        fixOnlyPart(from, to);
        selectionFirst = true;
    }

    /** Asks, when the selected part is done, whether the helper is to go through the whole route now. */
    boolean askWholeRouteNext() {
        Object[] options = {tr("The whole route"), tr("Stop here")};
        int choice = JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
            tr("The part of the route around the selected ways is done.") + "\n\n"
                + tr("Go through the whole route now?"), tr("Routing Helper"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[1]);
        return choice == 0;
    }

    /**
     * Counts the walks through the route: one that ended, or that made way for a new one, can still have calls of
     * {@link #callNextWay} to return from, and those are not to end the new one.
     */
    private int walk;

    /** The walk is past the part that was to be fixed: the end, unless the mapper wants the whole route now. */
    private void endOfPart() {
        boolean wholeRoute = selectionFirst && !abort && askWholeRouteNext();
        selectionFirst = false;
        if (!wholeRoute) {
            deleteExtraWays();
            return;
        }
        memberTableModel.remove(extraWaysToBeDeleted.stream().mapToInt(Integer::intValue).toArray());
        extraWaysToBeDeleted.clear();
        removeTemporarylayers();
        walk++;
        wholeRouteNext = true;
        initialise();
    }

    /** Asks whether only the part of the route between the two selected ways is to be fixed. */
    PartAnswer askOnlyThisPart(SelectedGap gap, Way from, Way to) {
        List<OsmPrimitive> shown = new ArrayList<>(List.of(from, to));
        if (gap.nextStop() != null) {
            shown.add(gap.nextStop().stop());
        }
        AutoScaleAction.zoomTo(shown);
        String stops = gap.stopBefore() == null ? tr("No stop of the route lies on its ways before them.")
            : gap.nextStop() == null ? tr("The last stop before them is {0}. The route lists no stop after it.",
                gap.stopBefore().name())
            : tr("The last stop before them is {0}. The next stop of the route is {1}.", gap.stopBefore().name(),
                gap.nextStop().name());
        String message = tr("The two selected ways of the route do not join up: {0} and {1}.",
                names(Collections.singletonList(from)), names(Collections.singletonList(to)))
            + "\n" + stops + "\n\n" + tr("Fix only this part of the route?");
        Object[] options = {tr("Only this part"), tr("The whole route"), tr("Cancel")};
        int choice = JOptionPane.showOptionDialog(MainApplication.getMainFrame(), message, tr("Routing Helper"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        return choice == 0 ? PartAnswer.ONLY_THIS_PART : choice == 1 ? PartAnswer.WHOLE_ROUTE : PartAnswer.CANCEL;
    }

    /**
     * Asks what to do if the route has the stops of both directions: no order of the ways is right then.
     *
     * @return whether to start the helper
     */
    private boolean goOnWithBothDirections() {
        if (BothDirections.of(editor.getRelation()).isEmpty()) {
            return true;
        }
        Object[] options = {tr("Split it into two routes"), tr("Go on"), tr("Cancel")};
        int choice = JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
            tr("This route has the stops of both directions.\nThe routing helper only works well for one direction."),
            tr("Routing Helper"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice == 0) {
            new ConvertToV2Action(editorAccess).actionPerformed(null);
        }
        return choice == 1;
    }

    /** From now on only the part of the route from {@code from} to {@code to} is fixed. */
    void fixOnlyPart(Way from, Way to) {
        partFrom = from;
        partTo = to;
        partTail = 0;
        boolean after = false;
        for (RelationMember member : members) {
            if (isRouteWayMember(member)) {
                if (after) {
                    partTail++;
                }
                after |= member.getWay() == to;
            }
        }
    }

    boolean fixesOnlyPart() {
        return partTo != null;
    }

    /** Returns the legs between the stop before the selected gap and the next stop: all of them for a whole route. */
    private List<StopLegConnector.LegPlan> legsOfPart(List<StopLegConnector.LegPlan> legs) {
        if (partTo == null) {
            return legs;
        }
        SelectedGap gap = selectedGap(relation, members, List.of(partFrom, partTo), gpxGuide);
        if (gap == null || gap.stopBefore() == null) {
            return List.of();
        }
        return legs.stream().filter(leg -> leg.from().stop() == gap.stopBefore().stop()).toList();
    }

    /** Returns whether the walk, at member {@code index}, is past the part that was to be fixed. */
    private boolean pastPart(int index) {
        if (partTo == null || index >= members.size()) {
            return false;
        }
        int end = -1;
        int remaining = 0;
        for (int i = 0; i < members.size(); i++) {
            if (isRouteWayMember(members.get(i))) {
                if (members.get(i).getWay() == partTo && (end < 0 || end < index)) {
                    end = i;
                }
                if (i > index) {
                    remaining++;
                }
            }
        }
        // the way the part ends at may have been split or replaced: then what came after it tells
        return end >= 0 ? index >= end : remaining <= partTail;
    }

    void startMending() {
        if (partTo != null && !stopsConnected) {
            // only the leg from the stop before the gap to the next stop: the other stops are left alone
            stopsConnected = true;
            if (selectionFirst) {
                walkMembers();
            } else {
                chooseLegs(() -> proposeLegs(this::walkMembers));
            }
            return;
        }
        if (!stopsConnected) {
            stopsConnected = true;
            connectStops(this::walkMembers);
            return;
        }
        walkMembers();
    }

    private void walkMembers() {
        if (abort) {
            return;
        }
        if (partTo != null) {
            int from = IntStream.range(0, members.size()).filter(i -> isRouteWayMember(members.get(i))
                && members.get(i).getWay() == partFrom).findFirst().orElse(-1);
            if (from < 0 || (!selectionFirst
                    && selectedGap(relation, members, List.of(partFrom, partTo), gpxGuide) == null)) {
                // the leg between the stops closed the gap
                deleteExtraWays();
                return;
            }
            currentIndex = from;
            currentNode = null;
            callNextWay(currentIndex);
            return;
        }
        alignMembersWithTrack();
        withCachedRoutes(() -> callNextWay(currentIndex));
    }

    /**
     * Connects the route stop by stop: the way each stop lies on is a fixed point, and between two neighbouring
     * ones the roads are downloaded (on the fly). The walk asks for the ways where there is a gap; a path that it would
     * not come to is proposed here. Route ways on no leg are proposed for removal. Then runs {@code then}.
     */
    void connectStops(Runnable then) {
        if (abort || relation == null || members == null) {
            then.run();
            return;
        }
        downloadTrackRoads(() -> decideStopWays(StopLegConnector.doubtfulStops(relation, members, gpxGuide), 0,
            () -> connectDecidedStops(then)));
    }

    private void connectDecidedStops(Runnable then) {
        List<StopLegConnector.Anchor> anchors = StopLegConnector.anchors(relation, members, gpxGuide, stopWays());
        if (anchors.size() < 2) {
            then.run();
            return;
        }
        downloadBetweenStops(false, () -> chooseLegs(() -> proposeLegs(then)));
    }

    /**
     * Downloads the roads for the stops that the loaded roads do not connect. Without a track these are the roads near
     * the straight line between two stops, and then, once, further around it for those that are still not connected.
     */
    private void downloadBetweenStops(boolean wide, Runnable then) {
        // what the loaded roads connect already needs no download: only the legs that cannot be found yet
        List<Bounds> needed = !abort && onFly && downloadBetweenStops ? StopLegConnector.downloadsNeeded(
            StopLegConnector.plan(relation, members, gpxGuide, stopWays()), relation.getDataSet(), gpxGuide, wide) : List.of();
        if (needed.isEmpty()) {
            then.run();
            return;
        }
        if (gpxGuide == null) {
            // the squares from stop to stop overlap: this is what is downloaded
            needed = joinAreas(needed);
        }
        String label = wide ? tr("Roads further around the stops") : tr("Roads between the stops");
        noteDownload(label, needed.size(), false, () -> wide
            ? tr("the roads near the straight line between these stops do not connect them")
            : tr("the loaded roads do not connect these stops yet"));
        downloadBounds(needed, label, gpxGuide == null && !wide ? () -> downloadBetweenStops(true, then) : then);
    }

    /** The legs for which the mapper compared the ways of other routes with those proposed, by their two stops. */
    private Map<List<OsmPrimitive>, ChosenLeg> chosenLegs;

    /**
     * What the mapper chose for a leg.
     *
     * @param ways the ways another route takes there; null for the ways that the helper proposes itself
     * @param from the id of that other route; 0 without one
     */
    private record ChosenLeg(List<Way> ways, long from) {
    }

    /** Made on first use, as the tests skip the constructor. */
    private Map<List<OsmPrimitive>, ChosenLeg> chosenLegs() {
        if (chosenLegs == null) {
            chosenLegs = new HashMap<>();
        }
        return chosenLegs;
    }

    private static List<OsmPrimitive> stopsOf(StopLegConnector.LegPlan leg) {
        return List.of(leg.from().stop(), leg.to().stop());
    }

    /**
     * A leg that other routes connect in another way.
     *
     * @param leg the leg as the route has it, or as it is proposed
     * @param others the ways other routes take
     */
    record LegQuestion(StopLegConnector.LegPlan leg, List<LegSolutions.Solution> others) {
        /** Returns all there is to choose from, as ways between the stops' ways: first what the leg has itself. */
        List<LegSolutions.Solution> all() {
            return Stream.concat(Stream.of(new LegSolutions.Solution(leg.ways(), List.of())), others.stream()).toList();
        }
    }

    /**
     * Lets the mapper compare the legs that other routes connect in another way, one by one, and then runs
     * {@code then}. A leg that the route itself has along its GPX track is right: that one is not asked about.
     */
    void chooseLegs(Runnable then) {
        chosenLegs().clear();
        if (abort || relation == null || relation.getDataSet() == null) {
            then.run();
            return;
        }
        List<LegQuestion> questions = new ArrayList<>();
        for (StopLegConnector.LegPlan leg : legsOfPart(StopLegConnector.plan(relation, members, gpxGuide, stopWays()).legs())) {
            if (leg.existing() && leg.followsGpx()) {
                continue;
            }
            List<LegSolutions.Solution> others = LegSolutions.others(relation, leg.from(), leg.to(), leg.ways()).stream()
                .filter(other -> !LegSolutions.rejected(relation, other.ways()))
                .limit(SolutionComparison.MOST - 1L).toList();
            if (!others.isEmpty()) {
                questions.add(new LegQuestion(leg, others));
            }
        }
        chooseLeg(questions, 0, new HashMap<>(), then);
    }

    /**
     * Asks about one leg and then about the next.
     *
     * @param differing the other routes that do not go the way that was chosen for an earlier leg, with their ways there
     */
    private void chooseLeg(List<LegQuestion> questions, int number, Map<Relation, Set<Way>> differing, Runnable then) {
        if (number >= questions.size()) {
            then.run();
            return;
        }
        LegQuestion question = questions.get(number);
        askSolution(question, number + 1, questions.size(), chosen -> {
            if (chosen < 0) {
                then.run();
                return;
            }
            List<LegSolutions.Solution> all = question.all();
            for (int i = 1; i < all.size(); i++) {
                if (i != chosen) {
                    LegSolutions.reject(relation, all.get(i).ways());
                }
            }
            if (chosen > 0) {
                LegSolutions.reject(relation, all.get(0).ways());
                chosenLegs().put(stopsOf(question.leg()), new ChosenLeg(all.get(chosen).ways(),
                    all.get(chosen).routes().get(0).getUniqueId()));
            } else if (question.leg().isNew()) {
                chosenLegs().put(stopsOf(question.leg()), new ChosenLeg(null, 0));
            }
            if (chosen > 0 || question.leg().existing() || question.leg().found()) {
                Map<Relation, Set<Way>> open = DifferingRoutes.without(all, chosen,
                    List.of(question.leg().from().way(), question.leg().to().way()));
                // an editor that opened for an earlier leg keeps the ways of that leg selected
                open.forEach((route, ways) -> {
                    differing.computeIfAbsent(route, k -> new LinkedHashSet<>()).addAll(ways);
                    ways.addAll(differing.get(route));
                });
                openDifferingRoutes(open);
            }
            chooseLeg(questions, number + 1, differing, then);
        });
    }

    /** Opens the relation editors of other routes that do not go the way that the mapper chose. */
    void openDifferingRoutes(Map<Relation, Set<Way>> routes) {
        DifferingRoutes.open(routes);
    }

    /**
     * Shows the solutions for a leg next to each other on the map and asks which one the route takes.
     *
     * @param answer gets the number of the solution, 0 for the one the leg has itself; -1 to compare no more legs
     */
    void askSolution(LegQuestion question, int number, int count, IntConsumer answer) {
        removeTemporarylayers();
        StopLegConnector.LegPlan leg = question.leg();
        showInEditor(memberIndex(leg.from().stop()));
        List<LegSolutions.Solution> all = question.all();
        String own = leg.existing() ? tr("This route now") : leg.found() ? tr("Proposed for this route")
            : leg.ways().isEmpty() ? tr("Leave the gap") : tr("This route now, with a gap");
        List<List<Way>> paths = all.stream().map(solution -> Stream.of(List.of(leg.from().way()), solution.ways(),
            List.of(leg.to().way())).flatMap(List::stream).toList()).toList();
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        KeyListener[] holder = new KeyListener[1];
        SolutionComparison shown = SolutionComparison.show(relation,
            tr("Other routes go another way from {0} to {1}. Which way does this route go? ({2} of {3})",
                leg.from().name(), leg.to().name(), number, count),
            leg.found() || !leg.ways().isEmpty() ? paths : withoutGap(paths, leg),
            LegSolutions.labels(relation, all, own, GpxItineraryChecker.collectLoadedGpxTracks()),
            List.of(new ChoiceOption(numeric ? '9' : 'X', tr("Compare no more legs"), null, () -> answer.accept(-1))),
            new ChoiceOption('\u238B', tr("Cancel"), null, () -> onEscapeKeyPressed(holder[0])), journal(), answer);
        holder[0] = shown.keys();
        choiceKeys = shown.keys();
        temporaryLayer = shown.layer();
    }

    /** A leg without any ways ends at its first stop: no line is drawn over the gap. */
    private static List<List<Way>> withoutGap(List<List<Way>> paths, StopLegConnector.LegPlan leg) {
        List<List<Way>> out = new ArrayList<>(paths);
        out.set(0, List.of(leg.from().way()));
        return out;
    }

    /** Returns the plan with the ways that the mapper chose for its legs. */
    private StopLegConnector.Plan withChosenLegs(StopLegConnector.Plan plan) {
        Set<OsmPrimitive> changed = new HashSet<>();
        List<StopLegConnector.LegPlan> legs = new ArrayList<>();
        for (StopLegConnector.LegPlan leg : plan.legs()) {
            ChosenLeg chosen = chosenLegs().get(stopsOf(leg));
            if (chosen == null || chosen.ways() == null) {
                legs.add(leg);
                continue;
            }
            changed.add(leg.from().stop());
            legs.add(new StopLegConnector.LegPlan(leg.from(), leg.to(), chosen.ways(), false, true,
                gpxGuide != null && gpxGuide.followsPath(chosen.ways()), leg.replaced(), chosen.from()));
        }
        return new StopLegConnector.Plan(plan.anchors(), legs, plan.chain(), plan.added(), plan.removed(), plan.offTrack(),
            plan.before(), plan.after(), plan.cuts().stream().filter(cut -> !changed.contains(cut.from().stop())).toList());
    }

    /**
     * Neighbouring legs that change the route where the walk finds no gap.
     *
     * @param units the legs, in order; those that another route takes over stops in a row are taken or left together
     */
    record LegStretch(List<List<StopLegConnector.LegPlan>> units) {
        /** Returns the first {@code count} units as one leg, for showing. */
        StopLegConnector.LegPlan shown(int count) {
            return StopLegConnector.merged(legs(count));
        }

        List<StopLegConnector.LegPlan> legs(int count) {
            return units.stream().limit(count).flatMap(List::stream).toList();
        }
    }

    /**
     * A stretch of the route that no leg between the stops uses.
     *
     * @param ways the ways, next to each other in the route
     * @param leavesTrack whether it leaves the GPX track
     */
    record SpareStretch(List<Way> ways, boolean leavesTrack) {
    }

    /**
     * Returns whether the walk gets to this leg by itself: it only has to fill a gap between the ways of the two
     * stops, and nothing that the route has there needs to go.
     */
    private static boolean isGapForTheWalk(StopLegConnector.LegPlan leg) {
        return leg.from().routeIndex() >= 0 && leg.to().routeIndex() > leg.from().routeIndex()
            && new HashSet<>(leg.ways()).containsAll(leg.replaced())
            && !StopLegConnector.continuous(withStopWays(leg, leg.replaced()));
    }

    /** Returns the ways between the stops with those of the two stops themselves, none twice in a row. */
    private static List<Way> withStopWays(StopLegConnector.LegPlan leg, List<Way> between) {
        List<Way> out = new ArrayList<>(List.of(leg.from().way()));
        Stream.concat(between.stream(), Stream.of(leg.to().way())).filter(way -> way != out.get(out.size() - 1))
            .forEachOrdered(out::add);
        return out;
    }

    /** Returns the new legs that the walk would not come to, neighbouring ones together. */
    private static List<LegStretch> stretches(List<StopLegConnector.LegPlan> legs) {
        List<LegStretch> out = new ArrayList<>();
        StopLegConnector.LegPlan previous = null;
        for (int k = 0; k < legs.size(); k++) {
            StopLegConnector.LegPlan leg = legs.get(k);
            List<StopLegConnector.LegPlan> unit = new ArrayList<>(List.of(leg));
            while (leg.inRun() && k + 1 < legs.size() && legs.get(k + 1).inRun()
                    && legs.get(k + 1).runStart() == leg.runStart()) {
                unit.add(legs.get(++k));
            }
            if (unit.stream().allMatch(PublicTransportMendRelationAction::isGapForTheWalk)) {
                previous = null;
                continue;
            }
            if (previous == null || previous.to().stop() != leg.from().stop()) {
                out.add(new LegStretch(new ArrayList<>()));
            }
            out.get(out.size() - 1).units().add(unit);
            previous = unit.get(unit.size() - 1);
        }
        return out;
    }

    /**
     * Proposes on the map what the walk does not come to by itself, as there is no gap: the legs between the stops
     * that go another way than the route does now, then the ways that no leg uses. Then runs {@code then}.
     */
    void proposeLegs(Runnable then) {
        if (abort) {
            return;
        }
        StopLegConnector.Plan plan = withChosenLegs(StopLegConnector.plan(relation, members, gpxGuide, stopWays()));
        // the walk splits the roundabouts that it comes to itself
        Set<OsmPrimitive> asked = legsOfPart(plan.newLegs()).stream().filter(leg -> isChosen(leg) || !isGapForTheWalk(leg))
            .map(leg -> leg.from().stop()).collect(Collectors.toSet());
        List<StopLegConnector.Cut> cuts = plan.cuts().stream().filter(c -> asked.contains(c.from().stop())).toList();
        if (!cuts.isEmpty() && splitRoundabouts(cuts)) {
            // the parts of the roundabout now end where the route leaves them: the legs are found again
            plan = withChosenLegs(StopLegConnector.plan(relation, members, gpxGuide, stopWays()));
        }
        if (!plan.changes() || (legsOfPart(plan.newLegs()).isEmpty() && partTo != null)) {
            then.run();
            return;
        }
        for (StopLegConnector.LegPlan leg : plan.legs()) {
            if (!leg.found()) {
                journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("No path was found between the stops at "
                    + "{0} and {1} with the loaded roads: the route keeps the ways it has there",
                    names(Collections.singletonList(leg.from().way())), names(Collections.singletonList(leg.to().way()))));
            }
        }
        // a leg whose path still leaves or joins a roundabout part in the middle (the split was declined, or did not
        // happen) would put the whole part in the route, which does not join up: it is not offered
        Set<OsmPrimitive> blockedFrom = plan.cuts().stream().map(c -> c.from().stop()).collect(Collectors.toSet());
        List<StopLegConnector.LegPlan> offered = legsOfPart(plan.newLegs());
        List<StopLegConnector.LegPlan> legs = offered.stream().filter(l -> !blockedFrom.contains(l.from().stop())).toList();
        if (offered.stream().anyMatch(l -> blockedFrom.contains(l.from().stop()) && !isGapForTheWalk(l))) {
            journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("Legs that leave or join a roundabout "
                + "in the middle of one of its ways are not offered: the roundabout was not split there"));
        }
        List<StopLegConnector.LegPlan> accepted = new ArrayList<>(legs.stream().filter(this::isChosen).toList());
        StopLegConnector.Plan proposed = plan;
        proposeStretch(new ArrayDeque<>(stretches(legs.stream().filter(leg -> !isChosen(leg)).toList())), 1, accepted,
            () -> {
                List<SpareStretch> spare = takeLegs(proposed, accepted);
                proposeRemoval(spare, 0, then);
            });
    }

    /** Returns whether the mapper compared this leg with other routes, and chose. */
    private boolean isChosen(StopLegConnector.LegPlan leg) {
        return chosenLegs().containsKey(stopsOf(leg));
    }

    /** Asks about one stretch of legs, and then about the next; what the mapper takes is added to {@code accepted}. */
    private void proposeStretch(Deque<LegStretch> open, int number, List<StopLegConnector.LegPlan> accepted, Runnable then) {
        if (abort) {
            return;
        }
        LegStretch stretch = open.poll();
        if (stretch == null) {
            then.run();
            return;
        }
        askStretch(stretch, number, number + open.size(), taken -> {
            if (taken < 0) {
                then.run();
                return;
            }
            accepted.addAll(stretch.legs(taken));
            if (taken > 0 && taken < stretch.units().size()) {
                open.addFirst(new LegStretch(stretch.units().subList(taken, stretch.units().size())));
            }
            proposeStretch(open, number + 1, accepted, then);
        });
    }

    /**
     * Puts the accepted legs in the route, in place of the ways it had there.
     *
     * @return the ways that no leg uses, in the order of the route
     */
    private List<SpareStretch> takeLegs(StopLegConnector.Plan plan, List<StopLegConnector.LegPlan> accepted) {
        // in the order of the route, with those that the mapper chose while comparing
        List<StopLegConnector.LegPlan> taken = plan.legs().stream().filter(accepted::contains).toList();
        List<Way> unused = StopLegConnector.removals(members, StopLegConnector.chain(plan, taken)).stream()
            .filter(way -> partTo == null || taken.stream().anyMatch(leg -> leg.replaced().contains(way))).toList();
        // the mapper saw what these legs take the place of
        Set<Way> replaced = taken.stream().filter(leg -> !isChosen(leg) || chosenLegs().get(stopsOf(leg)).ways() != null)
            .flatMap(leg -> leg.replaced().stream()).collect(Collectors.toSet());
        List<SpareStretch> spare = spareStretches(StopLegConnector.routeWays(members),
            unused.stream().filter(way -> !replaced.contains(way)).collect(Collectors.toSet()), plan.offTrack());
        if (!taken.isEmpty()) {
            List<RelationMember> updated = StopLegConnector.apply(members, plan, taken,
                unused.stream().filter(replaced::contains).toList());
            noteLegs(updated, taken);
            applyMembers(updated);
        }
        return spare;
    }

    /** Returns the unused ways, those that follow each other in the route and join up together. */
    static List<SpareStretch> spareStretches(List<Way> route, Set<Way> unused, Set<Way> offTrack) {
        List<SpareStretch> out = new ArrayList<>();
        Set<Way> seen = new HashSet<>();
        Way previous = null;
        for (Way way : route) {
            if (!unused.contains(way) || !seen.add(way)) {
                previous = unused.contains(way) ? previous : null;
                continue;
            }
            boolean leaves = offTrack.contains(way);
            if (previous == null || !StopLegConnector.continuous(List.of(previous, way))
                    || out.get(out.size() - 1).leavesTrack() != leaves) {
                out.add(new SpareStretch(new ArrayList<>(), leaves));
            }
            out.get(out.size() - 1).ways().add(way);
            previous = way;
        }
        return out;
    }

    /** Asks about one stretch that no leg uses, takes it out of the route if the mapper wants, and goes on to the next. */
    private void proposeRemoval(List<SpareStretch> spare, int number, Runnable then) {
        if (abort) {
            return;
        }
        if (number >= spare.size()) {
            then.run();
            return;
        }
        syncMembersWithEditor(); // it can be edited while a question is open
        Set<Way> present = new HashSet<>(StopLegConnector.routeWays(members));
        SpareStretch stretch = new SpareStretch(spare.get(number).ways().stream().filter(present::contains).toList(),
            spare.get(number).leavesTrack());
        if (stretch.ways().isEmpty()) {
            proposeRemoval(spare, number + 1, then);
            return;
        }
        askRemoval(stretch, number + 1, spare.size(), answer -> {
            if (answer == RemovalAnswer.KEEP_REST) {
                then.run();
                return;
            }
            if (answer == RemovalAnswer.REMOVE) {
                syncMembersWithEditor();
                Set<Way> gone = new HashSet<>(stretch.ways());
                noteRemoved(stretch.ways(), HelperJournal.BY_MAPPER);
                applyMembers(members.stream().filter(m -> !isRouteWayMember(m) || !gone.contains(m.getWay())).toList());
            }
            proposeRemoval(spare, number + 1, then);
        });
    }

    /** Writes in the journal what the accepted legs change in the member list. */
    private void noteLegs(List<RelationMember> updated, List<StopLegConnector.LegPlan> accepted) {
        List<Way> before = StopLegConnector.routeWays(members);
        List<Way> after = StopLegConnector.routeWays(updated);
        HelperJournal j = journal();
        Set<Way> known = new HashSet<>(before);
        for (StopLegConnector.LegPlan leg : accepted) {
            List<Way> fresh = leg.ways().stream().filter(after::contains).filter(known::add).toList();
            j.changed(HelperJournal.Kind.ADDED, fresh.size(), tr("{0} to {1}: added {2}", leg.from().name(),
                leg.to().name(), fresh.isEmpty() ? tr("no new ways, only another order") : names(fresh)),
                HelperJournal.BY_MAPPER);
        }
        noteRemoved(before.stream().filter(way -> !after.contains(way)).distinct().toList(), HelperJournal.BY_MAPPER);
        if (!before.equals(after)) {
            j.reasoned(HelperJournal.Kind.DECISION, () -> tr("The member list was rebuilt: the stops and other "
                + "members first, in the order they had, then the ways in the order they are driven"));
        }
    }

    private void listInEditor(List<RelationMember> updated) {
        memberTableModel.remove(IntStream.range(0, memberTableModel.getRowCount()).toArray());
        memberTableModel.addMembersAtEnd(updated.stream().map(RelationMember::getMember).collect(Collectors.toList()));
        for (int i = 0; i < updated.size(); i++) {
            memberTableModel.setValue(i, updated.get(i));
        }
    }

    /** Puts {@code updated} in the editor's member list, and starts the walk over from the first member. */
    private void applyMembers(List<RelationMember> updated) {
        listInEditor(updated);
        members = new ArrayList<>(updated);
        waysAlreadyPresent.clear();
        getListOfAllWays();
        currentIndex = 0;
    }

    /**
     * Asks to split the parts of a roundabout where the route would leave or join them in the middle, and splits them.
     * Every route that has such a part gets the new parts next to it (what splitting a way does for its relations).
     *
     * @return whether the roundabout was split
     */
    boolean splitRoundabouts(List<StopLegConnector.Cut> cuts) {
        Map<Way, List<Way>> parts = MendRelationWayOps.splitRoundabouts(relation, cuts,
            PublicTransportMendRelationAction::names);
        if (parts == null) {
            return false; // the mapper declined
        }
        remapStopWays(parts);
        syncMembersWithEditor();
        return !parts.isEmpty();
    }

    /**
     * After ways were split: a stop the mapper chose a split way for is served by the part that lies at the stop, not
     * by the original way, which may be left with the part that has no stop. A stop that was chosen to have no way
     * keeps that.
     *
     * @param parts the parts that each split way resulted in, the original way among them
     */
    void remapStopWays(Map<Way, List<Way>> parts) {
        for (Map.Entry<OsmPrimitive, Way> e : stopWays().entrySet()) {
            List<Way> options = e.getValue() == null ? null : parts.get(e.getValue());
            LatLon at = StopLegConnector.position(e.getKey());
            if (options == null || at == null) {
                continue;
            }
            Way best = options.get(0);
            double bestDistance = Double.MAX_VALUE;
            for (Way part : options) {
                double d = e.getKey() instanceof Node n && part.containsNode(n) ? 0 : StopWayFinder.distanceMetres(at, part);
                if (d < bestDistance) {
                    bestDistance = d;
                    best = part;
                }
            }
            e.setValue(best);
        }
    }

    /**
     * Offers to split the way at an index if it has a turning loop at its end: in one piece, the walk cannot go back
     * over it. The route, and every other one with that way, gets the parts in the order in which they are driven.
     */
    private void splitTurningLoop(int index) {
        Way way = members.get(index).getWay();
        TurningLoop loop = TurningLoop.of(way).orElse(null);
        // further down the list the parts of the first time would change the index
        if (loop == null || members.subList(0, index).stream().anyMatch(m -> m.refersTo(way)) || !loopsAsked.add(way)
                || !askSplitLoop(loop)) {
            return;
        }
        save();
        Command split = loop.split();
        if (split == null) {
            return;
        }
        Set<OsmPrimitive> before = new HashSet<>(way.getDataSet().getWays());
        UndoRedoHandler.getInstance().add(split);
        reloadEditor();
        syncMembersWithEditor();
        List<Way> parts = Stream.concat(Stream.of(way), way.getDataSet().getWays().stream().filter(w -> !before.contains(w)))
            .toList();
        remapStopWays(Map.of(way, parts));
        if (mendedWays.contains(way)) {
            mendedWays.addAll(parts);
        }
        currentIndex = index;
        if (!loop.join().equals(currentNode)) {
            // the route starts in the loop, or it is not known yet how it goes over the road
            currentNode = null;
        }
    }

    /** Shows a way with a turning loop and asks whether to split it. */
    boolean askSplitLoop(TurningLoop loop) {
        loop.way().getDataSet().setSelected(loop.way());
        AutoScaleAction.zoomTo(List.of(loop.way()));
        int routes = loop.routes().size();
        String message = tr("{0} has a turning loop at its end, and both are one way.\n"
            + "Split it into the road and two halves of the loop? Then the route can go up the road, around the loop\n"
            + "and back over the road.", names(List.of(loop.way())))
            + "\n" + trn("{0} route has this way: it gets the parts in the order in which they are driven.",
                "{0} routes have this way: they get the parts in the order in which they are driven.", routes, routes)
            + loop.stopWithoutPosition().map(stop -> "\n" + tr("The loop is split at the stop {0}, which gets a stop_position.",
                stop.getDisplayName(DefaultNameFormatter.getInstance()))).orElse("");
        return DialogUtils.showYesNoQuestion(MainApplication.getMainFrame(), tr("Split a turning loop"), message);
    }

    /**
     * After a split the relation editor may have reloaded its member table, as the split changed the relation: the
     * helper's list follows it, so the walk and the plans use the same members as the editor lists.
     */
    void syncMembersWithEditor() {
        if (memberTableModel == null || members == null || inStepWithEditor()) {
            return;
        }
        RelationMember current = currentIndex >= 0 && currentIndex < members.size() ? members.get(currentIndex) : null;
        List<RelationMember> now = editorMembers();
        members = now;
        waysAlreadyPresent.clear();
        getListOfAllWays();
        int at = current == null ? -1 : IntStream.range(0, now.size())
            .filter(i -> now.get(i).getMember() == current.getMember()).findFirst().orElse(-1);
        currentIndex = at >= 0 ? at : Math.min(currentIndex, Math.max(0, now.size() - 1));
    }

    /**
     * Shows on the map the ways that connect the stops of a stretch, next to those the route has there now, and asks
     * which it takes.
     *
     * @param answer gets how many units of the stretch to take, from its start; 0 to leave the route as it is there,
     *        -1 to ask about no more stretches
     */
    void askStretch(LegStretch stretch, int number, int count, IntConsumer answer) {
        removeTemporarylayers();
        int all = stretch.units().size();
        List<Integer> sizes = all > 1 ? List.of(all, 1, 0) : List.of(1, 0);
        StopLegConnector.LegPlan whole = stretch.shown(all);
        showInEditor(memberIndex(whole.from().stop()));
        List<List<Way>> paths = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int size : sizes) {
            StopLegConnector.LegPlan leg = size == 0 ? whole : stretch.shown(size);
            List<Way> ways = size == 0 ? whole.replaced() : leg.ways();
            boolean gap = size == 0 && ways.isEmpty();
            paths.add(gap ? List.of(leg.from().way()) : withStopWays(leg, ways));
            String length = trn("{0} way, {1}", "{0} ways, {1}", ways.size(), ways.size(),
                SystemOfMeasurement.getSystemOfMeasurement().getDistText(ways.stream().mapToDouble(Way::getLength).sum()));
            labels.add(size == 0 ? gap ? tr("Leave it as it is") : tr("This route now: {0}", length)
                : tr("Up to {0}: {1}", leg.to().name(), length) + (leg.followsGpx() ? " " + tr("\u2713 GPX") : "")
                    + (leg.learnedFrom() == 0 ? "" : " \u00b7 " + tr("as {0}", learnedRouteName(leg))));
        }
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        KeyListener[] holder = new KeyListener[1];
        List<ChoiceOption> rest = number == count ? List.of() : List.of(new ChoiceOption(numeric ? '9' : 'X',
            tr("Leave the rest as it is"), null, () -> answer.accept(-1)));
        SolutionComparison shown = SolutionComparison.show(relation,
            tr("From {0} to {1}: which way does this route go? ({2} of {3})",
                whole.from().name(), whole.to().name(), number, count),
            paths, labels, rest, new ChoiceOption('\u238B', tr("Cancel"), null, () -> onEscapeKeyPressed(holder[0])),
            journal(), chosen -> answer.accept(sizes.get(chosen)));
        holder[0] = shown.keys();
        choiceKeys = shown.keys();
        temporaryLayer = shown.layer();
    }

    /** An answer to the proposal to remove a stretch of ways. */
    enum RemovalAnswer {
        REMOVE, KEEP, KEEP_REST
    }

    /** Shows a stretch of the route that no leg uses in brown on the map, and asks whether to remove it. */
    void askRemoval(SpareStretch stretch, int number, int count, Consumer<RemovalAnswer> then) {
        Consumer<RemovalAnswer> answer = chosen -> {
            GuidedZoom.cancel();
            then.accept(chosen);
        };
        removeTemporarylayers();
        List<Way> ways = stretch.ways();
        showInEditor(memberIndex(ways.get(0)));
        if (relation.getDataSet() != null) {
            relation.getDataSet().clearSelection(); // its colour would hide the brown
        }
        if (GuidedZoom.enabled()) {
            GuidedZoom.start(new ArrayList<>(ways), 1); // the ways, and one step out to see where they lie
        } else {
            AutoScaleAction.zoomTo(new ArrayList<>(ways));
        }
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        char remove = numeric ? '1' : 'A';
        String length = SystemOfMeasurement.getSystemOfMeasurement()
            .getDistText(ways.stream().mapToDouble(Way::getLength).sum());
        List<ChoiceOption> choices = List.of(
            new ChoiceOption(remove, trn("Remove {0} way, {1}", "Remove {0} ways, {1}", ways.size(), ways.size(), length),
                ColorPalette.BROWN, () -> answer.accept(RemovalAnswer.REMOVE)),
            new ChoiceOption(numeric ? '2' : 'B', trn("Keep it", "Keep them", ways.size()), null,
                () -> answer.accept(RemovalAnswer.KEEP)));
        KeyListener[] holder = new KeyListener[1];
        List<ChoiceOption> others = new ArrayList<>();
        if (number < count) {
            others.add(new ChoiceOption(numeric ? '9' : 'X', tr("Keep the rest too"), null,
                () -> answer.accept(RemovalAnswer.KEEP_REST)));
        }
        others.add(new ChoiceOption('\u238B', tr("Cancel"), null, () -> {
            GuidedZoom.cancel();
            onEscapeKeyPressed(holder[0]);
        }));
        String question = trn("This way of the route is on no leg between the stops. Remove it?",
            "These {0} ways of the route are on no leg between the stops. Remove them?", ways.size(), ways.size());
        if (gpxGuide != null) {
            question = tr("{0} {1}% is on the GPX track.", question, Math.round(100 * gpxGuide.followShare(ways)));
        }
        if (count > 1) {
            question = tr("{0} ({1} of {2})", question, number, count);
        }
        SolutionComparison shown = SolutionComparison.open(MendRelationOverlay.removeLayer(new ProposalLines.OnRoad(remove,
            ColorPalette.BROWN, ways.stream().map(Way::getNodes).toList()), () -> null, CURRENT_WAY_COLOR));
        shown.ask(question, choices, others, journal());
        holder[0] = shown.keys();
        choiceKeys = shown.keys();
        temporaryLayer = shown.layer();
    }

    /** A way of which less than this share lies on the track is certainly not travelled. */
    private static final double OFF_TRACK_SHARE = 0.5;
    /** Shorter stretches than this are left alone: they are differences in drawing, not another route. */
    private static final double MIN_OFF_TRACK_METRES = 50;
    /** A way with less than this share on the track goes however short it is. */
    private static final double ENTIRELY_OFF_SHARE = 0.1;
    /** Longest run of on-track ways within an off-track stretch that is replaced along with it. */
    private static final double MAX_ISLAND_METRES = 300;
    /** How far from a stop the road it is served from can be. */
    private static final double STOP_ROAD_METRES = 35;

    /**
     * Removes the stretches of member ways that leave the GPX track, and adds the ways next to the stops that no
     * member passes. Where a connected path along the track replaces a stretch, it is filled in without asking;
     * otherwise the ways next to the stops in between are added and the helper asks about what is still open.
     */
    void alignMembersWithTrack() {
        autoFillAfter.clear();
        if (gpxGuide == null) {
            return;
        }
        journal().batch(tr("Brought the members in line with the GPX track {0}", gpxGuide.track().name()));
        try {
            alignWithTrack();
        } finally {
            because(null);
            journal().endBatch();
        }
    }

    private void alignWithTrack() {
        int reversed = turnBackwardRunsAround();
        List<Integer> route = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            if (isRouteWayMember(members.get(i)) && members.get(i).getWay().isUsable()) {
                route.add(i);
            }
        }
        double[] share = route.stream()
                .mapToDouble(i -> gpxGuide.followShare(Collections.singletonList(members.get(i).getWay()))).toArray();
        List<double[]> pathFilled = new ArrayList<>();
        int removed = 0;
        // from the end, so that the member indices still to be handled stay the same
        for (int last = route.size() - 1; last >= 0; last--) {
            if (!(share[last] < GpxGuide.PATH_FOLLOW_SHARE)) {
                continue;
            }
            int first = last;
            double island = 0;
            // a few ways on the track in the middle of another route (where that crosses it) do not end the stretch
            for (int k = last - 1; k >= 0 && island <= MAX_ISLAND_METRES; k--) {
                if (share[k] < GpxGuide.PATH_FOLLOW_SHARE) {
                    first = k;
                    island = 0;
                } else {
                    island += members.get(route.get(k)).getWay().getLength();
                }
            }
            double offTrack = 0;
            boolean entirelyOff = false;
            for (int k = first; k <= last; k++) {
                if (share[k] < OFF_TRACK_SHARE) {
                    offTrack += members.get(route.get(k)).getWay().getLength();
                }
                entirelyOff |= share[k] < ENTIRELY_OFF_SHARE;
            }
            if (entirelyOff || offTrack >= MIN_OFF_TRACK_METRES) {
                if (first > 0 && last + 1 < route.size()) {
                    removed += replaceStretch(route.get(first - 1), route.subList(first, last + 1),
                            route.get(last + 1), pathFilled);
                } else {
                    // at an end of the route there is nothing to connect: only what is clearly off the track goes
                    for (int k = last; k >= first; k--) {
                        if (share[k] < OFF_TRACK_SHARE) {
                            int percent = (int) Math.round(share[k] * 100);
                            noteRemoved(Collections.singletonList(members.get(route.get(k)).getWay()),
                                () -> tr("at an end of the route, and only {0}% of it lies on the GPX track", percent));
                            removeMember(route.get(k));
                            removed++;
                        }
                    }
                }
            }
            last = first;
        }
        int added = addStopWays(pathFilled);
        if (reversed > 0 || removed > 0 || added > 0) {
            save();
            if (journal().verbosity() == HelperJournal.Verbosity.OFF) {
                new Notification(trn("GPX track: put {0} way in the order it is driven.",
                        "GPX track: put {0} ways in the order they are driven.", reversed, reversed)
                        + " " + trn("Removed {0} way that leaves the track.", "Removed {0} ways that leave the track.",
                            removed, removed)
                        + " " + trn("Added {0} way next to stops.", "Added {0} ways next to stops.", added, added))
                        .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            }
        }
    }

    private void removeMember(int index) {
        waysAlreadyPresent.remove(members.get(index).getWay());
        memberTableModel.remove(index);
        members.remove(index);
    }

    /**
     * Replaces a stretch of member ways of the route with a connected path along the track.
     *
     * @param pathFilled gets the stretch of track (from and to, in metres) that a connected path will cover
     * @return how many member ways were removed
     */
    private int replaceStretch(int before, List<Integer> stretch, int after, List<double[]> pathFilled) {
        Way from = members.get(before).getWay();
        Way to = members.get(after).getWay();
        double fromProgress = progressOf(from);
        double toProgress = progressOf(to);
        List<Way> leaving = stretch.stream().map(i -> members.get(i).getWay()).collect(Collectors.toList());
        noteRemoved(leaving, () -> tr("they leave the GPX track between {0} and {1}: {2}% of this stretch lies on it",
            names(Collections.singletonList(from)), names(Collections.singletonList(to)),
            (int) Math.round(gpxGuide.followShare(leaving) * 100)));
        for (int k = stretch.size() - 1; k >= 0; k--) {
            removeMember(stretch.get(k));
        }
        waysAlreadyPresent.clear();
        getListOfAllWays();
        int index = currentIndex;
        Way reach = wayToReachAfterGap;
        currentIndex = before;
        wayToReachAfterGap = to;
        boolean connected = fromProgress < toProgress && Stream.of(from.firstNode(), from.lastNode())
                .anyMatch(exit -> !findGpxPath(from, exit, to).isEmpty());
        currentIndex = index;
        wayToReachAfterGap = reach;
        if (connected) {
            autoFillAfter.add(from);
            pathFilled.add(new double[] {fromProgress, toProgress});
            journal().reasoned(HelperJournal.Kind.DECISION, () -> tr("The loaded roads connect {0} and {1} along the "
                + "track, so that gap will be filled without asking", names(Collections.singletonList(from)),
                names(Collections.singletonList(to))));
        } else {
            List<Way> anchors = stopWaysBetween(fromProgress, toProgress);
            anchors.removeIf(waysAlreadyPresent::containsKey);
            because(() -> tr("no connected path along the track was found there; these are the roads at the stops "
                + "in between, and the helper will ask about the rest"));
            addNewWays(anchors, before);
            because(null);
        }
        return stretch.size();
    }

    private static final double SAME_PLACE_METRES = 30;
    /** A run of members has to go back along the track at least this far to be taken as listed backwards. */
    private static final double MIN_BACKWARD_RUN_METRES = 200;

    /**
     * Turns around stretches of member ways that are connected, lie on the track and are listed against the
     * direction it is driven in.
     *
     * @return how many ways changed places
     */
    private int turnBackwardRunsAround() {
        int turned = 0;
        int first = 0;
        while (first < members.size()) {
            int last = first;
            while (last + 1 < members.size() && continuesBackward(last, last + 1)) {
                last++;
            }
            if (last > first && progressOf(members.get(first).getWay()) - progressOf(members.get(last).getWay())
                    >= MIN_BACKWARD_RUN_METRES && !isDrivenAsListed(first, last)) {
                double back = progressOf(members.get(first).getWay()) - progressOf(members.get(last).getWay());
                List<Way> ways = new ArrayList<>();
                for (int i = last; i >= first; i--) {
                    ways.add(members.get(i).getWay());
                    memberTableModel.remove(i);
                    members.remove(i);
                }
                List<RelationMember> inOrder = ways.stream().map(way -> new RelationMember("", way))
                        .collect(Collectors.toList());
                journal().changed(HelperJournal.Kind.REORDERED, ways.size(), tr("Turned around the order of {0}",
                    names(ways)), () -> tr("these connected ways were listed against the direction the track is "
                    + "driven in, going back {0} m along it; their roles were cleared", Math.round(back)));
                memberTableModel.addMembersAfterIdx(ways, first - 1);
                members.addAll(first, inOrder);
                turned += ways.size();
            }
            first = last + 1;
        }
        return turned;
    }

    /**
     * Returns whether the track drives the ways one after the other in the order they are listed. On a road that it
     * drives in both directions the nearest place on the track can be the one of the other direction, so that the
     * way back looks as if it was listed backwards.
     */
    private boolean isDrivenAsListed(int first, int last) {
        for (double start : passesOf(members.get(first).getWay())) {
            double at = start;
            double toNext = 0;
            boolean follows = true;
            for (int i = first + 1; i <= last && follows; i++) {
                Way way = members.get(i).getWay();
                toNext += (members.get(i - 1).getWay().getLength() + way.getLength()) / 2;
                List<Double> passes = passesOf(way);
                if (passes.isEmpty()) {
                    continue; // its middle is not on the track; the ways around it tell
                }
                double from = at - SAME_PLACE_METRES;
                // not a later round of the track: from one way to the next it is about as far as over the road
                double to = at + toNext * 1.5 + 100;
                Double next = passes.stream().filter(p -> p >= from && p <= to).findFirst().orElse(null);
                follows = next != null;
                at = follows ? Math.max(at, next) : at;
                toNext = 0;
            }
            if (follows) {
                return true;
            }
        }
        return false;
    }

    /** Returns the places on the track where it passes the middle of the way. */
    private List<Double> passesOf(Way way) {
        return gpxGuide.track().passesMetres(way.getNode(way.getNodesCount() / 2).getCoor(),
            GpxGuide.FOLLOW_THRESHOLD_METRES);
    }

    private boolean isOnTrack(int index) {
        RelationMember member = members.get(index);
        return isRouteWayMember(member) && member.getWay().isUsable()
                && gpxGuide.followsPath(Collections.singletonList(member.getWay()));
    }

    private boolean continuesBackward(int index, int next) {
        if (!isOnTrack(index) || !isOnTrack(next)) {
            return false;
        }
        Way way = members.get(index).getWay();
        Way following = members.get(next).getWay();
        // two ways at the same point of the track (the halves of a roundabout, say) do not end the run
        return way.getNodes().stream().anyMatch(following::containsNode)
                && progressOf(following) <= progressOf(way) + SAME_PLACE_METRES;
    }

    private double progressOf(Way way) {
        return gpxGuide.track().progressMetres(way.getNode(way.getNodesCount() / 2).getCoor());
    }

    /** The positions of all the stops of the relation, in the order of its members. */
    private List<LatLon> stopPositions() {
        List<LatLon> positions = new ArrayList<>();
        for (RelationMember member : members) {
            OsmPrimitive stop = member.getMember();
            if (!(PTStop.isPTStop(member) || member.hasRole("platform", "platform_entry_only", "platform_exit_only",
                    "stop", "stop_entry_only", "stop_exit_only")) || stop == null || !stop.isUsable()) {
                continue;
            }
            if (stop instanceof Node node && node.isLatLonKnown()) {
                positions.add(node.getCoor());
            } else if (stop.getBBox().isValid()) {
                positions.add(new LatLon(stop.getBBox().getCenter().lat(), stop.getBBox().getCenter().lon()));
            }
        }
        return positions;
    }

    /** The road on the track next to the stop, or null. */
    private Way roadAtStop(LatLon stop) {
        double lat = STOP_ROAD_METRES / 111_000;
        double lon = lat / Math.max(0.1, Math.cos(Math.toRadians(stop.lat())));
        BBox box = new BBox(stop.lon() - lon, stop.lat() - lat, stop.lon() + lon, stop.lat() + lat);
        Way best = null;
        double bestDistance = STOP_ROAD_METRES;
        for (Way way : relation.getDataSet().searchWays(box)) {
            if (!GpxPathFinder.isGpxRoad(relation, way) || way.isClosed() || !gpxGuide.followsPath(Collections.singletonList(way))) {
                continue;
            }
            double distance = distanceToWay(stop, way);
            if (distance < bestDistance) {
                best = way;
                bestDistance = distance;
            }
        }
        return best;
    }

    private List<Way> stopWaysBetween(double from, double to) {
        return stopPositions().stream()
                .filter(stop -> {
                    double progress = gpxGuide.track().progressMetres(stop);
                    return progress > from && progress < to;
                })
                .sorted(Comparator.comparingDouble(stop -> gpxGuide.track().progressMetres(stop)))
                .map(this::roadAtStop)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * Adds the road next to every stop that no member way passes, between the two members that the track passes
     * before and after it.
     *
     * @return how many ways were added
     */
    private int addStopWays(List<double[]> pathFilled) {
        int added = 0;
        for (LatLon stop : stopPositions()) {
            double progress = gpxGuide.track().progressMetres(stop);
            if (gpxGuide.track().distanceMetres(stop) > STOP_ROAD_METRES
                    || pathFilled.stream().anyMatch(range -> progress >= range[0] && progress <= range[1])
                    || members.stream().filter(PublicTransportMendRelationAction::isRouteWayMember)
                        .anyMatch(member -> member.getWay().isUsable()
                                && distanceToWay(stop, member.getWay()) <= STOP_ROAD_METRES)) {
                continue;
            }
            Way road = roadAtStop(stop);
            if (road == null || waysAlreadyPresent.containsKey(road)) {
                continue;
            }
            double roadProgress = progressOf(road);
            int previous = -1;
            for (int i = 0; i < members.size(); i++) {
                if (!isRouteWayMember(members.get(i))) {
                    continue;
                }
                if (previous >= 0 && progressOf(members.get(previous).getWay()) < roadProgress
                        && progressOf(members.get(i).getWay()) > roadProgress) {
                    because(() -> tr("a stop of the route is next to this road, the track follows it, and no way of "
                        + "the route passed that stop"));
                    addNewWays(Collections.singletonList(road), previous);
                    because(null);
                    added++;
                    break;
                }
                previous = i;
            }
        }
        return added;
    }

    /** Returns whether these are two ways between the same two nodes, such as the two halves of a loop. */
    static boolean isTwinOf(Way way, Way other) {
        return way != null && other != null && !way.equals(other) && !way.isClosed() && !other.isClosed()
            && WayUtils.findNumberOfCommonFirstLastNodes(way, other) == 2;
    }

    /**
     * Returns the node at which a route goes from a way to its twin ({@link #isTwinOf}).
     *
     * @param way the way
     * @param next its twin
     * @param exit the end at which the route leaves the first way, or null if that is not known
     * @return that end, or else the one that follows from the oneway direction of the ways; null if both are possible
     */
    private static Node entryBetweenTwins(Way way, Way next, Node exit) {
        if (exit != null && way.isFirstLastNode(exit)) {
            return exit;
        }
        int direction = RouteUtils.isOnewayForPublicTransport(way);
        if (direction != 0) {
            return direction > 0 ? way.lastNode() : way.firstNode();
        }
        direction = RouteUtils.isOnewayForPublicTransport(next);
        return direction == 0 ? null : direction > 0 ? next.firstNode() : next.lastNode();
    }

    static Node inferExitNodeFromPrevious(List<RelationMember> members, int index, Way way) {
        if (way == null || way.isClosed() || members == null || index <= 0 || index >= members.size()) {
            return null;
        }
        for (int prevIdx = index - 1; prevIdx >= 0; prevIdx--) {
            RelationMember prevMember = members.get(prevIdx);
            if (!isRouteWayMember(prevMember)) {
                continue;
            }
            Way prev = prevMember.getWay();
            if (isTwinOf(way, prev)) {
                Node entry = entryBetweenTwins(prev, way, inferExitNodeFromPrevious(members, prevIdx, prev));
                return entry == null ? null : WayUtils.getOtherNode(way, entry);
            }
            if (prev == null || WayUtils.findNumberOfCommonFirstLastNodes(way, prev) != 1) {
                return null;
            }
            Node common = WayUtils.findCommonFirstLastNode(way, prev, null).orElse(null);
            if (common == null) {
                return null;
            }
            return way.firstNode().equals(common) ? way.lastNode() : way.firstNode();
        }
        return null;
    }

    void callNextWay(int i) {
        turnOffer = null;
        Logging.debug("callNextWay(" + i + ")");
        showInEditor(i);
        downloadCounter++;
        journal().closeBatches();
        int thisWalk = walk;
        if (pastPart(i)) {
            endOfPart();
            return;
        }
        if (i < members.size() && isRouteWayMember(members.get(i))) {
            splitTurningLoop(i);
            Way way = members.get(i).getWay();
            if (currentNode == null) {
                Node inferred = inferExitNodeFromPrevious(members, i, way);
                if (inferred != null) {
                    currentNode = inferred;
                    noLinkToPreviousWay = false;
                } else {
                    noLinkToPreviousWay = true;
                }
            }

            // find the next index in members which is a way
            int j = getNextWayIndex(i);
            if (j >= members.size()) {
                turnForLastStop(i, this::deleteExtraWays);
                return;
            }

            this.wayToReachAfterGap = members.get(j).getWay();

            RelationMember lastStop = lastStopReached(i, j);
            if (lastStop != null) {
                List<Way> left = StopLegConnector.routeWays(members.subList(j, members.size()));
                turnForLastStop(i, () -> finish(tr("it reached the last stop, {0}. Further down the list, not connected "
                    + "to it: {1}", stopName(lastStop), names(left))));
                return;
            }

            // the white and the grey way meet at a node inside one of them: split there instead of searching
            if (joinAtSharedNode(i, j)) {
                way = members.get(i).getWay();
                j = getNextWayIndex(i);
                if (j >= members.size()) {
                    turnForLastStop(i, this::deleteExtraWays);
                    return;
                }
                this.wayToReachAfterGap = members.get(j).getWay();
            }

            // if some ways are invalid then remove them
            Node node = checkValidityOfWays(way, j);

            // if nextIndex was set as true in checkValidity method then don't move forward
            if (abort || nextIndex) {
                nextIndex = false;
                return;
            } else {
                nextIndex = true;
            }

            if (noLinkToPreviousWay) {
                if (node == null) {
                    // not connected in both ways
                    currentWay = way;
                    nextIndex = false;
                    int dir = RouteUtils.isOnewayForPublicTransport(way);
                    if (dir != 0) {
                        currentNode = dir > 0 ? way.lastNode() : way.firstNode();
                        noLinkToPreviousWay = false;
                        findNextWayBeforeDownload(way, currentNode);
                    } else {
                        findNextWayBeforeDownload(way, way.firstNode(), way.lastNode());
                    }
                } else {
                    noLinkToPreviousWay = false;
                    currentNode = getOtherNode(wayToReachAfterGap, node);
                    previousWay = way;
                    nextIndex = false;
                    downloadAreaAroundWay(way);
                }
            } else {
                if (node == null) {
                    currentWay = way;
                    nextIndex = false;
                    findNextWayBeforeDownload(way, currentNode);
                } else if (wayToReachAfterGap.lastNode().equals(node)) {
                    currentNode = wayToReachAfterGap.firstNode();
                    previousWay = way;
                    nextIndex = false;
                    downloadAreaAroundWay(way);
                } else {
                    currentNode = wayToReachAfterGap.lastNode();
                    previousWay = way;
                    nextIndex = false;
                    downloadAreaAroundWay(way);
                }
            }
        }

        if (abort || walk != thisWalk)
            return;

        // for members which are not way
        if (i >= members.size() - 1) {
            deleteExtraWays();
        } else if (nextIndex) {
            callNextWay(++currentIndex);
        }
    }

    /**
     * Members further down the list that could be moved up to right after the white way.
     *
     * @param first index of the first member to move
     * @param last index of the last member to move
     * @param ways the ways of those members
     * @param evidence why the move is right, for the mapper
     */
    record PullUp(int first, int last, List<Way> ways, String evidence) {
    }

    /** The move offered as a choice at the current gap, or null. */
    private PullUp pullUpOffer;

    /**
     * When the white way (member {@code index}) shares no node with the next way member, but a way further down the
     * member list does, that way could be moved up to right after the white way, together with the ways listed after
     * it that are joined to it end to end. That is what sorting the members below the white way does by hand: the
     * route often has the right ways, only not in the order they are driven.
     *
     * <p>The move is only worth offering when something shows that it is right:
     * <ul>
     * <li>with a GPX track: the ways follow the track, and lie on it after the white way and before the next member;
     * <li>without one: the stops are then served more in the order they are listed, or just as much while the moved
     * ways join the next member end to end, so that the gap is closed altogether.
     * </ul>
     * Nothing is found either when ways further down touch the white way at different nodes.
     *
     * @param index the white way
     * @param nextIndex the next way member
     * @return what to move, or null
     */
    PullUp findPullUp(int index, int nextIndex) {
        if (index < 0 || nextIndex >= members.size() || !isRouteWayMember(members.get(index))
                || !isRouteWayMember(members.get(nextIndex))) {
            return null;
        }
        Way white = members.get(index).getWay();
        Way grey = members.get(nextIndex).getWay();
        if (!white.isUsable() || white.getNodes().stream().anyMatch(grey::containsNode)) {
            return null;
        }
        // where the route leaves the white way: its other end than the one the previous member joins, if that is known
        Node entry = connectionToPreviousMember(index);
        Node exit = entry != null && white.isFirstLastNode(entry) && !white.isClosed() ? getOtherNode(white, entry) : null;
        int found = -1;
        Node at = null;
        for (int k = nextIndex + 1; k < members.size(); k++) {
            if (!isRouteWayMember(members.get(k))) {
                continue;
            }
            Way way = members.get(k).getWay();
            if (way == white || !way.isUsable()) {
                continue;
            }
            Node shared = exit != null ? (way.containsNode(exit) ? exit : null)
                : white.getNodes().stream().filter(n -> !n.equals(entry) && way.containsNode(n)).findFirst().orElse(null);
            if (shared == null) {
                continue;
            }
            if (found >= 0 && !shared.equals(at)) {
                // two ways further down touch the white way at different nodes: no telling which one comes first
                journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("Ways further down the member list touch "
                    + "{0} at different nodes: moving one of them up is not offered, as it is not clear which",
                    names(Collections.singletonList(white))));
                return null;
            }
            if (found < 0) {
                found = k;
                at = shared;
            }
        }
        if (found < 0) {
            return null;
        }
        int last = found;
        while (last + 1 < members.size() && isRouteWayMember(members.get(last + 1))
                && WayUtils.findNumberOfCommonFirstLastNodes(members.get(last).getWay(), members.get(last + 1).getWay()) == 1) {
            last++;
        }
        List<Way> ways = members.subList(found, last + 1).stream().map(RelationMember::getWay).collect(Collectors.toList());
        String evidence = pullUpEvidence(index, found, last, white, grey, ways);
        if (evidence == null) {
            int member = found + 1;
            journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("{0} (member {1}) touches {2}, but moving it up is "
                + "not offered — {3}", names(ways), member, names(Collections.singletonList(white)), gpxGuide != null
                    ? tr("on the GPX track it does not come between {0} and the member after it",
                        names(Collections.singletonList(white)))
                    : tr("the stops would not be served more in the order they are listed, and it does not join the "
                        + "member after {0}", names(Collections.singletonList(white)))));
            return null;
        }
        return new PullUp(found, last, ways, evidence);
    }

    /** Returns what shows that moving members {@code first} to {@code last} up to after {@code index} is right, or null. */
    private String pullUpEvidence(int index, int first, int last, Way white, Way grey, List<Way> ways) {
        if (gpxGuide != null) {
            double start = progressOf(ways.get(0));
            boolean between = gpxGuide.followsPath(ways) && start >= progressOf(white) - SAME_PLACE_METRES
                && (!gpxGuide.followsPath(Collections.singletonList(grey)) || start <= progressOf(grey) + SAME_PLACE_METRES);
            return between ? tr("the GPX track passes them right after {0}", names(Collections.singletonList(white))) : null;
        }
        List<Way> before = StopLegConnector.routeWays(members);
        List<RelationMember> moved = new ArrayList<>(members);
        List<RelationMember> run = new ArrayList<>(moved.subList(first, last + 1));
        moved.subList(first, last + 1).clear();
        moved.addAll(index + 1, run);
        List<Way> after = StopLegConnector.routeWays(moved);
        int faultsBefore = stopOrderFaults(before);
        int faultsAfter = stopOrderFaults(after);
        if (faultsAfter < faultsBefore) {
            return faultsAfter == 0 ? tr("the stops are then served in the order they are listed")
                : tr("the stops are then served more in the order they are listed");
        }
        boolean closes = WayUtils.findNumberOfCommonFirstLastNodes(ways.get(ways.size() - 1), grey) == 1;
        return faultsAfter == faultsBefore && closes
            ? tr("they join both {0} and the member after it, so the gap is closed", names(Collections.singletonList(white)))
            : null;
    }

    /**
     * Counts how often a stop is served before the stop listed ahead of it.
     *
     * @param ways the ways of the route in some order
     * @return how often a stop is served before the stop listed ahead of it: each stop counts where the way nearest
     * to it comes, and stops with no way within {@link #STOP_ROAD_METRES} do not count
     */
    int stopOrderFaults(List<Way> ways) {
        int faults = 0;
        int previous = -1;
        for (LatLon stop : stopPositions()) {
            int position = -1;
            double nearest = STOP_ROAD_METRES;
            for (int k = 0; k < ways.size(); k++) {
                double distance = ways.get(k).isUsable() ? distanceToWay(stop, ways.get(k)) : Double.MAX_VALUE;
                if (distance < nearest) {
                    nearest = distance;
                    position = k;
                }
            }
            if (position < 0) {
                continue;
            }
            if (position < previous) {
                faults++;
            }
            previous = position;
        }
        return faults;
    }

    /** Moves the members of {@code move} up to right after member {@code index}, keeping their roles. */
    void applyPullUp(int index, PullUp move) {
        Way white = members.get(index).getWay();
        List<RelationMember> run = new ArrayList<>(members.subList(move.first(), move.last() + 1));
        int from = move.first() + 1;
        journal().changed(HelperJournal.Kind.REORDERED, run.size(), trn("Moved {1} up from member {2}, to right after {3}",
            "Moved {0} ways ({1}) up from member {2}, to right after {3}", run.size(), run.size(), names(move.ways()),
            from, names(Collections.singletonList(white))), HelperJournal.BY_MAPPER);
        memberTableModel.remove(IntStream.rangeClosed(move.first(), move.last()).toArray());
        memberTableModel.addMembersAfterIdx(move.ways(), index);
        for (int k = 0; k < run.size(); k++) {
            memberTableModel.setValue(index + 1 + k, run.get(k));
            members.remove(move.first());
        }
        members.addAll(index + 1, run);
        save();
    }

    Node checkValidityOfWays(Way way, int nextWayIndex) {
        boolean nextWayDelete = false;
        Node node = null;
        nextIndex = false;
        notice = null;

        final NodePair commonEndNodes = WayUtils.findCommonFirstLastNodes(wayToReachAfterGap, way);
        if (commonEndNodes.getA() == null || commonEndNodes.getB() == null) {
            if (commonEndNodes.getA() == null) {
                // ways don't touch on end node of first way
                if (commonEndNodes.getB() == null) {
                    // ways don't touch on an end node of either way. Sharing only interior nodes (a crossing)
                    // does not connect them for routing, so leave node null: both ways have to be split
                    // at the shared node, which the proposals below take care of.
                } else {
                    node = commonEndNodes.getB();
                }
            } else {
                // ways touch on end node of first way
                node = commonEndNodes.getA();
            }
        } else if (isTwinOf(way, wayToReachAfterGap)) {
            node = entryBetweenTwins(way, wayToReachAfterGap, noLinkToPreviousWay ? null : currentNode);
            if (node == null) {
                // the start of the route: the way after the twin tells which way round it goes
                int after = getNextWayIndex(nextWayIndex);
                node = after < members.size() && members.get(after).getWay().isFirstLastNode(commonEndNodes.getA())
                    ? commonEndNodes.getB() : commonEndNodes.getA();
            }
        } else if (wayToReachAfterGap.isClosed() && !WayUtils.isRoundabout(wayToReachAfterGap)
                && !wayToReachAfterGap.equals(way)) {
            // a loop that starts and ends where this way ends
            node = commonEndNodes.getA();
        }

        if (node != null && !noLinkToPreviousWay && !node.equals(currentNode) && way.isFirstLastNode(currentNode)
                && !way.isClosed() && RouteUtils.isOnewayForPublicTransport(way, relation) != 0) {
            // the next way is joined to the start of this oneway, which the route has left behind: that is a gap
            node = null;
        }

        // check if there is a restricted relation that doesn't allow both the ways together
        if (node != null && isRestricted(wayToReachAfterGap, way, node)) {
            nextWayDelete = true;
        }

        if (WayUtils.isNonSplitRoundAbout(way)) {
            nextWayDelete = false;
            for (Node n : way.getNodes()) {
                if (wayToReachAfterGap.firstNode().equals(n) || wayToReachAfterGap.lastNode().equals(n)) {
                    node = n;
                    currentNode = n;
                }
            }
        }

        if (WayUtils.isNonSplitRoundAbout(wayToReachAfterGap)) {
            nextWayDelete = false;
        }

        if (node != null && !checkOneWaySatisfiability(wayToReachAfterGap, node)) {
            nextWayDelete = true;
            notice = ONEWAY_CONFLICT;
        }

        if (nextWayDelete) {
            currentWay = way;
            nextIndex = true;
            removeWay(nextWayIndex, ONEWAY_CONFLICT.equals(notice) ? node : null);
            return null;
        }

        nextIndex = false;
        return node;
    }

    /**
     * Returns the last stop of the route if the white way is the one beside it and the ways that follow in the list
     * are only left over: they are not connected to the white way, and do not pass the last two stops. A route that
     * passes its last stop earlier on has not been at the stop before that one yet.
     *
     * @param i the index of the white way
     * @param j the index of the next way
     * @return the last stop, or null if the route goes on
     */
    private RelationMember lastStopReached(int i, int j) {
        Way white = members.get(i).getWay();
        List<Way> later = StopLegConnector.routeWays(members.subList(j, members.size()));
        if (partTo != null || relation.getDataSet() == null || white.isIncomplete()
                || later.stream().anyMatch(Way::isIncomplete)
                || members.get(j).getWay().getNodes().stream().anyMatch(white::containsNode)) {
            return null;
        }
        List<RelationMember> stops = members.stream().filter(RouteMembers::isStopOrPlatform).toList();
        RelationMember last = stops.isEmpty() ? null : stops.get(stops.size() - 1);
        RelationMember before = stops.stream().filter(m -> !m.getMember().equals(last.getMember()))
            .reduce((a, b) -> b).orElse(null);
        if (before == null || later.stream().anyMatch(way -> StopAdjacency.isNextTo(last.getMember(), way)
                || StopAdjacency.isNextTo(before.getMember(), way))
                || StopLegConnector.routeWays(members.subList(0, i + 1)).stream()
                    .noneMatch(way -> !way.isIncomplete() && StopAdjacency.isNextTo(before.getMember(), way))) {
            return null;
        }
        StopAdjacency.Result beside = StopAdjacency.of(last.getMember());
        return beside != null && beside.chosen().contains(white) ? last : null;
    }

    /**
     * The ways offered to turn around for the last stop.
     *
     * @param ways the ways
     * @param end what ends the run
     */
    private record TurnOffer(List<Way> ways, Runnable end) {
    }

    /** The ways to turn around for the last stop that are offered now, or null. */
    private TurnOffer turnOffer;
    /** Whether the roads around the last stop were downloaded to find a way to turn. */
    private boolean turnDownloaded;

    /**
     * Offers the ways to turn around when the route has come to its last stop on the other side of the road, and ends
     * the run if it does not have to turn, or no way to do so is loaded.
     *
     * @param i the index of the last way of the route
     * @param end what ends the run
     */
    private void turnForLastStop(int i, Runnable end) {
        LastStopTurn turn = abort || partTo != null || relation.getDataSet() == null ? null
            : LastStopTurn.of(relation, members, StopLegConnector.routeWays(members.subList(0, i + 1))).orElse(null);
        if (turn != null && turn.missing().isEmpty() && onFly && !turnDownloaded) {
            turnDownloaded = true;
            String label = tr("Roads around the last stop");
            noteDownload(label, 1, false, () -> tr("the route passes this stop on the other side of the road, and no way "
                + "to turn around is loaded"));
            downloadBounds(boxesAround(List.of(turn.position()), LastStopTurn.MAX_METRES / 2), label,
                () -> turnForLastStop(i, end));
            return;
        }
        if (turn == null || turn.missing().isEmpty()) {
            end.run();
            return;
        }
        currentIndex = i;
        currentWay = members.get(i).getWay();
        if (wayToReachAfterGap == null) {
            wayToReachAfterGap = currentWay; // a route of one way: going back along it asks for the next one
        }
        turnOffer = new TurnOffer(turn.missing(), end);
        journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("The last stop, {0}, is on the other side of the road: "
            + "the route has to turn around to get to it", turn.platform().getDisplayName(DefaultNameFormatter.getInstance())));
        displayFixVariantsWithOverlappingWays(List.of(turn.missing()));
    }

    /** Adds the ways to turn around for the last stop if the mapper chose them, and ends the run. */
    private void takeTurn(TurnOffer offer, boolean taken) {
        if (taken) {
            because(HelperJournal.BY_MAPPER);
            addNewWays(offer.ways(), currentIndex);
            because(null);
            mendedWays.add(currentWay);
            mendedWays.addAll(offer.ways());
            save();
        }
        offer.end().run();
    }

    void deleteExtraWays() {
        finish(partTo == null ? tr("it reached the end of the route")
            : tr("it reached {0}, the end of the part that was to be fixed", names(Collections.singletonList(partTo))));
    }

    /** Ends the run, and compares the route with the others that use its ways. */
    private void finish(String reason) {
        walk++;
        int[] ints = extraWaysToBeDeleted.stream().mapToInt(Integer::intValue).toArray();
        memberTableModel.remove(ints);
        if (!abort) {
            finishJournal(reason);
        }
        setEnable = true;
        setEnabled(true);
        halt = false;
        if (!abort) {
            OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
            Set<Way> repaired = new LinkedHashSet<>(mendedWays);
            mendedWays.clear();
            // the whole route is compared with the other routes, unless only a part of it was to be fixed
            Set<Way> compared = partTo == null ? new LinkedHashSet<>(StopLegConnector.routeWays(members)) : repaired;
            if (layer != null && layer.data == relation.getDataSet()) {
                HelperJournal log = journal();
                SwingUtilities.invokeLater(() -> new RelatedBusRouteChecks(layer, relation, repaired, compared, () -> {
                    if (!editorClosed) {
                        save();
                    }
                }, log).offer());
            }
        }
    }

    /**
     * Finds the run of ways, starting at the way entered against its oneway direction, that the route drives against the oneway direction.
     *
     * @param j the member index of a way the route enters, at {@code entry}, against its oneway direction
     * @return the member indices of that way and of the ways that follow it in the route without a gap and are
     * driven against their oneway direction as well, for the vehicle of the route
     */
    List<Integer> againstOnewayRun(int j, Node entry) {
        List<Integer> run = new ArrayList<>();
        Node node = entry;
        int index = j;
        while (true) {
            Way way = members.get(index).getWay();
            run.add(index);
            if (way.isClosed() || !way.isFirstLastNode(node)) {
                break;
            }
            Node exit = getOtherNode(way, node);
            int k = getNextWayIndex(index);
            if (k == -1 || k >= members.size()) {
                break;
            }
            Way next = members.get(k).getWay();
            if (!next.isFirstLastNode(exit) || next.isClosed() || checkOneWaySatisfiability(next, exit)) {
                break;
            }
            index = k;
            node = exit;
        }
        return run;
    }

    /**
     * Proposes to remove the way at member {@code j}.
     *
     * @param entry the node at which the route enters that way against its oneway direction: then all the ways
     * after it that the route also drives against their oneway direction are proposed with it; null if the way
     * is to go for another reason
     */
    void removeWay(int j, Node entry) {
        List<Integer> Int = new ArrayList<>();
        List<Way> lst = new ArrayList<>();
        if (entry != null) {
            Int.addAll(againstOnewayRun(j, entry));
            Int.forEach(index -> lst.add(members.get(index).getWay()));
            if (Int.size() > 1) {
                journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("{0} are proposed for removal "
                    + "together: the route drives all of them against their oneway direction, one after the other",
                    names(lst)));
            }
            if (relation.getDataSet() != null) {
                relation.getDataSet().setSelected(lst);
            }
            downloadAreaBeforeRemovalOption(lst, Int);
            return;
        }
        Int.add(j);
        lst.add(members.get(j).getWay());
        // if the way at members.get(j) is oneway
        // then check if the next ways are oneway,
        // if so then remove them as well
        if (WayUtils.isOneWay(members.get(j).getWay())) {
            while (true) {
                int k = getNextWayIndex(j);
                if (k == -1 || k >= members.size())
                    break;

                if (!WayUtils.isOneWay(members.get(k).getWay()))
                    break;
                if (WayUtils.findNumberOfCommonFirstLastNodes(members.get(k).getWay(), members.get(j).getWay()) == 0)
                    break;

                j = k;
                Int.add(j);
                lst.add(members.get(j).getWay());
            }
        }

        DataSet ds = MainApplication.getLayerManager().getEditDataSet();
        ds.setSelected(lst);
        downloadAreaBeforeRemovalOption(lst, Int);
    }

    List<Way> getListOfAllWays() {
        List<Way> ways = new ArrayList<>();
        for (RelationMember member : members) {
            if (member.isWay()) {
                waysAlreadyPresent.put(member.getWay(), 1);
                ways.add(member.getWay());
            }
        }
        return ways;
    }

    int getNextWayIndex(int idx) {
        int j = idx + 1;
        while (j < members.size()) {
            if (isRouteWayMember(members.get(j)))
                break;
            j++;
        }
        return j;
    }

    int getPreviousWayIndex(int idx) {
        int j = idx - 1;
        while (j >= 0) {
            if (isRouteWayMember(members.get(j)))
                return j;
            j--;
        }
        return -1;
    }

    void sortBelow(List<RelationMember> members) {
        RelationSorter relationSorter = new RelationSorter();
        final List<RelationMember> subList = members.subList(Math.max(0, 0), members.size());
        final List<RelationMember> sorted = relationSorter.sortMembers(subList);
        subList.clear();
        subList.addAll(sorted);
        memberTableModel.fireTableDataChanged();
    }

    private void downloadIncompleteRelations() {
        List<Relation> parents = Collections.singletonList(relation);

        Future<?> future = MainApplication.worker
                .submit(new DownloadRelationMemberTask(parents,
                        Utils.filteredCollection(DownloadSelectedIncompleteMembersAction
                                .buildSetOfIncompleteMembers(new ArrayList<>(parents)), OsmPrimitive.class),
                        MainApplication.getLayerManager().getEditLayer()));

        MainApplication.worker.submit(() -> {
            try {
                NotificationUtils.downloadWithNotifications(future, tr("Incomplete relations"));
                SwingUtilities.invokeLater(() -> {
                    if (!abort) {
                        initialise();
                    }
                });
            } catch (InterruptedException | ExecutionException e1) {
                Logging.error(e1);
            }
        });
    }

    int findNumberOfCommonNodes(Way way, Way previousWay) {
        int count = 0;
        for (Node n1 : way.getNodes()) {
            for (Node n2 : previousWay.getNodes()) {
                if (n1.equals(n2))
                    count++;
            }
        }
        return count;
    }

    void addNewWays(List<Way> ways, int i) {
        try {
            List<RelationMember> c = new ArrayList<>();
            for (int k = 0; k < ways.size(); k++) {
                c.add(new RelationMember("", ways.get(k)));
                // check if the way that is getting added is already present or not
                if (!waysAlreadyPresent.containsKey(ways.get(k)))
                    waysAlreadyPresent.put(ways.get(k), 1);
                else {
                    deleteWayAfterIndex(ways.get(k), i);
                }
            }
            // the walk counts on the new ways sitting right after index i: they are not moved past stops that follow
            memberTableModel.addMembersAfterIdx(ways, i);
            members.addAll(i + 1, c);
            noteAdded(ways);
        } catch (Exception e) {
            Logging.error(e);
        }
    }

    void deleteWayAfterIndex(Way way, int index) {
        for (int i = index + 1; i < members.size(); i++) {
            if (isRouteWayMember(members.get(i)) && members.get(i).getWay().equals(way)) {
                Way prev = null;
                Way next = null;
                boolean del = true;
                if (i > 0 && isRouteWayMember(members.get(i - 1)))
                    prev = members.get(i - 1).getWay();
                if (i < members.size() - 1 && isRouteWayMember(members.get(i + 1)))
                    next = members.get(i + 1).getWay();
                // if the next index where the same way comes is well connected with its prev
                // and next way then don't delete it in that index
                if (prev != null && next != null) {
                    if (WayUtils.findNumberOfCommonFirstLastNodes(prev, way) != 0
                            && WayUtils.findNumberOfCommonFirstLastNodes(way, next) != 0) {
                        del = false;
                    }
                }
                if (del) {
                    memberTableModel.remove(row(i));
                    members.remove(i);
                    int position = i + 1;
                    journal().changed(HelperJournal.Kind.REMOVED, 1, tr("Removed the later occurrence of {0} (member {1})",
                        names(Collections.singletonList(way)), position), () -> tr("the way is added earlier in the "
                        + "route now, and where it was listed it did not join both its neighbours"));
                    break;
                }
            }
        }
    }

    void findNextWayBeforeDownload(Way way, Node node) {
        nextIndex = false;
        DataSet ds = MainApplication.getLayerManager().getEditDataSet();
        ds.setSelected(way);
        zoomToDecisionArea(node, Collections.singletonList(way));
        downloadAreaAroundWay(way, node, null);
    }

    void findNextWayBeforeDownload(Way way, Node node1, Node node2) {
        nextIndex = false;
        AutoScaleAction.zoomTo(Collections.singletonList(way));
        downloadAreaAroundWay(way, node1, node2);
    }

    /** The routes of the cache that have stops of this one, with their ways between the stops; null: not read yet. */
    private List<CachedHops.Route> cachedRoutes;
    /** The ways of other routes that were asked for already in this run, by id. */
    private Set<Long> stretchWaysAsked;
    /** The ways of another route over several stops that are offered at the current gap, or null. */
    private LongStretch stretchOffer;
    /** What the choices beside {@link #stretchOffer} lead to, for their labels. */
    private Map<List<Way>, String> stretchLabels = Map.of();
    /** How long the walk waits for the cache, which may be busy; what comes later is there for the next gap. */
    private static final int CACHE_WAIT_MILLIS = 4000;

    /** Reads from the cache which other routes go over the stops of this one; then runs {@code then}. */
    void withCachedRoutes(Runnable then) {
        if (cachedRoutes != null || !DuckDbBridge.isAvailable()) {
            then.run();
            return;
        }
        cachedRoutes = List.of();
        String mode = relation.get("route");
        List<String> stops = LongStretch.stopKeys(members);
        long own = relation.getUniqueId();
        AtomicBoolean waiting = new AtomicBoolean(true);
        Runnable goOn = () -> {
            if (waiting.getAndSet(false) && !abort) {
                then.run();
            }
        };
        javax.swing.Timer timer = new javax.swing.Timer(CACHE_WAIT_MILLIS, e -> goOn.run());
        timer.setRepeats(false);
        timer.start();
        Thread reader = new Thread(() -> {
            List<CachedHops.Route> found = List.of();
            try {
                found = CachedHops.read(mode, stops).stream().filter(r -> r.relationId() != own).toList();
            } catch (SQLException | RuntimeException | LinkageError e) {
                Logging.warn(e);
            }
            List<CachedHops.Route> routes = found;
            SwingUtilities.invokeLater(() -> {
                timer.stop();
                cachedRoutes = routes;
                goOn.run();
            });
        }, "pt_assistant-cached-routes");
        reader.setDaemon(true);
        reader.start();
    }

    /** Returns the other routes that may show the way from the white way on: loaded, edited before, or in the cache. */
    private List<CachedHops.Route> otherRoutes(Way white) {
        Map<Long, CachedHops.Route> out = new LinkedHashMap<>();
        for (OsmPrimitive p : white.getReferrers()) {
            if (p instanceof Relation other && other != relation && !other.isDeleted()
                    && Objects.equals(other.get("route"), relation.get("route"))) {
                List<LearnedHops.Hop> hops = LearnedHops.hopsOf(other, Double.NaN);
                if (!hops.isEmpty()) {
                    out.put(other.getUniqueId(), new CachedHops.Route(other.getUniqueId(), other.get("ref"), hops));
                }
            }
        }
        DataSet data = relation.getDataSet();
        LearnedHops.over(white.getUniqueId()).forEach((id, hops) -> {
            // of a new relation in another layer nothing is known but its ways
            OsmPrimitive other = data.getPrimitiveById(id, OsmPrimitiveType.RELATION);
            if (id != relation.getUniqueId() && (other == null || Objects.equals(other.get("route"), relation.get("route")))) {
                out.putIfAbsent(id, new CachedHops.Route(id, other == null ? null : other.get("ref"), hops));
            }
        });
        if (cachedRoutes != null) {
            cachedRoutes.forEach(route -> out.putIfAbsent(route.relationId(), route));
        }
        return List.copyOf(out.values());
    }

    /**
     * Finds the ways of another route over the stops that follow, past the next way of the route. Ways of it that
     * are not loaded are downloaded first.
     *
     * @param again run after a download, to look again
     * @return whether a download was started; the stretch is in {@link #stretchOffer}
     */
    private boolean findStretch(Way way, Runnable again) {
        stretchOffer = null;
        stretchLabels = Map.of();
        if (partTo != null || relation.getDataSet() == null || currentIndex >= members.size()
                || !isRouteWayMember(members.get(currentIndex)) || members.get(currentIndex).getWay() != way) {
            return false;
        }
        List<CachedHops.Route> routes = otherRoutes(way);
        Node exit = noLinkToPreviousWay ? null : currentNode;
        LongStretch found = LongStretch.find(relation, members, currentIndex, exit, routes, gpxGuide, onFly);
        if (found != null && !found.missing().isEmpty()) {
            if (stretchWaysAsked == null) {
                stretchWaysAsked = new HashSet<>();
            }
            List<Long> wanted = found.missing().stream().distinct().filter(stretchWaysAsked::add).toList();
            if (!wanted.isEmpty()) {
                String label = found.lines().isEmpty() ? tr("Ways of another route")
                    : trn("Ways of line {0}", "Ways of lines {0}", found.lines().size(), String.join(", ", found.lines()));
                journal().changed(HelperJournal.Kind.DOWNLOAD, 1, trn("Downloading {0} way from the OSM API: {1}",
                    "Downloading {0} ways from the OSM API: {1}", wanted.size(), wanted.size(), label),
                    () -> tr("another route goes over the next stops with these ways, and they are not loaded yet"));
                downloadWays(wanted, label, again);
                return true;
            }
            found = LongStretch.find(relation, members, currentIndex, exit, routes, gpxGuide, false);
        }
        stretchOffer = found;
        return false;
    }

    /** Downloads ways by their id into the data of the route; then runs {@code next}, also if that failed. */
    void downloadWays(List<Long> ids, String label, Runnable next) {
        DataSet target = relation.getDataSet();
        new Notification(tr("Download started: {0}", label)).setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_SHORT).show();
        Thread waiter = new Thread(() -> {
            DataSet answer = null;
            List<String> errors = new ArrayList<>();
            try {
                answer = CachedHops.fetchWays(ids);
            } catch (org.openstreetmap.josm.io.OsmTransferException | RuntimeException exception) {
                Logging.error(exception);
                errors.add(String.valueOf(exception.getMessage()));
            }
            DataSet arrived = answer;
            SwingUtilities.invokeLater(() -> {
                if (abort) {
                    return;
                }
                if (arrived != null) {
                    new org.openstreetmap.josm.data.osm.DataSetMerger(target, arrived).merge();
                }
                reportDownload(label, errors);
                next.run();
            });
        }, "pt_assistant-download");
        waiter.setDaemon(true);
        waiter.start();
    }

    /**
     * Shows the ways of the other route over several stops first, then the way to the next way of the route, then the
     * one to the next intersection, and then the other roads that go on from here.
     */
    private void displayStretch(Way way, Node node1, Node node2, List<Way> parentWays, List<Way> gpxPath) {
        LongStretch stretch = stretchOffer;
        List<Way> toNext = stretch.ways().subList(0, stretch.toNext());
        if (toNext.isEmpty()) {
            toNext = gpxPath;
        }
        if (toNext.isEmpty()) {
            List<List<Way>> direct = getDirectRouteBetweenWaysByLookingAtOtherRouteRelations(way, wayToReachAfterGap);
            toNext = direct == null || direct.isEmpty() ? findSplitBridge(way, node1, node2) : direct.get(0);
        }
        Map<List<Way>, String> labels = new HashMap<>();
        List<List<Way>> variants = new ArrayList<>();
        variants.add(stretch.ways());
        labels.put(stretch.ways(), stretchLabel(stretch));
        if (!toNext.isEmpty() && addIfOther(variants, toNext)) {
            labels.put(toNext, tr("to the next way of the route"));
        }
        List<Way> near = LongStretch.toNextIntersection(relation, stretch.ways(), members.get(stretch.target()).getWay());
        if ((stretch.toNext() == 0 || near.size() < stretch.toNext()) && addIfOther(variants, near)) {
            labels.put(near, tr("to the next intersection"));
        }
        Set<Way> starts = variants.stream().map(variant -> variant.get(0))
            .map(first -> previewSources.getOrDefault(first, first)).collect(Collectors.toSet());
        for (Way parent : parentWays) {
            if (starts.add(previewSources.getOrDefault(parent, parent))) {
                variants.add(Collections.singletonList(parent));
            }
        }
        stretchLabels = labels;
        // "Shorter" shows the choices for this gap only
        showOption0 = true;
        nextIndex = false;
        displayFixVariantsWithOverlappingWays(variants);
        stretchLabels = Map.of();
    }

    /**
     * Adds a choice, unless one of the others goes over the same road already. The same part of a road can be there as
     * two different ways, as parts that would have to be split off are made anew each time.
     *
     * @return whether it was added
     */
    private boolean addIfOther(List<List<Way>> variants, List<Way> choice) {
        List<Node> road = roadOf(choice);
        if (variants.stream().anyMatch(other -> other.equals(choice) || road.size() >= 2 && road.equals(roadOf(other)))) {
            return false;
        }
        variants.add(choice);
        return true;
    }

    /** Returns the nodes that a choice runs through, as it is drawn on the map. */
    private List<Node> roadOf(List<Way> choice) {
        return choice.isEmpty() ? List.of() : pathNodes(entryOf(choice.get(0)), choice, endOf(choice));
    }

    /** Returns which lines take the stretch, how long it is and which stop it goes up to. */
    private String stretchLabel(LongStretch stretch) {
        String to = StopLegConnector.anchors(relation, members, gpxGuide, stopWays()).stream()
            .filter(a -> a.routeIndex() > currentIndex && a.routeIndex() <= stretch.target()).reduce((a, b) -> b)
            .map(StopLegConnector.Anchor::name).orElse(null);
        String length = org.openstreetmap.josm.data.SystemOfMeasurement.getSystemOfMeasurement()
            .getDistText(stretch.ways().stream().mapToDouble(Way::getLength).sum());
        String far = to == null ? length : tr("{0}, up to {1}", length, to);
        return stretch.lines().isEmpty() ? tr("as another route") + " \u00b7 " + far
            : trn("as line {0}", "as lines {0}", stretch.lines().size(), String.join(", ", stretch.lines())) + " \u00b7 " + far;
    }

    /** Returns what the choice leads to where a long stretch is offered, else which lines take these ways. */
    private String stretchBadge(List<Way> choice) {
        String label = stretchLabels == null ? null : stretchLabels.get(choice);
        return label == null ? donorBadge(choice) : " \u00b7 " + label;
    }

    /** Returns the way of the route that the proposals lead to; null at the end of the route. */
    private Way greyWay() {
        return turnOffer == null ? wayToReachAfterGap : null;
    }

    /** Returns the way that a choice leads to: the next way of the route, or the one the long stretch ends at. */
    private Way endOf(List<Way> choice) {
        return stretchOffer != null && choice.equals(stretchOffer.ways()) ? members.get(stretchOffer.target()).getWay()
            : greyWay();
    }

    /** Puts the ways of the stretch after the white way, in place of the route's ways up to where it ends. */
    void applyStretch(int index, LongStretch stretch) {
        List<Integer> between = IntStream.range(index + 1, stretch.target()).filter(i -> isRouteWayMember(members.get(i)))
            .boxed().toList();
        Set<Way> before = new HashSet<>(StopLegConnector.routeWays(members));
        List<Way> replaced = between.stream().map(i -> members.get(i).getWay()).filter(w -> !stretch.ways().contains(w))
            .toList();
        memberTableModel.remove(between.stream().mapToInt(Integer::intValue).toArray());
        for (int k = between.size() - 1; k >= 0; k--) {
            members.remove(between.get(k).intValue());
        }
        memberTableModel.addMembersAfterIdx(stretch.ways(), index);
        members.addAll(index + 1, stretch.ways().stream().map(w -> new RelationMember("", w)).toList());
        because(HelperJournal.BY_MAPPER);
        noteAdded(stretch.ways().stream().filter(w -> !before.contains(w)).distinct().toList());
        because(null);
        noteRemoved(replaced, () -> tr("the ways you chose go over the same stops without them"));
        waysAlreadyPresent.clear();
        getListOfAllWays();
        mendedWays.add(members.get(index).getWay());
        mendedWays.addAll(stretch.ways());
        save();
    }

    void findNextWayAfterDownload(Way way, Node node1, Node node2) {
        currentWay = way;
        if (abort)
            return;

        if (findStretch(way, () -> findNextWayAfterDownload(way, node1, node2))) {
            return;
        }

        Map<Way, Node> entries = new LinkedHashMap<>();
        findNextWay(way, node1).forEach(candidate -> entries.put(candidate, node1));
        if (node2 != null) {
            findNextWay(way, node2).forEach(candidate -> entries.putIfAbsent(candidate, node2));
        }
        if (wayToReachAfterGap != null) {
            for (Node n : way.getNodes()) {
                if (!way.isFirstLastNode(n) && wayToReachAfterGap.containsNode(n)) {
                    findNextWay(way, n).forEach(candidate -> entries.putIfAbsent(candidate, n));
                }
            }
        }
        List<Way> parentWays = rankChoices(entries);

        lookBackAnchors.clear();
        bypassedMembers.clear();
        pullUpOffer = null;
        List<Way> gpxPath = findGpxPath(way, node1, node2);
        if (autoFillAfter.remove(way) && !gpxPath.isEmpty()) {
            // the helper itself took out the ways that were here: put the path on the track in without asking
            nextIndex = true;
            autoFilling = true;
            getNextWayAfterSelection(gpxPath);
            return;
        }
        PullUp move = currentIndex < members.size() && isRouteWayMember(members.get(currentIndex))
            && members.get(currentIndex).getWay() == way ? findPullUp(currentIndex, getNextWayIndex(currentIndex)) : null;
        if (move != null) {
            // the route has the ways already, further down the list: offer to move them up, ahead of any new road
            pullUpOffer = move;
            List<List<Way>> variants = new ArrayList<>();
            variants.add(move.ways());
            if (gpxPath.size() > 1) {
                addIfOther(variants, gpxPath);
            }
            for (Way parent : parentWays) {
                addIfOther(variants, Collections.singletonList(parent));
            }
            showOption0 = false;
            nextIndex = false;
            displayFixVariantsWithOverlappingWays(variants);
            return;
        }
        if (stretchOffer != null && !turnByTurn) {
            displayStretch(way, node1, node2, parentWays, gpxPath);
            return;
        }
        boolean longer = stretchOffer != null;
        stretchOffer = null;
        if (gpxPath.size() > 1) {
            // the GPX track leads along several ways to the next member: offer them all in one go
            List<List<Way>> variants = new ArrayList<>();
            variants.add(gpxPath);
            for (Way parent : parentWays) {
                addIfOther(variants, Collections.singletonList(parent));
            }
            // the search also takes roads some way off the track, to get past a place where the track is off
            sortAlongGpxFirst(variants);
            showOption0 = longer;
            nextIndex = false;
            displayFixVariantsWithOverlappingWays(variants);
            return;
        }
        Way lookBack = findLookBackTurn(way);
        if (lookBack != null && gpxGuide != null && !gpxGuide.followsPath(List.of(lookBack))) {
            // turning back there would leave the GPX track, so the route as it is does not need that fix
            Way vetoed = lookBack;
            journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("Turning onto {0} a few ways back is not "
                + "proposed — it would leave the GPX track", names(Collections.singletonList(vetoed))));
            lookBackAnchors.remove(List.of(lookBack));
            lookBack = null;
        }
        if (lookBack != null) {
            // the next way crosses one of the ways just before this one: turning there is the likely fix
            List<Way> variants = new ArrayList<>(parentWays);
            variants.remove(lookBack);
            variants.add(0, lookBack);
            showOption0 = longer;
            nextIndex = false;
            displayFixVariants(variants);
            return;
        }

        List<List<Way>> directRoute = getDirectRouteBetweenWaysByLookingAtOtherRouteRelations(currentWay, wayToReachAfterGap);
        showOption0 = longer || directRoute != null && !directRoute.isEmpty();

        List<Way> bridge = findTurnBeforeNextMember(way, node1, node2, parentWays);
        if (!bridge.isEmpty() && gpxGuide != null && bypassedMembers.containsKey(bridge)
                && !gpxGuide.followsPath(bridge)) {
            // cutting out the next member would leave the GPX track
            List<Way> vetoed = bridge;
            journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("A path over {0} that leaves out the next "
                + "member is not proposed — it would leave the GPX track", names(vetoed)));
            bypassedMembers.remove(bridge);
            bridge = Collections.emptyList();
        }
        boolean hasDonor = directRoute != null
            && directRoute.size() > 0
            && !turnByTurn
            && parentWays.size() > 0
            && notice == null;
        if (hasDonor) {
                directRoute.sort(Comparator
                    .comparingInt((List<Way> path) -> gpxGuide != null && gpxGuide.followsPath(path) ? 0 : 1)
                    .thenComparingDouble(path -> path.stream().mapToDouble(Way::getLength).sum()));
            if (bridge.isEmpty()) {
                List<List<Way>> variants = new ArrayList<>(directRoute);
                // the other routes can leave the track here: a road that follows it stays on offer
                parentWays.stream()
                    .filter(parent -> alongGpx(Collections.singletonList(parent)) > 0)
                    .filter(parent -> directRoute.stream().filter(path -> !path.isEmpty()).map(path -> path.get(0))
                        .noneMatch(first -> first == parent || first == previewSources.get(parent)))
                    .forEach(parent -> variants.add(Collections.singletonList(parent)));
                sortAlongGpxFirst(variants);
                displayFixVariantsWithOverlappingWays(variants);
                return;
            }
        }

        if (bridge.isEmpty() && parentWays.stream().noneMatch(candidate ->
                previewSources.getOrDefault(candidate, candidate) == wayToReachAfterGap)) {
            bridge = findSplitBridge(way, node1, node2);
        }
        if (!bridge.isEmpty()) {
            List<List<Way>> variants = new ArrayList<>();
            variants.add(bridge);
            if (hasDonor) {
                directRoute.forEach(path -> addIfOther(variants, path));
            }
            for (Way parent : parentWays) {
                addIfOther(variants, Collections.singletonList(parent));
            }
            sortAlongGpxFirst(variants);
            // in turn by turn mode the way back to the longer proposals stays on offer
            showOption0 = turnByTurn && (longer || directRoute != null && !directRoute.isEmpty());
            nextIndex = false;
            displayFixVariantsWithOverlappingWays(variants);
            return;
        }

        List<Way> blockedWays = findOnewayBlockedContinuations(way, node1, node2);

        if (parentWays.size() == 1) {
            Way only = parentWays.get(0);
            journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("From {0} only {1} goes on: following it to "
                + "the next junction before asking", names(Collections.singletonList(way)),
                names(Collections.singletonList(previewSources.getOrDefault(only, only)))));
            goToNextWays(parentWays.get(0), way, new ArrayList<>());
        } else if (parentWays.size() > 1) {
            nextIndex = false;
            if (!blockedWays.isEmpty()) {
                displayFixVariantsWithBlockedOneways(parentWays, blockedWays, way, node1, node2);
            } else {
                displayFixVariants(parentWays);
            }
        } else {
            if (downloadAtFrontier(node1, () -> findNextWayAfterDownload(way, node1, node2))
                    || downloadAtFrontier(node2, () -> findNextWayAfterDownload(way, node1, node2))) {
                return;
            }
            if (onFly) {
                String infoText = !blockedWays.isEmpty()
                    ? buildRemovalPromptInfo(ONEWAY_CONFLICT, blockedWays)
                    : buildRemovalPromptInfo(tr("No usable continuation was found from the selected way."),
                            Collections.singletonList(way));
                new Notification(tr("No usable continuation was found from the selected way.")).show();
                displayNoContinuationPrompt(infoText, blockedWays, way, node1, node2);
                return;
            }
            nextIndex = true;
            journal().changed(HelperJournal.Kind.SKIPPED, 1, tr("Left the gap after {0} open",
                names(Collections.singletonList(way))), () -> tr("no loaded road goes on from there that the route "
                + "may use, and downloading on the fly is off"));

            if (currentIndex >= members.size() - 1) {
                deleteExtraWays();
            } else {
                callNextWay(++currentIndex);
            }
        }
    }

    List<List<Way>> getDirectRouteBetweenWaysByLookingAtOtherRouteRelations(Way current, Way next) {
        DonorRouteExtractor.Result result = DonorRouteExtractor.extract(
            relation, members, current, next,
            PublicTransportMendRelationAction::isRouteWayMember,
            path -> isUsableDonor(current, path, next),
            PublicTransportMendRelationAction::names,
            journal()
        );
        donorLines = result.donorLines();
        return result.paths();
    }

    /** The public numbers of the other routes each donor path was taken from, for the choice labels. */
    private Map<List<Way>, Set<String>> donorLines = new HashMap<>();

    /** Returns e.g. " · line 538, 539" for a path that other routes take, else "". */
    private String donorBadge(List<Way> candidate) {
        return DonorRouteExtractor.donorBadge(donorLines, candidate);
    }

    private boolean isUsableDonor(Way start, List<Way> path, Way target) {
        int direction = RouteUtils.isOnewayForPublicTransport(start);
        Node oneWayExit = direction > 0 ? start.lastNode() : start.firstNode();
        Node exit = noLinkToPreviousWay && direction != 0 ? oneWayExit : currentNode;
        if (exit == null) {
            return followsDonor(start, start.firstNode(), path, target)
                    || followsDonor(start, start.lastNode(), path, target);
        }
        return followsDonor(start, exit, path, target);
    }

    private boolean followsDonor(Way start, Node exit, List<Way> path, Way target) {
        List<Way> sequence = new ArrayList<>(path);
        sequence.add(target);
        Way previous = start;
        String oldNotice = notice;
        try {
            for (Way way : sequence) {
                if (!way.isFirstLastNode(exit) || !checkOneWaySatisfiability(way, exit)
                        || (RouteUtils.isBusRoute(relation) && !WayUtils.isSuitableForBuses(way))
                        || isRestricted(way, previous, exit)) {
                    return false;
                }
                exit = getOtherNode(way, exit);
                previous = way;
            }
            return true;
        } finally {
            notice = oldNotice;
        }
    }

    List<Way> searchWaySequenceFromOtherRouteRelations(Relation r, Way current, Way next) {
        return DonorRouteExtractor.searchWaySequence(r, current, next);
    }

    /** Returns the node at which the path goes from {@code prevWay} to its twin; null if that is not known. */
    private Node twinEntry(Way way, Way prevWay, List<Way> path) {
        if (path.isEmpty()) {
            return candidateEntries.get(way);
        }
        Way before = path.size() > 1 ? path.get(path.size() - 2) : currentWay;
        Node entered = isTwinOf(before, prevWay) ? null
            : WayUtils.findCommonFirstLastNode(prevWay, before).orElse(null);
        return entryBetweenTwins(prevWay, way, entered == null ? null : getOtherNode(prevWay, entered));
    }

    void goToNextWays(Way way, Way prevWay, List<Way> wayList) {
        List<List<Way>> lst = new ArrayList<>();
        previousWay = prevWay;
        Node twinEntry = isTwinOf(prevWay, way) ? twinEntry(way, prevWay, wayList) : null;
        final Optional<Node> entranceNode = twinEntry != null ? Optional.of(twinEntry) : way.getNodes().stream()
            .filter(prevWay::containsNode)
            .findFirst();

        // check if the way equals the next way, if so then don't add any new ways to the list
        if (!entranceNode.isPresent() || way == wayToReachAfterGap) {
            lst.add(wayList);
            displayFixVariantsWithOverlappingWays(lst);
            return;
        }

        final Node exitNode = entranceNode.map(entrance -> entrance.equals(way.firstNode()) ? way.lastNode() : null).orElse(way.firstNode());

        wayList.add(way);
        if (WayUtils.isNonSplitRoundAbout(way)) {
            if (way.containsNode(wayToReachAfterGap.firstNode()) || way.containsNode(wayToReachAfterGap.lastNode())) {
                lst.add(wayList);
                displayFixVariantsWithOverlappingWays(lst);
                return;
            }
            Set<Way> roundaboutExits = new LinkedHashSet<>();
            for (Node n : way.getNodes()) {
                List<Way> nodeParents = removeInvalidWaysFromParentWaysOfRoundabouts(n.getParentWays(), n, way);
                if (nodeParents != null) {
                    roundaboutExits.addAll(nodeParents);
                }
            }
            List<Way> exits = new ArrayList<>(roundaboutExits);
            if (exits.size() == 1) {
                if (wayList.contains(exits.get(0))) {
                    lst.add(wayList);
                    displayFixVariantsWithOverlappingWays(lst);
                    return;
                }
                downloadAreaAroundWay(exits.get(0), way, wayList);
            } else if (exits.size() > 1) {
                for (Way exit : exits) {
                    List<Way> option = new ArrayList<>(wayList);
                    option.add(exit);
                    lst.add(option);
                }
                displayFixVariantsWithOverlappingWays(lst);
            } else {
                lst.add(wayList);
                displayFixVariantsWithOverlappingWays(lst);
            }
            return;
        }

        List<Way> parents = exitNode.getParentWays();
        parents.remove(way);

        if (
            // if the ways directly touch the next way
            way.isFirstLastNode(wayToReachAfterGap.firstNode()) || way.isFirstLastNode(wayToReachAfterGap.lastNode())
            // if next way turns out to be a roundabout
            || (wayToReachAfterGap.containsNode(exitNode) && WayUtils.isRoundabout(wayToReachAfterGap))
        ) {
            lst.add(wayList);
            displayFixVariantsWithOverlappingWays(lst);
            return;
        }

        // remove all the invalid ways from the parent ways
        parents = removeInvalidWaysFromParentWays(parents, exitNode, way);

        if (parents.size() == 1) {
            // if (already the way exists in the ways to be added
            if (wayList.contains(parents.get(0))) {
                lst.add(wayList);
                displayFixVariantsWithOverlappingWays(lst);
                return;
            }
            if (leadsAway(wayList, exitNode, wayToReachAfterGap)) {
                Way grey = wayToReachAfterGap;
                journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("{0} is not followed any further: from "
                    + "there it leads away from {1}", names(Collections.singletonList(way)),
                    names(Collections.singletonList(grey))));
                lst.add(wayList);
                displayFixVariantsWithOverlappingWays(lst);
                return;
            }
            if (downloadJunctionsAhead(way, exitNode, () -> {
                wayList.remove(wayList.size() - 1);
                goToNextWays(way, prevWay, wayList);
            })) {
                return;
            }
            downloadAreaAroundWay(parents.get(0), way, wayList);
        } else if (parents.size() > 1) {
            Map<Way, Node> entries = new LinkedHashMap<>();
            parents.forEach(parent -> entries.put(parent, exitNode));
            for (Way parent : rankChoices(entries)) {
                List<Way> option = new ArrayList<>(wayList);
                option.add(parent);
                lst.add(option);
            }

            displayFixVariantsWithOverlappingWays(lst);
        } else if (!downloadAtFrontier(exitNode, () -> {
            wayList.remove(wayList.size() - 1);
            goToNextWays(way, prevWay, wayList);
        })) {
            lst.add(wayList);
            displayFixVariantsWithOverlappingWays(lst);
        }
    }

    /** How much further from the way to be reached a road without a fork may lead before it is followed no longer. */
    static final double MAX_AWAY_METRES = 2000;
    /** How far ahead the junctions are looked up at once. */
    static final double MAX_AHEAD_METRES = 5000;

    /** Returns whether the ways lead to a node that is much further from the way to be reached than where they start. */
    static boolean leadsAway(List<Way> followed, Node exit, Way target) {
        if (followed.isEmpty() || target == null || !exit.isLatLonKnown() || target.getNodesCount() < 2) {
            return false;
        }
        double start = followed.get(0).getNodes().stream().filter(Node::isLatLonKnown)
            .mapToDouble(node -> StopWayFinder.distanceMetres(node.getCoor(), target)).min().orElse(Double.NaN);
        return StopWayFinder.distanceMetres(exit.getCoor(), target) > start + MAX_AWAY_METRES;
    }

    /**
     * Returns the junctions ahead where only one of the loaded roads goes on, but where nothing was downloaded yet:
     * a road that leaves there, like the exit of a motorway, may be missing from the data.
     *
     * @param from the way that is followed
     * @param exit the node where the route leaves it: the first junction
     * @param askedAlready nodes to leave out
     */
    static List<Node> junctionsAhead(Relation route, Way from, Node exit, Way target, Set<Node> askedAlready) {
        List<Node> out = new ArrayList<>();
        Set<Way> seen = new HashSet<>();
        Area area = exit.getDataSet() == null ? null : exit.getDataSet().getDataSourceArea();
        Way way = from;
        Node node = exit;
        double metres = 0;
        while (seen.add(way) && metres <= MAX_AHEAD_METRES && !node.equals(target.firstNode())
                && !node.equals(target.lastNode())) {
            Way current = way;
            Node at = node;
            List<Way> onwards = at.getParentWays().stream().filter(next -> next != current && next.isUsable()
                && next.isFirstLastNode(at) && isWaySuitableForMode(route, next)
                && checkOneWaySatisfiability(route, next, at)).toList();
            if (onwards.size() != 1) {
                break;
            }
            if (!at.isNew() && at.isLatLonKnown() && !askedAlready.contains(at)
                    && (area == null || !area.contains(at.lon(), at.lat()))) {
                out.add(at);
            }
            way = onwards.get(0);
            node = at.equals(way.firstNode()) ? way.lastNode() : way.firstNode();
            metres += way.getLength();
        }
        return out;
    }

    /** Gets the roads that join at the junctions ahead, all at once, and then runs {@code next}; false if all are known. */
    private boolean downloadJunctionsAhead(Way way, Node exit, Runnable next) {
        if (!onFly || abort) {
            return false;
        }
        if (parentsAsked == null) {
            parentsAsked = new HashSet<>();
        }
        List<Node> junctions = junctionsAhead(relation, way, exit, wayToReachAfterGap, parentsAsked);
        if (junctions.isEmpty()) {
            return false;
        }
        parentsAsked.addAll(junctions);
        noteDownload(tr("Roads that leave the way ahead"), junctions.size(), OverpassStatus.usable(), () -> trn(
            "only one loaded road goes on at {0} junction ahead, where nothing was downloaded yet: an exit there would "
                + "be missing from the choices",
            "only one loaded road goes on at {0} junctions ahead, where nothing was downloaded yet: an exit there would "
                + "be missing from the choices", junctions.size(), junctions.size()));
        downloadParentWays(junctions, tr("Roads that leave the way ahead"), next);
        return true;
    }

    List<Way> findNextWay(Way way, Node node) {
        List<Way> parentWays = node.getParentWays();
        parentWays = removeInvalidWaysFromParentWays(parentWays, node, way);

        // if the way is a roundabout but no suitable option for next
        // way was found yet, look at parents of all the roundabout's nodes
        if (WayUtils.isRoundabout(way) && parentWays.isEmpty()) {
            for (Node n : way.getNodes()) {
                parentWays.addAll(removeInvalidWaysFromParentWaysOfRoundabouts(n.getParentWays(), n, way));
            }
        }

        return parentWays;
    }

    private List<Way> rankChoices(Map<Way, Node> entries) {
        String oldNotice = notice;
        candidateEntries.clear();
        candidateEntries.putAll(entries);
        try {
            List<Way> ranked = BusRouteChoiceRanking.rank(entries.keySet(), entries, previewSources, wayToReachAfterGap,
                    way -> RouteUtils.isBusRoute(relation) ? WayUtils.isSuitableForBuses(way)
                            : isWaySuitableForOtherModes(way),
                    (from, to, via) -> !isRestricted(to, from, via),
                    way -> gpxGuide == null ? Double.NaN : gpxGuide.deviation(way, entries.get(way)),
                    way -> gpxGuide == null ? 0 : gpxGuide.travelDirection(way, entries.get(way)));
            if (ranked.size() > 1) {
                journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("Order of the choices: {0} — {1}",
                    ranked.stream().map(w -> names(Collections.singletonList(previewSources.getOrDefault(w, w)))
                        + gpxBadge(Collections.singletonList(w))).collect(Collectors.joining("; ")),
                    gpxGuide == null
                        ? tr("a proven connection to the next way of the route first, then the shorter ones")
                        : tr("along the GPX track first, then a proven connection to the next way of the route, then "
                            + "the shorter ones")));
            }
            return ranked;
        } finally {
            notice = oldNotice;
        }
    }

    List<Way> removeInvalidWaysFromParentWays(List<Way> parentWays, Node node, Way way) {
        parentWays.remove(way);
        if (abort)
            return null;
        List<Way> waysToBeRemoved = new ArrayList<>();
        List<Way> waysToBeAdded = new ArrayList<>();
        for (Way candidate : parentWays) {
            List<Way> pieces = previewPieces(candidate, node, wayToReachAfterGap);
            if (!pieces.isEmpty()) {
                waysToBeRemoved.add(candidate);
                for (Way piece : pieces) {
                    previewSources.put(piece, candidate);
                    waysToBeAdded.add(piece);
                }
            }
        }

        parentWays.addAll(waysToBeAdded);
        // oneway direction doesn't match (non-split roundabouts are closed loops and can be entered at any node)
        parentWays.stream()
                .filter(it -> !waysToBeRemoved.contains(it))
                .filter(it -> isCandidateBlockedByOnewayOrSplitRoundabout(relation, way, node, it))
                .forEach(it -> {
                    noteExcluded(way, it, () -> tr("it is a oneway the route would enter against its direction"));
                    waysToBeRemoved.add(it);
                });

        parentWays.removeAll(waysToBeRemoved);
        waysToBeRemoved.clear();

        // the ways have to join at an end
        for (Way w : parentWays) {
            // a preview piece is cut out of a way that merely crosses this one: it touches the entry node
            // with its own end node, even though it shares no end node with the current way
            if (previewSources.containsKey(w) && w.isFirstLastNode(node)) {
                continue;
            }
            // the other half of a loop has both nodes in common, and so has the way out of a loop in one piece
            if (WayUtils.findNumberOfCommonFirstLastNodes(way, w) != 1 && !WayUtils.isRoundabout(w)
                    && !isTwinOf(way, w) && !(way.isClosed() && w.isFirstLastNode(node))) {
                waysToBeRemoved.add(w);
            }
        }

        // check mode of transport, also check if there is no loop
        Supplier<String> unsuitable = () -> tr("its tags do not allow a route=\"{0}\" on it", relation.get("route"));
        if (RouteUtils.isBusRoute(relation)) {
            parentWays.stream().filter(it -> !WayUtils.isSuitableForBuses(it)).forEach(it -> {
                noteExcluded(way, it, unsuitable);
                waysToBeRemoved.add(it);
            });
        } else if (RouteUtils.isPTRoute(relation)) {
            parentWays.stream().filter(it -> !isWaySuitableForOtherModes(it)).forEach(it -> {
                noteExcluded(way, it, unsuitable);
                waysToBeRemoved.add(it);
            });
        }

        // after a loop in one piece the way out can be the way in
        boolean loop = way.isClosed() && !WayUtils.isRoundabout(way);
        parentWays.stream().filter(it -> it.equals(previousWay) && !loop).forEach(it -> {
            noteExcluded(way, it, () -> tr("the route just came from it, and it does not turn around here"));
            waysToBeRemoved.add(it);
        });

        parentWays.removeAll(waysToBeRemoved);
        waysToBeRemoved.clear();

        // check restrictions
        Way incoming = previewSources.getOrDefault(way, way);
        parentWays.stream().filter(it -> isRestricted(previewSources.getOrDefault(it, it), incoming, node))
                .forEach(it -> {
                    noteExcluded(way, it, () -> tr("a turn restriction forbids it: {0}", String.valueOf(
                        violatedRestriction(relation, previewSources.getOrDefault(it, it), incoming, node))));
                    waysToBeRemoved.add(it);
                });

        parentWays.removeAll(waysToBeRemoved);

        return parentWays;
    }

    /** Writes in the journal, once, why a road that joins {@code from} is not offered as a continuation. */
    private void noteExcluded(Way from, Way candidate, Supplier<String> why) {
        journal().reasonedOnce(HelperJournal.Kind.DECISION, () -> tr("From {0}, {1} is not offered — {2}",
            names(Collections.singletonList(previewSources.getOrDefault(from, from))),
            names(Collections.singletonList(previewSources.getOrDefault(candidate, candidate))), why.get()));
    }

    static List<Way> previewPieces(Way candidate, Node entry, Way target) {
        if (WayUtils.isRoundabout(candidate) || entry == null) {
            return new ArrayList<>();
        }
        List<Node> nodes = candidate.getNodes();
        Set<Integer> breaks = new TreeSet<>();
        for (int i = 1; i < nodes.size() - 1; i++) {
            Node node = nodes.get(i);
            if (node.equals(entry) || target.isFirstLastNode(node)) {
                breaks.add(i);
            }
        }
        if (breaks.isEmpty()) {
            return new ArrayList<>();
        }
        breaks.add(nodes.size() - 1);
        List<Way> pieces = new ArrayList<>();
        int first = 0;
        for (int last : breaks) {
            if (entry.equals(nodes.get(first)) || entry.equals(nodes.get(last))) {
                Way piece = new Way();
                piece.setNodes(nodes.subList(first, last + 1));
                piece.setKeys(candidate.getKeys());
                pieces.add(piece);
            }
            first = last;
        }
        return pieces;
    }

    List<Way> removeInvalidWaysFromParentWaysOfRoundabouts(List<Way> parents, Node node, Way way) {
        List<Way> parentWays = parents;
        parentWays.remove(way);
        if (abort)
            return null;
        List<Way> waysToBeRemoved = new ArrayList<>();

        for (Way w : parentWays) {
            if (isCandidateBlockedByOnewayOrSplitRoundabout(relation, way, node, w)) {
                waysToBeRemoved.add(w);
            }
        }

        // check mode of transport, also check if there is no loop
        for (Way w : parentWays) {
            if (RouteUtils.isBusRoute(relation)) {
                if (!WayUtils.isSuitableForBuses(w)) {
                    waysToBeRemoved.add(w);
                }
            } else if (RouteUtils.isPTRoute(relation) && !isWaySuitableForOtherModes(w)) {
                waysToBeRemoved.add(w);
            }

            if (w.equals(previousWay)) {
                waysToBeRemoved.add(w);
            }
        }

        parentWays.removeAll(waysToBeRemoved);
        return parentWays;
    }

    private void zoomToDecisionArea(Node decisionNode, Collection<? extends OsmPrimitive> fallbackPrimitives) {
        if (decisionNode != null && decisionNode.isLatLonKnown()
                && MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.zoomTo(frontierBounds(decisionNode));
        } else if (!fallbackPrimitives.isEmpty()) {
            AutoScaleAction.zoomTo(fallbackPrimitives);
        }
    }

    /**
     * Shows the proposals where they differ: from where they part to where they come together again. The stretches
     * they share do not help to choose. Proposals that share nothing are shown with the white and the grey way.
     */
    private void zoomToProposals(List<List<Way>> variants, Collection<? extends OsmPrimitive> fallback) {
        if (GuidedZoom.enabled() && !variants.isEmpty() && !variants.get(0).isEmpty()) {
            // the green proposal (1 or A) close up, then out step by step, as the settings say
            List<List<Node>> alike = ChoiceDifferences.hardestToTellApart(variants.stream().map(this::roadOf).toList());
            Bounds apart = alike.isEmpty() ? null : differenceView(alike);
            if (apart == null) {
                GuidedZoom.start(variants.get(0));
            } else {
                // where it parts from the one that is most like it: at the start they look the same
                GuidedZoom.start(apart, variants.get(0));
            }
            return;
        }
        Way white = currentWay != null ? currentWay
            : currentIndex >= 0 && currentIndex < members.size() ? members.get(currentIndex).getWay() : null;
        Bounds view = proposalView(white, greyWay(), currentNode, variants);
        if (view != null && MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.zoomTo(view);
        } else {
            zoomToDecisionArea(currentNode, fallback);
        }
    }

    /**
     * Returns the area to show for the proposals (see {@link #zoomToProposals}), with a margin; null if nothing
     * has a position.
     */
    static Bounds proposalView(Way white, Way grey, Node start, List<List<Way>> variants) {
        List<List<Node>> paths = new ArrayList<>();
        for (List<Way> v : variants) {
            List<Node> p = pathNodes(start, v, grey);
            if (p.size() >= 2) {
                paths.add(p);
            }
        }
        Bounds difference = differenceView(paths);
        if (difference != null) {
            return difference;
        }
        List<LatLon> points = new ArrayList<>();
        for (Way w : new Way[] {white, grey}) {
            if (w != null) {
                addPoints(points, w.getNodes());
            }
        }
        return around(points);
    }

    /**
     * Returns the area where the paths differ, with a margin: each from where they part to where they come together
     * again. The stretches they share say nothing about which to choose. Null if they share nothing.
     */
    static Bounds differenceView(List<List<Node>> paths) {
        int shared = paths.size() >= 2 ? sharedPrefix(paths) : 0;
        int tail = paths.size() >= 2 ? sharedSuffix(paths, shared) : 0;
        if (shared == 0 && tail == 0) {
            return null;
        }
        List<LatLon> points = new ArrayList<>();
        for (List<Node> p : paths) {
            addPoints(points, p.subList(shared, p.size() - tail));
        }
        return points.size() < 2 ? null : around(points);
    }

    private static Bounds around(List<LatLon> points) {
        if (points.isEmpty()) {
            return null;
        }
        Bounds b = new Bounds(points.get(0));
        points.forEach(b::extend);
        // a margin, so that the ends are not on the edge of the map
        double latPad = Math.max(b.getHeight() * 0.1, 30 / 111_320.0);
        double lonPad = Math.max(b.getWidth() * 0.1,
            30 / (111_320.0 * Math.max(0.01, Math.cos(Math.toRadians(b.getCenter().lat())))));
        return new Bounds(b.getMinLat() - latPad, b.getMinLon() - lonPad, b.getMaxLat() + latPad,
            b.getMaxLon() + lonPad);
    }

    /**
     * Returns the nodes a proposal runs through from {@code start}, in order: each way from where the path enters
     * it to the node it shares with the next one; the last way up to where it meets the grey way, or to its far end.
     */
    static List<Node> pathNodes(Node start, List<Way> ways, Way grey) {
        List<Node> out = new ArrayList<>();
        Node entry = start;
        for (int i = 0; i < ways.size(); i++) {
            Way w = ways.get(i);
            List<Node> nodes = w.getNodes();
            int from = entry == null ? -1 : nodes.indexOf(entry);
            int to = -1;
            if (i + 1 < ways.size()) {
                Way next = ways.get(i + 1);
                for (int k = 0; k < nodes.size(); k++) {
                    if (k != from && next.containsNode(nodes.get(k)) && (to < 0 || from < 0
                            || Math.abs(k - from) > Math.abs(to - from))) {
                        to = k;
                    }
                }
            } else if (grey != null && grey != w) {
                for (int k = 0; k < nodes.size(); k++) {
                    if (k != from && grey.containsNode(nodes.get(k)) && (to < 0 || from < 0
                            || Math.abs(k - from) < Math.abs(to - from))) {
                        to = k;
                    }
                }
            }
            if (from < 0) {
                from = to == 0 ? nodes.size() - 1 : 0;
            }
            if (w.isClosed() && nodes.size() > 2) {
                // around a roundabout the way it is drawn; all around it if there is no place to leave it
                int around = nodes.size() - 1;
                int steps = to < 0 ? around : Math.floorMod(to - from, around);
                for (int k = 0; k <= (steps == 0 ? around : steps); k++) {
                    Node node = nodes.get((from + k) % around);
                    if (out.isEmpty() || out.get(out.size() - 1) != node) {
                        out.add(node);
                    }
                }
                entry = out.get(out.size() - 1);
                continue;
            }
            if (to < 0) {
                to = from == 0 ? nodes.size() - 1 : 0;
            }
            int step = to >= from ? 1 : -1;
            for (int k = from; k != to + step; k += step) {
                if (out.isEmpty() || out.get(out.size() - 1) != nodes.get(k)) {
                    out.add(nodes.get(k));
                }
            }
            entry = nodes.get(to);
        }
        return out;
    }

    /** Returns the index of the last node all paths share from their start (the bifurcation), 0 if only the start. */
    /**
     * Counts how many nodes can be left off the end of every path where the paths run together.
     *
     * @param prefix what {@link #sharedPrefix} gave for the paths
     * @return how many nodes can be left off the end of every path, because the paths run together there: the
     * node where they come together stays
     */
    static int sharedSuffix(List<List<Node>> paths, int prefix) {
        int n = 0;
        while (true) {
            int next = n + 1;
            for (List<Node> p : paths) {
                List<Node> first = paths.get(0);
                if (p.size() - 1 - next <= prefix || first.size() - 1 - next <= prefix
                        || p.get(p.size() - 1 - next) != first.get(first.size() - 1 - next)
                        || p.get(p.size() - 1) != first.get(first.size() - 1)) {
                    return n;
                }
            }
            n = next;
        }
    }

    static int sharedPrefix(List<List<Node>> paths) {
        int n = 0;
        while (true) {
            int next = n + 1;
            for (List<Node> p : paths) {
                if (next >= p.size() || p.get(next) != paths.get(0).get(next)) {
                    return n;
                }
            }
            n = next;
        }
    }

    private static void addPoints(List<LatLon> points, List<Node> nodes) {
        for (Node n : nodes) {
            if (n.isLatLonKnown()) {
                points.add(n.getCoor());
            }
        }
    }

    /**
     * A small box around the end of the loaded roads: the OSM API returns every way with a node in the box, so all
     * the ways that join there come along.
     */
    static Bounds frontierBounds(Node endpoint) {
        return boxesAround(List.of(endpoint), STOP_BOX_METRES).get(0);
    }

    private boolean downloadAtFrontier(Node endpoint, Runnable resume) {
        if (!onFly || abort || endpoint == null || !endpoint.isLatLonKnown() || !downloadedFrontiers.add(endpoint)) {
            return false;
        }
        noteDownload(tr("Roads beyond the selected way"), 1, false,
            () -> tr("no loaded road goes on from the end of the white way"));
        downloadBounds(List.of(frontierBounds(endpoint)), tr("Roads beyond the selected way"), resume);
        return true;
    }

    /**
     * Returns the ends of {@code way} where the loaded roads stop: no other suitable way joins there, the end lies
     * outside the downloaded area (or no area is recorded, as after "Do all", which loads by id), and nothing was
     * downloaded around it yet. Downloads are costly: an end that other ways join needs none.
     */
    static List<Node> looseEnds(Relation route, Way way, Set<Node> downloadedAlready) {
        List<Node> out = new ArrayList<>();
        if (way == null || way.getDataSet() == null || way.getNodesCount() < 2) {
            return out;
        }
        Area area = way.getDataSet().getDataSourceArea();
        for (Node end : List.of(way.firstNode(), way.lastNode())) {
            if (out.contains(end) || !end.isLatLonKnown() || downloadedAlready.contains(end)
                    || (area != null && !end.isOutsideDownloadArea())) {
                continue;
            }
            boolean joined = end.getParentWays().stream()
                .anyMatch(p -> p != way && p.isUsable() && isWaySuitableForMode(route, p));
            if (!joined) {
                out.add(end);
            }
        }
        return out;
    }

    /** Downloads around the loose ends of {@code way}, if it has any and downloading on the fly is on; then {@code next}. */
    private void downloadLooseEnds(Way way, Runnable next) {
        List<Node> ends = onFly ? looseEnds(relation, way, downloadedFrontiers) : List.of();
        if (ends.isEmpty()) {
            next.run();
            return;
        }
        downloadedFrontiers.addAll(ends);
        noteDownload(tr("Roads joining the route"), ends.size(), false, () -> tr("{0} ends outside the downloaded "
            + "area and no other road joins it there yet", names(Collections.singletonList(way))));
        downloadBounds(boxesAround(ends, STOP_BOX_METRES), tr("Roads joining the route"), next);
    }

    /** Nodes whose parent ways were asked for already in this run. */
    private Set<Node> parentsAsked;

    /**
     * Returns the nodes of the white and the grey way that lie where nothing was downloaded yet (all of them when the
     * data has no downloaded area at all, as after loading by id). Ways that join there may be missing from the
     * data, so what the helper would offer at the gap is not the whole choice. New nodes, which the server does not
     * know, and nodes asked about before are left out.
     */
    static List<Node> undownloadedNodes(Way white, Way grey, Set<Node> askedAlready) {
        List<Node> out = new ArrayList<>();
        if (white == null || white.getDataSet() == null) {
            return out;
        }
        Area area = white.getDataSet().getDataSourceArea();
        for (Way way : grey == null || grey == white ? List.of(white) : List.of(white, grey)) {
            for (Node node : way.getNodes()) {
                if (!node.isNew() && node.isLatLonKnown() && !askedAlready.contains(node) && !out.contains(node)
                        && (area == null || !area.contains(node.lon(), node.lat()))) {
                    out.add(node);
                }
            }
        }
        return out;
    }

    /** Returns the Overpass query for all the ways that have one of {@code nodes}, with their nodes. */
    static String parentWaysQuery(List<Node> nodes) {
        return "[out:xml][timeout:60];node(id:" + nodes.stream().map(n -> Long.toString(n.getUniqueId()))
            .collect(Collectors.joining(",")) + ");way(bn);(._;>;);out meta;";
    }

    /**
     * Downloads all the ways that have one of {@code nodes} into the route's data, then runs {@code next} on the
     * event dispatch thread unless the helper was stopped. No area counts as downloaded for it: only those ways
     * arrive, not all there is around. If Overpass cannot be used, the areas around the nodes come from the OSM API.
     */
    void downloadParentWays(List<Node> nodes, String label, Runnable next) {
        if (!OverpassStatus.usable()) {
            downloadBounds(boxesAround(nodes, STOP_BOX_METRES), label, next);
            return;
        }
        DataSet target = relation.getDataSet();
        Bounds around = new Bounds(nodes.get(0).getCoor());
        nodes.forEach(node -> around.extend(node.getCoor()));
        new Notification(tr("Download started: {0}", label)).setIcon(JOptionPane.INFORMATION_MESSAGE)
            .setDuration(Notification.TIME_SHORT).show();
        Thread waiter = new Thread(() -> {
            DataSet answer = null;
            String error = null;
            try {
                answer = new OverpassDownloadReader(around, OverpassServer.url(),
                    parentWaysQuery(nodes)).parseOsm(org.openstreetmap.josm.gui.progress.NullProgressMonitor.INSTANCE);
            } catch (org.openstreetmap.josm.io.OsmTransferException | RuntimeException exception) {
                Logging.error(exception);
                error = OverpassStatus.shortMessage(String.valueOf(exception.getMessage()));
            }
            DataSet arrived = answer;
            String failure = error;
            SwingUtilities.invokeLater(() -> {
                if (abort) {
                    return;
                }
                if (failure != null || arrived == null) {
                    OverpassStatus.failed(String.valueOf(failure));
                    noteDownload(label, nodes.size(), false, () -> tr("Overpass failed: {0}", failure));
                    downloadBounds(boxesAround(nodes, STOP_BOX_METRES), label, next);
                    return;
                }
                // the primitives only: the answer's bounds must not count as a downloaded area
                new org.openstreetmap.josm.data.osm.DataSetMerger(target, arrived).merge();
                reportDownload(label, List.of());
                next.run();
            });
        }, "pt_assistant-download");
        waiter.setDaemon(true);
        waiter.start();
    }

    /**
     * Before a way across the gap is looked for: if the white or the grey way lies (partly) where nothing was
     * downloaded yet, gets all the ways that have one of their nodes there; then {@code next}.
     */
    private void downloadParentsAtGap(Way way, Runnable next) {
        if (parentsAsked == null) {
            parentsAsked = new HashSet<>();
        }
        List<Node> nodes = onFly ? undownloadedNodes(way, wayToReachAfterGap, parentsAsked) : List.<Node>of();
        if (nodes.isEmpty()) {
            next.run();
            return;
        }
        parentsAsked.addAll(nodes);
        Way grey = wayToReachAfterGap;
        noteDownload(tr("Ways at the gap"), 1, OverpassStatus.usable(), () -> trn(
            "{0} node of {1} lies where nothing was downloaded yet; all the ways that have it are fetched, so that "
                + "every road that joins there is known",
            "{0} nodes of {1} lie where nothing was downloaded yet; all the ways that have one of them are fetched, "
                + "so that every road that joins there is known",
            nodes.size(), nodes.size(), names(grey == null || grey == way ? List.of(way) : List.of(way, grey))));
        downloadParentWays(nodes, tr("Ways at the gap"), next);
    }

    void downloadAreaAroundWay(Way way, Node node1, Node node2) {
        if (abort)
            return;
        downloadParentsAtGap(way,
            () -> downloadLooseEnds(way, () -> findNextWayAfterDownload(way, node1, node2)));
    }

    void downloadAreaAroundWay(Way way) {
        if (abort)
            return;
        if (currentIndex >= members.size() - 1) {
            deleteExtraWays();
        } else {
            callNextWay(++currentIndex);
        }
    }

    void downloadAreaAroundWay(Way way, Way prevWay, List<Way> ways) {
        if (abort)
            return;

        if (previewSources.containsKey(way)) {
            goToNextWays(way, prevWay, ways);
        } else {
            downloadLooseEnds(way, () -> goToNextWays(way, prevWay, ways));
        }
    }

    void downloadAreaBeforeRemovalOption(List<Way> wayList, List<Integer> Int) {
        if (abort) {
            return;
        }

        if (!onFly) {
            displayWaysToRemove(Int);
            return;
        }

        downloadCounter = 0;

        activateRouteLayer();
        DownloadOsmTask task = new DownloadOsmTask();
        task.setZoomAfterDownload(false); // no jumping to each downloaded area

        BoundsUtils.createBoundsWithPadding(wayList, .4).ifPresent(area -> {
            noteDownload(tr("Area before removal"), 1, false, () -> tr("before {0} is offered for removal, the roads "
                + "around it are loaded, so you can see what the route could use instead", names(wayList)));
            Future<?> future = task.download(DEFAULT_DOWNLOAD_PARAMS, area, null);

            MainApplication.worker.submit(() -> {
                try {
                    NotificationUtils.downloadWithNotifications(future, tr("Area before removal"));
                    SwingUtilities.invokeLater(() -> {
                        if (!abort) {
                            displayWaysToRemove(Int);
                        }
                    });
                } catch (InterruptedException | ExecutionException e1) {
                    Logging.error(e1);
                }
            });
        });
    }

    boolean isRestricted(Way currentWay, Way previousWay, Node commonNode) {
        String violated = violatedRestriction(relation, currentWay, previousWay, commonNode);
        if (violated != null) {
            notice = violated;
            return true;
        }
        return false;
    }

    static String violatedRestriction(Relation relation, Way currentWay, Way previousWay, Node commonNode) {
        Set<Relation> parentSet = OsmPrimitive.getParentRelations(previousWay.getNodes());
        if (parentSet == null || parentSet.isEmpty())
            return null;
        List<Relation> parentRelation = new ArrayList<>(parentSet);

        String[] restrictions = new String[] { "restriction", "restriction:bus", "restriction:psv",
                "restriction:trolleybus", "restriction:tram", "restriction:subway", "restriction:light_rail",
                "restriction:rail", "restriction:train" };

        parentRelation.removeIf(rel -> {
            if (rel.hasKey("except")) {
                String[] val = rel.get("except").split(";");
                for (String raw : val) {
                    String s = raw.trim();
                    if (relation.hasTag("route", s) || ("psv".equals(s) && isPsvRoute(relation)))
                        return true;
                }
            }

            if (!rel.hasTag("type", restrictions))
                return true;
            else if (rel.hasTag("type", "restriction") && rel.hasKey("restriction"))
                return false;
            else if (isPsvRoute(relation) && (rel.hasTag("type", "restriction:psv") || rel.hasKey("restriction:psv")))
                return false;
            else {
                final String routeValue = Optional.ofNullable(relation.get("route")).map(it -> "restriction:" + it).orElse("");
                for (String s : restrictions) {
                    if (routeValue.equals(s) && (rel.hasTag("type", s) || rel.hasKey(s)))
                        return false;
                }
                return true;
            }
        });

        // check for "only" kind of restrictions
        for (Relation r : parentRelation) {
            Collection<RelationMember> prevMemberList = r.getMembersFor(Collections.singletonList(previousWay));
            Collection<RelationMember> commonNodeList = r.getMembersFor(Collections.singletonList(commonNode));
            // commonNode is not the node involved in the restriction relation then just continue
            if (prevMemberList.isEmpty() || commonNodeList.isEmpty())
                continue;

            final String prevRole = prevMemberList.stream().findFirst().map(RelationMember::getRole).orElse(null);

            if (prevRole.equals("from")) {
                String[] acceptedTags = { "only_right_turn", "only_left_turn", "only_u_turn", "only_straight_on",
                        "only_entry", "only_exit" };
                for (String s : restrictions) {
                    // if we have any "only" type restrictions then the current way should be in the
                    // relation else it is restricted
                    if (r.hasTag(s, acceptedTags)) {
                        if (r.getMembersFor(Collections.singletonList(currentWay)).isEmpty()) {
                            for (String str : acceptedTags) {
                                if (r.hasTag(s, str))
                                    return str + " restriction violated";
                            }
                            return acceptedTags[0] + " restriction violated";
                        }
                    }
                }
            }
        }

        for (Relation r : parentRelation) {
            Collection<RelationMember> curMemberList = r.getMembersFor(Collections.singletonList(currentWay));
            Collection<RelationMember> prevMemberList = r.getMembersFor(Collections.singletonList(previousWay));

            if (curMemberList.isEmpty() || prevMemberList.isEmpty())
                continue;

            final String curRole = curMemberList.stream().findFirst().map(RelationMember::getRole).orElse(null);
            final String prevRole = prevMemberList.stream().findFirst().map(RelationMember::getRole).orElse(null);

            if ("to".equals(curRole) && "from".equals(prevRole)) {
                final String[] acceptedTags = { "no_right_turn", "no_left_turn", "no_u_turn", "no_straight_on",
                        "no_entry", "no_exit" };
                for (String s : restrictions) {
                    if (r.hasTag(s, acceptedTags)) {
                        for (String str : acceptedTags) {
                            if (r.hasTag(s, str))
                                return str + " restriction violated";
                        }
                        return acceptedTags[0] + " restriction violated";
                    }
                }
            }
        }

        return null;
    }

    boolean isWaySuitableForOtherModes(Way way) {
        return isWaySuitableForMode(relation, way);
    }

    static boolean isWaySuitableForMode(Relation relation, Way way) {
        return StopWayFinder.isWaySuitableForMode(relation, way);
    }

    static boolean isCandidateBlockedByOnewayOrSplitRoundabout(
            Relation relation, Way currentWay, Node node, Way candidate) {
        if (WayUtils.isNonSplitRoundAbout(candidate)) {
            return false;
        }
        if (WayUtils.isOneWay(candidate) && !checkOneWaySatisfiability(relation, candidate, node)) {
            return true;
        }
        return WayUtils.isRoundabout(candidate)
                && WayUtils.findNumberOfCommonFirstLastNodes(currentWay, candidate) == 1
                && candidate.lastNode().equals(node);
    }

    boolean checkOneWaySatisfiability(Way way, Node node) {
        return checkOneWaySatisfiability(relation, way, node);
    }

    private static boolean isPsvRoute(Relation route) {
        return route.hasTag("route", "bus", "coach", "trolleybus", "tram");
    }

    static boolean checkOneWaySatisfiability(Relation relation, Way way, Node node) {
        if (way.isClosed()) {
            // it starts and ends at the same node: from there it can be driven in its direction
            return true;
        }
        String[] acceptedTags = new String[] { "yes", "designated" };

        if (((way.hasTag("oneway:bus", acceptedTags) && RouteUtils.isBusRoute(relation))
                || (way.hasTag("oneway:trolleybus", acceptedTags) && relation.hasTag("route", "trolleybus"))
                || (way.hasTag("oneway:psv", acceptedTags) && isPsvRoute(relation)
                        && !(RouteUtils.isBusRoute(relation) && way.hasTag("oneway:bus", "no"))
                        && !(relation.hasTag("route", "trolleybus") && way.hasTag("oneway:trolleybus", "no"))))
                && way.lastNode().equals(node))
            return false;

        int direction = RouteUtils.isOnewayForPublicTransport(way, relation);
        return !(direction == 1 && way.lastNode().equals(node))
                && !(direction == -1 && way.firstNode().equals(node));
    }

    Node getOtherNode(Way way, Node currentNode) {
        if (way.firstNode().equals(currentNode))
            return way.lastNode();
        else
            return way.firstNode();
    }

    void displayFixVariants(List<Way> fixVariants) {
        displayFixVariants(fixVariants, null, Collections.emptyList(), null, null, null);
    }

    private void displayFixVariantsWithBlockedOneways(
            List<Way> fixVariants, List<Way> blockedWays, Way way, Node node1, Node node2) {
        String infoText = buildRemovalPromptInfo(ONEWAY_CONFLICT, blockedWays);
        displayFixVariants(fixVariants, infoText, blockedWays, way, node1, node2);
    }

    void displayFixVariants(
            List<Way> fixVariants, String infoText, List<Way> blockedWays, Way way, Node node1, Node node2) {
        // find the letters of the fix variants:
        char alphabet = 'A';
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        final List<Character> allowedCharacters = new ArrayList<>();
        if (numeric) {
            alphabet = '1';
            allowedCharacters.add('7');
            if (showOption0)
                allowedCharacters.add('0');
            allowedCharacters.add('8');
            allowedCharacters.add('9');
        } else {
            allowedCharacters.add('S');
            if (showOption0)
                allowedCharacters.add('W');
            allowedCharacters.add('V');
            allowedCharacters.add('Q');
        }

        List<ProposalLines.Proposal> proposals = new ArrayList<>();
        for (int i = 0; i < 5 && i < fixVariants.size(); i++) {
            allowedCharacters.add(alphabet);
            proposals.add(new ProposalLines.Proposal(alphabet, ColorPalette.FIVE_COLORS.get(i),
                pathNodes(entryOf(fixVariants.get(i)), List.of(fixVariants.get(i)), wayToReachAfterGap)));
            alphabet++;
        }

        final KeyListener[] holder = new KeyListener[1];
        List<ChoiceOption> extraOptions = buildOnewayExceptionOptions(
                numeric, allowedCharacters, blockedWays, way, node1, node2, holder);

        // remove any existing temporary layer
        removeTemporarylayers();

        if (abort)
            return;

        // zoom to problem:
        zoomToProposals(fixVariants.stream().map(w -> List.of(w)).collect(Collectors.toList()), fixVariants);

        // display the fix variants:
        temporaryLayer = MendRelationOverlay.proposalsLayer(proposals, DrivingSide.isLeftHand(relation),
            () -> currentWay == null ? List.of() : findCurrentEdge(), () -> wayToReachAfterGap, CURRENT_WAY_COLOR, NEXT_WAY_COLOR);
        MainApplication.getMap().mapView.addTemporaryLayer(temporaryLayer);

        List<List<Way>> candidates = fixVariants.stream()
            .limit(5)
            .map(Collections::singletonList)
            .toList();
        holder[0] = installChoicePrompt(
            numeric,
            allowedCharacters,
            candidates,
            infoText,
            extraOptions,
            idx -> getNextWayAfterSelection(Collections.singletonList(fixVariants.get(idx))),
            this::backtrackCurrentEdge
        );
    }

    void displayBacktrackFixVariant(List<Way> fixVariants, int idx1) {
        char alphabet = 'A';
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        final List<Character> allowedCharacters = new ArrayList<>();
        if (numeric) {
            alphabet = '1';
            allowedCharacters.add('7');
            if (showOption0)
                allowedCharacters.add('0');
            allowedCharacters.add('8');
            allowedCharacters.add('9');
        } else {
            allowedCharacters.add('S');
            if (showOption0)
                allowedCharacters.add('W');
            allowedCharacters.add('V');
            allowedCharacters.add('Q');
        }

        List<ProposalLines.Proposal> proposals = new ArrayList<>();
        for (int i = 0; i < 5 && i < fixVariants.size(); i++) {
            allowedCharacters.add(alphabet);
            proposals.add(new ProposalLines.Proposal(alphabet, ColorPalette.FIVE_COLORS.get(i),
                pathNodes(currentNode, List.of(fixVariants.get(i)), wayToReachAfterGap)));
            alphabet++;
        }

        // remove any existing temporary layer
        removeTemporarylayers();

        if (abort)
            return;

        // zoom to problem:
        zoomToProposals(fixVariants.stream().map(w -> List.of(w)).collect(Collectors.toList()), fixVariants);

        // display the fix variants:
        temporaryLayer = MendRelationOverlay.proposalsLayer(proposals, DrivingSide.isLeftHand(relation),
            () -> currentWay == null ? List.of() : List.of(currentWay), () -> wayToReachAfterGap, CURRENT_WAY_COLOR, NEXT_WAY_COLOR);
        MainApplication.getMap().mapView.addTemporaryLayer(temporaryLayer);

        List<List<Way>> candidates = fixVariants.stream()
            .limit(5)
            .map(Collections::singletonList)
            .toList();
        installChoicePrompt(
            numeric,
            allowedCharacters,
            candidates,
            idx -> applyBacktrackChoice(fixVariants.get(idx)),
            () -> backTrack(currentWay, idx1 + 1)
        );
    }

    void backtrackCurrentEdge() {
        stretchOffer = null;
        turnOffer = null;
        // going back along the way means looking at the roads that leave it: all of them have to be loaded
        if (parentsDownloaded == null) {
            parentsDownloaded = new HashSet<>();
        }
        if (currentWay == null || !parentsDownloaded.add(currentWay)) {
            backtrackAlongCurrentEdge();
            return;
        }
        List<Bounds> boxes = TrackRoads.boxesAlong(currentWay, PARENT_BOX_METRES);
        if (boxes.isEmpty()) {
            backtrackAlongCurrentEdge();
            return;
        }
        noteDownload(tr("Roads along {0}", names(Collections.singletonList(currentWay))), boxes.size(), false,
            () -> tr("going back along it means choosing among the roads that leave it, and some may not be loaded"));
        downloadBounds(boxes, tr("Roads along {0}", names(Collections.singletonList(currentWay))),
            this::backtrackAlongCurrentEdge);
    }

    /** How far around the nodes of the white way its parent ways are downloaded when going back along it. */
    static final double PARENT_BOX_METRES = 15;

    void backtrackAlongCurrentEdge() {
        Way backTrackWay = currentWay;
        Way way = backTrackWay;
        backNodes = way.getNodes();
        if (currentNode == null) {
            currentNode = currentWay.lastNode();
        }
        if (currentNode.equals(way.lastNode())) {
            Collections.reverse(backNodes);
        }
        int idx = 1;
        previousCurrentNode = currentNode;
        backTrack(currentWay, idx);
    }

    public void backTrack(Way way, int idx) {
        if (idx >= backNodes.size() - 1) {
            currentNode = previousCurrentNode;
            callNextWay(currentIndex);
            return;
        }
        Node nod = backNodes.get(idx);
        if (way.isInnerNode(nod)) {
            List<Way> fixVariants = backtrackVariants(way, nod);
            currentNode = nod;
            if (fixVariants.size() > 0) {
                displayBacktrackFixVariant(fixVariants, idx);
            } else {
                backTrack(way, idx + 1);
            }
        }
    }

    /**
     * The ways option 8 offers at an inner node of the way being backtracked. A way that merely crosses at that
     * node is offered as the pieces it would be split into, so it can be joined to the current way.
     */
    List<Way> backtrackVariants(Way current, Node nod) {
        List<Way> fixVariants = new ArrayList<>();
        for (Way w : new ArrayList<>(nod.getParentWays())) {
            if (w.equals(current) || w.equals(currentWay)) {
                continue;
            }
            if (w.isFirstLastNode(nod) || WayUtils.isRoundabout(w)) {
                if (isBacktrackVariant(w, nod)) {
                    fixVariants.add(w);
                }
                continue;
            }
            for (Way piece : previewPieces(w, nod, wayToReachAfterGap)) {
                if (isBacktrackVariant(piece, nod)) {
                    previewSources.put(piece, w);
                    fixVariants.add(piece);
                }
            }
        }
        return fixVariants;
    }

    /**
     * After a way was split, the relation must hold exactly one of its parts. JOSM keeps the original way object
     * for one part, so the original member may be the part that was <em>not</em> wanted, and the editor can end up
     * with several parts. Keeps {@code keep} at the position of the first part and removes all other parts.
     */
    void keepOnlyPart(Way keep, Collection<Way> parts) {
        if (keep == null || parts == null || parts.isEmpty()) {
            return;
        }
        int first = -1;
        for (int i = 0; i < members.size(); i++) {
            if (isRouteWayMember(members.get(i)) && parts.contains(members.get(i).getWay())) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return;
        }
        boolean keepPresent = members.stream().anyMatch(m -> isRouteWayMember(m) && m.getWay() == keep);
        journal().reasoned(HelperJournal.Kind.DECISION, () -> trn(
            "Of the {0} part of the split way, the route keeps the one it travels ({1} m)",
            "Of the {0} parts of the split way, the route keeps the one it travels ({1} m)",
            parts.size(), parts.size(), Math.round(keep.getLength())));
        for (int i = members.size() - 1; i >= 0; i--) {
            RelationMember m = members.get(i);
            if (isRouteWayMember(m) && m.getWay() != keep && parts.contains(m.getWay())) {
                memberTableModel.remove(row(i));
                members.remove(i);
                waysAlreadyPresent.remove(m.getWay());
                if (i < first) {
                    first--;
                }
            }
        }
        if (!keepPresent) {
            // the part takes the place of the way that was split: nothing new for the journal
            int before = first - 1;
            journal().quietly(() -> addNewWays(Collections.singletonList(keep), before));
        }
    }

    /**
     * Chooses which part of a split way belongs to the route: the one that is connected to the route way just
     * before it (the way that is painted white), otherwise the one that does not contain the exit node.
     */
    Way partConnectedToPreviousMember(List<Way> parts, int index, Node exit) {
        int prevIndex = getPreviousWayIndex(index);
        if (prevIndex >= 0) {
            Way prev = members.get(prevIndex).getWay();
            List<Way> connected = parts.stream()
                    .filter(part -> part != prev && WayUtils.findNumberOfCommonFirstLastNodes(part, prev) > 0)
                    .collect(Collectors.toList());
            if (connected.size() == 1) {
                return connected.get(0);
            }
        }
        return parts.stream().filter(part -> exit == null || !part.containsNode(exit)).findFirst().orElse(null);
    }

    /**
     * Looks back along the ways just before the white way for one that the next way merely crosses. Turning
     * off there (splitting both ways) and dropping the ways in between is offered as the first proposal.
     * @return the part of the next way to turn into, or null when there is no such crossing
     */
    Way findLookBackTurn(Way white) {
        Way target = wayToReachAfterGap;
        if (target == null || WayUtils.isRoundabout(target) || currentIndex < 0 || currentIndex >= members.size()
                || members.get(currentIndex).getWay() != white) {
            return null;
        }
        int later = currentIndex;
        int steps = 0;
        for (int e = getPreviousWayIndex(currentIndex); e >= 0 && steps < 4; e = getPreviousWayIndex(e), steps++) {
            Way earlier = members.get(e).getWay();
            Way after = members.get(later).getWay();
            if (WayUtils.findNumberOfCommonFirstLastNodes(earlier, after) == 0) {
                return null;
            }
            later = e;
            // on the way back out of a spoon the next way is one the route came in on: no turn from it onto itself
            if (earlier.isClosed() || WayUtils.isRoundabout(earlier) || earlier == target) {
                continue;
            }
            Node connected = connectionToPreviousMember(e);
            for (Node junction : earlier.getNodes()) {
                if (!earlier.isInnerNode(junction) || !target.containsNode(junction)) {
                    continue;
                }
                if (connected != null && !canTravel(earlier, connected, junction)) {
                    continue;
                }
                if (isRestricted(target, earlier, junction)) {
                    continue;
                }
                for (Way piece : previewPieces(target, junction, target)) {
                    if (piece.isFirstLastNode(junction) && isWaySuitableForMode(relation, piece)
                            && !isCandidateBlockedByOnewayOrSplitRoundabout(relation, earlier, junction, piece)) {
                        previewSources.put(piece, target);
                        lookBackAnchors.put(List.of(piece), e);
                        return piece;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Finds a local connection to the next route member through at most two intervening open roads.
     * Keep the ordinary endpoint routing for gaps that do not require a split.
     */
    private List<Way> findSplitBridge(Way current, Node exit, Node otherExit) {
        Way target = wayToReachAfterGap;
        if (!isOpenRouteWay(target)) {
            return Collections.emptyList();
        }
        List<Way> bridge = findSplitBridge(current, exit, target);
        if (bridge.isEmpty() && otherExit != null) {
            bridge = findSplitBridge(current, otherExit, target);
        }
        if (!bridge.isEmpty()) {
            return bridge;
        }

        Way later = current;
        for (int index = getPreviousWayIndex(currentIndex), steps = 0; index >= 0 && steps < 4;
                index = getPreviousWayIndex(index), steps++) {
            Way earlier = members.get(index).getWay();
            Node earlierExit = WayUtils.findCommonFirstLastNode(earlier, later, null).orElse(null);
            if (earlierExit == null) {
                break;
            }
            Node earlierEntry = connectionToPreviousMember(index);
            if (earlier != target && !earlierExit.equals(earlierEntry)) {
                bridge = findSplitBridge(earlier, earlierExit, target);
                if (!bridge.isEmpty()) {
                    lookBackAnchors.put(bridge, index);
                    return bridge;
                }
            }
            later = earlier;
        }
        return Collections.emptyList();
    }

    private List<Way> findSplitBridge(Way start, Node exit, Way target) {
        return findSplitBridge(start, exit, target, path -> true);
    }

    /**
     * The road filling the current gap can pass the actual turn before reaching the next listed way.
     * Offer the earlier turn if it reaches the following member, while keeping the straight choice.
     */
    private List<Way> findTurnBeforeNextMember(Way start, Node exit, Node otherExit, List<Way> ordinaryChoices) {
        if (ordinaryChoices.isEmpty() || currentIndex < 0 || currentIndex >= members.size()) {
            return Collections.emptyList();
        }
        int nextMember = getNextWayIndex(currentIndex);
        int followingIndex = getNextWayIndex(nextMember);
        Way next = wayToReachAfterGap;
        if (followingIndex >= members.size() || !isOpenRouteWay(next) || members.get(nextMember).getWay() != next
                || members.get(currentIndex).getWay() != start
                || members.stream().anyMatch(member -> member.isNode() && PTStop.isPTStop(member)
                        && next.containsNode(member.getNode()))) {
            return Collections.emptyList();
        }
        Way following = members.get(followingIndex).getWay();
        if (!isOpenRouteWay(following) || WayUtils.findNumberOfCommonFirstLastNodes(next, following) > 0) {
            return Collections.emptyList();
        }
        Map<Way, Node> nextEntries = new HashMap<>();
        for (Way candidate : ordinaryChoices) {
            Node entry = WayUtils.findCommonFirstLastNode(candidate, next, null).orElse(null);
            if (isOpenRouteWay(candidate) && entry != null && checkOneWaySatisfiability(next, entry)
                    && violatedRestriction(relation, next, candidate, entry) == null) {
                nextEntries.put(candidate, entry);
            }
        }
        if (nextEntries.isEmpty()) {
            return Collections.emptyList();
        }
        List<Way> turn = findSplitBridge(start, exit, following,
                path -> turnsBeforeMember(path.get(0), exit, nextEntries));
        if (turn.isEmpty() && otherExit != null) {
            turn = findSplitBridge(start, otherExit, following,
                    path -> turnsBeforeMember(path.get(0), otherExit, nextEntries));
        }
        if (!turn.isEmpty()) {
            bypassedMembers.put(turn, nextMember);
        }
        return turn;
    }

    private boolean turnsBeforeMember(Way span, Node entry, Map<Way, Node> nextEntries) {
        Way source = previewSources.get(span);
        Node nextEntry = nextEntries.get(source);
        if (nextEntry == null || !span.isFirstLastNode(entry)) {
            return false;
        }
        Node turn = getOtherNode(span, entry);
        return source.isInnerNode(turn) && !span.containsNode(nextEntry) && canTravel(source, turn, nextEntry);
    }

    private List<Way> findSplitBridge(Way start, Node exit, Way target, Predicate<List<Way>> accept) {
        if (!isOpenRouteWay(start) || exit == null || !start.isFirstLastNode(exit)) {
            return Collections.emptyList();
        }
        Node entry = getOtherNode(start, exit);
        if (!canTravel(start, entry, exit)) {
            return Collections.emptyList();
        }
        List<List<Way>> paths = new ArrayList<>();
        for (Node junction : start.getNodes()) {
            if (!junction.equals(entry)) {
                collectSplitBridges(start, start, junction, target, 2, !junction.equals(exit), paths);
            }
        }
        return paths.stream().filter(accept)
                .min(Comparator.comparingDouble(path -> path.stream().mapToDouble(Way::getLength).sum()))
                .orElseGet(Collections::emptyList);
    }

    private void collectSplitBridges(Way start, Way from, Node junction, Way target, int remaining,
            boolean requiresSplit, List<List<Way>> paths) {
        if (from != start && target.containsNode(junction)
                && violatedRestriction(relation, target, from, junction) == null) {
            if (target.isFirstLastNode(junction)) {
                if (requiresSplit && checkOneWaySatisfiability(target, junction)) {
                    paths.add(Collections.emptyList());
                }
            } else {
                for (Way piece : previewPieces(target, junction, target)) {
                    if (checkOneWaySatisfiability(piece, junction)) {
                        previewSources.put(piece, target);
                        paths.add(List.of(piece));
                    }
                }
            }
            if (!paths.isEmpty()) {
                return;
            }
        }
        if (remaining == 0) {
            return;
        }
        for (Way candidate : junction.getParentWays()) {
            if (candidate == target || candidate == from || candidate == start || !isOpenRouteWay(candidate)
                    || waysAlreadyPresent.containsKey(candidate)
                    || violatedRestriction(relation, candidate, from, junction) != null) {
                continue;
            }
            List<Node> nodes = candidate.getNodes();
            int entry = nodes.indexOf(junction);
            int first = checkOneWaySatisfiability(candidate, candidate.lastNode()) ? 0 : entry + 1;
            int last = checkOneWaySatisfiability(candidate, candidate.firstNode()) ? nodes.size() : entry;
            for (int i = first; i < last; i++) {
                Node next = nodes.get(i);
                if (next.equals(junction) || (from == start && start.containsNode(next))) {
                    continue;
                }
                boolean partial = !candidate.isFirstLastNode(junction) || !candidate.isFirstLastNode(next);
                List<List<Way>> continuations = new ArrayList<>();
                collectSplitBridges(start, candidate, next, target, remaining - 1, requiresSplit || partial, continuations);
                if (!continuations.isEmpty()) {
                    // Materialize the chosen span exactly, including when it is a whole way.
                    Way segment = new Way();
                    segment.setNodes(nodes.subList(Math.min(entry, i), Math.max(entry, i) + 1));
                    segment.setKeys(candidate.getKeys());
                    previewSources.put(segment, candidate);
                    for (List<Way> continuation : continuations) {
                        List<Way> path = new ArrayList<>();
                        path.add(segment);
                        path.addAll(continuation);
                        paths.add(path);
                    }
                }
            }
        }
    }

    private List<Way> findGpxPath(Way start, Node exit, Node otherExit) {
        List<Way> path = findGpxPath(start, exit, wayToReachAfterGap);
        if (path.isEmpty() && otherExit != null) {
            path = findGpxPath(start, otherExit, wayToReachAfterGap);
        }
        return path;
    }

    /**
     * Follows the GPX track from {@code exit} over the loaded roads to the next member: the cheapest way along the
     * roads that lie on the track and are driven in its direction. Roads are split where the track leaves them.
     *
     * @return the ways to insert (parts of roads, for the ones that are only partly driven), or an empty list when
     *     there is no GPX track, or no way along it to {@code target}
     */
    List<Way> findGpxPath(Way start, Node exit, Way target) {
        return GpxPathFinder.findGpxPath(
            gpxGuide, relation, members, currentIndex, start, exit, target,
            waysAlreadyPresent, previewSources, this::enterTargetAt
        );
    }

    /** Returns the part of {@code target} that is entered at {@code node} (none when it is entered as a whole), or null. */
    private List<Way> enterTargetAt(Way target, Node node) {
        if (target.isFirstLastNode(node)) {
            return checkOneWaySatisfiability(target, node) ? new ArrayList<>() : null;
        }
        for (Way piece : previewPieces(target, node, target)) {
            if (checkOneWaySatisfiability(piece, node)) {
                previewSources.put(piece, target);
                return new ArrayList<>(List.of(piece));
            }
        }
        return null;
    }

    /** Returns the distance in metres from {@code point} to the stretch {@code a}-{@code b}. */
    static double distanceToSegment(LatLon point, LatLon a, LatLon b) {
        return GpxPathFinder.distanceToSegment(point, a, b);
    }

    private boolean isOpenRouteWay(Way way) {
        return way != null && way.isUsable() && way.getNodesCount() >= 2 && !way.isClosed()
                && !WayUtils.isRoundabout(way) && isWaySuitableForMode(relation, way);
    }

    /** The end node that the way at {@code index} shares with the route way before it, or null. */
    private Node connectionToPreviousMember(int index) {
        int prev = getPreviousWayIndex(index);
        if (prev < 0) {
            return null;
        }
        Way way = members.get(index).getWay();
        if (isTwinOf(way, members.get(prev).getWay())) {
            Node exit = inferExitNodeFromPrevious(members, index, way);
            return exit == null ? null : getOtherNode(way, exit);
        }
        return WayUtils.findCommonFirstLastNode(way, members.get(prev).getWay(), null).orElse(null);
    }

    /** Whether the way can be driven from {@code from} to {@code to}. */
    private boolean canTravel(Way way, Node from, Node to) {
        List<Node> nodes = way.getNodes();
        int first = nodes.indexOf(from);
        int last = nodes.indexOf(to);
        return first >= 0 && last >= 0 && first != last
                && checkOneWaySatisfiability(way, first < last ? way.firstNode() : way.lastNode());
    }

    /** Makes the way at {@code index} the white way again, dropping the route ways after it up to the next way. */
    private void rewindTo(int index) {
        int target = getNextWayIndex(currentIndex);
        Way way = members.get(index).getWay();
        Way later = members.get(getNextWayIndex(index)).getWay();
        Node exit = WayUtils.findCommonFirstLastNode(way, later, null).orElse(null);
        List<Way> dropped = new ArrayList<>();
        for (int k = target - 1; k > index; k--) {
            if (isRouteWayMember(members.get(k))) {
                dropped.add(0, members.get(k).getWay());
                memberTableModel.remove(k);
                members.remove(k);
            }
        }
        noteRemoved(dropped, () -> tr("the turn you chose is taken earlier, at {0}; these ways came after that turn",
            names(Collections.singletonList(way))));
        waysAlreadyPresent.clear();
        getListOfAllWays();
        currentIndex = index;
        currentWay = way;
        previousWay = null;
        Node connected = connectionToPreviousMember(index);
        currentNode = connected == null ? exit : getOtherNode(way, connected);
        noLinkToPreviousWay = false;
    }

    /** Applies a way chosen from the option 8 (backtrack) proposals. */
    void applyBacktrackChoice(Way variant) {
        Way chosen = materializePreviewPiece(variant);
        if (chosen == null) {
            return;
        }
        List<Way> chosenParts = pendingSplitParts;
        findWayAfterChunk(currentWay);
        pendingSplitParts = chosenParts;
        getNextWayAfterBackTrackSelection(chosen);
    }

    private boolean isBacktrackVariant(Way w, Node nod) {
        boolean bus = RouteUtils.isBusRoute(relation);
        boolean bicycle = relation.hasTag("route", "bicycle");
        if (!bus && !bicycle) {
            return false;
        }
        boolean suitable = bus ? WayUtils.isSuitableForBuses(w) : WayUtils.isSuitableForBicycle(w);
        if (!WayUtils.isOneWay(w) || w.firstNode().equals(nod)) {
            return suitable;
        }
        return bus ? RouteUtils.isOnewayForPublicTransport(w) == 0 : RouteUtils.isOnewayForBicycles(w) == 0;
    }

    public Way findWayAfterChunk(Way way) {
        int others = otherRelationsOf(way);
        SplitWayCommand result = splitMember(() -> SplitWayCommand.split(way, Collections.singletonList(currentNode),
                Collections.emptyList()));
        if (result == null) {
            return null;
        }
        noteSplit(way, others, () -> tr("the route turns off in the middle of this way; only the part it travels stays "
            + "in the route"));
        List<Way> parts = Stream.concat(Stream.of(result.getOriginalWay()), result.getNewWays().stream())
                .collect(Collectors.toList());
        Way kept = partConnectedToPreviousMember(parts, currentIndex, previousCurrentNode);
        if (kept == null) {
            kept = result.getOriginalWay();
        }
        keepOnlyPart(kept, parts);
        currentWay = kept;
        return kept;
    }

    private void findWayafterchunkRoundabout(final Way way) {
        int others = otherRelationsOf(way);
        final SplitWayCommand result = splitMember(() -> SplitWayCommand.splitWay(
            way,
            SplitWayCommand.buildSplitChunks(way, Collections.singletonList(currentNode)),
            Collections.emptyList(),
            wayChunks -> StreamSupport.stream(wayChunks.spliterator(), false)
                .filter(w -> w.containsNode(way.lastNode()))
                .findFirst()
                .orElse(null)
        ));
        if (result != null) {
            noteSplit(way, others, () -> tr("the route joins this way in the middle"));
        }
    }

    void listenForChoice(KeyListener keyListener) {
        // one question at a time: a key that answers this one must not answer an earlier one as well
        MainApplication.getMap().mapView.removeKeyListener(choiceKeys);
        choiceKeys = keyListener;
        MainApplication.getMap().mapView.addKeyListener(keyListener);
    }

    private void removeKeyListenerAndTemporaryLayer(KeyListener keyListener) {
        MainApplication.getMap().mapView.removeKeyListener(keyListener);
        MainApplication.getMap().mapView.removeTemporaryLayer(temporaryLayer);
        hideChoices();
    }

    private List<Way> findOnewayBlockedContinuations(Way way, Node node1, Node node2) {
        Set<Way> blocked = new LinkedHashSet<>();
        for (Node node : Arrays.asList(node1, node2)) {
            if (node == null) {
                continue;
            }
            for (Way candidate : node.getParentWays()) {
                if (candidate == null || candidate.equals(way) || candidate.equals(previousWay)) {
                    continue;
                }
                if (isWaySuitableForMode(relation, candidate)
                        && (!checkOneWaySatisfiability(relation, candidate, node)
                                || isCandidateBlockedByOnewayOrSplitRoundabout(relation, way, node, candidate))) {
                    blocked.add(candidate);
                }
            }
        }
        return new ArrayList<>(blocked);
    }

    private List<ChoiceOption> buildOnewayExceptionOptions(
            boolean numeric,
            List<Character> allowedCharacters,
            List<Way> blockedWays,
            Way way,
            Node node1,
            Node node2,
            KeyListener[] holder) {
        List<ChoiceOption> extraOptions = new ArrayList<>();
        if (way != null && !blockedWays.isEmpty() && relation != null && relation.hasKey("route")) {
            char exceptionKey = numeric
                    ? (allowedCharacters.contains('4') ? '6' : '4')
                    : (allowedCharacters.contains('C') ? 'O' : 'C');
            allowedCharacters.add(exceptionKey);
            extraOptions.add(new ChoiceOption(
                exceptionKey,
                tr("Add {0}=no to way", onewayExceptionKey(relation)),
                ColorPalette.YELLOW,
                () -> {
                    downloadCounter = 0;
                    nextIndex = true;
                    removeKeyListenerAndTemporaryLayer(holder[0]);
                    shorterRoutes = false;
                    UndoRedoHandler.getInstance().add(createOnewayExceptionCommand(relation, blockedWays));
                    noteOnewayException(blockedWays);
                    findNextWayAfterDownload(way, node1, node2);
                }
            ));
        }
        return extraOptions;
    }

    private void displayNoContinuationPrompt(
            String infoText, List<Way> blockedWays, Way way, Node node1, Node node2) {
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        List<Character> allowedCharacters = new ArrayList<>(numeric
                ? Arrays.asList('7', '8', '9')
                : Arrays.asList('S', 'V', 'Q'));
        if (showOption0) {
            allowedCharacters.add(numeric ? '0' : 'W');
        }
        final KeyListener[] holder = new KeyListener[1];
        List<ChoiceOption> extraOptions = buildOnewayExceptionOptions(
                numeric, allowedCharacters, blockedWays, way, node1, node2, holder);

        removeTemporarylayers();
        if (abort) {
            return;
        }
        zoomToDecisionArea(currentNode, blockedWays.isEmpty() ? Collections.singletonList(way) : blockedWays);
        temporaryLayer = MendRelationOverlay.proposalsLayer(List.of(), DrivingSide.isLeftHand(relation),
            () -> currentWay == null ? List.of() : findCurrentEdge(), () -> wayToReachAfterGap, CURRENT_WAY_COLOR, NEXT_WAY_COLOR);
        MainApplication.getMap().mapView.addTemporaryLayer(temporaryLayer);

        holder[0] = installChoicePrompt(
            numeric,
            allowedCharacters,
            Collections.emptyList(),
            infoText,
            extraOptions,
            idx -> {},
            this::backtrackCurrentEdge
        );
    }

    private KeyListener installChoicePrompt(
        boolean numeric,
        List<Character> allowedCharacters,
        List<List<Way>> candidates,
        IntConsumer onCandidateSelected,
        Runnable onBacktrack
    ) {
        return installChoicePrompt(numeric, allowedCharacters, candidates, null, Collections.emptyList(),
                onCandidateSelected, onBacktrack);
    }

    private KeyListener installChoicePrompt(
        boolean numeric,
        List<Character> allowedCharacters,
        List<List<Way>> candidates,
        String infoText,
        List<ChoiceOption> extraActions,
        IntConsumer onCandidateSelected,
        Runnable onBacktrack
    ) {
        KeyListener keyListener = new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                downloadCounter = 0;
                if (abort) {
                    removeKeyListenerAndTemporaryLayer(this);
                    return;
                }
                char typedKeyUpperCase = Character.toUpperCase(e.getKeyChar());
                Runnable keyAction = mapKeyActions().get(typedKeyUpperCase);
                if (keyAction != null && !allowedCharacters.contains(typedKeyUpperCase)) {
                    e.consume();
                    keyAction.run();
                    return;
                }
                if (allowedCharacters.contains(typedKeyUpperCase)) {
                    e.consume();
                    int idx = typedKeyUpperCase - 65;
                    if (numeric) {
                        if (typedKeyUpperCase <= 57) {
                            idx = typedKeyUpperCase - 49;
                        } else {
                            idx = typedKeyUpperCase - 97;
                        }
                    }
                    nextIndex = true;
                    if (typedKeyUpperCase == 'S' || typedKeyUpperCase == '7') {
                        removeKeyListenerAndTemporaryLayer(this);
                        shorterRoutes = false;
                        getNextWayAfterSelection(null);
                    } else if (typedKeyUpperCase == 'Q' || typedKeyUpperCase == '9') {
                        removeKeyListenerAndTemporaryLayer(this);
                        shorterRoutes = false;
                        removeCurrentEdge();
                    } else if (typedKeyUpperCase == 'W' || typedKeyUpperCase == '0') {
                        toggleTurnByTurn();
                        removeKeyListenerAndTemporaryLayer(this);
                        callNextWay(currentIndex);
                    } else if (typedKeyUpperCase == 'V' || typedKeyUpperCase == '8') {
                        removeKeyListenerAndTemporaryLayer(this);
                        shorterRoutes = false;
                        onBacktrack.run();
                    } else {
                        ChoiceOption matchedExtra = extraActions.stream()
                            .filter(opt -> Character.toUpperCase(opt.key()) == typedKeyUpperCase)
                            .findFirst()
                            .orElse(null);
                        if (matchedExtra != null) {
                            matchedExtra.onSelect().run();
                        } else {
                            removeKeyListenerAndTemporaryLayer(this);
                            shorterRoutes = false;
                            onCandidateSelected.accept(idx);
                        }
                    }
                }
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    e.consume();
                    onEscapeKeyPressed(this);
                }
            }
        };

        char duplicatesKey = duplicatesKey(numeric, allowedCharacters);
        // the key can differ from one choice to the next
        mapKeyActions().remove('6');
        mapKeyActions().remove('U');
        int duplicates = duplicateWayMembers(members).size();
        if (duplicates > 0) {
            mapKeyActions().put(duplicatesKey, () -> {
                removeKeyListenerAndTemporaryLayer(keyListener);
                removeDuplicateWays();
            });
        }

        char firstChar = numeric ? '1' : 'A';
        List<String> texts = candidates.stream().map(ways -> RoutingHelperChoicePanel.describeWays(ways) + gpxBadge(ways)
            + stretchBadge(ways) + pullUpBadge(ways)).toList();
        List<String> notes = ChoiceDifferences.notes(texts, candidates, candidates.stream().map(this::roadOf).toList(), firstChar);
        List<ChoiceOption> variantOptions = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size() && i < ColorPalette.FIVE_COLORS.size(); i++) {
            final int choiceIdx = i;
            char key = (char) (firstChar + i);
            variantOptions.add(new ChoiceOption(
                key,
                texts.get(i) + notes.get(i),
                ColorPalette.FIVE_COLORS.get(i),
                () -> {
                    downloadCounter = 0;
                    nextIndex = true;
                    removeKeyListenerAndTemporaryLayer(keyListener);
                    shorterRoutes = false;
                    onCandidateSelected.accept(choiceIdx);
                }
            ));
        }

        List<ChoiceOption> actionOptions = new ArrayList<>();
        actionOptions.add(new ChoiceOption(numeric ? '7' : 'S', trc("verb: leave this one out", "Skip"), null, () -> {
            downloadCounter = 0;
            nextIndex = true;
            removeKeyListenerAndTemporaryLayer(keyListener);
            shorterRoutes = false;
            getNextWayAfterSelection(null);
        }));
        actionOptions.add(new ChoiceOption(numeric ? '8' : 'V', tr("Backtrack"), null, () -> {
            downloadCounter = 0;
            nextIndex = true;
            removeKeyListenerAndTemporaryLayer(keyListener);
            shorterRoutes = false;
            onBacktrack.run();
        }));
        actionOptions.add(new ChoiceOption(numeric ? '9' : 'Q', trc("verb: take the way out of the route", "Remove"), null, () -> {
            downloadCounter = 0;
            nextIndex = true;
            removeKeyListenerAndTemporaryLayer(keyListener);
            shorterRoutes = false;
            removeCurrentEdge();
        }));
        if (showOption0) {
            actionOptions.add(new ChoiceOption(numeric ? '0' : 'W', turnByTurn ? trc("adjective, comparative: a longer way round", "Longer")
                : trc("adjective, comparative: a shorter way round", "Shorter"), null, () -> {
                downloadCounter = 0;
                nextIndex = true;
                toggleTurnByTurn();
                removeKeyListenerAndTemporaryLayer(keyListener);
                callNextWay(currentIndex);
            }));
        }
        actionOptions.addAll(extraActions);
        if (duplicates > 0) {
            actionOptions.add(new ChoiceOption(duplicatesKey, trn("Remove {0} duplicate", "Remove {0} duplicates",
                duplicates, duplicates), null, mapKeyActions().get(duplicatesKey)));
        }
        showProgress();
        showInEditor(currentIndex);
        actionOptions.add(new ChoiceOption('\u238B', tr("Cancel"), null, () -> onEscapeKeyPressed(keyListener)));

        RoutingHelperChoicePanel.showOnMap(new RoutingHelperChoicePanel(infoText, variantOptions, actionOptions,
            journal()));
        MainApplication.getMap().mapView.requestFocus();
        listenForChoice(keyListener);
        return keyListener;
    }

    /**
     * Returns the key of the button that removes the duplicates. With number keys it is 6, or U when the choice itself
     * uses 6 already, as it does for the oneway exception beside four or more ways: the other numbers can all be taken.
     */
    static char duplicatesKey(boolean numeric, List<Character> usedByChoice) {
        return numeric && !usedByChoice.contains('6') ? '6' : 'U';
    }

    /** Keys of buttons that are offered with every choice, beside those of the choice itself. */
    private Map<Character, Runnable> mapKeyActions;

    private Map<Character, Runnable> mapKeyActions() {
        if (mapKeyActions == null) {
            mapKeyActions = new HashMap<>();
        }
        return mapKeyActions;
    }

    /**
     * Returns the indices of the members that list a way of the route again: every occurrence after the first.
     * A way that is in a route twice is almost always a mistake.
     */
    static List<Integer> duplicateWayMembers(List<RelationMember> members) {
        Set<Way> seen = new HashSet<>();
        List<Integer> out = new ArrayList<>();
        for (int k = 0; k < members.size(); k++) {
            if (isRouteWayMember(members.get(k)) && !seen.add(members.get(k).getWay())) {
                out.add(k);
            }
        }
        return out;
    }

    /**
     * Removes every later occurrence of a way that is in the route more than once, and goes on from the white way.
     * Where a way was meant to be in the route twice, the gap this leaves is found again in the next run.
     */
    void removeDuplicateWays() {
        if (followStopChanges() == null) {
            stopOutOfStepWithEditor();
            return;
        }
        List<Integer> doubles = duplicateWayMembers(members);
        if (doubles.isEmpty()) {
            callNextWay(currentIndex);
            return;
        }
        List<Way> ways = new ArrayList<>();
        for (int k = doubles.size() - 1; k >= 0; k--) {
            int index = doubles.get(k);
            ways.add(0, members.get(index).getWay());
            memberTableModel.remove(row(index));
            members.remove(index);
            if (index <= currentIndex) {
                currentIndex--;
            }
        }
        journal().changed(HelperJournal.Kind.REMOVED, doubles.size(), trn(
            "Removed {0} member that listed a way a second time: {1}",
            "Removed {0} members that listed a way a second time: {1}", doubles.size(), doubles.size(),
            names(ways.stream().distinct().collect(Collectors.toList()))), HelperJournal.BY_MAPPER);
        save();
        currentNode = null;
        nextIndex = false;
        callNextWay(Math.max(0, currentIndex));
    }

    /**
     * Returns how far the route is, in a line: with a GPX track, the share of the track that the route's ways lie
     * on; without one, the share of the stretches between neighbouring stops that the route's ways connect. Null
     * when neither can be told.
     */
    String progressText() {
        if (gpxGuide != null) {
            double share = gpxGuide.coverage(StopLegConnector.routeWays(members));
            return Double.isNaN(share) ? null : tr("{0}% of the track is covered by the route''s ways",
                Math.round(share * 100));
        }
        int[] legs = StopLegConnector.connectedLegs(relation, members, stopWays());
        return legs[1] == 0 ? null : trn("{0} of {1} stretch between stops connected ({2}%)",
            "{0} of {1} stretches between stops connected ({2}%)", legs[1], legs[0], legs[1],
            Math.round(100.0 * legs[0] / legs[1]));
    }

    private void showProgress() {
        journal().progress(progressText());
    }

    /** Returns a marker for a candidate whose start follows the GPX track, otherwise an empty string. */
    /** Returns for the choice that moves members up: that these ways are in the route already, and from where. */
    private String pullUpBadge(List<Way> candidate) {
        PullUp move = pullUpOffer;
        return move == null || !candidate.equals(move.ways()) ? ""
            : " · " + tr("in the route already: move up from member {0}", move.first() + 1);
    }

    private String gpxBadge(List<Way> candidate) {
        int along = alongGpx(candidate);
        return along == 0 ? "" : along < 0 ? " " + tr("\u21C5 against GPX") : " " + tr("\u2713 GPX");
    }

    /** Returns 1 if the choice follows the GPX track, -1 if it is driven against it, and 0 if it is not on it. */
    private int alongGpx(List<Way> candidate) {
        if (gpxGuide == null || candidate.isEmpty()) {
            return 0;
        }
        if (candidate.size() > 1) {
            return gpxGuide.followsPath(candidate) ? 1 : 0;
        }
        Way first = candidate.get(0);
        Node entry = candidateEntries.getOrDefault(first, currentNode);
        if (!gpxGuide.follows(first, entry)) {
            return 0;
        }
        return gpxGuide.travelDirection(first, entry) < 0 ? -1 : 1;
    }

    /** Puts the choices that follow the GPX track first, and leaves the order as it is otherwise. */
    private void sortAlongGpxFirst(List<List<Way>> choices) {
        choices.sort(Comparator.comparingInt(choice -> alongGpx(choice) > 0 ? 0 : 1));
    }

    /** Returns the node at which a proposal starts that begins with this way; null if that is not known. */
    private Node entryOf(Way first) {
        Node entry = candidateEntries.getOrDefault(first, currentNode);
        if (entry != null && first.containsNode(entry)) {
            return entry;
        }
        return currentWay == null ? null : first.getNodes().stream().filter(currentWay::containsNode).findFirst().orElse(null);
    }

    void displayFixVariantsWithOverlappingWays(List<List<Way>> fixVariants) {
        // find the letters of the fix variants:
        char alphabet = 'A';
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        List<ProposalLines.Proposal> proposals = new ArrayList<>();
        final List<Character> allowedCharacters = new ArrayList<>();

        if (numeric) {
            alphabet = '1';
            allowedCharacters.add('7');
            if (showOption0)
                allowedCharacters.add('0');
            allowedCharacters.add('8');
            allowedCharacters.add('9');
        } else {
            allowedCharacters.add('S');
            if (showOption0)
                allowedCharacters.add('W');
            allowedCharacters.add('V');
            allowedCharacters.add('Q');
        }

        for (int i = 0; i < 5 && i < fixVariants.size(); i++) {
            allowedCharacters.add(alphabet);
            List<Way> ways = fixVariants.get(i);
            if (!ways.isEmpty()) {
                proposals.add(new ProposalLines.Proposal(alphabet, ColorPalette.FIVE_COLORS.get(i),
                    pathNodes(entryOf(ways.get(0)), ways, endOf(ways))));
            }
            alphabet++;
        }

        // remove any existing temporary layer
        removeTemporarylayers();

        if (abort)
            return;

        // zoom to problem:
        zoomToProposals(fixVariants, fixVariants.stream().flatMap(Collection::stream).collect(Collectors.toList()));

        // display the fix variants:
        temporaryLayer = MendRelationOverlay.proposalsLayer(proposals, DrivingSide.isLeftHand(relation),
            this::findCurrentEdge, this::greyWay, CURRENT_WAY_COLOR, NEXT_WAY_COLOR);
        MainApplication.getMap().mapView.addTemporaryLayer(temporaryLayer);

        List<List<Way>> candidates = fixVariants.stream().limit(5).toList();
        installChoicePrompt(
            numeric,
            allowedCharacters,
            candidates,
            idx -> getNextWayAfterSelection(fixVariants.get(idx)),
            this::backtrackCurrentEdge
        );
    }

    void displayWaysToRemove(List<Integer> wayIndices) {

        // find the letters of the fix variants:
        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        final List<Character> allowedCharacters = new ArrayList<>();

        if (numeric) {
            allowedCharacters.add('1');
            allowedCharacters.add('2');
            allowedCharacters.add('3');
        } else {
            allowedCharacters.add('A');
            allowedCharacters.add('B');
            allowedCharacters.add('R');
        }

        ProposalLines.OnRoad removal = new ProposalLines.OnRoad(numeric ? '1' : 'A', ColorPalette.BROWN,
            wayIndices.stream().map(i -> members.get(i).getWay().getNodes()).toList());

        if (canAddBusOnewayException(relation, notice)) {
            if (numeric) {
                allowedCharacters.add('4');
            } else {
                allowedCharacters.add('C');
            }
        }

        // remove any existing temporary layer
        removeTemporarylayers();

        if (abort)
            return;

        // zoom to problem:
        final Collection<OsmPrimitive> waysToZoom = new ArrayList<>();

        for (Integer i : wayIndices) {
            waysToZoom.add(members.get(i).getWay());
        }

        if (GuidedZoom.enabled() && !waysToZoom.isEmpty()) {
            GuidedZoom.start(waysToZoom, 1); // the ways to remove, and one step out
        } else {
            AutoScaleAction.zoomTo(waysToZoom);
        }

        // display the fix variants:
        temporaryLayer = MendRelationOverlay.removeLayer(removal, () -> currentWay, CURRENT_WAY_COLOR);
        MainApplication.getMap().mapView.addTemporaryLayer(temporaryLayer);

        final KeyListener[] keyListenerHolder = new KeyListener[1];
        KeyListener keyListener = new KeyListener() {
            @Override
            public void keyTyped(KeyEvent e) {
                // Unused
            }

            @Override
            public void keyPressed(KeyEvent e) {
                downloadCounter = 0;
                if (abort) {
                    removeKeyListenerAndTemporaryLayer(this);
                    return;
                }
                char typedKeyUpperCase = Character.toUpperCase(e.getKeyChar());
                if (allowedCharacters.contains(typedKeyUpperCase)) {
                    e.consume();
                    acceptRemovalChoice(wayIndices, typedKeyUpperCase, this);
                }
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    e.consume();
                    onEscapeKeyPressed(this);
                }
            }

            @Override
            public void keyReleased(KeyEvent e) {
                // Unused
            }
        };
        keyListenerHolder[0] = keyListener;

        final List<RouteFixVariant> fixVariants = new ArrayList<>();
        fixVariants.add(RouteFixVariant.REMOVE_WAYS);
        fixVariants.add(RouteFixVariant.NOT_REMOVE_WAYS);
        fixVariants.add(RouteFixVariant.REMOVE_WAYS_WITH_PREVIOUS_WAY);
        if (canAddBusOnewayException(relation, notice)) {
            fixVariants.add(RouteFixVariant.ADD_ONEWAY_VEHICLE_NO_TO_WAY);
        }

        List<ChoiceOption> actionOptions = new ArrayList<>(fixVariants.size() + 1);
        for (RouteFixVariant variant : fixVariants) {
            char key = numeric ? variant.getNumericCharacter() : variant.getAlphabeticCharacter();
            actionOptions.add(new ChoiceOption(
                key,
                variant.getDescription(this),
                variant.getColor(this),
                () -> acceptRemovalChoice(wayIndices, key, keyListenerHolder[0])
            ));
        }
        actionOptions.add(new ChoiceOption('\u238B', tr("Cancel"), null, () -> onEscapeKeyPressed(keyListenerHolder[0])));

        List<Way> editedWays = wayIndices.stream().map(i -> members.get(i).getWay()).collect(Collectors.toList());
        String infoText = buildRemovalPromptInfo(notice, editedWays);
        showInEditor(wayIndices.isEmpty() ? currentIndex : wayIndices.get(0));
        RoutingHelperChoicePanel.showOnMap(new RoutingHelperChoicePanel(infoText, Collections.emptyList(), actionOptions,
            journal()));
        MainApplication.getMap().mapView.requestFocus();
        listenForChoice(keyListener);
    }

    private void acceptRemovalChoice(List<Integer> wayIndices, char choiceKey, KeyListener listener) {
        downloadCounter = 0;
        nextIndex = true;
        removeKeyListenerAndTemporaryLayer(listener);
        Logging.debug(String.valueOf(choiceKey));
        if (choiceKey == 'R' || choiceKey == '3') {
            wayIndices.add(0, currentIndex);
        }
        RemoveWayAfterSelection(wayIndices, choiceKey);
    }

    static String buildRemovalPromptInfo(String notice, Collection<Way> ways) {
        StringBuilder sb = new StringBuilder();
        if (notice != null && !notice.isBlank()) {
            sb.append(tr("Error: {0}", notice));
        }
        String tags = formatRelevantOnewayTags(ways);
        if (!tags.isEmpty()) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append(tr("Oneway tags: {0}", tags));
        }
        return sb.toString();
    }

    static String formatRelevantOnewayTags(Collection<Way> ways) {
        if (ways == null || ways.isEmpty()) {
            return "";
        }
        Map<String, Set<String>> tagValues = new LinkedHashMap<>();
        for (Way way : ways) {
            if (way == null) {
                continue;
            }
            way.getKeys().entrySet().stream()
                .filter(entry -> isRelevantOnewayTagKey(entry.getKey()))
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> tagValues.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>()).add(entry.getValue()));
        }
        if (tagValues.isEmpty()) {
            return trc("there is no way", "none");
        }
        return tagValues.entrySet().stream()
            .map(e -> e.getKey() + "=" + String.join("/", e.getValue()))
            .collect(Collectors.joining(", "));
    }

    private static boolean isRelevantOnewayTagKey(String key) {
        if (key == null) {
            return false;
        }
        return "oneway".equals(key)
            || key.startsWith("oneway:")
            || "busway".equals(key)
            || key.startsWith("busway:")
            || "junction".equals(key)
            || "highway".equals(key)
            || "trolley_wire".equals(key)
            || "psv".equals(key)
            || "bus".equals(key)
            || "trolleybus".equals(key)
            || "tram".equals(key);
    }

    void RemoveWayAfterSelection(List<Integer> offered, Character chr) {
        Map<Integer, Integer> moved = followStopChanges();
        if (moved == null || !moved.keySet().containsAll(offered)) {
            stopOutOfStepWithEditor();
            return;
        }
        List<Integer> wayIndices = offered.stream().map(moved::get).toList();
        if (chr == 'A' || chr == '1') {
            // remove all the ways
            int[] lst = wayIndices.stream().mapToInt(Integer::intValue).toArray();
            noteRemoved(wayIndices.stream().map(i -> members.get(i).getWay()).collect(Collectors.toList()),
                HelperJournal.BY_MAPPER);
            memberTableModel.remove(lst);
            for (int i = 0; i < lst.length; i++) {
                members.remove(lst[i] - i);
            }
            // OK.actionPerformed(null);
            save();
            if (currentIndex < members.size() - 1) {
                notice = null;
                callNextWay(currentIndex);
            } else {
                notice = null;
                deleteExtraWays();
            }
        } else if (chr == 'B' || chr == '2') {
            if (currentIndex < members.size() - 1) {
                notice = null;
                currentIndex = wayIndices.get(wayIndices.size() - 1);
                callNextWay(currentIndex);
            } else {
                notice = null;
                deleteExtraWays();
            }
        } else if ((chr == 'C' || chr == '4') && canAddBusOnewayException(relation, notice)) {
            List<Way> ways = wayIndices.stream().map(index -> members.get(index).getWay()).collect(Collectors.toList());
            UndoRedoHandler.getInstance().add(createOnewayExceptionCommand(relation, ways));
            noteOnewayException(ways);
            if (currentIndex < members.size() - 1) {
                notice = null;
                callNextWay(currentIndex);
            } else {
                notice = null;
                deleteExtraWays();
            }
        }
        if (chr == 'R' || chr == '3') {
            // calculate the previous index
            int prevIndex = -1;
            for (int i = currentIndex - 1; i >= 0; i--) {
                if (isRouteWayMember(members.get(i))) {
                    prevIndex = i;
                    break;
                }
            }
            // remove all the ways
            int[] lst = wayIndices.stream().mapToInt(Integer::intValue).toArray();
            noteRemoved(wayIndices.stream().map(i -> members.get(i).getWay()).collect(Collectors.toList()),
                HelperJournal.BY_MAPPER);
            memberTableModel.remove(lst);
            for (int i = 0; i < lst.length; i++) {
                members.remove(lst[i] - i);
            }
            // OK.actionPerformed(null);
            save();
            if (prevIndex != -1) {
                notice = null;
                callNextWay(prevIndex);
            } else {
                notice = null;
                deleteExtraWays();
            }
        }
    }

    /**
     * Splits the way a preview piece was cut from, so that the piece exists as a real way.
     * @return the real way ({@code piece} itself if it was never a preview), or null if the data changed
     */
    Way materializePreviewPiece(Way piece) {
        pendingSplitParts = Collections.emptyList();
        Way source = previewSources.get(piece);
        if (source == null) {
            return piece;
        }
        List<Node> pieceNodes = piece.getNodes();
        if (Collections.indexOfSubList(source.getNodes(), pieceNodes) < 0) {
            new Notification(tr("The selected road changed. Run the routing helper again.")).show();
            finishJournal(tr("the selected road was changed in the meantime"));
            stop();
            return null;
        }
        List<Node> splitNodes = Stream.of(piece.firstNode(), piece.lastNode())
                .filter(node -> source.containsNode(node) && !source.isFirstLastNode(node))
                .distinct().collect(Collectors.toList());
        if (splitNodes.isEmpty()) {
            return source.getNodes().equals(pieceNodes) ? source : null;
        }
        int others = otherRelationsOf(source);
        SplitWayCommand split = splitMember(() -> SplitWayCommand.split(source, splitNodes, Collections.emptyList()));
        if (split == null) {
            return null;
        }
        noteSplit(source, others, () -> tr("the route uses only the part of this way that you chose"));
        pendingSplitParts = Stream.concat(Stream.of(split.getOriginalWay()), split.getNewWays().stream())
                .collect(Collectors.toList());
        return pendingSplitParts.stream().filter(w -> w.getNodes().equals(pieceNodes)).findFirst().orElse(null);
    }

    /**
     * When the chosen way leaves the current way at a node in its interior (the two ways cross), splits the
     * current way there and keeps the part that was travelled in the relation. The leftover part is not part
     * of the itinerary any more.
     */
    private boolean splitCurrentWayAtJunction(Way chosen, int index, Node approachExit) {
        Way current = members.get(index).getWay();
        if (current == null || current.isClosed() || WayUtils.isRoundabout(current)) {
            return true;
        }
        Node join = Stream.of(chosen.firstNode(), chosen.lastNode())
                .filter(current::isInnerNode).findFirst().orElse(null);
        if (join == null) {
            return true;
        }
        Node exit = approachExit != null && current.isFirstLastNode(approachExit) ? approachExit : current.lastNode();
        int others = otherRelationsOf(current);
        Command before = UndoRedoHandler.getInstance().getLastCommand();
        SplitWayCommand split = splitMember(() -> SplitWayCommand.split(current, Collections.singletonList(join),
                Collections.emptyList()));
        if (split == null) {
            return false;
        }
        List<Way> parts = Stream.concat(Stream.of(split.getOriginalWay()), split.getNewWays().stream())
                .collect(Collectors.toList());
        Way travelled = partConnectedToPreviousMember(parts, index, exit);
        if (travelled == null) {
            undoSplits(before);
            return false;
        }
        noteSplit(current, others, () -> tr("the way you chose leaves it in the middle; the part the route does not "
            + "travel is no longer in the route"));
        currentWay = travelled;
        keepOnlyPart(travelled, parts);
        mendedWays.add(travelled);
        return true;
    }

    /**
     * The node where {@code white} and {@code grey} meet without being joined end to end: a node both contain,
     * where at least one of them does not end. Walking from {@code entry} along {@code white}, the first such node.
     * @return null if they share no node, or are already joined at an end node of both, or one of them is closed
     */
    static Node sharedJoinNode(Way white, Way grey, Node entry) {
        return MendRelationWayOps.sharedJoinNode(white, grey, entry);
    }

    static Way partReaching(List<Way> parts, Node split, OsmPrimitive target) {
        return MendRelationWayOps.partReaching(parts, split, target);
    }

    /**
     * When the white way (member {@code index}) and the next way of the route, the grey one (member
     * {@code nextIndex}), share a node but are not joined end to end, splits both there. Of the white way it keeps
     * the part the route comes from (connected to the way before it, or else nearest to it, or for the first way
     * nearest to the first stop); of the grey way the part whose other end is nearest to the way after it (or for
     * the last way, to the last stop). The other parts leave the route.
     * @return whether any way was split
     */
    boolean joinAtSharedNode(int index, int nextIndex) {
        Way white = members.get(index).getWay();
        Way grey = members.get(nextIndex).getWay();
        if (WayUtils.isRoundabout(white) || WayUtils.isRoundabout(grey)) {
            return false;
        }
        // where the route comes onto the white way; currentNode is where it leaves it, which may be unclear
        Node entry = connectionToPreviousMember(index);
        Node join = sharedJoinNode(white, grey, entry);
        if (join == null) {
            return false;
        }
        boolean split = false;
        if (white.isInnerNode(join)) {
            int others = otherRelationsOf(white);
            Command before = UndoRedoHandler.getInstance().getLastCommand();
            List<Way> parts = splitAt(white, join);
            if (parts.isEmpty()) {
                return false;
            }
            Way keep = parts.stream()
                .filter(p -> entry != null && !entry.equals(join) && p.isFirstLastNode(entry))
                .findFirst().orElse(null);
            if (keep == null) {
                keep = partConnectedToPreviousWay(parts, index);
            }
            if (keep == null) {
                int prev = getPreviousWayIndex(index);
                keep = partReaching(parts, join, prev >= 0 ? members.get(prev).getWay() : firstOrLastStop(true));
            }
            if (keep == null) {
                undoSplits(before);
                return false;
            }
            journal().batch(tr("Split the ways where they meet, and kept the parts the route uses"));
            noteSplit(white, others, () -> tr("the next way of the route ({0}) joins it in the middle, so the route "
                + "can only use the part up to there", names(Collections.singletonList(grey))));
            keepOnlyPart(keep, parts);
            mendedWays.add(keep);
            currentWay = keep;
            split = true;
        }
        int greyIndex = getNextWayIndex(index);
        if (greyIndex < members.size() && grey.isInnerNode(join) && members.get(greyIndex).getWay() == grey) {
            int others = otherRelationsOf(grey);
            save(); // the white way that was split: not to be undone with the grey one
            Command before = UndoRedoHandler.getInstance().getLastCommand();
            List<Way> parts = splitAt(grey, join);
            if (!parts.isEmpty()) {
                int after = getNextWayIndex(greyIndex);
                Way keep = partReaching(parts, join,
                    after < members.size() ? members.get(after).getWay() : firstOrLastStop(false));
                if (keep == null) {
                    undoSplits(before);
                } else {
                    if (!split) {
                        journal().batch(tr("Split the ways where they meet, and kept the parts the route uses"));
                    }
                    noteSplit(grey, others, () -> tr("the way before it in the route ({0}) joins it in the middle, so "
                        + "the route can only use the part from there on", names(Collections.singletonList(white))));
                    keepOnlyPart(keep, parts);
                    mendedWays.add(keep);
                    split = true;
                }
            }
        }
        if (split) {
            save();
            journal().endBatch();
            if (journal().verbosity() == HelperJournal.Verbosity.OFF) {
                new Notification(tr("Split the ways where they meet, and kept the parts the route uses."))
                    .setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(Notification.TIME_SHORT).show();
            }
        }
        return split;
    }

    /** Splits {@code way} at {@code node} as one undoable step. @return all its parts, or empty if it failed */
    private List<Way> splitAt(Way way, Node node) {
        SplitWayCommand split = splitMember(() -> SplitWayCommand.split(way, Collections.singletonList(node),
            Collections.emptyList()));
        return split == null ? List.of()
            : Stream.concat(Stream.of(split.getOriginalWay()), split.getNewWays().stream()).collect(Collectors.toList());
    }

    /**
     * Splits a way that may be in the route. JOSM then adds all parts to the relation, and an editor without unsaved
     * changes reads the relation again; the helper goes on with the members it had, and then keeps one part of them.
     * So the editor is made to list those members again: otherwise a part that is not kept stays in its list, or the
     * part that is kept is in it twice. The members are saved first, as an editor with unsaved changes asks to create
     * a conflict when the relation changes behind it.
     *
     * @param split makes the command, once the members are saved; it can be null
     * @return the command, which was carried out
     */
    private SplitWayCommand splitMember(Supplier<SplitWayCommand> split) {
        save();
        boolean inStep = inStepWithEditor();
        List<RelationMember> rows = editorRows();
        SplitWayCommand command = split.get();
        if (command != null) {
            UndoRedoHandler.getInstance().add(command);
            if (inStep && !inStepWithEditor()) {
                listInEditor(rows);
            }
        }
        return command;
    }

    /**
     * Undoes splits of which no part was chosen, so that the editor lists the members as they were.
     *
     * @param before the last command before the splits; null if there was none
     */
    private void undoSplits(Command before) {
        // without unsaved changes the editor follows the relation back
        reloadEditor();
        List<Command> commands = UndoRedoHandler.getInstance().getUndoCommands();
        int count = commands.size() - 1 - commands.lastIndexOf(before);
        if (count > 0) {
            UndoRedoHandler.getInstance().undo(count);
        }
    }

    /** Lets the editor read the members of the relation again. */
    void reloadEditor() {
        editor.reloadDataFromRelation();
    }

    /** Returns the one part joined end to end to the route way before member {@code index}, or null. */
    private Way partConnectedToPreviousWay(List<Way> parts, int index) {
        int prevIndex = getPreviousWayIndex(index);
        if (prevIndex < 0) {
            return null;
        }
        Way prev = members.get(prevIndex).getWay();
        List<Way> connected = parts.stream()
            .filter(part -> part != prev && WayUtils.findNumberOfCommonFirstLastNodes(part, prev) > 0)
            .collect(Collectors.toList());
        return connected.size() == 1 ? connected.get(0) : null;
    }

    /** Returns the first (or last) stop of the route, or null. */
    private OsmPrimitive firstOrLastStop(boolean first) {
        OsmPrimitive found = null;
        for (RelationMember m : members) {
            if (PTStop.isPTStop(m) && m.getMember() != null && m.getMember().isUsable()) {
                found = m.getMember();
                if (first) {
                    break;
                }
            }
        }
        return found;
    }

    void getNextWayAfterBackTrackSelection(Way way) {
        save();
        // the way that was to be reached stays right after the chosen way
        Way next = currentIndex + 1 < members.size() ? members.get(currentIndex + 1).getWay() : null;
        if (way != next) {
            addNewWays(Collections.singletonList(way), currentIndex);
        }
        keepOnlyPart(way, pendingSplitParts);
        pendingSplitParts = Collections.emptyList();
        save();
        currentNode = getOtherNode(way, currentNode);
        if (currentIndex < members.size() - 1) {
            callNextWay(++currentIndex);
        } else {
            deleteExtraWays();
        }
    }

    private record SplitSelection(Way selected, List<Way> parts) {
    }

    /**
     * Completes the geometry changes before moving members in the editor. If a split is declined,
     * undo any splits already made for this choice.
     */
    private Map<Way, SplitSelection> prepareSplits(List<Way> ways, int approach, Node exit) {
        Map<Way, SplitSelection> selections = new HashMap<>();
        save();
        Command before = UndoRedoHandler.getInstance().getLastCommand();
        int splits = 0;
        for (Way preview : ways) {
            if (!previewSources.containsKey(preview)) {
                continue;
            }
            Way selected = materializePreviewPiece(preview);
            List<Way> parts = pendingSplitParts;
            pendingSplitParts = Collections.emptyList();
            if (!parts.isEmpty()) {
                splits++;
            }
            if (selected == null) {
                if (splits > 0) {
                    undoSplits(before);
                    noteSplitsUndone(splits);
                }
                return null;
            }
            selections.put(preview, new SplitSelection(selected, parts));
        }
        SplitSelection first = ways.isEmpty() ? null : selections.get(ways.get(0));
        if (first != null && !splitCurrentWayAtJunction(first.selected(), approach, exit)) {
            if (splits > 0) {
                undoSplits(before);
                noteSplitsUndone(splits);
            }
            return null;
        }
        return selections;
    }

    /**
     * Whether the member table of the relation editor lists the same objects, in the same order, as the list the
     * helper walks. The two are changed side by side; the editor's can still change alone, for instance when it
     * drops members whose object was deleted in the meantime.
     */
    boolean inStepWithEditor() {
        List<RelationMember> listed = editorMembers();
        return listed.size() == members.size() && IntStream.range(0, listed.size())
            .allMatch(i -> listed.get(i).getMember() == members.get(i).getMember());
    }

    /** Returns all rows of the member table of the relation editor. */
    final List<RelationMember> editorRows() {
        return IntStream.range(0, memberTableModel.getRowCount())
            .mapToObj(memberTableModel::getValue).collect(Collectors.toCollection(ArrayList::new));
    }

    /** Returns the members of the relation editor that the helper walks: all of them, unless a subclass leaves some out. */
    List<RelationMember> editorMembers() {
        return editorRows();
    }

    /** Returns the row of the editor's member table that has the member at {@code index} of {@link #members}. */
    int row(int index) {
        return index;
    }

    /**
     * Takes over what the mapper changed in the editor while a choice was shown, if the ways are still the same ones in
     * the same order: a stop that was removed or moved does not change what the choice is about. The places in the
     * list that go with the choice are moved along.
     *
     * @return for the index that each way had, the index it has now; null if the ways are not the same any more
     */
    private Map<Integer, Integer> followStopChanges() {
        List<RelationMember> now = editorMembers();
        int[] from = wayIndexes(members);
        int[] to = wayIndexes(now);
        if (from.length != to.length || IntStream.range(0, from.length)
                .anyMatch(k -> members.get(from[k]).getMember() != now.get(to[k]).getMember())) {
            return null;
        }
        Map<Integer, Integer> moved = new HashMap<>();
        for (int k = 0; k < from.length; k++) {
            moved.put(from[k], to[k]);
        }
        if (inStepWithEditor()) {
            return moved;
        }
        if (!moved.containsKey(currentIndex) || !extraWaysToBeDeleted.isEmpty()
                || !moved.keySet().containsAll(lookBackAnchors.values())
                || !moved.keySet().containsAll(bypassedMembers.values())
                || pullUpOffer != null && !(moved.containsKey(pullUpOffer.first()) && moved.containsKey(pullUpOffer.last()))
                || stretchOffer != null && !moved.containsKey(stretchOffer.target())) {
            return null;
        }
        currentIndex = moved.get(currentIndex);
        lookBackAnchors.replaceAll((ways, index) -> moved.get(index));
        bypassedMembers.replaceAll((ways, index) -> moved.get(index));
        if (pullUpOffer != null) {
            pullUpOffer = new PullUp(moved.get(pullUpOffer.first()), moved.get(pullUpOffer.last()), pullUpOffer.ways(),
                pullUpOffer.evidence());
        }
        if (stretchOffer != null) {
            stretchOffer = new LongStretch(stretchOffer.ways(), stretchOffer.toNext(), moved.get(stretchOffer.target()),
                stretchOffer.lines(), stretchOffer.missing());
        }
        members = now;
        waysAlreadyPresent.clear();
        getListOfAllWays();
        return moved;
    }

    private static int[] wayIndexes(List<RelationMember> list) {
        return IntStream.range(0, list.size()).filter(i -> isRouteWayMember(list.get(i))).toArray();
    }

    /** Stops the helper because the editor's member table no longer matches its own list. */
    private void stopOutOfStepWithEditor() {
        Logging.warn("Routing helper: the editor lists " + memberTableModel.getRowCount() + " members, the helper "
            + members.size() + "; at member " + currentIndex);
        new Notification(tr("The member list in the relation editor changed. Run the routing helper again.")).show();
        because(null);
        finishJournal(tr("the member list in the relation editor was changed in the meantime"));
        stop();
    }

    void getNextWayAfterSelection(List<Way> ways) {
        if (followStopChanges() == null && ways != null) {
            stopOutOfStepWithEditor();
            return;
        }
        TurnOffer turn = turnOffer;
        turnOffer = null;
        if (turn != null && (ways == null || ways.equals(turn.ways()))) {
            takeTurn(turn, ways != null);
            return;
        }
        PullUp move = pullUpOffer;
        pullUpOffer = null;
        LongStretch stretch = stretchOffer;
        stretchOffer = null;
        if (ways != null && stretch != null && ways.equals(stretch.ways())) {
            // the walk goes on from the white way, over the new ways, to where the stretch ends
            applyStretch(currentIndex, stretch);
            callNextWay(currentIndex);
            return;
        }
        if (ways != null && move != null && ways.equals(move.ways())) {
            // the ways are in the route already: they only change places, and the walk goes on from the white way
            applyPullUp(currentIndex, move);
            callNextWay(currentIndex);
            return;
        }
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
            Integer anchor = lookBackAnchors.get(ways);
            Integer bypassed = bypassedMembers.get(ways);
            for (Way preview : ways) {
                Way source = previewSources.get(preview);
                if (source != null && (!source.isUsable()
                        || Collections.indexOfSubList(source.getNodes(), preview.getNodes()) < 0)) {
                    new Notification(tr("The selected road changed. Run the routing helper again.")).show();
                    finishJournal(tr("the selected road was changed in the meantime"));
                    stop();
                    return;
                }
            }
            lookBackAnchors.clear();
            bypassedMembers.clear();
            Node approachExit = currentNode;
            if (anchor != null) {
                Way approach = members.get(anchor).getWay();
                Way next = members.get(getNextWayIndex(anchor)).getWay();
                approachExit = WayUtils.findCommonFirstLastNode(approach, next, null).orElse(null);
            }
            boolean own = autoFilling;
            autoFilling = false;
            String chosen = names(ways.stream().map(w -> previewSources.getOrDefault(w, w)).collect(Collectors.toList()));
            // what follows from the mapper's own choice gets no heading: only what it brings that they did not
            // ask for (a split, ways that drop out) is told, each on its own line
            if (own) {
                journal().batch(tr("Filled the gap along the GPX track with {0}", chosen));
            }
            because(own ? () -> tr("the helper had removed the ways here because they leave the GPX track, and "
                    + "this connected path follows the track")
                : HelperJournal.BY_MAPPER);
            Map<Way, SplitSelection> selections = prepareSplits(ways, anchor == null ? currentIndex : anchor, approachExit);
            if (selections == null) {
                because(null);
                journal().endBatch();
                if (!abort) {
                    findNextWayAfterDownload(currentWay, currentNode, null);
                }
                return;
            }
            if (anchor != null) {
                rewindTo(anchor);
            }
            if (bypassed != null) {
                noteRemoved(Collections.singletonList(members.get(bypassed).getWay()),
                    () -> tr("the path you chose joins the route after this way, so the route no longer passes it"));
                wayToReachAfterGap = members.get(getNextWayIndex(bypassed)).getWay();
                memberTableModel.remove(bypassed);
                members.remove(bypassed.intValue());
                waysAlreadyPresent.clear();
                getListOfAllWays();
            }
            int ind = currentIndex;
            Way prev = currentWay;
            for (int i = 0; i < ways.size(); i++) {
                Way w = ways.get(i);
                Way w1 = null;
                List<Node> breakNode = null;
                boolean brk = false;

                SplitSelection selection = selections.get(w);
                if (selection != null) {
                    Way selected = selection.selected();
                    // splitting keeps the original way object for one of the parts: when that part is the chosen
                    // way and it already is the next member, it only has to stay where it is
                    boolean alreadyNext = ind + 1 < members.size() && members.get(ind + 1).getWay() == selected;
                    if (!alreadyNext) {
                        addNewWays(Collections.singletonList(selected), ind);
                    }
                    keepOnlyPart(selected, selection.parts());
                    prev = selected;
                    ind++;
                } else if (w.isNew()) {
                    if (prev != null) {
                        List<Way> par = new ArrayList<>(prev.firstNode().getParentWays());
                        par.addAll(prev.lastNode().getParentWays());
                        for (Way v : par) {
                            if (v.getNodes().containsAll(w.getNodes())) {
                                if (w.equals(v)) {
                                    addNewWays(Collections.singletonList(v), ind);
                                    prev = v;
                                    ind++;
                                    brk = true;
                                    break;
                                } else {
                                    List<Node> temp = new ArrayList<>();
                                    if (!v.isFirstLastNode(w.firstNode()))
                                        temp.add(w.firstNode());
                                    if (!v.isFirstLastNode(w.lastNode()))
                                        temp.add(w.lastNode());
                                    if (temp.size() != 0) {
                                        w1 = v;
                                        breakNode = new ArrayList<>(temp);
                                        break;
                                    }
                                }
                            }
                        }
                    }

                    // check if the new way is part of one of the parentWay of the nextWay's first
                    // node
                    for (Way v : wayToReachAfterGap.firstNode().getParentWays()) {
                        if (v.getNodes().containsAll(w.getNodes()) && w1 == null) {
                            if (!w.equals(v) && !v.isFirstLastNode(wayToReachAfterGap.firstNode())) {
                                w1 = v;
                                breakNode = Collections.singletonList(wayToReachAfterGap.firstNode());
                                break;
                            } else if (w.equals(v)) {
                                addNewWays(Collections.singletonList(v), ind);
                                prev = v;
                                ind++;
                                brk = true;
                                break;
                            }
                        }
                    }

                    // check if the new way is part of one of the parentWay of the nextWay's first
                    for (Way v : wayToReachAfterGap.lastNode().getParentWays()) {
                        if (v.getNodes().containsAll(w.getNodes()) && w1 == null) {
                            if (!w.equals(v) && !v.isFirstLastNode(wayToReachAfterGap.lastNode())) {
                                w1 = v;
                                breakNode = Collections.singletonList(wayToReachAfterGap.lastNode());
                                break;
                            } else if (w.equals(v)) {
                                addNewWays(Collections.singletonList(v), ind);
                                ind++;
                                prev = v;
                                brk = true;
                                break;
                            }
                        }
                    }

                    if (w1 != null && !brk) {
                        int others = otherRelationsOf(w1);
                        Way whole = w1;
                        List<Node> at = breakNode;
                        SplitWayCommand result = splitMember(() -> SplitWayCommand.split(whole, at, Collections.emptyList()));
                        if (result != null) {
                            noteSplit(w1, others, () -> tr("the route uses only the part of this way that you chose"));
                            if (result.getOriginalWay().getNodes().contains(w.firstNode())
                                    && result.getOriginalWay().getNodes().contains(w.lastNode()))
                                w = result.getOriginalWay();
                            else
                                w = result.getNewWays().get(0);

                            addNewWays(Collections.singletonList(w), ind);
                            prev = w;
                            ind++;
                        }

                    } else if (!brk) {
                        Logging.debug("none");
                    }
                } else {
                    if (w.isInnerNode(currentNode) && !w.firstNode().equals(w.lastNode())) {
                        findWayafterchunkRoundabout(w);
                    }
                    addNewWays(Collections.singletonList(w), ind);
                    prev = w;
                    ind++;
                }
            }
            // a way that could not be added leaves the count ahead of the list: the walk cannot go on from there
            if (ind >= members.size() || !inStepWithEditor()) {
                stopOutOfStepWithEditor();
                return;
            }
            if (!members.get(currentIndex).isWay() || currentIndex + 1 >= members.size()
                    || !members.get(currentIndex + 1).isWay()) {
                // a stop or platform sits where a way was expected: the list is not as the walk left it
                stopOutOfStepWithEditor();
                return;
            }
            Way way = members.get(currentIndex).getWay();
            if (ind > currentIndex) {
                mendedWays.add(way);
                for (int index = currentIndex + 1; index <= ind; index++) {
                    if (members.get(index).isWay()) {
                        mendedWays.add(members.get(index).getWay());
                    }
                }
            }
            Way nexWay = members.get(currentIndex + 1).getWay();
            // the node we are at is where the chosen way starts; it is only when we are not at a shared end that
            // another shared end has to be looked for
            Node n = currentNode != null && nexWay.isFirstLastNode(currentNode) && way.containsNode(currentNode)
                    ? currentNode
                    : WayUtils.findCommonFirstLastNode(nexWay, way, currentNode).orElse(null);
            currentNode = getOtherNode(nexWay, n);
            if (currentNode != null) {
                noLinkToPreviousWay = false;
            }
            save();
            because(null);
            journal().endBatch();
        } else {
            autoFilling = false;
            if (currentWay != null) {
                journal().changed(HelperJournal.Kind.SKIPPED, 1, tr("Left the gap after {0} open",
                    names(Collections.singletonList(currentWay))), HelperJournal.BY_MAPPER);
            }
            currentNode = null;
        }
        previousWay = currentWay;
        if (currentIndex < members.size() - 1) {
            callNextWay(++currentIndex);
        } else
            deleteExtraWays();
    }

    List<Way> findCurrentEdge() {
        List<Way> lst = new ArrayList<>();
        lst.add(currentWay);
        int j = currentIndex;
        Way curr = currentWay;
        while (true) {
            int i = getPreviousWayIndex(j);
            if (i == -1)
                break;

            Way prevWay = members.get(i).getWay();

            if (!continuesEdge(curr, prevWay, i)) {
                break;
            }

            lst.add(prevWay);
            curr = prevWay;
            j = i;
        }
        return lst;
    }

    /**
     * Whether the member way at {@code prevIndex} belongs to the same edge as {@code curr}: the two meet at a node
     * where no other road joins. That is only known where the area around the node has been downloaded: with just
     * the route's own ways loaded, every node looks like it has no side roads, and the edge would run back to the
     * start of the route. The route's first way is never part of an earlier way's edge, so the helper keeps a way
     * to start from.
     */
    boolean continuesEdge(Way curr, Way prev, int prevIndex) {
        if (prev == null || getPreviousWayIndex(prevIndex) == -1) {
            return false;
        }
        Area downloaded = prev.getDataSet() == null ? null : prev.getDataSet().getDataSourceArea();
        return WayUtils.findCommonFirstLastNode(curr, prev)
            .filter(node -> node.getParentWays().size() <= 2)
            .filter(node -> downloaded != null && node.isLatLonKnown()
                && downloaded.contains(node.lon(), node.lat()))
            .isPresent();
    }

    /**
     * Returns where the current way is among the members: at {@link #currentIndex}, or, when that has come to point
     * at another member (a stop, after the members changed), the occurrence of the way nearest to it.
     *
     * @return the index of the current way, or -1 if it is no longer a member
     */
    int currentWayIndex() {
        if (currentWay == null || members == null) {
            return -1;
        }
        if (currentIndex >= 0 && currentIndex < members.size() && isRouteWayMember(members.get(currentIndex))
                && members.get(currentIndex).getWay() == currentWay) {
            return currentIndex;
        }
        int best = -1;
        for (int i = 0; i < members.size(); i++) {
            RelationMember m = members.get(i);
            if (isRouteWayMember(m) && m.getWay() == currentWay
                    && (best < 0 || Math.abs(i - currentIndex) < Math.abs(best - currentIndex))) {
                best = i;
            }
        }
        return best;
    }

    void removeCurrentEdge() {
        if (followStopChanges() == null) {
            stopOutOfStepWithEditor();
            return;
        }
        int start = currentWayIndex();
        if (start < 0) {
            new Notification(tr("The current way is no longer a member of the route: nothing was removed."))
                .setIcon(JOptionPane.WARNING_MESSAGE).show();
            return;
        }
        currentIndex = start;
        List<Integer> lst = new ArrayList<>();
        lst.add(currentIndex);
        int j = currentIndex;
        Way curr = currentWay;
        Node n = getOtherNode(curr, currentNode);

        while (true) {
            int i = getPreviousWayIndex(j);
            if (i == -1)
                break;

            Way prevWay = members.get(i).getWay();

            if (!continuesEdge(curr, prevWay, i)) {
                break;
            }

            lst.add(i);
            curr = prevWay;
            j = i;
        }

        int prevInd = getPreviousWayIndex(j);

        Collections.reverse(lst);
        int[] ind = lst.stream().mapToInt(Integer::intValue).toArray();
        noteRemoved(lst.stream().map(i -> members.get(i).getWay()).collect(Collectors.toList()),
            HelperJournal.BY_MAPPER);
        memberTableModel.remove(ind);
        for (int i = 0; i < ind.length; i++) {
            members.remove(ind[i] - i);
        }

        save();

        if (prevInd >= 0) {
            currentNode = n;
            currentIndex = prevInd;
            callNextWay(currentIndex);
        } else {
            notice = null;
            deleteExtraWays();
        }
    }

    void removeTemporarylayers() {
        if (editorClosed) {
            // the helper of another route may be at work on the map: only what is of this one goes
            removeOwnTraces();
            return;
        }
        GuidedZoom.cancel();
        if (MainApplication.getMap() != null) {
            for (final MapViewPaintable tempLayer : MainApplication.getMap().mapView.getTemporaryLayers()) {
                if (tempLayer instanceof MendRelationOverlay.Drawing) {
                    MainApplication.getMap().mapView.removeTemporaryLayer(tempLayer);
                }
            }
        }
        hideChoices();
    }

    /** Takes everything this helper put on the map away: the ways it drew, the keys it listens to and its panel. */
    private void removeOwnTraces() {
        MapFrame map = MainApplication.getMap();
        if (map != null) {
            if (temporaryLayer != null && map.mapView.removeTemporaryLayer(temporaryLayer)) {
                GuidedZoom.cancel();
            }
            map.mapView.removeKeyListener(choiceKeys);
        }
        temporaryLayer = null;
        choiceKeys = null;
        RoutingHelperChoicePanel.hideFromMap(journal(), relation);
    }

    /**
     * Ends the helper because its relation editor was closed, in whichever way: with OK, Cancel, the button of the
     * window, or together with the data layer.
     */
    void editorClosed() {
        editorClosed = true;
        defaultStates();
        nextIndex = false;
        abort = true;
        removeOwnTraces();
    }

    /**
     * Takes the choices off the map. What the helper did so far stays there when it explains itself, so that the
     * mapper can read it while a download runs or the next step is worked out.
     */
    private void hideChoices() {
        if (editorClosed) {
            RoutingHelperChoicePanel.hideFromMap(journal(), relation);
            return;
        }
        HelperJournal j = journal();
        if (j.verbosity() == HelperJournal.Verbosity.OFF || j.entries().isEmpty()) {
            RoutingHelperChoicePanel.hideFromMap();
        } else {
            RoutingHelperChoicePanel.showLogOnly(j);
        }
    }

    void defaultStates() {
        currentIndex = 0;
        currentNode = null;
        previousWay = null;
        noLinkToPreviousWay = true;
        nextIndex = true;
        extraWaysToBeDeleted = new ArrayList<>();
        halt = false;
    }

    public void stop() {
        defaultStates();
        nextIndex = false;
        abort = true;
        removeTemporarylayers();
        finishJournal(tr("it was stopped before the end of the route"));
    }

    /** Ends the journal of this run and leaves it on the map for the mapper to read. */
    private void finishJournal(String reason) {
        HelperJournal j = journal();
        if (j.isFinished()) {
            return;
        }
        j.finish(reason);
        if (!editorClosed && j.verbosity() != HelperJournal.Verbosity.OFF) {
            RoutingHelperChoicePanel.showLogOnly(j);
        }
    }

    static String onewayExceptionKey(Relation relation) {
        return MendRelationWayOps.onewayExceptionKey(relation);
    }

    static boolean canAddBusOnewayException(Relation relation, String notice) {
        return ONEWAY_CONFLICT.equals(notice) && relation != null && relation.hasKey("route");
    }

    static Command createOnewayExceptionCommand(Relation relation, Collection<Way> ways) {
        return MendRelationWayOps.createOnewayExceptionCommand(relation, ways);
    }

    static Command createBusOnewayExceptionCommand(Collection<Way> ways) {
        return MendRelationWayOps.createBusOnewayExceptionCommand(ways);
    }

    public void save() {
        editor.apply();
    }

    class WindowEventHandler extends WindowAdapter {
        @Override
        public void windowClosed(WindowEvent e) {
            // not windowClosing: that is only sent for the button of the window, not for OK and Cancel, and the
            // mapper can still decide to keep the editor open then
            editorClosed();
        }
    }

    private void onEscapeKeyPressed(final KeyListener source) {
        MainApplication.getMap().mapView.removeKeyListener(source);
        nextIndex = false;
        shorterRoutes = false;
        setEnable = true;
        halt = true;
        setEnabled(true);
        MainApplication.getMap().mapView.removeTemporaryLayer(temporaryLayer);
        RoutingHelperChoicePanel.hideFromMap();
        finishJournal(tr("you pressed Escape"));
    }
}
