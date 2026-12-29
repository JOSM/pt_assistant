// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

/**
 * OSM object tags
 *
 * @author Rodion Scherbakov
 */
public final class OSMTags {

    public static final String STOP_POSITION_TAG_VALUE = "stop_position";
    public static final String YES_TAG_VALUE = "yes";
    public static final String RAILWAY_TAG = "railway";
    public static final String TRAM_STOP_TAG_VALUE = "tram_stop";
    public static final String TRAM_TAG = "tram";
    public static final String BUS_TAG = "bus";
    public static final String HIGHWAY_TAG = "highway";

    public static final String BUS_STOP_TAG_VALUE = "bus_stop";
    public static final String PUBLIC_TRANSPORT_TAG = "public_transport";
    public static final String PLATFORM_TAG_VALUE = "platform";

    /** See <a href="https://wiki.openstreetmap.org/wiki/Key:route">Key:route</a>. */
    public static final String KEY_ROUTE = "route";

    private OSMTags() {
        // Hide default constructor
    }
}
