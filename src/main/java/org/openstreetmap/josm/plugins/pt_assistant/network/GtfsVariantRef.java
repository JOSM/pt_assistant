// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

/**
 * A GTFS trip variant that runs along (part of) a {@link Trip}: its stops are the trip's visits {@code fromVisit} to
 * {@code toVisit}, in order and without gaps.
 *
 * @param fromVisit index into {@link Trip#visits()} of the variant's first stop
 * @param toVisit index of its last stop
 */
public record GtfsVariantRef(String routeId, String shapeId, String headsign, int tripCount, int fromVisit,
    int toVisit) {

    /** Returns whether the variant runs the whole trip, rather than a shorter part of it. */
    public boolean whole(Trip trip) {
        return fromVisit == 0 && toVisit == trip.visits().size() - 1;
    }
}
