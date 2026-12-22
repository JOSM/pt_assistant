// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Stroke;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.OsmUtils;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.gui.layer.validation.PaintVisitor;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.plugins.pt_assistant.network.CorridorView;
import org.openstreetmap.josm.plugins.pt_assistant.network.Line;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Pair;

/**
 * Visits the primitives to be visualized in the pt_assistant layer
 *
 * @author darya
 *
 */
public class PTAssistantPaintVisitor extends PaintVisitor {
    private static final String[] PUBLIC_TRANSPORT_NODE_ROLES = {"stop", "stop_entry_only", "stop_exit_only",
            "platform", "platform_entry_only", "platform_exit_only"};
    /** The graphics */
    private final Graphics g;
    /** The MapView */
    private final MapView mv;

    /**
     * Constructor
     *
     * @param g
     *            graphics
     * @param mv
     *            map view
     */
    public PTAssistantPaintVisitor(Graphics g, MapView mv) {
        super((Graphics2D) g, mv);
        this.g = g;
        this.mv = mv;
    }

    /**
     * Visits a collection of layer primitives, allowing multi-relation modes such as spider bundles
     * to coordinate across all selected routes.
     *
     * @param primitives primitives to render
     */
    public void visitPrimitives(Collection<OsmPrimitive> primitives) {
        // a pass of a reused visitor (the layer repaints at once with the last one) draws the labels again
        inPass = true;
        try {
            visitPass(primitives);
        } finally {
            inPass = false;
        }
        // the labels of all stops go over the geometry of every route of the pass
        drawAllStopRefLabelsIfDue();
    }

    private void visitPass(Collection<OsmPrimitive> primitives) {
        if (primitives == null || primitives.isEmpty()) {
            return;
        }
        if (PTProperties.getPaintViewMode() == PTViewMode.SPIDER_BUNDLES) {
            List<Relation> relations = new ArrayList<>();
            for (OsmPrimitive primitive : primitives) {
                if (primitive instanceof Relation relation) {
                    relations.add(relation);
                } else {
                    visit(primitive);
                }
            }
            if (!relations.isEmpty()) {
                visitSpiderBundles(relations);
            }
            return;
        }
        for (OsmPrimitive primitive : primitives) {
            visit(primitive);
        }
    }

    @Override
    public void visit(Relation r) {
        visitRelation(r);
        if (!inPass) {
            drawAllStopRefLabelsIfDue();
        }
    }

    private void visitRelation(Relation r) {
        if (PTProperties.INCLUDE_NON_PT_ROUTES.get()
                && (RouteUtils.isBicycleRoute(r) || RouteUtils.isFootRoute(r) || RouteUtils.isHorseRoute(r))) {
            drawCycleRoute(r);
            return;
        }
        switch (PTProperties.getPaintViewMode()) {
            case SPIDER_BUNDLES -> visitSpiderBundles(List.of(r));
            case LEGS -> visitLegs(r);
            case NETWORK_LEVELS -> visitNetworkLevels(r);
            case DEFAULT -> visitDefault(r);
        }
    }

