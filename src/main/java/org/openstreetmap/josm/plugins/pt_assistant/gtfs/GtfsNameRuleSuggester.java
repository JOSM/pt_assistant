// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameConverter.Rule;

/**
 * Makes rules for the stop names of a feed out of one example: the abbreviated name of a stop, and the full name as a
 * street has it. The rules go from one that only fits this name to ones that write out an abbreviation everywhere.
 *
 * <p>What an abbreviation stands for depends on the language, so nothing is assumed about it: the names of the streets
 * in the loaded data tell where a word ends in a compound, and for which stops a general rule is right.
 */
final class GtfsNameRuleSuggester {

    /** How many stop names a rule is for, the fewest first. */
    enum Scope {
        /** Only a stop with exactly this name. */
        THIS_NAME,
        /** This street, in the name of any stop. */
        PHRASE,
        /** An abbreviated word, in any name. */
        WORD,
        /** The abbreviated end of a compound word, in any name. */
        WORD_END;

        boolean isGeneral() {
            return this == WORD || this == WORD_END;
        }
    }

    /** What the street names say about a stop name that a rule changes. */
    enum Evidence { CONFIRMED, CONTRADICTED, UNKNOWN }

    /**
     * A rule that can be added to a profile.
     *
     * @param scope how many names it is for
     * @param from the abbreviated text
     * @param to what it is replaced by
     * @param pattern the regular expression
     */
    record Suggestion(Scope scope, String from, String to, String pattern) {
    }

    /**
     * How a stop name and a full name belong together.
     *
     * @param start where the street starts in the stop name
     * @param end where it ends there
     * @param changes the abbreviated words
     * @param score how well they fit, 1 if every word of the full name was found
     * @param allUsed whether every word of the stop name stands for something in the full name
     */
    private record Alignment(int start, int end, List<Change> changes, double score, boolean allUsed) {
    }

    /** An abbreviated word, and the word or words it stands for. */
    private record Change(Token from, String to) {
    }

    private record Token(String text, int start, int end) {
        String normalized() {
            return normalize(text);
        }

