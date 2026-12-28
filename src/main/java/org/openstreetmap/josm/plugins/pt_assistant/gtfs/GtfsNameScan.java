// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Evidence;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Scope;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Suggestion;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopWayFetcher;

/**
 * Looks for abbreviations in all stop names of a feed, by comparing each with the names of the streets and of the OSM
 * stops at that stop, and for OSM stops whose own name has abbreviations that the feed or a street writes out. What
 * these do not explain is compared with the other things that have a name at the stop, as a church or a school, and
 * then with all names in the data.
 *
 * <p>It works on copies of the OSM data ({@link Named}), so that it can run on any thread.
 */
final class GtfsNameScan {

    /** How far a street may be from a stop. */
    static final double STREET_METRES = 150;
    /** How far apart an OSM stop and a stop of the feed may be. */
    private static final double SAME_STOP_METRES = 60;
    /** The initial of a first name stands for many names: only as many streets with the same one make it a word. */
    private static final int MIN_STOPS_FOR_INITIAL = 3;
    /** One meaning of an abbreviation goes for all names if the others together have at most this part of it. */
    private static final double MAX_OTHER_MEANINGS = 0.25;

    /** A word with a dot after it, that is not the end of a number. */
    private static final Pattern DOT = Pattern.compile("\\p{L}\\.");
    private static final Pattern SLASH = Pattern.compile("(?<=/)|(?=/)");

    /**
     * The name of an object, with the places where it is.
     *
     * @param name the name
     * @param kind what it is: a tag, or empty
     * @param at points of it
     */
    record Named(String name, String kind, List<LatLon> at) {
        double metresFrom(LatLon p) {
            return at.stream().mapToDouble(p::greatCircleDistance).min().orElse(Double.MAX_VALUE);
        }
    }

    /** An OSM stop, as it was when it was read. */
    record OsmStop(OsmPrimitive primitive, String name, Map<String, String> tags, LatLon at) {
    }

    /**
     * What is read from the OSM data.
     *
     * @param streets the streets with a name
     * @param stops the platforms and stop positions with a name
     * @param places other objects that a stop can be called after
     */
    record OsmNames(List<Named> streets, List<OsmStop> stops, List<Named> places) {
        /** Returns these names, with more streets and places. */
        OsmNames with(List<Named> moreStreets, List<Named> morePlaces) {
            return new OsmNames(join(streets, moreStreets), stops, join(places, morePlaces));
        }

        private static List<Named> join(List<Named> a, List<Named> b) {
            List<Named> all = new ArrayList<>(a);
            all.addAll(b);
            return all;
        }
    }

    /**
     * A rule that the names of the feed ask for.
     *
     * @param rule the rule
     * @param example a stop it is for
     * @param fullName the street, or other object, that has the full name there
     * @param changes how many names of the feed it changes
     * @param confirmed how many of those a street confirms
     * @param contradicted for how many the street has another word
     * @param sure whether nothing speaks against it
     * @param source the object with the full name, if that is no street or stop at the example; otherwise null
     */
    record Proposal(Suggestion rule, GtfsStop example, String fullName, int changes, int confirmed, int contradicted,
        boolean sure, Source source) {
    }

    /**
     * An object that shows what an abbreviation stands for.
     *
     * @param kind what it is, as a tag
     * @param metres how far it is from the stop
     */
    record Source(String kind, double metres) {
    }

    /**
     * A name in OSM that has an abbreviation.
     *
     * @param oldName the name now
     * @param newName the full name
     * @param fromFeed whether the feed has the full name; otherwise a street does
     * @param stops the objects with the old name
     */
    record Rename(String oldName, String newName, boolean fromFeed, List<OsmStop> stops) {
    }

    /**
     * What the scan found.
     *
     * @param proposals the rules, the surest first
     * @param names how many different names the feed has
     * @param withoutStreet stops, one for each name that has no stop with a street of the OSM data nearby
     * @param unexplained other stops, one for each name with an abbreviation that nothing in the data explains
     */
    record Result(List<Proposal> proposals, int names, List<GtfsStop> withoutStreet, List<GtfsStop> unexplained) {
    }

    /** A meaning of an abbreviation, with the stops where a street has it. */
    private static final class Meaning {
        private final Suggestion rule;
        private final Map<String, Candidate> names = new LinkedHashMap<>();

