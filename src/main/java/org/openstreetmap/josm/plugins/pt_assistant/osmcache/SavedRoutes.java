// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.beans.PropertyChangeListener;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.AbstractModifiableLayer;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;

/**
 * Route relations that were edited and saved to a file, but not uploaded. Fixing one route can lead to many more,
 * more than one session can handle: what was saved is kept in the cache, apart from the server copies, so that the
 * GTFS comparisons of a later session see the routes as they were left, marked as not uploaded, instead of the
 * server state that was already dealt with.
 *
 * <p>A saved route stands in for its server copy only as long as that copy is the version it was edited from: once
 * the server has a newer one (the route was uploaded, or someone else changed it), the saved one is ignored. A file
 * is taken over again each time it is saved, and after an upload from its layer, so what was uploaded drops out;
 * the routes of a file that no longer exists are forgotten.
 */
public final class SavedRoutes {

    /** A route as it was saved: {@code row.version()} is the server version it was edited from, 0 for a new one. */
    public record Saved(String file, Instant savedAt, OsmCacheDb.CachedRouteRow row) {
    }

    private static final Object LOCK = new Object();
    private static final Map<OsmDataLayer, PropertyChangeListener> WATCHED = new WeakHashMap<>();
    /** The file each layer was last taken over from: after "Save As" the routes kept for the old one are dropped. */
    private static final Map<OsmDataLayer, String> LAST_FILE = new WeakHashMap<>();

    private SavedRoutes() {
    }

    /** Starts watching the data layers for saves; safe to call more than once. Call on the event dispatch thread. */
    static void register() {
        MainApplication.getLayerManager().addAndFireLayerChangeListener(new LayerChangeListener() {
            @Override
            public void layerAdded(LayerAddEvent e) {
                if (e.getAddedLayer() instanceof OsmDataLayer layer) {
                    watch(layer);
                }
            }

            @Override
            public void layerRemoving(LayerRemoveEvent e) {
                if (e.getRemovedLayer() instanceof OsmDataLayer layer) {
                    synchronized (LOCK) {
                        PropertyChangeListener l = WATCHED.remove(layer);
                        if (l != null) {
                            layer.removePropertyChangeListener(l);
                        }
                    }
                }
            }

            @Override
            public void layerOrderChanged(LayerOrderChangeEvent e) {
                // nothing to do
            }
        });
    }

    private static void watch(OsmDataLayer layer) {
        synchronized (LOCK) {
            if (WATCHED.containsKey(layer)) {
                return;
            }
        }
        PropertyChangeListener l = e -> {
            // the layer no longer needs saving: it was just saved (JOSM fires this on the event dispatch thread)
            if (AbstractModifiableLayer.REQUIRES_SAVE_TO_DISK_PROP.equals(e.getPropertyName())
                && Boolean.TRUE.equals(e.getOldValue()) && Boolean.FALSE.equals(e.getNewValue())) {
                takeOver(layer);
            }
        };
        synchronized (LOCK) {
            WATCHED.put(layer, l);
        }
        layer.addPropertyChangeListener(l);
    }

    /**
     * Stores the routes of the layer that are new or modified, in place of what was stored for its file before.
     * Does nothing for a layer without a file. Call on the event dispatch thread.
     */
    static void takeOver(OsmDataLayer layer) {
        File file = layer.getAssociatedFile();
        if (file == null) {
            return;
        }
        DataSet ds = layer.getDataSet();
        List<OsmCacheDb.CachedRouteRow> rows;
        ds.getReadLock().lock();
        try {
            rows = editedRoutes(ds);
        } finally {
            ds.getReadLock().unlock();
        }
        String path = file.getAbsolutePath();
        String previous;
        synchronized (LOCK) {
            previous = LAST_FILE.put(layer, path);
        }
        Instant now = Instant.now();
        OsmCacheUpdater.submit(() -> {
            if (previous != null && !previous.equals(path)) {
                OsmCacheDb.storeSavedRoutes(previous, now, List.of());
            }
            OsmCacheDb.storeSavedRoutes(path, now, rows);
            if (!rows.isEmpty()) {
                OsmCacheStatus.set(org.openstreetmap.josm.tools.I18n.trn(
                    "OSM cache: kept {0} edited route that is not uploaded, as saved in {1}.",
                    "OSM cache: kept {0} edited routes that are not uploaded, as saved in {1}.",
                    rows.size(), rows.size(), file.getName()));
            }
        });
    }

