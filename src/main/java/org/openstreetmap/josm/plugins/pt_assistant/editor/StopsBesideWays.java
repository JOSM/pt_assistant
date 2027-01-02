// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gui.LegLanePlanner;
import org.openstreetmap.josm.plugins.pt_assistant.gui.NetworkLevelsPlanner;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtNetwork;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripWay;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.validation.TurnChecker;

/**
 * The members of a route in two columns: its ways in the order in which they are listed, and each stop next to the way
 * it is on. The members need not be the ones the relation has now, so that changes that are not saved are shown too.
 */
final class StopsBesideWays {

    /** What is wrong with a stop. */
    enum Problem {
        NONE,
        /** None of the ways of the route passes it. */
        NO_WAY,
        /** The stop or some of the ways are not downloaded, so its way is not known. */
        NOT_LOADED,
        /** It is listed before or after another stop, but the route passes them the other way round. */
        OUT_OF_ORDER
    }

    /** Why a route is not ready. */
    enum Reason {
        /** There are no ways. */
        NO_WAYS,
        /** There are no stops. */
        NO_STOPS,
        /** Members are not downloaded, so there may be more that is not right. */
        NOT_DOWNLOADED,
        /** There are members that are no way and no stop. */
        OTHER_MEMBER,
        /** There are ways after which the next one does not follow on. */
        GAP,
        /** There are ways before the one of the first stop. */
        BEFORE_FIRST_STOP,
        /** There are ways after the one of the last stop. */
        AFTER_LAST_STOP,
        /** There are stops that no way passes. */
        STOP_WITHOUT_WAY,
        /** There are stops that are listed earlier or later than the route passes them. */
        STOP_ORDER,
        /** There are ways that the route takes against their oneway direction. */
        AGAINST_ONEWAY,
        /** There are turns that a turn restriction forbids. */
        FORBIDDEN_TURN,
        /** The first stop is in the middle of a way, which was not split there. */
        SPLIT_AT_FIRST_STOP,
        /** The last stop is in the middle of a way, which was not split there. */
        SPLIT_AT_LAST_STOP
    }

    /**
     * One row.
     *
     * @param way the index of the way among the members, -1 if there is none here
     * @param first whether it is the first row of the way; the next ones are for more stops at the same way
     * @param stop the index of the stop among the members, -1 if there is none here
     * @param problem what is wrong with the stop
     */
    record Row(int way, boolean first, int stop, Problem problem) {
    }

    /** Where a stop is: at a way, 0 being where the route enters it and 1 where it leaves it. */
    private record Place(int way, double fraction) {
    }

    private final List<RelationMember> members;
    private final boolean[] isStop;
    private final int[] numbers;
    private final List<Row> rows = new ArrayList<>();
    /** The leg that starts at a stop, by the number of the stop; the last stop has the leg that ends there. */
    private final Map<Integer, Integer> legFrom = new HashMap<>();
    private int lastStop;
    private final int[] legs;
    /** How each way is connected to the ways before and after it; null for a stop. */
    private final WayConnectionType[] connections;
    /** The ways after which there is a gap. */
    private final List<Integer> gaps = new ArrayList<>();
    private boolean allWaysKnown = true;
    /** Why the route is not ready; worked out once, as the header is drawn often. */
    private final Map<Reason, List<Integer>> reasons;
    /** The ways of the first and the last stop; -1 if these are not known, or not in this order. */
    private int firstStopWay = -1;
    private int lastStopWay = -1;

