// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFeedTags;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsGpxBuilder;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher;

/** Compares a PT route against an unambiguously linked variant in a loaded GTFS reference. */
final class GtfsReferenceChecker {
    private static final String GTFS_STOP_ID = "gtfs:stop_id";
    private static final Set<String> STOP_ROLES = Set.of(
        "stop", "stop_entry_only", "stop_exit_only", "platform", "platform_entry_only", "platform_exit_only"
    );

    record Reference(GtfsReferenceSnapshot snapshot, Entry entry) {
    }

    private GtfsReferenceChecker() {
    }

    static List<Reference> collectLoadedReferences() {
        MainLayerManager layers = MainApplication.getLayerManager();
        if (layers == null) {
            return List.of();
        }
        List<Reference> references = new ArrayList<>();
        for (GtfsReferenceLayer layer : layers.getLayersOfType(GtfsReferenceLayer.class)) {
            GtfsReferenceSnapshot snapshot = layer.snapshot();
            for (Entry entry : snapshot.entries()) {
                references.add(new Reference(snapshot, entry));
            }
        }
        return references;
    }

    /** Returns whether the reference supplied the geometry for this route. */
    static boolean checkRelation(Test test, Relation relation, List<Reference> references, List<TestError> errors) {
        if (relation.isIncomplete() || relation.hasIncompleteMembers()) {
            return false;
        }
        List<Reference> matches = references.stream()
            .filter(reference -> matchesRoute(relation, reference)).toList();
        if (matches.size() != 1) {
            return false;
        }
        Reference reference = matches.get(0);
        checkStops(test, relation, reference, errors);

        Entry entry = reference.entry();
        List<LatLon> points = entry.shape().stream()
            .map(point -> new LatLon(point.getLat(), point.getLon())).filter(LatLon::isValid).toList();
        if (points.size() < 2) {
            return false;
        }
        String name = GtfsGpxBuilder.buildLayerName(entry.route(), entry.variant(), reference.snapshot().stops());
        errors.addAll(GpxItineraryChecker.checkReferenceTrack(test, relation, new TrackEntry(name, points,
            reference.snapshot().profile().getId())));
        return true;
    }

    private static boolean matchesRoute(Relation relation, Reference reference) {
        Entry entry = reference.entry();
        if (!relation.isNew()) {
            return entry.relationId() == relation.getId();
        }

        // Local IDs can be reassigned when the OSM layer is reopened.
        String routeId = entry.variant().getRouteId();
        String shapeId = entry.variant().getShapeId();
        String mode = entry.route().getOsmRouteType();
        GtfsFeedTags feedTags = reference.snapshot().profile().getFeedTags();
        if (entry.relationId() != 0 || routeId.isBlank() || shapeId.isBlank() || mode.isBlank()
                || !routeId.equals(feedTags.get(relation, "gtfs:route_id"))
                || !shapeId.equals(feedTags.get(relation, "gtfs:shape_id"))
                || !relation.hasTag("route", mode)) {
            return false;
        }

        GtfsReferenceSnapshot snapshot = reference.snapshot();
        String operator = snapshot.profile().forLine(snapshot.line()).getOperatorTag();
        String network = snapshot.line().getNetwork();
        String networkName = snapshot.profile().getNetworkDisplayNames().get(network);
        return (operator.isBlank() || operator.equalsIgnoreCase(relation.get("operator")))
            && (network.isBlank() || network.equalsIgnoreCase(relation.get("network"))
                || (networkName != null && networkName.equalsIgnoreCase(relation.get("network"))));
    }

