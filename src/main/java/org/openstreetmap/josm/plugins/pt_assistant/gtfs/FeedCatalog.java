// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.io.CachedFile;
import org.openstreetmap.josm.tools.Territories;

/** The GTFS feeds in the catalogue of the Mobility Database, and which of them are for an area. */
final class FeedCatalog {

    /** The list of all feeds, which is made anew every day. */
    private static final String URL = "https://files.mobilitydatabase.org/feeds_v2.csv";
    /** A box that is wider or higher than this can be wrong: some feeds have a stop at 0, 0 or in another continent. */
    private static final double LARGE_DEGREES = 10;
    /** How far from its country a feed with a large box can be, in degrees of latitude: about 150 km. */
    private static final double NEAR_DEGREES = 1.35;
    private static final int GRID = 8;
    private static final double KM_PER_DEGREE = 111.2;
    private static final Pattern ADDRESS = Pattern.compile("(?i)https?://(?:www\\.)?([^/?#]+)([^?#]*)(?:\\?([^#]*))?.*");

    private final List<Feed> feeds;

    private FeedCatalog(List<Feed> feeds) {
        this.feeds = feeds;
    }

    /** How the download address of a feed is protected. */
    enum Key {
        /** Everybody can download it. */
        NONE,
        /** The key goes in the address. */
        IN_ADDRESS,
        /** The key goes in a header of the request. */
        IN_HEADER
    }

    /**
     * A feed of the catalogue. Texts are empty if they are not known, and addresses are web addresses.
     *
     * @param provider who publishes it
     * @param name what it is called, apart from its provider
     * @param place the town and region
     * @param country the code of its country
     * @param box the area of its stops, or null
     * @param shapes whether it has shapes, or null
     * @param key whether the download needs a key
     * @param keyName what the key is called in the address or header
     * @param keyPage where to get the key
     * @param download the address of the feed
     * @param copy the address of the copy that the Mobility Database has
     * @param licence the page with the licence
     * @param note what else there is to say
     */
    record Feed(String provider, String name, String place, String country, Bounds box, Boolean shapes, Key key,
        String keyName, String keyPage, String download, String copy, String licence, String note) {

        String title() {
            return name.isEmpty() || name.equals(provider) ? provider : provider.isEmpty() ? name : provider + " — " + name;
        }

        double widthKm() {
            return box.getWidth() * KM_PER_DEGREE * Math.cos(Math.toRadians(box.getCenter().lat()));
        }

        double heightKm() {
            return box.getHeight() * KM_PER_DEGREE;
        }

        /** Returns the size of its area; those without a known one are the largest. */
        double area() {
            return box == null ? Double.MAX_VALUE : widthKm() * heightKm();
        }

        private boolean isLarge() {
            return box.getWidth() > LARGE_DEGREES || box.getHeight() > LARGE_DEGREES;
        }
    }

    /** Gets the catalogue, at most once a day. */
    static FeedCatalog load() throws IOException {
        try (CachedFile file = new CachedFile(URL)) {
            file.setMaxAge(CachedFile.DAYS).setCachingStrategy(CachedFile.CachingStrategy.IfModifiedSince);
            try (Reader reader = file.getContentReader()) {
                return read(reader);
            } catch (CatalogFormatException e) {
                // most likely an error page, which must not stay for a day
                file.clear();
                throw e;
            }
        }
    }

    /** What was received is not the catalogue. */
    static final class CatalogFormatException extends IOException {
        private static final long serialVersionUID = 1L;

        CatalogFormatException(String message) {
            super(message);
        }
    }

    /** Reads the feeds that can be used: GTFS with timetables, still kept up to date, with an address. */
    static FeedCatalog read(Reader csv) throws IOException {
        List<List<String>> rows = rows(csv);
        List<String> header = rows.isEmpty() ? List.of() : rows.get(0);
        if (!header.containsAll(List.of("data_type", "status", "provider", "urls.direct_download"))) {
            throw new CatalogFormatException("Not the list of feeds: " + URL);
        }
        // the same feed can be listed twice
        Map<String, Feed> byAddress = new LinkedHashMap<>();
        for (List<String> values : rows.subList(1, rows.size())) {
            Map<String, String> row = new HashMap<>();
            for (int i = 0; i < Math.min(values.size(), header.size()); i++) {
                row.put(header.get(i), values.get(i).trim());
            }
            if ("gtfs".equals(row.get("data_type")) && "active".equals(row.get("status"))) {
                Feed feed = feed(row);
                if (!feed.download().isEmpty()) {
                    byAddress.merge(address(feed.download()), feed, (a, b) -> known(b) > known(a) ? b : a);
                }
            }
        }
        return new FeedCatalog(List.copyOf(byAddress.values()));
    }

    /** Returns how much is known about a feed. */
    private static long known(Feed feed) {
        return Stream.of(feed.box() != null, feed.shapes() != null, !feed.licence().isEmpty()).filter(b -> b).count();
    }

