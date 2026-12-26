// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.tools.RightAndLefthandTraffic;

/** On which side of a vehicle a platform is: vehicles stop at the ones on the side of the road they drive on. */
public final class TrafficSide {

    /** A platform closer than this to the line of the road, in metres, tells nothing. */
    private static final double ON_THE_LINE_METRES = 0.5;

    private TrafficSide() {
    }

    /**
     * Returns whether vehicles drive on the right.
     *
     * @param at a place
     * @return whether they drive on the right there
     */
    public static boolean isRightHand(LatLon at) {
        try {
            return RightAndLefthandTraffic.isRightHandTraffic(at);
        } catch (RuntimeException e) {
            // the territories are not loaded (tests): most of the world drives on the right
            return true;
        }
    }

    /**
     * Returns on which side of a vehicle that drives from one point to another a platform is.
     *
     * @param from where the vehicle comes from
     * @param to where it goes
     * @param platform the platform
     * @param rightHand whether vehicles drive on the right
     * @return 1 for the side they drive on, -1 for the other side, 0 if it is on the line or the points are the same
     */
    public static int of(LatLon from, LatLon to, LatLon platform, boolean rightHand) {
        double[] h = GeometryUtils.eastNorthMetres(from, to);
        double[] p = GeometryUtils.eastNorthMetres(from, platform);
        double length = Math.hypot(h[0], h[1]);
        double cross = h[0] * p[1] - h[1] * p[0];
        if (length == 0 || Math.abs(cross) / length < ON_THE_LINE_METRES) {
            return 0;
        }
        return cross < 0 == rightHand ? 1 : -1;
    }
}
