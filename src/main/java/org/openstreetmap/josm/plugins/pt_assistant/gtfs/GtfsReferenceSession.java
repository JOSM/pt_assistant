// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.JCheckBox;

import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonException;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;

import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.io.session.SessionLayerExporter;
import org.openstreetmap.josm.io.session.SessionLayerImporter;
import org.openstreetmap.josm.io.session.SessionReader;
import org.openstreetmap.josm.io.session.SessionWriter;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;
import org.openstreetmap.josm.plugins.pt_assistant.utils.JsonFactories;
import org.w3c.dom.Element;

/** JOSM session support for a self-contained GTFS reference. */
public final class GtfsReferenceSession {
    private static final String TYPE = "pt-assistant-gtfs";
    private static final String VERSION = "1";

    private GtfsReferenceSession() {
    }

    public static void register() {
        SessionWriter.registerSessionLayerExporter(GtfsReferenceLayer.class, Exporter.class);
        SessionReader.registerSessionLayerImporter(TYPE, Importer.class);
    }

    private static String zipPath(int layerIndex) {
        return "layers/" + layerIndex + "/pt-assistant-gtfs.json";
    }

    public static final class Exporter implements SessionLayerExporter {
        private final GtfsReferenceLayer layer;
        private JCheckBox include;

        public Exporter(GtfsReferenceLayer layer) {
            this.layer = layer;
        }

        @Override
        public Collection<Layer> getDependencies() {
            return List.of();
        }

        @Override
        public Component getExportPanel() {
            if (include == null) {
                include = new JCheckBox(layer.getName(), true);
                include.putClientProperty("html.disable", true);
                include.setToolTipText(tr("Include the saved GTFS data in the session archive."));
            }
            return include;
        }

        @Override
        public boolean shallExport() {
            return include == null || include.isSelected();
        }

        @Override
        public boolean requiresZip() {
            return true;
        }

        @Override
        public Element export(SessionWriter.ExportSupport support) throws IOException {
            Element element = support.createElement("layer");
            element.setAttribute("type", TYPE);
            element.setAttribute("version", VERSION);
            element.setAttribute("showStopNames", Boolean.toString(layer.isShowingStopNames()));
            element.setAttribute("showStopOrder", Boolean.toString(layer.isShowingStopOrder()));
            OutputStream out = support.getOutputStreamZip(zipPath(support.getLayerIndex()));
            out.write(encode(layer.snapshot()).toString().getBytes(StandardCharsets.UTF_8));
            // The session writer owns the archive stream.
            out.flush();
            return element;
        }
    }

    public static final class Importer implements SessionLayerImporter {
        @Override
        public Layer load(Element element, SessionReader.ImportSupport support, ProgressMonitor monitor)
                throws IOException, IllegalDataException {
            if (!support.isZip() || !VERSION.equals(element.getAttribute("version"))) {
                throw new IllegalDataException(tr("Unsupported GTFS reference layer format."));
            }
            try (InputStream in = support.getInputStream(zipPath(support.getLayerIndex()));
                    JsonReader reader = JsonFactories.READER.createReader(in)) {
                GtfsReferenceLayer layer = new GtfsReferenceLayer(decode(reader.readObject()));
                layer.setShowStopNames(Boolean.parseBoolean(element.getAttribute("showStopNames")));
                layer.setShowStopOrder(Boolean.parseBoolean(element.getAttribute("showStopOrder")));
                return layer;
            } catch (JsonException | ClassCastException | NullPointerException | IllegalArgumentException
                    | IndexOutOfBoundsException | ArithmeticException e) {
                throw new IllegalDataException(tr("Invalid GTFS reference data."), e);
            }
        }
    }

