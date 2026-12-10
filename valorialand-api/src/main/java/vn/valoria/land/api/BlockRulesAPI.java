package vn.valoria.land.api;

import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockRuleAction;
import vn.valoria.land.api.model.BlockRuleDecision;
import vn.valoria.land.api.model.LandRole;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface BlockRulesAPI {
    BlockRuleDecision evaluate(UUID player, String landId, LandRole role, BlockRuleAction action, BlockKey blockKey);

    CompletableFuture<Boolean> reload();
}
