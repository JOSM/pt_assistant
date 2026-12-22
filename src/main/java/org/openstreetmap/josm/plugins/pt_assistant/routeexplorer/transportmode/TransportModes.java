// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.transportmode;

import java.util.Set;

/**
 * All transport modes. They are kept here and not in {@link ITransportMode}, because an interface that creates
 * instances of its own subclasses while it is initialised can deadlock class initialisation.
 */
public final class TransportModes {
    /** One instance of every transport mode. */
    public static final Set<ITransportMode> ALL = Set.of(
        new BicycleTransportMode(),
        new BusTransportMode(),
        new HorseTransportMode(),
        new PedestrianTransportMode(),
        new TrolleyBusTransportMode()
    );

    private TransportModes() {
        // static only
    }
}
