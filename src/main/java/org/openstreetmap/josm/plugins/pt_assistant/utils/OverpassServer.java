// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.preferences.StringProperty;
import org.openstreetmap.josm.io.OverpassDownloadReader;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Which Overpass server the plugin's own queries go to: the one chosen in the preferences of the plugin. Without a
 * choice it is the NextGIS server when the user configured an API key for
 * it in the NextGIS Overpass plugin, otherwise the server of JOSM's download preferences.
 */
public final class OverpassServer {

    /** The preference in which the NextGIS Overpass plugin keeps the user's API key. */
    static final String NEXTGIS_KEY_PREF = "nextgisoverpass.apikey";
    /** The URL of the server the user chose for this plugin; empty to follow the other plugin and JOSM. */
    private static final StringProperty CHOSEN = new StringProperty("pt_assistant.overpass-server", "");
    /** Anything else cannot be a key, and does not go into a URL. */
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]+");

    private OverpassServer() {
    }

    /** Returns the URL of the server the user chose for this plugin; empty if there is none. */
    public static String chosen() {
        String url = CHOSEN.get().trim();
        return isValid(url) ? url : "";
    }

    /**
     * Chooses a server for this plugin.
     *
     * @param url the URL of its API, or empty to follow the NextGIS Overpass plugin and JOSM
     * @return false if this is not the URL of a server; the choice stays as it was
     */
    public static boolean choose(String url) {
        String wanted = url == null ? "" : url.trim();
        if (!wanted.isEmpty() && !isValid(wanted)) {
            return false;
        }
        if (!wanted.equals(chosen())) {
            CHOSEN.put(wanted);
            // that another server failed says nothing about this one
            OverpassStatus.reset();
        }
        return true;
    }

    /** Returns the servers to choose from: that of JOSM, and those used in JOSM before. */
    public static List<String> known() {
        Set<String> urls = new LinkedHashSet<>();
        if (!chosen().isEmpty()) {
            urls.add(chosen());
        }
        urls.add(OverpassDownloadReader.OVERPASS_SERVER.get());
        urls.addAll(OverpassDownloadReader.OVERPASS_SERVER_HISTORY.get());
        return urls.stream().filter(OverpassServer::isValid).toList();
    }

    private static boolean isValid(String url) {
        try {
            java.net.URI uri = new java.net.URI(url);
            return uri.getHost() != null && uri.getQuery() == null && uri.getFragment() == null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    /** Returns whether the queries go to the NextGIS server, with the key of its plugin. */
    public static boolean isNextGis() {
        return chosen().isEmpty() && !nextGisKey().isEmpty();
    }

    /** Returns the server's API URL, ending in a slash; it holds the API key when it is the NextGIS server. */
    public static String url() {
        if (isNextGis()) {
            String key = nextGisKey();
            return "https://overpass.nextgis.com/my-" + key + "/api/";
        }
        String server = chosen().isEmpty() ? OverpassDownloadReader.OVERPASS_SERVER.get() : chosen();
        return server.endsWith("/") ? server : server + "/";
    }

    /** Returns the server's name, without the API key: for messages and logs. */
    public static String name() {
        if (isNextGis()) {
            return "overpass.nextgis.com";
        }
        String server = chosen().isEmpty() ? OverpassDownloadReader.OVERPASS_SERVER.get() : chosen();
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