    /** How wide a leg is drawn; twice as wide where it runs over a selected way. */
    private static final float LEG_WIDTH = 6f;
    private static final float[] LEG_GAP_DASH = {8f, 6f};
    /** How far apart the lanes of a spider bundle are, and how wide each is: the colours touch. */
    private static final double SPIDER_LANE_PX = 6.0;
    private static final BasicStroke STROKE_SPIDER_LANE = new BasicStroke((float) SPIDER_LANE_PX, BasicStroke.CAP_ROUND,
        BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_CACHED_LEG = new BasicStroke(13f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_HALO_WIDE = new BasicStroke(17f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_HALO_NARROW = new BasicStroke(12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_SEGMENT = new BasicStroke(5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_SPLIT = new BasicStroke(7f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_NET_LEG = new BasicStroke(2.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
    private static final BasicStroke STROKE_NET_GAP_LEG = new BasicStroke(2.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
        10f, new float[] {6f, 4f}, 0f);
    private static final BasicStroke STROKE_SEGMENT_END = new BasicStroke(2.5f);
    private static final Font FONT_VISIT_NUMBER = new Font(Font.SANS_SERIF, Font.BOLD, 16);
    private static final Color COLOR_HALO_OUTER = new Color(255, 193, 7, 90);
    private static final Color COLOR_HALO_INNER = new Color(255, 255, 255, 140);
    private static final Color COLOR_LEG_STOP = new Color(0x1565C0);
    private static final Color COLOR_VISIT_BADGE = new Color(0x0D47A1);
    private static final Color COLOR_UNPLACED_STOP = new Color(120, 120, 120, 220);

    /** Whether the labels of all the routes' stops are still to be drawn, after the geometry of this pass. */
    private boolean allStopRefLabelsDue;
    /** Whether {@link #visitPrimitives} is running: the labels wait for its end. */
    private boolean inPass;

    /** The labels of all the routes' stops are to be drawn once, when the pass has drawn all the routes. */
    void requestAllStopRefLabels() {
        allStopRefLabelsDue = true;
    }

    /** Returns whether the labels of all stops were requested and not drawn yet; they are then no longer due. */
    boolean takeAllStopRefLabelsDue() {
        boolean due = allStopRefLabelsDue;
        allStopRefLabelsDue = false;
        return due;
    }

    private static Color withOpacity(Color base, int opacityPercent) {
        int alpha = Math.round((Math.max(0, Math.min(100, opacityPercent)) / 100.0f) * 255);
        return new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha);
    }

    private void visitDefault(Relation r) {
        boolean showStops = PTProperties.isShowStops(PTViewMode.DEFAULT);
        boolean showLabels = PTProperties.isShowStopLabels(PTViewMode.DEFAULT);
        int opacity = PTProperties.getModeOpacity(PTViewMode.DEFAULT);

        java.util.Set<RelationMember> rmSet = new java.util.HashSet<>();
        java.util.Set<RelationMember> revisitedWaySet = new java.util.HashSet<>();
        List<Way> visitedWays = new ArrayList<>();
        // first, draw primitives (colored bands before oneway triangles):
        for (RelationMember rm : r.getMembers()) {

            if (PTStop.isPTStopPosition(rm)) {
                if (showStops) {
                    drawStop(rm.getMember(), true);
                }
            } else if (PTStop.isPTPlatform(rm)) {
                if (showStops) {
                    drawStop(rm.getMember(), false);
                }
            } else if (RouteUtils.isPTWay(rm)) {
                if (rm.isWay()) {
                    if (rmSet.contains(rm)) {
                        if (revisitedWaySet.add(rm)) {
                            visit(rm.getWay().getNodes(), 0, true, opacity);
                        }
                    } else {
                        visit(rm.getWay().getNodes(), 0, false, opacity);
                        visitedWays.add(rm.getWay());
                    }
                } else if (rm.isRelation()) {
                    visit(rm.getRelation());
                }
                rmSet.add(rm);
            }
        }

        // draw oneway triangles on top of all colored bands
        for (Way w : visitedWays) {
            drawWayOnewayTriangles(w);
        }

        // show refs for all the relations in the layer
        if (showLabels) {
            showRefs(r);
        }
    }

    private void visitSpiderBundles(List<Relation> relations) {
        boolean showStops = PTProperties.isShowStops(PTViewMode.SPIDER_BUNDLES);
        boolean showLabels = PTProperties.isShowStopLabels(PTViewMode.SPIDER_BUNDLES);
        int opacity = PTProperties.getModeOpacity(PTViewMode.SPIDER_BUNDLES);
        int minWayLengthMeters = PTProperties.SPIDER_MIN_WAY_LENGTH_METERS.get();

        // routes known to the network model are drawn with one lane per line, in corridor orientation
        List<Relation> others = new ArrayList<>();
        java.util.Set<Line> shown = new java.util.LinkedHashSet<>();
        PtNetwork network = null;
        for (Relation r : relations) {
            if (network == null && r.getDataSet() != null) {
                network = PtNetwork.forDataSet(r.getDataSet());
            }
            List<Relation> routes = RouteUtils.isPTRoute(r) ? List.of(r)
                : r.getMemberPrimitivesList().stream().filter(Relation.class::isInstance).map(Relation.class::cast)
                    .filter(RouteUtils::isPTRoute).toList();
            boolean known = false;
            for (Relation route : routes) {
                Trip trip = network != null ? network.trip(route) : null;
                if (trip != null && trip.line() != null) {
                    shown.add(trip.line());
                    known = true;
                }
            }
            if (!known) {
                others.add(r);
            }
        }
        CorridorView view = network != null && !shown.isEmpty() ? CorridorView.of(network) : null;
        Map<Way, List<Color>> wayColors = SpiderOffsetCalculator.collectWayColors(others);
        drawSpiderSelectionHalos(relations, view, shown, wayColors, minWayLengthMeters);
        if (view != null) {
            for (CorridorView.WayLanes wl : view.all()) {
                List<Line> lanes = view.lanes(wl.way(), shown);
                if (lanes.isEmpty() || !SpiderOffsetCalculator.shouldShowWayForMinLength(wl.way(), minWayLengthMeters)) {
                    continue;
                }
                List<SpiderOffsetCalculator.OffsetPoint> screenPts = screenPoints(wl.way().getNodes(), wl.reversed());
                if (screenPts.size() < 2) {
                    continue;
                }
                for (int lane = 0; lane < lanes.size(); lane++) {
                    double offset = SpiderOffsetCalculator.laneOffset(lane, lanes.size(), SPIDER_LANE_PX);
                    drawPolyline(SpiderOffsetCalculator.offsetPolyline(screenPts, offset),
                        withOpacity(view.colour(lanes.get(lane)), opacity), STROKE_SPIDER_LANE);
                }
            }
            if (PTProperties.SPIDER_BADGES.get() && labelsAtThisScale()) {
                drawLineBadges(view, shown);
            }
        }

        for (Entry<Way, List<Color>> entry : wayColors.entrySet()) {
            Way way = entry.getKey();
            List<Color> colors = entry.getValue();
            if (!SpiderOffsetCalculator.shouldShowWayForMinLength(way, minWayLengthMeters)) {
                continue;
            }
            List<SpiderOffsetCalculator.OffsetPoint> screenPts = screenPoints(way.getNodes(), false);
            if (screenPts.size() < 2) {
                continue;
            }
            for (int lane = 0; lane < colors.size(); lane++) {
                double offset = SpiderOffsetCalculator.laneOffset(lane, colors.size(), SPIDER_LANE_PX);
                List<SpiderOffsetCalculator.OffsetPoint> offsetPts = SpiderOffsetCalculator.offsetPolyline(screenPts, offset);
                drawPolyline(offsetPts, withOpacity(colors.get(lane), opacity), STROKE_SPIDER_LANE);
            }
        }

        if (showStops || showLabels) {
            for (Relation r : relations) {
                if (showStops) {
                    for (RelationMember rm : r.getMembers()) {
                        if (PTStop.isPTStopPosition(rm)) {
                            drawStop(rm.getMember(), true);
                        } else if (PTStop.isPTPlatform(rm)) {
                            drawStop(rm.getMember(), false);
                        }
                    }
                }
                if (showLabels) {
                    showRefs(r);
                }
            }
        }
    }

    /**
     * An extra halo under the selected ways of the spider diagram, as wide as the bundle of lanes on each, drawn before
     * any lane so that it never covers one.
     */
    private void drawSpiderSelectionHalos(List<Relation> relations, CorridorView view, java.util.Set<Line> shown,
            Map<Way, List<Color>> wayColors, int minWayLengthMeters) {
        if (!(g instanceof Graphics2D)) {
            return;
        }
        java.util.Set<Way> selected = new java.util.LinkedHashSet<>();
        relations.stream().map(Relation::getDataSet).filter(java.util.Objects::nonNull).distinct()
            .forEach(ds -> selected.addAll(ds.getSelectedWays()));
        for (Way way : selected) {
            int lanes = Math.max(view != null ? view.lanes(way, shown).size() : 0,
                wayColors.getOrDefault(way, List.of()).size());
            if (lanes == 0 || !SpiderOffsetCalculator.shouldShowWayForMinLength(way, minWayLengthMeters)) {
                continue;
            }
            float bundle = (float) (lanes * SPIDER_LANE_PX);
            List<SpiderOffsetCalculator.OffsetPoint> points = screenPoints(way.getNodes(), false);
            drawPolyline(points, COLOR_HALO_OUTER,
                new BasicStroke(bundle + 11f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            drawPolyline(points, COLOR_HALO_INNER,
                new BasicStroke(bundle + 6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        }
    }

    /**
     * The legs between the stops, each in a colour of its own, the stretches that several legs run over in the mix of
     * their colours taking turns along it like a dashed line, with the stops and their visit numbers. Where a leg runs
     * over a selected way it is twice as wide there. A stop without a stop_position is tied to its ways by triangles.
     */
    /** How long each colour is along a stretch that several legs share. */
    private static final float ALTERNATE_DASH_PIXELS = 9f;

    private void visitLegs(Relation r) {
        Trip trip = r != null && r.getDataSet() != null && RouteUtils.isPTRoute(r)
            ? PtNetwork.forDataSet(r.getDataSet()).trip(r) : null;
        if (trip == null) {
            visitDefault(r);
            return;
        }
        boolean showStops = PTProperties.isShowStops(PTViewMode.LEGS);
        boolean showLabels = PTProperties.isShowStopLabels(PTViewMode.LEGS);
        int opacity = PTProperties.getModeOpacity(PTViewMode.LEGS);
        NetworkLevelsPlanner.Plan plan = NetworkLevelsPlanner.plan(trip);
        drawFocusHalo(r, trip);

        drawCachedLegs(r, opacity);

        java.util.Set<String> selectedEdges = new java.util.HashSet<>();
        for (Way way : r.getDataSet().getSelectedWays()) {
            for (int k = 0; k + 1 < way.getNodesCount(); k++) {
                selectedEdges.add(LegMixPlanner.edge(way.getNode(k), way.getNode(k + 1)));
            }
        }
        List<LegMixPlanner.Leg> legs = plan.legs().stream()
            .map(l -> new LegMixPlanner.Leg(l.nodes(), l.leg().gap())).toList();
        for (LegMixPlanner.Run run : LegMixPlanner.plan(legs)) {
            if (run.legs().size() < 2) {
                drawLegStretch(run.nodes(), withOpacity(run.colour(), Math.max(opacity, 70)),
                    run.gap() ? LEG_GAP_DASH : null, 0f, selectedEdges);
                continue;
            }
            // a stretch of several legs: their colours take turns along it, like a dashed line
            int n = run.legs().size();
            for (int k = 0; k < n; k++) {
                drawLegStretch(run.nodes(), withOpacity(LegMixPlanner.legColour(run.legs().get(k)), Math.max(opacity, 70)),
                    new float[] {ALTERNATE_DASH_PIXELS, ALTERNATE_DASH_PIXELS * (n - 1)}, ALTERNATE_DASH_PIXELS * (n - k),
                    selectedEdges);
            }
        }
        trip.ways().stream().map(tw -> tw.way().way()).distinct().forEach(this::drawWayOnewayTriangles);
        if (showStops && haloAtThisScale() && g instanceof Graphics2D g2d) {
            // a stop without a stop_position: which way or ways the model ties its platform to
            for (NetworkLevelsPlanner.StopMark mark : plan.stops()) {
                if (mark.placed()) {
                    drawPlatformWayTriangles(mark, g2d);
                }
            }
        }
        if (showStops) {
            Color stopColor = withOpacity(COLOR_LEG_STOP, Math.max(opacity, 60));
            for (NetworkLevelsPlanner.StopMark mark : plan.stops()) {
                if (!mark.placed()) {
                    drawUnplacedStop(mark.primitive());
                    continue;
                }
                drawStop(mark.primitive(), mark.stopPosition(), stopColor);
            }
        }
        if (showLabels && labelsAtThisScale()) {
            for (NetworkLevelsPlanner.StopMark mark : plan.stops()) {
                drawVisitNumbers(mark);
            }
        }
    }

    /**
     * One stretch of a leg, and on top of it, twice as wide, the parts of it that run over a selected way; the dashes of
     * the wide parts carry on where those of the stretch are, so the colours keep taking turns in step.
     */
    private void drawLegStretch(List<Node> nodes, Color colour, float[] dash, float phase,
            java.util.Set<String> selectedEdges) {
        drawPolyline(screenPoints(nodes, false), colour, legStroke(LEG_WIDTH, dash, phase));
        if (selectedEdges.isEmpty()) {
            return;
        }
        List<SpiderOffsetCalculator.OffsetPoint> piece = new ArrayList<>();
        double along = 0;
        double pieceStart = 0;
        for (int k = 0; k + 1 < nodes.size(); k++) {
            Node a = nodes.get(k);
            Node b = nodes.get(k + 1);
            if (!a.isDrawable() || !b.isDrawable()) {
                continue;
            }
            Point pa = mv.getPoint(a);
            Point pb = mv.getPoint(b);
            if (selectedEdges.contains(LegMixPlanner.edge(a, b))) {
                if (piece.isEmpty()) {
                    piece.add(new SpiderOffsetCalculator.OffsetPoint(pa.x, pa.y));
                    pieceStart = along;
                }
                piece.add(new SpiderOffsetCalculator.OffsetPoint(pb.x, pb.y));
            } else if (!piece.isEmpty()) {
                drawPolyline(piece, colour, legStroke(2 * LEG_WIDTH, dash, (float) (phase + pieceStart)));
                piece = new ArrayList<>();
            }
            along += pa.distance(pb);
        }
        if (!piece.isEmpty()) {
            drawPolyline(piece, colour, legStroke(2 * LEG_WIDTH, dash, (float) (phase + pieceStart)));
        }
    }

    private static BasicStroke legStroke(float width, float[] dash, float phase) {
        return dash == null ? new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
            : new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, dash, phase);
    }

    /**
     * The legs as the cache has them, in a wider, lighter line of the hue of the leg under the legs of the data: where
     * the two agree the light line is a border around the leg, where they differ it shows on its own, or the leg of
     * the data lies outside of it.
     */
    private void drawCachedLegs(Relation r, int opacity) {
        if (!(g instanceof Graphics2D) || r.isNew()) {
            return;
        }
        List<org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedLegs.Leg> cached =
            org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedLegs.of(r.getUniqueId(), () -> {
                var map = MainApplication.getMap();
                if (map != null && map.mapView != null) {
                    map.mapView.repaint();
                }
            });
        int index = 0;
        for (org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedLegs.Leg leg : cached) {
            Color colour = withOpacity(LegMixPlanner.lighter(LegMixPlanner.legColour(index++)), Math.max(opacity, 70));
            for (List<org.openstreetmap.josm.data.coor.LatLon> way : leg.ways()) {
                List<SpiderOffsetCalculator.OffsetPoint> points = new ArrayList<>();
                for (org.openstreetmap.josm.data.coor.LatLon p : way) {
                    Point pt = mv.getPoint(p);
                    points.add(new SpiderOffsetCalculator.OffsetPoint(pt.x, pt.y));
                }
                drawPolyline(points, colour, STROKE_CACHED_LEG);
            }
        }
    }

    /**
     * An extra halo under the route that is selected, or has the focus in the relation editor, so that it stands out
     * from the other routes that are drawn.
     */
    private void drawFocusHalo(Relation r, Trip trip) {
        if (!(g instanceof Graphics2D) || !PTAssistantLayerManager.PTLM.getLayer().isFocused(r)) {
            return;
        }
        List<Way> ways = trip.ways().stream().map(tw -> tw.way().way()).distinct().toList();
        for (Way way : ways) {
            drawPolyline(screenPoints(way.getNodes(), false), COLOR_HALO_OUTER, STROKE_HALO_WIDE);
        }
        for (Way way : ways) {
            drawPolyline(screenPoints(way.getNodes(), false), COLOR_HALO_INNER, STROKE_HALO_NARROW);
        }
    }

    /**
     * Levels 1 to 3 of the network model for one route: bundle segments in their own colours with a tick where one
     * ends, the legs as a thin line beside them, the ways on both sides of a split at or near a stop in two colours,
     * and each stop once with the numbers of its visits.
     */
    private void visitNetworkLevels(Relation r) {
        Trip trip = r != null && r.getDataSet() != null && RouteUtils.isPTRoute(r)
            ? PtNetwork.forDataSet(r.getDataSet()).trip(r) : null;
        if (trip == null) {
            visitDefault(r);
            return;
        }
        boolean showStops = PTProperties.isShowStops(PTViewMode.NETWORK_LEVELS);
        boolean showLabels = PTProperties.isShowStopLabels(PTViewMode.NETWORK_LEVELS);
        int opacity = PTProperties.getModeOpacity(PTViewMode.NETWORK_LEVELS);
        NetworkLevelsPlanner.Plan plan = NetworkLevelsPlanner.plan(trip);
        drawFocusHalo(r, trip);

        for (NetworkLevelsPlanner.SegmentPiece piece : plan.segments()) {
            drawPolyline(screenPoints(piece.nodes(), false), withOpacity(piece.colour(), opacity), STROKE_SEGMENT);
        }
        for (NetworkLevelsPlanner.StopSplit split : plan.splits()) {
            drawPolyline(screenPoints(split.arriving().getNodes(), false),
                withOpacity(NetworkLevelsPlanner.ARRIVING, Math.max(opacity, 70)), STROKE_SPLIT);
            drawPolyline(screenPoints(split.leaving().getNodes(), false),
                withOpacity(NetworkLevelsPlanner.LEAVING, Math.max(opacity, 70)), STROKE_SPLIT);
        }
        for (NetworkLevelsPlanner.SegmentEnd end : plan.segmentEnds()) {
            drawSegmentEnd(end);
        }
        for (NetworkLevelsPlanner.LegPiece leg : plan.legs()) {
            drawPolyline(SpiderOffsetCalculator.offsetPolyline(screenPoints(leg.nodes(), false), 8.0),
                withOpacity(leg.colour(), Math.max(opacity, 70)),
                leg.leg().gap() ? STROKE_NET_GAP_LEG : STROKE_NET_LEG);
        }
        trip.ways().stream().map(tw -> tw.way().way()).distinct().forEach(this::drawWayOnewayTriangles);
        if (showStops) {
            // under the stops: the shading that shows which platform and stop_position the model takes as one stop
            if (haloAtThisScale()) {
                for (NetworkLevelsPlanner.StopMark mark : plan.stops()) {
                    drawStopHalo(mark);
                }
            }
            for (NetworkLevelsPlanner.StopMark mark : plan.stops()) {
                if (!mark.placed()) {
                    drawUnplacedStop(mark.primitive());
                    continue;
                }
                drawStop(mark.primitive(), mark.stopPosition(), withOpacity(new Color(0x1565C0), Math.max(opacity, 60)));
            }
        }
        // the labels do not depend on the stops being drawn: the number of the stop in the sequence of the route
        if (showLabels && labelsAtThisScale()) {
            for (NetworkLevelsPlanner.StopMark mark : plan.stops()) {
                drawVisitNumbers(mark);
            }
        }
    }

    private double currentScale() {
        if (mv != null) {
            return mv.getScale();
        }
        var map = MainApplication.getMap();
        return map != null && map.mapView != null ? map.mapView.getScale() : 0.0;
    }

    /** The shading is left out from this scale on, as the labels are when they are set to hide: zoomed out it is mud. */
    private boolean haloAtThisScale() {
        return shouldShowLabels(currentScale(), true, PTProperties.LABEL_MAX_SCALE.get());
    }

    private static final Color HALO = new Color(0x00897B);

    /** Shades the platform and the stop_position of a stop, solid for a stop_area, dashed where only the route links them. */
    private void drawStopHalo(NetworkLevelsPlanner.StopMark mark) {
        StopHalos.Link link = StopHalos.linkOf(mark.stop());
        if (!(g instanceof Graphics2D g2d)) {
            return;
        }
        if (link == null) {
            drawPlatformWayTriangles(mark, g2d);
            return;
        }
        java.awt.geom.Area area = StopHalos.shape(mark.stop().platform(), mark.stop().stopPosition(), mark.stop().ways(), node -> {
            Point pt = mv.getPoint(node);
            return new java.awt.geom.Point2D.Double(pt.x, pt.y);
        }, 14);
        if (area == null) {
            return;
        }
        Color prevColor = g2d.getColor();
        Stroke prevStroke = g2d.getStroke();
        g2d.setColor(new Color(HALO.getRed(), HALO.getGreen(), HALO.getBlue(), 70));
        g2d.fill(area);
        g2d.setColor(new Color(HALO.getRed(), HALO.getGreen(), HALO.getBlue(), 200));
        g2d.setStroke(link == StopHalos.Link.STOP_AREA ? new BasicStroke(2f)
            : new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, new float[] {6f, 4f}, 0f));
        g2d.draw(area);
        g2d.setStroke(prevStroke);
        g2d.setColor(prevColor);
    }

    /**
     * A stop with a platform but no stop_position: rounded triangles from the platform to the one or two ways the
     * routes use there, in the colour of the stop halos.
     */
    private void drawPlatformWayTriangles(NetworkLevelsPlanner.StopMark mark, Graphics2D g2d) {
        if (mark.stop().platform() == null || mark.stop().stopPosition() != null) {
            return;
        }
        java.awt.geom.Area area = StopHalos.wayTriangles(mark.stop().platform(), mark.stop().ways(), node -> {
            Point pt = mv.getPoint(node);
            return new java.awt.geom.Point2D.Double(pt.x, pt.y);
        }, 14);
        if (area == null) {
            return;
        }
        Color prevColor = g2d.getColor();
        Stroke prevStroke = g2d.getStroke();
        g2d.setColor(new Color(HALO.getRed(), HALO.getGreen(), HALO.getBlue(), 70));
        g2d.fill(area);
        g2d.setColor(new Color(HALO.getRed(), HALO.getGreen(), HALO.getBlue(), 200));
        g2d.setStroke(new BasicStroke(1.5f));
        g2d.draw(area);
        g2d.setStroke(prevStroke);
        g2d.setColor(prevColor);
    }

    private void drawSegmentEnd(NetworkLevelsPlanner.SegmentEnd end) {
        if (!(g instanceof Graphics2D g2d) || !end.at().isDrawable() || !end.towards().isDrawable()) {
            return;
        }
        Point a = mv.getPoint(end.at());
        Point b = mv.getPoint(end.towards());
        double dx = a.x - b.x;
        double dy = a.y - b.y;
        double len = Math.hypot(dx, dy);
        if (len < 1e-6) {
            return;
        }
        double nx = -dy / len * 9;
        double ny = dx / len * 9;
        Stroke prevStroke = g2d.getStroke();
        Color prevColor = g2d.getColor();
        g2d.setColor(Color.BLACK);
        g2d.setStroke(STROKE_SEGMENT_END);
        g2d.drawLine((int) Math.round(a.x - nx), (int) Math.round(a.y - ny),
            (int) Math.round(a.x + nx), (int) Math.round(a.y + ny));
        g2d.setStroke(prevStroke);
        g2d.setColor(prevColor);
    }

    private void drawVisitNumbers(NetworkLevelsPlanner.StopMark mark) {
        if (mark.primitive().getBBox() == null || mark.primitive().getBBox().getCenter() == null) {
            return;
        }
        Point p = mv.getPoint(mark.primitive().getBBox().getCenter());
        String text = mark.visits().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        Color prevColor = g.getColor();
        Font prevFont = g.getFont();
        g.setFont(FONT_VISIT_NUMBER);
        java.awt.FontMetrics metrics = g.getFontMetrics();
        int width = metrics.stringWidth(text) + 10;
        int height = metrics.getAscent() + 6;
        int x = p.x + 12;
        int y = p.y - 12 - height;
        // a badge, so that the number reads on any background
        g.setColor(COLOR_VISIT_BADGE);
        g.fillRoundRect(x, y, width, height, 8, 8);
        g.setColor(Color.WHITE);
        g.drawRoundRect(x, y, width, height, 8, 8);
        g.drawString(text, x + 5, y + metrics.getAscent() + 2);
        g.setFont(prevFont);
        g.setColor(prevColor);
    }

    private List<SpiderOffsetCalculator.OffsetPoint> screenPoints(List<Node> nodes, boolean reversed) {
        List<SpiderOffsetCalculator.OffsetPoint> pts = new ArrayList<>(nodes.size());
        for (Node node : nodes) {
            if (node.isDrawable()) {
                Point pt = mv.getPoint(node);
                pts.add(new SpiderOffsetCalculator.OffsetPoint(pt.x, pt.y));
            }
        }
        if (reversed) {
            java.util.Collections.reverse(pts);
        }
        return pts;
    }

    private boolean labelsAtThisScale() {
        return shouldShowLabels(currentScale(), PTProperties.HIDE_LABELS_ABOVE_SCALE.get(), PTProperties.LABEL_MAX_SCALE.get());
    }

    /** Draws a row of line badges where lines join or leave a corridor, left of the direction of travel. */
    private void drawLineBadges(CorridorView view, java.util.Set<Line> shown) {
        if (!(g instanceof Graphics2D g2d)) {
            return;
        }
        Font prevFont = g2d.getFont();
        Color prevColor = g2d.getColor();
        g2d.setFont(prevFont.deriveFont(Font.BOLD, 11f));
        java.awt.FontMetrics fm = g2d.getFontMetrics();
        java.awt.Rectangle clip = g2d.getClipBounds();
        List<Point> drawn = new ArrayList<>();
        for (CorridorView.BadgeAnchor anchor : view.anchors()) {
            List<Line> lines = anchor.lines().stream().filter(shown::contains).toList();
            if (lines.isEmpty() || !anchor.node().isDrawable() || anchor.way().nodes().size() < 2) {
                continue;
            }
            Point at = mv.getPoint(anchor.node());
            if (clip != null && !clip.contains(at)) {
                continue;
            }
            if (drawn.stream().anyMatch(d -> d.distance(at) < 60)) {
                continue;
            }
            drawn.add(at);
            Point next = mv.getPoint(anchor.way().nodes().get(1));
            double dx = next.x - at.x;
            double dy = next.y - at.y;
            double len = Math.hypot(dx, dy);
            if (len < 1e-6) {
                continue;
            }
            // left of travel direction on screen (y grows downwards)
            double nx = dy / len;
            double ny = -dx / len;
            int h = fm.getHeight() + 2;
            int width = 0;
            for (Line l : lines) {
                width += fm.stringWidth(badgeText(l)) + 8 + 2;
            }
            int distance = 10 + lines.size() * 3 + h / 2;
            int cx = (int) Math.round(at.x + nx * distance);
            int cy = (int) Math.round(at.y + ny * distance);
            int x = cx - width / 2;
            int y = cy - h / 2;
            for (Line l : lines) {
                String text = badgeText(l);
                int w = fm.stringWidth(text) + 8;
                g2d.setColor(view.colour(l));
                g2d.fillRoundRect(x, y, w, h, 6, 6);
                g2d.setColor(new Color(0, 0, 0, 90));
                g2d.drawRoundRect(x, y, w, h, 6, 6);
                g2d.setColor(l.info().colour() != null ? LineColors.badgeForeground(l.info())
                    : readableOn(view.colour(l)));
                g2d.drawString(text, x + 4, y + (h + fm.getAscent() - fm.getDescent()) / 2);
                x += w + 2;
            }
        }
        g2d.setFont(prevFont);
        g2d.setColor(prevColor);
    }

    private static String badgeText(Line line) {
        String ref = line.info().ref();
        return ref == null || ref.isBlank() ? "?" : ref;
    }

    private static Color readableOn(Color bg) {
        double luminance = 0.2126 * bg.getRed() + 0.7152 * bg.getGreen() + 0.0722 * bg.getBlue();
        return luminance > 150 ? Color.BLACK : Color.WHITE;
    }

    private void drawUnplacedStop(OsmPrimitive primitive) {
        if (primitive.getBBox() == null || primitive.getBBox().getCenter() == null) {
            return;
        }
        Point p = mv.getPoint(primitive.getBBox().getCenter());
        Color prevColor = g.getColor();
        g.setColor(COLOR_UNPLACED_STOP);
        g.fillOval(p.x - 8, p.y - 8, 16, 16);
        g.setColor(Color.WHITE);
        g.drawLine(p.x - 4, p.y - 4, p.x + 4, p.y + 4);
        g.drawLine(p.x - 4, p.y + 4, p.x + 4, p.y - 4);
        g.setColor(prevColor);
    }

    private void drawPolyline(List<SpiderOffsetCalculator.OffsetPoint> points, Color color, Stroke stroke) {
        if (points.size() < 2 || !(g instanceof Graphics2D g2d)) {
            return;
        }
        Stroke prevStroke = g2d.getStroke();
        Color prevColor = g2d.getColor();
        g2d.setColor(color);
        g2d.setStroke(stroke);
        Path2D.Double path = new Path2D.Double();
        path.moveTo(points.get(0).x(), points.get(0).y());
        for (int i = 1; i < points.size(); i++) {
            path.lineTo(points.get(i).x(), points.get(i).y());
        }
        g2d.draw(path);
        g2d.setStroke(prevStroke);
        g2d.setColor(prevColor);
    }

    static boolean shouldShowLabels(double currentScale, boolean hideAboveScale, double maxScale) {
        if (!hideAboveScale) {
            return true;
        }
        return currentScale < maxScale;
    }

    private void showRefs(Relation r) {
        if (!labelsAtThisScale()) {
            return;
        }

        // in the end, draw labels of the given route r:
        HashMap<Long, String> stopOrderMap = new HashMap<>();
        // by role where a member is not downloaded; a platform and the stop_position next to it count as one stop
        int[] stopNumbers = StopRoles.numbers(r.getMembers());
        int memberIndex = -1;

        for (RelationMember rm : r.getMembers()) {
            memberIndex++;
            if (PTStop.isPTStop(rm)
                    || (rm.getMember().isIncomplete() && (rm.isNode() || rm.hasRole(PUBLIC_TRANSPORT_NODE_ROLES)))) {
                int stopCount = stopNumbers[memberIndex];

                StringBuilder sb = new StringBuilder();

                final Integer innerCount = stopCount;
                stopOrderMap.computeIfPresent(rm.getUniqueId(),
                        (x, y) -> sb.append(y).append(";").append(innerCount).toString());
                stopOrderMap.computeIfAbsent(rm.getUniqueId(), y -> sb
                        .append(r.hasKey("ref") ? r.get("ref") : (r.hasKey("name") ? r.get("name") : I18n.trc("abbreviation of not available: the route has no ref and no name", "NA")))
                        .append("-").append(innerCount).toString());

                if (PTStop.isPTStopPosition(rm)) {
                    drawStopLabelWithRefsOfRoutes(rm.getMember(), sb.toString(), false);
                } else if (PTStop.isPTPlatform(rm)) {
                    drawStopLabelWithRefsOfRoutes(rm.getMember(), sb.toString(), true);
                }
            }
        }

        // the magenta ref value of all the routes, once per paint pass, over the geometry of all of them
        requestAllStopRefLabels();
    }

    private void drawAllStopRefLabelsIfDue() {
        if (!takeAllStopRefLabelsDue()) {
            return;
        }
        Collection<Relation> allRelations = null;
        if (MainApplication.getLayerManager().getEditLayer() != null
                && MainApplication.getLayerManager().getEditLayer().getDataSet() != null)
            allRelations = MainApplication.getLayerManager().getEditLayer().getDataSet().getRelations();

        if (allRelations != null) {
            java.util.Set<OsmPrimitive> drawnStops = new java.util.HashSet<>();
            for (Relation rel : allRelations) {
                for (RelationMember rm : rel.getMembers()) {
                    if (PTStop.isPTStop(rm) || (rm.getMember().isIncomplete()
                            && (rm.isNode() || rm.hasRole(PUBLIC_TRANSPORT_NODE_ROLES)))) {
                        if ((PTStop.isPTStopPosition(rm) || PTStop.isPTPlatform(rm))
                                && drawnStops.add(rm.getMember())) {
                            drawStopLabel(rm.getMember());
                        }
                    }
                }
            }
        }
    }

    private void drawCycleRoute(Relation r) {

        List<RelationMember> members = new ArrayList<>(r.getMembers());
        members.removeIf(m -> !m.isWay());
        WayConnectionTypeCalculator connectionTypeCalculator = new WayConnectionTypeCalculator();
        List<WayConnectionType> links = connectionTypeCalculator.updateLinks(members);

        for (int i = 0; i < links.size(); i++) {
            WayConnectionType link = links.get(i);
            Way way = members.get(i).getWay();
            if (!link.isOnewayLoopForwardPart && !link.isOnewayLoopBackwardPart) {
                if (way.isSelected()) {
                    drawWay(way, new Color(0, 255, 0, 100));
                } else {
                    drawWay(way, new Color(0, 255, 255, 100));
                }
            } else if (link.isOnewayLoopForwardPart) {
                if (way.isSelected()) {
                    drawWay(way, new Color(255, 255, 0, 100));
                } else {
                    drawWay(way, new Color(255, 0, 0, 100));
                }
            } else {
                if (way.isSelected()) {
                    drawWay(way, new Color(128, 0, 128, 100));
                } else {
                    drawWay(way, new Color(0, 0, 255, 100));
                }
            }
        }
    }

    private void drawWay(Way way, Color color) {
        List<Node> nodes = way.getNodes();
        for (int i = 0; i < nodes.size() - 1; i++) {
            drawSegment(nodes.get(i), nodes.get(i + 1), color, 0, false);
        }
        drawWayOnewayTriangles(way);
    }

    private void drawWayOnewayTriangles(Way way) {
        if (way == null) {
            return;
        }
        int oneway = resolveWayOneway(way);
        if (oneway == 0) {
            return;
        }
        List<Node> nodes = way.getNodes();
        for (int i = 0; i < nodes.size() - 1; i++) {
            drawSegmentOnewayTriangles(nodes.get(i), nodes.get(i + 1), oneway);
        }
    }

    /**
     * Resolves the oneway visualization code for {@code w}:
     * {@code 0} two-way, {@code 1}/{@code -1} oneway, {@code 2}/{@code -2} oneway with PT exemption.
     */
    static int resolveWayOneway(Way w) {
        if (w == null || w.hasTag("oneway", "no")) {
            return 0;
        }
        int ptOneway = RouteUtils.isOnewayForPublicTransport(w);
        if (ptOneway != 0) {
            return ptOneway;
        }
        if (OsmUtils.isTrue(w.get("oneway")) || w.hasTag("junction", "roundabout")
                || w.hasTag("highway", "motorway")) {
            return 2;
        }
        if (OsmUtils.isReversed(w.get("oneway"))) {
            return -2;
        }
        return 0;
    }

    public void visit(Way w, boolean revisit) {
        if (w == null) {
            return;
        }

        visit(w.getNodes(), resolveWayOneway(w), revisit);
    }

    /**
     * Variation of the visit method that allows a special visualization of oneway
     * roads
     *
     * @param nodes
     *            nodes
     * @param oneway
     *            oneway
     * @param revisit if true, draw 3 separate lines
     */
    public void visit(List<Node> nodes, int oneway, boolean revisit) {
        visit(nodes, oneway, revisit, PTProperties.getModeOpacity(PTViewMode.DEFAULT));
    }

    private void visit(List<Node> nodes, int oneway, boolean revisit, int opacityPercent) {
        Node lastN = null;
        Color primary = withOpacity(new Color(128, 0, 128), opacityPercent);
        Color revisitedColor = withOpacity(new Color(0, 0, 0), Math.min(100, opacityPercent + 30));
        for (Node n : nodes) {
            if (lastN == null) {
                lastN = n;
                continue;
            }
            if (!revisit)
                drawSegment(lastN, n, primary, 0, revisit);
            else
                drawSegment(lastN, n, revisitedColor, 0, revisit);
            lastN = n;
        }
        if (oneway != 0) {
            lastN = null;
            for (Node n : nodes) {
                if (lastN == null) {
                    lastN = n;
                    continue;
                }
                drawSegmentOnewayTriangles(lastN, n, oneway);
                lastN = n;
            }
        }
    }

    /**
     * Draw a small rectangle. White if selected (as always) or red otherwise.
     *
     * @param n
     *            The node to draw.
     */
    @Override
    public void visit(Node n) {
        if (n.isDrawable() && isNodeVisible(n)) {
            drawNode(n, Color.BLUE);
        }
    }

    /**
     * Draws a line around the segment
     *
     * @param n1
     *            The first node of segment
     * @param n2
     *            The second node of segment
     * @param color
     *            The color
     * @param oneway oneway values:<ul>
     *   <li>0 two-way street</li>
     *   <li>1 oneway street in the way's direction</li>
     *   <li>2 oneway street in ways's direction but public transport allowed</li>
     *   <li>-1 oneway street in reverse direction</li>
     *   <li>-2 oneway street in reverse direction but public transport allowed</li>
     *   </ul>
     * @param revisit if true, draw 3 separate lines
     */
    protected void drawSegment(Node n1, Node n2, Color color, int oneway, boolean revisit) {
        if (n1.isDrawable() && n2.isDrawable() && isSegmentVisible(n1, n2)) {
            try {
                drawSegment(mv.getPoint(n1), mv.getPoint(n2), color, oneway, revisit);
            } catch (NullPointerException ex) {
                // do nothing
                Logging.trace(ex);
            }

        }
    }

    /**
     * Draws a line around the segment
     *
     * @param p1
     *            The first point of segment
     * @param p2
     *            The second point of segment
     * @param color
     *            The color
     * @param oneway oneway values:<ul>
     *   <li>0 two-way street</li>
     *   <li>1 oneway street in the way's direction</li>
     *   <li>2 oneway street in ways's direction but public transport allowed</li>
     *   <li>-1 oneway street in reverse direction</li>
     *   <li>-2 oneway street in reverse direction but public transport allowed</li>
     *   </ul>
     * @param revisit if true, draw 3 separate lines
     */
    protected void drawSegment(Point p1, Point p2, Color color, int oneway, boolean revisit) {

        double t = Math.atan2((double) p2.x - p1.x, (double) p2.y - p1.y);
        double cosT = 9 * Math.cos(t);
        double sinT = 9 * Math.sin(t);

        if (revisit) {
            // draw 3 separate lines
            g.setColor(new Color(0, 0, 0, 140));
            int[] xPointsMiddle = {(int) (p1.x + 0.3 * cosT), (int) (p2.x + 0.3 * cosT), (int) (p2.x - 0.3 * cosT),
                    (int) (p1.x - 0.3 * cosT) };
            int[] yPointsMiddle = {(int) (p1.y - 0.3 * sinT), (int) (p2.y - 0.3 * sinT), (int) (p2.y + 0.3 * sinT),
                    (int) (p1.y + 0.3 * sinT) };
            g.fillPolygon(xPointsMiddle, yPointsMiddle, 4);

            g.setColor(color);

            int[] xPointsBottom = {(int) (p1.x - cosT + 0.2 * cosT), (int) (p2.x - cosT + 0.2 * cosT),
                    (int) (p2.x - 1.3 * cosT), (int) (p1.x - 1.3 * cosT) };
            int[] yPointsBottom = {(int) (p1.y + sinT - 0.2 * sinT), (int) (p2.y + sinT - 0.2 * sinT),
                    (int) (p2.y + 1.3 * sinT), (int) (p1.y + 1.3 * sinT) };
            g.fillPolygon(xPointsBottom, yPointsBottom, 4);

            int[] xPointsTop = {(int) (p1.x + 1.3 * cosT), (int) (p2.x + 1.3 * cosT), (int) (p2.x + cosT - 0.2 * cosT),
                    (int) (p1.x + cosT - 0.2 * cosT) };
            int[] yPointsTop = {(int) (p1.y - 1.3 * sinT), (int) (p2.y - 1.3 * sinT), (int) (p2.y - sinT + 0.2 * sinT),
                    (int) (p1.y - sinT + 0.2 * sinT) };
            g.fillPolygon(xPointsTop, yPointsTop, 4);

        } else {
            int[] xPoints = {(int) (p1.x + cosT), (int) (p2.x + cosT), (int) (p2.x - cosT), (int) (p1.x - cosT) };
            int[] yPoints = {(int) (p1.y - sinT), (int) (p2.y - sinT), (int) (p2.y + sinT), (int) (p1.y + sinT) };
            g.setColor(color);
            g.fillPolygon(xPoints, yPoints, 4);
            g.fillOval(p1.x - 9, p1.y - 9, 18, 18);
            g.fillOval(p2.x - 9, p2.y - 9, 18, 18);
        }

        drawSegmentOnewayTriangles(p1, p2, oneway);

    }

    private void drawSegmentOnewayTriangles(Node n1, Node n2, int oneway) {
        if (oneway == 0 || !n1.isDrawable() || !n2.isDrawable() || !isSegmentVisible(n1, n2)) {
            return;
        }
        try {
            drawSegmentOnewayTriangles(mv.getPoint(n1), mv.getPoint(n2), oneway);
        } catch (NullPointerException ex) {
            Logging.trace(ex);
        }
    }

    private void drawSegmentOnewayTriangles(Point p1, Point p2, int oneway) {
        double segLen = Math.hypot((double) p2.x - p1.x, (double) p2.y - p1.y);
        if (oneway != 0 && segLen >= 6.0) {
            g.setColor(Color.WHITE);
            int dir = oneway > 0 ? 1 : -1;
            boolean hasExemption = Math.abs(oneway) == 2;
            int[][] fill = buildOnewayTriangle(p1, p2, dir, hasExemption);
            g.fillPolygon(fill[0], fill[1], 3);

            if (hasExemption) {
                int[][] outline = buildOnewayTriangle(p1, p2, -dir, true);
                if (g instanceof Graphics2D g2d) {
                    Stroke prevStroke = g2d.getStroke();
                    g2d.setStroke(new BasicStroke(1.2f));
                    g2d.drawPolygon(outline[0], outline[1], 3);
                    g2d.setStroke(prevStroke);
                } else {
                    g.drawPolygon(outline[0], outline[1], 3);
                }
            }
        }
    }

    static int[][] buildOnewayTriangle(Point p1, Point p2, int direction) {
        return buildOnewayTriangle(p1, p2, direction, false);
    }

    /**
     * Builds a direction triangle along segment {@code p1 -> p2}.
     * When {@code baseAtMiddle} is {@code true}, the 12px base sits on the segment midpoint
     * so paired opposite triangles touch base-to-base in a diamond shape.
     *
     * @param p1 segment start point
     * @param p2 segment end point
     * @param direction {@code +1} for {@code p1 -> p2}, {@code -1} for {@code p2 -> p1}
     * @param baseAtMiddle {@code true} to place the base at the midpoint, {@code false} to center the triangle
     * @return {@code {xCoords, yCoords}} of the 3 vertices
     */
    static int[][] buildOnewayTriangle(Point p1, Point p2, int direction, boolean baseAtMiddle) {
        double dx = (double) p2.x - p1.x;
        double dy = (double) p2.y - p1.y;
        double len = Math.hypot(dx, dy);
        double ux = len > 0 ? (dx / len) * (direction >= 0 ? 1.0 : -1.0) : 0.0;
        double uy = len > 0 ? (dy / len) * (direction >= 0 ? 1.0 : -1.0) : 0.0;
        double px = -uy;
        double py = ux;
        double middleX = (p1.x + p2.x) / 2.0;
        double middleY = (p1.y + p2.y) / 2.0;
        double halfWidth = 6.0;
        double baseOffset = baseAtMiddle ? 0.0 : -6.0;
        double tipOffset = baseAtMiddle ? 10.0 : 6.0;

        int[] xs = {
                (int) Math.round(middleX + baseOffset * ux + halfWidth * px),
                (int) Math.round(middleX + baseOffset * ux - halfWidth * px),
                (int) Math.round(middleX + tipOffset * ux)
        };
        int[] ys = {
                (int) Math.round(middleY + baseOffset * uy + halfWidth * py),
                (int) Math.round(middleY + baseOffset * uy - halfWidth * py),
                (int) Math.round(middleY + tipOffset * uy)
        };
        return new int[][] { xs, ys };
    }

    /**
     * Draws a circle around the node
     *
     * @param n
     *            The node
     * @param color
     *            The circle color
     */
    @Override
    protected void drawNode(Node n, Color color) {
        if (mv == null || g == null) {
            return;
        }
        Point p = mv.getPoint(n);
        if (p == null) {
            return;
        }
        g.setColor(color);
        g.drawOval(p.x - 5, p.y - 5, 10, 10);

    }

    /**
     * Draws s stop_position as a blue circle; draws a platform as a blue square
     *
     * @param primitive
     *            primitive
     * @param stopPosition whether to draw a circle (true) or square (false)
     */
    protected void drawStop(OsmPrimitive primitive, Boolean stopPosition) {
        drawStop(primitive, Boolean.TRUE.equals(stopPosition), Color.BLUE);
    }

    protected void drawStop(OsmPrimitive primitive, boolean stopPosition, Color color) {

        // find the point to which the stop visualization will be linked:
        Node n = new Node(primitive.getBBox().getCenter());

        Point p = mv.getPoint(n);

        g.setColor(color);

        if (stopPosition) {
            g.fillOval(p.x - 8, p.y - 8, 16, 16);
        } else {
            g.fillRect(p.x - 8, p.y - 8, 16, 16);
        }

    }

    /**
     * Draws the labels for the stops, which include the ordered position of the
     * stop in the route and the ref numbers of other routes that use this stop
     *
     * @param primitive
     *     primitive
     */
    protected void drawStopLabel(OsmPrimitive primitive) {
        // find the point to which the stop visualization will be linked:
        Node n = new Node(primitive.getBBox().getCenter());

        Point p = mv.getPoint(n);

        // draw the ref values of all parent routes:
        List<String> parentsLabelList = new ArrayList<>();

        for (OsmPrimitive parent : primitive.getReferrers()) {
            if (parent.getType().equals(OsmPrimitiveType.RELATION)) {
                Relation relation = (Relation) parent;
                if (RouteUtils.isVersionTwoPTRoute(relation) && relation.get("ref") != null
                        && !relation.get("ref").equals("")) {

                    boolean stringFound = false;
                    for (String s : parentsLabelList) {
                        if (s.equals(relation.get("ref"))) {
                            stringFound = true;
                        }
                    }
                    if (!stringFound) {
                        parentsLabelList.add(relation.get("ref"));
                    }

                }
            }
        }

        parentsLabelList.sort(new RefTagComparator());

        StringBuilder sb = new StringBuilder();
        for (String s : parentsLabelList) {
            sb.append(s).append(";");
        }

        if (sb.length() > 0) {
            // remove the last semicolon:
            String parentsLabel = sb.substring(0, sb.length() - 1);

            g.setColor(new Color(192, 41, 86));
            Font parentLabelFont = new Font("SansSerif", Font.ITALIC, 20);
            g.setFont(parentLabelFont);
            g.drawString(parentsLabel, p.x + 20, p.y + 20);
        }

    }

    protected void drawStopLabelWithRefsOfRoutes(OsmPrimitive primitive, String label, Boolean platform) {
        // find the point to which the stop visualization will be linked:
        Node n = new Node(primitive.getBBox().getCenter());

        Point p = mv.getPoint(n);

        if (label != null && !label.isEmpty()) {
            final Font stringFont = new Font(Font.SANS_SERIF, Font.PLAIN, 24);
            if (platform) {
                g.setColor(new Color(255, 255, 102));
                g.setFont(stringFont);
                g.drawString(label, p.x + 20, p.y - 40);
            } else {
                g.setColor(Color.WHITE);
                g.setFont(stringFont);
                g.drawString(label, p.x + 20, p.y - 20);
            }
        }
    }

    /**
     * Compares route ref numbers
     */
    public static class RefTagComparator implements Comparator<String> {
        private static final Pattern LEADING_UNSIGNED_INT_PATTERN = Pattern.compile("^([0-9]+).*$");

        @Override
        public int compare(final String s1, final String s2) {

            final boolean s1Empty = s1 == null || s1.isEmpty();
            final boolean s2Empty = s2 == null || s2.isEmpty();

            if (s1Empty || s2Empty) {
                // only s1 empty: -1 (s1 < s2)
                // only s2 empty: 1 (s2 < s1)
                // both empty: 0 (s1 == s2)
                return (s1Empty ? -1 : 0) + (s2Empty ? 1 : 0);
            }
            final Integer s1Number = getLeadingInt(s1);
            final Integer s2Number = getLeadingInt(s2);
            if (s1Number != null && s2Number != null) { // both start with integer
                return Integer.compare(s1Number, s2Number);
            } else if (s1Number != null) { // only s1 starts with integer
                return -1;
            } else if (s2Number != null) { // only s2 starts with integer
                return 1;
            }
            return s1.compareTo(s2);
        }

        private Integer getLeadingInt(final CharSequence stringValue) {
            final Matcher matcher = LEADING_UNSIGNED_INT_PATTERN.matcher(stringValue);
            if (matcher.matches()) {
                try {
                    return Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            return null;
        }
    }

    /**
     * Visualizes the fix variants, assigns colors to them based on their order
     *
     * @param fixVariants
     *            fix variants
     * @param wayColoring Color codes (A to E)
     */
    protected void visitFixVariants(Map<Character, List<PTWay>> fixVariants,
            Map<Way, List<Character>> wayColoring) {

        drawFixVariantsWithParallelLines(wayColoring);

        Color[] colors = {new Color(255, 0, 0, 150), new Color(0, 255, 0, 150), new Color(0, 0, 255, 150),
                new Color(255, 255, 0, 150), new Color(0, 255, 255, 150) };

        int colorIndex = 0;

        double letterX = MainApplication.getMap().mapView.getBounds().getMinX() + 20;
        double letterY = MainApplication.getMap().mapView.getBounds().getMinY() + 100;

        for (Entry<Character, List<PTWay>> entry : fixVariants.entrySet()) {
            Character c = entry.getKey();
            if (fixVariants.get(c) != null) {
                drawFixVariantLetter(c.toString(), colors[colorIndex % 5], letterX, letterY);
                colorIndex++;
                letterY = letterY + 60;
            }
        }

        // display the "Esc" label:
        if (!fixVariants.isEmpty()) {
            drawFixVariantLetter("Esc", Color.WHITE, letterX, letterY);
        }
    }

    @SuppressWarnings("unused")
    private void drawFixVariant(List<PTWay> fixVariant, Color color) {
        for (PTWay ptway : fixVariant) {
            for (Way way : ptway.getWays()) {
                for (Pair<Node, Node> nodePair : way.getNodePairs(false)) {
                    drawSegment(nodePair.a, nodePair.b, color, 0, false);
                }
            }
        }
    }

    protected void drawFixVariantsWithParallelLines(Map<Way, List<Character>> wayColoring) {

        HashMap<Character, Color> colors = new HashMap<>();
        colors.put('1', new Color(255, 0, 0, 200));
        colors.put('2', new Color(0, 255, 0, 200));
        colors.put('3', new Color(0, 0, 255, 200));
        colors.put('4', new Color(255, 255, 0, 200));
        colors.put('5', new Color(0, 255, 255, 200));

        for (Entry<Way, List<Character>> entry : wayColoring.entrySet()) {
            Way way = entry.getKey();
            List<Character> letterList = entry.getValue();
            List<Color> wayColors = new ArrayList<>();
            for (Character letter : letterList) {
                wayColors.add(colors.get(letter));
            }
            for (Pair<Node, Node> nodePair : way.getNodePairs(false)) {
                drawSegmentWithParallelLines(nodePair.a, nodePair.b, wayColors);
            }
        }
    }

    protected void drawSegmentWithParallelLines(Node n1, Node n2, List<Color> colors) {
        if (!n1.isDrawable() || !n2.isDrawable() || !isSegmentVisible(n1, n2)) {
            return;
        }

        Point p1 = mv.getPoint(n1);
        Point p2 = mv.getPoint(n2);
        double t = Math.atan2((double) p2.x - p1.x, (double) p2.y - p1.y);
        double cosT = 9 * Math.cos(t);
        double sinT = 9 * Math.sin(t);
        double heightCosT = 9 * Math.cos(t);
        double heightSinT = 9 * Math.sin(t);

        double prevPointX = p1.x;
        double prevPointY = p1.y;
        double nextPointX = p1.x + heightSinT;
        double nextPointY = p1.y + heightCosT;

        Color currentColor = colors.get(0);
        int i = 0;
        g.setColor(currentColor);
        g.fillOval(p1.x - 9, p1.y - 9, 18, 18);

        if (colors.size() == 1) {
            int[] xPoints = {(int) (p1.x + cosT), (int) (p2.x + cosT), (int) (p2.x - cosT), (int) (p1.x - cosT) };
            int[] yPoints = {(int) (p1.y - sinT), (int) (p2.y - sinT), (int) (p2.y + sinT), (int) (p1.y + sinT) };
            g.setColor(currentColor);
            g.fillPolygon(xPoints, yPoints, 4);
        } else {
            boolean iterate = true;
            while (iterate) {
                currentColor = colors.get(i % colors.size());

                int[] xPoints = {(int) (prevPointX + cosT), (int) (nextPointX + cosT), (int) (nextPointX - cosT),
                        (int) (prevPointX - cosT) };
                int[] yPoints = {(int) (prevPointY - sinT), (int) (nextPointY - sinT), (int) (nextPointY + sinT),
                        (int) (prevPointY + sinT) };
                g.setColor(currentColor);
                g.fillPolygon(xPoints, yPoints, 4);

                prevPointX = prevPointX + heightSinT;
                prevPointY = prevPointY + heightCosT;
                nextPointX = nextPointX + heightSinT;
                nextPointY = nextPointY + heightCosT;
                i++;
                if ((p1.x < p2.x && nextPointX >= p2.x) || (p1.x >= p2.x && nextPointX <= p2.x)) {
                    iterate = false;
                }
            }

            int[] lastXPoints = {(int) (prevPointX + cosT), (int) (p2.x + cosT), (int) (p2.x - cosT),
                    (int) (prevPointX - cosT) };
            int[] lastYPoints = {(int) (prevPointY - sinT), (int) (p2.y - sinT), (int) (p2.y + sinT),
                    (int) (prevPointY + sinT) };
            g.setColor(currentColor);
            g.fillPolygon(lastXPoints, lastYPoints, 4);
        }

        g.setColor(currentColor);
        g.fillOval(p2.x - 9, p2.y - 9, 18, 18);
    }

    /**
     * Visuallizes the letters for each fix variant
     *
     * @param letter
     *            letter
     * @param color
     *            color
     * @param letterX
     *            letter X
     * @param letterY
     *            letter Y
     */
    private void drawFixVariantLetter(String letter, Color color, double letterX, double letterY) {
        g.setColor(color);
        Font stringFont = new Font("SansSerif", Font.PLAIN, 50);
        g.setFont(stringFont);
        try {
            g.drawString(letter, (int) letterX, (int) letterY);
            g.drawString(letter, (int) letterX, (int) letterY);
        } catch (NullPointerException ex) {
            // do nothing
            Logging.trace(ex);
        }

    }

}
