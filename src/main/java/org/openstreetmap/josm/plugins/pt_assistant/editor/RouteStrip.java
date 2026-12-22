// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;

/**
 * What the route editor draws: one row per way the trip travels, first way at the bottom, with the stops next to the
 * ways they lie on. Stops that cannot be placed on the path are listed separately.
 */
public final class RouteStrip {

    /**
     * A stop drawn next to a row.
     *
     * @param visit the trip's visit of the stop
     * @param visitIndex index into {@link Trip#visits()}
     * @param row the index of the row the stop is drawn next to
     * @param fraction where along the row's way the stop lies, 0 = where the trip enters it, 1 = where it leaves
     */
    public record StopMark(StopVisit visit, int visitIndex, int row, double fraction) {

        /** Returns whether the stop lies where this way joins the next one. */
        public boolean atJoint() {
            return fraction >= 1.0 && visit.departureWay() != visit.arrivalWay();
        }
    }

    /**
     * A way of the trip.
     *
     * @param index the index of the way in {@link Trip#ways()}
     * @param way the way of the trip shown in this row
     * @param segmentStart whether a new bundle segment starts here (other lines join or leave)
     * @param gapBefore whether the way does not connect to the one before it
     * @param stops the stops drawn next to this row
     */
    public record Row(int index, TripWay way, boolean segmentStart, boolean gapBefore, List<StopMark> stops) {
    }

    private final Trip trip;
    private final boolean leftHand;
    private final List<Row> rows = new ArrayList<>();
    private final List<StopMark> marks = new ArrayList<>();
    private final List<StopVisit> unplaced = new ArrayList<>();
    private final boolean editable;

    public RouteStrip(Trip trip, boolean leftHand) {
        this.trip = trip;
        this.leftHand = leftHand;
        List<TripWay> ways = trip.ways();
        List<List<StopMark>> stopsByRow = new ArrayList<>();
        ways.forEach(w -> stopsByRow.add(new ArrayList<>()));
        List<StopVisit> visits = trip.visits();
        for (int v = 0; v < visits.size(); v++) {
            StopVisit visit = visits.get(v);
            if (!visit.placed() || visit.wayIndex() >= ways.size()) {
                unplaced.add(visit);
                continue;
            }
            StopMark mark = new StopMark(visit, v, visit.wayIndex(), fraction(ways.get(visit.wayIndex()), visit.node()));
            stopsByRow.get(visit.wayIndex()).add(mark);
            marks.add(mark);
        }
        for (int i = 0; i < ways.size(); i++) {
            TripWay tw = ways.get(i);
            boolean segmentStart = i == 0 || ways.get(i - 1).segment() != tw.segment();
            List<StopMark> rowStops = stopsByRow.get(i);
            rowStops.sort((a, b) -> Double.compare(a.fraction(), b.fraction()));
            rows.add(new Row(i, tw, segmentStart, i > 0 && !tw.linkedToPrevious(), Collections.unmodifiableList(rowStops)));
        }
        this.editable = isFlat(trip);
    }

    private static double fraction(TripWay tw, Node node) {
        List<Node> nodes = tw.way().known() ? tw.way().nodes() : tw.way().way().getNodes();
        int index = nodes.indexOf(node);
        if (index < 0 || nodes.size() < 2) {
            return 0.5;
        }
        return index / (double) (nodes.size() - 1);
    }

    /** Whether every way of the trip is a direct member of the relation, so that members can be edited here. */
    private static boolean isFlat(Trip trip) {
        List<RelationMember> members = trip.relation().getMembers();
        for (TripWay tw : trip.ways()) {
            int m = tw.memberIndex();
            if (m < 0 || m >= members.size() || members.get(m).getMember() != tw.way().way()) {
                return false;
            }
        }
        for (RelationMember member : members) {
            if (member.isRelation()) {
                return false;
            }
        }
        return true;
    }

    public Trip trip() {
        return trip;
    }

    /** Returns whether stops are drawn on the left of the ways. */
    public boolean leftHand() {
        return leftHand;
    }

    /** Returns the rows, first way of the trip first (drawn at the bottom). */
    public List<Row> rows() {
        return Collections.unmodifiableList(rows);
    }

    /** Returns all placed stops in the order of the trip's visits. */
    public List<StopMark> marks() {
        return Collections.unmodifiableList(marks);
    }

    /** Returns the stops that could not be placed on the path. */
    public List<StopVisit> unplaced() {
        return Collections.unmodifiableList(unplaced);
    }

    /** Returns whether the members can be edited here (no sub-relations in the route). */
    public boolean editable() {
        return editable;
    }

    /** Returns the first row of the way, or -1. */
    public int rowOf(Way way) {
        for (Row row : rows) {
            if (row.way().way().way() == way) {
                return row.index();
            }
        }
        return -1;
    }

    /** Returns the stop shown for a platform or stop_position, or null. */
    public StopMark markOf(OsmPrimitive primitive) {
        for (StopMark mark : marks) {
            if (mark.visit().stop().platform() == primitive || mark.visit().stop().stopPosition() == primitive) {
                return mark;
            }
        }
        return null;
    }

    /** Returns the position of a visit along the path (row + fraction), or NaN if unplaced. */
    public double position(StopVisit visit) {
        for (StopMark mark : marks) {
            if (mark.visit() == visit) {
                return mark.row() + mark.fraction();
            }
        }
        return Double.NaN;
    }
}
