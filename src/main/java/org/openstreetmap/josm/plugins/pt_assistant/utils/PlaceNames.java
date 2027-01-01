// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.OsmPrimitive;

/**
 * Compares the names of stops with the names of places in the tags of a route. Both are written in many ways, so these
 * comparisons only tell names apart that clearly differ.
 */
public final class PlaceNames {

    /** A word has to be longer than this to say that two names are alike. */
    private static final int SHORT_WORD = 3;

    /** Words that the names of many places have, so that they do not tell places apart. */
    private static final Set<String> GENERIC = Set.of("station", "bahnhof", "hauptbahnhof", "gare", "stazione", "estacion",
        "strasse", "street", "road", "avenue", "straat", "laan", "steenweg", "platz", "place", "plein", "square", "plaza",
        "halte", "haltestelle", "stop", "perron", "platform", "steig", "bussteig", "terminal", "terminus", "centrum",
        "center", "centre", "zentrum", "kirche", "kerk", "church", "eglise", "schule", "school", "ecole");

    /** Abbreviations and what they stand for. */
    private static final Map<String, String> ABBREVIATIONS = Map.of("hbf", "hauptbahnhof", "bf", "bahnhof",
        "bhf", "bahnhof", "pl", "platz");

    /** What tells the bays or platforms of one stop apart, at the end of its name: (6), Steig B, platform 3. */
    private static final Pattern BAY = Pattern.compile(
        "[\\s,-]*(\\(\\s*\\w{1,3}\\s*\\)|\\b(bussteig|steig|gleis|perron|quai|platform|bay|stand)\\s*\\w{1,3})\\s*$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

    /** Only has static methods. */
    private PlaceNames() {
    }

    /**
     * Returns the names of a stop: its name, the ones in other languages, and the alternative, official and short ones.
     *
     * @param stop a stop_position or a platform
     * @return the names, none of them blank
     */
    public static Stream<String> of(OsmPrimitive stop) {
        return stop.keySet().stream().filter(k -> k.equals("name") || k.startsWith("name:") || k.endsWith("_name"))
            .map(stop::get).filter(n -> !n.isBlank());
    }

    /**
     * Returns whether one name is the other, a part of it, or has all its words, without differences in case, accents and
     * punctuation. Of a name with an abbreviation, one longer word in common is enough: Osp. Monaldi, Ospedale Monaldi.
     *
     * @param a a name
     * @param b another name
     * @return whether they can be the same place; true if one of them is blank
     */
    public static boolean alike(String a, String b) {
        List<String> x = words(a);
        List<String> y = words(b);
        String joinedX = " " + String.join(" ", x) + " ";
        String joinedY = " " + String.join(" ", y) + " ";
        return x.isEmpty() || y.isEmpty() || joinedX.contains(joinedY) || joinedY.contains(joinedX)
            || x.containsAll(y) || y.containsAll(x)
            || ((a + b).matches(".*\\p{L}\\..*") && x.stream().anyMatch(word -> word.length() > SHORT_WORD && y.contains(word)));
    }

    /**
     * Returns whether two names are the same, whichever bay or platform of the stop they name.
     *
     * @param a a name
     * @param b another name
     * @return whether they are the name of one stop
     */
    public static boolean sameStop(String a, String b) {
        return words(BAY.matcher(a).replaceFirst("")).equals(words(BAY.matcher(b).replaceFirst("")));
    }

    /**
     * Returns whether the names are alike, one is contained in the other, or they have a word in common that says which
     * place it is. One letter of it may differ. For the ends of a route, where the tag often has only the town or a part
     * of the name of the stop.
     *
     * @param a a name
     * @param b another name
     * @param shared words that do not count, such as the town that both ends of the route are in
     * @return whether they can be the same place
     */
    public static boolean similar(String a, String b, Set<String> shared) {
        String joinedA = String.join(" ", words(a));
        String joinedB = String.join(" ", words(b));
        if (alike(a, b) || (Math.min(joinedA.length(), joinedB.length()) > SHORT_WORD
                && (joinedA.contains(joinedB) || joinedB.contains(joinedA)))) {
            return true;
        }
        List<String> y = telling(b, shared);
        return telling(a, shared).stream().anyMatch(word -> y.stream().anyMatch(other -> sameWord(word, other)));
    }

    /**
     * Returns the words that two names have in common.
     *
     * @param a a name
     * @param b another name
     * @return the words, as they are compared
     */
    public static Set<String> commonWords(String a, String b) {
        Set<String> common = new HashSet<>(words(a));
        common.retainAll(words(b));
        return common;
    }

    /**
     * Returns the words of a name that tell places apart.
     *
     * @param name the name
     * @param shared words that say nothing here
     * @return the words
     */
    private static List<String> telling(String name, Set<String> shared) {
        return words(name).stream().filter(w -> w.length() > SHORT_WORD && !GENERIC.contains(w) && !shared.contains(w)).toList();
    }

    /**
     * Splits a name into words, without accents and capitals.
     *
     * @param text the name
     * @return the words
     */
    private static List<String> words(String text) {
        String plain = text.toLowerCase(Locale.ROOT).replace("ß", "ss").replace("ä", "ae").replace("ö", "oe").replace("ü", "ue");
        plain = Normalizer.normalize(plain, Normalizer.Form.NFD).replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
            // the marks of other scripts are part of their letters
            .replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim();
        return plain.isEmpty() ? List.of() : Arrays.stream(plain.split(" ")).map(PlaceNames::inFull).toList();
    }

    /**
     * Writes an abbreviation in full.
     *
     * @param word a word of a name
     * @return the word in full
     */
    private static String inFull(String word) {
        return word.endsWith("str") ? word + "asse" : ABBREVIATIONS.getOrDefault(word, word);
    }

    /**
     * Returns whether two words are the same, but for one letter that was added, left out or replaced.
     *
     * @param a one word
     * @param b another word
     * @return whether they are the same
     */
    private static boolean sameWord(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        if (Math.min(a.length(), b.length()) <= SHORT_WORD + 1 || Math.abs(a.length() - b.length()) > 1) {
            return false;
        }
        int start = 0;
        while (start < Math.min(a.length(), b.length()) && a.charAt(start) == b.charAt(start)) {
            start++;
        }
        List<String> rests = new ArrayList<>(List.of(a.substring(start), b.substring(start)));
        if (a.length() >= b.length()) {
            rests.set(0, a.substring(start + 1));
        }
        if (b.length() >= a.length()) {
            rests.set(1, b.substring(start + 1));
        }
        return rests.get(0).equals(rests.get(1));
    }
}
