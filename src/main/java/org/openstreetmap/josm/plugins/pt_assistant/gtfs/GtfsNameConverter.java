// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Data-driven GTFS stop-name normalizer loaded from an operator profile JSON.
 *
 * <p>Applies ordered literal/regex replacement rules (supporting {@code final} early-stop)
 * followed by optional city-prefix omission rules, with in-memory memoization.
 */
public final class GtfsNameConverter {

    public static final GtfsNameConverter IDENTITY = new GtfsNameConverter(
        List.of(), null, Set.of(), List.of(), List.of()
    );

    public static final class Rule {
        private final int priority;
        private final boolean isFinal;
        private final boolean regex;
        private final boolean caseInsensitive;
        private final String literalPattern;
        private final Pattern compiledPattern;
        private final String replacement;

        public Rule(
            int priority,
            boolean isFinal,
            boolean regex,
            boolean caseInsensitive,
            String pattern,
            String replacement
        ) {
            this.priority = priority;
            this.isFinal = isFinal;
            this.regex = regex;
            this.caseInsensitive = caseInsensitive;
            this.literalPattern = pattern == null ? "" : pattern;
            this.replacement = replacement == null ? "" : replacement;
            if (regex) {
                int flags = Pattern.UNICODE_CHARACTER_CLASS;
                if (caseInsensitive) {
                    flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
                }
                this.compiledPattern = Pattern.compile(this.literalPattern, flags);
            } else if (caseInsensitive && !this.literalPattern.isEmpty()) {
                this.compiledPattern = Pattern.compile(
                    Pattern.quote(this.literalPattern),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                );
            } else {
                this.compiledPattern = null;
            }
        }

        public int getPriority() {
            return priority;
        }

        public boolean isFinal() {
            return isFinal;
        }

        public boolean isRegex() {
            return regex;
        }

        public boolean isCaseInsensitive() {
            return caseInsensitive;
        }

        public String getPattern() {
            return literalPattern;
        }

        public String getReplacement() {
            return replacement;
        }

