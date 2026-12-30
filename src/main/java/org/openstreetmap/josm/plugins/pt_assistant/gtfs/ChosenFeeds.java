// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * Remembers which feeds were downloaded from {@link FeedFinderDialog}. The web browser downloads them, so a file is
 * recognised by its name, and by being newer than the click.
 */
final class ChosenFeeds {

    static final String PREF = "pt_assistant.gtfs.chosen_feeds";
    private static final int MAX = 20;

    private ChosenFeeds() {
    }

    /**
     * A feed that was chosen.
     *
     * @param title what the catalogue calls it
     * @param code the code PTNA has for it, or an empty string
     */
    record Chosen(String title, String code) {
    }

    /** Remembers that a feed is being downloaded from this address. */
    static void remember(FeedCatalog.Feed feed, String code, String url, long now) {
        List<List<String>> all = new ArrayList<>();
        // the preferences do not take a list that refuses to look for null
        all.add(Arrays.asList(Long.toString(now), fileName(url), feed.title(), code));
        all.addAll(Config.getPref().getListOfLists(PREF));
        Config.getPref().putListOfLists(PREF, all.subList(0, Math.min(MAX, all.size())));
    }

    /** Returns the feed that a file is, or null if it was not downloaded from the list of feeds. */
    static Chosen find(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            // some file systems only keep whole seconds
            long modified = Files.getLastModifiedTime(file).toMillis() + 2000;
            // a second download of the same name gets a number behind it
            String name = file.getFileName().toString().replaceFirst("\\s?\\(\\d+\\)(?=(\\.\\w+)?$)", "");
            for (List<String> chosen : Config.getPref().getListOfLists(PREF)) {
                if (chosen.size() == 4 && chosen.get(1).equals(name) && Long.parseLong(chosen.get(0)) <= modified) {
                    return new Chosen(chosen.get(2), chosen.get(3));
                }
            }
        } catch (IOException | NumberFormatException e) {
            Logging.warn(e);
        }
        return null;
    }

    private static String fileName(String url) {
        String path = url.replaceFirst("[?#].*$", "");
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
