// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Tag;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.tagging.presets.TaggingPresetHandler;
import org.openstreetmap.josm.io.OsmReader;

/**
 * Drives {@link PublicTransportMendRelationAction} without a relation editor or map view.
 * The UI entry points record the proposals the helper would show. Saves use JOSM's member table model.
 */
final class RoutingHelperHarness extends PublicTransportMendRelationAction {
    static final Path MANAGUA_RUTA_6 = Path.of("test/data/routing-helper-managua-ruta-6.osm");

    /** Single-way proposals, in the order (A, B, C ...) the helper lists them. */
    final List<List<Way>> proposals = new ArrayList<>();
    /** Multi-way proposals (shortest paths, roundabouts ...). */
    final List<List<Way>> multiWayProposals = new ArrayList<>();
    /** Proposals shown by option 8 (backtrack), per backtracked node. */
    final Map<Node, List<Way>> backtrackProposals = new HashMap<>();
    private Way declinedSplit;
    /** The notification bubbles the journal raised, instead of showing them. */
    final List<String> bubbles = new ArrayList<>();
    /** How much the helper explains in this test. */
    HelperJournal.Verbosity explain;

    /** The members of the relation when the editor last read or saved it. */
    private List<RelationMember> editorSnapshot;
    /** How often the editor would have asked whether to create a conflict, as the relation was changed behind it. */
    int conflicts;
    /** The helper whose editor hears of the changes; there is one listener, so that tests do not pile them up. */
    private static RoutingHelperHarness open;

    static {
        UndoRedoHandler.getInstance().addCommandQueueListener((queueSize, redoSize) -> {
            if (open != null) {
                open.commandChanged();
            }
        });
    }

    /** What JOSM's GenericRelationEditor does after each command: it reads the relation again if that changed. */
    private void commandChanged() {
        if (relation.getDataSet() != null && !relation.getMembers().equals(editorSnapshot)
                && memberTableMatches(editorSnapshot)) {
            reloadEditor();
        }
    }

    private boolean memberTableMatches(List<RelationMember> expected) {
        List<RelationMember> rows = new ArrayList<>();
        for (int i = 0; i < memberTableModel.getRowCount(); i++) {
            rows.add(memberTableModel.getValue(i));
        }
        return rows.equals(expected);
    }

