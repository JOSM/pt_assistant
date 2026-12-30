// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.openstreetmap.josm.io.CachedFile;

/**
 * The codes PTNA has for feeds, by the address of the feed. They are read from the scripts with which PTNA gets its
 * feeds, as far as these have the address in them. The scripts are not run.
 */
final class PtnaFeedCodes {

    private static final String URL = "https://codeload.github.com/osm-ToniE/gtfs-feeds/zip/refs/heads/master";
    private static final String NAME_SCRIPT = "/get-feed-name.sh";
    private static final String ADDRESS_SCRIPT = "/get-release-url.sh";
    private static final int MAX_SCRIPT = 100_000;
    private static final Pattern NAME = Pattern.compile("^\\s*echo\\s+[\"']?([^\"'\\s]+)[\"']?\\s*$", Pattern.MULTILINE);
    /** An address without variables, that is printed or that goes in a variable. */
    private static final Pattern ADDRESS = Pattern.compile(
        "^\\s*(?:echo\\s+|[A-Z_]*URL=)[\"']?(https?://[^\"'\\s$]+)[\"']?\\s*$", Pattern.MULTILINE);

    private final Map<String, String> codes;

    private PtnaFeedCodes(Map<String, String> codes) {
        this.codes = codes;
    }

    /** Returns no codes at all. */
    static PtnaFeedCodes none() {
        return new PtnaFeedCodes(Map.of());
    }

    /** Gets the codes, at most once a week. */
    static PtnaFeedCodes load() throws IOException {
        try (CachedFile file = new CachedFile(URL)) {
            file.setMaxAge(7 * CachedFile.DAYS);
            PtnaFeedCodes read;
            try (InputStream in = file.getInputStream()) {
                read = read(in);
            }
            if (read.codes.isEmpty()) {
                // most likely an error page, which must not stay for a week
                file.clear();
                throw new IOException("No feeds in " + URL);
            }
            return read;
        }
    }

    static PtnaFeedCodes read(InputStream in) throws IOException {
        Map<String, String> names = new HashMap<>();
        Map<String, Set<String>> addresses = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String path = entry.getName();
                if (path.endsWith(NAME_SCRIPT)) {
                    Matcher m = NAME.matcher(text(zip));
                    if (m.find() && GtfsFeedTags.isCode(m.group(1))) {
                        names.put(path.substring(0, path.length() - NAME_SCRIPT.length()), m.group(1));
                    }
                } else if (path.endsWith(ADDRESS_SCRIPT)) {
                    Set<String> found = addresses.computeIfAbsent(
                        path.substring(0, path.length() - ADDRESS_SCRIPT.length()), k -> new HashSet<>());
                    ADDRESS.matcher(text(zip)).results().forEach(m -> found.add(FeedCatalog.address(m.group(1))));
                }
            }
        }
        Map<String, String> codes = new HashMap<>();
        // an address that several feeds share does not tell which one it is
        addresses.forEach((folder, found) -> found.forEach(address -> codes.merge(address,
            names.getOrDefault(folder, ""), (a, b) -> a.equals(b) ? a : "")));
        codes.values().removeIf(String::isEmpty);
        return new PtnaFeedCodes(codes);
    }

    private static String text(ZipInputStream zip) throws IOException {
        return new String(zip.readNBytes(MAX_SCRIPT), StandardCharsets.UTF_8);
    }

    /** Returns the code of a feed, or an empty string if it cannot be told. */
    String of(FeedCatalog.Feed feed) {
        String code = codes.get(FeedCatalog.address(feed.download()));
        return code != null ? code : feed.copy().isEmpty() ? ""
            : codes.getOrDefault(FeedCatalog.address(feed.copy()), "");
    }
}
