// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;

import org.openstreetmap.josm.plugins.PluginHandler;

/**
 * Bridges {@code pt_assistant} to the standalone {@code duckdb-geoparquet} JOSM plugin
 * without requiring a hard compile-time or {@code Plugin-Requires} dependency.
 *
 * <p>When running inside JOSM, locates the loaded {@code duckdb-geoparquet} plugin via
 * {@link PluginHandler} and opens a managed {@link Connection} through its {@code DuckDBService}.
 * In headless unit tests, falls back to {@code DuckDBService} or {@code DuckDBDriver} on the classpath.
 */
public final class DuckDbBridge {

    private static final String PLUGIN_NAME = "duckdb-geoparquet";
    private static final String SERVICE_CLASS =
        "org.openstreetmap.josm.plugins.duckdbgeoparquet.DuckDBService";
    private static final String DRIVER_CLASS = "org.duckdb.DuckDBDriver";

    private DuckDbBridge() {
    }

    /**
     * Returns {@code true} if DuckDB JDBC is available via the {@code duckdb-geoparquet} plugin
     * or directly on the classpath.
     */
    public static boolean isAvailable() {
        if (findPluginClassLoader() != null) {
            return true;
        }
        return canLoad(SERVICE_CLASS, DuckDbBridge.class.getClassLoader())
            || canLoad(DRIVER_CLASS, DuckDbBridge.class.getClassLoader());
    }

    /**
     * Opens a new in-memory DuckDB JDBC connection.
     */
    public static Connection openConnection() throws SQLException {
        return open(null);
    }

    /**
     * Opens a connection to a persistent DuckDB database file (created if missing).
     */
    public static Connection openFileConnection(Path file) throws SQLException {
        return open(file);
    }

    private static Connection open(Path file) throws SQLException {
        ClassLoader serviceCl = findPluginClassLoader();
        ClassLoader localCl = DuckDbBridge.class.getClassLoader();
        if (serviceCl == null && canLoad(SERVICE_CLASS, localCl)) {
            serviceCl = localCl;
        }
        if (serviceCl != null) {
            return openViaService(serviceCl, file);
        }
        if (canLoad(DRIVER_CLASS, localCl)) {
            return openViaDriver(localCl, file);
        }
        throw new SQLException(
            "DuckDB is not available. Please install and enable the 'duckdb-geoparquet' JOSM plugin.");
    }

    private static ClassLoader findPluginClassLoader() {
        try {
            Object plugin = PluginHandler.getPlugin(PLUGIN_NAME);
            if (plugin != null) {
                return plugin.getClass().getClassLoader();
            }
        } catch (Throwable ignored) {
            // PluginHandler may not be initialized in unit tests.
        }
        return null;
    }

    private static boolean canLoad(String className, ClassLoader cl) {
        try {
            Class.forName(className, false, cl);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Connection openViaService(ClassLoader cl, Path file) throws SQLException {
        try {
            Class<?> serviceClass = Class.forName(SERVICE_CLASS, true, cl);
            Method getInstance = serviceClass.getMethod("getInstance");
            Object service = getInstance.invoke(null);
            if (file == null) {
                return (Connection) serviceClass.getMethod("openInMemory").invoke(service);
            }
            return (Connection) serviceClass.getMethod("openFile", Path.class).invoke(service, file);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            String target = file == null ? "DuckDB connection via duckdb-geoparquet plugin" : "DuckDB file " + file;
            throw new SQLException("Failed to open " + target, cause);
        }
    }

    private static Connection openViaDriver(ClassLoader cl, Path file) throws SQLException {
        String url = file == null ? "jdbc:duckdb:" : "jdbc:duckdb:" + file.toAbsolutePath();
        try {
            Class<?> driverClass = Class.forName(DRIVER_CLASS, true, cl);
            Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
            Connection conn = driver.connect(url, new Properties());
            if (conn == null) {
                throw new SQLException("DuckDBDriver returned null for " + url);
            }
            return conn;
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            String target = file == null ? "DuckDB connection via DuckDBDriver" : "DuckDB file " + file;
            throw new SQLException("Failed to open " + target, cause);
        }
    }

    public static String escapeSqlString(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    /** Escapes {@code \}, {@code %}, and {@code _} for use inside a SQL {@code LIKE ... ESCAPE '\'} pattern. */
    public static String escapeLikePattern(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
