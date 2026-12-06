package vn.valoria.land.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupManagerTest {
    @Test
    void backupRestoreAndPruneKeepLastArchives(@TempDir Path root) throws Exception {
        Path plugin = root.resolve("plugin");
        Path backup = root.resolve("backups");
        Files.createDirectories(plugin.resolve("settings"));
        Files.writeString(plugin.resolve("settings/rental.yml"), "enabled: true\n", StandardCharsets.UTF_8);
        Path database = plugin.resolve("valorialand.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE backup_probe(value TEXT NOT NULL)");
            statement.executeUpdate("INSERT INTO backup_probe VALUES('before')");
        }
        Files.createDirectories(backup);
        Files.writeString(backup.resolve("previous.zip"), "old backup", StandardCharsets.UTF_8);

        java.io.File first = BackupManager.createBackup(plugin, backup, 1);
        Files.writeString(plugin.resolve("settings/rental.yml"), "enabled: false\n", StandardCharsets.UTF_8);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE backup_probe SET value='after'");
        }
        java.io.File second = BackupManager.createBackup(plugin, backup, 1);
        Files.writeString(plugin.resolve("settings/rental.yml"), "enabled: true\n", StandardCharsets.UTF_8);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE backup_probe SET value='later'");
        }

        assertFalse(first.exists());
        assertTrue(second.isFile());
        try (var files = Files.list(backup)) {
            assertEquals(2, files.count());
        }
        try (ZipFile zip = new ZipFile(second)) {
            Set<String> entries = zip.stream().map(entry -> entry.getName()).collect(Collectors.toSet());
            assertTrue(entries.contains("settings/rental.yml"));
            assertTrue(entries.contains("META-INF/valorialand-backup.properties"));
            assertFalse(entries.stream().anyMatch(entry -> entry.startsWith("backups/")));
        }

        BackupManager.restoreBackup(plugin, second.toPath());
        assertEquals("enabled: false\n",
                Files.readString(plugin.resolve("settings/rental.yml"), StandardCharsets.UTF_8));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("SELECT value FROM backup_probe")) {
            assertTrue(result.next());
            assertEquals("after", result.getString(1));
        }
    }

    @Test
    void restoreRejectsPathTraversal(@TempDir Path root) throws Exception {
        Path archive = root.resolve("malicious.zip");
        try (var output = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive))) {
            output.putNextEntry(new java.util.zip.ZipEntry("../outside.txt"));
            output.write("bad".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new java.util.zip.ZipEntry("META-INF/valorialand-backup.properties"));
            output.write(("schema-version=" + SchemaMigrator.CURRENT_VERSION + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        assertThrows(java.io.IOException.class, () -> BackupManager.validateArchive(archive));
        assertFalse(Files.exists(root.getParent().resolve("outside.txt")));
    }

    @Test
    void exportJsonAndAuditRetentionUsePortableData(@TempDir Path root) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE lands(id TEXT PRIMARY KEY,name TEXT,type TEXT,status TEXT,world_name TEXT,area INTEGER,rental_price REAL,sale_price REAL)");
            statement.executeUpdate("INSERT INTO lands VALUES('plot1','North','residential','AVAILABLE','world',100,10.5,100.0)");
            statement.executeUpdate("CREATE TABLE land_geometry(land_id TEXT PRIMARY KEY,geometry_type TEXT,world_name TEXT,min_x INTEGER,max_x INTEGER,min_y INTEGER,max_y INTEGER,min_z INTEGER,max_z INTEGER)");
            statement.executeUpdate("CREATE TABLE rentals(id TEXT PRIMARY KEY,land_id TEXT,tenant_uuid TEXT,starts_at INTEGER,expires_at INTEGER,price REAL,deposit REAL,status TEXT)");
            statement.executeUpdate("INSERT INTO rentals VALUES('r1','plot1','tenant',1,2,10.5,0,'ACTIVE')");
            statement.executeUpdate("CREATE TABLE ownerships(id TEXT PRIMARY KEY,land_id TEXT,owner_uuid TEXT,purchase_price REAL,purchased_at INTEGER,status TEXT)");
            statement.executeUpdate("CREATE TABLE land_transfers(id TEXT PRIMARY KEY,land_id TEXT,from_uuid TEXT,to_uuid TEXT,transfer_type TEXT,status TEXT,expires_at INTEGER,created_at INTEGER)");
            statement.executeUpdate("CREATE TABLE land_members(land_id TEXT,player_uuid TEXT,role TEXT)");
            statement.executeUpdate("CREATE TABLE transactions(id TEXT PRIMARY KEY,idempotency_key TEXT,player_uuid TEXT,land_id TEXT,transaction_type TEXT,amount REAL,status TEXT,created_at INTEGER,completed_at INTEGER,failure_reason TEXT)");
            statement.executeUpdate("CREATE TABLE land_history(id INTEGER PRIMARY KEY,land_id TEXT,player_uuid TEXT,action TEXT,details TEXT,created_at INTEGER)");
            statement.executeUpdate("INSERT INTO land_history VALUES(1,'plot1','p','CREATE','',100)");
            statement.executeUpdate("CREATE TABLE audit_log(id TEXT PRIMARY KEY,actor_uuid TEXT,action TEXT,subject TEXT,details TEXT,created_at INTEGER)");
            statement.executeUpdate("INSERT INTO audit_log VALUES('a','p','CREATE','plot1','',100)");

            String json = BackupManager.exportJson(connection);
            assertTrue(json.contains("plot1"));
            assertTrue(json.contains("\"rentals\":[{\"id\":\"r1\""));
            assertEquals(2, BackupManager.purgeAudit(connection, 200));
        }
    }
}
