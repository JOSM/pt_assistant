// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;

/**
 * Downloads what is around stops and can be in a stop_area with them: other stops, shelters, benches and waste
 * baskets, the roads in between, and the stop_area relations that exist.
 */
public final class StopSurroundingsFetcher {

    private StopSurroundingsFetcher() {
    }

    /**
     * Downloads what is around the stops.
     *
     * @param stops the stops
     * @param stopMetres how far to look for other stops
     * @param furnitureMetres how far from a stop to look for the other things
     * @return the data
     * @throws IOException if it cannot be downloaded
     */
    public static DataSet fetch(Collection<? extends OsmPrimitive> stops, double stopMetres, double furnitureMetres)
            throws IOException {
        try {
            OsmCacheUpdater.OverpassResult result = OsmCacheUpdater.runOverpass(query(stops, stopMetres, furnitureMetres));
            if (result.error() != null) {
                throw new IOException(result.error());
            }
            return result.dataSet();
        } catch (IllegalDataException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    static String query(Collection<? extends OsmPrimitive> stops, double stopMetres, double furnitureMetres) {
        StringBuilder q = new StringBuilder("[out:xml][timeout:90];\n(\n");
        String nodes = ids(stops.stream().filter(p -> !p.isNew() && p instanceof Node).toList());
        String ways = ids(stops.stream().filter(p -> !p.isNew() && p instanceof Way).toList());
        if (!nodes.isEmpty()) {
            q.append("  node(id:").append(nodes).append(");\n");
        }
        if (!ways.isEmpty()) {
            q.append("  way(id:").append(ways).append(");\n");
        }
        // stops that are not uploaded yet, or multipolygons: around where they are
        for (OsmPrimitive p : stops) {
            LatLon at = GeometryUtils.primitiveCenter(p);
            if (at != null && (p.isNew() || (!(p instanceof Node) && !(p instanceof Way)))) {
                String around = String.format(Locale.ROOT, "(around:%.0f,%.7f,%.7f)", stopMetres, at.lat(), at.lon());
                q.append("  nwr").append(around).append("[public_transport~\"^(platform|stop_position)$\"];\n")
                    .append("  node").append(around).append("[highway=bus_stop];\n");
            }
        }
        return q.append(String.format(Locale.ROOT, """
            )->.seeds;
            (
              .seeds;
              nwr(around.seeds:%1$.0f)[public_transport~"^(platform|stop_position)$"];
              node(around.seeds:%1$.0f)[highway=bus_stop];
            )->.stops;
            (
              .stops;
              nwr(around.stops:%2$.0f)[amenity~"^(shelter|bench|waste_basket)$"];
            )->.things;
            (
              rel(bn.things)[public_transport=stop_area];
              rel(bw.things)[public_transport=stop_area];
              rel(br.things)[public_transport=stop_area];
            )->.areas;
            rel(br.areas)[public_transport=stop_area_group]->.groups;
            way(around.stops:%2$.0f)[~"^(highway|railway)$"~"."]->.roads;
            (.things; .areas; .groups; .roads;)->.all;
            way.all->.ways;
            (.all; node(w.ways););
            out meta;
            """, stopMetres, furnitureMetres)).toString();
    }

    private static String ids(List<? extends OsmPrimitive> primitives) {
        return primitives.stream().map(p -> String.valueOf(p.getUniqueId())).collect(Collectors.joining(","));
    }
}