    /** After an upload from the layer of {@code ds}: what was uploaded no longer counts as saved edits. */
    static void uploaded(DataSet ds) {
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            if (layer.getDataSet() == ds) {
                takeOver(layer);
            }
        }
    }

    /**
     * Returns the route relations of a data set that are new or modified, as cache rows: their tags, route_master
     * and stop members as they are now. Call under the read lock.
     */
    static List<OsmCacheDb.CachedRouteRow> editedRoutes(DataSet ds) {
        List<OsmCacheDb.CachedRouteRow> out = new ArrayList<>();
        for (Relation r : ds.getRelations()) {
            if (r.isDeleted() || r.isIncomplete() || !(r.isNew() || r.isModified())
                || OsmCacheDb.kindOf(r) != OsmCacheDb.Kind.ROUTE
                || OsmCacheDb.isCacheDateMarker(r.get(OsmCacheDb.MARKER_KEY))) {
                continue;
            }
            Relation master = r.getReferrers().stream().filter(Relation.class::isInstance).map(Relation.class::cast)
                .filter(p -> !p.isDeleted() && "route_master".equals(p.get("type"))).findFirst().orElse(null);
            Map<String, String> tags = r.getKeys();
            out.add(new OsmCacheDb.CachedRouteRow(r.getUniqueId(), r.isNew() ? 0 : r.getVersion(), tags.get("name"),
                tags.get("ref"), tags.get("route"), tags.get("from"), tags.get("to"), tags.get("operator"),
                tags.get("network"), tags.get("gtfs:route_id"), tags.get("gtfs:shape_id"), tags, Instant.now(),
                master == null ? null : master.getUniqueId(), master == null ? Map.of() : master.getKeys(),
                stopMembers(r), null));
        }
        return out;
    }

    /**
     * The stop members as {@code v_osm_route_stop_members} has them: those with a platform role if there are any,
     * else those with a stop role, numbered from 1.
     */
    static List<OsmCacheDb.CachedRouteStopMember> stopMembers(Relation r) {
        boolean platforms = r.getMembers().stream().anyMatch(m -> m.getRole().startsWith("platform"));
        String prefix = platforms ? "platform" : "stop";
        List<OsmCacheDb.CachedRouteStopMember> out = new ArrayList<>();
        for (RelationMember m : r.getMembers()) {
            if (!m.getRole().startsWith(prefix)) {
                continue;
            }
            OsmPrimitive p = m.getMember();
            double lat = Double.NaN;
            double lon = Double.NaN;
            if (p instanceof Node n && n.isLatLonKnown()) {
                lat = n.lat();
                lon = n.lon();
            } else if (!(p instanceof Node) && p.getBBox() != null && p.getBBox().isValid()) {
                lat = p.getBBox().getCenter().lat();
                lon = p.getBBox().getCenter().lon();
            }
            out.add(new OsmCacheDb.CachedRouteStopMember(out.size() + 1, OsmCacheDb.typeCode(p), p.getUniqueId(),
                m.getRole(), p.get("name"), lat, lon, p.getKeys()));
        }
        return out;
    }

    /**
     * Puts the saved routes that touch {@code bbox} in place of their server copies, and adds the new ones. A saved
     * route is left out once the server has a newer version than the one it was edited from, and so are the routes
     * of a file that no longer exists. If several files have a route, the one saved last counts.
     *
     * @param server the cached server copies in {@code bbox}
     * @param saved all saved routes ({@link OsmCacheDb#loadSavedRoutes})
     * @return the routes in {@code bbox}, the saved ones with {@link OsmCacheDb.CachedRouteRow#savedIn} set
     */
    public static List<OsmCacheDb.CachedRouteRow> overlay(List<OsmCacheDb.CachedRouteRow> server, List<Saved> saved,
        OsmCacheDb.BBox bbox) {
        // existing routes by id, the last save first; new routes by file and id: two files can use the same ids
        Map<Long, Saved> edited = new HashMap<>();
        Map<String, Saved> created = new LinkedHashMap<>();
        Map<String, Boolean> exists = new HashMap<>();
        for (Saved s : saved) {
            if (!exists.computeIfAbsent(s.file(), f -> new File(f).exists()) || !touches(s.row(), bbox)) {
                continue;
            }
            if (s.row().osmId() > 0) {
                edited.merge(s.row().osmId(), s, (a, b) -> b.savedAt().isAfter(a.savedAt()) ? b : a);
            } else {
                created.put(s.file() + "\n" + s.row().osmId(), s);
            }
        }
        if (edited.isEmpty() && created.isEmpty()) {
            return server;
        }
        Map<Long, OsmCacheDb.CachedRouteRow> out = new LinkedHashMap<>();
        for (OsmCacheDb.CachedRouteRow row : server) {
            out.put(row.osmId(), row);
        }
        for (Saved s : edited.values()) {
            OsmCacheDb.CachedRouteRow known = out.get(s.row().osmId());
            if (known != null && known.version() > s.row().version()) {
                // the server moved on: uploaded since, or changed by someone else
                continue;
            }
            out.put(s.row().osmId(), s.row().withSavedIn(s.file(), s.savedAt()));
        }
        long lowest = out.keySet().stream().mapToLong(Long::longValue).min().orElse(0);
        for (Saved s : created.values()) {
            long id = s.row().osmId();
            if (out.containsKey(id)) {
                // the same id in another file: the analysis needs one id per route
                lowest = Math.min(lowest, id) - 1;
                id = lowest;
            }
            lowest = Math.min(lowest, id);
            out.put(id, s.row().withId(id).withSavedIn(s.file(), s.savedAt()));
        }
        return new ArrayList<>(out.values());
    }

    private static boolean touches(OsmCacheDb.CachedRouteRow row, OsmCacheDb.BBox bbox) {
        if (bbox == null) {
            return true;
        }
        for (OsmCacheDb.CachedRouteStopMember m : row.stopMembers()) {
            if (!Double.isNaN(m.lat()) && m.lat() >= bbox.minLat() && m.lat() <= bbox.maxLat()
                && m.lon() >= bbox.minLon() && m.lon() <= bbox.maxLon()) {
                return true;
            }
        }
        return false;
    }
}
