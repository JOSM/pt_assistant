// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

/**
 * One way of a trip's path.
 *
 * @param memberIndex its index among the route relation's members
 * @param linkedToPrevious whether it is joined to the previous way of the trip (false at a gap)
 * @param segment the bundle segment it belongs to
 * @param indexInSegment its index in {@link BundleSegment#ways()}
 */
public record TripWay(DirectedWay way, int memberIndex, boolean linkedToPrevious, BundleSegment segment,
    int indexInSegment) {
}
