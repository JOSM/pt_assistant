// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;


import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.FlowLayout;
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

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorButton;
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

    /** Provides the GTFS reference action for the relation editor's members toolbar. */
    public static List<AbstractRelationEditorAction> relationEditorActions(IRelationEditorActionAccess editorAccess) {
        LookupAction action = new LookupAction(editorAccess);
        EDITORS.add(action);
        return List.of(action);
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
            String operatorRefKey = snapshot.profile().forLine(snapshot.line()).getOperatorRefKey();
            String operatorRef = operatorRefKey.isEmpty() ? "" : safeTag(relation, operatorRefKey);
            boolean lineMatch = (!operatorRef.isEmpty() && operatorRef.equals(snapshot.line().getLineId()))
                || (!ref.isEmpty() && (ref.equals(snapshot.line().getShortName())
                    || ref.equals(reference.entry().route().getShortName())));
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

    private static final class LookupAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        @Override
        public EditorButton place() {
            return EditorButton.RELATION;
        }

        private static final long serialVersionUID = 1L;

        private final Timer debounce = new Timer(250, e -> runLookup());
        private final JLabel label = new JLabel();
        private final JPanel status = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        private final JButton create = new JButton(this);

        private SwingWorker<?, ?> work;
        private long generation;
        private Query matchedQuery;
        private List<LineMatch> matches = List.of();
        private boolean retry;

        LookupAction(IRelationEditorActionAccess access) {
            super(access);
            putValue(NAME, tr("Create GTFS reference"));
            putValue(SHORT_DESCRIPTION, tr("Look up this route in the loaded GTFS feeds"));
            new ImageProvider("dialogs/relation", "gpx_select.svg").getResource().attachImageIcon(this, true);
            setEnabled(false);
            debounce.setRepeats(false);

            create.setHideActionText(false);
            create.setText(tr("Create GTFS reference"));
            status.add(label);
            status.add(create);
            status.setVisible(false);

            access.getTagModel().addTableModelListener(e -> scheduleLookup());
            access.getMemberTableModel().addTableModelListener(e -> scheduleLookup());
            access.getMemberTable().addHierarchyListener(e -> {
                if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                    scheduleLookup();
                }
            });
            SwingUtilities.invokeLater(this::scheduleLookup);
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(retry || !matches.isEmpty());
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
            if (!editorAccess.getMemberTable().isShowing()) {
                return;
            }
            String type = editorAccess.getTagModel().getTags().get("type");
            if (!("route".equals(type) || "route_master".equals(type))) {
                status.setVisible(false);
                return;
            }
            if (FEEDS.isEmpty()) {
                status.setVisible(false);
                putValue(SHORT_DESCRIPTION, tr("Load a feed in the GTFS browser to look up this relation"));
                return;
            }
            installStatus();
            showStatus(tr("Looking up GTFS reference…"));
            debounce.restart();
        }

        private void installStatus() {
            if (status.getParent() != null) {
                return;
            }
            // JOSM's standard editor puts the members and selection split pane inside a BorderLayout panel.
            // Custom editors still get the toolbar action and its status tooltip.
            Component split = SwingUtilities.getAncestorOfClass(JSplitPane.class, editorAccess.getMemberTable());
            Container host = split == null ? null : split.getParent();
            if (split instanceof JSplitPane pane && pane.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
                && host != null && host.getLayout() instanceof BorderLayout layout
                && layout.getLayoutComponent(BorderLayout.PAGE_START) == null
                && layout.getLayoutComponent(BorderLayout.NORTH) == null) {
                host.add(status, BorderLayout.PAGE_START);
            }
        }

        private void showStatus(String message) {
            label.setText(message);
            label.setToolTipText(message);
            putValue(SHORT_DESCRIPTION, message);
            create.setText(retry ? tr("Retry GTFS lookup") : tr("Create GTFS reference"));
            create.setVisible(!matches.isEmpty() || retry);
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
                        showStatus(matchStatus(matches, query));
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
            long request = generation;
            LineMatch line = choose(matches, tr("Choose a GTFS line"), LineMatch::label);
            if (line == null || request != generation) {
                return;
            }
            List<Selection> selections = new ArrayList<>();
            for (RouteChoices choice : line.choices()) {
                Variant variant = choose(choice.variants(),
                    tr("Choose a GTFS variant for relation {0}", choice.relation().relationId()), LookupAction::variantLabel);
                if (variant == null || request != generation) {
                    return;
                }
                selections.add(new Selection(variant.route(), variant.pattern(), null, choice.relation().relationId()));
            }
            if (!Objects.equals(matchedQuery, readQuery(editorAccess))) {
                scheduleLookup();
                return;
            }
            capture(line, selections, request);
        }

        private void capture(LineMatch line, List<Selection> selections, long request) {
            List<LineMatch> candidates = matches;
            matches = List.of();
            updateEnabledState();
            showStatus(tr("Capturing GTFS reference…"));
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
                        showStatus(tr("GTFS reference ready: {0}", line.label()));
                    } catch (ExecutionException ex) {
                        reportFailure(tr("Could not create the GTFS reference."), ex.getCause());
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
                tr("Create GTFS reference"), JOptionPane.QUESTION_MESSAGE, null, labels.toArray(), labels.get(0));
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
                return tr("GTFS match: {0}. Choose the variants to capture.", match.label());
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