        Meaning(Suggestion rule) {
            this.rule = rule;
        }
    }

    /** A name of the feed, the full name that fits it, and the rules that follow from these. */
    private record Candidate(GtfsStop stop, String fullName, List<Suggestion> rules) {
        Suggestion narrow() {
            return rules.stream().filter(r -> r.scope() == Scope.PHRASE).findFirst().orElse(rules.get(0));
        }
    }

    /** A rule for a name that no street or stop explains, and what does. */
    private record Expansion(Suggestion rule, GtfsStop stop, Named by) {
    }

    /** Finds names near a point. */
    private static final class Index {
        private static final double CELL_LAT = 0.002;
        private final Map<Long, List<Map.Entry<LatLon, String>>> cells = new HashMap<>();
        private final double cellLon;

        Index(List<Named> names, double lat) {
            cellLon = CELL_LAT / Math.max(0.05, Math.cos(Math.toRadians(lat)));
            for (Named n : names) {
                for (LatLon p : n.at()) {
                    cells.computeIfAbsent(key(row(p), column(p)), k -> new ArrayList<>()).add(Map.entry(p, n.name()));
                }
            }
        }

        private static long row(LatLon p) {
            return (long) Math.floor(p.lat() / CELL_LAT);
        }

        private long column(LatLon p) {
            return (long) Math.floor(p.lon() / cellLon);
        }

        private static long key(long row, long column) {
            return row * 10_000_000L + column;
        }

