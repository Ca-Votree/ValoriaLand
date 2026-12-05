package vn.valoria.land.api;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

public interface LandTypeAPI {
    Set<String> getTypes();
    CompletableFuture<Boolean> reload();
}
