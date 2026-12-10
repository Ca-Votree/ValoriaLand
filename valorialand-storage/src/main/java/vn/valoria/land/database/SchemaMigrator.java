package vn.valoria.land.database;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

public final class SchemaMigrator {
    public static final int CURRENT_VERSION = 5;

    private static final List<String> MIGRATION_V1 = List.of(
            "CREATE TABLE IF NOT EXISTS schema_version (id INTEGER PRIMARY KEY, version INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS lands (id VARCHAR(128) PRIMARY KEY, name VARCHAR(255) NOT NULL, type VARCHAR(64) NOT NULL, status VARCHAR(32) NOT NULL, world_id VARCHAR(36), world_name VARCHAR(255), area BIGINT NOT NULL DEFAULT 0, rental_price DOUBLE NOT NULL DEFAULT 0, sale_price DOUBLE NOT NULL DEFAULT 0, rental_duration_days INTEGER NOT NULL DEFAULT 30, rental_deposit DOUBLE NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS land_types (type_id VARCHAR(64) PRIMARY KEY, config_json TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS land_spawns (land_id VARCHAR(128) PRIMARY KEY, world_name VARCHAR(255) NOT NULL, x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, yaw FLOAT NOT NULL, pitch FLOAT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS rental_renewals (id VARCHAR(36) PRIMARY KEY, rental_id VARCHAR(36) NOT NULL, amount DOUBLE NOT NULL, duration_days INTEGER NOT NULL, created_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS land_reminders (id VARCHAR(36) PRIMARY KEY, rental_id VARCHAR(36) NOT NULL, reminder_key VARCHAR(64) NOT NULL, sent_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS land_roles (role_id VARCHAR(64) PRIMARY KEY, config_json TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS player_preferences (player_uuid VARCHAR(36) PRIMARY KEY, language VARCHAR(16), gui_theme VARCHAR(64), auto_renew BOOLEAN NOT NULL DEFAULT FALSE)",
            "CREATE TABLE IF NOT EXISTS name_cache (player_uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(64) NOT NULL, last_seen BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS server_lock (id INTEGER PRIMARY KEY, server_id VARCHAR(128) NOT NULL, acquired_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS transaction_journal (id VARCHAR(36) PRIMARY KEY, transaction_id VARCHAR(36) NOT NULL, entry_type VARCHAR(64) NOT NULL, details TEXT, created_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS land_block_rules (land_id VARCHAR(128) PRIMARY KEY, patterns_json TEXT NOT NULL, updated_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS land_block_counters (land_id VARCHAR(128) NOT NULL, block_key VARCHAR(255) NOT NULL, amount BIGINT NOT NULL, PRIMARY KEY (land_id, block_key))",
            "CREATE TABLE IF NOT EXISTS audit_log (id VARCHAR(36) PRIMARY KEY, actor_uuid VARCHAR(36), action VARCHAR(64) NOT NULL, subject VARCHAR(255), details TEXT, created_at BIGINT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS land_active_contracts (land_id VARCHAR(128) PRIMARY KEY, contract_type VARCHAR(16) NOT NULL, contract_id VARCHAR(36) NOT NULL, state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE', tx_id VARCHAR(36))");

    private SchemaMigrator() {
    }

