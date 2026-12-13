// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.spi.preferences.Config;

/** Which selected relations are downloaded before they open in a PT editor. */
class MemberLoaderTest {

    private final DataSet ds = new DataSet();

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        Config.setUrlsProvider(JosmUrls.getInstance());
    }

    private Relation route(long id, boolean complete) {
        Relation r = new Relation(id, 1);
        r.put("type", "route");
        r.put("route", "bus");
        ds.addPrimitive(r);
        Way w = complete ? new Way(id * 10, 1) : new Way(id * 10);
        if (complete) {
            Node a = new Node(id * 100, 1);
            a.setCoor(new LatLon(51, 4));
            Node b = new Node(id * 100 + 1, 1);
            b.setCoor(new LatLon(51, 4.001));
            ds.addPrimitive(a);
            ds.addPrimitive(b);
            w.setNodes(List.of(a, b));
        }
        ds.addPrimitive(w);
        r.addMember(new RelationMember("", w));
        return r;
    }

    @Test
    void routesLackingMembersAreDownloaded() {
        Relation complete = route(1, true);
        Relation empty = route(2, false);
        assertEquals(List.of(empty), MemberLoader.toDownload(List.of(complete, empty)));
    }

    @Test
    void aRouteMastersEmptyRoutesAreDownloaded() {
        Relation complete = route(1, true);
        Relation notLoaded = new Relation(3); // only its id is known: an empty relation
        ds.addPrimitive(notLoaded);
        Relation master = new Relation(4, 1);
        master.put("type", "route_master");
        master.addMember(new RelationMember("", complete));
        master.addMember(new RelationMember("", notLoaded));
        ds.addPrimitive(master);
        assertEquals(List.of(master, notLoaded), MemberLoader.toDownload(List.of(master)));
    }

    @Test
    void newRelationsAreNotOnTheServer() {
        Relation fresh = new Relation();
        fresh.put("type", "route");
        ds.addPrimitive(fresh);
        Way incomplete = new Way(99);
        ds.addPrimitive(incomplete);
        fresh.addMember(new RelationMember("", incomplete));
        assertEquals(List.of(), MemberLoader.toDownload(List.of(fresh)));
    }

    @Test
    void withNothingMissingTheNextStepRunsAtOnce() {
        Relation complete = route(1, true);
        Relation fresh = new Relation();
        ds.addPrimitive(fresh);
        AtomicBoolean ran = new AtomicBoolean();
        assertEquals(0, MemberLoader.download(List.of(complete, fresh), () -> ran.set(true)));
        assertTrue(ran.get());
    }
}
