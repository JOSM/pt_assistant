// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

/**
 * Remembers for the rest of the JOSM session that Overpass failed, so that the plugin goes straight to the normal
 * OSM API downloads instead of waiting for Overpass to fail again each time. It is not stored: the next session
 * tries Overpass again.
 */
public final class OverpassStatus {

    private static volatile String failure;

    private OverpassStatus() {
    }

    /** Returns whether Overpass is still worth trying in this session. */
    public static boolean usable() {
        return failure == null;
    }

    /** Returns why Overpass is not used any more in this session, or null if it still is. */
    public static String failure() {
        return failure;
    }

    /** Records that Overpass failed: the rest of the session uses the OSM API. */
    public static void failed(String reason) {
        String s = shortMessage(reason);
        failure = s.isEmpty() ? "?" : s;
    }

    /**
     * Returns a server's error as one short line: without the HTML of an error page, without line breaks, and at
     * most 160 characters.
     */
    public static String shortMessage(String message) {
        if (message == null) {
            return "";
        }
        String s = message.replaceAll("(?s)<[^>]*>", " ").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&amp;", "&").replaceAll("\\s+", " ").trim();
        return s.length() > 160 ? s.substring(0, 157) + "..." : s;
    }

    /** Tries Overpass again (for tests, or when the user asks for it). */
    public static void reset() {
        failure = null;
    }
}
