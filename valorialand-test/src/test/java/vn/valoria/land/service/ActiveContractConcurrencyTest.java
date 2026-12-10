package vn.valoria.land.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.valoria.land.database.SchemaMigrator;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActiveContractConcurrencyTest {
    @Test
    void databaseAllowsOnlyOneConcurrentActiveContractPerLand(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("active-contract-race.db");
        String jdbcUrl = "jdbc:sqlite:" + file.toAbsolutePath();
        try (Connection connection = DriverManager.getConnection(jdbcUrl)) {
            SchemaMigrator.migrate(connection);
        }

        int contenders = 24;
        CountDownLatch ready = new CountDownLatch(contenders);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(contenders);
        try {
            List<Future<Boolean>> outcomes = new ArrayList<>();
            for (int index = 0; index < contenders; index++) {
                int contender = index;
                outcomes.add(workers.submit(() -> {
                    try (Connection connection = DriverManager.getConnection(jdbcUrl)) {
                        try (var pragma = connection.createStatement()) {
                            pragma.execute("PRAGMA busy_timeout=5000");
                        }
                        ready.countDown();
                        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Race did not start");
                        connection.setAutoCommit(false);
                        try (PreparedStatement insert = connection.prepareStatement("""
                                INSERT INTO land_active_contracts(land_id,contract_type,contract_id,state,tx_id)
                                VALUES(?,'RENTAL',?,'RESERVED',?)
                                """)) {
                            insert.setString(1, "shared-land");
                            insert.setString(2, UUID.randomUUID().toString());
                            insert.setString(3, UUID.randomUUID().toString());
                            insert.executeUpdate();
                            connection.commit();
                            return true;
                        } catch (java.sql.SQLException exception) {
                            connection.rollback();
                            if (exception.getErrorCode() == 19) return false;
                            throw exception;
                        }
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS), "All contenders should reach the start barrier");
            start.countDown();
            int successes = 0;
            for (Future<Boolean> outcome : outcomes) {
                if (outcome.get(10, TimeUnit.SECONDS)) successes++;
            }
            assertEquals(1, successes);
        } finally {
            start.countDown();
            workers.shutdownNow();
        }

        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM land_active_contracts WHERE land_id='shared-land'");
             ResultSet result = statement.executeQuery()) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
    }
}