    /**
     * Arranges the members of a route.
     *
     * @param route the route; only its tags are used
     * @param members its members, as they are or as they will be
     */
    StopsBesideWays(Relation route, List<RelationMember> members) {
        this.members = List.copyOf(members);
        this.isStop = new boolean[members.size()];
        for (int i = 0; i < isStop.length; i++) {
            isStop[i] = isStop(members.get(i));
        }
        this.numbers = StopRoles.numbers(members);
        // a route that is not in the data, so that nothing of the real one is changed
        Relation copy = new Relation();
        copy.setKeys(route.getKeys());
        Relation master = LineColors.routeMaster(route);
        if (!copy.hasKey("operator") && master != null) {
            // it tells on which side of the road the stops are
            copy.put("operator", master.get("operator"));
        }
        copy.setMembers(members);
        Set<Integer> misplaced = new HashSet<>();
        StopOrder order = StopOrder.of(copy);
        if (order.state() == StopOrder.State.MISPLACED) {
            misplaced.addAll(order.misplaced());
        }
        Map<Integer, Place> places = places(copy, order);
        findEnds(places);
        arrange(places, misplaced);
        this.legs = legsOfRows();
        this.connections = connect(copy);
        this.reasons = findReasons(copy);
    }

    private void findEnds(Map<Integer, Place> places) {
        int[] stops = IntStream.range(0, isStop.length).filter(i -> isStop[i]).toArray();
        Place first = stops.length < 2 ? null : places.get(stops[0]);
        Place last = stops.length < 2 ? null : places.get(stops[stops.length - 1]);
        if (first != null && last != null && first.way() <= last.way()) {
            // a loop at the end can pass the stop twice: all of it belongs to the route
            firstStopWay = passes(first.way()).min().orElse(first.way());
            lastStopWay = passes(last.way()).max().orElse(last.way());
        }
    }

    /** Returns the members that are the same way as this one. */
    private IntStream passes(int way) {
        return IntStream.range(0, isStop.length)
            .filter(i -> !isStop[i] && members.get(i).getMember() == members.get(way).getMember());
    }

    /**
     * Returns whether a way is beyond the first or the last stop, so that the route does not need it, or lacks stops.
     *
     * @param way the index of the way among the members
     * @return -1 for a way before the one of the first stop, 1 for a way after the one of the last stop, and 0 for
     *     any other member, or if the ways of these stops are not known
     */
    int beyondStops(int way) {
        if (way < 0 || lastStopWay < 0 || isStop[way]) {
            return 0;
        }
        return way < firstStopWay ? -1 : way > lastStopWay ? 1 : 0;
    }

    /** Connects the ways as JOSM does, but as if there were no stops between them. */
    private WayConnectionType[] connect(Relation copy) {
        WayConnectionType[] found = new WayConnectionType[isStop.length];
        List<Integer> own = IntStream.range(0, isStop.length).filter(i -> !isStop[i]).boxed().toList();
        List<WayConnectionType> links = new WayConnectionTypeCalculator().updateLinks(copy, own.stream().map(members::get).toList());
        for (int k = 0; k < own.size(); k++) {
            WayConnectionType link = links.get(k);
            found[own.get(k)] = link;
            allWaysKnown &= link.isValid();
            if (k > 0 && link.isValid() && links.get(k - 1).isValid() && !link.linkPrev) {
                gaps.add(own.get(k - 1));
            }
        }
        return found;
    }

    /** Returns whether a member goes in the column of the stops: a stop, or a node of which that is not known. */
    static boolean isStop(RelationMember member) {
        return member.isNode() || StopRoles.kindOf(member) != null;
    }

    /** Returns the same for an object that is no member yet. */
    static boolean isStop(OsmPrimitive p) {
        return isStop(new RelationMember("", p));
    }

    List<Row> rows() {
        return rows;
    }

    RelationMember member(int index) {
        return members.get(index);
    }

    /** Returns the number of the stop, which a stop_position shares with its platform; 0 if it has none. */
    int number(int index) {
        return numbers[index];
    }

