// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.history.History;
import org.openstreetmap.josm.data.osm.history.HistoryDataSet;
import org.openstreetmap.josm.data.osm.history.HistoryNode;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.io.OsmHistoryReader;
import org.openstreetmap.josm.io.OsmServerHistoryReader;
import org.openstreetmap.josm.io.OsmServerReader;
import org.openstreetmap.josm.io.OsmTransferException;
import org.xml.sax.SAXException;

/** Gets old versions from the OSM server. */
public final class OsmServerHistory implements RouteHistory.Source {
    /** How many nodes are asked for at once: their ids have to fit in an address. */
    private static final int NODES_AT_ONCE = 200;

    @Override
    public History history(OsmPrimitiveType type, long id) throws OsmTransferException {
        HistoryDataSet found = new OsmServerHistoryReader(type, id).parseHistory(NullProgressMonitor.INSTANCE);
        return found == null ? null : found.getHistory(id, type);
    }

    @Override
    public Map<Long, LatLon> nodes(Collection<Long> ids) throws OsmTransferException {
        Map<Long, LatLon> places = new HashMap<>();
        List<String> deleted = new ArrayList<>();
        for (HistoryNode node : read(ids.stream().map(String::valueOf).toList())) {
            if (node.getCoords() != null) {
                places.put(node.getId(), node.getCoords());
            } else if (node.getVersion() > 1) {
                // a deleted node has no place, but the version before it has
                deleted.add(node.getId() + "v" + (node.getVersion() - 1));
            }
        }
        for (HistoryNode node : read(deleted)) {
            if (node.getCoords() != null) {
                places.put(node.getId(), node.getCoords());
            }
        }
        return places;
    }

    private static List<HistoryNode> read(List<String> ids) throws OsmTransferException {
        List<HistoryNode> nodes = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += NODES_AT_ONCE) {
            List<String> some = ids.subList(i, Math.min(ids.size(), i + NODES_AT_ONCE));
            HistoryDataSet found = new NodesReader(some).parse();
            for (String id : found == null ? List.<String>of() : some) {
                History history = found.getHistory(Long.parseLong(id.replaceFirst("v.*", "")), OsmPrimitiveType.NODE);
                if (history != null && history.getLatest() instanceof HistoryNode node) {
                    nodes.add(node);
                }
            }
        }
        return nodes;
    }

    /** Reads many nodes at once, also deleted ones and old versions. */
    private static final class NodesReader extends OsmServerReader {
        private final List<String> ids;

        NodesReader(List<String> ids) {
            this.ids = ids;
        }

        HistoryDataSet parse() throws OsmTransferException {
            try (InputStream in = getInputStream("nodes?nodes=" + ids.stream().collect(Collectors.joining(",")),
                    NullProgressMonitor.INSTANCE)) {
                return in == null ? null : new OsmHistoryReader(in).parse(NullProgressMonitor.INSTANCE);
            } catch (IOException | SAXException e) {
                throw new OsmTransferException(e);
            }
        }

        @Override
        public DataSet parseOsm(ProgressMonitor progressMonitor) {
            throw new UnsupportedOperationException();
        }
    }
}
