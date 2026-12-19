// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.lang.ref.WeakReference;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.openstreetmap.josm.actions.upload.UploadHook;
import org.openstreetmap.josm.data.APIDataSet;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Brings the cache in line with the mapper's own uploads, at once: what was uploaded is stored in its new version,
 * and what was deleted is taken out. The objects are noted before the upload, because the deleted ones are gone
 * from the data set after it, and applied at the data set's change that ends the upload, so that this also works
 * when the layer is closed right after.
 */
final class UploadWatch implements UploadHook {

    /** What an upload that was started is going to change. */
    private record Pending(WeakReference<DataSet> dataSet, List<OsmPrimitive> changed,
        List<OsmCacheDb.ObjRef> deleted, List<OsmPrimitive> deletedPrimitives) {
    }

    private static Pending pending;

    @Override
    public boolean checkUpload(APIDataSet apiDataSet) {
        note(apiDataSet.getPrimitivesToAdd(), apiDataSet.getPrimitivesToUpdate(), apiDataSet.getPrimitivesToDelete());
        return true;
    }

    /** Notes what an upload is about to send. */
    static synchronized void note(List<OsmPrimitive> added, List<OsmPrimitive> updated, List<OsmPrimitive> deleted) {
        List<OsmPrimitive> changed = new ArrayList<>(added);
        changed.addAll(updated);
        DataSet ds = null;
        for (OsmPrimitive p : changed) {
            ds = ds == null ? p.getDataSet() : ds;
        }
        List<OsmCacheDb.ObjRef> gone = new ArrayList<>();
        List<OsmPrimitive> gonePrimitives = new ArrayList<>();
        for (OsmPrimitive p : deleted) {
            ds = ds == null ? p.getDataSet() : ds;
            if (!p.isNew()) {
                gone.add(new OsmCacheDb.ObjRef(p instanceof Node ? "n" : p instanceof Way ? "w" : "r", p.getId()));
                gonePrimitives.add(p);
            }
        }
        pending = ds == null ? null : new Pending(new WeakReference<>(ds), changed, gone, gonePrimitives);
    }

    /**
     * Call when {@code ds} changed as a whole, as it does at the end of an upload. If the upload that was noted for
     * it went through, the cache is updated (on the cache thread).
     *
     * @return whether an upload was found to have gone through
     */
    static synchronized boolean dataSetChanged(DataSet ds) {
        if (pending == null || pending.dataSet().get() != ds) {
            return false;
        }
        List<OsmCacheDb.Snapshot> snaps = new ArrayList<>();
        for (OsmPrimitive p : pending.changed()) {
            if (p.getDataSet() == ds && OsmCacheDb.isServerState(p) && OsmCacheDb.isRelevant(p)) {
                snaps.add(OsmCacheDb.snapshot(p));
            }
        }
        List<OsmCacheDb.ObjRef> gone = new ArrayList<>();
        for (int i = 0; i < pending.deleted().size(); i++) {
            // after an upload the deleted objects are no longer in the data set
            if (pending.deletedPrimitives().get(i).getDataSet() != ds) {
                gone.add(pending.deleted().get(i));
            }
        }
        if (snaps.isEmpty() && gone.isEmpty()) {
            // not uploaded (yet): the upload may still be under way, or was cancelled
            return false;
        }
        pending = null;
        OsmCacheUpdater.submit(() -> {
            OsmCacheDb.ingestSnapshots(snaps, Instant.now(), true);
            int removed = OsmCacheDb.removeRefs(gone);
            OsmCacheStatus.set(tr("OSM cache: took over your upload: {0} object stored in their new version, {1}",
            "OSM cache: took over your upload: {0} objects stored in their new version, {1}",
            snaps.size(), snaps.size(),
            trn("{0} deleted one removed.", "{0} deleted ones removed.", removed, removed)));
        });
        return true;
    }
}
