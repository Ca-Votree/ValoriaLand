package vn.valoria.land.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * Implements single-server lock (D-04) via the server_lock table so two servers never silently share one DB.
 */
public final class ServerLockManager {
    private final AsyncDatabase database;
    private final String instanceToken = UUID.randomUUID().toString();
    private volatile String activeServerId;

    public ServerLockManager(AsyncDatabase database) {
        this.database = database;
    }

    public boolean acquire(String serverId, long staleThresholdMillis) throws SQLException {
        String id = serverId + "#" + instanceToken;
        long now = Instant.now().toEpochMilli();
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT server_id, acquired_at FROM server_lock WHERE id=1")) {
                    try (ResultSet rs = select.executeQuery()) {
                        if (rs.next()) {
                            String existing = rs.getString("server_id");
                            long acquiredAt = rs.getLong("acquired_at");
                            if (!id.equals(existing) && (now - acquiredAt) < staleThresholdMillis) {
                                connection.rollback();
                                return false;
                            }
                            try (PreparedStatement update = connection.prepareStatement(
                                    "UPDATE server_lock SET server_id=?, acquired_at=? WHERE id=1")) {
                                update.setString(1, id);
                                update.setLong(2, now);
                                update.executeUpdate();
                            }
                            connection.commit();
                            activeServerId = id;
                            return true;
                        }
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO server_lock(id, server_id, acquired_at) VALUES(1, ?, ?)")) {
                    insert.setString(1, id);
                    insert.setLong(2, now);
                    insert.executeUpdate();
                }
                connection.commit();
                activeServerId = id;
                return true;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    public void forceAcquire(String serverId) throws SQLException {
        String id = serverId + "#" + instanceToken;
        long now = Instant.now().toEpochMilli();
        try (Connection connection = database.getConnection()) {
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM server_lock WHERE id=1");
                 PreparedStatement insert = connection.prepareStatement(
                         "INSERT INTO server_lock(id, server_id, acquired_at) VALUES(1, ?, ?)")) {
                delete.executeUpdate();
                insert.setString(1, id);
                insert.setLong(2, now);
                insert.executeUpdate();
            }
            activeServerId = id;
        }
    }

    public void heartbeat() {
        String id = activeServerId;
        if (id == null) return;
        try (Connection connection = database.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE server_lock SET acquired_at=? WHERE id=1 AND server_id=?")) {
            update.setLong(1, Instant.now().toEpochMilli());
            update.setString(2, id);
            update.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public void release() {
        String id = activeServerId;
        if (id == null) return;
        try (Connection connection = database.getConnection();
             PreparedStatement delete = connection.prepareStatement(
                     "DELETE FROM server_lock WHERE id=1 AND server_id=?")) {
            delete.setString(1, id);
            delete.executeUpdate();
            activeServerId = null;
        } catch (SQLException ignored) {
        }
    }
}
