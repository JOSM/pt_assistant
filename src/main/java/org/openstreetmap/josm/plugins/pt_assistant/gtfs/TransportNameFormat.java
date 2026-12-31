// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.DefaultNameFormatter;
import org.openstreetmap.josm.data.osm.INode;
import org.openstreetmap.josm.data.osm.IPrimitive;
import org.openstreetmap.josm.data.osm.IRelation;
import org.openstreetmap.josm.data.osm.IWay;
import org.openstreetmap.josm.data.osm.NameFormatterHook;
import org.openstreetmap.josm.data.preferences.StringProperty;
import org.openstreetmap.josm.gui.tagging.presets.TaggingPresetNameTemplateList;

/**
 * Shows public transport routes in JOSM by the name that follows from their tags, as the profile of their feed says, and
 * stops with their platform number behind the name.
 */
public final class TransportNameFormat implements NameFormatterHook {

    private static final Set<String> MODES = Set.of("bus", "coach", "trolleybus", "share_taxi", "tram", "light_rail",
        "subway", "train", "monorail", "ferry", "funicular", "aerialway");
    /** How the platform number is written behind the name of a stop. */
    static final StringProperty PLATFORM_FORMAT = new StringProperty("pt_assistant.stop-name.platform-format", "({0})");
    private static volatile Known known;

    /** How routes are named, by operator, by reference key and for those of no known feed. */
    private record Known(Map<String, RouteNames> byOperator, Map<String, RouteNames> byKey, RouteNames other) {
        static Known load() {
            Map<String, RouteNames> byOperator = new HashMap<>();
            Map<String, RouteNames> byKey = new LinkedHashMap<>();
            RouteNames other = RouteNames.DEFAULT;
            for (GtfsOperatorProfile p : GtfsOperatorProfile.loadAllProfiles()) {
                if (p.getId().equals(GtfsOperatorProfile.GENERIC.getId())) {
                    other = p.getRouteNames();
                    continue;
                }
                p.getOperatorTags().forEach(o -> byOperator.putIfAbsent(o, p.getRouteNames()));
                p.getOperatorRefKeys().stream().filter(k -> !"ref".equals(k))
                    .forEach(k -> byKey.putIfAbsent(k, p.getRouteNames()));
            }
            return new Known(byOperator, byKey, other);
        }
    }

    /** Makes JOSM use this. */
    public static void register() {
        DefaultNameFormatter.registerFormatHook(new TransportNameFormat());
    }

    /** Reads the profiles again the next time they are needed. */
    static void profilesChanged() {
        known = null;
    }

    private static Known known() {
        Known now = known;
        if (now == null) {
            now = Known.load();
            known = now;
        }
        return now;
    }

    /**
     * Returns how the routes of the operator of this one are named.
     *
     * @param route a route
     * @return the setting of the profile that has its operator or a reference key it has; null if there is none
     */
    public static RouteNames ofOperator(IRelation<?> route) {
        String operator = route.get("operator");
        RouteNames names = operator == null ? null : known().byOperator().get(operator);
        return names != null ? names : known().byKey().entrySet().stream().filter(e -> route.hasKey(e.getKey()))
            .map(Map.Entry::getValue).findFirst().orElse(null);
    }

    /**
     * Returns the name to show for a route.
     *
     * @param route a relation
     * @return its name tag or the name that follows from its other tags; null if it has neither
     */
    public static String name(IRelation<?> route) {
        String composed = composed(route);
        return composed != null ? composed : route.get("name");
    }

    private static RouteNames setting(IRelation<?> route) {
        RouteNames names = ofOperator(route);
        return names != null ? names : known().other();
    }

    /** Returns the name to show instead of what JOSM shows, or null. */
    private static String composed(IRelation<?> route) {
        if (route.isIncomplete() || !"route".equals(route.get("type")) || !MODES.contains(String.valueOf(route.get("route")))) {
            return null;
        }
        RouteNames names = setting(route);
        if (route.hasKey("name") && !names.alwaysShown()) {
            return null;
        }
        String name = names.compose(route.getKeys());
        return name.isEmpty() ? null : name;
    }

    @Override
    public String checkFormat(IRelation<?> relation, String defaultName) {
        String name = composed(relation);
        if (name == null || (RouteNames.DEFAULT.equals(setting(relation))
            && TaggingPresetNameTemplateList.getInstance().findPresetTemplate(relation) != null)) {
            // without a choice of the mapper's, a preset of theirs that gives names comes first
            return null;
        }
        int members = relation.getMembersCount();
        // what JOSM puts behind it, such as the id
        String rest = defaultName.substring(defaultName.lastIndexOf(')') + 1);
        return name + " (" + trn("{0} member", "{0} members", members, members)
            + (relation.hasIncompleteMembers() ? ", " + tr("incomplete") : "") + ")" + rest;
    }

    @Override
    public String checkRelationTypeName(IRelation<?> relation, String defaultName) {
        return null;
    }

    @Override
    public String checkFormat(INode node, String defaultName) {
        return withPlatform(node, defaultName);
    }

    @Override
    public String checkFormat(IWay<?> way, String defaultName) {
        return withPlatform(way, defaultName);
    }

    /** Returns what JOSM shows for a stop with the platform number behind its name, or null if there is none to add. */
    private static String withPlatform(IPrimitive stop, String shown) {
        if (!stop.hasKey("local_ref") || !isStop(stop)) {
            return null;
        }
        for (String name : new String[] {stop.getLocalName(), stop.getName()}) {
            // JOSM starts the name of a way with a mark for the direction of the text
            int start = shown.startsWith("\u200E") || shown.startsWith("\u200F") ? 1 : 0;
            if (name != null && shown.startsWith(name, start)) {
                String full = withPlatform(name, stop.get("local_ref"));
                return full.equals(name) ? null : shown.substring(0, start) + full + shown.substring(start + name.length());
            }
        }
        return null;
    }

    /**
     * Returns the name of a stop with its platform number, as JOSM writes it on the map.
     *
     * @param name the name
     * @param platform the platform number, from {@code local_ref}; may be null
     * @return the name with the number behind it, unless it ends with that already
     */
    public static String withPlatform(String name, String platform) {
        if (platform == null || platform.isBlank()) {
            return name;
        }
        int before = name.length() - platform.length() - 1;
        boolean there = before >= 0 && !Character.isLetterOrDigit(name.charAt(before))
            && name.regionMatches(true, before + 1, platform, 0, platform.length());
        return there ? name : name + " " + PLATFORM_FORMAT.get().replace("{0}", platform);
    }

    private static boolean isStop(IPrimitive p) {
        return p.hasTag("public_transport", "platform", "stop_position") || p.hasTag("highway", "bus_stop", "platform")
            || p.hasTag("railway", "platform", "tram_stop");
    }
}