    /**
     * Returns the stops that are not at any way of the route.
     *
     * @param selected the selected members; if stops without a way are among them, it is only about those
     * @return the members, a stop_position together with its platform
     */
    List<List<Integer>> stopsWithoutWay(Collection<Integer> selected) {
        Map<Integer, List<Integer>> found = new TreeMap<>();
        rows.stream().filter(r -> r.problem() == Problem.NO_WAY).map(Row::stop).sorted().forEach(i ->
            // one that has no number is on its own
            found.computeIfAbsent(numbers[i] > 0 ? numbers[i] : -1 - i, k -> new ArrayList<>()).add(i));
        List<List<Integer>> all = found.values().stream().sorted(Comparator.comparing(stop -> stop.get(0))).toList();
        List<List<Integer>> own = all.stream().filter(stop -> stop.stream().anyMatch(selected::contains)).toList();
        return own.isEmpty() ? all : own;
    }

    // ------------------------------------------------------------------ the rows

    private Map<Integer, Place> places(Relation copy, StopOrder order) {
        Map<Integer, Place> byNumber = new HashMap<>();
        Map<Integer, Place> places = new HashMap<>();
        Trip trip = PtNetwork.build(List.of(copy)).trip(copy);
        if (trip != null) {
            numberLegs(trip);
            RouteStrip strip = new RouteStrip(trip, false);
            for (RouteStrip.StopMark mark : strip.marks()) {
                TripWay way = trip.ways().get(mark.row());
                StopVisit visit = mark.visit();
                Place place = new Place(way.memberIndex(), mark.fraction());
                places.put(visit.memberIndex(), place);
                if (numbers[visit.memberIndex()] > 0) {
                    byNumber.putIfAbsent(numbers[visit.memberIndex()], place);
                }
            }
        }
        int previous = -1;
        for (int i = 0; i < isStop.length; i++) {
            if (!isStop[i]) {
                continue;
            }
            Place place = places.get(i);
            if (place == null && numbers[i] > 0) {
                place = byNumber.get(numbers[i]);
            }
            if (place == null) {
                // it could not be placed between the stops before and after it, but it can be at another way
                Way passing = order.places(members.get(i).getMember()).stream()
                    .min(Comparator.comparing((StopOrder.Place p) -> p.side() < 0)
                        .thenComparingDouble(StopOrder.Place::metres)).map(StopOrder.Place::way).orElse(null);
                int way = nearestPass(passing, previous);
                place = way < 0 ? null : new Place(way, 0.5);
            }
            if (place != null) {
                places.put(i, place);
                previous = place.way();
            }
        }
        return places;
    }

    /** Numbers the legs as they are on the map, where a leg without any length is not drawn. */
    private void numberLegs(Trip trip) {
        List<Leg> drawn = NetworkLevelsPlanner.plan(trip).legs().stream().map(NetworkLevelsPlanner.LegPiece::leg).toList();
        int next = 0;
        for (Leg leg : trip.legs()) {
            if (next < drawn.size()) {
                legFrom.put(numbers[leg.from().memberIndex()], next);
            }
            if (next < drawn.size() && drawn.get(next) == leg) {
                next++;
            }
            lastStop = numbers[leg.to().memberIndex()];
        }
        if (!drawn.isEmpty()) {
            legFrom.put(lastStop, drawn.size() - 1);
        }
    }

    private int[] legsOfRows() {
        int[] found = new int[rows.size()];
        int current = -1;
        for (int r = 0; r < found.length; r++) {
            int stop = rows.get(r).stop();
            Integer leg = stop < 0 ? null : legFrom.get(numbers[stop]);
            if (leg != null) {
                current = leg;
            }
            found[r] = current;
            boolean ends = leg != null && numbers[stop] == lastStop;
            if (ends) {
                current = -1;
            }
        }
        return found;
    }

    /**
     * Returns the leg that a row is part of: from the row of a stop up to the one before the next stop.
     *
     * @param row the row
     * @return the number of the leg, which has {@link LegLanePlanner#legColour} on the map; -1 before the first and
     * after the last stop
     */
    int leg(int row) {
        return legs[row];
    }

