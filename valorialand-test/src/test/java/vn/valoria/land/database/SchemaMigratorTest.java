package vn.valoria.land.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaMigratorTest {
    @Test
    void migratesFreshDatabaseAndIsIdempotent() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            SchemaMigrator.migrate(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO land_types(type_id, config_json) VALUES('residential', '{}')");
            }

            SchemaMigrator.migrate(connection);

            assertEquals(SchemaMigrator.CURRENT_VERSION, SchemaMigrator.currentVersion(connection));
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("SELECT config_json FROM land_types WHERE type_id='residential'")) {
                assertTrue(result.next());
                assertEquals("{}", result.getString(1));
            }
        }
    }

    @Test
    void rejectsDatabaseFromNewerSchemaVersion() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE schema_version (id INTEGER PRIMARY KEY, version INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO schema_version(id,version) VALUES(1,"
                    + (SchemaMigrator.CURRENT_VERSION + 1) + ")");

            assertThrows(SQLException.class, () -> SchemaMigrator.migrate(connection));
            assertEquals(SchemaMigrator.CURRENT_VERSION + 1, SchemaMigrator.currentVersion(connection));
        }
    }

    @Test
    void upgradesLegacyLandPricesToMinorUnitsWithoutLoss() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE lands(id TEXT PRIMARY KEY,name TEXT NOT NULL,type TEXT NOT NULL,status TEXT NOT NULL,rental_price DOUBLE NOT NULL,sale_price DOUBLE NOT NULL)");
            statement.executeUpdate("INSERT INTO lands VALUES('plot_one','Plot','residential','AVAILABLE',12.34,567.89)");
            statement.executeUpdate("CREATE TABLE schema_version(id INTEGER PRIMARY KEY,version INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO schema_version VALUES(1,1)");
            statement.executeUpdate("CREATE TABLE land_types(type_id TEXT PRIMARY KEY,config_json TEXT NOT NULL)");

            SchemaMigrator.migrate(connection);

            try (ResultSet result = statement.executeQuery(
                    "SELECT rental_price_minor,sale_price_minor FROM land_pricing WHERE land_id='plot_one'")) {
                assertTrue(result.next());
                assertEquals(1234L, result.getLong("rental_price_minor"));
                assertEquals(56789L, result.getLong("sale_price_minor"));
            }
        }
    }

    @Test
    void upgradesExistingRegionMappingsWithExpectedFingerprintColumn() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE schema_version(id INTEGER PRIMARY KEY,version INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO schema_version VALUES(1,3)");
            statement.executeUpdate("""
                    CREATE TABLE land_region_mappings (
                        land_id VARCHAR(32) PRIMARY KEY,
                        world_name VARCHAR(255) NOT NULL,
                        region_id VARCHAR(63) NOT NULL UNIQUE,
                        state VARCHAR(24) NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO land_region_mappings(land_id,world_name,region_id,state)
                    VALUES('plot_one','world','valoria_land_plot_one','ACTIVE')
                    """);

            SchemaMigrator.migrate(connection);

            assertEquals(SchemaMigrator.CURRENT_VERSION, SchemaMigrator.currentVersion(connection));
            try (ResultSet result = statement.executeQuery(
                    "SELECT expected_fingerprint FROM land_region_mappings WHERE land_id='plot_one'")) {
                assertTrue(result.next());
                assertEquals("", result.getString(1));
            }
        }
    }

    @Test
    void enforcesCaseInsensitiveLandIdUniqueness() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE lands(id VARCHAR(128) PRIMARY KEY)");
            SchemaMigrator.ensureCaseInsensitiveLandIdIndex(connection);
            statement.executeUpdate("INSERT INTO lands(id) VALUES('plot_one')");

            assertThrows(SQLException.class,
                    () -> statement.executeUpdate("INSERT INTO lands(id) VALUES('PLOT_ONE')"));
        }
    }

    @Test
    void upgradesLegacyActiveContractsWithoutDroppingItsPrimaryKey() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE land_active_contracts (
                        land_id VARCHAR(128) PRIMARY KEY,
                        contract_type VARCHAR(16) NOT NULL,
                        contract_id VARCHAR(36) NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO land_active_contracts(land_id,contract_type,contract_id)
                    VALUES('plot_one','RENTAL','contract-one')
                    """);

            SchemaMigrator.migrate(connection);

            try (ResultSet contract = statement.executeQuery(
                    "SELECT state,tx_id FROM land_active_contracts WHERE land_id='plot_one'")) {
                assertTrue(contract.next());
                assertEquals("ACTIVE", contract.getString("state"));
                assertEquals(null, contract.getString("tx_id"));
            }
        }
    }

    @Test
    void backsUpLegacySqliteDatabaseBeforeMigration(@TempDir Path directory) throws Exception {
        File database = directory.resolve("legacy.db").toFile();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE legacy_data(value TEXT)");
            statement.executeUpdate("INSERT INTO legacy_data(value) VALUES('preserve')");
        }

        File backup = SchemaMigrator.backupBeforeMigration(database);

        assertNotNull(backup);
        assertTrue(backup.isFile());
        assertTrue(backup.length() > 0);
    }
}