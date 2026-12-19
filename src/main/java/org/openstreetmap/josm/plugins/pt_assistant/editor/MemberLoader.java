// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.actions.relation.AbstractRelationAction;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.IRelation;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.io.DownloadPrimitivesTask;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Opens relations in the PT editors after downloading what they lack: the members of a route, and for a route_master
 * its routes with their members. Relations that are complete open at once.
 */
public final class MemberLoader {

    /** More windows than this are not opened at once. */
    static final int MAX_WINDOWS = 10;

    private MemberLoader() {
        // static only
    }

    /**
     * @return the relations to download, each with all its members: those of {@code relations} that are incomplete
     * or lack members, and the routes of a route_master that do. New relations are not on the server and are left out.
     */
    public static List<Relation> toDownload(Collection<Relation> relations) {
        Set<Relation> out = new LinkedHashSet<>();
        for (Relation r : relations) {
            if (lacksMembers(r)) {
                out.add(r);
            }
            if (r.hasTag("type", "route_master")) {
                for (RelationMember m : r.getMembers()) {
                    if (m.isRelation() && lacksMembers(m.getRelation())) {
                        out.add(m.getRelation());
                    }
                }
            }
        }
        return new ArrayList<>(out);
    }

    private static boolean lacksMembers(Relation r) {
        return !r.isNew() && !r.isDeleted() && (r.isIncomplete() || r.hasIncompleteMembers());
    }

    /** Opens each relation in its PT editor, downloading what is missing first. */
    public static void open(Collection<Relation> relations) {
        download(relations, () -> openNow(relations));
    }

    /**
     * Downloads what the relations lack (see {@link #toDownload}) into their layer, then runs {@code then} on the
     * EDT. When nothing is missing, or it cannot be downloaded, {@code then} runs at once.
     *
     * @return the number of relations being downloaded
     */
    public static int download(Collection<Relation> relations, Runnable then) {
        List<Relation> missing = toDownload(relations);
        if (missing.isEmpty()) {
            then.run();
            return 0;
        }
        DataSet ds = missing.get(0).getDataSet();
        OsmDataLayer layer = MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class).stream()
            .filter(l -> l.getDataSet() == ds).findFirst().orElse(null);
        if (layer == null || ds.isLocked()) {
            then.run();
            return 0;
        }
        List<PrimitiveId> ids = missing.stream().filter(r -> r.getDataSet() == ds)
            .map(r -> (PrimitiveId) r.getPrimitiveId()).toList();
        // the worker runs one task after the other: go on once the download is done
        MainApplication.worker.submit(new DownloadPrimitivesTask(layer, ids, true));
        MainApplication.worker.submit(() -> GuiHelper.runInEDT(then));
        return ids.size();
    }

    private static void openNow(Collection<Relation> relations) {
        int opened = 0;
        int skipped = 0;
        for (Relation r : relations) {
            if (r.isDeleted() || r.getDataSet() == null) {
                continue;
            }
            boolean master = r.hasTag("type", "route_master");
            if (!master && !RouteUtils.isPTRoute(r)) {
                continue;
            }
            if (opened == MAX_WINDOWS) {
                skipped++;
                continue;
            }
            if (master) {
                LineDiagramDialog.open(r);
            } else {
                PtRouteEditorDialog.open(r);
            }
            opened++;
        }
        if (skipped > 0) {
            new Notification(trn("Opened {0} PT editor; {1}", "Opened {0} PT editors; {1}", opened, opened,
                trn("{0} more relation was not opened.", "{0} more relations were not opened.", skipped, skipped)))
                .show();
        } else if (opened == 0 && !relations.isEmpty()) {
            new Notification(tr("No public transport route or route_master among the selected relations.")).show();
        }
    }

    /** "Open in PT editor" for the relations selected in the relation list. */
    public static final class OpenSelectedAction extends AbstractRelationAction {
        private static final long serialVersionUID = 1L;

        public OpenSelectedAction() {
            putValue(NAME, tr("Open in PT editor"));
            putValue(SHORT_DESCRIPTION, tr("Open the selected routes in the PT route editor (route_masters as line "
                + "diagram), downloading their members first where they are missing"));
            new ImageProvider("dialogs", "relationlist").getResource().attachImageIcon(this, true);
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(relations.stream().anyMatch(r -> r instanceof Relation));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            List<Relation> selected = new ArrayList<>();
            for (IRelation<?> r : relations) {
                if (r instanceof Relation rel) {
                    selected.add(rel);
                }
            }
            open(selected);
        }
    }
}
