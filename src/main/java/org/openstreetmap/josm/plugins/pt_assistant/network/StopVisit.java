// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

/**
 * A trip calling at a stop.
 *
 * @param memberIndex index of the stop's (first) member in the route relation
 * @param wayIndex index into {@link Trip#ways()} of the way on which the trip stops, or -1 if it could not be placed
 * @param node the node on the trip's path where it stops, or null
 * @param arrivalWay the way on which the trip reaches the stop (null at the first stop, or if not placed)
 * @param departureWay the way on which it leaves (null at the last stop, or if not placed); the same as
 * {@code arrivalWay} when the stop lies inside a way
 */
public record StopVisit(PtStop stop, int memberIndex, int wayIndex, Node node, Way arrivalWay, Way departureWay) {

    /** Returns whether the visit could be placed on the trip's path. */
    public boolean placed() {
        return wayIndex >= 0;
    }
}
