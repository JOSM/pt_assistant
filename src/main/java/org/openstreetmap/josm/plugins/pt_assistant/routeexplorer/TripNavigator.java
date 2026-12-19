// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.network.BundleSegment;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;

/** The units the route explorer steps through on a trip of the {@link org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork}. */
final class TripNavigator {

    /**
     * A stretch of the trip inside one bundle segment: trip ways {@code fromWay} to {@code toWay}.
     */
    record SegmentRun(BundleSegment segment, int fromWay, int toWay, List<Way> ways) {
    }

    private final Trip trip;
    private final List<SegmentRun> runs = new ArrayList<>();
    private final List<Integer> gaps = new ArrayList<>();

    TripNavigator(Trip trip) {
        this.trip = trip;
        List<TripWay> ways = trip.ways();
        int start = 0;
        for (int i = 1; i <= ways.size(); i++) {
            if (i == ways.size() || ways.get(i).segment() != ways.get(start).segment()
                || ways.get(i).indexInSegment() != ways.get(i - 1).indexInSegment() + 1) {
                runs.add(new SegmentRun(ways.get(start).segment(), start, i - 1,
                    ways.subList(start, i).stream().map(w -> w.way().way()).toList()));
                start = i;
            }
            if (i < ways.size() && !ways.get(i).linkedToPrevious()) {
                gaps.add(i);
            }
        }
    }

    Trip trip() {
        return trip;
    }

    List<Leg> legs() {
        return trip.legs();
    }

    List<SegmentRun> runs() {
        return runs;
    }

    /** Returns trip way indices that do not connect to the way before them. */
    List<Integer> gaps() {
        return gaps;
    }

    /** Returns the index of the run containing trip way {@code wayIndex}, or -1. */
    int runAt(int wayIndex) {
        for (int i = 0; i < runs.size(); i++) {
            if (runs.get(i).fromWay() <= wayIndex && wayIndex <= runs.get(i).toWay()) {
                return i;
            }
        }
        return -1;
    }

    /** Returns the index of the first leg ending at or after trip way {@code wayIndex}, or -1. */
    int legAt(int wayIndex) {
        List<Leg> legs = trip.legs();
        for (int i = 0; i < legs.size(); i++) {
            if (legs.get(i).toWay() >= wayIndex) {
                return i;
            }
        }
        return -1;
    }

    /** Returns the first gap after (n &gt; 0) or before (n &lt; 0) trip way {@code wayIndex}, or -1. */
    int gapFrom(int wayIndex, int n) {
        if (n > 0) {
            return gaps.stream().filter(g -> g > wayIndex).findFirst().orElse(-1);
        }
        int found = -1;
        for (int g : gaps) {
            if (g < wayIndex) {
                found = g;
            }
        }
        return found;
    }
}
