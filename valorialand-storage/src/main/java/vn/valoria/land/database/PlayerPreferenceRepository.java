package vn.valoria.land.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class PlayerPreferenceRepository {
    public record Preferences(UUID playerId, String language, String guiTheme, boolean autoRenew) {}

    private final AsyncDatabase database;

    public PlayerPreferenceRepository(AsyncDatabase database) {
        this.database = database;
    }

    public CompletableFuture<Optional<Preferences>> find(UUID playerId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM player_preferences WHERE player_uuid=?")) {
                stmt.setString(1, playerId.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new Preferences(
                            playerId,
                            rs.getString("language"),
                            rs.getString("gui_theme"),
                            rs.getBoolean("auto_renew")));
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> save(Preferences prefs) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                int updated;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE player_preferences SET language=?, gui_theme=?, auto_renew=? WHERE player_uuid=?")) {
                    update.setString(1, prefs.language());
                    update.setString(2, prefs.guiTheme());
                    update.setBoolean(3, prefs.autoRenew());
                    update.setString(4, prefs.playerId().toString());
                    updated = update.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO player_preferences(player_uuid, language, gui_theme, auto_renew) VALUES(?,?,?,?)")) {
                        insert.setString(1, prefs.playerId().toString());
                        insert.setString(2, prefs.language());
                        insert.setString(3, prefs.guiTheme());
                        insert.setBoolean(4, prefs.autoRenew());
                        insert.executeUpdate();
                    }
                }
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }
}
