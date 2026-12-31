// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.plugins.pt_assistant.utils.OverpassServer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.Logging;

/**
 * Downloads all OSM PT {@code route} relations within a bounding box, with their parent {@code route_master}
 * relations and their stops, from Overpass in one query and stores them in {@link OsmCacheDb}. Always invoke only
 * after explicit user permission.
 */
public final class OsmRouteBboxFetcher {

    /** Server-side time limit of the query in seconds. */
    static final int QUERY_TIMEOUT_SECONDS = 300;

    /** Result of a bbox route download. */
    public record FetchResult(int routesIngested, int ghostsRemoved, boolean complete, boolean cancelled,
        String error) {
    }

    private OsmRouteBboxFetcher() {
    }

    /**
     * Builds an Overpass QL query fetching all PT {@code route} relations touching {@code bbox}, their parent
     * {@code route_master} relations, and their stops: the member nodes, and the platform ways with their nodes. The
     * road ways are not fetched. The stops are needed because the routes are matched by their stops, and an empty
     * cache has none.
     * <p>
     * The box applies to the route selector only: a global {@code [bbox]} would also apply to the {@code route_master}
     * query, and a master, having only relation members, is never inside a box. The box is rounded outwards to 6
     * decimals so that it covers all of {@code bbox}.
     */
    public static String buildRoutesBboxQuery(OsmCacheDb.BBox bbox) {
        return String.format(Locale.ROOT, """
            [out:xml][timeout:%d];
            rel["type"="route"]\
            ["route"~"^(%s)$"]\
            (%.6f,%.6f,%.6f,%.6f)->.routes;
            rel(br.routes)["type"="route_master"]->.masters;
            node(r.routes)->.stopNodes;
            way(r.routes)[~"^(public_transport|highway|railway)$"~"^platform$"]->.platforms;
            node(w.platforms)->.platformNodes;
            (.routes; .masters; .stopNodes; .platforms; .platformNodes;);
            out meta qt;
            """,
            QUERY_TIMEOUT_SECONDS, OsmCacheUpdater.PT_MODES,
            down(bbox.minLat()), down(bbox.minLon()), up(bbox.maxLat()), up(bbox.maxLon()));
    }

    private static double down(double deg) {
        return BigDecimal.valueOf(deg).setScale(6, RoundingMode.FLOOR).doubleValue();
    }

    private static double up(double deg) {
        return BigDecimal.valueOf(deg).setScale(6, RoundingMode.CEILING).doubleValue();
    }

    /**
     * Blocking; run on the cache background thread. Downloads all PT routes in {@code bbox} from Overpass, ingests
     * them into {@link OsmCacheDb}, reconciles removed routes inside {@code bbox}, and records the snapshot timestamp.
     */
    public static FetchResult downloadAndCache(OsmCacheDb.BBox bbox, AtomicBoolean cancelled,
        Consumer<String> progress) throws SQLException {
        if (cancelled != null && cancelled.get()) {
            return new FetchResult(0, 0, false, true, null);
        }
        report(tr("Downloading routes from Overpass ({0})…", OverpassServer.name()), progress);
        String query = buildRoutesBboxQuery(bbox);
        Logging.debug(query);
        Set<OsmCacheDb.ObjRef> presentRoutes = new LinkedHashSet<>();
        int ingestedRoutes;
        // what the cache stores from here on (an upload, say) may be missing from the answer without being gone
        Instant storedBefore = Instant.now().minus(OsmCacheDb.OVERPASS_LAG);
        try {
            OsmCacheUpdater.OverpassResult result = OsmCacheUpdater.runOverpass(query);
            DataSet ds = result.dataSet();
            ingestedRoutes = OsmCacheDb.ingest(ds.allPrimitives()).routes();
            if (result.error() != null) {
                return failed(result.error(), ingestedRoutes, progress);
            }
            for (OsmPrimitive p : ds.allNonDeletedPrimitives()) {
                if (p instanceof Relation r && !r.isNew() && "route".equals(r.get("type"))) {
                    presentRoutes.add(new OsmCacheDb.ObjRef("r", r.getUniqueId()));
                }
            }
        } catch (IOException | IllegalDataException e) {
            Logging.warn(e);
            return failed(e.getMessage(), 0, progress);
        }

        int ghostsRemoved = OsmCacheDb.reconcileRoutesInBbox(bbox, presentRoutes, storedBefore,
            Set.copyOf(RouteUtils.PT_MODES));
        OsmCacheDb.recordRouteBboxFetch(bbox, presentRoutes.size());
        String doneMsg = trn("OSM cache: downloaded {0} route for the bbox.",
            "OSM cache: downloaded {0} routes for the bbox.", presentRoutes.size(), presentRoutes.size());
        if (ghostsRemoved > 0) {
            doneMsg += " " + trn("{0} route that is gone from OSM was removed from the cache.",
                "{0} routes that are gone from OSM were removed from the cache.", ghostsRemoved, ghostsRemoved);
        }
        report(doneMsg, progress);
        return new FetchResult(ingestedRoutes, ghostsRemoved, true, false, null);
    }

    private static FetchResult failed(String error, int ingested, Consumer<String> progress) {
        report(tr("OSM cache: route download incomplete ({0}).", error), progress);
        return new FetchResult(ingested, 0, false, false, error);
    }

    private static void report(String msg, Consumer<String> progress) {
        OsmCacheStatus.set(msg);
        if (progress != null) {
            progress.accept(msg);
        }
    }
}
