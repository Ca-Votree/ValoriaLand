package vn.valoria.land.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Database access surface used by asynchronous repositories. */
public interface AsyncDatabase {
    Connection getConnection() throws SQLException;
    <T> CompletableFuture<T> supplyAsync(Supplier<T> task);

    default CompletableFuture<Void> runAsync(Runnable task) {
        return supplyAsync(() -> {
            task.run();
            return null;
        });
    }
}
