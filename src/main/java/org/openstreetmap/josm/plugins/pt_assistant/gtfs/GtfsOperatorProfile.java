// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.json.JsonWriter;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter.CityOmission;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter.Rule;
import org.openstreetmap.josm.plugins.pt_assistant.utils.JsonFactories;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.MappingAreas;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * Operator-specific GTFS tagging and stop-name normalization profile loaded from JSON.
 *
 * <p>Built-in profiles live in {@code /data/gtfs/profiles/}; user-editable community profiles
 * can be placed in {@code <josm-user-data>/plugins/pt_assistant/gtfs-profiles/*.json}.
 */
public final class GtfsOperatorProfile implements Cloneable {

    private static final List<String> BUILTIN_PROFILES = List.of(
        "/data/gtfs/profiles/generic.json",
        "/data/gtfs/profiles/delijn.json"
    );

    public static final GtfsOperatorProfile GENERIC = new GtfsOperatorProfile(
        "generic",
        "Generic GTFS",
        "",
        "",
        "",
        List.of("gtfs:stop_id", "ref:IFOPT", "local_ref", "ref"),
        null,
        Map.of(),
        GtfsNameConverter.IDENTITY
    );

    private final String id;
    private final String name;
    private final String autoDetectRouteIdPrefix;
    private final String operatorTag;
    private final String operatorRefKey;
    private final List<String> stopRefKeys;
    private final Pattern lineIdPattern;
    private final Map<String, String> networkByLinePrefix;
    private final GtfsNameConverter nameConverter;
    private final double stopMatchDistanceMeters;
    private final String stopRouteRefKey;
    private final Map<String, String> stopDefaultTags;
    private final String excludeRouteRefRegexes;
    private final List<Pattern> excludeRouteRefPatterns;
    private final Map<String, String> networkDisplayNames;
    private final List<String> stopTagsToRemove;
    private final boolean leftHandTraffic;
    private final StopMembers stopMembers;
    private final ScheduleOptions scheduleOptions;
    private final StopUpdateTarget stopUpdateTarget;
    private final String stopOperatorNameKey;
    /** The fixme put on a stop the feed no longer has; empty for the default text. */
    private final String disappearedFixme;
    /** What becomes of the platform number in a stop name. */
    private final PlatformInName platformInName;
    /** How the reference that OSM has for a stop follows from its stop_id; null if it is not made from that. */
    private final GtfsStopRefRule stopRefRule;
    /** Whether the first and last stop of a route get the roles for getting on or off only. */
    private boolean endStopRoles;
    private boolean busStopTagOnly;
    private LinePrefixes linePrefixes;
    /** The operators of a feed with several agencies, by agency_id; empty if the operator above runs all of it. */
    private final Map<String, AgencyTags> agencies;
    /** The agencies that call at each stop of the loaded feed, by stop_id. Not a setting: it is not saved. */
    private final Map<String, Set<String>> stopAgencies;
    private RouteNames routeNames;
    private GtfsFeedTags feedTags;

    /**
     * How the routes and stops of one agency of a feed are tagged in OSM.
     *
     * @param name the name of the agency in the feed
     * @param operator the value of {@code operator}; empty: that of the profile
     * @param refKey the key of the operator's references, {@code ref:<operator>}; empty: that of the profile
     * @param abbreviation what mappers put before its line numbers, see {@link LinePrefixes}; empty: that of the profile
     */
    public record AgencyTags(String name, String operator, String refKey, String abbreviation) {
        /** Creates the tags of an agency. */
        public AgencyTags {
            abbreviation = GtfsModels.safe(abbreviation);
            name = GtfsModels.safe(name);
            operator = GtfsModels.safe(operator);
            refKey = GtfsModels.safe(refKey);
        }

        AgencyTags(String name, String operator, String refKey) {
            this(name, operator, refKey, "");
        }

        AgencyTags withAbbreviation(String text) {
            return new AgencyTags(name, operator, refKey, text);
        }

        /** Returns the usual tags for an agency of this name: the name itself, and {@code ref:} with underscores. */
        static AgencyTags proposedFor(String agencyName) {
            String n = GtfsModels.safe(agencyName);
            return new AgencyTags(n, n, n.isEmpty() ? "" : "ref:" + n.replaceAll("[\\s:=]+", "_"));
        }

        boolean isEmpty() {
            return operator.isEmpty() && refKey.isEmpty() && abbreviation.isEmpty();
        }
    }

    /**
     * What a feed's schedules are used for.
     *
     * @param temporaryMaxDays a variant that runs for no more than this many days, from its first to its last date,
     *        and not up to the first or the last date of the feed counts as temporary, as a deviation for roadworks
     *        or an event; 0: none counts as temporary
     * @param openingHours whether a route created or updated from GTFS gets an opening_hours tag
     * @param shorterVariantOpeningHours whether the tags that note the shorter variants of a route say when each
     *        runs
     */
    public record ScheduleOptions(int temporaryMaxDays, boolean openingHours, boolean shorterVariantOpeningHours) {
        /** what a profile has that does not say: temporary after 31 days, and all opening hours as before */
        public static final ScheduleOptions DEFAULT = new ScheduleOptions(31, true, true);

        public ScheduleOptions {
            temporaryMaxDays = Math.max(0, temporaryMaxDays);
        }
    }

    /** Which stops a route relation created from GTFS lists: the platforms, the stop_positions, or both. */
    public enum StopMembers {
        /** only the platforms: one member per stop */
        PLATFORMS("platforms"),
        /** a stop_position and the platform after it, for every stop that has both */
        BOTH("both"),
        /** only the stop_positions; a stop without one gets its platform */
        STOP_POSITIONS("stop_positions");

        private final String key;

        StopMembers(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        /** Returns what to call it in a list of choices. */
        public String label() {
            return switch (this) {
                case PLATFORMS -> tr("platforms only");
                case BOTH -> tr("stop_position and platform");
                case STOP_POSITIONS -> tr("stop_positions only");
            };
        }

        public static StopMembers fromKey(String key) {
            for (StopMembers m : values()) {
                if (m.key.equalsIgnoreCase(key == null ? "" : key.trim())) {
                    return m;
                }
            }
            return PLATFORMS;
        }
    }

    /** Which stop primitives receive tag checks and updates from GTFS. */
    public enum StopUpdateTarget {
        /** only platforms (nodes and ways) */
        PLATFORMS("platforms"),
        /** platforms, plus stop_position nodes that have no nearby platform */
        PLATFORMS_OR_STOP_POSITIONS("platforms_or_stop_positions"),
        /** both platforms and stop_position nodes */
        BOTH("both"),
        /** only stop_position nodes */
        STOP_POSITIONS("stop_positions");

        private final String key;

        StopUpdateTarget(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public static StopUpdateTarget fromKey(String key) {
            for (StopUpdateTarget t : values()) {
                if (t.key.equalsIgnoreCase(key == null ? "" : key.trim())) {
                    return t;
                }
            }
            return PLATFORMS;
        }
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, 50.0);
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters,
            "route_ref", Map.of("highway", "bus_stop"), "");
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters,
            stopRouteRefKey, stopDefaultTags, "");
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters,
            stopRouteRefKey, stopDefaultTags, excludeRouteRefRegexes, Map.of());
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters,
            stopRouteRefKey, stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, List.of());
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters,
            stopRouteRefKey, stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, false);
    }

    /**
     * Creates a profile that also says on which side of the road stops are.
     *
     * @param leftHandTraffic whether vehicles drive on the left, so that stops are on the left of the road
     */
    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove,
        boolean leftHandTraffic
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys, lineIdPattern,
            networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey, stopDefaultTags,
            excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic, StopMembers.PLATFORMS);
    }

    /**
     * Creates a profile that also says which stops a route relation created from GTFS lists.
     *
     * @param stopMembers which stops a route relation created from GTFS lists
     */
    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove,
        boolean leftHandTraffic,
        StopMembers stopMembers
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys, lineIdPattern,
            networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey, stopDefaultTags,
            excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic, stopMembers,
            ScheduleOptions.DEFAULT);
    }

    /**
     * Creates a profile that also says what the feed's schedules are used for.
     *
     * @param scheduleOptions what the feed's schedules are used for
     */
    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove,
        boolean leftHandTraffic,
        StopMembers stopMembers,
        ScheduleOptions scheduleOptions
    ) {
        this(id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys, lineIdPattern,
            networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey, stopDefaultTags,
            excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic, stopMembers,
            scheduleOptions, StopUpdateTarget.PLATFORMS, "");
    }

    public GtfsOperatorProfile(
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove,
        boolean leftHandTraffic,
        StopMembers stopMembers,
        ScheduleOptions scheduleOptions,
        StopUpdateTarget stopUpdateTarget,
        String stopOperatorNameKey
    ) {
        this(false, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys, lineIdPattern,
            networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey, stopDefaultTags,
            excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic, stopMembers,
            scheduleOptions, stopUpdateTarget, stopOperatorNameKey, "", PlatformInName.DEFAULT);
    }

    /**
     * Creates a profile with all its settings.
     *
     * @param endStopRoles whether the first and last stop of a route get the roles for getting on or off only
     * @param id the profile's id
     * @param name its name
     * @param autoDetectRouteIdPrefix what the route_id values of its feed start with
     * @param operatorTag the operator tag of its routes and stops
     * @param operatorRefKey the key of the operator's stop ref
     * @param stopRefKeys the tags to look at for a stop's identifier, the most telling first
     * @param lineIdPattern the pattern that finds the line in a route_id, or null
     * @param networkByLinePrefix the network of each line prefix
     * @param nameConverter how GTFS stop names become OSM names
     * @param stopMatchDistanceMeters how far an OSM stop may be from its GTFS stop
     * @param stopRouteRefKey the key of a stop's route_ref
     * @param stopDefaultTags the tags of a new stop
     * @param excludeRouteRefRegexes the lines the feed leaves out, as regular expressions separated by ;
     * @param networkDisplayNames the names of the networks
     * @param stopTagsToRemove the tags that come off a stop that is edited
     * @param leftHandTraffic whether vehicles drive on the left
     * @param stopMembers which stops a route relation created from GTFS lists
     * @param scheduleOptions what the feed's schedules are used for
     * @param stopUpdateTarget which stops receive tag updates
     * @param stopOperatorNameKey the key of the operator's stop name, or empty to derive it
     * @param disappearedFixme the fixme put on a stop the feed no longer has, or empty for the default text
     * @param platformInName what becomes of the platform number in a stop name; null for the default
     */
    public GtfsOperatorProfile(
        boolean endStopRoles,
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove,
        boolean leftHandTraffic,
        StopMembers stopMembers,
        ScheduleOptions scheduleOptions,
        StopUpdateTarget stopUpdateTarget,
        String stopOperatorNameKey,
        String disappearedFixme,
        PlatformInName platformInName
    ) {
        this(endStopRoles, false, LinePrefixes.NONE, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys, lineIdPattern,
            networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey, stopDefaultTags,
            excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic, stopMembers,
            scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName, null,
            Map.of(), Map.of(), RouteNames.DEFAULT, GtfsFeedTags.DEFAULT);
    }

    private GtfsOperatorProfile(
        boolean endStopRoles,
        boolean busStopTagOnly,
        LinePrefixes linePrefixes,
        String id,
        String name,
        String autoDetectRouteIdPrefix,
        String operatorTag,
        String operatorRefKey,
        List<String> stopRefKeys,
        Pattern lineIdPattern,
        Map<String, String> networkByLinePrefix,
        GtfsNameConverter nameConverter,
        double stopMatchDistanceMeters,
        String stopRouteRefKey,
        Map<String, String> stopDefaultTags,
        String excludeRouteRefRegexes,
        Map<String, String> networkDisplayNames,
        List<String> stopTagsToRemove,
        boolean leftHandTraffic,
        StopMembers stopMembers,
        ScheduleOptions scheduleOptions,
        StopUpdateTarget stopUpdateTarget,
        String stopOperatorNameKey,
        String disappearedFixme,
        PlatformInName platformInName,
        GtfsStopRefRule stopRefRule,
        Map<String, AgencyTags> agencies,
        Map<String, Set<String>> stopAgencies,
        RouteNames routeNames,
        GtfsFeedTags feedTags
    ) {
        this.routeNames = routeNames;
        this.feedTags = feedTags;
        this.agencies = agencies;
        this.stopAgencies = stopAgencies;
        this.stopRefRule = stopRefRule;
        this.disappearedFixme = disappearedFixme == null ? "" : disappearedFixme.trim();
        this.platformInName = platformInName == null ? PlatformInName.DEFAULT : platformInName;
        this.scheduleOptions = scheduleOptions == null ? ScheduleOptions.DEFAULT : scheduleOptions;
        this.stopUpdateTarget = stopUpdateTarget == null ? StopUpdateTarget.PLATFORMS : stopUpdateTarget;
        this.stopOperatorNameKey = stopOperatorNameKey == null ? "" : stopOperatorNameKey.trim();
        this.leftHandTraffic = leftHandTraffic;
        this.endStopRoles = endStopRoles;
        this.busStopTagOnly = busStopTagOnly;
        this.linePrefixes = linePrefixes;
        this.stopMembers = stopMembers == null ? StopMembers.PLATFORMS : stopMembers;
        this.id = id == null || id.isBlank() ? "custom" : id.trim();
        this.name = name == null || name.isBlank() ? this.id : name.trim();
        this.autoDetectRouteIdPrefix = autoDetectRouteIdPrefix == null ? "" : autoDetectRouteIdPrefix.trim();
        this.operatorTag = operatorTag == null ? "" : operatorTag.trim();
        this.operatorRefKey = operatorRefKey == null ? "" : operatorRefKey.trim();
        this.stopRefKeys = stopRefKeys == null || stopRefKeys.isEmpty()
            ? GENERIC.stopRefKeys : Collections.unmodifiableList(stopRefKeys);
        this.lineIdPattern = lineIdPattern;
        this.networkByLinePrefix = networkByLinePrefix == null
            ? Map.of() : Collections.unmodifiableMap(networkByLinePrefix);
        this.nameConverter = nameConverter == null ? GtfsNameConverter.IDENTITY : nameConverter;
        this.stopMatchDistanceMeters = Double.isFinite(stopMatchDistanceMeters) && stopMatchDistanceMeters > 0
            ? stopMatchDistanceMeters : 50.0;
        this.stopRouteRefKey = stopRouteRefKey == null || stopRouteRefKey.isBlank()
            ? "route_ref" : stopRouteRefKey.trim();
        this.stopDefaultTags = stopDefaultTags == null
            ? Map.of("highway", "bus_stop") : Collections.unmodifiableMap(new LinkedHashMap<>(stopDefaultTags));
        this.excludeRouteRefRegexes = excludeRouteRefRegexes == null ? "" : excludeRouteRefRegexes.trim();
        List<Pattern> compiled = new ArrayList<>();
        if (!this.excludeRouteRefRegexes.isEmpty()) {
            for (String part : this.excludeRouteRefRegexes.split(";")) {
                String p = part.trim();
                if (!p.isEmpty()) {
                    try {
                        compiled.add(Pattern.compile(p));
                    } catch (Exception ignored) {
                        // Ignore invalid regex in user config.
                    }
                }
            }
        }
        this.excludeRouteRefPatterns = Collections.unmodifiableList(compiled);
        this.networkDisplayNames = networkDisplayNames == null
            ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(networkDisplayNames));
        this.stopTagsToRemove = stopTagsToRemove == null ? List.of()
            : Collections.unmodifiableList(stopTagsToRemove.stream()
                .filter(key -> key != null && !key.isBlank())
                .map(String::trim)
                .distinct()
                .toList());
    }

    /** Returns a copy with all settings, of which the caller can change one. */
    private GtfsOperatorProfile copy() {
        try {
            return (GtfsOperatorProfile) clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

    /** Returns whether vehicles drive on the left in this operator's area. */
    public boolean isLeftHandTraffic() {
        return leftHandTraffic;
    }

    /** Returns a copy of this profile with the given driving side. */
    public GtfsOperatorProfile withLeftHandTraffic(boolean left) {
        if (left == leftHandTraffic) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, left, stopMembers,
            scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /** Returns how the routes are named. */
    public RouteNames getRouteNames() {
        return routeNames;
    }

    /** Returns a copy of this profile that names the routes like this. */
    public GtfsOperatorProfile withRouteNames(RouteNames names) {
        GtfsOperatorProfile out = copy();
        out.routeNames = names;
        return out;
    }

    /** Returns how the GTFS tags of routes say which feed they are from. */
    public GtfsFeedTags getFeedTags() {
        return feedTags;
    }

    /** Returns a copy of this profile whose routes say it like this. */
    public GtfsOperatorProfile withFeedTags(GtfsFeedTags tags) {
        GtfsOperatorProfile out = copy();
        out.feedTags = tags;
        return out;
    }

    /** Returns what the feed's schedules are used for. */
    public ScheduleOptions getScheduleOptions() {
        return scheduleOptions;
    }

    /** Returns a copy of this profile that uses the feed's schedules like this. */
    public GtfsOperatorProfile withScheduleOptions(ScheduleOptions options) {
        if (options == null || options.equals(scheduleOptions)) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, options, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /** Returns which stops a route relation created from GTFS lists; the platforms unless the profile says else. */
    public StopMembers getStopMembers() {
        return stopMembers;
    }

    /** Returns a copy of this profile that creates routes with these stops as members. */
    public GtfsOperatorProfile withStopMembers(StopMembers members) {
        if (members == stopMembers) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic, members,
            scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /** Returns whether the first and last stop of a route get the roles for getting on or off only. */
    public boolean hasEndStopRoles() {
        return endStopRoles;
    }

    /** Returns a copy of this profile that gives the first and last stop of a route those roles, or does not. */
    public GtfsOperatorProfile withEndStopRoles(boolean wanted) {
        GtfsOperatorProfile out = copy();
        out.endStopRoles = wanted;
        return out;
    }

    /** Returns whether a new bus stop gets highway=bus_stop without public_transport=platform and bus=yes. */
    public boolean hasBusStopTagOnly() {
        return busStopTagOnly;
    }

    /** Returns a copy of this profile that tags new bus stops with highway=bus_stop alone, or for PTv2 too. */
    public GtfsOperatorProfile withBusStopTagOnly(boolean wanted) {
        GtfsOperatorProfile out = copy();
        out.busStopTagOnly = wanted;
        return out;
    }

    /** Returns the abbreviation before the operator's line numbers, and when route_ref gets those. */
    public LinePrefixes getLinePrefixes() {
        return linePrefixes;
    }

    /** Returns a copy of this profile with this abbreviation and this use of the abbreviations. */
    public GtfsOperatorProfile withLinePrefixes(LinePrefixes prefixes) {
        GtfsOperatorProfile out = copy();
        out.linePrefixes = prefixes;
        return out;
    }

    /** Returns the abbreviations of the operators of this feed: that of the profile and those of its agencies. */
    Set<String> getLineAbbreviations() {
        Set<String> out = new java.util.LinkedHashSet<>(List.of(linePrefixes.abbreviation()));
        agencies.values().forEach(t -> out.add(t.abbreviation()));
        out.remove("");
        return out;
    }

    /** Returns the abbreviation of an agency, and when route_ref gets it. */
    LinePrefixes linePrefixesOf(String agencyId) {
        AgencyTags tags = agencies.get(GtfsModels.safe(agencyId));
        return tags == null || tags.abbreviation().isEmpty() ? linePrefixes
            : new LinePrefixes(tags.abbreviation(), linePrefixes.style());
    }

    /** Returns the line of a route as route_ref is made of it; empty if the profile leaves it out of route_ref. */
    public String lineForRouteRef(GtfsModels.GtfsRoute route) {
        String number = route.getShortName();
        return isRouteRefExcluded(number) ? ""
            : RouteRefs.encode(linePrefixesOf(route.getAgencyId()).abbreviation(), number);
    }

    /** Returns a test for the routes of which the first and last stop get those roles, as their profile says. */
    public static Predicate<Relation> wantsEndStopRoles() {
        List<GtfsOperatorProfile> profiles = loadAllProfiles();
        return route -> ofRoute(profiles, route).hasEndStopRoles();
    }

    /** Returns which members a stop of the route gets, as the profile for the route says. */
    public static StopMembers stopMembersOf(Relation route) {
        return ofRoute(loadAllProfiles(), route).getStopMembers();
    }

    /**
     * Returns the profile for a route in OSM.
     *
     * @param profiles the profiles there are
     * @param route the route
     * @return the one that has its operator, else the one that has a reference key it has, else the one that the user
     * chose for the area it is in, else the generic one
     */
    public static GtfsOperatorProfile ofRoute(List<GtfsOperatorProfile> profiles, Relation route) {
        List<GtfsOperatorProfile> own = profiles.stream().filter(p -> !p.getId().equals(GENERIC.getId())).toList();
        String operator = route.get("operator");
        return own.stream().filter(p -> operator != null && p.getOperatorTags().contains(operator)).findFirst()
            .or(() -> own.stream().filter(p -> p.getOperatorRefKeys().stream()
                .anyMatch(k -> !"ref".equals(k) && route.hasKey(k))).findFirst())
            .or(() -> {
                // an operator that no feed has, or an area without any feed
                String ofArea = MappingAreas.profileOf(route);
                return own.stream().filter(p -> p.getId().equals(ofArea)).findFirst();
            })
            .or(() -> profiles.stream().filter(p -> p.getId().equals(GENERIC.getId())).findFirst()).orElse(GENERIC);
    }

    /** Returns which stop primitives receive tag checks and updates from GTFS. */
    public StopUpdateTarget getStopUpdateTarget() {
        return stopUpdateTarget;
    }

    /** Returns a copy of this profile with the given stop tag update target. */
    public GtfsOperatorProfile withStopUpdateTarget(StopUpdateTarget target) {
        StopUpdateTarget effective = target == null ? StopUpdateTarget.PLATFORMS : target;
        if (effective == stopUpdateTarget) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, effective, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /**
     * Returns the operator-specific stop name key (for example {@code name:De_Lijn}), either explicitly configured
     * or derived from {@link #getOperatorRefKey()} when it starts with {@code ref:}; empty when none applies. Never
     * {@code name} itself: that would make every stop's name look redundant and remove it.
     */
    public String getStopOperatorNameKey() {
        if (!stopOperatorNameKey.isEmpty() && !"name".equals(stopOperatorNameKey)) {
            return stopOperatorNameKey;
        }
        if (operatorRefKey.startsWith("ref:") && operatorRefKey.length() > 4) {
            return "name:" + operatorRefKey.substring(4);
        }
        return "";
    }

    /**
     * Returns the {@code fixme} put on a stop that the operator no longer serves according to its feed, for a mapper
     * to check whether the stop is still there: the profile's text, else a default English one. Tag values are in
     * the local language or English, as is usual in OSM. A stop that has it is not listed again.
     *
     * @return the fixme for a stop the feed no longer has
     */
    public String getDisappearedFixme() {
        if (!disappearedFixme.isEmpty()) {
            return disappearedFixme;
        }
        return (operatorTag.isEmpty() ? "Not in the GTFS feed any more"
            : "Not served by " + operatorTag + " according to its GTFS feed")
            + ": remove the stop, or keep it and explain why in note";
    }

    /** Returns what becomes of the platform number in a stop name. */
    public PlatformInName getPlatformInName() {
        return platformInName;
    }

    /**
     * Returns a copy of this profile that treats the platform number in a stop name so.
     *
     * @param platform what becomes of the platform number in a stop name
     * @return a copy of this profile with that setting
     */
    public GtfsOperatorProfile withPlatformInName(PlatformInName platform) {
        PlatformInName effective = platform == null ? PlatformInName.DEFAULT : platform;
        if (effective.equals(platformInName)) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, effective,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /** Returns how the reference that OSM has for a stop follows from its stop_id, or null if there is no rule. */
    public GtfsStopRefRule getStopRefRule() {
        return stopRefRule;
    }

    /**
     * Returns a copy of this profile that makes the reference of a stop so.
     *
     * @param rule how the reference follows from the stop_id, or null for the stop_code or the digits at the end
     * @return a copy of this profile with that rule
     */
    public GtfsOperatorProfile withStopRefRule(GtfsStopRefRule rule) {
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            rule, agencies, stopAgencies, routeNames, feedTags);
    }

    /**
     * Returns the reference that OSM has for a stop.
     *
     * @param stop a GTFS stop
     * @return what the rule of this profile makes of its stop_id; without a rule, or if that does not apply to this
     *     stop, {@link GtfsModels.GtfsStop#getEffectiveRef}
     */
    public String stopRef(GtfsModels.GtfsStop stop) {
        String ref = stopRefRule == null ? "" : stopRefRule.apply(stop.getStopId());
        return ref.isEmpty() ? stop.getEffectiveRef() : ref;
    }

    /** Returns the configured fixme for a stop the feed no longer has, or empty for the default text. */
    public String getConfiguredDisappearedFixme() {
        return disappearedFixme;
    }

    /**
     * Returns a copy of this profile that puts this fixme on a stop the feed no longer has.
     *
     * @param fixme the fixme, or empty for the default text
     * @return a copy of this profile with that fixme
     */
    public GtfsOperatorProfile withDisappearedFixme(String fixme) {
        String normalized = fixme == null ? "" : fixme.trim();
        if (normalized.equals(disappearedFixme)) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, stopOperatorNameKey, normalized, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /** Returns the explicitly configured operator stop name key, or empty if derived automatically. */
    public String getConfiguredStopOperatorNameKey() {
        return stopOperatorNameKey;
    }

    /** Returns a copy of this profile with the given explicit operator stop name key. */
    public GtfsOperatorProfile withStopOperatorNameKey(String key) {
        String normalized = key == null ? "" : key.trim();
        if (normalized.equals(stopOperatorNameKey)) {
            return this;
        }
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, normalized, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /**
     * Returns a copy of this profile that looks at the given tags for a stop's identifier.
     *
     * @param keys the tags to look at for a stop's identifier, the most telling first
     * @return a copy of this profile with those tags
     */
    public GtfsOperatorProfile withStopRefKeys(List<String> keys) {
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, keys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /**
     * Returns a copy of this profile under another id, as the start of a profile for one feed.
     *
     * @param newId the id of the new profile
     * @param newName its name
     * @param routeIdPrefix what the route_id values of its feed start with, so that it is chosen for that feed
     * @return a copy of this profile under another id, as the start of a profile for one feed
     */
    public GtfsOperatorProfile asProfileFor(String newId, String newName, String routeIdPrefix) {
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, newId, newName, routeIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    /** Returns a copy of this profile as the start of a new one with this name. */
    public GtfsOperatorProfile asNewProfile(String newName) {
        return asProfileFor(GtfsBrowserDialog.newProfileId(newName, loadAllProfiles().stream()
            .map(GtfsOperatorProfile::getId).collect(Collectors.toSet())), newName, "");
    }

    /** Returns whether an object has the operator, or a reference, of one of the operators of this profile. */
    public boolean knows(OsmPrimitive p) {
        String operator = p.get("operator");
        return (operator != null && Arrays.stream(operator.split(";")).map(String::trim).anyMatch(getOperatorTags()::contains))
            || getOperatorRefKeys().stream().anyMatch(k -> !"ref".equals(k) && p.hasKey(k));
    }

    /**
     * Returns the longest start that all the given route ids have in common.
     *
     * @param routeIds route_id values of a feed
     * @return what they all start with, up to and including the last separator: {@code "gr:delijn:"} for
     * {@code gr:delijn:1} and {@code gr:delijn:20}; empty when they share no such start
     */
    public static String commonRouteIdPrefix(List<String> routeIds) {
        if (routeIds == null || routeIds.size() < 2) {
            return "";
        }
        String prefix = routeIds.get(0);
        for (String id : routeIds) {
            int n = 0;
            while (n < prefix.length() && n < id.length() && prefix.charAt(n) == id.charAt(n)) {
                n++;
            }
            prefix = prefix.substring(0, n);
        }
        int end = prefix.length();
        while (end > 0 && Character.isLetterOrDigit(prefix.charAt(end - 1))) {
            end--;
        }
        return prefix.substring(0, end);
    }

    public Map<String, String> getNetworkDisplayNames() {
        return networkDisplayNames;
    }

    public String resolveNetworkDisplayName(String networkCode) {
        if (networkCode == null || networkCode.isBlank()) {
            return "";
        }
        String display = networkDisplayNames.get(networkCode.trim());
        return (display == null || display.isBlank()) ? networkCode.trim() : display + " (" + networkCode.trim() + ")";
    }

    public String getExcludeRouteRefRegexes() {
        return excludeRouteRefRegexes;
    }

    public boolean isRouteRefExcluded(String routeRef) {
        if (routeRef == null || routeRef.isBlank() || excludeRouteRefPatterns.isEmpty()) {
            return false;
        }
        String trimmed = routeRef.trim();
        for (Pattern p : excludeRouteRefPatterns) {
            if (p.matcher(trimmed).matches()) {
                return true;
            }
        }
        return false;
    }

    public double getStopMatchDistanceMeters() {
        return stopMatchDistanceMeters;
    }

    public String getStopRouteRefKey() {
        return stopRouteRefKey;
    }

    public Map<String, String> getStopDefaultTags() {
        return stopDefaultTags;
    }

    public List<String> getStopTagsToRemove() {
        return stopTagsToRemove;
    }

    /**
     * Returns the keys among {@code keys} that this profile takes off the stops it changes. In an entry of
     * {@link #getStopTagsToRemove()}, {@code *} stands for any text: {@code *:wikidata} matches every key that ends
     * in {@code :wikidata}.
     *
     * @param keys the keys of a stop
     * @return those of them to remove
     */
    public Set<String> stopTagsToRemoveAmong(Collection<String> keys) {
        Set<String> out = new LinkedHashSet<>();
        if (stopTagsToRemove.isEmpty() || keys == null) {
            return out;
        }
        List<Pattern> patterns = stopTagsToRemove.stream()
            .map(entry -> Pattern.compile(Pattern.quote(entry).replace("*", "\\E.*\\Q")))
            .toList();
        for (String key : keys) {
            if (key != null && patterns.stream().anyMatch(p -> p.matcher(key).matches())) {
                out.add(key);
            }
        }
        return out;
    }

    /**
     * Completes {@code edits} (see {@link TagEdits}) for a stop with {@code tags}, the one place that decides which
     * tags come off a stop: it drops the edits that change nothing, removes {@link #getStopOperatorNameKey()} where it
     * would equal {@code name}, and, if the stop changes at all, removes the tags of
     * {@link #stopTagsToRemoveAmong} and a {@code gtfs:stop_id} that repeats a reference ({@link #isStopIdRedundant}).
     *
     * @param tags the stop's current tags
     * @param edits the edits so far, completed in place
     * @return whether the operator name key is removed because it equals {@code name}
     */
    public boolean completeStopEdit(Map<String, String> tags, Map<String, String> edits) {
        TagEdits.dropNoOps(tags, edits);
        boolean redundantOpName = false;
        for (String opNameKey : getStopOperatorNameKeys()) {
            String opName = TagEdits.after(tags, edits, opNameKey);
            if (!opName.isEmpty() && opName.equals(TagEdits.after(tags, edits, "name"))) {
                edits.put(opNameKey, null);
                redundantOpName = true;
            }
        }
        if (!edits.isEmpty()) {
            for (String k : stopTagsToRemoveAmong(tags.keySet())) {
                edits.putIfAbsent(k, null);
            }
            Map<String, String> after = new LinkedHashMap<>(tags);
            edits.forEach((k, v) -> {
                if (v == null) {
                    after.remove(k);
                } else {
                    after.put(k, v);
                }
            });
            if (isStopIdRedundant(after)) {
                edits.put("gtfs:stop_id", null);
                // the stop may not have had the tag before
                TagEdits.dropNoOps(tags, edits);
            }
        }
        return redundantOpName;
    }

    /**
     * Returns whether the {@code gtfs:stop_id} of a stop only repeats its {@code ref} or one of its
     * {@code ref:<operator>} tags. Such a stop needs only the reference.
     *
     * @param tags the tags of the stop
     * @return whether {@code gtfs:stop_id} can be left out
     */
    static boolean isStopIdRedundant(Map<String, String> tags) {
        String stopId = GtfsModels.safe(tags.get("gtfs:stop_id"));
        return !stopId.isEmpty() && tags.entrySet().stream()
            .anyMatch(e -> ("ref".equals(e.getKey()) || e.getKey().startsWith("ref:"))
                && stopId.equals(GtfsModels.safe(e.getValue())));
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getAutoDetectRouteIdPrefix() {
        return autoDetectRouteIdPrefix;
    }

    public String getOperatorTag() {
        return operatorTag;
    }

    /** Returns how the agencies of the feed are tagged, by agency_id; empty if one operator runs all of it. */
    public Map<String, AgencyTags> getAgencies() {
        return agencies;
    }

    /**
     * Returns a copy of this profile for a feed with these agencies.
     *
     * @param tags how each agency is tagged, by agency_id; one without tags is left out
     * @return a copy of this profile with those agencies
     */
    public GtfsOperatorProfile withAgencies(Map<String, AgencyTags> tags) {
        Map<String, AgencyTags> set = new LinkedHashMap<>();
        tags.forEach((agencyId, t) -> {
            if (!agencyId.isBlank() && !t.isEmpty()) {
                set.put(agencyId.trim(), t);
            }
        });
        return copy(operatorTag, operatorRefKey, stopOperatorNameKey, Collections.unmodifiableMap(set), stopAgencies);
    }

    /**
     * Returns a copy of this profile that knows which agencies call at the stops of the loaded feed.
     *
     * @param byStopId the agency_ids by stop_id
     * @return a copy of this profile; the same one if it makes no difference between agencies
     */
    public GtfsOperatorProfile withStopAgencies(Map<String, Set<String>> byStopId) {
        return agencies.isEmpty() ? this
            : copy(operatorTag, operatorRefKey, stopOperatorNameKey, agencies, byStopId);
    }

    /**
     * Returns a copy of this profile with another operator.
     *
     * @param operator the value of {@code operator}; empty for none
     * @param refKey the key of the operator's references; empty for {@code ref}
     * @return a copy of this profile with that operator
     */
    public GtfsOperatorProfile withOperator(String operator, String refKey) {
        return copy(operator, refKey, refKey.equals(operatorRefKey) ? stopOperatorNameKey : "", agencies, stopAgencies);
    }

    private GtfsOperatorProfile copy(String operator, String refKey, String nameKey, Map<String, AgencyTags> tags,
            Map<String, Set<String>> byStopId) {
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operator, refKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, nameConverter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, nameKey, disappearedFixme, platformInName,
            stopRefRule, tags, byStopId, routeNames, feedTags);
    }

    /**
     * Returns this profile with the operator and the reference key of one agency.
     *
     * @param agencyId the agency_id of a route
     * @return the profile for that agency; this one if it has no tags of its own
     */
    public GtfsOperatorProfile forAgency(String agencyId) {
        AgencyTags tags = agencies.get(GtfsModels.safe(agencyId));
        if (tags == null) {
            return this;
        }
        // name:<operator> follows from the agency's own key, not from the one of the profile
        return copy(tags.operator().isEmpty() ? operatorTag : tags.operator(),
            tags.refKey().isEmpty() ? operatorRefKey : tags.refKey(),
            tags.refKey().isEmpty() ? stopOperatorNameKey : "", Map.of(), Map.of())
            .withLinePrefixes(linePrefixesOf(agencyId));
    }

    /** Returns this profile with the operator and the reference key of the agency that runs {@code route}. */
    public GtfsOperatorProfile forRoute(GtfsModels.GtfsRoute route) {
        return route == null ? this : forAgency(route.getAgencyId());
    }

    /**
     * Returns the operator's own id of a line, as its reference key has it.
     *
     * @param line a line of the feed
     * @return the id; empty if the line only has the route_id for want of a rule, which means nothing outside the feed
     */
    public String operatorLineId(GtfsModels.GtfsLine line) {
        return resolveLineId(line.getLineId()).isEmpty() && line.getRouteIds().contains(line.getLineId())
            ? "" : line.getLineId();
    }

    /** Returns this profile with the operator and the reference key of the agency that runs {@code line}. */
    public GtfsOperatorProfile forLine(GtfsModels.GtfsLine line) {
        return line == null || line.getRoutes().isEmpty() ? this : forRoute(line.getRoutes().get(0));
    }

    /**
     * Returns the profiles for a stop: one for each operator that calls there, so that a shared stop gets the
     * reference of each.
     *
     * @param stopId the stop_id
     * @param agencyId the agency to take if it is not known who calls there; may be empty
     * @param tags the tags the stop has in OSM: if nothing else is known, their reference keys tell the operators
     * @return at least one profile
     */
    public List<GtfsOperatorProfile> forStop(String stopId, String agencyId, Map<String, String> tags) {
        if (agencies.isEmpty()) {
            return List.of(this);
        }
        Set<String> ids = stopAgencies.getOrDefault(GtfsModels.safe(stopId), Set.of());
        if (ids.isEmpty() && agencies.containsKey(GtfsModels.safe(agencyId))) {
            ids = Set.of(GtfsModels.safe(agencyId));
        }
        if (ids.isEmpty()) {
            ids = new java.util.TreeSet<>();
            for (Map.Entry<String, AgencyTags> e : agencies.entrySet()) {
                if (!GtfsModels.safe(tags.get(e.getValue().refKey())).isEmpty()) {
                    ids.add(e.getKey());
                }
            }
        }
        List<GtfsOperatorProfile> out = distinct(ids.stream().sorted().map(this::forAgency).toList());
        return out.isEmpty() ? List.of(this) : out;
    }

    /** Returns the profiles for all operators of the feed; the first is this one. */
    public List<GtfsOperatorProfile> forAllOperators() {
        List<GtfsOperatorProfile> all = new ArrayList<>(List.of(this));
        agencies.keySet().forEach(a -> all.add(forAgency(a)));
        return distinct(all);
    }

    private static List<GtfsOperatorProfile> distinct(List<GtfsOperatorProfile> profiles) {
        Map<List<String>, GtfsOperatorProfile> out = new LinkedHashMap<>();
        profiles.forEach(p -> out.putIfAbsent(List.of(p.operatorTag, p.operatorRefKey), p));
        return List.copyOf(out.values());
    }

    /** Returns the {@code operator} values of this feed: that of the profile and those of its agencies. */
    public List<String> getOperatorTags() {
        return forAllOperators().stream().map(p -> p.operatorTag).filter(t -> !t.isEmpty()).distinct().toList();
    }

    /** Returns the reference keys of the operators of this feed: that of the profile and those of its agencies. */
    public List<String> getOperatorRefKeys() {
        return forAllOperators().stream().map(p -> p.operatorRefKey).filter(k -> !k.isEmpty()).distinct().toList();
    }

    /** Returns the keys with the stop names of the operators of this feed; see {@link #getStopOperatorNameKey()}. */
    public List<String> getStopOperatorNameKeys() {
        return forAllOperators().stream().map(GtfsOperatorProfile::getStopOperatorNameKey).filter(k -> !k.isEmpty())
            .distinct().toList();
    }

    public String getOperatorRefKey() {
        return operatorRefKey;
    }

    /** Returns the tags to look at for a stop's identifier: those of the agencies, then those that were set. */
    public List<String> getStopRefKeys() {
        if (agencies.isEmpty()) {
            return stopRefKeys;
        }
        Set<String> keys = new java.util.LinkedHashSet<>();
        agencies.values().stream().map(AgencyTags::refKey).filter(k -> !k.isEmpty()).forEach(keys::add);
        keys.addAll(stopRefKeys);
        return List.copyOf(keys);
    }

    /** Returns the tags that were set to look at for a stop's identifier, without those of the agencies. */
    public List<String> getConfiguredStopRefKeys() {
        return stopRefKeys;
    }

    public String getLineIdRegex() {
        return lineIdPattern == null ? "" : lineIdPattern.pattern();
    }

    public Map<String, String> getNetworkByLinePrefix() {
        return networkByLinePrefix;
    }

    public GtfsNameConverter getNameConverter() {
        return nameConverter;
    }

    /**
     * Returns a copy of this profile that makes the names of the stops so.
     *
     * @param converter the rules for the names
     * @return a copy of this profile with those rules
     */
    public GtfsOperatorProfile withNameConverter(GtfsNameConverter converter) {
        return new GtfsOperatorProfile(endStopRoles, busStopTagOnly, linePrefixes, id, name, autoDetectRouteIdPrefix, operatorTag, operatorRefKey, stopRefKeys,
            lineIdPattern, networkByLinePrefix, converter, stopMatchDistanceMeters, stopRouteRefKey,
            stopDefaultTags, excludeRouteRefRegexes, networkDisplayNames, stopTagsToRemove, leftHandTraffic,
            stopMembers, scheduleOptions, stopUpdateTarget, stopOperatorNameKey, disappearedFixme, platformInName,
            stopRefRule, agencies, stopAgencies, routeNames, feedTags);
    }

    public String normalizeStopName(String rawName) {
        return nameConverter.convert(rawName);
    }

    public String normalizeStopName(String rawName, String zoneId) {
        return nameConverter.convert(rawName, zoneId);
    }

    public String normalizeStopName(GtfsModels.GtfsStop stop) {
        if (stop == null) {
            return "";
        }
        return nameConverter.convert(stop.getStopName(), stop.getZoneId());
    }

    public boolean matchesRoutes(List<GtfsRoute> routes) {
        if (autoDetectRouteIdPrefix.isEmpty() || routes == null || routes.isEmpty()) {
            return false;
        }
        int checked = Math.min(routes.size(), 50);
        for (int i = 0; i < checked; i++) {
            if (routes.get(i).getRouteId().startsWith(autoDetectRouteIdPrefix)) {
                return true;
            }
        }
        return false;
    }

    public String resolveLineId(String routeId) {
        if (lineIdPattern == null || routeId == null || routeId.isBlank()) {
            return "";
        }
        Matcher m = lineIdPattern.matcher(routeId);
        if (m.find()) {
            return m.groupCount() >= 1 ? m.group(1) : m.group();
        }
        return "";
    }

    public String resolveNetwork(String lineId) {
        if (lineId == null || lineId.isEmpty() || networkByLinePrefix.isEmpty()) {
            return "";
        }
        for (Map.Entry<String, String> entry : networkByLinePrefix.entrySet()) {
            if (lineId.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return "";
    }

    @Override
    public String toString() {
        return name;
    }

    public String toJsonString() {
        JsonArrayBuilder stopRefs = JsonFactories.BUILDER.createArrayBuilder();
        for (String key : stopRefKeys) {
            stopRefs.add(key);
        }

        JsonObjectBuilder netMap = JsonFactories.BUILDER.createObjectBuilder();
        for (Map.Entry<String, String> e : networkByLinePrefix.entrySet()) {
            netMap.add(e.getKey(), e.getValue());
        }

        JsonArrayBuilder keepZones = JsonFactories.BUILDER.createArrayBuilder();
        for (String z : nameConverter.getKeepCityZones().stream().sorted().toList()) {
            keepZones.add(z);
        }

        JsonArrayBuilder keepSubs = JsonFactories.BUILDER.createArrayBuilder();
        for (String s : nameConverter.getKeepCitySubstrings()) {
            keepSubs.add(s);
        }

        JsonArrayBuilder omissions = JsonFactories.BUILDER.createArrayBuilder();
        for (CityOmission o : nameConverter.getCityOmissions()) {
            omissions.add(JsonFactories.BUILDER.createObjectBuilder()
                .add("city", o.getCity())
                .add("replacement", o.getReplacement()));
        }

        JsonArrayBuilder rulesArr = JsonFactories.BUILDER.createArrayBuilder();
        for (Rule r : nameConverter.getRules()) {
            rulesArr.add(JsonFactories.BUILDER.createObjectBuilder()
                .add("priority", r.getPriority())
                .add("final", r.isFinal())
                .add("regex", r.isRegex())
                .add("caseInsensitive", r.isCaseInsensitive())
                .add("pattern", r.getPattern())
                .add("replacement", r.getReplacement()));
        }

        JsonObjectBuilder netDisplayObj = JsonFactories.BUILDER.createObjectBuilder();
        for (Map.Entry<String, String> e : networkDisplayNames.entrySet()) {
            netDisplayObj.add(e.getKey(), e.getValue());
        }

        JsonObjectBuilder stopTagsObj = JsonFactories.BUILDER.createObjectBuilder();
        for (Map.Entry<String, String> e : stopDefaultTags.entrySet()) {
            stopTagsObj.add(e.getKey(), e.getValue());
        }

        JsonArrayBuilder stopTagsToRemoveArr = JsonFactories.BUILDER.createArrayBuilder();
        for (String key : stopTagsToRemove) {
            stopTagsToRemoveArr.add(key);
        }

        JsonArrayBuilder platformWordsArr = JsonFactories.BUILDER.createArrayBuilder();
        platformInName.words().forEach(platformWordsArr::add);

        JsonObjectBuilder root = JsonFactories.BUILDER.createObjectBuilder()
            .add("id", id)
            .add("name", name)
            .add("autoDetectRouteIdPrefix", autoDetectRouteIdPrefix)
            .add("operatorTag", operatorTag)
            .add("operatorRefKey", operatorRefKey)
            .add("stopRouteRefKey", stopRouteRefKey)
            .add("excludeRouteRefRegexes", excludeRouteRefRegexes)
            .add("stopMatchDistanceMeters", stopMatchDistanceMeters)
            .add("drivingSide", leftHandTraffic ? "left" : "right")
            .add("stopMembers", stopMembers.key())
            .add("endStopRoles", endStopRoles)
            .add("busStopTagOnly", busStopTagOnly)
            .add("stopUpdateTarget", stopUpdateTarget.key())
            .add("stopOperatorNameKey", stopOperatorNameKey)
            .add("disappearedFixme", disappearedFixme)
            .add("platformToLocalRef", platformInName.toLocalRef())
            .add("platformFromMappedNames", platformInName.mappedToo())
            .add("platformWords", platformWordsArr)
            .add("temporaryMaxDays", scheduleOptions.temporaryMaxDays())
            .add("openingHours", scheduleOptions.openingHours())
            .add("shorterVariantOpeningHours", scheduleOptions.shorterVariantOpeningHours())
            .add("routeNameTag", routeNames.nameTag().name().toLowerCase(Locale.ROOT))
            .add("routeNameLayout", routeNames.layout().name().toLowerCase(Locale.ROOT))
            .add("routeNameSeparator", routeNames.separator())
            .add("routeNameAlwaysShown", routeNames.alwaysShown())
            .add("routeVia", routeNames.via())
            .add("feedTagStyle", feedTags.style().name().toLowerCase(Locale.ROOT))
            .add("feedCode", feedTags.feedCode())
            .add("stopDefaultTags", stopTagsObj)
            .add("stopTagsToRemove", stopTagsToRemoveArr)
            .add("stopRefKeys", stopRefs)
            .add("stopRefPattern", stopRefRule == null ? "" : stopRefRule.getPattern())
            .add("stopRefReplacement", stopRefRule == null ? "" : stopRefRule.getReplacement())
            .add("lineIdRegex", getLineIdRegex())
            .add("networkByLinePrefix", netMap)
            .add("networkDisplayNames", netDisplayObj)
            .add("leaveCityNameRegex", nameConverter.getLeaveCityNameRegex())
            .add("keepCityZones", keepZones)
            .add("keepCitySubstrings", keepSubs)
            .add("cityNamesToOmit", omissions)
            .add("nameRules", rulesArr);
        // only if set: the lines and names of all stops are computed again when the text of the profile changes
        if (!linePrefixes.equals(LinePrefixes.NONE)) {
            root.add("lineAbbreviation", linePrefixes.abbreviation()).add("linePrefixStyle", linePrefixes.style().key());
        }
        if (!agencies.isEmpty()) {
            JsonObjectBuilder agenciesObj = JsonFactories.BUILDER.createObjectBuilder();
            agencies.forEach((agencyId, t) -> {
                JsonObjectBuilder agency = JsonFactories.BUILDER.createObjectBuilder()
                    .add("name", t.name())
                    .add("operator", t.operator())
                    .add("refKey", t.refKey());
                if (!t.abbreviation().isEmpty()) {
                    agency.add("abbreviation", t.abbreviation());
                }
                agenciesObj.add(agencyId, agency);
            });
            root.add("agencies", agenciesObj);
        }

        StringWriter sw = new StringWriter();
        try (JsonWriter writer = JsonFactories.PRETTY_WRITER.createWriter(sw)) {
            writer.writeObject(root.build());
        }
        return sw.toString();
    }

    public static Path userProfilesDirectory() {
        return Config.getDirs().getUserDataDirectory(true).toPath()
            .resolve("plugins").resolve("pt_assistant").resolve("gtfs-profiles");
    }

    public static Path userOverrideFile(String profileId) {
        String safe = (profileId == null ? "custom" : profileId).replaceAll("[^A-Za-z0-9._-]+", "_");
        return userProfilesDirectory().resolve(safe + ".json");
    }

    public static boolean hasUserOverride(String profileId) {
        try {
            return Files.isRegularFile(userOverrideFile(profileId));
        } catch (Exception ignored) {
            return false;
        }
    }

    public static Path saveToUserDirectory(GtfsOperatorProfile profile) throws IOException {
        Path file = userOverrideFile(profile.getId());
        Files.createDirectories(file.getParent());
        // not straight over the old one: a full disk would leave neither
        Path written = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(written, profile.toJsonString() + "\n", StandardCharsets.UTF_8);
        Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
        TransportNameFormat.profilesChanged();
        return file;
    }

    /**
     * Saves an edited profile, in place of the one with the id it had.
     *
     * @param oldId the id it had; may be empty
     * @param profile the profile
     * @throws IOException if the file cannot be written
     */
    static void replaceInUserDirectory(String oldId, GtfsOperatorProfile profile) throws IOException {
        saveToUserDirectory(profile);
        if (!oldId.isEmpty() && !haveSameFile(oldId, profile.getId())) {
            deleteUserOverride(oldId);
        }
    }

    /**
     * Saves a profile with one more name rule, before the ones it has.
     *
     * @param profile the profile; what was saved for it since it was read is kept
     * @param rule the rule
     * @throws IOException if the file cannot be written
     */
    static void saveWithRule(GtfsOperatorProfile profile, Rule rule) throws IOException {
        GtfsOperatorProfile saved = loadAllProfiles().stream().filter(p -> p.getId().equals(profile.getId()))
            .findFirst().orElse(profile);
        List<Rule> rules = new ArrayList<>(saved.getNameConverter().getRules());
        rules.add(0, rule);
        saveToUserDirectory(saved.withNameConverter(saved.getNameConverter().withRules(rules)));
    }

    /**
     * Returns the id of the profile that would be lost if one with this id were saved.
     *
     * @param id the id to save a profile with
     * @param oldId the id of the profile that is edited, which does not count
     * @return the id; null if there is no such profile
     */
    static String idInTheWay(String id, String oldId) {
        return loadAllProfiles().stream().map(GtfsOperatorProfile::getId)
            .filter(other -> !other.equals(oldId) && haveSameFile(other, id)).findFirst().orElse(null);
    }

    /** Tells whether profiles with these ids are kept in the same file: not all characters go in a file name. */
    private static boolean haveSameFile(String id, String otherId) {
        Path file = userOverrideFile(id);
        Path other = userOverrideFile(otherId);
        try {
            // on some disks also when only the case differs
            return file.equals(other) || (Files.exists(file) && Files.exists(other) && Files.isSameFile(file, other));
        } catch (IOException e) {
            Logging.warn(e);
            return true;
        }
    }

    /**
     * Reads a profile file that a mapper exported, with the settings it predates taken from the built-in profile of
     * the same id, as for the user's own copies.
     *
     * @param file the profile file
     * @return the profile
     * @throws IOException if the file cannot be read or is no profile
     */
    public static GtfsOperatorProfile readProfileFile(Path file) throws IOException {
        String json = Files.readString(file, StandardCharsets.UTF_8);
        GtfsOperatorProfile profile;
        try (InputStream in = new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))) {
            profile = fromJson(in);
        }
        GtfsOperatorProfile builtin = null;
        for (String resource : BUILTIN_PROFILES) {
            try (InputStream in = GtfsOperatorProfile.class.getResourceAsStream(resource)) {
                if (in != null) {
                    GtfsOperatorProfile b = fromJson(in);
                    if (b.getId().equals(profile.getId())) {
                        builtin = b;
                    }
                }
            }
        }
        return inheritNewSettings(profile, json, builtin);
    }

    public static boolean deleteUserOverride(String profileId) throws IOException {
        boolean deleted = Files.deleteIfExists(userOverrideFile(profileId));
        TransportNameFormat.profilesChanged();
        return deleted;
    }

    public static List<GtfsOperatorProfile> loadAllProfiles() {
        Map<String, GtfsOperatorProfile> byId = new LinkedHashMap<>();
        byId.put(GENERIC.getId(), GENERIC);

        for (String resource : BUILTIN_PROFILES) {
            try (InputStream in = GtfsOperatorProfile.class.getResourceAsStream(resource)) {
                if (in != null) {
                    GtfsOperatorProfile profile = fromJson(in);
                    byId.put(profile.getId(), profile);
                }
            } catch (Exception e) {
                Logging.warn("Failed to load built-in GTFS profile " + resource + ": " + e.getMessage());
            }
        }

        try {
            Path userDir = Config.getDirs().getUserDataDirectory(false).toPath()
                .resolve("plugins").resolve("pt_assistant").resolve("gtfs-profiles");
            if (Files.isDirectory(userDir)) {
                try (Stream<Path> stream = Files.list(userDir)) {
                    stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                        .sorted()
                        .forEach(p -> {
                            try (InputStream in = Files.newInputStream(p)) {
                                GtfsOperatorProfile profile = inheritNewSettings(fromJson(in),
                                    Files.readString(p, StandardCharsets.UTF_8), byId.get(profileIdOf(p)));
                                byId.put(profile.getId(), profile);
                            } catch (Exception e) {
                                Logging.warn("Failed to load user GTFS profile " + p + ": " + e.getMessage());
                            }
                        });
                }
            }
        } catch (Exception ignored) {
            // User data directory may not be initialized in unit tests.
        }

        return new ArrayList<>(byId.values());
    }

    /** Returns the id a user profile file is named after. */
    private static String profileIdOf(Path file) {
        String n = file.getFileName().toString();
        return n.substring(0, n.length() - ".json".length());
    }

    /**
     * Returns a user's copy of a profile with the settings that its file predates taken from the built-in profile:
     * a copy saved before a setting existed would otherwise hide the built-in value.
     *
     * @param user the user's profile
     * @param json the text of its file
     * @param builtin the built-in profile with the same id, or null
     * @return the user's profile with the settings its file lacks
     */
    static GtfsOperatorProfile inheritNewSettings(GtfsOperatorProfile user, String json, GtfsOperatorProfile builtin) {
        if (builtin == null || !builtin.getId().equals(user.getId())) {
            return user;
        }
        GtfsOperatorProfile out = user;
        if (!json.contains("\"disappearedFixme\"")) {
            out = out.withDisappearedFixme(builtin.getConfiguredDisappearedFixme());
        }
        if (!json.contains("\"platformToLocalRef\"") && !json.contains("\"platformWords\"")) {
            out = out.withPlatformInName(builtin.getPlatformInName());
        }
        return out;
    }

    /**
     * Returns the profile for a feed: the one the mapper used for it before, else the one that knows its route ids.
     *
     * @param profiles the profiles there are
     * @param agencies the names of the agencies in the feed
     * @param routes the routes of the feed
     * @return the profile
     */
    static GtfsOperatorProfile forFeed(List<GtfsOperatorProfile> profiles, List<String> agencies,
        List<GtfsRoute> routes) {
        GtfsOperatorProfile known = GtfsFeedProfiles.find(profiles, agencies);
        return known != null ? known : autoDetect(profiles, routes);
    }

    public static GtfsOperatorProfile autoDetect(List<GtfsOperatorProfile> profiles, List<GtfsRoute> routes) {
        for (GtfsOperatorProfile profile : profiles) {
            if (profile.matchesRoutes(routes)) {
                return profile;
            }
        }
        return profiles.isEmpty() ? GENERIC : profiles.get(0);
    }

    private static Map<String, AgencyTags> readAgencies(JsonObject profile) {
        Map<String, AgencyTags> out = new LinkedHashMap<>();
        JsonObject all = profile.getJsonObject("agencies");
        if (all != null) {
            for (String agencyId : all.keySet()) {
                JsonObject a = all.getJsonObject(agencyId);
                out.put(agencyId, new AgencyTags(a.getString("name", ""), a.getString("operator", ""),
                    a.getString("refKey", ""), a.getString("abbreviation", "")));
            }
        }
        return out;
    }

    public static GtfsOperatorProfile fromJson(InputStream in) throws IOException {
        try (JsonReader reader = JsonFactories.READER.createReader(in)) {
            JsonObject obj = reader.readObject();
            String id = obj.getString("id", "custom");
            String name = obj.getString("name", id);
            String autoPrefix = obj.getString("autoDetectRouteIdPrefix", "");
            String operatorTag = obj.getString("operatorTag", "");
            String operatorRefKey = obj.getString("operatorRefKey", "");

            List<String> stopRefKeys = readStringList(obj.getJsonArray("stopRefKeys"));
            String lineIdRegex = obj.getString("lineIdRegex", "");
            Pattern lineIdPattern = lineIdRegex.isEmpty() ? null : Pattern.compile(lineIdRegex);

            Map<String, String> networkMap = new LinkedHashMap<>();
            if (obj.containsKey("networkByLinePrefix") && obj.get("networkByLinePrefix").getValueType() == JsonValue.ValueType.OBJECT) {
                JsonObject netObj = obj.getJsonObject("networkByLinePrefix");
                for (String key : netObj.keySet()) {
                    networkMap.put(key, netObj.getString(key, ""));
                }
            }

            double stopMatchDist = obj.containsKey("stopMatchDistanceMeters")
                && obj.get("stopMatchDistanceMeters").getValueType() == JsonValue.ValueType.NUMBER
                ? obj.getJsonNumber("stopMatchDistanceMeters").doubleValue() : 50.0;
            String stopRouteRefKey = obj.getString("stopRouteRefKey", "route_ref");
            String excludeRouteRefRegexes = obj.getString("excludeRouteRefRegexes", "");
            List<String> stopTagsToRemove = readStringList(obj.getJsonArray("stopTagsToRemove"));
            Map<String, String> stopDefaultTags = new LinkedHashMap<>();
            if (obj.containsKey("stopDefaultTags")
                && obj.get("stopDefaultTags").getValueType() == JsonValue.ValueType.OBJECT) {
                JsonObject tagsObj = obj.getJsonObject("stopDefaultTags");
                for (String key : tagsObj.keySet()) {
                    stopDefaultTags.put(key, tagsObj.getString(key, ""));
                }
            } else {
                stopDefaultTags.put("highway", "bus_stop");
            }

            Map<String, String> networkDisplayNames = new LinkedHashMap<>();
            if (obj.containsKey("networkDisplayNames")
                && obj.get("networkDisplayNames").getValueType() == JsonValue.ValueType.OBJECT) {
                JsonObject ndObj = obj.getJsonObject("networkDisplayNames");
                for (String key : ndObj.keySet()) {
                    networkDisplayNames.put(key, ndObj.getString(key, ""));
                }
            }

            GtfsNameConverter converter = parseNameConverter(obj);
            return new GtfsOperatorProfile(
                obj.getBoolean("endStopRoles", false), id, name, autoPrefix, operatorTag, operatorRefKey,
                stopRefKeys, lineIdPattern, networkMap, converter,
                stopMatchDist, stopRouteRefKey, stopDefaultTags, excludeRouteRefRegexes,
                networkDisplayNames, stopTagsToRemove,
                "left".equalsIgnoreCase(obj.getString("drivingSide", "right").trim()),
                StopMembers.fromKey(obj.getString("stopMembers", "platforms")),
                new ScheduleOptions(
                    obj.getInt("temporaryMaxDays", ScheduleOptions.DEFAULT.temporaryMaxDays()),
                    obj.getBoolean("openingHours", ScheduleOptions.DEFAULT.openingHours()),
                    obj.getBoolean("shorterVariantOpeningHours",
                        ScheduleOptions.DEFAULT.shorterVariantOpeningHours())),
                StopUpdateTarget.fromKey(obj.getString("stopUpdateTarget", "platforms")),
                obj.getString("stopOperatorNameKey", ""),
                obj.getString("disappearedFixme", ""),
                new PlatformInName(obj.getBoolean("platformToLocalRef", false),
                    obj.getBoolean("platformFromMappedNames", false),
                    obj.containsKey("platformWords") ? readStringList(obj.getJsonArray("platformWords"))
                        : PlatformInName.DEFAULT_WORDS)
            ).withStopRefRule(GtfsStopRefRule.of(obj.getString("stopRefPattern", ""),
                obj.getString("stopRefReplacement", ""))).withAgencies(readAgencies(obj)).withRouteNames(readRouteNames(obj))
                .withBusStopTagOnly(obj.getBoolean("busStopTagOnly", false))
                .withLinePrefixes(new LinePrefixes(obj.getString("lineAbbreviation", ""),
                    LinePrefixes.Style.fromKey(obj.getString("linePrefixStyle", "shared_stops"))))
                .withFeedTags(new GtfsFeedTags(
                    GtfsFeedTags.Style.valueOf(obj.getString("feedTagStyle", "ids_only").trim().toUpperCase(Locale.ROOT)),
                    obj.getString("feedCode", "")));
        } catch (Exception e) {
            throw new IOException("Invalid GTFS operator profile JSON: " + e.getMessage(), e);
        }
    }

    private static RouteNames readRouteNames(JsonObject obj) {
        return new RouteNames(
            RouteNames.NameTag.valueOf(obj.getString("routeNameTag", "write").trim().toUpperCase(Locale.ROOT)),
            RouteNames.Layout.valueOf(obj.getString("routeNameLayout", "mode").trim().toUpperCase(Locale.ROOT)),
            obj.getString("routeNameSeparator", "=>"), obj.getBoolean("routeVia", false),
            obj.getBoolean("routeNameAlwaysShown", false));
    }

    private static GtfsNameConverter parseNameConverter(JsonObject obj) {
        List<Rule> rules = new ArrayList<>();
        if (obj.containsKey("nameRules") && obj.get("nameRules").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray arr = obj.getJsonArray("nameRules");
            for (JsonValue val : arr) {
                if (val.getValueType() != JsonValue.ValueType.OBJECT) {
                    continue;
                }
                JsonObject r = val.asJsonObject();
                rules.add(new Rule(
                    r.getInt("priority", 500),
                    r.getBoolean("final", false),
                    r.getBoolean("regex", false),
                    r.getBoolean("caseInsensitive", false),
                    r.getString("pattern", ""),
                    r.getString("replacement", "")
                ));
            }
        }

        String leaveRegex = obj.getString("leaveCityNameRegex", "");
        Pattern leavePattern = leaveRegex.isEmpty() ? null
            : Pattern.compile(leaveRegex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

        Set<String> keepZones = new HashSet<>(readStringList(obj.getJsonArray("keepCityZones")));
        List<String> keepSubs = readStringList(obj.getJsonArray("keepCitySubstrings"));

        List<CityOmission> omissions = new ArrayList<>();
        if (obj.containsKey("cityNamesToOmit") && obj.get("cityNamesToOmit").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray arr = obj.getJsonArray("cityNamesToOmit");
            for (JsonValue val : arr) {
                if (val.getValueType() != JsonValue.ValueType.OBJECT) {
                    continue;
                }
                JsonObject o = val.asJsonObject();
                omissions.add(new CityOmission(o.getString("city", ""), o.getString("replacement", "")));
            }
        }
        return new GtfsNameConverter(rules, leavePattern, keepZones, keepSubs, omissions);
    }

    private static List<String> readStringList(JsonArray arr) {
        if (arr == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>(arr.size());
        for (JsonValue v : arr) {
            if (v.getValueType() == JsonValue.ValueType.STRING) {
                result.add(((JsonString) v).getString());
            }
        }
        return result;
    }
}