    public static int currentVersion(Connection connection) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(
                connection.getCatalog(), null, "schema_version", new String[]{"TABLE"})) {
            if (!tables.next()) return 0;
        }
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT version FROM schema_version WHERE id=1")) {
            return result.next() ? result.getInt(1) : 0;
        }
    }

    public static void verifySupportedVersion(Connection connection) throws SQLException {
        int version = currentVersion(connection);
        if (version > CURRENT_VERSION) {
            throw new SQLException("Database schema version " + version
                    + " is newer than supported version " + CURRENT_VERSION);
        }
    }

    public static void ensureCaseInsensitiveLandIdIndex(Connection connection) throws SQLException {
        if (!isSqlite(connection)) return;
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS idx_lands_id_nocase
                    ON lands(id COLLATE NOCASE)
                    """);
        }
    }

    public static File backupBeforeMigration(File databaseFile) throws SQLException, IOException {
        if (!databaseFile.isFile() || databaseFile.length() == 0) return null;
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + databaseFile.getAbsolutePath())) {
            if (currentVersion(connection) >= CURRENT_VERSION) return null;
        }
        File backup = new File(databaseFile.getParentFile(),
                databaseFile.getName() + ".pre-migration-" + Instant.now().toEpochMilli());
        Files.copy(databaseFile.toPath(), backup.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        return backup;
    }

    public static void migrate(Connection connection) throws SQLException {
        int currentVersion = currentVersion(connection);
        if (currentVersion > CURRENT_VERSION) {
            throw new SQLException("Database schema version " + currentVersion
                    + " is newer than supported version " + CURRENT_VERSION);
        }
        if (currentVersion == CURRENT_VERSION) return;

        boolean sqlite = isSqlite(connection);
        boolean manageTransaction = connection.getAutoCommit();
        if (manageTransaction) connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            if (currentVersion < 1) {
                for (String migration : MIGRATION_V1) {
                    statement.executeUpdate(migration);
                }
                ensureColumn(connection, statement, "land_active_contracts", "state",
                        "VARCHAR(16) NOT NULL DEFAULT 'ACTIVE'");
                ensureColumn(connection, statement, "land_active_contracts", "tx_id", "VARCHAR(36)");
                statement.executeUpdate("INSERT INTO schema_version (id, version) VALUES (1, 1)");
                currentVersion = 1;
            }
            if (currentVersion < 2) {
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_geometry (
                            land_id VARCHAR(128) PRIMARY KEY, geometry_type VARCHAR(16) NOT NULL,
                            world_name VARCHAR(255) NOT NULL, min_x INTEGER NOT NULL,
                            max_x INTEGER NOT NULL, min_y INTEGER NOT NULL, max_y INTEGER NOT NULL,
                            min_z INTEGER NOT NULL, max_z INTEGER NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS rentals (
                            id VARCHAR(36) PRIMARY KEY, land_id VARCHAR(128) NOT NULL,
                            tenant_uuid VARCHAR(36) NOT NULL, starts_at BIGINT NOT NULL,
                            expires_at BIGINT NOT NULL, price DOUBLE NOT NULL, deposit DOUBLE NOT NULL,
                            status VARCHAR(32) NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS ownerships (
                            id VARCHAR(36) PRIMARY KEY, land_id VARCHAR(128) NOT NULL,
                            owner_uuid VARCHAR(36) NOT NULL, purchase_price DOUBLE NOT NULL,
                            purchased_at BIGINT NOT NULL, status VARCHAR(32) NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_members (
                            land_id VARCHAR(128) NOT NULL, player_uuid VARCHAR(36) NOT NULL,
                            role VARCHAR(32) NOT NULL, PRIMARY KEY (land_id, player_uuid)
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_transfers (
                            id VARCHAR(36) PRIMARY KEY, land_id VARCHAR(128) NOT NULL,
                            from_uuid VARCHAR(36) NOT NULL, to_uuid VARCHAR(36) NOT NULL,
                            transfer_type VARCHAR(16) NOT NULL, status VARCHAR(32) NOT NULL,
                            expires_at BIGINT, created_at BIGINT NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS transactions (
                            id VARCHAR(36) PRIMARY KEY, idempotency_key VARCHAR(128) NOT NULL UNIQUE,
                            player_uuid VARCHAR(36), land_id VARCHAR(128),
                            transaction_type VARCHAR(32) NOT NULL, amount DOUBLE NOT NULL,
                            status VARCHAR(32) NOT NULL, created_at BIGINT NOT NULL,
                            completed_at BIGINT, failure_reason VARCHAR(255)
                        )
                        """);
                String historyPk = sqlite ? "INTEGER PRIMARY KEY" : "BIGINT AUTO_INCREMENT PRIMARY KEY";
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS land_history ("
                        + "id " + historyPk + ", land_id VARCHAR(128) NOT NULL, "
                        + "player_uuid VARCHAR(36), action VARCHAR(32) NOT NULL, "
                        + "details VARCHAR(1024), created_at BIGINT NOT NULL)");
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_pricing (
                            land_id VARCHAR(128) PRIMARY KEY,
                            rental_price_minor BIGINT,
                            sale_price_minor BIGINT
                        )
                        """);
                statement.executeUpdate("""
                        INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor)
                        SELECT id, ROUND(rental_price * 100), ROUND(sale_price * 100)
                        FROM lands
                        WHERE id NOT IN (SELECT land_id FROM land_pricing)
                        """);
                ensureColumn(connection, statement, "land_types", "display_name",
                        "VARCHAR(128) NOT NULL DEFAULT ''");
                ensureColumn(connection, statement, "land_types", "rental_price_minor",
                        "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "land_types", "sale_price_minor",
                        "BIGINT NOT NULL DEFAULT 0");
                statement.executeUpdate("UPDATE schema_version SET version=2 WHERE id=1");
                currentVersion = 2;
            }
            if (currentVersion < 3) {
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_region_mappings (
                            land_id VARCHAR(32) PRIMARY KEY,
                            world_name VARCHAR(255) NOT NULL,
                            region_id VARCHAR(63) NOT NULL UNIQUE,
                            state VARCHAR(24) NOT NULL,
                            expected_fingerprint VARCHAR(64) NOT NULL DEFAULT ''
                        )
                        """);
                statement.executeUpdate("UPDATE schema_version SET version=3 WHERE id=1");
                currentVersion = 3;
            }
            if (currentVersion < 4) {
                ensureColumn(connection, statement, "land_region_mappings", "expected_fingerprint",
                        "VARCHAR(64) NOT NULL DEFAULT ''");
                statement.executeUpdate("UPDATE schema_version SET version=4 WHERE id=1");
                currentVersion = 4;
            }
            if (currentVersion < 5) {
                ensureColumn(connection, statement, "lands", "min_y", "INTEGER NOT NULL DEFAULT -64");
                ensureColumn(connection, statement, "lands", "max_y", "INTEGER NOT NULL DEFAULT 319");
                ensureColumn(connection, statement, "lands", "lock_phase", "VARCHAR(16) NOT NULL DEFAULT 'NONE'");
                ensureColumn(connection, statement, "lands", "previous_status", "VARCHAR(32)");
                ensureColumn(connection, statement, "lands", "paused_at", "BIGINT");
                ensureColumn(connection, statement, "lands", "created_by", "VARCHAR(36)");
                ensureColumn(connection, statement, "lands", "created_at", "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "lands", "updated_at", "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "lands", "enabled", "BOOLEAN NOT NULL DEFAULT TRUE");

                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS land_geometry_points (
                            land_id VARCHAR(128) NOT NULL,
                            point_index INTEGER NOT NULL,
                            x INTEGER NOT NULL,
                            z INTEGER NOT NULL,
                            PRIMARY KEY (land_id, point_index)
                        )
                        """);

                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS sale_signs (
                            world_name VARCHAR(255) NOT NULL,
                            x INTEGER NOT NULL,
                            y INTEGER NOT NULL,
                            z INTEGER NOT NULL,
                            land_id VARCHAR(128) NOT NULL,
                            PRIMARY KEY (world_name, x, y, z)
                        )
                        """);

                if (sqlite) {
                    rebuildTableIfUniqueLandId(connection, statement, "rentals",
                            """
                            CREATE TABLE rentals_v5 (
                                id VARCHAR(36) PRIMARY KEY, land_id VARCHAR(128) NOT NULL,
                                tenant_uuid VARCHAR(36) NOT NULL, starts_at BIGINT NOT NULL,
                                expires_at BIGINT NOT NULL, price DOUBLE NOT NULL, deposit DOUBLE NOT NULL,
                                status VARCHAR(32) NOT NULL,
                                total_paid_minor BIGINT NOT NULL DEFAULT 0,
                                transferred_from VARCHAR(36),
                                grace_ends_at BIGINT,
                                locked_at BIGINT,
                                auto_renew BOOLEAN NOT NULL DEFAULT FALSE
                            )
                            """,
                            "INSERT INTO rentals_v5(id,land_id,tenant_uuid,starts_at,expires_at,price,deposit,status) "
                                    + "SELECT id,land_id,tenant_uuid,starts_at,expires_at,price,deposit,status FROM rentals");
                    rebuildTableIfUniqueLandId(connection, statement, "ownerships",
                            """
                            CREATE TABLE ownerships_v5 (
                                id VARCHAR(36) PRIMARY KEY, land_id VARCHAR(128) NOT NULL,
                                owner_uuid VARCHAR(36) NOT NULL, purchase_price DOUBLE NOT NULL,
                                purchased_at BIGINT NOT NULL, status VARCHAR(32) NOT NULL,
                                upkeep_last_paid_at BIGINT,
                                upkeep_warnings INTEGER NOT NULL DEFAULT 0
                            )
                            """,
                            "INSERT INTO ownerships_v5(id,land_id,owner_uuid,purchase_price,purchased_at,status) "
                                    + "SELECT id,land_id,owner_uuid,purchase_price,purchased_at,status FROM ownerships");
                }

                ensureColumn(connection, statement, "rentals", "total_paid_minor", "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "rentals", "transferred_from", "VARCHAR(36)");
                ensureColumn(connection, statement, "rentals", "grace_ends_at", "BIGINT");
                ensureColumn(connection, statement, "rentals", "locked_at", "BIGINT");
                ensureColumn(connection, statement, "rentals", "auto_renew", "BOOLEAN NOT NULL DEFAULT FALSE");

                ensureColumn(connection, statement, "ownerships", "upkeep_last_paid_at", "BIGINT");
                ensureColumn(connection, statement, "ownerships", "upkeep_warnings", "INTEGER NOT NULL DEFAULT 0");

                ensureColumn(connection, statement, "land_transfers", "fee_minor", "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "land_transfers", "price_minor", "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "land_transfers", "deposit_minor", "BIGINT NOT NULL DEFAULT 0");
                ensureColumn(connection, statement, "land_transfers", "accepted_at", "BIGINT");

                ensureColumn(connection, statement, "transactions", "currency_scale", "INTEGER NOT NULL DEFAULT 2");
                ensureColumn(connection, statement, "transactions", "details", "TEXT");
                ensureColumn(connection, statement, "transactions", "updated_at", "BIGINT");

                ensureColumn(connection, statement, "land_active_contracts", "state",
                        "VARCHAR(16) NOT NULL DEFAULT 'ACTIVE'");
                ensureColumn(connection, statement, "land_active_contracts", "tx_id", "VARCHAR(36)");

                createIndexIfAbsent(connection, statement, "idx_rentals_land_status", "rentals", "land_id, status");
                createIndexIfAbsent(connection, statement, "idx_ownerships_land_status", "ownerships", "land_id, status");
                createIndexIfAbsent(connection, statement, "idx_journal_tx", "transaction_journal", "transaction_id");

                statement.executeUpdate("UPDATE schema_version SET version=5 WHERE id=1");
            }
            if (manageTransaction) connection.commit();
        } catch (SQLException exception) {
            if (manageTransaction) connection.rollback();
            throw exception;
        } finally {
            if (manageTransaction) connection.setAutoCommit(true);
        }
    }

    private static void rebuildTableIfUniqueLandId(
            Connection connection, Statement statement, String table,
            String createNewSql, String copySql) throws SQLException {
        boolean hasUniqueLand = false;
        try (ResultSet indexes = statement.executeQuery("PRAGMA index_list('" + table + "')")) {
            while (indexes.next()) {
                if (indexes.getInt("unique") == 1) {
                    String indexName = indexes.getString("name");
                    try (Statement infoStmt = connection.createStatement();
                         ResultSet info = infoStmt.executeQuery("PRAGMA index_info('" + indexName + "')")) {
                        if (info.next() && "land_id".equalsIgnoreCase(info.getString("name")) && !info.next()) {
                            hasUniqueLand = true;
                            break;
                        }
                    }
                }
            }
        }
        if (!hasUniqueLand) return;
        statement.executeUpdate(createNewSql);
        statement.executeUpdate(copySql);
        statement.executeUpdate("DROP TABLE " + table);
        statement.executeUpdate("ALTER TABLE " + table + "_v5 RENAME TO " + table);
    }

    private static void createIndexIfAbsent(Connection connection, Statement statement,
                                            String indexName, String table, String columns) throws SQLException {
        if (!tableExists(connection, table)) return;
        if (isSqlite(connection)) {
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS " + indexName + " ON " + table + "(" + columns + ")");
            return;
        }
        try (ResultSet rs = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, table, false, false)) {
            while (rs.next()) {
                if (indexName.equalsIgnoreCase(rs.getString("INDEX_NAME"))) return;
            }
        }
        statement.executeUpdate("CREATE INDEX " + indexName + " ON " + table + "(" + columns + ")");
    }

    static boolean isSqlite(Connection connection) throws SQLException {
        String name = connection.getMetaData().getDatabaseProductName();
        return name != null && name.toLowerCase(Locale.ROOT).contains("sqlite");
    }

    private static void ensureColumn(Connection connection, Statement statement, String table,
                                     String column, String definition) throws SQLException {
        if (!tableExists(connection, table)) return;

        try (ResultSet columns = connection.getMetaData().getColumns(
                connection.getCatalog(), null, table, "%")) {
            while (columns.next()) {
                if (column.equalsIgnoreCase(columns.getString("COLUMN_NAME"))) return;
            }
        }
        statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(
                connection.getCatalog(), null, "%", new String[]{"TABLE"})) {
            while (tables.next()) {
                if (table.equalsIgnoreCase(tables.getString("TABLE_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }
}
