// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Remembers which operator profile the mapper uses for a feed. The start of the route ids tells that for some feeds
 * only. A feed is known by the names of its agencies, as its file name and content change with every new edition.
 */
final class GtfsFeedProfiles {

    static final String PREF = "pt_assistant.gtfs.feed_profiles";

    private GtfsFeedProfiles() {
    }

    /**
     * Returns the profile that was used for the feed of these agencies.
     *
     * @param profiles the profiles there are
     * @param agencies the names of the agencies in the feed
     * @return the profile, or null if none was chosen or it is gone
     */
    static GtfsOperatorProfile find(List<GtfsOperatorProfile> profiles, List<String> agencies) {
        String key = key(agencies);
        for (List<String> entry : Config.getPref().getListOfLists(PREF)) {
            if (!key.isEmpty() && entry.size() == 2 && entry.get(0).equals(key)) {
                return profiles.stream().filter(p -> p.getId().equals(entry.get(1))).findFirst().orElse(null);
            }
        }
        return null;
    }

    /**
     * Remembers the profile for the feed of these agencies.
     *
     * @param agencies the names of the agencies in the feed
     * @param profileId the id of the profile
     */
    static void remember(List<String> agencies, String profileId) {
        String key = key(agencies);
        if (key.isEmpty()) {
            return;
        }
        List<List<String>> entries = new ArrayList<>(Config.getPref().getListOfLists(PREF));
        entries.removeIf(e -> e.isEmpty() || e.get(0).equals(key));
        // JOSM looks for null in the lists, which those of List.of do not allow
        entries.add(new ArrayList<>(List.of(key, profileId)));
        Config.getPref().putListOfLists(PREF, entries);
    }

    private static String key(List<String> agencies) {
        return String.join("; ", agencies.stream().filter(a -> !a.isBlank()).sorted().toList());
    }
}
