// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonBuilderFactory;
import jakarta.json.JsonReaderFactory;
import jakarta.json.JsonWriterFactory;
import jakarta.json.stream.JsonGenerator;

/**
 * JSON factories, created once. Every {@code Json.createReader}, {@code Json.createObjectBuilder} and the like looks
 * the JSON provider up again, which reads the service files of every jar on the class path. Called once for each
 * of thousands of objects (the tags of the cached stops, the points of a shape) that takes minutes.
 */
public final class JsonFactories {

    /** Creates JSON readers. */
    public static final JsonReaderFactory READER = Json.createReaderFactory(Map.of());
    /** Creates JSON object and array builders. */
    public static final JsonBuilderFactory BUILDER = Json.createBuilderFactory(Map.of());

    /** Creates writers of indented JSON. */
    public static final JsonWriterFactory PRETTY_WRITER = Json.createWriterFactory(Map.of(JsonGenerator.PRETTY_PRINTING, true));

    private JsonFactories() {
    }
}
