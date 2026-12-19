// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.util.List;

/** Finds the GTFS trip variants that run along a trip, e.g. from the feed open in the GTFS browser. */
@FunctionalInterface
public interface TripLinker {

    /** Returns the variants whose stops are a consecutive part of the trip's stops, longest first. */
    List<GtfsVariantRef> link(Trip trip);
}
