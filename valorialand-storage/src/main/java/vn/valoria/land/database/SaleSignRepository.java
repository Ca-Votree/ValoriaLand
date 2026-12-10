package vn.valoria.land.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class SaleSignRepository {
    public record SaleSignRecord(String worldName, int x, int y, int z, String landId) {}

    private final AsyncDatabase database;

    public SaleSignRepository(AsyncDatabase database) {
        this.database = database;
    }

    public CompletableFuture<Void> save(SaleSignRecord sign) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                int updated;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE sale_signs SET land_id=? WHERE world_name=? AND x=? AND y=? AND z=?")) {
                    update.setString(1, sign.landId());
                    update.setString(2, sign.worldName());
                    update.setInt(3, sign.x());
                    update.setInt(4, sign.y());
                    update.setInt(5, sign.z());
                    updated = update.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO sale_signs(world_name,x,y,z,land_id) VALUES(?,?,?,?,?)")) {
                        insert.setString(1, sign.worldName());
                        insert.setInt(2, sign.x());
                        insert.setInt(3, sign.y());
                        insert.setInt(4, sign.z());
                        insert.setString(5, sign.landId());
                        insert.executeUpdate();
                    }
                }
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Optional<String>> findLandAt(String worldName, int x, int y, int z) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT land_id FROM sale_signs WHERE world_name=? AND x=? AND y=? AND z=?")) {
                stmt.setString(1, worldName);
                stmt.setInt(2, x);
                stmt.setInt(3, y);
                stmt.setInt(4, z);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(rs.getString("land_id")) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<SaleSignRecord>> findByLand(String landId) {
        return database.supplyAsync(() -> {
            List<SaleSignRecord> signs = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT world_name,x,y,z,land_id FROM sale_signs WHERE land_id=?")) {
                stmt.setString(1, landId);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        signs.add(new SaleSignRecord(rs.getString("world_name"),
                                rs.getInt("x"), rs.getInt("y"), rs.getInt("z"), rs.getString("land_id")));
                    }
                }
                return List.copyOf(signs);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> delete(String worldName, int x, int y, int z) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "DELETE FROM sale_signs WHERE world_name=? AND x=? AND y=? AND z=?")) {
                stmt.setString(1, worldName);
                stmt.setInt(2, x);
                stmt.setInt(3, y);
                stmt.setInt(4, z);
                stmt.executeUpdate();
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }
}
