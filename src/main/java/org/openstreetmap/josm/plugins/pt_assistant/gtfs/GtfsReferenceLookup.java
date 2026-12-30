// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;


import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JToolBar;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Tag;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.tagging.TagEditorModel;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorButton;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorTags;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorTopRow;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsLookupGeometry.Segment;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceCapture.Selection;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Feed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.LineMatch;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Query;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Route;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.RouteChoices;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Stop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Variant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.StopAreaCreator;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;

/** Looks up an edited OSM route in the feeds loaded in the GTFS browser. */
public final class GtfsReferenceLookup {
    private static final Set<String> PLATFORM_ROLES = Set.of("platform", "platform_entry_only", "platform_exit_only");
    private static final Set<String> STOP_ROLES = Set.of("stop", "stop_entry_only", "stop_exit_only");

    // Only accessed on the event dispatch thread. Editors are weakly held so closed dialogs can be collected.
    private static final Map<Path, Feed> FEEDS = new LinkedHashMap<>();
    private static final Set<LookupAction> EDITORS = java.util.Collections.newSetFromMap(new WeakHashMap<>());

    private GtfsReferenceLookup() {
    }

    /** Publishes a loaded feed and its selected operator profile for relation lookup. */
    public static void publishFeed(DuckDbGtfsFeed data, String feedId, String feedSource, Path sourcePath,
        GtfsOperatorProfile profile, List<GtfsLine> lines) {
        Feed feed = new Feed(data, feedId, feedSource, profile, lines);
        Path path = sourcePath.toAbsolutePath().normalize();
        Runnable publish = () -> {
            FEEDS.put(path, feed);
            new ArrayList<>(EDITORS).forEach(LookupAction::scheduleLookup);
        };
        if (SwingUtilities.isEventDispatchThread()) {
            publish.run();
        } else {
            SwingUtilities.invokeLater(publish);
        }
    }

    /** Returns the feeds loaded in the GTFS browser (call on the event dispatch thread). */
    static List<GtfsRelationMatcher.Feed> loadedFeeds() {
        return new ArrayList<>(FEEDS.values());
    }

    /**
     * A GTFS shape that a loaded GTFS reference layer has, whose GPX track is not loaded as a layer.
     *
     * @param layer the GTFS reference layer that has the shape
     * @param entry the layer's entry for the variant with that shape
     */
    public record UnloadedShape(GtfsReferenceLayer layer, GtfsReferenceSnapshot.Entry entry) {
        /** Returns the shape id, and what the reference layer calls its line. */
        public String label() {
            return entry.variant().getShapeId();
        }

        /** Opens its GPX layer, recreating it from the shape saved with the reference layer. Call on the EDT. */
        public org.openstreetmap.josm.gui.layer.GpxLayer load() {
            return layer.openGpxLayer(entry);
        }
    }

    /**
     * Finds the shape in a loaded GTFS reference layer whose GPX track is not loaded.
     *
     * @param shapeId the {@code gtfs:shape_id} of a route, with or without the feed prefix
     * @return the shape in a loaded GTFS reference layer whose GPX track is not loaded as a layer, or null if there
     *         is none, or the GPX track is loaded already. Call on the event dispatch thread.
     */
    public static UnloadedShape unloadedShape(String shapeId) {
        if (shapeId == null || shapeId.isBlank()) {
            return null;
        }
        String id = shapeId.trim();
        String tail = id.substring(id.lastIndexOf(':') + 1);
        for (GtfsReferenceLayer layer : MainApplication.getLayerManager().getLayersOfType(GtfsReferenceLayer.class)) {
            for (GtfsReferenceSnapshot.Entry entry : layer.snapshot().entries()) {
                String own = entry.variant().getShapeId();
                if (entry.shape().size() >= 2 && (id.equals(own) || tail.equals(own) || own.endsWith(":" + tail))
                    && layer.findGpxLayer(entry) == null) {
                    return new UnloadedShape(layer, entry);
                }
            }
        }
        return null;
    }

