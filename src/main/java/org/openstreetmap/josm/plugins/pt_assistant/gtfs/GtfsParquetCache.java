// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * Automatically converts GTFS {@code .zip} archives or CSV ({@code *.txt}) folders
 * into ZSTD-compressed Parquet caches inside JOSM's cache directory so subsequent
 * DuckDB queries run at Parquet speed.
 */
public final class GtfsParquetCache {

    private static final String COMPLETE_MARKER = ".complete";
    private static final int MAX_ZIP_ENTRIES = 128;
    private static final long MAX_ZIP_UNCOMPRESSED_BYTES = 2L * 1024L * 1024L * 1024L; // 2 GiB
    private static final Set<String> ALLOWED_GTFS_TABLES = Set.of(
        "agency.txt", "stops.txt", "routes.txt", "trips.txt", "stop_times.txt",
        "calendar.txt", "calendar_dates.txt", "fare_attributes.txt", "fare_rules.txt",
        "shapes.txt", "frequencies.txt", "transfers.txt", "pathways.txt",
        "levels.txt", "feed_info.txt", "translations.txt", "attributions.txt"
    );
    private static final ConcurrentHashMap<Path, Object> CACHE_LOCKS = new ConcurrentHashMap<>();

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

        String contentHash = hashFiles(txtFiles);
        Path targetDir = cacheRoot.resolve(slug(csvDir.getFileName().toString()) + "-" + contentHash)
            .toAbsolutePath().normalize();
        if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
            return targetDir;
        }

        Object lock = CACHE_LOCKS.computeIfAbsent(targetDir, k -> new Object());
        synchronized (lock) {
            if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
                return targetDir;
            }
            Files.createDirectories(cacheRoot);
            Path stagingOut = Files.createTempDirectory(cacheRoot, ".staging-parquet-");
            try {
                convertTxtListToParquet(txtFiles, stagingOut);
                Files.writeString(stagingOut.resolve(COMPLETE_MARKER), "csv:" + contentHash, StandardCharsets.UTF_8);
                publishStagingDirectory(stagingOut, targetDir);
                return targetDir;
            } finally {
                deleteRecursively(stagingOut);
            }
        }
    }

    private static Path convertZipToParquet(Path zipFile, Path cacheRoot) throws IOException, SQLException {
        String contentHash = hashFiles(List.of(zipFile));
        Path targetDir = cacheRoot.resolve(slug(zipFile.getFileName().toString()) + "-" + contentHash)
            .toAbsolutePath().normalize();
        if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
            return targetDir;
        }

        Object lock = CACHE_LOCKS.computeIfAbsent(targetDir, k -> new Object());
        synchronized (lock) {
            if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
                return targetDir;
            }
            Files.createDirectories(cacheRoot);
            Path unzipDir = Files.createTempDirectory("pt-assistant-gtfs-unzip-");
            Path stagingOut = Files.createTempDirectory(cacheRoot, ".staging-parquet-");
            try {
                List<Path> extracted = new ArrayList<>();
                Set<String> seenNames = new HashSet<>();
                int entryCount = 0;
                long totalBytes = 0;
                byte[] buf = new byte[65536];
                try (InputStream fis = Files.newInputStream(zipFile); ZipInputStream zis = new ZipInputStream(fis)) {
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        entryCount++;
                        if (entryCount > MAX_ZIP_ENTRIES) {
                            throw new IOException("GTFS archive exceeds maximum entry limit (" + MAX_ZIP_ENTRIES + ").");
                        }
                        if (!entry.isDirectory()) {
                            String name = Path.of(entry.getName()).getFileName().toString();
                            String lowerName = name.toLowerCase(Locale.ROOT);
                            if (ALLOWED_GTFS_TABLES.contains(lowerName)) {
                                if (!seenNames.add(lowerName)) {
                                    throw new IOException("Duplicate GTFS table '" + name
                                        + "' found inside archive " + zipFile.getFileName());
                                }
                                Path out = unzipDir.resolve(lowerName).normalize();
                                if (out.startsWith(unzipDir)) {
                                    try (OutputStream os = Files.newOutputStream(out)) {
                                        int read;
                                        while ((read = zis.read(buf)) >= 0) {
                                            totalBytes += read;
                                            if (totalBytes > MAX_ZIP_UNCOMPRESSED_BYTES) {
                                                throw new IOException("GTFS archive exceeds maximum uncompressed size limit (2 GiB).");
                                            }
                                            os.write(buf, 0, read);
                                        }
                                    }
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
                convertTxtListToParquet(extracted, stagingOut);
                Files.writeString(stagingOut.resolve(COMPLETE_MARKER), "zip:" + contentHash, StandardCharsets.UTF_8);
                publishStagingDirectory(stagingOut, targetDir);
                return targetDir;
            } finally {
                deleteRecursively(unzipDir);
                deleteRecursively(stagingOut);
            }
        }
    }

    private static void publishStagingDirectory(Path stagingOut, Path targetDir) throws IOException {
        if (Files.isRegularFile(targetDir.resolve(COMPLETE_MARKER))) {
            return;
        }
        deleteRecursively(targetDir);
        try {
            Files.move(stagingOut, targetDir, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(stagingOut, targetDir, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void convertTxtListToParquet(List<Path> txtFiles, Path targetDir) throws SQLException {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            for (Path txt : txtFiles) {
                String fileName = txt.getFileName().toString();
                String tableName = fileName.substring(0, fileName.length() - 4).toLowerCase(Locale.ROOT);
                Path parquetOut = targetDir.resolve(tableName + ".parquet");
                String escapedIn = DuckDbBridge.escapeSqlString(txt.toAbsolutePath().toString());
                String escapedOut = DuckDbBridge.escapeSqlString(parquetOut.toAbsolutePath().toString());
                stmt.execute("DROP TABLE IF EXISTS gtfs_rejects");
                stmt.execute("DROP TABLE IF EXISTS gtfs_reject_scans");
                stmt.execute(
                    "COPY (SELECT * FROM read_csv_auto('" + escapedIn
                        + "', ALL_VARCHAR=true, HEADER=true, store_rejects=true, "
                        + "rejects_table='gtfs_rejects', rejects_scan='gtfs_reject_scans')) "
                        + "TO '" + escapedOut + "' (FORMAT PARQUET, COMPRESSION ZSTD)"
                );
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM gtfs_rejects")) {
                    if (rs.next()) {
                        long rejected = rs.getLong(1);
                        if (rejected > 0) {
                            Logging.warn("PT Assistant GTFS cache: skipped {0} malformed row(s) while converting {1}",
                                rejected, fileName);
                        }
                    }
                } catch (SQLException ignored) {
                    // Rejects table may not exist if 0 rows were rejected.
                }
            }
        }
    }

    private static String hashFiles(List<Path> files) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            for (Path f : files) {
                md.update(f.getFileName().toString().getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                try (InputStream is = Files.newInputStream(f)) {
                    int n;
                    while ((n = is.read(buf)) >= 0) {
                        md.update(buf, 0, n);
                    }
                }
                md.update((byte) 0);
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to hash GTFS source files", e);
        }
    }

    /** Returns whether the folder is a complete copy that was made of a feed. */
    static boolean isCopy(Path directory) {
        return Files.isRegularFile(directory.resolve(COMPLETE_MARKER));
    }

    static String referenceFeedId(Path source, Path directory) throws IOException {
        // a copy that is opened itself is still the feed it was made of
        if (isCopy(directory) || !source.toAbsolutePath().normalize().equals(directory.toAbsolutePath().normalize())) {
            return Files.readString(directory.resolve(COMPLETE_MARKER), StandardCharsets.UTF_8).trim();
        }
        try (Stream<Path> stream = Files.list(directory)) {
            List<Path> tables = stream
                .filter(Files::isRegularFile)
                .filter(path -> ALLOWED_GTFS_TABLES.contains(path.getFileName().toString().replace(".parquet", ".txt")))
                .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                .toList();
            return "parquet:" + hashFiles(tables);
        }
    }

    private static List<Path> listTxtFiles(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                .filter(p -> ALLOWED_GTFS_TABLES.contains(p.getFileName().toString().toLowerCase(Locale.ROOT)))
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
}
