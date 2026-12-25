// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/** Remembers the feeds that were opened in the GTFS browser, to switch between them. */
final class GtfsRecentFeeds {

    static final String PREF = "pt_assistant.gtfs.recent_feeds";
    private static final int MAX_FEEDS = 15;

    private GtfsRecentFeeds() {
    }

    /**
     * A feed that was opened before.
     *
     * @param source the archive or folder it was opened from
     * @param data the folder with its Parquet files, which can be the source itself
     * @param agencies who runs its lines, to recognise it by; empty if not known
     * @param filter the filter of the list of lines when the feed was last used
     */
    record Entry(Path source, Path data, String agencies, String filter) {

        /** Returns what to call the feed in a list. */
        String label() {
            // a copy is called after its feed, with a hash behind it
            String file = GtfsParquetCache.isCopy(source) ? source.getFileName().toString().replaceFirst("-[0-9a-f]{16}$", "")
                : String.valueOf(source.getFileName());
            return agencies.isEmpty() ? file : agencies + " — " + file;
        }

        /** Returns what to open: the source, or the copy of its data if the source is gone; null if both are. */
        Path existing() {
            return Files.exists(source) ? source : GtfsParquetCache.isCopy(data) ? data : null;
        }
    }

    /**
     * Returns the feeds that were opened before, the last one first. As long as none is remembered, these are those
     * that there is a copy of in the cache.
     *
     * @param cacheRoot where the copies are
     */
    static List<Entry> list(Path cacheRoot) {
        List<Entry> entries = stored();
        if (!Config.getPref().getKeySet().contains(PREF) && Files.isDirectory(cacheRoot)) {
            try (Stream<Path> copies = Files.list(cacheRoot)) {
                copies.filter(GtfsParquetCache::isCopy).sorted()
                    .forEach(copy -> entries.add(new Entry(copy, copy, "", "")));
            } catch (IOException e) {
                Logging.warn(e);
            }
        }
        return entries;
    }

    private static List<Entry> stored() {
        List<Entry> entries = new ArrayList<>();
        for (List<String> values : Config.getPref().getListOfLists(PREF)) {
            if (values.size() == 4) {
                try {
                    entries.add(new Entry(Path.of(values.get(0)), Path.of(values.get(1)), values.get(2), values.get(3)));
                } catch (InvalidPathException e) {
                    Logging.warn(e);
                }
            }
        }
        return entries;
    }

    /** Returns the remembered feed that was opened from this archive or folder, or null. */
    static Entry find(Path cacheRoot, Path source) {
        Path path = source.toAbsolutePath().normalize();
        return list(cacheRoot).stream().filter(entry -> entry.source().equals(path)).findFirst().orElse(null);
    }

    /**
     * Puts a feed that was opened first in the list.
     *
     * @param cacheRoot where the copies are
     * @param source the archive or folder it was opened from
     * @param data the folder with its Parquet files
     * @param agencies the names of its agencies
     */
    static void opened(Path cacheRoot, Path source, Path data, List<String> agencies) {
        Path path = source.toAbsolutePath().normalize();
        Path folder = data.toAbsolutePath().normalize();
        List<Entry> entries = list(cacheRoot);
        // the same data under another name is the same feed
        String filter = entries.stream().filter(entry -> entry.source().equals(path) || entry.data().equals(folder))
            .map(Entry::filter).findFirst().orElse("");
        entries.removeIf(entry -> entry.source().equals(path) || entry.data().equals(folder));
        entries.add(0, new Entry(path, folder, describe(agencies), filter));
        store(entries);
    }

    /** Remembers the filter of the list of lines for a feed that was opened. */
    static void rememberFilter(Path cacheRoot, Path source, String filter) {
        Path path = source.toAbsolutePath().normalize();
        List<Entry> entries = list(cacheRoot);
        entries.replaceAll(entry -> entry.source().equals(path)
            ? new Entry(entry.source(), entry.data(), entry.agencies(), filter) : entry);
        store(entries);
    }

    private static String describe(List<String> agencies) {
        List<String> names = agencies.stream().filter(name -> !name.isBlank()).toList();
        return names.size() > 2 ? tr("{0} and others", names.get(0)) : String.join(", ", names);
    }

    private static void store(List<Entry> entries) {
        // JOSM looks for null in the lists, which those of List.of do not allow
        List<List<String>> values = new ArrayList<>();
        entries.stream().limit(MAX_FEEDS).forEach(entry -> values.add(new ArrayList<>(List.of(
            entry.source().toString(), entry.data().toString(), entry.agencies(), entry.filter()))));
        Config.getPref().putListOfLists(PREF, values);
    }
}