        boolean hasDot() {
            return text.endsWith(".");
        }
    }

    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}'’/-]*\\.?");
    private static final String NO_LETTER_BEFORE = "(?<![\\p{L}\\p{N}])";
    private static final String NO_LETTER_AFTER = "(?![\\p{L}\\p{N}])";
    /** Street names that must share the end of a compound before it is taken for a word of its own. */
    private static final int MIN_COMPOUNDS = 3;
    /** Ends of compounds in street names, for when too few streets are loaded to tell. */
    private static final List<String> KNOWN_ENDS = List.of("steenweg", "straat", "strasse", "straße", "gasse", "platz",
        "plein", "laan", "gracht", "gatan", "vägen", "gade", "vej", "utca");

    /** Words in the scripts that write their vowels. */
    private static final Pattern CAN_BE_READ = Pattern.compile("[\\p{IsLatin}\\p{IsCyrillic}\\p{IsGreek}'-]+");
    private static final Pattern VOWEL = Pattern.compile("[aeiouyæøœıаеиоуыэюяєіαεηιουω]");

    private GtfsNameRuleSuggester() {
    }

    /**
     * Returns the one of the full names that the stop name is an abbreviation of.
     *
     * @param stopName the name of the stop
     * @param fullNames names of streets or other objects
     * @return the name that fits best, the first one if several do; null if none fits
     */
    static String bestFullName(String stopName, Collection<String> fullNames) {
        String best = null;
        double score = 0;
        for (String full : fullNames) {
            Alignment a = align(stopName, full);
            if (a != null && a.score() > score) {
                best = full;
                score = a.score();
            }
        }
        return best;
    }

    /**
     * Returns the rules that make the full name of the abbreviated one, the most specific first.
     *
     * @param stopName the name of the stop in the feed
     * @param fullName the full name of the street
     * @param streetNames names of the streets in the loaded data
     * @return the rules, or an empty list if the one name is no abbreviation of the other
     */
    static List<Suggestion> suggest(String stopName, String fullName, Collection<String> streetNames) {
        Alignment a = align(stopName, fullName);
        if (a == null) {
            return List.of();
        }
        String street = stopName.substring(a.start(), a.end());
        if (street.equals(fullName)) {
            return List.of();
        }
        List<Suggestion> out = new ArrayList<>();
        out.add(new Suggestion(Scope.THIS_NAME, stopName,
            stopName.substring(0, a.start()) + fullName + stopName.substring(a.end()), "^" + escape(stopName) + "$"));
        if (!street.equals(stopName)) {
            out.add(new Suggestion(Scope.PHRASE, street, fullName,
                NO_LETTER_BEFORE + escape(street) + NO_LETTER_AFTER));
        }
        Set<String> words = new LinkedHashSet<>();
        for (String name : streetNames) {
            tokens(name).forEach(t -> words.add(t.normalized()));
        }
        Set<String> seen = new LinkedHashSet<>();
        for (Change c : a.changes()) {
            Suggestion general = general(stopName, c, words);
            if (seen.add(general.pattern())) {
                out.add(general);
            }
        }
        return out;
    }

    private static Suggestion general(String stopName, Change c, Set<String> streetWords) {
        String from = c.from().text();
        int split = compoundSplit(from, c.to(), streetWords);
        if (split > 0) {
            String end = from.substring(split);
            return new Suggestion(Scope.WORD_END, end, c.to().substring(split),
                "(?<=\\p{L})" + escape(end) + NO_LETTER_AFTER);
        }
        boolean glued = c.from().hasDot() && c.from().end() < stopName.length()
            && Character.isLetterOrDigit(stopName.codePointAt(c.from().end()));
        if (glued) {
            // "Kol.Veteranen": the space is missing too
            return new Suggestion(Scope.WORD, from, c.to() + " ",
                NO_LETTER_BEFORE + escape(from) + "(?=[\\p{L}\\p{N}])");
        }
        return new Suggestion(Scope.WORD, from, c.to(),
            NO_LETTER_BEFORE + escape(from) + (c.from().hasDot() ? NO_LETTER_AFTER : "(?![\\p{L}\\p{N}.])"));
    }

    /**
     * Returns where the abbreviated last part of a compound starts: 5 for Boeckstr. and Boeckstraat. That is where
     * the ends of the words in the street names start to differ.
     *
     * @return the position, or 0 if the word is no compound as far as can be told
     */
    private static int compoundSplit(String from, String to, Set<String> streetWords) {
        String shortWord = from.endsWith(".") ? from.substring(0, from.length() - 1) : from;
        int common = 0;
        while (common < shortWord.length() && common < to.length()
            && Character.toLowerCase(shortWord.charAt(common)) == Character.toLowerCase(to.charAt(common))) {
            common++;
        }
        int split = Math.min(common, shortWord.length() - 2);
        if (split <= 0) {
            return 0;
        }
        long count = withEnd(streetWords, to.substring(split));
        if (count >= MIN_COMPOUNDS) {
            while (split > 0) {
                long longer = withEnd(streetWords, to.substring(split - 1));
                if (longer < 0.8 * count) {
                    return split;
                }
                count = longer;
                split--;
            }
            return 0;
        }
        for (String end : KNOWN_ENDS) {
            int at = to.length() - end.length();
            if (at > 0 && at <= split && to.toLowerCase(Locale.ROOT).endsWith(end)) {
                return at;
            }
        }
        return 0;
    }

    private static long withEnd(Set<String> words, String end) {
        String normalized = normalize(end);
        return words.stream().filter(w -> w.endsWith(normalized)).count();
    }

    /** Finds the words of the full name in the stop name, whole or abbreviated, in the same order. */
    private static Alignment align(String stopName, String fullName) {
        List<Token> a = tokens(stopName);
        List<Token> b = tokens(fullName);
        if (a.isEmpty() || b.isEmpty()) {
            return null;
        }
        double[][] cost = new double[a.size() + 1][b.size() + 1];
        // how many words of the full name the word of the stop name stands for; -1: skip that one, 0: skip this one
        int[][] step = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size(); i >= 0; i--) {
            for (int j = b.size(); j >= 0; j--) {
                if (i == a.size() && j == b.size()) {
                    continue;
                }
                cost[i][j] = Double.MAX_VALUE;
                if (i < a.size()) {
                    cost[i][j] = cost[i + 1][j] + 1;
                }
                if (j < b.size() && cost[i][j + 1] + 1.5 < cost[i][j]) {
                    cost[i][j] = cost[i][j + 1] + 1.5;
                    step[i][j] = -1;
                }
                for (int n = 1; i < a.size() && n <= 4 && j + n <= b.size(); n++) {
                    double c = pairCost(a.get(i), b.subList(j, j + n));
                    if (c >= 0 && cost[i + 1][j + n] + c < cost[i][j]) {
                        cost[i][j] = cost[i + 1][j + n] + c;
                        step[i][j] = n;
                    }
                }
            }
        }
        List<Change> changes = new ArrayList<>();
        Token first = null;
        Token last = null;
        int found = 0;
        int used = 0;
        boolean telling = false;
        int i = 0;
        int j = 0;
        while (i < a.size() && j < b.size()) {
            int n = step[i][j];
            if (n == -1) {
                j++;
                continue;
            }
            if (n > 0) {
                Token t = a.get(i);
                first = first == null ? t : first;
                last = t;
                found += n;
                used++;
                String to = fullName.substring(b.get(j).start(), b.get(j + n - 1).end());
                if (n > 1 || !t.normalized().equals(normalize(to))) {
                    changes.add(new Change(t, to));
                }
                telling |= to.length() >= 4;
                j += n;
            }
            i++;
        }
        // "De" or "van" in both names says nothing
        if (first == null || !telling || 2 * found < b.size()) {
            return null;
        }
        return new Alignment(first.start(), last.end(), changes, (double) found / b.size(), used == a.size());
    }

    /**
     * Returns whether a name is the other one with only some of its words abbreviated: nothing is left out or added.
     *
     * @param shortName the name that may have abbreviations
     * @param fullName the name that may be the full one
     * @return whether it is
     */
    static boolean isAbbreviationOf(String shortName, String fullName) {
        Alignment a = align(shortName, fullName);
        return a != null && a.allUsed() && a.score() == 1 && !a.changes().isEmpty()
            && a.changes().stream().allMatch(c -> looksAbbreviated(c.from().text(), c.to()));
    }

    /**
     * Returns whether the text itself shows that it is an abbreviation: it has a dot, it is made of initials, or it
     * has no vowel and leaves out letters in the middle. Any other word can be a full word that merely starts like the
     * other one, as a hospital in a street that is named after it.
     *
     * @param from the text in the name
     * @param to what it would stand for
     * @return false if it can be a word of its own
     */
    static boolean looksAbbreviated(String from, String to) {
        if (from.endsWith(".")) {
            return true;
        }
        if (from.length() > 1 && from.equals(from.toUpperCase(Locale.ROOT)) && tokens(to).size() > 1) {
            return true;
        }
        String word = normalize(from);
        return CAN_BE_READ.matcher(word).matches() && !VOWEL.matcher(word).find() && !normalize(to).startsWith(word);
    }

    /**
     * Returns whether two names have the same words, apart from capitals, accents and dots.
     *
     * @param a a name
     * @param b another name
     * @return whether they are the same
     */
    static boolean sameWords(String a, String b) {
        return tokens(a).stream().map(Token::normalized).toList()
            .equals(tokens(b).stream().map(Token::normalized).toList());
    }

    private static double pairCost(Token shortWord, List<Token> full) {
        if (full.size() > 1) {
            StringBuilder initials = new StringBuilder();
            full.forEach(t -> initials.append(t.normalized().charAt(0)));
            return initials.toString().equals(shortWord.normalized()) ? 0.3 : -1;
        }
        String word = full.get(0).normalized();
        if (shortWord.normalized().equals(word)) {
            return 0;
        }
        return abbreviates(shortWord, word) ? 0.2 : -1;
    }

    /** Returns whether a word can be short for another: the same first letter, and the other letters in order. */
    private static boolean abbreviates(Token shortWord, String fullWord) {
        String s = shortWord.normalized();
        if (s.isEmpty() || s.length() >= fullWord.length() || s.charAt(0) != fullWord.charAt(0)
            || Character.isDigit(s.charAt(0)) || s.length() == 1 && !shortWord.hasDot()) {
            return false;
        }
        int at = 0;
        for (int k = 0; k < fullWord.length() && at < s.length(); k++) {
            if (fullWord.charAt(k) == s.charAt(at)) {
                at++;
            }
        }
        return at == s.length();
    }

    /** The words of the street names, to look up which streets a stop name can mean. */
    static final class Streets {
        private final Map<Character, Set<List<String>>> byFirstLetter = new HashMap<>();

        Streets(Collection<String> names) {
            for (String name : names) {
                List<String> words = tokens(name).stream().map(Token::normalized).filter(w -> !w.isEmpty()).toList();
                words.forEach(w -> byFirstLetter.computeIfAbsent(w.charAt(0), k -> new LinkedHashSet<>()).add(words));
            }
        }

        private Set<List<String>> with(char first) {
            return byFirstLetter.getOrDefault(first, Collections.emptySet());
        }

        /**
         * Looks whether there is a street that has the written out word where the stop name has the abbreviation, or
         * only one that has another word there.
         *
         * @param stopName a name in the feed that the rule changes
         * @param rule a general rule
         * @return what the streets say
         */
        Evidence check(String stopName, Suggestion rule) {
            List<Token> name = tokens(stopName);
            Evidence out = Evidence.UNKNOWN;
            for (int i = 0; i < name.size(); i++) {
                Token t = name.get(i);
                boolean end = rule.scope() == Scope.WORD_END;
                if (end ? !t.text().endsWith(rule.from()) || t.text().equals(rule.from())
                        : !t.text().equals(rule.from())) {
                    continue;
                }
                String stem = end ? normalize(t.text().substring(0, t.text().length() - rule.from().length())) : "";
                String expected = stem + normalize(rule.to().trim());
                Token after = i + 1 < name.size() ? name.get(i + 1) : null;
                Token before = i > 0 ? name.get(i - 1) : null;
                for (List<String> street : with(t.normalized().charAt(0))) {
                    for (int k = 0; k < street.size(); k++) {
                        String word = street.get(k);
                        boolean same = word.equals(expected);
                        if (!same && !(abbreviates(t, word) && word.startsWith(stem))) {
                            continue;
                        }
                        if (end || fits(after, street, k + 1) || after == null && fits(before, street, k - 1)) {
                            if (same) {
                                return Evidence.CONFIRMED;
                            }
                            out = Evidence.CONTRADICTED;
                        }
                    }
                }
            }
            return out;
        }

        private static boolean fits(Token neighbour, List<String> street, int at) {
            return neighbour != null && at >= 0 && at < street.size()
                && (neighbour.normalized().equals(street.get(at)) 
                    // "Ana" is a name, and not short for Anhanguera
                    || neighbour.hasDot() && abbreviates(neighbour, street.get(at)));
        }
    }

    /**
     * Adds rules to those of a profile. A specific rule goes before them, so that it sees the name as the feed has it.
     * A general one goes after them, so that it leaves alone what a rule for one name already did; if it does nothing
     * to the example there, it goes first too.
     *
     * @param converter the rules of the profile
     * @param added the rules to add
     * @param stopName the name in the feed they were made from
     * @param zone the zone of that stop, or empty
     * @return the rules of the profile with these
     */
    static GtfsNameConverter add(GtfsNameConverter converter, List<Suggestion> added, String stopName, String zone) {
        int first = converter.getRules().stream().mapToInt(Rule::getPriority).min().orElse(500) - 1;
        int last = converter.getRules().stream().mapToInt(Rule::getPriority).max().orElse(500) + 1;
        String before = converter.convert(stopName, zone);
        List<Rule> front = new ArrayList<>();
        List<Rule> back = new ArrayList<>();
        for (Suggestion s : added) {
            Rule atEnd = rule(s, last);
            boolean works = !converter.withRules(join(List.of(), converter.getRules(), List.of(atEnd)))
                .convert(stopName, zone).equals(before);
            if (s.scope().isGeneral() && works) {
                back.add(atEnd);
            } else {
                front.add(rule(s, first));
            }
        }
        return converter.withRules(join(front, converter.getRules(), back));
    }

    /**
     * Leaves out the rules that do nothing to the example, because the profile writes that out already.
     *
     * @param converter the rules of the profile
     * @param suggestions the proposed rules
     * @param stopName the name in the feed they were made from
     * @param zone the zone of that stop, or empty
     * @return the ones that change what becomes of the name
     */
    static List<Suggestion> effective(GtfsNameConverter converter, List<Suggestion> suggestions, String stopName,
        String zone) {
        String before = converter.convert(stopName, zone);
        return suggestions.stream()
            .filter(s -> !add(converter, List.of(s), stopName, zone).convert(stopName, zone).equals(before)).toList();
    }

    private static List<Rule> join(List<Rule> front, List<Rule> rules, List<Rule> back) {
        List<Rule> all = new ArrayList<>(front);
        all.addAll(rules);
        all.addAll(back);
        return all;
    }

    private static Rule rule(Suggestion s, int priority) {
        return new Rule(priority, s.scope() == Scope.THIS_NAME, true, false, s.pattern(),
            Matcher.quoteReplacement(s.to()));
    }

    private static List<Token> tokens(String name) {
        List<Token> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(name);
        while (m.find()) {
            out.add(new Token(m.group(), m.start(), m.end()));
        }
        return out;
    }

    private static String normalize(String text) {
        String s = text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
            .replace("ß", "ss").replace('’', '\'');
    }

    /** Escapes what has a meaning in a regular expression, and nothing else, so that the mapper can read the rule. */
    private static String escape(String text) {
        return text.replaceAll("[\\\\.\\[\\](){}*+?^$|]", "\\\\$0");
    }
}