    /**
     * Returns what is reversed when these members are: the ways and the stops each on their own.
     *
     * @param selected the members; if there are less than two, it is about all members
     * @return the members to reverse, for each column with more than one of them
     */
    List<List<Integer>> toReverse(Collection<Integer> selected) {
        List<Integer> ownWays = new ArrayList<>();
        List<Integer> ownStops = new ArrayList<>();
        for (int i = 0; i < isStop.length; i++) {
            if (selected.size() < 2 || selected.contains(i)) {
                (isStop[i] ? ownStops : ownWays).add(i);
            }
        }
        return Stream.of(ownWays, ownStops).filter(own -> own.size() > 1).toList();
    }

    /** Returns the member that is this way, the one closest to another member if the route takes it more than once. */
    private int nearestPass(Way way, int near) {
        int best = -1;
        for (int i = 0; way != null && i < isStop.length; i++) {
            if (!isStop[i] && members.get(i).getMember() == way
                    && (best < 0 || Math.abs(i - near) < Math.abs(best - near))) {
                best = i;
            }
        }
        return best;
    }

    private void arrange(Map<Integer, Place> places, Set<Integer> misplaced) {
        Map<Integer, List<Integer>> atWay = new HashMap<>();
        // stops without a way come after the stop they are listed after
        Map<Integer, List<Integer>> after = new LinkedHashMap<>();
        int previous = -1;
        for (int i = 0; i < isStop.length; i++) {
            if (isStop[i]) {
                Place place = places.get(i);
                if (place == null || isStop[place.way()]) {
                    after.computeIfAbsent(previous, k -> new ArrayList<>()).add(i);
                } else {
                    atWay.computeIfAbsent(place.way(), k -> new ArrayList<>()).add(i);
                    previous = i;
                }
            }
        }
        addWithoutWay(after.remove(-1));
        // those after the last stop that has a way come at the end, where their ways are to be added
        List<Integer> atEnd = after.remove(previous);
        for (int i = 0; i < isStop.length; i++) {
            if (isStop[i]) {
                continue;
            }
            List<Integer> stops = atWay.getOrDefault(i, List.of());
            if (stops.isEmpty()) {
                rows.add(new Row(i, true, -1, Problem.NONE));
                continue;
            }
            // a stop_position stays with its platform, as both have the same place
            List<Integer> sorted = stops.stream().sorted(Comparator.comparingDouble((Integer s) -> places.get(s).fraction())
                .thenComparingInt(s -> s)).toList();
            boolean first = true;
            for (int s : sorted) {
                rows.add(new Row(i, first, s, misplaced.contains(s) ? Problem.OUT_OF_ORDER : Problem.NONE));
                first = false;
                addWithoutWay(after.get(s));
            }
        }
        addWithoutWay(atEnd);
    }

    private void addWithoutWay(List<Integer> stops) {
        if (stops != null) {
            boolean waysMissing = members.stream().anyMatch(m -> m.isWay() && m.getMember().isIncomplete());
            stops.forEach(s -> rows.add(new Row(-1, false, s,
                waysMissing || members.get(s).getMember().isIncomplete() ? Problem.NOT_LOADED : Problem.NO_WAY)));
        }
    }

    // ------------------------------------------------------------------ the line along the ways

    /** Returns those of the numbers that are of a member here. */
    Set<Integer> known(Collection<Integer> selected) {
        return selected.stream().filter(i -> i >= 0 && i < isStop.length).collect(Collectors.toCollection(TreeSet::new));
    }

    /** Returns how a way is connected to the ways before and after it. */
    WayConnectionType connection(int way) {
        return way < 0 || connections[way] == null ? new WayConnectionType() : connections[way];
    }

