package vn.valoria.land.database;

import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseExecutorTest {
    @Test
    void closeTerminatesWorkersAndRejectsNewTasks() throws Exception {
        DatabaseExecutor executor = new DatabaseExecutor();
        assertEquals("complete", executor.supplyAsync(() -> "complete").get(5, TimeUnit.SECONDS));

        executor.close();

        assertTrue(executor.isTerminated());
        assertThrows(ExecutionException.class,
                () -> executor.supplyAsync(() -> "late").get(1, TimeUnit.SECONDS));
    }
}