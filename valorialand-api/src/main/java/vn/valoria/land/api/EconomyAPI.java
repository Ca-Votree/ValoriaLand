package vn.valoria.land.api;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface EconomyAPI {
    CompletableFuture<Boolean> withdraw(UUID player, double amount, String idempotencyKey);
    CompletableFuture<Boolean> deposit(UUID player, double amount, String idempotencyKey);
}