    private static JsonObject encode(GtfsReferenceSnapshot snapshot) {
        JsonArrayBuilder routes = JsonFactories.BUILDER.createArrayBuilder();
        for (GtfsRoute route : snapshot.line().getRoutes()) {
            routes.add(JsonFactories.BUILDER.createObjectBuilder()
                .add("id", route.getRouteId())
                .add("shortName", route.getShortName())
                .add("longName", route.getLongName())
                .add("type", route.getRouteType())
                .add("color", route.getColor())
                .add("textColor", route.getTextColor())
                .add("agency", route.getAgencyId()));
        }
        GtfsLine line = snapshot.line();
        JsonObjectBuilder lineObject = JsonFactories.BUILDER.createObjectBuilder()
            .add("id", line.getLineId())
            .add("network", line.getNetwork())
            .add("shortName", line.getShortName())
            .add("longName", line.getLongName())
            .add("mode", line.getOsmRouteType())
            .add("routes", routes);

        JsonArrayBuilder stops = JsonFactories.BUILDER.createArrayBuilder();
        for (GtfsStop stop : snapshot.stops().values()) {
            JsonObjectBuilder item = JsonFactories.BUILDER.createObjectBuilder()
                .add("id", stop.getStopId())
                .add("code", stop.getStopCode())
                .add("name", stop.getRawStopName())
                .add("zone", stop.getZoneId());
            if (Double.isFinite(stop.getLat())) {
                item.add("lat", stop.getLat());
            }
            if (Double.isFinite(stop.getLon())) {
                item.add("lon", stop.getLon());
            }
            stops.add(item);
        }

        JsonArrayBuilder entries = JsonFactories.BUILDER.createArrayBuilder();
        for (Entry entry : snapshot.entries()) {
            GtfsVariant variant = entry.variant();
            JsonArrayBuilder shape = JsonFactories.BUILDER.createArrayBuilder();
            for (GtfsShapePoint point : entry.shape()) {
                shape.add(JsonFactories.BUILDER.createArrayBuilder().add(point.getLat()).add(point.getLon()).add(point.getSequence()));
            }
            entries.add(JsonFactories.BUILDER.createObjectBuilder()
                .add("routeId", variant.getRouteId())
                .add("stopIds", strings(variant.getStopIds()))
                .add("tripCount", variant.getTripCount())
                .add("shapeId", variant.getShapeId())
                .add("headsign", variant.getHeadsign())
                .add("tripIds", strings(entry.tripIds()))
                .add("shape", shape)
                .add("service", entry.serviceSummary())
                .add("relationId", entry.relationId()));
        }

        return JsonFactories.BUILDER.createObjectBuilder()
            .add("feedId", snapshot.feedId())
            .add("feedSource", snapshot.feedSource())
            .add("profile", snapshot.profile().toJsonString())
            .add("line", lineObject)
            .add("stops", stops)
            .add("entries", entries)
            .build();
    }

    private static GtfsReferenceSnapshot decode(JsonObject root) throws IOException {
        GtfsOperatorProfile profile = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            root.getString("profile").getBytes(StandardCharsets.UTF_8)));
        JsonObject lineObject = root.getJsonObject("line");
        Map<String, GtfsRoute> routes = new LinkedHashMap<>();
        for (JsonObject item : lineObject.getJsonArray("routes").getValuesAs(JsonObject.class)) {
            GtfsRoute route = new GtfsRoute(item.getString("id"), item.getString("shortName"),
                item.getString("longName"), item.getInt("type"), item.getString("color"), item.getString("textColor"),
                item.getString("agency", ""));
            routes.put(route.getRouteId(), route);
        }
        GtfsLine line = new GtfsLine(lineObject.getString("id"), lineObject.getString("network"),
            lineObject.getString("shortName"), lineObject.getString("longName"), lineObject.getString("mode"),
            List.copyOf(routes.values()));

        Map<String, GtfsStop> stops = new LinkedHashMap<>();
        for (JsonObject item : root.getJsonArray("stops").getValuesAs(JsonObject.class)) {
            GtfsStop stop = new GtfsStop(item.getString("id"), item.getString("code"), item.getString("name"),
                coordinate(item, "lat"), coordinate(item, "lon"), item.getString("zone"));
            stops.put(stop.getStopId(), stop);
        }

        List<Entry> entries = new ArrayList<>();
        for (JsonObject item : root.getJsonArray("entries").getValuesAs(JsonObject.class)) {
            String routeId = item.getString("routeId");
            List<String> tripIds = strings(item.getJsonArray("tripIds"));
            GtfsVariant variant = new GtfsVariant(routeId, strings(item.getJsonArray("stopIds")),
                item.getInt("tripCount"), item.getString("shapeId"), item.getString("headsign"), tripIds);
            List<GtfsShapePoint> shape = new ArrayList<>();
            for (JsonArray point : item.getJsonArray("shape").getValuesAs(JsonArray.class)) {
                shape.add(new GtfsShapePoint(point.getJsonNumber(0).doubleValue(),
                    point.getJsonNumber(1).doubleValue(), point.getJsonNumber(2).intValueExact()));
            }
            entries.add(new Entry(routes.get(routeId), variant, tripIds,
                shape, item.getString("service"), item.getJsonNumber("relationId").longValueExact()));
        }
        return new GtfsReferenceSnapshot(root.getString("feedId"), root.getString("feedSource"),
            profile, line, stops, entries);
    }

    private static double coordinate(JsonObject item, String key) {
        JsonNumber number = item.getJsonNumber(key);
        return number == null ? Double.NaN : number.doubleValue();
    }

    private static JsonArrayBuilder strings(List<String> strings) {
        JsonArrayBuilder array = JsonFactories.BUILDER.createArrayBuilder();
        strings.forEach(array::add);
        return array;
    }

    private static List<String> strings(JsonArray array) {
        return array.getValuesAs(JsonString.class).stream().map(JsonString::getString).toList();
    }
}
