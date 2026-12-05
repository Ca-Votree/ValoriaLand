package vn.valoria.land.api;

import vn.valoria.land.api.model.Transaction;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface TransactionAPI {
    CompletableFuture<Transaction> find(UUID transactionId);
    CompletableFuture<Boolean> refund(UUID transactionId);
}