        public String apply(String input) {
            if (regex) {
                try {
                    return compiledPattern.matcher(input).replaceAll(replacement);
                } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) {
                    return compiledPattern.matcher(input).replaceAll(Matcher.quoteReplacement(replacement));
                }
            }
            if (compiledPattern != null) {
                return compiledPattern.matcher(input).replaceAll(Matcher.quoteReplacement(replacement));
            }
            return input.replace(literalPattern, replacement);
        }
    }

    public static final class CityOmission {
        private final String city;
        private final String replacement;

        public CityOmission(String city, String replacement) {
            // the space behind it is added when it is looked for
            this.city = city == null ? "" : city.strip();
            this.replacement = replacement == null ? "" : replacement;
        }

        public String getCity() {
            return city;
        }

        public String getReplacement() {
            return replacement;
        }
    }

    public static final class ConversionTrace {
        private final String result;
        private final List<String> matchedSteps;

        public ConversionTrace(String result, List<String> matchedSteps) {
            this.result = result;
            this.matchedSteps = Collections.unmodifiableList(matchedSteps);
        }

        public String getResult() {
            return result;
        }

        public List<String> getMatchedSteps() {
            return matchedSteps;
        }
    }

    private final List<Rule> rules;
    private final String leaveCityNameRegex;
    private final Pattern leaveCityNamePattern;
    private final Set<String> keepCityZones;
    private final List<String> keepCitySubstrings;
    private final List<CityOmission> cityOmissions;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();

    public GtfsNameConverter(
        List<Rule> rules,
        Pattern leaveCityNamePattern,
        Set<String> keepCityZones,
        List<String> keepCitySubstrings,
        List<CityOmission> cityOmissions
    ) {
        List<Rule> sortedRules = new ArrayList<>(rules);
        sortedRules.sort(Comparator.comparingInt(Rule::getPriority));
        this.rules = Collections.unmodifiableList(sortedRules);
        this.leaveCityNamePattern = leaveCityNamePattern;
        this.leaveCityNameRegex = leaveCityNamePattern == null ? "" : leaveCityNamePattern.pattern();
        this.keepCityZones = Collections.unmodifiableSet(keepCityZones);
        this.keepCitySubstrings = Collections.unmodifiableList(new ArrayList<>(keepCitySubstrings));
        this.cityOmissions = Collections.unmodifiableList(new ArrayList<>(cityOmissions));
    }

    /**
     * Returns a copy with other rules, and the same settings for the city names.
     *
     * @param newRules the rules, which are applied by priority and, where that is the same, in this order
     * @return the copy
     */
    GtfsNameConverter withRules(List<Rule> newRules) {
        return new GtfsNameConverter(newRules, leaveCityNamePattern, keepCityZones, keepCitySubstrings, cityOmissions);
    }

    public String convert(String rawName) {
        return convert(rawName, "");
    }

    public String convert(String rawName, String zone) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }
        String safeZone = zone == null ? "" : zone;
        String cacheKey = safeZone.isEmpty() ? rawName : safeZone + '\0' + rawName;
        return cache.computeIfAbsent(cacheKey, k -> computeConversion(rawName, safeZone, null));
    }

    public ConversionTrace convertWithTrace(String rawName, String zone) {
        if (rawName == null || rawName.isBlank()) {
            return new ConversionTrace("", List.of());
        }
        List<String> steps = new ArrayList<>();
        String result = computeConversion(rawName, zone == null ? "" : zone, steps);
        return new ConversionTrace(result, steps);
    }

    private String computeConversion(String rawName, String zone, List<String> trace) {
        String name = rawName;
        for (int i = 0; i < rules.size(); i++) {
            Rule rule = rules.get(i);
            String updated = rule.apply(name);
            boolean changed = !updated.equals(name);
            if (changed && trace != null) {
                trace.add("Rule #" + (i + 1) + " ('" + rule.getPattern() + "' -> '" + rule.getReplacement() + "')"
                    + (rule.isFinal() ? " [final]" : ""));
            }
            name = updated;
            if (rule.isFinal() && changed) {
                break;
            }
        }
        return GtfsModels.singleSpaced(omitLargerCityNames(name, zone, trace));
    }

    public String omitLargerCityNames(String rawName, String zone) {
        return omitLargerCityNames(rawName, zone, null);
    }

    private String omitLargerCityNames(String rawName, String zone, List<String> trace) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }
        String name = rawName;
        if (leaveCityNamePattern != null && leaveCityNamePattern.matcher(name).find()) {
            if (trace != null) {
                trace.add("Kept city name (matched leaveCityNameRegex)");
            }
            return name.trim();
        }
        if (zone != null && !zone.isEmpty() && keepCityZones.contains(zone)) {
            return name.trim();
        }
        for (String sub : keepCitySubstrings) {
            if (!sub.isEmpty() && name.contains(sub)) {
                return name.trim();
            }
        }
        for (CityOmission omission : cityOmissions) {
            String city = omission.getCity();
            if (!city.isEmpty() && name.contains(city)) {
                String updated = name.replace(city + " ", omission.getReplacement());
                if (!updated.equals(name) && trace != null) {
                    trace.add("City omission ('" + city + "' -> '" + omission.getReplacement() + "')");
                }
                name = updated;
            }
        }
        return name.trim();
    }

    public List<Rule> getRules() {
        return rules;
    }

    public String getLeaveCityNameRegex() {
        return leaveCityNameRegex;
    }

    public Set<String> getKeepCityZones() {
        return keepCityZones;
    }

    public List<String> getKeepCitySubstrings() {
        return keepCitySubstrings;
    }

    public List<CityOmission> getCityOmissions() {
        return cityOmissions;
    }

    public int getRuleCount() {
        return rules.size();
    }

    public int getCacheSize() {
        return cache.size();
    }
}
