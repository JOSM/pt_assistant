// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import org.openstreetmap.josm.tools.OpenBrowser;
import org.openstreetmap.josm.tools.Utils;

/** The pages of PTNA, the Public Transport Network Analysis, about GTFS feeds. */
final class PtnaLinks {

    private static final String SITE = "https://ptna.openstreetmap.de/";
    /** The feeds that PTNA has, by country, each with its address and licence. */
    static final String FEEDS = SITE + "gtfs/index.html";

    private PtnaLinks() {
    }

    /** Returns the page with the address and the licence of a feed. */
    static String feed(String feedCode) {
        return SITE + "en/gtfs-details.php?feed=" + Utils.encodeUrl(feedCode);
    }

    /**
     * Returns the page about a GTFS route.
     *
     * @param feedCode the code of the feed
     * @param routeId its route_id
     * @param relationId the route_master or route in OSM to compare it with; 0 or less for none, which shows the
     *        trips of the GTFS route
     */
    static String route(String feedCode, String routeId, long relationId) {
        String query = "?feed=" + Utils.encodeUrl(feedCode) + "&route_id=" + Utils.encodeUrl(routeId);
        return relationId > 0 ? SITE + "gtfs/compare-routes.php" + query + "&relation=" + relationId
            : SITE + "gtfs/" + feedCode.substring(0, 2) + "/trips.php" + query;
    }

    static void open(String url) {
        OpenBrowser.displayUrl(url);
    }
}