    /**
     * Reads a shape from the feeds loaded in the GTFS browser, so tools that follow a route's GTFS shape (such as
     * the routing helper) need no GPX layer of it. The track is named "GTFS shape (id)", which gives it the shape id
     * as its hint. A feed may store the id without the feed prefix of the {@code gtfs:shape_id} tag
     * ({@code gw:delijn:}), so the part after the last colon is tried as well.
     *
     * @return the shape as a track, or {@code null} if no loaded feed has it
     */
    public static org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry shapeTrack(
            String shapeId) {
        if (shapeId == null || shapeId.isBlank()) {
            return null;
        }
        String id = shapeId.trim();
        List<String> ids = new ArrayList<>(List.of(id));
        int colon = id.lastIndexOf(':');
        if (colon >= 0 && colon < id.length() - 1) {
            ids.add(id.substring(colon + 1));
        }
        List<Feed> feeds = SwingUtilities.isEventDispatchThread() ? new ArrayList<>(FEEDS.values())
            : org.openstreetmap.josm.gui.util.GuiHelper.runInEDTAndWaitAndReturn(() -> new ArrayList<>(FEEDS.values()));
        for (Feed feed : feeds) {
            try {
                Map<String, List<GtfsModels.GtfsShapePoint>> shapes = feed.data().loadShapes(ids);
                for (String key : ids) {
                    List<GtfsModels.GtfsShapePoint> points = shapes.get(key);
                    if (points != null && points.size() >= 2) {
                        return new org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry(
                            "GTFS shape (" + id + ")",
                            points.stream().map(pt -> new LatLon(pt.getLat(), pt.getLon())).toList());
                    }
                }
            } catch (java.sql.SQLException | RuntimeException e) {
                Logging.warn(e);
            }
        }
        return null;
    }

    /** Returns whether the action has a button in the row at the top of the relation editor, whatever tab is open. */
    public static boolean isInTopRow(Action action) {
        return action instanceof LookupAction || action instanceof AddTagsAction;
    }

    /** Provides the GTFS reference action for the relation editor's members toolbar. */
    public static List<AbstractRelationEditorAction> relationEditorActions(IRelationEditorActionAccess editorAccess) {
        LookupAction action = new LookupAction(editorAccess);
        EDITORS.add(action);
        return List.of(action, action.addTags);
    }

    /**
     * Creates the stop-update toolbar action only when a loaded GTFS reference contains a
     * variation that matches this PT route.
     */
    public static AbstractRelationEditorAction relationEditorUpdateStopsAction(
        IRelationEditorActionAccess editorAccess
    ) {
        Relation relation = editorAccess.getEditor().getRelation();
        if (relation == null || !org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils.isPTRoute(relation)
            || findReferenceVariants(relation).isEmpty()) {
            return null;
        }
        return new UpdateStopsAction(editorAccess);
    }

    private static List<ReferenceVariant> findReferenceVariants(Relation relation) {
        List<ReferenceVariant> all = MainApplication.getLayerManager()
            .getLayersOfType(GtfsReferenceLayer.class).stream()
            .flatMap(layer -> {
                GtfsReferenceSnapshot snapshot = layer.snapshot();
                return snapshot.entries().stream().map(entry -> new ReferenceVariant(snapshot, entry));
            })
            .toList();
        if (all.isEmpty()) {
            return List.of();
        }

        long relationId = relation.getId();
        if (relationId > 0) {
            List<ReferenceVariant> byRelationId = all.stream()
                .filter(reference -> reference.entry().relationId() == relationId)
                .toList();
            if (!byRelationId.isEmpty()) {
                return byRelationId;
            }
        }

        List<ReferenceVariant> byRoute = all.stream().filter(reference -> {
            String shapeId = gtfsId(relation, GtfsFeedTags.SHAPE_ID, reference);
            return hasId(relation, GtfsFeedTags.ROUTE_ID, reference, reference.entry().variant().getRouteId())
                && (shapeId.isEmpty() || shapeId.equals(reference.entry().variant().getShapeId()));
        }).toList();
        if (!byRoute.isEmpty()) {
            return byRoute;
        }
        List<ReferenceVariant> byShape = all.stream().filter(reference ->
            hasId(relation, GtfsFeedTags.SHAPE_ID, reference, reference.entry().variant().getShapeId())).toList();
        if (!byShape.isEmpty()) {
            return byShape;
        }

        String ref = safeTag(relation, "ref");
        String mode = safeTag(relation, "route");
        String network = safeTag(relation, "network");
        return all.stream().filter(reference -> {
            GtfsReferenceSnapshot snapshot = reference.snapshot();
            GtfsOperatorProfile lineProfile = snapshot.profile().forLine(snapshot.line());
            String operatorRefKey = lineProfile.getOperatorRefKey();
            String operatorRef = operatorRefKey.isEmpty() ? "" : safeTag(relation, operatorRefKey);
            boolean lineMatch = (!operatorRef.isEmpty() && operatorRef.equals(snapshot.line().getLineId()))
                || lineProfile.getLinePrefixes().isLine(ref, snapshot.line().getShortName())
                || lineProfile.getLinePrefixes().isLine(ref, reference.entry().route().getShortName());
            boolean modeMatch = mode.isEmpty() || mode.equals(snapshot.line().getOsmRouteType())
                || mode.equals(reference.entry().route().getOsmRouteType());
            boolean networkMatch = network.isEmpty() || snapshot.line().getNetwork().isEmpty()
                || network.equalsIgnoreCase(snapshot.line().getNetwork());
            return lineMatch && modeMatch && networkMatch;
        }).toList();
    }

