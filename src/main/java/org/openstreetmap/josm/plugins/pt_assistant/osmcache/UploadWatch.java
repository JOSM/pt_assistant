// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.lang.ref.WeakReference;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.actions.upload.UploadHook;
import org.openstreetmap.josm.data.APIDataSet;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Brings the cache in line with the mapper's own uploads, at once: what was uploaded is stored in its new version,
 * and what was deleted is taken out. The objects are noted before the upload, because the deleted ones are gone
 * from the data set after it, and applied at the data set's change that ends the upload, so that this also works
 * when the layer is closed right after. The ways next to the stops are found again where ways or stop positions were
 * uploaded: after a split at a stop, vehicles arrive there on one way and depart on another.
 */
final class UploadWatch implements UploadHook {

    /** What an upload that was started is going to change (weakly referencing primitives so cancelled uploads do not retain DataSet). */
    private record Pending(WeakReference<DataSet> dataSet, List<WeakReference<OsmPrimitive>> changed,
        List<OsmCacheDb.ObjRef> deleted) {
    }

    private static Pending pending;

    @Override
    public boolean checkUpload(APIDataSet apiDataSet) {
        note(apiDataSet.getPrimitivesToAdd(), apiDataSet.getPrimitivesToUpdate(), apiDataSet.getPrimitivesToDelete());
        return true;
    }

    /** Notes what an upload is about to send. */
    static synchronized void note(List<OsmPrimitive> added, List<OsmPrimitive> updated, List<OsmPrimitive> deleted) {
        List<WeakReference<OsmPrimitive>> changed = new ArrayList<>(added.size() + updated.size());
        DataSet ds = null;
        for (OsmPrimitive p : added) {
            ds = ds == null ? p.getDataSet() : ds;
            changed.add(new WeakReference<>(p));
        }
        for (OsmPrimitive p : updated) {
            ds = ds == null ? p.getDataSet() : ds;
            changed.add(new WeakReference<>(p));
        }
        List<OsmCacheDb.ObjRef> gone = new ArrayList<>();
        for (OsmPrimitive p : deleted) {
            ds = ds == null ? p.getDataSet() : ds;
            if (!p.isNew()) {
                gone.add(new OsmCacheDb.ObjRef(OsmCacheDb.typeCode(p), p.getId()));
            }
        }
        pending = ds == null ? null : new Pending(new WeakReference<>(ds), changed, gone);
    }

    /**
     * Call when {@code ds} changed as a whole, as it does at the end of an upload. If the upload that was noted for
     * it went through, the cache is updated (on the cache thread).
     *
     * @return whether an upload was found to have gone through
     */
    static synchronized boolean dataSetChanged(DataSet ds) {
        if (pending == null) {
            return false;
        }
        DataSet pendingDs = pending.dataSet().get();
        if (pendingDs == null) {
            pending = null;
            return false;
        }
        if (pendingDs != ds) {
            return false;
        }
        List<OsmCacheDb.Snapshot> snaps = new ArrayList<>();
        for (WeakReference<OsmPrimitive> ref : pending.changed()) {
            OsmPrimitive p = ref.get();
            if (p != null && p.getDataSet() == ds && OsmCacheDb.isServerState(p) && OsmCacheDb.isRelevant(p)) {
                snaps.add(OsmCacheDb.snapshot(p));
            }
        }
        List<OsmPrimitive> moved = new ArrayList<>();
        for (WeakReference<OsmPrimitive> ref : pending.changed()) {
            OsmPrimitive p = ref.get();
            if (p != null && p.getDataSet() == ds && OsmCacheDb.isServerState(p)
                && (p instanceof Way || StopAdjacency.isStopPosition(p))) {
                moved.add(p);
            }
        }
        List<OsmCacheDb.ObjRef> gone = new ArrayList<>();
        for (OsmCacheDb.ObjRef ref : pending.deleted()) {
            // after an upload the deleted objects are no longer in the data set
            OsmPrimitive p = ds.getPrimitiveById(ref.id(), OsmCacheDb.primitiveType(ref.type()));
            if (p == null || p.getDataSet() != ds) {
                gone.add(ref);
            }
        }
        if (snaps.isEmpty() && gone.isEmpty() && moved.isEmpty()) {
            // not uploaded (yet): the upload may still be under way, or was cancelled
            return false;
        }
        pending = null;
        List<StopAdjacency.Result> adjacency = StopAdjacency.of(StopAdjacency.stopsNear(ds, moved));
        // the layer may lack roads next to a stop that the cache knows, unless the area was downloaded
        Set<Long> loaded = new HashSet<>();
        Set<OsmPrimitive> complete = new HashSet<>();
        if (!adjacency.isEmpty()) {
            ds.getWays().stream().filter(w -> !w.isIncomplete()).forEach(w -> loaded.add(w.getUniqueId()));
            List<Bounds> areas = ds.getDataSourceBounds();
            adjacency.stream().map(StopAdjacency.Result::stop).filter(stop -> areas.stream()
                .anyMatch(area -> area.toBBox().bounds(stop.getBBox()))).forEach(complete::add);
        }
        // on a thread of its own: it must not wait for a download or another long job on the cache thread
        OsmCacheUpdater.submitUpload(() -> {
            OsmCacheDb.ingestSnapshots(snaps, Instant.now(), true);
            int removed = OsmCacheDb.removeRefs(gone);
            OsmCacheDb.updateStopAdjacency(adjacency, complete, loaded);
            OsmCacheStatus.set(trn("OSM cache: took over your upload, {0} object stored in its new version.",
                "OSM cache: took over your upload, {0} objects stored in their new version.",
                snaps.size(), snaps.size())
                + " " + trn("{0} deleted object was removed from the cache.",
                    "{0} deleted objects were removed from the cache.", removed, removed));
        });
        return true;
    }
}