    /**
     * Returns where the route is when it is at a member.
     *
     * @param member the index of a way or a stop among the members
     * @return the rows of the next stop, of the stop the route served last (for a stop, that stop itself), and of the
     *         member. Without the rows that there are not; empty if the member has no row
     */
    List<Integer> around(int member) {
        int at = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).stop() == member || rows.get(i).way() == member) {
                at = i; // for a way with several stops: the last one
            }
        }
        if (member < 0 || at < 0) {
            return List.of();
        }
        List<Integer> found = new ArrayList<>();
        for (int next = at + 1; next < rows.size() && found.isEmpty(); next++) {
            if (rows.get(next).stop() >= 0) {
                found.add(next);
            }
        }
        int last = at;
        while (last >= 0 && rows.get(last).stop() < 0) {
            last--;
        }
        if (last >= 0) {
            found.add(last);
        }
        found.add(at);
        return found;
    }

    /** Returns the ways after which the next way does not follow on. */
    List<Integer> gaps() {
        return Collections.unmodifiableList(gaps);
    }

    /** Returns whether there are ways, and all of them are downloaded, so that every gap is known. */
    boolean allWaysKnown() {
        return allWaysKnown && IntStream.range(0, isStop.length).anyMatch(i -> !isStop[i]);
    }

    /**
     * Returns whether the route is ready: its ways are connected from the first one to the last one, and each of its
     * stops is at one of them, in the right order, no way goes on beyond the first or the last stop, and no oneway
     * street or turn restriction forbids it.
     */
    boolean isComplete() {
        return reasons.isEmpty();
    }

    /** Returns why the route is not ready, each with the members that it is about; empty if it is ready. */
    Map<Reason, List<Integer>> reasons() {
        return Collections.unmodifiableMap(reasons);
    }

    /** Returns whether one of the reasons is about this member. */
    boolean isAbout(Reason reason, int member) {
        return reasons.getOrDefault(reason, List.of()).contains(member);
    }

    private Map<Reason, List<Integer>> findReasons(Relation copy) {
        Map<Reason, List<Integer>> found = new EnumMap<>(Reason.class);
        List<Integer> all = IntStream.range(0, isStop.length).boxed().toList();
        if (all.stream().allMatch(i -> isStop[i])) {
            found.put(Reason.NO_WAYS, List.of());
        }
        if (all.stream().noneMatch(i -> isStop[i])) {
            found.put(Reason.NO_STOPS, List.of());
        }
        Set<Integer> unknown = new TreeSet<>(stopsWith(Problem.NOT_LOADED));
        List<Integer> others = new ArrayList<>();
        all.stream().filter(i -> !isStop[i] && !connections[i].isValid())
            .forEach(i -> (members.get(i).isWay() || members.get(i).getMember().isIncomplete() ? unknown : others).add(i));
        put(found, Reason.NOT_DOWNLOADED, List.copyOf(unknown));
        put(found, Reason.OTHER_MEMBER, others);
        put(found, Reason.GAP, gaps());
        put(found, Reason.STOP_WITHOUT_WAY, stopsWith(Problem.NO_WAY));
        put(found, Reason.STOP_ORDER, stopsWith(Problem.OUT_OF_ORDER));
        if (!found.containsKey(Reason.STOP_ORDER)) { // else the first and the last stop can be other ones
            put(found, Reason.BEFORE_FIRST_STOP, all.stream().filter(i -> beyondStops(i) < 0).toList());
            put(found, Reason.AFTER_LAST_STOP, all.stream().filter(i -> beyondStops(i) > 0).toList());
        }
        put(found, Reason.AGAINST_ONEWAY, againstOneway(copy));
        put(found, Reason.FORBIDDEN_TURN, TurnChecker.forbiddenTurns(copy).stream()
            .map(turn -> all.stream().filter(i -> members.get(i).getMember() == turn.ways().get(0)).findFirst().orElse(-1)).toList());
        put(found, Reason.SPLIT_AT_FIRST_STOP, waysToSplit(false));
        put(found, Reason.SPLIT_AT_LAST_STOP, waysToSplit(true));
        return found;
    }

    private static void put(Map<Reason, List<Integer>> found, Reason reason, List<Integer> about) {
        if (!about.isEmpty()) {
            found.put(reason, about);
        }
    }

    private List<Integer> againstOneway(Relation copy) {
        if (copy.hasTag("route", "train")) {
            return List.of(); // trains change tracks as the operation asks, see the validator
        }
        List<Integer> ways = IntStream.range(0, isStop.length).filter(i -> !isStop[i]).boxed().toList();
        return RouteUtils.waysAgainstOneway(copy, ways.stream().map(members::get).toList()).stream().map(ways::get).toList();
    }

    private List<Integer> stopsWith(Problem problem) {
        return rows.stream().filter(r -> r.problem() == problem).map(Row::stop).sorted().toList();
    }

    /** Returns the ways that the stop_position of the first or the last stop is in the middle of, if none ends there. */
    private List<Integer> waysToSplit(boolean last) {
        for (int stop : endStop(last)) {
            if (members.get(stop).getMember() instanceof Node at) {
                List<Integer> through = IntStream.range(0, isStop.length)
                    .filter(i -> !isStop[i] && members.get(i).isWay() && members.get(i).getWay().containsNode(at)).boxed().toList();
                if (!through.isEmpty()) {
                    return through.stream().anyMatch(i -> members.get(i).getWay().isFirstLastNode(at)) ? List.of() : through;
                }
            }
        }
        return List.of();
    }

    /**
     * Returns the gap to go to.
     *
     * @param selected the selected members; without any, it is about the first or the last gap
     * @param forward whether to go down
     * @return the way before the gap; -1 if there is none
     */
    int nextGap(Collection<Integer> selected, boolean forward) {
        if (selected.isEmpty()) {
            return gaps.isEmpty() ? -1 : gaps.get(forward ? 0 : gaps.size() - 1);
        }
        int member = forward ? Collections.max(selected) : Collections.min(selected);
        int from = member;
        if (isStop[member]) {
            int row = IntStream.range(0, rows.size()).filter(r -> rows.get(r).stop() == member).findFirst().orElse(0);
            // the gap after the way of the stop is still to come
            from = wayOfLine(row) - (forward ? 1 : 0);
        }
        int best = -1;
        for (int gap : gaps) {
            if (forward && gap > from) {
                return gap;
            } else if (!forward && gap < from) {
                best = gap;
            }
        }
        return best;
    }

    /**
     * Returns the first or the last stop.
     *
     * @param last whether it is the last one
     * @return its members, a stop_position together with its platform; empty if there are no stops
     */
    List<Integer> endStop(boolean last) {
        int[] stops = IntStream.range(0, isStop.length).filter(i -> isStop[i]).toArray();
        if (stops.length == 0) {
            return List.of();
        }
        int end = stops[last ? stops.length - 1 : 0];
        return numbers[end] == 0 ? List.of(end)
            : IntStream.of(stops).filter(i -> numbers[i] == numbers[end]).boxed().toList();
    }

    /**
     * Returns whether the ways do not end where the stops do: there are ways beyond the first or the last stop, or
     * no way gets to it.
     *
     * @param last whether it is about the last stop
     */
    boolean isEndWrong(boolean last) {
        List<Integer> stop = endStop(last);
        return rows.stream().anyMatch(r -> r.problem() == Problem.NO_WAY && stop.contains(r.stop()))
            || IntStream.range(0, isStop.length).anyMatch(i -> beyondStops(i) == (last ? 1 : -1));
    }

    /** Returns whether all members are downloaded. */
    boolean allMembersKnown() {
        return members.stream().noneMatch(m -> m.getMember().isIncomplete());
    }

    /** Returns the way whose line goes through a row: the one of the row, else the one above it; -1 if there is none. */
    int wayOfLine(int row) {
        for (int r = row; r >= 0; r--) {
            if (rows.get(r).way() >= 0) {
                return rows.get(r).way();
            }
        }
        return -1;
    }

    /**
     * Returns the part of the line of a way that goes in a row, so that it goes on over all rows of the way.
     *
     * @param row the row
     * @param whole how the way of {@link #wayOfLine} is connected
     * @return what to draw; null for nothing
     */
    WayConnectionType partOfLine(int row, WayConnectionType whole) {
        int way = wayOfLine(row);
        if (way < 0 || !whole.isValid()) {
            return null;
        }
        boolean first = rows.get(row).first();
        boolean last = rows.subList(row + 1, rows.size()).stream().noneMatch(r -> r.way() == way);
        // a stop without a way, between two ways
        boolean between = last && rows.get(row).way() < 0;
        if (first && last) {
            return whole;
        } else if (between && !whole.linkNext) {
            return null;
        }
        WayConnectionType part = new WayConnectionType(!first || whole.linkPrev, !last || whole.linkNext,
            first ? whole.direction : WayConnectionType.Direction.NONE);
        part.ignoreOneway = whole.ignoreOneway;
        part.onewayFollowsPrevious = !first || whole.onewayFollowsPrevious;
        part.onewayFollowsNext = !last || whole.onewayFollowsNext;
        part.isLoop = whole.isLoop && !between;
        // where the directions meet again there is one line
        boolean split = !(between && whole.isOnewayTail);
        part.isOnewayLoopForwardPart = whole.isOnewayLoopForwardPart && split;
        part.isOnewayLoopBackwardPart = whole.isOnewayLoopBackwardPart && split;
        part.isOnewayHead = whole.isOnewayHead && first;
        part.isOnewayTail = whole.isOnewayTail && last && !between;
        return part;
    }

    // ------------------------------------------------------------------ where new members go

    /**
     * Returns where to insert among the members, so that stops come between stops and ways between ways. If only
     * members of the other column are selected, it is at the place next to them.
     *
     * @param stops whether stops are to be inserted, else ways
     * @param before whether they come before the selected members, else after them
     * @param selected the selected members; if there are none, it is before the first or after the last one
     */
    int insertAt(boolean stops, boolean before, Collection<Integer> selected) {
        List<Integer> own = selected.stream().filter(i -> isStop[i] == stops).sorted().toList();
        if (!own.isEmpty()) {
            return before ? own.get(0) : own.get(own.size() - 1) + 1;
        }
        List<Integer> column = new ArrayList<>();
        int firstRow = -1;
        int lastRow = -1;
        for (int r = 0; r < rows.size(); r++) {
            if (selected.contains(stops ? rows.get(r).way() : rows.get(r).stop())) {
                firstRow = firstRow < 0 ? r : firstRow;
                lastRow = r;
            }
        }
        for (int r = 0; r < rows.size(); r++) {
            int member = stops ? rows.get(r).stop() : rows.get(r).way();
            boolean counts = firstRow < 0 || (before ? r >= firstRow : r <= lastRow);
            if (member >= 0 && counts) {
                column.add(member);
            }
        }
        if (column.isEmpty()) {
            // nothing on that side: at the other end of the column
            return end(stops, !before);
        }
        return before ? column.stream().min(Integer::compare).orElseThrow()
            : column.stream().max(Integer::compare).orElseThrow() + 1;
    }

    /** Returns the place before the first or after the last member of a column; stops go before all ways. */
    private int end(boolean stops, boolean first) {
        int from = -1;
        int to = -1;
        for (int i = 0; i < isStop.length; i++) {
            if (isStop[i] == stops) {
                from = from < 0 ? i : from;
                to = i + 1;
            }
        }
        if (from < 0) {
            return stops ? 0 : isStop.length;
        }
        return first ? from : to;
    }

    /** Returns whether the selected members can move by one place without getting among those of the other column. */
    boolean canMove(Collection<Integer> selected, int delta) {
        for (int i : selected) {
            int to = i + delta;
            if (to < 0 || Math.max(i, to) >= isStop.length || (!selected.contains(to) && isStop[to] != isStop[i])) {
                return false;
            }
        }
        return !selected.isEmpty();
    }
}