    private static Feed feed(Map<String, String> row) {
        String place = String.join(", ", Stream.of("location.municipality", "location.subdivision_name")
            .map(k -> row.getOrDefault(k, "")).filter(s -> !s.isEmpty()).distinct().toList());
        String features = row.getOrDefault("features", "");
        Key key = switch (row.getOrDefault("urls.authentication_type", "")) {
            case "1" -> Key.IN_ADDRESS;
            case "2" -> Key.IN_HEADER;
            default -> Key.NONE;
        };
        return new Feed(row.getOrDefault("provider", ""), row.getOrDefault("name", ""), place,
            row.getOrDefault("location.country_code", ""), box(row),
            features.isEmpty() ? null : List.of(features.split("\\|")).contains("Shapes"), key,
            row.getOrDefault("urls.api_key_parameter_name", ""), web(row.get("urls.authentication_info")),
            web(row.get("urls.direct_download")), web(row.get("urls.latest")), web(row.get("urls.license")),
            row.getOrDefault("note", ""));
    }

    private static String web(String url) {
        return url != null && ADDRESS.matcher(url).matches() ? url : "";
    }

    private static Bounds box(Map<String, String> row) {
        try {
            String box = "location.bounding_box.";
            LatLon min = new LatLon(Double.parseDouble(row.getOrDefault(box + "minimum_latitude", "")),
                Double.parseDouble(row.getOrDefault(box + "minimum_longitude", "")));
            LatLon max = new LatLon(Double.parseDouble(row.getOrDefault(box + "maximum_latitude", "")),
                Double.parseDouble(row.getOrDefault(box + "maximum_longitude", "")));
            return min.isValid() && max.isValid() && min.lat() <= max.lat() ? new Bounds(min, max) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Splits comma-separated values in rows. A value between quotes can have commas and line breaks in it. */
    static List<List<String>> rows(Reader reader) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        int c = reader.read();
        while (c >= 0) {
            int next = reader.read();
            if (quoted) {
                if (c != '"') {
                    value.append((char) c);
                } else if (next == '"') {
                    value.append('"');
                    next = reader.read();
                } else {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',' || c == '\n') {
                row.add(value.toString());
                value.setLength(0);
                if (c == '\n') {
                    rows.add(row);
                    row = new ArrayList<>();
                }
            } else if (c != '\r' && c != '\uFEFF') {
                value.append((char) c);
            }
            c = next;
        }
        if (value.length() > 0 || !row.isEmpty()) {
            row.add(value.toString());
            rows.add(row);
        }
        return rows;
    }

    /**
     * Returns what identifies the address of a feed: without the protocol, www and parameters that have no value, as
     * the one for a key.
     */
    static String address(String url) {
        Matcher m = ADDRESS.matcher(url.trim());
        if (!m.matches()) {
            return url.trim();
        }
        String query = m.group(3) == null ? "" : String.join("&",
            Stream.of(m.group(3).split("&")).filter(p -> p.indexOf('=') > 0 && !p.endsWith("=")).sorted().toList());
        return m.group(1).toLowerCase(java.util.Locale.ROOT) + m.group(2).replaceAll("/+$", "")
            + (query.isEmpty() ? "" : "?" + query);
    }

    /**
     * Returns the feeds for an area, those with the smallest area of their own first.
     *
     * @param area where to look
     */
    List<Feed> in(Bounds area) {
        return in(area, FeedCatalog::isNear);
    }

    /**
     * As {@link #in(Bounds)}.
     *
     * @param area where to look
     * @param near tells whether a country is at or near an area
     */
    List<Feed> in(Bounds area, BiPredicate<String, Bounds> near) {
        Map<String, Boolean> asked = new HashMap<>();
        return feeds.stream()
            .filter(f -> f.box() == null || f.box().intersects(area))
            .filter(f -> (f.box() != null && !f.isLarge()) || asked.computeIfAbsent(f.country(), c -> near.test(c, area)))
            .sorted(Comparator.comparingDouble(Feed::area).thenComparing(Feed::title)).toList();
    }

    /** Returns whether a country is within some 150 km of an area. One that JOSM does not know can be anywhere. */
    static boolean isNear(String country, Bounds area) {
        if (!Territories.getKnownIso3166Codes().contains(country)) {
            return true;
        }
        double lonMargin = NEAR_DEGREES / Math.max(0.1, Math.cos(Math.toRadians(area.getCenter().lat())));
        double south = Math.max(-90, area.getMinLat() - NEAR_DEGREES);
        double north = Math.min(90, area.getMaxLat() + NEAR_DEGREES);
        double west = area.getMinLon() - lonMargin;
        double east = area.getMinLon() + area.getWidth() + lonMargin;
        for (int i = 0; i <= GRID; i++) {
            for (int j = 0; j <= GRID; j++) {
                double lon = LatLon.toIntervalLon(west + (east - west) * j / GRID);
                if (Territories.isIso3166Code(country, new LatLon(south + (north - south) * i / GRID, lon))) {
                    return true;
                }
            }
        }
        return false;
    }
}