    /** The members that the relation editor lists, as way ids. */
    List<Long> editorIds() {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < memberTableModel.getRowCount(); i++) {
            ids.add(memberTableModel.getValue(i).getMember().getUniqueId());
        }
        return ids;
    }

    @Override
    void reloadEditor() {
        memberTableModel.populate(relation);
        editorSnapshot = relation.getMembers();
    }

    private RoutingHelperHarness() {
        super(null);
    }

    static DataSet load(Path file) throws Exception {
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(
                new org.openstreetmap.josm.data.Preferences());
        org.openstreetmap.josm.data.projection.ProjectionRegistry.setProjection(
                org.openstreetmap.josm.data.projection.Projections.getProjectionByCode("EPSG:3857"));
        try (InputStream in = Files.newInputStream(file)) {
            return OsmReader.parseDataSet(in, null);
        }
    }

    static Way way(DataSet ds, long id) {
        Way w = (Way) ds.getPrimitiveById(id, OsmPrimitiveType.WAY);
        if (w == null) {
            throw new IllegalArgumentException("way " + id + " not in test data");
        }
        return w;
    }

    static Node node(DataSet ds, long id) {
        Node n = (Node) ds.getPrimitiveById(id, OsmPrimitiveType.NODE);
        if (n == null) {
            throw new IllegalArgumentException("node " + id + " not in test data");
        }
        return n;
    }

    /** Creates a bus route in {@code ds} that contains exactly the given ways, in order. */
    static Relation busRoute(DataSet ds, Way... ways) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        List<RelationMember> ms = new ArrayList<>();
        for (Way w : ways) {
            ms.add(new RelationMember("", w));
        }
        route.setMembers(ms);
        ds.addPrimitive(route);
        return route;
    }

    /** Builds a helper for {@code route}, ready for {@link #callNextWay(int)}. */
    static RoutingHelperHarness on(Relation route) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
        RoutingHelperHarness h = (RoutingHelperHarness) unsafe.allocateInstance(RoutingHelperHarness.class);
        h.relation = route;
        h.members = new ArrayList<>(route.getMembers());
        h.extraWaysToBeDeleted = new ArrayList<>();
        h.waysAlreadyPresent = new HashMap<>();
        h.backNodes = new ArrayList<>();
        h.queries = new ArrayList<>();
        h.apiDownloads = new ArrayList<>();
        h.downloadsAtStart = -1;
        h.apiLabels = new ArrayList<>();
        h.askedLegs = new ArrayList<>();
        h.openedRoutes = new HashMap<>();
        h.offeredRemovals = new ArrayList<>();
        h.noLinkToPreviousWay = true;
        h.downloadBetweenStops = true; // allocateInstance skips the field initialisers
        h.memberTableModel = new MemberTableModel(route, null, new TaggingPresetHandler() {
            @Override
            public Collection<OsmPrimitive> getSelection() {
                return List.of(route);
            }

            @Override
            public void updateTags(List<Tag> tags) {
                // This headless editor only applies member changes.
            }
        });
        h.reloadEditor();
        open = h;
        h.getListOfAllWays();
        h.nextIndex = true;
        set(h, "previewSources", new HashMap<Way, Way>());
        set(h, "candidateEntries", new HashMap<Way, Node>());
        set(h, "autoFillAfter", new java.util.HashSet<Way>());
        set(h, "lookBackAnchors", new HashMap<List<Way>, Integer>());
        set(h, "bypassedMembers", new HashMap<List<Way>, Integer>());
        set(h, "pendingSplitParts", new ArrayList<Way>());
        set(h, "mendedWays", new LinkedHashSet<Way>());
        set(h, "downloadedFrontiers", new HashSet<Node>());
        set(h, "loopsAsked", new HashSet<Way>());
        set(h, "proposals", new ArrayList<List<Way>>());
        set(h, "multiWayProposals", new ArrayList<List<Way>>());
        set(h, "backtrackProposals", new HashMap<Node, List<Way>>());
        set(h, "parentDownloads", new ArrayList<List<Node>>());
        set(h, "bubbles", new ArrayList<String>());
        set(h, "askedStops", new ArrayList<RelationMember>());
        h.explain = HelperJournal.Verbosity.BRIEF;
        h.journal = new HelperJournal().withVerbosity(() -> h.explain).withBubbles(h.bubbles::add);
        return h;
    }

    static void set(Object o, String name, Object value) throws Exception {
        Class<?> c = o.getClass();
        while (c != null) {
            try {
                Field fld = c.getDeclaredField(name);
                fld.setAccessible(true);
                fld.set(o, value);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    @Override
    void displayFixVariants(List<Way> fixVariants, String infoText, List<Way> blockedWays, Way way, Node node1,
            Node node2) {
        proposals.clear();
        proposals.addAll(fixVariants.stream().map(java.util.Collections::singletonList).toList());
    }

    @Override
    void displayFixVariantsWithOverlappingWays(List<List<Way>> fixVariants) {
        multiWayProposals.clear();
        multiWayProposals.addAll(fixVariants);
    }

    @Override
    void displayBacktrackFixVariant(List<Way> fixVariants, int idx1) {
        backtrackProposals.put(currentNode, new ArrayList<>(fixVariants));
    }

    @Override
    void findNextWayBeforeDownload(Way way, Node node) {
        nextIndex = false;
        findNextWayAfterDownload(way, node, null);
    }

    @Override
    void findNextWayBeforeDownload(Way way, Node node1, Node node2) {
        nextIndex = false;
        findNextWayAfterDownload(way, node1, node2);
    }

    /** The member indices the helper last proposed to remove. */
    List<Integer> removalProposed = List.of();
    /** Whether the question is then shown, after the download if there is one. */
    boolean asksBeforeRemoval;

    @Override
    void downloadAreaBeforeRemovalOption(List<Way> wayList, List<Integer> indices) {
        removalProposed = List.copyOf(indices);
        if (asksBeforeRemoval) {
            super.downloadAreaBeforeRemovalOption(wayList, indices);
        }
    }

    /** How often the question whether to remove ways was shown. */
    int removalsShown;

    @Override
    void displayWaysToRemove(List<Integer> wayIndices) {
        removalsShown++;
    }

    /** The answer to the question whether the whole route is to follow the selected part. */
    boolean wholeRouteNext;
    /** How often that question was asked. */
    int asked;

    @Override
    boolean askWholeRouteNext() {
        asked++;
        return wholeRouteNext;
    }

    /** Whether a way with a turning loop is to be split, and how often that was asked. */
    boolean splitsLoops;
    int loopsOffered;

    @Override
    boolean askSplitLoop(org.openstreetmap.josm.plugins.pt_assistant.data.TurningLoop loop) {
        loopsOffered++;
        return splitsLoops;
    }

    /** How often the walk came to its end: the end of the route, or of the part that was to be fixed. */
    int ended;

    @Override
    void deleteExtraWays() {
        // no member table to update
        ended++;
    }

    /** Lets the helper follow {@code track}, as it does when a GPX layer of the route is loaded. */
    void useGpx(org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry track) throws Exception {
        testGuide = new org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide(track);
        set(this, "gpxGuide", testGuide);
    }

    /** The track given with {@link #useGpx}, which the helper finds as if its GPX layer were loaded. */
    org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide testGuide;

    @Override
    org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide findGuide() {
        return testGuide;
    }

    void declineSplitOf(Way preview) {
        declinedSplit = preview;
    }

    @Override
    Way materializePreviewPiece(Way preview) {
        return preview == declinedSplit ? null : super.materializePreviewPiece(preview);
    }

    @Override
    public void save() {
        if (!relation.getMembers().equals(editorSnapshot) && !memberTableMatches(editorSnapshot)) {
            conflicts++;
        }
        memberTableModel.applyToRelation(relation);
        reloadEditor();
    }

    /** Answers the helper's Overpass downloads, instead of the server; null: no download expected. */
    java.util.function.BiConsumer<org.openstreetmap.josm.data.Bounds, String> downloadSimulator;
    /** The Overpass queries the helper sent. */
    List<String> queries;

    /** Whether Overpass answers with a server error, as it often does when it is busy. */
    boolean overpassFails;

    @Override
    void overpassDownload(org.openstreetmap.josm.data.Bounds area, String query, String label,
            java.util.function.Consumer<List<String>> done) {
        queries.add(query);
        if (overpassFails) {
            done.accept(List.of("HTTP 502 Bad Gateway"));
            return;
        }
        if (downloadSimulator == null) {
            throw new AssertionError("unexpected Overpass download: " + label);
        }
        downloadSimulator.accept(area, query);
        done.accept(List.of());
    }

    /**
     * A download simulator that answers like Overpass from {@code world}: the roads (as the helper's way selector
     * filters them) with a node or segment within the queried radius of each queried point, with their nodes,
     * merged into {@code target}.
     */
    static java.util.function.BiConsumer<org.openstreetmap.josm.data.Bounds, String> overpassFrom(DataSet world,
            DataSet target) {
        java.util.regex.Pattern around = java.util.regex.Pattern.compile("around:(\\d+),([-\\d.]+),([-\\d.]+)");
        return (area, query) -> {
            java.util.regex.Matcher m = around.matcher(query);
            Set<Way> found = new LinkedHashSet<>();
            while (m.find()) {
                double radius = Double.parseDouble(m.group(1));
                org.openstreetmap.josm.data.coor.LatLon at = new org.openstreetmap.josm.data.coor.LatLon(
                        Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3)));
                for (Way w : world.getWays()) {
                    String highway = w.get("highway");
                    if (highway == null || "footway".equals(highway) || "path".equals(highway)
                            || "cycleway".equals(highway) || w.isIncomplete() || w.getNodesCount() < 2) {
                        continue;
                    }
                    if (org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder.distanceMetres(at, w)
                            <= radius) {
                        found.add(w);
                    }
                }
            }
            mergeWays(found, target);
        };
    }

    /** Answers the helper's downloads from the OSM API, instead of the server; null: nothing arrives. */
    java.util.function.Consumer<org.openstreetmap.josm.data.Bounds> apiSimulator;
    /** The areas the helper downloaded from the OSM API. */
    List<org.openstreetmap.josm.data.Bounds> apiDownloads;
    /** What each of {@link #apiDownloads} was for, as the helper's notification names it. */
    List<String> apiLabels;
    /** How many of {@link #apiDownloads} were made before the walk started (-1: it has not). */
    int downloadsAtStart = -1;

    /** Returns the downloads of the start, before the stops were connected and the walk began. */
    List<org.openstreetmap.josm.data.Bounds> startDownloads() {
        return apiDownloads.subList(0, downloadsAtStart < 0 ? apiDownloads.size() : downloadsAtStart);
    }

    @Override
    void startMending() {
        if (downloadsAtStart < 0) {
            downloadsAtStart = apiDownloads.size();
        }
        super.startMending();
    }

    /** Answers the helper's downloads of ways by id, instead of the server; null: nothing arrives. */
    java.util.function.Consumer<List<Long>> waySimulator;
    /** The ids of the ways that the helper asked for. */
    List<Long> waysAsked = new ArrayList<>();

    @Override
    void withCachedRoutes(Runnable then) {
        then.run(); // the tests give the routes themselves
    }

    void useCachedRoutes(List<org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedHops.Route> routes) throws Exception {
        set(this, "cachedRoutes", routes);
    }

    @Override
    void downloadWays(List<Long> ids, String label, Runnable next) {
        waysAsked = new ArrayList<>(ids);
        if (waySimulator != null) {
            waySimulator.accept(ids);
        }
        next.run();
    }

    /** Answers the helper's downloads of parent ways, instead of the server; null: nothing arrives. */
    java.util.function.Consumer<List<Node>> parentSimulator;

    /** What the start on the whole route does, after the selected part; null for the start of the helper itself. */
    Runnable wholeRouteStart;

    @Override
    public void initialise() {
        if (wholeRouteStart == null) {
            super.initialise();
        } else {
            wholeRouteStart.run();
        }
    }

    /** The nodes whose parent ways the helper asked the server for, one list per request. */
    final List<List<Node>> parentDownloads = new ArrayList<>();

    @Override
    void downloadParentWays(List<Node> nodes, String label, Runnable next) {
        parentDownloads.add(nodes);
        if (parentSimulator != null) {
            parentSimulator.accept(nodes);
        }
        next.run();
    }

    @Override
    void downloadBounds(List<org.openstreetmap.josm.data.Bounds> pieces, String label, Runnable next, boolean join) {
        for (org.openstreetmap.josm.data.Bounds b : pieces) {
            apiDownloads.add(b);
            apiLabels.add(label);
            if (apiSimulator != null) {
                apiSimulator.accept(b);
            }
        }
        next.run();
    }

    /**
     * A download simulator that answers like the OSM API from {@code world}: the ways with a node in the area, with
     * all their nodes, merged into {@code target}.
     */
    static java.util.function.Consumer<org.openstreetmap.josm.data.Bounds> apiFrom(DataSet world, DataSet target) {
        return area -> {
            Set<Way> found = new LinkedHashSet<>();
            for (Way w : world.getWays()) {
                if (!w.isIncomplete() && w.getNodes().stream().anyMatch(n -> n.isLatLonKnown() && area.contains(n.getCoor()))) {
                    found.add(w);
                }
            }
            mergeWays(found, target);
        };
    }

    private static void mergeWays(Collection<Way> ways, DataSet target) {
        DataSet answer = new DataSet();
        Map<Long, Node> nodes = new HashMap<>();
        for (Way w : ways) {
            List<Node> copies = new ArrayList<>();
            for (Node n : w.getNodes()) {
                copies.add(nodes.computeIfAbsent(n.getUniqueId(), id -> {
                    Node c = new Node(n);
                    answer.addPrimitive(c);
                    return c;
                }));
            }
            Way c = new Way(w.getUniqueId(), w.getVersion());
            c.setKeys(w.getKeys());
            c.setNodes(copies);
            answer.addPrimitive(c);
        }
        new org.openstreetmap.josm.data.osm.DataSetMerger(target, answer).merge();
    }

    /** The relation members as the editor would show them, as way ids. */
    List<Long> memberIds() {
        return members.stream().map(m -> m.getMember().getUniqueId()).toList();
    }
    /** How many units of a proposed stretch of legs to take; null: all of them. */
    java.util.function.ToIntFunction<LegStretch> legAnswers;
    /** The stretches of legs proposed on the map, in order. */
    List<LegStretch> askedLegs;
    /** The stretches proposed for removal, in order. */
    List<SpareStretch> offeredRemovals;
    /** What to do with a stretch proposed for removal; null: those that leave the track are removed. */
    java.util.function.Function<SpareStretch, RemovalAnswer> removalAnswers;

    /** The ways of all stretches proposed for removal. */
    List<Way> offeredWays() {
        return offeredRemovals.stream().flatMap(stretch -> stretch.ways().stream()).toList();
    }

    /** Answers what the walk asks with the first proposal, until it is done. */
    void walkWithFirstProposals(int most) {
        for (int i = 0; i < most && ended == 0; i++) {
            List<Way> choice = !multiWayProposals.isEmpty() ? multiWayProposals.get(0) : proposals.get(0);
            multiWayProposals.clear();
            proposals.clear();
            getNextWayAfterSelection(choice);
        }
    }

    /** The stops the mapper was asked about, as their road would have been a guess. */
    final List<RelationMember> askedStops = new ArrayList<>();
    /** Answers to those questions; by default the nearest road, as the helper took it before it asked. */
    java.util.function.BiFunction<RelationMember, List<org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder.Candidate>,
        StopWayAnswer> stopWayAnswers;

    @Override
    void askStopWay(RelationMember stop,
            List<org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder.Candidate> candidates,
            org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder.Doubt doubt,
            java.util.function.Consumer<StopWayAnswer> then) {
        askedStops.add(stop);
        then.accept(stopWayAnswers == null ? new StopWayAnswer(candidates.get(0).way(), false)
            : stopWayAnswers.apply(stop, candidates));
    }

    /** Asks about the stops of a route without ways, as the helper does at its start, then gives their roads. */
    List<Way> seedWaysAsking() {
        List<Way> seeded = new ArrayList<>();
        decideStopWays(seedDoubts(), 0, () -> seeded.addAll(seedWays()));
        return seeded;
    }

    /** How the question about fixing only the selected part is answered, and what it was asked about. */
    PartAnswer partAnswer;
    SelectedGap askedGap;

    @Override
    PartAnswer askOnlyThisPart(SelectedGap gap, Way from, Way to) {
        askedGap = gap;
        return partAnswer == null ? PartAnswer.WHOLE_ROUTE : partAnswer;
    }

    /** The legs that were compared with other routes, and the solution to choose for each; by default no comparing. */
    List<LegQuestion> comparedLegs;
    java.util.function.ToIntFunction<LegQuestion> solutionAnswers;

    @Override
    void askSolution(LegQuestion question, int number, int count, java.util.function.IntConsumer answer) {
        if (comparedLegs != null) {
            comparedLegs.add(question);
        }
        answer.accept(solutionAnswers == null ? -1 : solutionAnswers.applyAsInt(question));
    }

    /** The other routes whose relation editors were to open, with the ways to select. */
    java.util.Map<Relation, java.util.Set<Way>> openedRoutes;

    @Override
    void openDifferingRoutes(java.util.Map<Relation, java.util.Set<Way>> routes) {
        openedRoutes.putAll(routes);
    }

    @Override
    void askStretch(LegStretch stretch, int number, int count, java.util.function.IntConsumer answer) {
        askedLegs.add(stretch);
        answer.accept(legAnswers == null ? stretch.units().size() : legAnswers.applyAsInt(stretch));
    }

    @Override
    void askRemoval(SpareStretch stretch, int number, int count, java.util.function.Consumer<RemovalAnswer> answer) {
        offeredRemovals.add(stretch);
        answer.accept(removalAnswers != null ? removalAnswers.apply(stretch)
            : stretch.leavesTrack() ? RemovalAnswer.REMOVE : RemovalAnswer.KEEP);
    }
}