    private static void checkStops(Test test, Relation relation, Reference reference, List<TestError> errors) {
        List<String> expected = reference.entry().variant().getStopIds();
        if (expected.isEmpty() || expected.stream().anyMatch(String::isBlank)) {
            return;
        }
        GtfsReferenceSnapshot snapshot = reference.snapshot();
        Map<String, Set<String>> aliases = new HashMap<>();
        snapshot.stops().values().forEach(stop -> {
            aliases.computeIfAbsent(stop.getStopId(), key -> new HashSet<>()).add(stop.getStopId());
            String ref = snapshot.profile().stopRef(stop);
            if (!ref.isEmpty()) {
                aliases.computeIfAbsent(ref, key -> new HashSet<>()).add(stop.getStopId());
            }
        });

        Map<String, Integer> remaining = new LinkedHashMap<>();
        List<GtfsStopRepair.Call> calls = GtfsStopRepair.calls(relation,
                stop -> resolveStop(stop, snapshot.profile(), aliases));
        expected.forEach(id -> remaining.merge(id, 1, Integer::sum));
        List<String> actual = new ArrayList<>();
        List<GtfsStopRepair.Call> extra = new ArrayList<>();
        boolean unresolved = relation.getMembers().stream()
            .anyMatch(member -> STOP_ROLES.contains(member.getRole()) && !PTStop.isPTStop(member));
        for (GtfsStopRepair.Call call : calls) {
            String id = call.id();
            if (id == null) {
                unresolved = true;
                continue;
            }
            actual.add(id);
            if (remaining.getOrDefault(id, 0) == 0) {
                extra.add(call);
            } else {
                remaining.computeIfPresent(id, (key, count) -> count - 1);
            }
        }

        int missingCount = remaining.values().stream().mapToInt(Integer::intValue).sum();
        int common = expected.size() - missingCount;
        if (extra.stream().anyMatch(call -> expected.contains(call.id()))) {
            // Prefer the visit that fits the ordered variant when the same stop is visited more than once.
            List<GtfsStopRepair.Call> identified = calls.stream().filter(call -> call.id() != null).toList();
            List<GtfsStopRepair.Call> outside = outOfSequence(identified, expected);
            if (actual.size() - outside.size() == common) {
                extra = outside;
            }
        }
        GtfsStopRepair repair = new GtfsStopRepair(relation, reference, calls, extra,
                stop -> resolveStop(stop, snapshot.profile(), aliases));
        if (missingCount > 0 && !unresolved) {
            List<String> missing = remaining.entrySet().stream().filter(entry -> entry.getValue() > 0)
                .map(entry -> stopLabel(snapshot.stops().get(entry.getKey()), entry.getKey())).toList();
            errors.add(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_GTFS_MISSING_STOPS)
                .message(tr("PT: Route is missing GTFS stops"), tr("Missing stops: {0}", String.join(", ", missing)))
                .primitives(relation).fix(repair::addMissing).build());
        }
        if (!extra.isEmpty()) {
            List<OsmPrimitive> affected = new ArrayList<>();
            affected.add(relation);
            List<OsmPrimitive> extraPrimitives = extra.stream().flatMap(call -> call.rows().stream())
                .map(row -> relation.getMember(row).getMember()).distinct().toList();
            affected.addAll(extraPrimitives);
            errors.add(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_GTFS_EXTRA_STOPS)
                .message(tr("PT: Route has stops outside the GTFS variant"))
                .primitives(affected).highlight(extraPrimitives).fix(repair::reviewExtra).build());
        }

        // Common stop occurrences may be out of order even when some other stops are unidentifiable.
        if (GtfsRouteMatcher.orderedOverlap(expected, actual) < common) {
            errors.add(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_GTFS_STOP_ORDER)
                .message(tr("PT: Route stops are out of GTFS order"))
                .primitives(relation).build());
        }
    }

    private static List<GtfsStopRepair.Call> outOfSequence(List<GtfsStopRepair.Call> actual, List<String> expected) {
        int[][] overlap = new int[actual.size() + 1][expected.size() + 1];
        for (int i = actual.size() - 1; i >= 0; i--) {
            for (int j = expected.size() - 1; j >= 0; j--) {
                overlap[i][j] = actual.get(i).id().equals(expected.get(j)) ? 1 + overlap[i + 1][j + 1]
                        : Math.max(overlap[i + 1][j], overlap[i][j + 1]);
            }
        }
        List<GtfsStopRepair.Call> outside = new ArrayList<>();
        int j = 0;
        for (int i = 0; i < actual.size();) {
            if (j < expected.size() && actual.get(i).id().equals(expected.get(j))) {
                i++;
                j++;
            } else if (j < expected.size() && overlap[i][j + 1] > overlap[i + 1][j]) {
                j++;
            } else {
                outside.add(actual.get(i++));
            }
        }
        return outside;
    }

    private static String stopLabel(GtfsStop stop, String id) {
        return stop == null || stop.getStopName().isBlank() ? id : stop.getStopName() + " (" + id + ")";
    }

    private static String resolveStop(PTStop stop, GtfsOperatorProfile profile, Map<String, Set<String>> aliases) {
        String platform = resolvePrimitive(stop.getPlatform(), profile, aliases);
        String position = resolvePrimitive(stop.getStopPosition(), profile, aliases);
        if (platform != null && position != null && !platform.equals(position)) {
            return null;
        }
        return platform != null ? platform : position;
    }

    private static String resolvePrimitive(OsmPrimitive primitive, GtfsOperatorProfile profile,
            Map<String, Set<String>> aliases) {
        if (primitive == null || primitive.isIncomplete() || primitive.isDeleted()) {
            return null;
        }
        Set<String> explicit = references(primitive.get(GTFS_STOP_ID));
        if (!explicit.isEmpty()) {
            return explicit.size() == 1 ? explicit.iterator().next() : null;
        }
        for (String key : profile.getStopRefKeys()) {
            Set<String> refs = references(primitive.get(key));
            if (refs.isEmpty()) {
                continue;
            }
            Set<String> possible = new HashSet<>();
            for (String ref : refs) {
                possible.addAll(aliases.getOrDefault(ref, Set.of()));
            }
            if (possible.size() > 1 || (possible.size() == 1 && refs.size() > 1)) {
                return null;
            }
            if (possible.size() == 1) {
                return possible.iterator().next();
            }
            // Operator-specific identifiers are meaningful even for stops outside the snapshot.
            if (profile.getOperatorRefKeys().contains(key) && refs.size() == 1) {
                return refs.iterator().next();
            }
        }
        return null;
    }

    private static Set<String> references(String value) {
        Set<String> refs = new HashSet<>();
        if (value != null) {
            for (String part : value.split(";")) {
                if (!part.isBlank()) {
                    refs.add(part.trim());
                }
            }
        }
        return refs;
    }
}
