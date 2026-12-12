// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.io.StringReader;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.command.AddPrimitivesCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.NodeData;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.PrimitiveData;
import org.openstreetmap.josm.data.osm.RelationData;
import org.openstreetmap.josm.data.osm.RelationMemberData;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.data.osm.WayData;
import org.openstreetmap.josm.tools.Logging;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;

/**
 * Puts cached OSM objects into a data layer as a starting point. Objects that were not fetched today get a
 * {@code converted_by=yyyy-mm-dd} tag with the date of their last update; JOSM drops that tag on upload, and it
 * tells later steps that the object should be re-checked against the OSM server.
 */
public final class OsmCacheProvisioner {

    private OsmCacheProvisioner() {
    }

    /**
     * Adds the cached objects for the given GTFS stops and routes that are not in the data set yet.
     *
     * @return the number of objects added (including incomplete placeholders for unknown relation members)
     */
    public static int provision(DataSet ds, Collection<String> gtfsStopIds, Collection<String> gtfsRouteIds)
        throws SQLException {
        List<OsmCacheDb.CachedObject> cached = OsmCacheDb.collect(gtfsStopIds, gtfsRouteIds);
        Map<String, PrimitiveData> toAdd = new LinkedHashMap<>();
        Map<String, PrimitiveData> placeholders = new HashMap<>();
        LocalDate today = LocalDate.now();

        for (OsmCacheDb.CachedObject o : cached) {
            if (ds.getPrimitiveById(new SimplePrimitiveId(o.id(), type(o.type()))) != null) {
                continue;
            }
            PrimitiveData data;
            switch (o.type()) {
                case "n" -> {
                    NodeData n = new NodeData(o.id());
                    if (!Double.isNaN(o.lat())) {
                        n.setCoor(new LatLon(o.lat(), o.lon()));
                    }
                    data = n;
                }
                case "w" -> {
                    WayData w = new WayData(o.id());
                    List<Long> nodeIds = new ArrayList<>();
                    for (long[] wn : o.wayNodes()) {
                        nodeIds.add(wn[0]);
                        String key = "n" + wn[0];
                        if (!toAdd.containsKey(key)
                            && ds.getPrimitiveById(new SimplePrimitiveId(wn[0], OsmPrimitiveType.NODE)) == null) {
                            NodeData n = new NodeData(wn[0]);
                            n.setCoor(new LatLon(Double.longBitsToDouble(wn[1]), Double.longBitsToDouble(wn[2])));
                            n.setVersion(1);
                            toAdd.put(key, n);
                        }
                    }
                    w.setNodeIds(nodeIds);
                    data = w;
                }
                default -> {
                    RelationData r = new RelationData(o.id());
                    List<RelationMemberData> members = new ArrayList<>();
                    for (OsmCacheDb.CachedMember m : o.members()) {
                        members.add(new RelationMemberData(m.role() == null ? "" : m.role(), type(m.type()), m.id()));
                    }
                    r.setMembers(members);
                    data = r;
                }
            }
            data.setVersion(Math.max(1, o.version()));
            Map<String, String> tags = parseTags(o.tagsJson());
            if (o.fetched().isBefore(today)) {
                tags.put(OsmCacheDb.CONVERTED_BY, o.fetched().toString());
            }
            data.setKeys(tags);
            toAdd.put(o.type() + o.id(), data);
        }
        // placeholders for relation members that are neither cached nor already loaded
        for (OsmCacheDb.CachedObject o : cached) {
            for (OsmCacheDb.CachedMember m : o.members()) {
                String key = m.type() + m.id();
                if (toAdd.containsKey(key) || placeholders.containsKey(key)
                    || ds.getPrimitiveById(new SimplePrimitiveId(m.id(), type(m.type()))) != null) {
                    continue;
                }
                PrimitiveData ph = switch (m.type()) {
                    case "n" -> new NodeData(m.id());
                    case "w" -> new WayData(m.id());
                    default -> new RelationData(m.id());
                };
                ph.setIncomplete(true);
                placeholders.put(key, ph);
            }
        }
        List<PrimitiveData> all = new ArrayList<>(toAdd.values());
        all.addAll(placeholders.values());
        if (all.isEmpty()) {
            return 0;
        }
        UndoRedoHandler.getInstance().add(new AddPrimitivesCommand(all, ds));
        Logging.info("PT cache: provisioned " + all.size() + " objects");
        return all.size();
    }

    private static OsmPrimitiveType type(String code) {
        return switch (code) {
            case "n" -> OsmPrimitiveType.NODE;
            case "w" -> OsmPrimitiveType.WAY;
            default -> OsmPrimitiveType.RELATION;
        };
    }

    private static Map<String, String> parseTags(String json) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (json == null) {
            return tags;
        }
        try (JsonReader reader = Json.createReader(new StringReader(json))) {
            JsonObject obj = reader.readObject();
            obj.forEach((k, v) -> tags.put(k, obj.getString(k)));
        } catch (RuntimeException e) {
            Logging.warn(tr("Cannot parse cached tags: {0}", e.getMessage()));
        }
        return tags;
    }
}
