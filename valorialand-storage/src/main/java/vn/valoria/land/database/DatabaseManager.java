package vn.valoria.land.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class DatabaseManager implements AsyncDatabase, AutoCloseable {
    private final JavaPlugin plugin;
    private final DatabaseExecutor executor = new DatabaseExecutor();
    private HikariDataSource dataSource;
    private String databaseType = "SQLITE";
    private ServerLockManager serverLockManager;

    public DatabaseManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean initialize() {
        try {
            HikariConfig config = new HikariConfig();
            databaseType = plugin.getConfig().getString("database.type", "SQLITE").toUpperCase(Locale.ROOT);
            if (databaseType.equals("MYSQL")) {
                String host = plugin.getConfig().getString("database.mysql.host", "localhost");
                int port = plugin.getConfig().getInt("database.mysql.port", 3306);
                String database = plugin.getConfig().getString("database.mysql.database", "valorialand");
                config.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database
                        + "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true");
                config.setUsername(plugin.getConfig().getString("database.mysql.username", "valoria"));
                config.setPassword(plugin.getConfig().getString("database.mysql.password", ""));
                config.setDriverClassName("com.mysql.cj.jdbc.Driver");
                config.setMaximumPoolSize(plugin.getConfig().getInt("database.mysql.pool-size", 10));
            } else {
                if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
                    throw new SQLException("Could not create plugin data folder");
                }
                File database = new File(plugin.getDataFolder(), "valorialand.db");
                File backup = SchemaMigrator.backupBeforeMigration(database);
                if (backup != null) {
                    plugin.getLogger().info("Created pre-migration database backup: " + backup.getName());
                }
                config.setJdbcUrl("jdbc:sqlite:" + database.getAbsolutePath());
                config.setDriverClassName("org.sqlite.JDBC");
                config.setMaximumPoolSize(1);
            }
            config.setPoolName("ValoriaLand");
            dataSource = new HikariDataSource(config);
            try (Connection connection = dataSource.getConnection()) {
                SchemaMigrator.verifySupportedVersion(connection);
                SchemaMigrator.migrate(connection);
                if (databaseType.equals("SQLITE")) {
                    SchemaMigrator.ensureCaseInsensitiveLandIdIndex(connection);
                }
            }

            serverLockManager = new ServerLockManager(this);
            String serverId = plugin.getDataFolder().toPath().toAbsolutePath().normalize().toString();
            long staleMillis = plugin.getConfig().getLong("database.server-lock-stale-seconds", 120L) * 1000L;
            boolean strictLock = plugin.getConfig().getBoolean("database.strict-server-lock", false);
            if (!serverLockManager.acquire(serverId, staleMillis)) {
                String msg = "Another ValoriaLand server instance holds server_lock! Single-server mode only (D-04).";
                if (strictLock) {
                    plugin.getLogger().severe(msg);
                    close();
                    return false;
                }
                plugin.getLogger().warning(msg + " Taking over lock because strict-server-lock is false.");
                serverLockManager.forceAcquire(serverId);
            }
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Database backup failed: " + exception.getMessage());
            return false;
        } catch (SQLException exception) {
            plugin.getLogger().severe("Database initialization failed: " + exception.getMessage());
            return false;
        }
    }

    public String databaseType() {
        return databaseType;
    }

    public int queuedOrActiveTasks() {
        return executor.pendingCount();
    }

    public Connection getConnection() throws SQLException {
        if (dataSource == null) throw new SQLException("Database is not initialized");
        return dataSource.getConnection();
    }

    public void refreshServerLock() {
        if (serverLockManager != null) {
            serverLockManager.heartbeat();
        }
    }

    public File createBackup(int keepCount) throws SQLException, IOException {
        if (!databaseType.equalsIgnoreCase("SQLITE")) {
            throw new IOException("File backup currently supports SQLite only");
        }
        try (Connection connection = getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(FULL)");
            Path dataDirectory = plugin.getDataFolder().toPath();
            return BackupManager.createBackup(dataDirectory, dataDirectory.resolve("backups"), keepCount);
        }
    }

    public void quiesceForMaintenance() throws SQLException {
        executor.close();
        if (!executor.isTerminated()) {
            throw new SQLException("Database tasks did not stop safely for maintenance");
        }
    }

    public void closeConnectionPool() {
        if (dataSource != null) dataSource.close();
    }

    @Override
    public CompletableFuture<Void> runAsync(Runnable task) {
        return executor.runAsync(task);
    }

    public <T> CompletableFuture<T> supplyAsync(Supplier<T> task) {
        return executor.supplyAsync(task);
    }

    @Override
    public void close() {
        if (serverLockManager != null) {
            serverLockManager.release();
        }
        executor.close();
        closeConnectionPool();
    }
}
