// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.osm.Tagged;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * How the tags that link a route relation to GTFS say which feed their ids are from. The formats and the feed codes
 * are those of PTNA, the Public Transport Network Analysis.
 *
 * @param style where the code of the feed goes
 * @param feedCode the code PTNA has for the feed, such as SE-Samtrafiken; empty if it is not known
 */
public record GtfsFeedTags(Style style, String feedCode) {

    static final String ROUTE_ID = "gtfs:route_id";
    static final String SHAPE_ID = "gtfs:shape_id";
    static final String FEED = "gtfs:feed";
    static final String TRIP_SAMPLE = "gtfs:trip_id:sample";
    static final String RELEASE_DATE = "gtfs:release_date";

    /** Only the ids, as it always was. */
    public static final GtfsFeedTags DEFAULT = new GtfsFeedTags(Style.IDS_ONLY, "");

    /** What PTNA accepts as the code of a feed: a country and a name. */
    private static final Pattern CODE = Pattern.compile("[A-Z]{2}-[A-Za-z0-9_.-]+");
    /** All keys that can have the code of a feed behind them. */
    private static final List<String> KEYS = List.of(ROUTE_ID, SHAPE_ID, TRIP_SAMPLE, "gtfs:trip_id",
        "gtfs:trip_id:like", RELEASE_DATE);
    private static final int MAX_VALUE = 255;

    /** Where the code of the feed goes. */
    public enum Style {
        /** Nowhere: gtfs:route_id and gtfs:shape_id only. */
        IDS_ONLY,
        /** In a tag of its own: gtfs:feed. */
        FEED_TAG,
        /** Behind each key: gtfs:route_id:SE-Samtrafiken. */
        SUFFIX
    }

    public GtfsFeedTags {
        style = style == null ? Style.IDS_ONLY : style;
        feedCode = feedCode == null ? "" : feedCode.trim();
    }

    /** Returns whether this can be the code of a feed. */
    static boolean isCode(String code) {
        return CODE.matcher(code.trim()).matches();
    }

    /** Returns whether the tags say which feed they are from. */
    boolean namesFeed() {
        return style != Style.IDS_ONLY && isCode(feedCode);
    }

    /**
     * Returns the value of a GTFS key as far as it is about this feed. Without a code, only the plain key counts: what
     * another key is about is not known then.
     *
     * @param tagged the route or route_master
     * @param key the key without the code of a feed, such as gtfs:route_id
     * @return the value, or an empty string
     */
    public String get(Tagged tagged, String key) {
        return get(key, tagged.get(key), feedCode.isEmpty() ? null : tagged.get(key + ":" + feedCode), tagged.get(FEED));
    }

    /** As {@link #get(Tagged, String)}, for tags that are not on an object. */
    String get(Map<String, String> tags, String key) {
        return get(key, tags.get(key), tags.get(key + ":" + feedCode), tags.get(FEED));
    }

    private String get(String key, String plain, String own, String feed) {
        String ownValue = GtfsModels.safe(own);
        if (!feedCode.isEmpty() && !ownValue.isEmpty()) {
            return ownValue;
        }
        String of = GtfsModels.safe(feed);
        return !feedCode.isEmpty() && !of.isEmpty() && !of.equals(feedCode) ? "" : GtfsModels.safe(plain);
    }

    /**
     * Returns the value of a GTFS key, of whatever feed it is.
     *
     * @return the plain key, else the only one with the code of a feed; or null
     */
    public static String ofAnyFeed(Tagged tagged, String key) {
        String plain = tagged.get(key);
        if (plain != null) {
            return plain;
        }
        List<String> keys = tagged.keySet().stream()
            .filter(k -> k.startsWith(key + ":") && isCode(k.substring(key.length() + 1))).toList();
        return keys.size() == 1 ? tagged.get(keys.get(0)) : null;
    }

    /**
     * Returns the changes that make the tags of a route those of a variant.
     *
     * @param tags the tags it has
     * @param variant the variant
     * @param allTrips whether the variant knows all of its trips; if not, a sample trip that is not among them can
     *        be right too
     * @return the new value for each key that changes; an empty value removes it
     */
    Map<String, String> routeEdits(Map<String, String> tags, GtfsVariant variant, boolean allTrips) {
        String routeId = GtfsModels.safe(variant.getRouteId());
        String shapeId = GtfsModels.safe(variant.getShapeId());
        if (!namesFeed()) {
            String suffix = suffixInUse(tags, routeId);
            Map<String, String> edits = new LinkedHashMap<>();
            set(edits, tags, ROUTE_ID + suffix, routeId);
            set(edits, tags, SHAPE_ID + suffix, shapeId);
            return edits;
        }
        Map<String, String> now = inThisStyle(tags);
        Map<String, String> after = new LinkedHashMap<>(now);
        String suffix = suffix(tags);
        after.put(ROUTE_ID + suffix, routeId);
        after.put(SHAPE_ID + suffix, shapeId);
        String sample = GtfsModels.safe(now.get(TRIP_SAMPLE + suffix));
        boolean sameIds = routeId.equals(now.get(ROUTE_ID + suffix))
            && shapeId.equals(GtfsModels.safe(now.get(SHAPE_ID + suffix)));
        List<String> trips = tripsOf(variant);
        if (!trips.isEmpty() && !trips.contains(sample) && (allTrips || sample.isEmpty() || !sameIds)) {
            after.put(TRIP_SAMPLE + suffix, trips.stream().min(String::compareTo).orElseThrow());
            // the release the trip that was here is from
            after.remove(RELEASE_DATE + suffix);
        }
        return difference(tags, after);
    }