    private static String gtfsId(Relation relation, String key, ReferenceVariant reference) {
        return reference.snapshot().profile().getFeedTags().get(relation, key);
    }

    private static boolean hasId(Relation relation, String key, ReferenceVariant reference, String id) {
        String own = gtfsId(relation, key, reference);
        return !own.isEmpty() && own.equals(id);
    }

    private static String safeTag(Relation relation, String key) {
        String value = relation.get(key);
        return value == null ? "" : value.trim();
    }

    private record ReferenceVariant(GtfsReferenceSnapshot snapshot, GtfsReferenceSnapshot.Entry entry) {
        String label() {
            GtfsVariant variant = entry.variant();
            String shape = variant.getShapeId().isEmpty() ? tr("no shape") : variant.getShapeId();
            String destination = variant.getHeadsign().isEmpty() ? entry.route().getDisplayLabel()
                : variant.getHeadsign();
            return tr("{0} — {1} — shape {2} — {3}", snapshot.feedSource(), destination, shape,
                trn("{0} stop", "{0} stops", variant.getStopIds().size(), variant.getStopIds().size()));
        }
    }

    /**
     * Returns the changes that give a relation the GTFS tags of what it was matched with.
     *
     * @param tags the tags of the relation
     * @param master whether it is a route_master
     * @param line the line it was matched with
     * @param variants the variant of the route, or of each route in the route_master
     * @return the new value for each key that changes; an empty value removes it
     */
    static Map<String, String> tagEdits(Map<String, String> tags, boolean master, LineMatch line, List<Variant> variants) {
        GtfsOperatorProfile profile = line.feed().profile();
        if (master) {
            return profile.forLine(line.line()).getFeedTags().masterEdits(tags,
                variants.stream().map(variant -> variant.pattern().getRouteId()).toList(), line.line().getRouteIds());
        }
        Variant variant = variants.get(0);
        return profile.forRoute(variant.route()).getFeedTags().routeEdits(tags, variant.pattern(), true);
    }

    /** Makes the changes in the tags of a relation editor. */
    static void apply(TagEditorModel model, Map<String, String> edits) {
        model.updateTags(edits.entrySet().stream().map(edit -> new Tag(edit.getKey(), edit.getValue())).toList());
    }

    /** Writes the GTFS tags of the match that {@link LookupAction} found, and changes nothing else. */
    private static final class AddTagsAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        private static final long serialVersionUID = 1L;

        private final LookupAction lookup;

        AddTagsAction(IRelationEditorActionAccess access, LookupAction lookup) {
            super(access);
            this.lookup = lookup;
            putValue(NAME, tr("Add GTFS tags"));
            putValue(SHORT_DESCRIPTION, tr("Write the gtfs: tags of the matching GTFS variant in the tags of this relation. "
                + "Nothing else changes."));
            new ImageProvider("dialogs/relation", "gtfs_tags.svg").getResource().attachImageIcon(this, true);
            setEnabled(false);
        }

        @Override
        public EditorButton place() {
            return EditorButton.RELATION;
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(!lookup.matches.isEmpty());
        }

