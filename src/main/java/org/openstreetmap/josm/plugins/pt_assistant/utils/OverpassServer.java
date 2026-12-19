// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.regex.Pattern;

import org.openstreetmap.josm.io.OverpassDownloadReader;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Which Overpass server the plugin's own queries go to: the NextGIS server when the user configured an API key for
 * it in the NextGIS Overpass plugin, otherwise the server of JOSM's download preferences.
 */
public final class OverpassServer {

    /** The preference in which the NextGIS Overpass plugin keeps the user's API key. */
    static final String NEXTGIS_KEY_PREF = "nextgisoverpass.apikey";
    /** Anything else cannot be a key, and does not go into a URL. */
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]+");

    private OverpassServer() {
    }

    /** Returns whether the queries go to the NextGIS server. */
    public static boolean isNextGis() {
        return !nextGisKey().isEmpty();
    }

    /** Returns the server's API URL, ending in a slash; it holds the API key when it is the NextGIS server. */
    public static String url() {
        String key = nextGisKey();
        if (!key.isEmpty()) {
            return "https://overpass.nextgis.com/my-" + key + "/api/";
        }
        String server = OverpassDownloadReader.OVERPASS_SERVER.get();
        return server.endsWith("/") ? server : server + "/";
    }

    /** Returns the server's name, without the API key: for messages and logs. */
    public static String name() {
        if (isNextGis()) {
            return "overpass.nextgis.com";
        }
        String server = OverpassDownloadReader.OVERPASS_SERVER.get();
        try {
            String host = new java.net.URI(server).getHost();
            return host == null ? server : host;
        } catch (java.net.URISyntaxException e) {
            return server;
        }
    }

    private static String nextGisKey() {
        String key = Config.getPref().get(NEXTGIS_KEY_PREF, "");
        key = key == null ? "" : key.trim();
        return KEY.matcher(key).matches() ? key : "";
    }
}
