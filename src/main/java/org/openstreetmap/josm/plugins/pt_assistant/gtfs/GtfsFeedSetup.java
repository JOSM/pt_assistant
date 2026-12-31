// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.AgencyTags;

/** What the mapper chooses in the {@link GtfsFeedWizard}, and the profile that follows from it. */
class GtfsFeedSetup {

    /** What the reference of a stop is in the feed. */
    enum Source {
        /** The stop_code, or the digits at the end of the stop_id. */
        CODE,
        /** The stop_id as it is. */
        STOP_ID,
        /** What a rule makes of the stop_id. */
        RULE
    }

    private static final String WHOLE = "(.+)";

    /** The profile that is changed. */
    final GtfsOperatorProfile base;
    /** Whether that is a new one, which is not saved yet. */
    final boolean create;
    final GtfsFeedSurvey survey;
    /** The agencies of the feed; one without agency_id has an empty id. */
    final GtfsProfileEditorDialog.AgencyTableModel agencies;
    String name;
    boolean endStopRoles;
    boolean busStopTagOnly;
    /** When route_ref gets the abbreviations of the operators. */
    LinePrefixes.Style linePrefixStyle;
    /** Whether the reference goes in the key of the operator, not in {@code ref}. */
    boolean ownKey;
    Source source;
    String pattern = "";
    String replacement = "$1";
    boolean platformToLocalRef;
    boolean platformFromMapped;
    boolean leftHand;
    RouteNames routeNames;
    GtfsFeedTags feedTags;
    /** What the catalogue calls the feed whose code was filled in; empty if none was. */
    String codeFrom = "";

    /**
     * Starts with what the profile has, or for a new one with what the survey suggests.
     *
     * @param base the profile to change
     * @param create whether it is a new one
     * @param agencyNames the names of the agencies, by agency_id
     * @param survey what is known about the feed
     */
    GtfsFeedSetup(GtfsOperatorProfile base, boolean create, Map<String, String> agencyNames, GtfsFeedSurvey survey) {
        this.base = base;
        this.create = create;
        this.survey = survey;
        name = base.getName();
        endStopRoles = base.hasEndStopRoles();
        busStopTagOnly = base.hasBusStopTagOnly();
        linePrefixStyle = base.getLinePrefixes().style();
        Map<String, AgencyTags> known = new LinkedHashMap<>(base.getAgencies());
        if (agencyNames.size() == 1) {
            // the only agency has the values of the profile itself
            known.clear();
            agencyNames.forEach((id, n) -> known.put(id, base.getAgencies().getOrDefault(id,
                new AgencyTags(n, base.getOperatorTag(), base.getOperatorRefKey(),
                    base.getLinePrefixes().abbreviation()))));
        }
        agencies = new GtfsProfileEditorDialog.AgencyTableModel(known, agencyNames);
        platformToLocalRef = base.getPlatformInName().toLocalRef();
        platformFromMapped = base.getPlatformInName().mappedToo();
        leftHand = base.isLeftHandTraffic();
        routeNames = base.getRouteNames();
        feedTags = base.getFeedTags();
        GtfsStopRefRule rule = base.getStopRefRule();
        source = rule == null ? Source.CODE
            : WHOLE.equals(rule.getPattern()) && "$1".equals(rule.getReplacement()) ? Source.STOP_ID : Source.RULE;
        if (source == Source.RULE) {
            pattern = rule.getPattern();
            replacement = rule.getReplacement();
        } else if (survey.rule() != null) {
            pattern = survey.rule().rule().getPattern();
            replacement = survey.rule().rule().getReplacement();
        }
        ownKey = !base.getOperatorRefKeys().isEmpty();
        if (create) {
            suggest();
        }
    }

    private void suggest() {
        GtfsStopKeyDetector.Finding key = survey.bestKey();
        if (key != null) {
            ownKey = key.key().startsWith("ref:");
            source = key.byStopId() > key.byCode() ? Source.STOP_ID : Source.CODE;
        } else if (survey.rule() != null) {
            ownKey = survey.rule().key().startsWith("ref:");
            source = Source.RULE;
        } else {
            // the numbers of several operators can be the same
            ownKey = agencies.getRowCount() > 1;
        }
        if (Boolean.TRUE.equals(survey.leftHand())) {
            leftHand = true;
        }
        fillAgencies();
    }

