// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How a profile treats the platform number in a GTFS stop name, such as "Oostende Station perron 4": kept in the name,
 * or split off into {@code local_ref} ({@code name=Oostende Station}, {@code local_ref=4}). The words that announce a
 * platform depend on the language, and include abbreviations ("perr.", "p.").
 *
 * @param toLocalRef whether a new name loses its platform number to {@code local_ref}
 * @param mappedToo whether the stops that are mapped with the number in their name lose it too, and every stop with a
 *        platform number gets the whole name in the operator's own key, such as {@code name:De_Lijn}
 * @param words the words that announce a platform number, matched regardless of case
 */
public record PlatformInName(boolean toLocalRef, boolean mappedToo, List<String> words) {

    /** The words of the generic profile, in several languages. */
    public static final List<String> DEFAULT_WORDS = List.of("platform", "bay", "stand", "perron", "quai",
        "bahnsteig", "steig", "andén", "dársena", "binario", "peron", "stanowisko");

    /** Keeps the platform number in the name, and knows the platform words of several languages. */
    public static final PlatformInName DEFAULT = new PlatformInName(false, false, DEFAULT_WORDS);

    /**
     * A name split into the name without the platform number, and the number.
     *
     * @param name the name without the platform
     * @param platform the platform number or letter, for {@code local_ref}
     */
    public record Split(String name, String platform) {
    }

    /**
     * Creates the setting.
     *
     * @param toLocalRef whether a new name loses its platform number to {@code local_ref}
     * @param mappedToo whether this also goes for the stops that are mapped with the number in their name; not without
     *        {@code toLocalRef}
     * @param words the words that announce a platform number; null for none
     */
    public PlatformInName {
        mappedToo = mappedToo && toLocalRef;
        words = words == null ? List.of() : words.stream().filter(w -> w != null && !w.isBlank())
            .map(String::trim).distinct().toList();
    }

    /** Returns a copy with the switch set so. */
    public PlatformInName withToLocalRef(boolean on) {
        return new PlatformInName(on, mappedToo, words);
    }

    /**
     * Returns a copy with the switch for the stops that are mapped already set so.
     *
     * @param on whether they lose the number in their name too
     * @return the copy
     */
    public PlatformInName withMappedToo(boolean on) {
        return new PlatformInName(toLocalRef, on, words);
    }

    /**
     * Returns the name that a stop gets: without its platform number if that goes to {@code local_ref}.
     *
     * @param name the whole name
     * @return the name for the {@code name} tag, and for {@code from} and {@code to} of a route
     */
    public String nameOnly(String name) {
        Split split = toLocalRef ? split(name) : null;
        return split == null ? name : split.name();
    }

    /**
     * Splits the platform number off a stop name: "Oostende Station perron 4" gives "Oostende Station" and "4",
     * "Gent Dampoort perron 14bis" gives "14bis", "Mechelen Station perron 15 (eindhalte)" keeps "(eindhalte)" in the
     * name. A number or a letter, possibly with a digit after it, counts as a platform; "perron Italië" does not.
     *
     * @param name the stop name
     * @return the name without the platform and the platform, or null if the name has no platform number
     */
    public Split split(String name) {
        if (name == null || name.isBlank() || words.isEmpty()) {
            return null;
        }
        Matcher m = pattern().matcher(name);
        if (!m.find()) {
            return null;
        }
        String before = name.substring(0, m.start()).replaceAll("[\\s,\\-–]+$", "");
        String after = name.substring(m.end()).trim();
        String base = (before + (after.isEmpty() ? "" : " " + after)).trim();
        if (base.isEmpty()) {
            return null;
        }
        return new Split(base, m.group(1).replaceAll("\\s+", ""));
    }

    private Pattern pattern() {
        StringBuilder alternatives = new StringBuilder();
        // the longest first, so that "perron" does not stop at "p."
        words.stream().sorted((a, b) -> b.length() - a.length()).forEach(w -> {
            if (alternatives.length() > 0) {
                alternatives.append('|');
            }
            alternatives.append(Pattern.quote(w.toLowerCase(Locale.ROOT)));
        });
        return Pattern.compile("(?:^|(?<=[\\s,(\\-–]))(?:" + alternatives + ")\\s*"
            + "(\\d+(?:\\s?bis)?[a-z]?|[a-z]\\d{0,2})(?=\\s*(?:\\(|$))",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