        /** Returns the names within a distance of at most 200 m, the closest first. */
        Set<String> near(LatLon at, double metres) {
            Map<String, Double> found = new HashMap<>();
            for (long r = row(at) - 1; r <= row(at) + 1; r++) {
                for (long c = column(at) - 1; c <= column(at) + 1; c++) {
                    for (Map.Entry<LatLon, String> e : cells.getOrDefault(key(r, c), List.of())) {
                        double d = at.greatCircleDistance(e.getKey());
                        if (d <= metres) {
                            found.merge(e.getValue(), d, Math::min);
                        }
                    }
                }
            }
            Set<String> out = new LinkedHashSet<>();
            found.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue()
                .thenComparing(Map.Entry.comparingByKey())).forEach(e -> out.add(e.getKey()));
            return out;
        }
    }

    private final Collection<GtfsStop> stops;
    private final OsmNames osm;
    private final Index streets;
    private final Index osmStops;
    private final Index places;
    /** All objects with a name. */
    private final Map<String, List<Named>> objects = new LinkedHashMap<>();
    /** The names that have a word. */
    private final Map<String, Set<String>> byWord = new HashMap<>();

    /**
     * Prepares a scan.
     *
     * @param stops the stops of the feed
     * @param osm the names in the OSM data
     */
    GtfsNameScan(Collection<GtfsStop> stops, OsmNames osm) {
        this.stops = stops.stream().filter(s -> s.hasValidCoords() && !s.getStopName().isBlank()).toList();
        this.osm = osm;
        double lat = this.stops.stream().mapToDouble(GtfsStop::getLat).average().orElse(0);
        streets = new Index(osm.streets(), lat);
        List<Named> stopNames = osm.stops().stream().map(s -> new Named(s.name(), "public_transport="
            + s.tags().getOrDefault("public_transport", "platform"), List.of(s.at()))).toList();
        osmStops = new Index(stopNames, lat);
        places = new Index(osm.places(), lat);
        for (List<Named> list : List.of(osm.streets(), osm.places(), stopNames)) {
            list.forEach(n -> objects.computeIfAbsent(n.name(), k -> new ArrayList<>()).add(n));
        }
        for (String name : objects.keySet()) {
            GtfsNameRuleSuggester.tellingWords(name)
                .forEach(w -> byWord.computeIfAbsent(w, k -> new LinkedHashSet<>()).add(name));
        }
    }

    /** Reads the names of the streets and stops. Call on the event dispatch thread, if the data is in a layer. */
    static OsmNames read(DataSet data) {
        List<OsmStop> stops = new ArrayList<>();
        for (OsmPrimitive p : data.allNonDeletedPrimitives()) {
            if (p.hasKey("name") && !p.isIncomplete() && OsmCacheDb.isStop(p) && p.getBBox().isValid()) {
                stops.add(new OsmStop(p, p.get("name"), Map.copyOf(p.getKeys()), p.getBBox().getCenter()));
            }
        }
        return new OsmNames(readStreets(data), stops, readPlaces(data));
    }

    /** Reads the buildings and other objects that a stop can be called after. */
    static List<Named> readPlaces(DataSet data) {
        List<Named> out = new ArrayList<>();
        for (OsmPrimitive p : data.allNonDeletedPrimitives()) {
            if (!p.hasKey("name") || p.isIncomplete() || p.hasKey("highway") || OsmCacheDb.isStop(p)) {
                continue;
            }
            String kind = StopWayFetcher.placeTag(p);
            if (kind != null && p.getBBox().isValid()) {
                List<LatLon> points = new ArrayList<>(List.of(p.getBBox().getCenter()));
                if (p instanceof Way w) {
                    addPoints(w, points);
                } else if (p instanceof Relation r) {
                    r.getMemberPrimitives(Way.class).forEach(w -> addPoints(w, points));
                }
                out.add(new Named(p.get("name"), kind, points));
            }
        }
        return out;
    }

    private static void addPoints(Way w, List<LatLon> points) {
        w.getNodes().stream().filter(Node::isLatLonKnown).map(Node::getCoor).forEach(points::add);
    }

    /** Reads the streets with a name. */
    static List<Named> readStreets(DataSet data) {
        List<Named> out = new ArrayList<>();
        for (Way w : data.getWays()) {
            if (w.isDeleted() || w.isIncomplete() || !w.hasKey("highway") || !w.hasKey("name") || OsmCacheDb.isStop(w)) {
                continue;
            }
            List<LatLon> points = new ArrayList<>();
            LatLon last = null;
            for (Node n : w.getNodes()) {
                if (!n.isLatLonKnown()) {
                    continue;
                }
                LatLon p = n.getCoor();
                // a long straight road has no nodes for a while
                int parts = last == null ? 1 : (int) Math.min(200, Math.ceil(last.greatCircleDistance(p) / 50));
                for (int i = 1; i < parts; i++) {
                    points.add(new LatLon(last.lat() + (p.lat() - last.lat()) * i / parts,
                        last.lon() + (p.lon() - last.lon()) * i / parts));
                }
                points.add(p);
                last = p;
            }
            out.add(new Named(w.get("name"), "highway=" + w.get("highway"), points));
        }
        return out;
    }

    /**
     * Looks for the rules that the names of the feed need.
     *
     * @param converter the rules that the profile has already
     * @return the rules, with what speaks for and against each
     */
    Result scan(GtfsNameConverter converter) {
        Set<String> streetNames = new LinkedHashSet<>();
        osm.streets().forEach(s -> streetNames.add(s.name()));
        Map<String, List<GtfsStop>> byName = new LinkedHashMap<>();
        stops.forEach(s -> byName.computeIfAbsent(s.getStopName(), k -> new ArrayList<>()).add(s));
        List<GtfsStop> withoutStreet = Collections.synchronizedList(new ArrayList<>());
        List<Candidate> candidates = byName.values().parallelStream().map(same -> {
            Candidate c = candidate(same, streetNames, converter);
            if (c == null && same.stream().allMatch(s -> streets.near(at(s), STREET_METRES).isEmpty())) {
                withoutStreet.add(same.get(0));
            }
            return c;
        }).filter(c -> c != null).toList();

        Map<String, Map<String, Meaning>> abbreviations = new LinkedHashMap<>();
        Map<Suggestion, Candidate> narrow = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            for (Suggestion r : c.rules()) {
                if (r.scope().isGeneral()) {
                    abbreviations.computeIfAbsent(r.pattern(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(r.to().toLowerCase(Locale.ROOT), k -> new Meaning(r))
                        .names.putIfAbsent(c.stop().getStopName(), c);
                }
            }
        }
        List<Meaning> general = new ArrayList<>();
        for (Map<String, Meaning> meanings : abbreviations.values()) {
            Meaning most = Collections.max(meanings.values(), Comparator.comparingInt(m -> m.names.size()));
            int all = meanings.values().stream().mapToInt(m -> m.names.size()).sum();
            boolean clear = all - most.names.size() <= MAX_OTHER_MEANINGS * most.names.size()
                && (!isInitial(most.rule.from()) || most.names.size() >= MIN_STOPS_FOR_INITIAL);
            if (clear) {
                general.add(most);
            }
            // what the rule for all names is not for gets one for that street
            meanings.values().stream().filter(m -> !clear || m != most)
                .forEach(m -> m.names.values().forEach(c -> narrow.putIfAbsent(c.narrow(), c)));
        }
        GtfsNameRuleSuggester.Streets evidence = new GtfsNameRuleSuggester.Streets(streetNames);
        List<Proposal> out = new ArrayList<>();
        out.addAll(general.parallelStream().map(m -> general(m, byName, converter, evidence)).toList());
        out.addAll(narrow.entrySet().parallelStream()
            .map(e -> narrow(e.getKey(), e.getValue(), byName, converter)).toList());
        Set<String> explained = new HashSet<>();
        candidates.forEach(c -> explained.add(c.stop().getStopName()));
        GtfsNameConverter withSure = converter;
        for (Proposal p : out) {
            if (p.sure() && p.rule().scope().isGeneral()) {
                withSure = GtfsNameRuleSuggester.add(withSure, List.of(p.rule()), p.example().getStopName(),
                    p.example().getZoneId());
            }
        }
        List<GtfsStop> unexplained = new ArrayList<>();
        out.addAll(expansions(byName, explained, converter, withSure, unexplained));
        unexplained.removeAll(withoutStreet);
        // those with an abbreviation first, in case not all are looked up
        withoutStreet.sort(Comparator.comparing((GtfsStop s) -> !DOT.matcher(s.getStopName()).find())
            .thenComparing(GtfsStop::getStopName));
        out.removeIf(p -> p.changes() == 0);
        // a word that merely starts like another one is the least likely
        out.sort(Comparator.comparing(Proposal::sure).reversed()
            .thenComparing(p -> p.source() == null
                && !GtfsNameRuleSuggester.looksAbbreviated(p.rule().from(), p.rule().to()))
            .thenComparing(Comparator.comparingInt(Proposal::changes).reversed())
            .thenComparing(p -> p.example().getStopName()));
        return new Result(out, byName.size(), List.copyOf(withoutStreet), unexplained);
    }

    /**
     * Looks in the names of buildings and other objects at the stop, and then in all names, for the abbreviations that
     * the streets and stops do not explain.
     *
     * @param byName the stops for each name
     * @param explained the names that have a rule already
     * @param converter the rules of the profile
     * @param withSure those, and the new ones that nothing speaks against
     * @param unexplained gets a stop for each name that keeps an abbreviation
     */
    private List<Proposal> expansions(Map<String, List<GtfsStop>> byName, Set<String> explained,
        GtfsNameConverter converter, GtfsNameConverter withSure, List<GtfsStop> unexplained) {
        Map<List<GtfsStop>, Expansion> found = new ConcurrentHashMap<>();
        List<List<GtfsStop>> open = byName.values().stream()
            .filter(same -> !explained.contains(same.get(0).getStopName())).toList();
        open.parallelStream().forEach(same -> {
            Expansion e = expansion(same);
            if (e != null) {
                found.put(same, e);
            }
        });
        Map<Suggestion, Expansion> rules = new LinkedHashMap<>();
        for (List<GtfsStop> same : open) {
            Expansion e = found.get(same);
            GtfsStop s = same.get(0);
            String now = withSure.convert(s.getStopName(), s.getZoneId());
            if (e == null) {
                if (DOT.matcher(now).find()) {
                    unexplained.add(s);
                }
            } else if (!GtfsNameRuleSuggester.add(withSure, List.of(e.rule()), s.getStopName(), s.getZoneId())
                    .convert(s.getStopName(), s.getZoneId()).equals(now)) {
                rules.merge(e.rule(), e, (a, b) -> a.by().metresFrom(at(a.stop())) <= b.by().metresFrom(at(b.stop())) ? a : b);
            }
        }
        return rules.values().parallelStream().map(e -> new Proposal(e.rule(), e.stop(), e.by().name(),
            changed(e.rule(), e.stop(), byName, converter).size(), 0, 0, false,
            new Source(e.by().kind(), e.by().metresFrom(at(e.stop()))))).toList();
    }

    private Expansion expansion(List<GtfsStop> same) {
        String name = same.get(0).getStopName();
        for (GtfsStop s : same) {
            // the stop is called just as the street
            if (streets.near(at(s), STREET_METRES).contains(name)) {
                return null;
            }
        }
        for (GtfsStop s : same) {
            Expansion e = expansion(s, places.near(at(s), STREET_METRES), true);
            if (e != null) {
                return e;
            }
        }
        Set<String> anywhere = new LinkedHashSet<>();
        GtfsNameRuleSuggester.tellingWords(name).forEach(w -> anywhere.addAll(byWord.getOrDefault(w, Set.of())));
        return expansion(same.get(0), anywhere, false);
    }

    /** Returns the rule that the names agree on; null if there is none, or if they have different words. */
    private Expansion expansion(GtfsStop stop, Collection<String> names, boolean atStop) {
        Map<String, Suggestion> rules = new LinkedHashMap<>();
        for (String n : names) {
            Suggestion r = GtfsNameRuleSuggester.expansion(stop.getStopName(), n, atStop);
            if (r != null) {
                rules.put(n, r);
            }
        }
        // the one that says most about the name
        Suggestion best = rules.values().stream().max(Comparator.comparingInt(r -> r.from().length())).orElse(null);
        if (best == null || rules.values().stream().anyMatch(r -> r.from().equals(best.from())
                && !GtfsNameRuleSuggester.sameWords(r.to(), best.to()))) {
            return null;
        }
        Named by = rules.entrySet().stream().filter(e -> e.getValue().equals(best))
            .flatMap(e -> objects.get(e.getKey()).stream())
            .min(Comparator.comparingDouble(n -> n.metresFrom(at(stop)))).orElseThrow();
        return new Expansion(best, stop, by);
    }

    private Candidate candidate(List<GtfsStop> same, Set<String> streetNames, GtfsNameConverter converter) {
        for (GtfsStop s : same) {
            // the name of the OSM stop at the same place first: that is what mappers call it
            Set<String> full = new LinkedHashSet<>();
            osmStops.near(at(s), SAME_STOP_METRES).stream()
                .filter(n -> GtfsNameRuleSuggester.isAbbreviationOf(s.getStopName(), n)).forEach(full::add);
            Set<String> near = streets.near(at(s), STREET_METRES);
            if (near.contains(s.getStopName())) {
                return null;
            }
            full.addAll(near);
            String best = GtfsNameRuleSuggester.bestFullName(s.getStopName(), full);
            if (best == null) {
                continue;
            }
            List<Suggestion> rules = GtfsNameRuleSuggester.effective(converter,
                GtfsNameRuleSuggester.suggest(s.getStopName(), best, streetNames), s.getStopName(), s.getZoneId());
            if (rules.stream().anyMatch(r -> r.scope().isGeneral())) {
                return new Candidate(s, best, rules);
            }
        }
        return null;
    }

    private static Proposal general(Meaning m, Map<String, List<GtfsStop>> byName, GtfsNameConverter converter,
        GtfsNameRuleSuggester.Streets evidence) {
        Candidate first = m.names.values().iterator().next();
        int changes = 0;
        int confirmed = 0;
        int contradicted = 0;
        for (String name : changed(m.rule, first.stop(), byName, converter)) {
            changes++;
            Evidence e = m.names.containsKey(name) ? Evidence.CONFIRMED : evidence.check(name, m.rule);
            if (e == Evidence.CONFIRMED) {
                confirmed++;
            } else if (e == Evidence.CONTRADICTED) {
                contradicted++;
            }
        }
        boolean sure = GtfsNameRuleSuggester.looksAbbreviated(m.rule.from(), m.rule.to())
            && confirmed > 0 && 10 * contradicted <= confirmed;
        return new Proposal(m.rule, first.stop(), first.fullName(), changes, confirmed, contradicted, sure, null);
    }

    private static Proposal narrow(Suggestion rule, Candidate c, Map<String, List<GtfsStop>> byName,
        GtfsNameConverter converter) {
        int changes = changed(rule, c.stop(), byName, converter).size();
        // a street with more words in its name than the stop has is not what the stop is called
        // and an initial alone can be that of any street
        boolean sure = !isInitial(rule.from()) && GtfsNameRuleSuggester.isAbbreviationOf(rule.scope() == Scope.PHRASE ? rule.from()
            : c.stop().getStopName(), c.fullName());
        return new Proposal(rule, c.stop(), c.fullName(), changes, 1, 0, sure, null);
    }

    /** Returns the names of the feed that a rule changes. */
    private static List<String> changed(Suggestion rule, GtfsStop example, Map<String, List<GtfsStop>> byName,
        GtfsNameConverter converter) {
        GtfsNameConverter with = GtfsNameRuleSuggester.add(converter, List.of(rule), example.getStopName(),
            example.getZoneId());
        return byName.values().stream().map(l -> l.get(0)).filter(s -> s.getStopName().contains(rule.from())
            && !with.convert(s.getStopName(), s.getZoneId()).equals(converter.convert(s.getStopName(), s.getZoneId())))
            .map(GtfsStop::getStopName).toList();
    }

    private static boolean isInitial(String from) {
        return from.replace(".", "").codePointCount(0, from.replace(".", "").length()) == 1;
    }

    /**
     * Looks for OSM stops with an abbreviation in their name.
     *
     * @param profile the profile, with the rules for the names of the feed
     * @return the names to correct, sorted
     */
    List<Rename> renames(GtfsOperatorProfile profile) {
        List<Named> full = new ArrayList<>();
        Map<String, List<GtfsStop>> byRef = new HashMap<>();
        for (GtfsStop s : stops) {
            full.add(new Named(profile.normalizeStopName(s), "", List.of(at(s))));
            byRef.computeIfAbsent(s.getStopId(), k -> new ArrayList<>()).add(s);
        }
        Index feed = new Index(full, stops.stream().mapToDouble(GtfsStop::getLat).average().orElse(0));
        Map<List<Object>, List<OsmStop>> found = new LinkedHashMap<>();
        for (OsmStop s : osm.stops()) {
            Set<String> feedNames = new LinkedHashSet<>();
            String id = s.tags().get("gtfs:stop_id");
            byRef.getOrDefault(id == null ? "" : id, List.of()).stream().filter(g -> at(g).greatCircleDistance(s.at()) < 500)
                .forEach(g -> feedNames.add(profile.normalizeStopName(g)));
            feedNames.addAll(feed.near(s.at(), SAME_STOP_METRES));
            Set<String> streetNames = streets.near(s.at(), STREET_METRES);
            String whole = fullName(s.name(), feedNames);
            boolean fromFeed = whole != null;
            if (whole == null) {
                StringBuilder parts = new StringBuilder();
                fromFeed = true;
                for (String part : SLASH.split(s.name())) {
                    String better = fullName(part, feedNames);
                    if (better == null) {
                        better = fullName(part, streetNames);
                        fromFeed &= better == null;
                    }
                    parts.append(better == null ? part : keepSpaces(part, better));
                }
                whole = parts.toString();
            }
            if (!whole.equals(s.name())) {
                found.computeIfAbsent(List.of(s.name(), whole, fromFeed), k -> new ArrayList<>()).add(s);
            }
        }
        return found.entrySet().stream().map(e -> new Rename((String) e.getKey().get(0), (String) e.getKey().get(1),
            (Boolean) e.getKey().get(2), List.copyOf(e.getValue())))
            .sorted(Comparator.comparing(Rename::oldName).thenComparing(Rename::newName)).toList();
    }

    private static String keepSpaces(String part, String better) {
        String stripped = part.strip();
        return part.replace(stripped, better);
    }

    /** Returns the one of the names that this name is an abbreviation of; null if there is none, or several. */
    private static String fullName(String name, Collection<String> names) {
        boolean capitals = name.equals(name.toUpperCase(Locale.ROOT));
        List<String> fitting = names.stream().filter(n -> GtfsNameRuleSuggester.isAbbreviationOf(name.strip(), n)
            && (capitals || !n.equals(n.toUpperCase(Locale.ROOT)))).toList();
        if (fitting.isEmpty() || fitting.stream().anyMatch(n -> !GtfsNameRuleSuggester.sameWords(n, fitting.get(0))
                && !GtfsNameRuleSuggester.isAbbreviationOf(n, fitting.get(0))
                && !GtfsNameRuleSuggester.isAbbreviationOf(fitting.get(0), n))) {
            return null;
        }
        // of a name that is still partly abbreviated and the full one, the full one
        return fitting.stream().filter(n -> fitting.stream()
            .noneMatch(o -> GtfsNameRuleSuggester.isAbbreviationOf(n, o))).findFirst().orElse(null);
    }

    private static LatLon at(GtfsStop s) {
        return new LatLon(s.getLat(), s.getLon());
    }
}