    /**
     * Returns the changes that make a route_master name the feed and the GTFS routes of its routes.
     *
     * @param tags the tags it has
     * @param routeIds the GTFS routes its routes are of now
     * @param lineRouteIds all GTFS routes of the line: of the others it names, only these stay
     * @return the new value for each key that changes, an empty one to remove it; nothing if the ids do not name
     *         their feed
     */
    Map<String, String> masterEdits(Map<String, String> tags, Collection<String> routeIds, Collection<String> lineRouteIds) {
        if (!namesFeed()) {
            return Map.of();
        }
        Map<String, String> after = inThisStyle(tags);
        String key = ROUTE_ID + suffix(tags);
        Set<String> ids = new LinkedHashSet<>();
        for (String id : GtfsModels.safe(after.get(key)).split(";")) {
            if (lineRouteIds.contains(id.trim())) {
                ids.add(id.trim());
            }
        }
        routeIds.stream().map(GtfsModels::safe).filter(id -> !id.isEmpty()).forEach(ids::add);
        String value = String.join(";", ids);
        if (!value.isEmpty() && value.length() <= MAX_VALUE) {
            after.put(key, value);
        }
        return difference(tags, after);
    }

    /** Makes the changes on a route or route_master. */
    static void apply(Tagged target, Map<String, String> edits) {
        edits.forEach((key, value) -> target.put(key, value.isEmpty() ? null : value));
    }

    /** Returns the ids of the trips along exactly the stops of the variant, if they are known apart. */
    private static List<String> tripsOf(GtfsVariant variant) {
        return variant.getBayVariants().stream()
            .filter(bay -> bay.getStopIds().equals(variant.getStopIds()) && !bay.getTripIds().isEmpty()).findFirst()
            .orElse(variant).getTripIds();
    }

    /**
     * Returns what comes behind the keys for this feed. Where gtfs:feed names another feed, the plain keys are about
     * that one, so those of this feed get its code in any style.
     */
    private String suffix(Map<String, String> tags) {
        String feed = GtfsModels.safe(tags.get(FEED));
        return style == Style.SUFFIX || !feed.isEmpty() && !feed.equals(feedCode) ? ":" + feedCode : "";
    }

    /** Returns the tags with those about this feed in the keys of this style. Those of another feed stay. */
    private Map<String, String> inThisStyle(Map<String, String> tags) {
        Map<String, String> out = new LinkedHashMap<>(tags);
        String feed = GtfsModels.safe(tags.get(FEED));
        String suffix = suffix(tags);
        if (!feed.isEmpty() && !feed.equals(feedCode)) {
            return out;
        }
        for (String key : KEYS) {
            String other = suffix.isEmpty() ? key + ":" + feedCode : key;
            if (out.containsKey(other)) {
                out.putIfAbsent(key + suffix, out.get(other));
                out.remove(other);
            }
        }
        if (suffix.isEmpty()) {
            out.put(FEED, feedCode);
        } else {
            out.remove(FEED);
        }
        return out;
    }

    /** Returns the code, with a colon, behind the key that has this route id already; else an empty string. */
    private static String suffixInUse(Map<String, String> tags, String routeId) {
        if (routeId.isEmpty() || tags.containsKey(ROUTE_ID)) {
            return "";
        }
        return tags.entrySet().stream()
            .filter(e -> e.getKey().startsWith(ROUTE_ID + ":") && routeId.equals(e.getValue().trim()))
            .map(e -> e.getKey().substring(ROUTE_ID.length())).filter(s -> isCode(s.substring(1)))
            .findFirst().orElse("");
    }

    private static void set(Map<String, String> edits, Map<String, String> tags, String key, String value) {
        if (!value.equals(GtfsModels.safe(tags.get(key)))) {
            edits.put(key, value);
        }
    }

    private static Map<String, String> difference(Map<String, String> before, Map<String, String> after) {
        Map<String, String> edits = new LinkedHashMap<>();
        before.keySet().stream().filter(key -> GtfsModels.safe(after.get(key)).isEmpty()).forEach(key -> edits.put(key, ""));
        after.forEach((key, value) -> {
            if (!GtfsModels.safe(value).isEmpty() && !value.equals(before.get(key))) {
                edits.put(key, value);
            }
        });
        return edits;
    }

    /** Returns what this does, for a list of changes. */
    String describe() {
        return namesFeed() ? tr("Routes get the tag {0}", example()) : tr("Routes do not say which feed their GTFS ids are from");
    }

    /** Returns a tag that shows the style. */
    String example() {
        String code = isCode(feedCode) ? feedCode : "SE-Samtrafiken";
        return switch (style) {
            case IDS_ONLY -> ROUTE_ID + "=…";
            case FEED_TAG -> FEED + "=" + code;
            case SUFFIX -> ROUTE_ID + ":" + code + "=…";
        };
    }
}