    /** Fills in the code PTNA has for the feed, if it was found in the catalogue and the profile has none yet. */
    void suggestFeedCode(ChosenFeeds.Chosen chosen) {
        if (chosen != null && !chosen.code().isEmpty() && feedTags.feedCode().isEmpty()) {
            feedTags = new GtfsFeedTags(feedTags.style(), chosen.code());
            codeFrom = chosen.title();
        }
    }

    /** Fills the empty cells of the agencies with what is usual, written as in OSM. */
    void fillAgencies() {
        agencies.fill(survey::propose);
    }

    /** Returns the rule for the reference of a stop; null for the stop_code. */
    GtfsStopRefRule rule() {
        return switch (source) {
            case CODE -> null;
            case STOP_ID -> GtfsStopRefRule.of(WHOLE, "$1");
            case RULE -> GtfsStopRefRule.of(pattern, replacement);
        };
    }

    /** Returns what is wrong with the rule, or null. */
    String ruleError() {
        try {
            return source == Source.RULE && rule() == null ? tr("the pattern is empty") : null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** Returns the profile as it was chosen. A rule that is not valid is left out. */
    GtfsOperatorProfile result() {
        GtfsOperatorProfile p = create ? base.asProfileFor(base.getId(), name.isBlank() ? base.getName() : name.trim(),
            base.getAutoDetectRouteIdPrefix()) : base;
        Map<String, AgencyTags> tags = new LinkedHashMap<>();
        agencies.agencies().forEach((id, t) ->
            tags.put(id, ownKey ? t : new AgencyTags(t.name(), t.operator(), "", t.abbreviation())));
        String abbreviation = base.getLinePrefixes().abbreviation();
        if (tags.size() == 1) {
            AgencyTags only = tags.values().iterator().next();
            abbreviation = only.abbreviation();
            p = p.withOperator(only.operator(), only.refKey()).withAgencies(Map.of());
        } else {
            p = p.withOperator(base.getOperatorTag(), ownKey ? base.getOperatorRefKey() : "").withAgencies(tags);
        }
        Set<String> keys = new LinkedHashSet<>();
        if (!p.getOperatorRefKey().isEmpty()) {
            keys.add(p.getOperatorRefKey());
        }
        GtfsStopKeyDetector.Finding found = survey.bestKey();
        if (found != null) {
            keys.add(found.key());
        } else if (survey.rule() != null && source == Source.RULE) {
            keys.add(survey.rule().key());
        }
        List<String> configured = base.getConfiguredStopRefKeys();
        keys.removeAll(configured);
        keys.addAll(configured);
        if (!ownKey) {
            keys.add("ref");
        }
        p = p.withStopRefKeys(new ArrayList<>(keys)).withEndStopRoles(endStopRoles)
            .withBusStopTagOnly(busStopTagOnly).withLinePrefixes(new LinePrefixes(abbreviation, linePrefixStyle));
        if (ruleError() == null) {
            p = p.withStopRefRule(rule());
        }
        return p.withPlatformInName(p.getPlatformInName().withToLocalRef(platformToLocalRef)
            .withMappedToo(platformFromMapped))
            .withLeftHandTraffic(leftHand).withRouteNames(routeNames).withFeedTags(feedTags);
    }

    /** Returns what will be different, for the summary; empty if nothing is. */
    List<String> changes() {
        GtfsOperatorProfile p = result();
        List<String> out = new ArrayList<>();
        if (!p.getOperatorTag().equals(base.getOperatorTag())) {
            out.add(tr("Operator: {0}", shown(p.getOperatorTag())));
        }
        if (!p.getOperatorRefKey().equals(base.getOperatorRefKey())) {
            out.add(tr("Reference key of the operator: {0}", shown(p.getOperatorRefKey())));
        }
        p.getAgencies().forEach((id, t) -> {
            if (!t.equals(base.getAgencies().get(id))) {
                out.add(tr("{0}: operator {1}, reference key {2}", t.name(), shown(t.operator()), shown(t.refKey()))
                    + (t.abbreviation().isEmpty() ? "" : ", " + tr("abbreviation {0}", t.abbreviation())));
            }
        });
        base.getAgencies().forEach((id, t) -> {
            if (!p.getAgencies().containsKey(id)) {
                out.add(tr("{0}: no operator or reference key of its own any more", t.name()));
            }
        });
        if (!sameRule(p.getStopRefRule(), base.getStopRefRule())) {
            out.add(switch (source) {
                case CODE -> tr("The reference of a stop is its stop_code, or the digits at the end of its stop_id");
                case STOP_ID -> tr("The reference of a stop is its stop_id");
                case RULE -> tr("The reference of a stop is made from its stop_id: {0} becomes {1}", pattern, replacement);
            });
        }
        if (!p.getConfiguredStopRefKeys().equals(base.getConfiguredStopRefKeys())) {
            out.add(tr("Tags to find a stop by: {0}", String.join(", ", p.getConfiguredStopRefKeys())));
        }
        if (busStopTagOnly != base.hasBusStopTagOnly()) {
            out.add(busStopTagOnly ? tr("New bus stops get highway=bus_stop only")
                : tr("New bus stops also get public_transport=platform and bus=yes"));
        }
        if (!p.getLinePrefixes().abbreviation().equals(base.getLinePrefixes().abbreviation())) {
            out.add(tr("Abbreviation before the line numbers: {0}", shown(p.getLinePrefixes().abbreviation())));
        }
        if (linePrefixStyle != base.getLinePrefixes().style()) {
            out.add(tr("Lines in route_ref: {0}", linePrefixStyle.text()));
        }
        if (endStopRoles != base.hasEndStopRoles()) {
            out.add(endStopRoles ? tr("The first and last stop of a route get the roles _entry_only and _exit_only")
                : tr("The first and last stop of a route get the same role as the other stops"));
        }
        if (platformToLocalRef != base.getPlatformInName().toLocalRef()) {
            out.add(platformToLocalRef ? tr("Platform numbers in stop names go to local_ref")
                : tr("Platform numbers stay in the stop names"));
        }
        if (p.getPlatformInName().mappedToo() != base.getPlatformInName().mappedToo()) {
            out.add(p.getPlatformInName().mappedToo() ? tr("Stops that are mapped with a platform number in their name lose it too")
                : tr("Stops that are mapped with a platform number in their name keep it"));
        }
        if (leftHand != base.isLeftHandTraffic()) {
            out.add(leftHand ? tr("Vehicles drive on the left") : tr("Vehicles drive on the right"));
        }
        if (!routeNames.equals(base.getRouteNames())) {
            out.addAll(routeNames.describe());
        }
        if (!feedTags.equals(base.getFeedTags())) {
            if (feedTags.namesFeed() || feedTags.style() != base.getFeedTags().style()) {
                out.add(feedTags.describe());
            }
            if (!feedTags.feedCode().equals(base.getFeedTags().feedCode())) {
                out.add(tr("Code of the feed on PTNA: {0}", shown(feedTags.feedCode())));
            }
        }
        if (!out.isEmpty()) {
            out.add(0, create ? tr("Create the profile ''{0}'' for this feed", p.getName())
                : tr("Change the profile ''{0}''", p.getName()));
        }
        if (ruleError() != null) {
            out.add(tr("The rule for the reference of the stops is left out, as it is not valid: {0}", ruleError()));
        }
        return out;
    }

    /** Returns what the setting for the tags of new bus stops does. */
    static String busStopTagHelp() {
        return tr("In some countries, such as Sweden, mappers use highway=bus_stop only, without public_transport=platform "
            + "and bus=yes. Stops that are in OSM already keep the tags they have.");
    }

    /** Returns what the setting for the roles of the first and last stop does. */
    static String endStopRolesHelp() {
        return tr("The first stop of a route gets the role platform_entry_only or stop_entry_only, the last one "
            + "platform_exit_only or stop_exit_only. This is done for the routes of this operator that you change for "
            + "another reason. Routes are not reported or changed for these roles alone.");
    }

    /** Returns whether there is something to save. */
    boolean isChanged() {
        return changes().size() > (ruleError() == null ? 0 : 1);
    }

    private static boolean sameRule(GtfsStopRefRule a, GtfsStopRefRule b) {
        return a == b || (a != null && b != null && Objects.equals(a.getPattern(), b.getPattern())
            && Objects.equals(a.getReplacement(), b.getReplacement()));
    }

    private static String shown(String value) {
        return value.isEmpty() ? tr("(none)") : value;
    }
}
