// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Automatically converts GTFS {@code .zip} archives or CSV ({@code *.txt}) folders
 * into ZSTD-compressed Parquet caches inside JOSM's cache directory so subsequent
 * DuckDB queries run at Parquet speed.
 */
public final class GtfsParquetCache {

    private static final String COMPLETE_MARKER = ".complete";

    private GtfsParquetCache() {
    }

    public static Path defaultCacheRoot() {
        return Config.getDirs().getCacheDirectory(true).toPath()
            .resolve("pt_assistant")
            .resolve("gtfs-parquet");
    }

    /**
     * Resolves {@code inputPath} (a Parquet folder, a CSV folder, or a GTFS {@code .zip} file)
     * to a directory containing {@code *.parquet} files, converting and caching on first use.
     */
    public static Path prepareParquetDirectory(Path inputPath, Path cacheRoot) throws IOException, SQLException {
        if (inputPath == null || !Files.exists(inputPath)) {
            throw new IOException("GTFS source does not exist: " + inputPath);
        }

        if (Files.isDirectory(inputPath)) {
            if (Files.isRegularFile(inputPath.resolve("routes.parquet"))
                && Files.isRegularFile(inputPath.resolve("stops.parquet"))) {
                return inputPath;
            }
            return convertCsvDirectoryToParquet(inputPath, cacheRoot);
        }

        String lower = inputPath.getFileName().toString().toLowerCase(Locale.ROOT);
        if (Files.isRegularFile(inputPath) && lower.endsWith(".zip")) {
            return convertZipToParquet(inputPath, cacheRoot);
        }

        throw new IOException("Unsupported GTFS source (expected folder or .zip): " + inputPath);
    }

    private static Path convertCsvDirectoryToParquet(Path csvDir, Path cacheRoot) throws IOException, SQLException {
        List<Path> txtFiles = listTxtFiles(csvDir);
        if (txtFiles.isEmpty()) {
            throw new IOException("No GTFS .parquet or .txt files found in " + csvDir);
        }

        StringBuilder sig = new StringBuilder("csv-dir:").append(csvDir.toAbsolutePath());
        for (Path f : txtFiles) {
            sig.append('|').append(f.getFileName())
                .append(':').append(Files.size(f))
                .append(':').append(Files.getLastModifiedTime(f).toMillis());
        }

        Path targetDir = cacheRoot.resolve(slug(csvDir.getFileName().toString()) + "-" + shortHash(sig.toString()));
        if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
            return targetDir;
        }

        Files.createDirectories(targetDir);
        convertTxtListToParquet(txtFiles, targetDir);
        Files.writeString(targetDir.resolve(COMPLETE_MARKER), sig.toString(), StandardCharsets.UTF_8);
        return targetDir;
    }

    private static Path convertZipToParquet(Path zipFile, Path cacheRoot) throws IOException, SQLException {
        String sig = "zip:" + zipFile.toAbsolutePath()
            + ":" + Files.size(zipFile)
            + ":" + Files.getLastModifiedTime(zipFile).toMillis();
        Path targetDir = cacheRoot.resolve(slug(zipFile.getFileName().toString()) + "-" + shortHash(sig));
        if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
            return targetDir;
        }

        Path stagingDir = Files.createTempDirectory("pt-assistant-gtfs-unzip-");
        try {
            List<Path> extracted = new ArrayList<>();
            try (InputStream fis = Files.newInputStream(zipFile); ZipInputStream zis = new ZipInputStream(fis)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory()) {
                        String name = Path.of(entry.getName()).getFileName().toString();
                        if (name.toLowerCase(Locale.ROOT).endsWith(".txt")) {
                            Path out = stagingDir.resolve(name).normalize();
                            if (out.startsWith(stagingDir)) {
                                Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
                                extracted.add(out);
                            }
                        }
                    }
                    zis.closeEntry();
                }
            }
            if (extracted.isEmpty()) {
                throw new IOException("No GTFS .txt tables found inside " + zipFile.getFileName());
            }
            Files.createDirectories(targetDir);
            convertTxtListToParquet(extracted, targetDir);
            Files.writeString(targetDir.resolve(COMPLETE_MARKER), sig, StandardCharsets.UTF_8);
            return targetDir;
        } finally {
            deleteRecursively(stagingDir);
        }
    }

    private static void convertTxtListToParquet(List<Path> txtFiles, Path targetDir) throws SQLException {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            for (Path txt : txtFiles) {
                String fileName = txt.getFileName().toString();
                String tableName = fileName.substring(0, fileName.length() - 4);
                Path parquetOut = targetDir.resolve(tableName + ".parquet");
                String escapedIn = DuckDbBridge.escapeSqlString(txt.toAbsolutePath().toString());
                String escapedOut = DuckDbBridge.escapeSqlString(parquetOut.toAbsolutePath().toString());
                stmt.execute(
                    "COPY (SELECT * FROM read_csv_auto('" + escapedIn
                        + "', ALL_VARCHAR=true, HEADER=true, IGNORE_ERRORS=true)) "
                        + "TO '" + escapedOut + "' (FORMAT PARQUET, COMPRESSION ZSTD)"
                );
            }
        }
    }

    private static List<Path> listTxtFiles(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".txt"))
                .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                .toList();
        }
    }

    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp staging dir.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    private static String slug(String raw) {
        String s = raw.replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        if (s.isEmpty()) {
            return "gtfs";
        }
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    private static String shortHash(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
