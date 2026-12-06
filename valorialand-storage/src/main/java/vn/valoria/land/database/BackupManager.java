package vn.valoria.land.database;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class BackupManager {
    private static final AtomicLong BACKUP_SEQUENCE = new AtomicLong();
    private static final String MANIFEST_PATH = "META-INF/valorialand-backup.properties";
    private static final List<String> EXPORT_TABLES = List.of(
            "lands", "land_geometry", "rentals", "ownerships", "land_transfers",
            "land_members", "transactions", "land_history", "audit_log");

    private BackupManager() {
    }

    public static File createBackup(Path pluginDirectory, Path backupDirectory, int keepCount) throws IOException {
        Path root = pluginDirectory.toAbsolutePath().normalize();
        Path backups = backupDirectory.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IOException("Plugin directory does not exist: " + root);
        }
        if (backups.equals(root) || root.startsWith(backups)) {
            throw new IOException("Backup directory must not contain the plugin directory");
        }
        if (keepCount < 1) {
            throw new IllegalArgumentException("Backup retention count must be at least one");
        }
        Files.createDirectories(backups);
        String name = "valorialand-" + Instant.now().toEpochMilli()
                + "-" + BACKUP_SEQUENCE.incrementAndGet() + ".zip";
        File archive = backups.resolve(name).toFile();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            addDirectory(zip, root, root, backups);
            zip.putNextEntry(new ZipEntry(MANIFEST_PATH));
            zip.write(("schema-version=" + SchemaMigrator.CURRENT_VERSION + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException exception) {
            Files.deleteIfExists(archive.toPath());
            throw exception;
        }
        prune(backups, keepCount);
        return archive;
    }

    public static void validateArchive(Path archive) throws IOException {
        Properties manifest = new Properties();
        boolean foundManifest = false;
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals(MANIFEST_PATH)) {
                    manifest.load(zip);
                    foundManifest = true;
                } else if (!entry.isDirectory()) {
                    validateEntry(entry.getName(), archive.getParent());
                }
            }
        }
        if (!foundManifest) {
            throw new IOException("Backup manifest is missing");
        }
        int version;
        try {
            version = Integer.parseInt(manifest.getProperty("schema-version", ""));
        } catch (NumberFormatException exception) {
            throw new IOException("Backup schema version is invalid", exception);
        }
        if (version != SchemaMigrator.CURRENT_VERSION) {
            throw new IOException("Backup schema version " + version
                    + " is incompatible with supported version " + SchemaMigrator.CURRENT_VERSION);
        }
    }

    public static void restoreBackup(Path pluginDirectory, Path archive) throws IOException {
        validateArchive(archive);
        Path root = pluginDirectory.toAbsolutePath().normalize();
        Files.createDirectories(root);
        Path staging = Files.createTempDirectory(root.getParent(), "valorialand-restore-");
        try {
            try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive))) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory() || entry.getName().equals(MANIFEST_PATH)) continue;
                    Path relative = validateEntry(entry.getName(), root);
                    Path staged = staging.resolve(relative).normalize();
                    Files.createDirectories(staged.getParent());
                    Files.copy(zip, staged, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            copyDirectory(staging, root);
        } finally {
            deleteDirectory(staging);
        }
    }

    public static String exportJson(Connection connection) throws SQLException {
        List<String> tables = new ArrayList<>();
        for (String table : EXPORT_TABLES) {
            tables.add(json(table) + ":" + exportTable(connection, table));
        }
        return "{\"schemaVersion\":" + SchemaMigrator.CURRENT_VERSION + ","
                + String.join(",", tables) + "}";
    }

    public static int purgeAudit(Connection connection, long olderThanEpochMillis) throws SQLException {
        int removed = 0;
        try (PreparedStatement history = connection.prepareStatement(
                "DELETE FROM land_history WHERE created_at < ?")) {
            history.setLong(1, olderThanEpochMillis);
            removed += history.executeUpdate();
        }
        try (PreparedStatement audit = connection.prepareStatement(
                "DELETE FROM audit_log WHERE created_at < ?")) {
            audit.setLong(1, olderThanEpochMillis);
            removed += audit.executeUpdate();
        }
        return removed;
    }

    private static void addDirectory(ZipOutputStream zip, Path root, Path directory,
                                     Path excludedDirectory) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                Path normalized = path.toAbsolutePath().normalize();
                if (normalized.startsWith(excludedDirectory)) continue;
                if (Files.isSymbolicLink(path)) continue;
                if (Files.isDirectory(path)) continue;
                Path relative = root.relativize(path).normalize();
                String entryName = relative.toString().replace(File.separatorChar, '/');
                if (entryName.equals(MANIFEST_PATH)) continue;
                zip.putNextEntry(new ZipEntry(entryName));
                try (InputStream input = Files.newInputStream(path)) {
                    input.transferTo(zip);
                }
                zip.closeEntry();
            }
        }
    }

    private static String exportTable(Connection connection, String table) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM " + table);
             ResultSet result = statement.executeQuery()) {
            ResultSetMetaData metadata = result.getMetaData();
            int columns = metadata.getColumnCount();
            while (result.next()) {
                List<String> values = new ArrayList<>(columns);
                for (int column = 1; column <= columns; column++) {
                    values.add(json(metadata.getColumnLabel(column)) + ":"
                            + jsonValue(result.getObject(column)));
                }
                rows.add("{" + String.join(",", values) + "}");
            }
        }
        return "[" + String.join(",", rows) + "]";
    }

    private static String jsonValue(Object value) throws SQLException {
        if (value == null) return "null";
        if (value instanceof Number number) {
            if ((number instanceof Double || number instanceof Float)
                    && !Double.isFinite(number.doubleValue())) {
                throw new SQLException("Cannot export a non-finite numeric database value");
            }
            return number.toString();
        }
        if (value instanceof Boolean bool) return bool.toString();
        if (value instanceof byte[] bytes) {
            return json(java.util.Base64.getEncoder().encodeToString(bytes));
        }
        return json(value.toString());
    }

    private static Path validateEntry(String entryName, Path base) throws IOException {
        String portableName = entryName.replace('\\', '/');
        Path relative = Paths.get(portableName).normalize();
        if (relative.toString().isEmpty() || relative.isAbsolute() || relative.startsWith("..")) {
            throw new IOException("Backup contains an invalid path: " + entryName);
        }
        if (base != null && !base.toAbsolutePath().normalize().resolve(relative).normalize()
                .startsWith(base.toAbsolutePath().normalize())) {
            throw new IOException("Backup contains an invalid path: " + entryName);
        }
        return relative;
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(source)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                if (Files.isDirectory(path)) continue;
                Path destination = target.resolve(source.relativize(path)).normalize();
                rejectSymbolicLinkAncestors(target, destination);
                Files.createDirectories(destination.getParent());
                Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void rejectSymbolicLinkAncestors(Path root, Path target) throws IOException {
        Path current = root;
        for (Path part : root.relativize(target)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Restore target contains a symbolic link: " + current);
            }
        }
    }

    private static void deleteDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void prune(Path backupDirectory, int keepCount) throws IOException {
        if (keepCount <= 0) return;
        List<Path> archives;
        try (java.util.stream.Stream<Path> files = Files.list(backupDirectory)) {
            archives = files.filter(path -> path.getFileName().toString().endsWith(".zip")
                            && path.getFileName().toString().startsWith("valorialand-"))
                    .sorted((left, right) -> right.getFileName().toString()
                            .compareTo(left.getFileName().toString()))
                    .collect(java.util.stream.Collectors.toList());
        }
        for (int index = keepCount; index < archives.size(); index++) {
            Files.deleteIfExists(archives.get(index));
        }
    }

    private static String json(String value) {
        if (value == null) return "null";
        StringBuilder escaped = new StringBuilder("\"");
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format(Locale.ROOT, "\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }
}
