// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How the reference that OSM has for a stop follows from its GTFS stop_id. Where OSM has {@code ref=1234} and the feed
 * {@code stop_id=NL:S:1234}, the pattern is {@code NL:S:(.+)} and the replacement {@code $1}.
 */
public final class GtfsStopRefRule {

    private final Pattern pattern;
    private final String replacement;

    private GtfsStopRefRule(Pattern pattern, String replacement) {
        this.pattern = pattern;
        this.replacement = replacement;
    }

    /**
     * Creates a rule.
     *
     * @param pattern a regular expression for the whole stop_id; a stop_id it does not match is not converted
     * @param replacement the reference, with {@code $1} for the first group of the pattern and so on; empty for
     *     {@code $1}
     * @return the rule, or null if the pattern is empty
     * @throws IllegalArgumentException if the pattern is not valid, or the replacement refers to a group it lacks
     */
    public static GtfsStopRefRule of(String pattern, String replacement) {
        String p = GtfsModels.safe(pattern);
        if (p.isEmpty()) {
            return null;
        }
        String r = GtfsModels.safe(replacement).isEmpty() ? "$1" : replacement.trim();
        Pattern compiled = Pattern.compile(p);
        // the replacement is only looked at when something matches: this always does, and has the same groups
        Matcher probe = Pattern.compile("(?:" + p + ")|.*", Pattern.DOTALL).matcher("");
        try {
            if (probe.matches()) {
                probe.appendReplacement(new StringBuilder(), r);
            }
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        return new GtfsStopRefRule(compiled, r);
    }

    /** Returns the regular expression for the stop_id. */
    public String getPattern() {
        return pattern.pattern();
    }

    /** Returns what the reference is made of. */
    public String getReplacement() {
        return replacement;
    }

    /**
     * Converts a stop_id.
     *
     * @param stopId a GTFS stop_id
     * @return the reference that OSM has for it, or empty if the rule does not apply to this stop_id
     */
    public String apply(String stopId) {
        Matcher m = pattern.matcher(GtfsModels.safe(stopId));
        if (!m.matches()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        m.appendReplacement(out, replacement);
        return out.toString().trim();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GtfsStopRefRule r && getPattern().equals(r.getPattern())
            && replacement.equals(r.replacement);
    }

    @Override
    public int hashCode() {
        return getPattern().hashCode() * 31 + replacement.hashCode();
    }

    @Override
    public String toString() {
        return getPattern() + " → " + replacement;
    }
}