        @Override
        public void actionPerformed(ActionEvent event) {
            lookup.addTags();
        }
    }

    private static final class LookupAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        @Override
        public EditorButton place() {
            return EditorButton.RELATION;
        }

        private static final long serialVersionUID = 1L;

        private final Timer debounce = new Timer(250, e -> runLookup());
        private final JLabel label = new JLabel();
        private final JToolBar status = new JToolBar();
        private final AddTagsAction addTags;

        private SwingWorker<?, ?> work;
        private long generation;
        private Query matchedQuery;
        private List<LineMatch> matches = List.of();
        private boolean retry;
        /** What the last click did, to show once the changed tags have been looked up. */
        private String done = "";

        LookupAction(IRelationEditorActionAccess access) {
            super(access);
            putValue(NAME, tr("Show GTFS data as a layer"));
            putValue(SHORT_DESCRIPTION, tr("Look up this route in the loaded GTFS feeds"));
            new ImageProvider("gtfs.svg").getResource().attachImageIcon(this, true);
            setEnabled(false);
            debounce.setRepeats(false);
            addTags = new AddTagsAction(access, this);

            status.setFloatable(false);
            status.setOpaque(false);
            status.setBorder(BorderFactory.createEmptyBorder());
            status.addSeparator();
            status.add(this);
            status.add(addTags);
            status.add(label);
            label.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
            // in a small window the text gets shorter, not the buttons
            label.setMinimumSize(new Dimension(0, 0));
            status.setVisible(false);

            access.getTagModel().addTableModelListener(e -> scheduleLookup());
            access.getMemberTableModel().addTableModelListener(e -> scheduleLookup());
            window().addHierarchyListener(e -> {
                if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                    scheduleLookup();
                }
            });
            SwingUtilities.invokeLater(this::scheduleLookup);
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(retry || !matches.isEmpty());
            addTags.updateEnabledState();
        }

        /** Returns the window: the table with the members is hidden while the tab with the ways and the stops is open. */
        private Component window() {
            return editorAccess.getEditor() instanceof Component window ? window : editorAccess.getMemberTable();
        }

        private void scheduleLookup() {
            generation++;
            debounce.stop();
            if (work != null) {
                work.cancel(true);
                work = null;
            }
            matches = List.of();
            matchedQuery = null;
            retry = false;
            updateEnabledState();
            if (!window().isShowing()) {
                return;
            }
            String type = editorAccess.getTagModel().getTags().get("type");
            if (!("route".equals(type) || "route_master".equals(type))) {
                status.setVisible(false);
                return;
            }
            if (FEEDS.isEmpty()) {
                putValue(SHORT_DESCRIPTION, tr("Load a feed in the GTFS browser to look up this relation"));
                label.setText("");
                installStatus();
                status.setVisible(RouteUtils.isVersionTwoPTRoute(EditorTags.of(editorAccess)));
                return;
            }
            installStatus();
            showStatus(tr("Looking up GTFS data…"));
            debounce.restart();
        }

        private void installStatus() {
            if (status.getParent() != null) {
                return;
            }
            // custom editors only have the buttons with the members, and the text as their tooltip
            JToolBar row = EditorTopRow.of(editorAccess.getMemberTable());
            if (row != null) {
                EditorTopRow.addLast(row, status);
                row.revalidate();
            }
        }

        private void showStatus(String message) {
            label.setText(message);
            label.setToolTipText(message);
            putValue(SHORT_DESCRIPTION, message);
            status.setVisible(true);
            status.revalidate();
        }

        private void runLookup() {
            Query query = readQuery(editorAccess);
            if (query == null) {
                showStatus(tr("No public transport relation to look up."));
                return;
            }
            long request = generation;
            List<Feed> feeds = List.copyOf(FEEDS.values());
            work = new SwingWorker<List<LineMatch>, Void>() {
                @Override
                protected List<LineMatch> doInBackground() throws Exception {
                    return GtfsRelationMatcher.match(query, feeds);
                }

                @Override
                protected void done() {
                    if (isCancelled() || request != generation) {
                        return;
                    }
                    work = null;
                    try {
                        matches = get();
                        matchedQuery = query;
                        updateEnabledState();
                        showStatus(done.isEmpty() ? matchStatus(matches, query) : done);
                        done = "";
                    } catch (ExecutionException ex) {
                        reportFailure(tr("GTFS lookup failed."), ex.getCause());
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            work.execute();
        }

        @Override
        public void actionPerformed(ActionEvent event) {
            if (retry) {
                scheduleLookup();
                return;
            }
            if (matches.isEmpty() || !Objects.equals(matchedQuery, readQuery(editorAccess))) {
                scheduleLookup();
                return;
            }
            Choice choice = chooseVariants(false);
            if (choice != null) {
                capture(choice.line(), choice.selections(), generation);
            }
        }

        /** The line and the variants the mapper chose. */
        private record Choice(LineMatch line, List<RouteChoices> routes, List<Variant> variants) {
            List<Selection> selections() {
                List<Selection> selections = new ArrayList<>();
                for (int i = 0; i < routes.size(); i++) {
                    Variant variant = variants.get(i);
                    selections.add(new Selection(variant.route(), variant.pattern(), null, routes.get(i).relation().relationId()));
                }
                return selections;
            }
        }

        /**
         * Asks which line and variants to take, where there are several.
         *
         * @param onlyRouteId whether only the GTFS route matters, so that variants of the same one need no question
         * @return the choice; or null if it was cancelled, or the relation changed meanwhile
         */
        private Choice chooseVariants(boolean onlyRouteId) {
            long request = generation;
            LineMatch line = choose(matches, tr("Choose a GTFS line"), LineMatch::label);
            if (line == null || request != generation) {
                return null;
            }
            List<Variant> variants = new ArrayList<>();
            for (RouteChoices choice : line.choices()) {
                boolean same = onlyRouteId
                    && choice.variants().stream().map(v -> v.pattern().getRouteId()).distinct().count() == 1;
                Variant variant = choose(same ? choice.variants().subList(0, 1) : choice.variants(),
                    tr("Choose a GTFS variant for relation {0}", choice.relation().relationId()), LookupAction::variantLabel);
                if (variant == null || request != generation) {
                    return null;
                }
                variants.add(variant);
            }
            if (!Objects.equals(matchedQuery, readQuery(editorAccess))) {
                scheduleLookup();
                return null;
            }
            return new Choice(line, line.choices(), variants);
        }

        /** Writes the GTFS tags in the tags of the editor; they are saved with the relation. */
        private void addTags() {
            Query query = readQuery(editorAccess);
            if (matches.isEmpty() || !Objects.equals(matchedQuery, query)) {
                scheduleLookup();
                return;
            }
            boolean master = query.line() != null;
            Choice choice = chooseVariants(master);
            if (choice == null) {
                return;
            }
            TagEditorModel model = editorAccess.getTagModel();
            Map<String, String> edits = tagEdits(model.getTags(), master, choice.line(), choice.variants());
            if (!edits.isEmpty()) {
                done = tr("GTFS tags changed: {0}", String.join(", ", edits.keySet()));
                apply(model, edits);
            } else if (master && !choice.line().feed().profile().forLine(choice.line().line()).getFeedTags().namesFeed()) {
                showStatus(tr("A route_master only gets GTFS tags if the GTFS profile has the code of the feed (tab GTFS tags)"));
            } else {
                showStatus(tr("The GTFS tags are right already"));
            }
        }

        private void capture(LineMatch line, List<Selection> selections, long request) {
            List<LineMatch> candidates = matches;
            matches = List.of();
            updateEnabledState();
            showStatus(tr("Reading the GTFS data…"));
            Feed feed = line.feed();
            work = new SwingWorker<GtfsReferenceSnapshot, Void>() {
                @Override
                protected GtfsReferenceSnapshot doInBackground() throws Exception {
                    return GtfsReferenceCapture.capture(feed.data(), feed.id(), feed.source(),
                        feed.profile(), line.line(), selections);
                }

                @Override
                protected void done() {
                    if (isCancelled() || request != generation) {
                        return;
                    }
                    work = null;
                    try {
                        GtfsReferenceCapture.addLayer(get());
                        matches = candidates;
                        updateEnabledState();
                        showStatus(tr("The GTFS layer is ready: {0}", line.label()));
                    } catch (ExecutionException ex) {
                        reportFailure(tr("Could not create the GTFS layer."), ex.getCause());
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            work.execute();
        }

        private void reportFailure(String message, Throwable failure) {
            Logging.warn(failure);
            retry = true;
            updateEnabledState();
            showStatus(tr("{0} Click to retry.", message));
        }

        private <T> T choose(List<T> options, String message, Function<T, String> display) {
            if (options.size() == 1) {
                return options.get(0);
            }
            List<String> labels = options.stream().map(display).toList();
            Set<String> seen = new HashSet<>();
            if (labels.stream().anyMatch(value -> !seen.add(value))) {
                List<String> numbered = new ArrayList<>();
                for (int i = 0; i < labels.size(); i++) {
                    T option = options.get(i);
                    String detail = option instanceof Variant variant ? String.join(" \u2192 ", variant.pattern().getStopIds())
                        : Integer.toString(i + 1);
                    numbered.add(labels.get(i) + " (" + detail + ")");
                }
                labels = numbered;
            }
            Object chosen = JOptionPane.showInputDialog(editorAccess.getMemberTable(), message,
                tr("Show GTFS data as a layer"), JOptionPane.QUESTION_MESSAGE, null, labels.toArray(), labels.get(0));
            return chosen == null ? null : options.get(labels.indexOf(chosen));
        }

        private static String variantLabel(Variant variant) {
            String description = variant.destination().isEmpty() ? variant.route().getDisplayLabel() : variant.destination();
            return tr("{0} — route {1}, shape {2}, {3}", description,
                variant.pattern().getRouteId(), variant.pattern().getShapeId(),
                trn("{0} stop", "{0} stops", variant.pattern().getStopIds().size(),
                    variant.pattern().getStopIds().size()));
        }

        private static String matchStatus(List<LineMatch> result, Query query) {
            if (result.isEmpty()) {
                return tr("No matching GTFS variant in the loaded feeds");
            }
            if (result.size() > 1) {
                return trn("{0} matching GTFS line", "{0} matching GTFS lines", result.size(), result.size());
            }
            LineMatch match = result.get(0);
            if (!match.isUnambiguous()) {
                return tr("GTFS match: {0}, with several variants to choose from", match.label());
            }
            if (query.line() != null) {
                return trn("GTFS match: {0} ({1} of {2} member route)", "GTFS match: {0} ({1} of {2} member routes)",
                    query.routes().size(), match.label(), match.choices().size(), query.routes().size());
            }
            if (match.choices().size() == 1) {
                Variant variant = match.choices().get(0).variants().get(0);
                if (!variant.destination().isEmpty()) {
                    return tr("GTFS match: {0} → {1}", match.label(), variant.destination());
                }
            }
            return tr("GTFS match: {0}", match.label());
        }
    }

    private static final class UpdateStopsAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        @Override
        public EditorButton place() {
            return EditorButton.UPDATE_STOPS;
        }

        private static final long serialVersionUID = 1L;

        UpdateStopsAction(IRelationEditorActionAccess access) {
            super(access, org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION);
            putValue(NAME, tr("Update stops from GTFS"));
            putValue(SHORT_DESCRIPTION,
                tr("Fetch the stops of the matching GTFS variant and update this route''s stop order"));
            new ImageProvider("dialogs/relation", "gpx_select.svg").getResource().attachImageIcon(this, true);
            updateEnabledState();
        }

        @Override
        protected void updateEnabledState() {
            Relation relation = editorAccess.getEditor().getRelation();
            setEnabled(relation != null && !findReferenceVariants(relation).isEmpty());
        }

        @Override
        public void actionPerformed(ActionEvent event) {
            if (!(editorAccess.getEditor() instanceof org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor editor)) {
                return;
            }
            editor.apply();
            Relation relation = editor.getRelation();
            List<ReferenceVariant> candidates = findReferenceVariants(relation);
            if (candidates.isEmpty()) {
                JOptionPane.showMessageDialog(editorAccess.getMemberTable(),
                    tr("No matching GTFS variant is available in the loaded GTFS data layers."));
                return;
            }

            ReferenceVariant selected = chooseVariant(candidates);
            if (selected == null) {
                return;
            }
            if (relation.getDataSet() == null) {
                JOptionPane.showMessageDialog(editorAccess.getMemberTable(),
                    tr("The route relation is no longer in an active OSM data layer."));
                return;
            }

            GtfsReferenceSnapshot snapshot = selected.snapshot();
            GtfsReferenceSnapshot.Entry entry = selected.entry();
            org.openstreetmap.josm.command.Command command = GtfsOsmIntegrator.buildApplyVariantCommand(
                relation.getDataSet(), entry.route(), entry.variant(), null, snapshot.stops(), relation, true,
                snapshot.profile()
            );
            if (command.getChildren().isEmpty()) {
                JOptionPane.showMessageDialog(editorAccess.getMemberTable(), tr("The route already is as in the feed."));
                return;
            }
            org.openstreetmap.josm.data.UndoRedoHandler.getInstance().add(command);
            editor.reloadDataFromRelation();
            StopAreaCreator.afterRoutes(editorAccess.getEditor().getLayer(), List.of(relation));
        }

        private ReferenceVariant chooseVariant(List<ReferenceVariant> candidates) {
            if (candidates.size() == 1) {
                return candidates.get(0);
            }
            List<String> labels = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                labels.add((i + 1) + ". " + candidates.get(i).label());
            }
            Object chosen = JOptionPane.showInputDialog(
                editorAccess.getMemberTable(),
                tr("Choose the GTFS variant to use for this route:"),
                tr("Update stops from GTFS"),
                JOptionPane.QUESTION_MESSAGE,
                null,
                labels.toArray(),
                labels.get(0)
            );
            if (chosen == null) {
                return null;
            }
            int index = labels.indexOf(chosen.toString());
            return index < 0 ? null : candidates.get(index);
        }
    }

    private static Query readQuery(IRelationEditorActionAccess access) {
        Relation saved = access.getEditor().getRelation();
        if (!(access.getChangedRelation() instanceof Relation changed)) {
            return null;
        }
        try {
            long relationId = saved == null ? 0 : saved.getId();
            if (changed.hasTag("type", "route")) {
                return new Query(null, List.of(readRoute(changed, relationId)));
            }
            if (changed.hasTag("type", "route_master")) {
                Route line = new Route(relationId, Map.copyOf(changed.getKeys()), List.of(), List.of());
                List<Route> routes = changed.getMembers().stream().filter(RelationMember::isRelation)
                    .map(RelationMember::getRelation).filter(r -> !r.isIncomplete() && r.hasTag("type", "route"))
                    .distinct().map(r -> readRoute(r, r.getId())).toList();
                return new Query(line, routes);
            }
            return null;
        } finally {
            if (changed != saved && changed.getDataSet() == null) {
                changed.setMembers(List.of());
            }
        }
    }

    private static Route readRoute(Relation relation, long relationId) {
        List<Stop> platforms = new ArrayList<>();
        List<Stop> stopPositions = new ArrayList<>();
        List<Segment> itinerary = new ArrayList<>();
        for (RelationMember member : relation.getMembers()) {
            OsmPrimitive primitive = member.getMember();
            if (primitive.isIncomplete() || primitive.isDeleted()) {
                continue;
            }
            String role = member.getRole();
            if (PLATFORM_ROLES.contains(role)) {
                platforms.add(copyStop(primitive));
            } else if (STOP_ROLES.contains(role)) {
                stopPositions.add(copyStop(primitive));
            } else if (primitive instanceof Way way && !way.hasTag("public_transport", "platform")) {
                itinerary.addAll(GtfsLookupGeometry.segments(way.getNodes().stream()
                    .map(node -> node.isLatLonKnown() ? node.getCoor() : null).toList()));
            }
        }
        List<Stop> ordered = platforms.isEmpty() ? stopPositions : platforms;
        return new Route(relationId, Map.copyOf(relation.getKeys()), List.copyOf(ordered), List.copyOf(itinerary));
    }

    private static Stop copyStop(OsmPrimitive primitive) {
        LatLon location = primitive.getBBox().isValid() ? primitive.getBBox().getCenter() : null;
        return new Stop(new PlatformKey(primitive.getType(), primitive.getUniqueId()),
            Map.copyOf(primitive.getKeys()), location);
    }
}

