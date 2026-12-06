package vn.valoria.land.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class DatabaseManager implements AsyncDatabase, AutoCloseable {
    private final JavaPlugin plugin;
    private final DatabaseExecutor executor = new DatabaseExecutor();
    private HikariDataSource dataSource;

    public DatabaseManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean initialize() {
        try {
            HikariConfig config = new HikariConfig();
            String type = plugin.getConfig().getString("database.type", "SQLITE").toUpperCase();
            if (type.equals("MYSQL")) {
                String host = plugin.getConfig().getString("database.mysql.host", "localhost");
                int port = plugin.getConfig().getInt("database.mysql.port", 3306);
                String database = plugin.getConfig().getString("database.mysql.database", "valorialand");
                config.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database
                        + "?useUnicode=true&characterEncoding=utf8&useSSL=false");
                config.setUsername(plugin.getConfig().getString("database.mysql.username", "valoria"));
                config.setPassword(plugin.getConfig().getString("database.mysql.password", ""));
                config.setDriverClassName("com.mysql.cj.jdbc.Driver");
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
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                SchemaMigrator.verifySupportedVersion(connection);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS lands (
                            id VARCHAR(128) PRIMARY KEY,
                            name VARCHAR(255) NOT NULL,
                            type VARCHAR(64) NOT NULL,
                            status VARCHAR(32) NOT NULL,
                            world_id VARCHAR(36),
                            world_name VARCHAR(255),
                            area BIGINT NOT NULL DEFAULT 0,
                            rental_price DOUBLE NOT NULL DEFAULT 0,
                            sale_price DOUBLE NOT NULL DEFAULT 0,
                            rental_duration_days INTEGER NOT NULL DEFAULT 30,
                            rental_deposit DOUBLE NOT NULL DEFAULT 0
                        )
                        """);
                if (type.equals("SQLITE")) {
                    SchemaMigrator.ensureCaseInsensitiveLandIdIndex(connection);
                }
                ensureColumn(connection, statement, "lands", "rental_duration_days",
                        "INTEGER NOT NULL DEFAULT 30");
                ensureColumn(connection, statement, "lands", "rental_deposit",
                        "DOUBLE NOT NULL DEFAULT 0");
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_geometry (
                            land_id VARCHAR(128) PRIMARY KEY,
                            geometry_type VARCHAR(16) NOT NULL,
                            world_name VARCHAR(255) NOT NULL,
                            min_x INTEGER NOT NULL,
                            max_x INTEGER NOT NULL,
                            min_y INTEGER NOT NULL,
                            max_y INTEGER NOT NULL,
                            min_z INTEGER NOT NULL,
                            max_z INTEGER NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS rentals (
                            id VARCHAR(36) PRIMARY KEY,
                            land_id VARCHAR(128) NOT NULL,
                            tenant_uuid VARCHAR(36) NOT NULL,
                            starts_at BIGINT NOT NULL,
                            expires_at BIGINT NOT NULL,
                            price DOUBLE NOT NULL,
                            deposit DOUBLE NOT NULL,
                            status VARCHAR(32) NOT NULL,
                            UNIQUE(land_id)
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS ownerships (
                            id VARCHAR(36) PRIMARY KEY,
                            land_id VARCHAR(128) NOT NULL UNIQUE,
                            owner_uuid VARCHAR(36) NOT NULL,
                            purchase_price DOUBLE NOT NULL,
                            purchased_at BIGINT NOT NULL,
                            status VARCHAR(32) NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_active_contracts (
                            land_id VARCHAR(128) PRIMARY KEY,
                            contract_type VARCHAR(16) NOT NULL,
                            contract_id VARCHAR(36) NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_members (
                            land_id VARCHAR(128) NOT NULL,
                            player_uuid VARCHAR(36) NOT NULL,
                            role VARCHAR(32) NOT NULL,
                            PRIMARY KEY (land_id, player_uuid)
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_transfers (
                            id VARCHAR(36) PRIMARY KEY,
                            land_id VARCHAR(128) NOT NULL,
                            from_uuid VARCHAR(36) NOT NULL,
                            to_uuid VARCHAR(36) NOT NULL,
                            transfer_type VARCHAR(16) NOT NULL,
                            status VARCHAR(32) NOT NULL,
                            expires_at BIGINT,
                            created_at BIGINT NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS transactions (
                            id VARCHAR(36) PRIMARY KEY,
                            idempotency_key VARCHAR(128) NOT NULL UNIQUE,
                            player_uuid VARCHAR(36),
                            land_id VARCHAR(128),
                            transaction_type VARCHAR(32) NOT NULL,
                            amount DOUBLE NOT NULL,
                            status VARCHAR(32) NOT NULL,
                            created_at BIGINT NOT NULL,
                            completed_at BIGINT,
                            failure_reason VARCHAR(255)
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_history (
                            id INTEGER PRIMARY KEY,
                            land_id VARCHAR(128) NOT NULL,
                            player_uuid VARCHAR(36),
                            action VARCHAR(32) NOT NULL,
                            details VARCHAR(1024),
                            created_at BIGINT NOT NULL
                        )
                        """);
                SchemaMigrator.migrate(connection);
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

    public Connection getConnection() throws SQLException {
        if (dataSource == null) throw new SQLException("Database is not initialized");
        return dataSource.getConnection();
    }

    public File createBackup(int keepCount) throws SQLException, IOException {
        if (!plugin.getConfig().getString("database.type", "SQLITE").equalsIgnoreCase("SQLITE")) {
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

    private void ensureColumn(Connection connection, Statement statement, String table,
                              String column, String definition) throws SQLException {
        boolean exists = false;
        try (ResultSet columns = connection.getMetaData().getColumns(
                connection.getCatalog(), null, table, "%")) {
            while (columns.next()) {
                if (column.equalsIgnoreCase(columns.getString("COLUMN_NAME"))) {
                    exists = true;
                    break;
                }
            }
        }
        if (!exists) {
            statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    public CompletableFuture<Void> runAsync(Runnable task) {
        return executor.runAsync(task);
    }

    public <T> CompletableFuture<T> supplyAsync(Supplier<T> task) {
        return executor.supplyAsync(task);
    }

    @Override
    public void close() {
        executor.close();
        closeConnectionPool();
    }
}
