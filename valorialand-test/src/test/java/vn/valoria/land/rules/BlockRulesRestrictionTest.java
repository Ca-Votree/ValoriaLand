package vn.valoria.land.rules;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockRuleAction;
import vn.valoria.land.api.model.LandRole;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockRulesRestrictionTest {
    @Test
    void landRestrictionsDenyAcrossAllActionsWithoutReplacingExistingRules() {
        BlockKeyRegistry registry = new BlockKeyRegistry();
        registry.registerVanillaMaterials(List.of("STONE", "DIRT"));
        BlockRulesService service = new BlockRulesService(
                registry, new ProviderRegistry(registry), Logger.getLogger(getClass().getName()));

        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("block-rules.default-mode", "ALLOW_ALL");
        defaults.set("block-rules.evaluation", "FIRST_MATCH");
        defaults.set("block-rules.default.break.mode", "WHITELIST");
        defaults.set("block-rules.default.break.list", List.of("stone"));
        Map<String, String> landRules = Map.of("plot_one", """
                break:
                  mode: BLACKLIST
                  list:
                    - dirt
                restrict:
                  break:
                    - stone
                  place:
                    - stone
                  interact:
                    - stone
                  container:
                    - stone
                """);
        service.configureSources(
                () -> defaults,
                Map::of,
                () -> landRules,
                ignored -> "residential",
                ignored -> "world");

        assertTrue(service.reloadSync());
        for (BlockRuleAction action : List.of(BlockRuleAction.BREAK, BlockRuleAction.PLACE,
                BlockRuleAction.INTERACT, BlockRuleAction.CONTAINER)) {
            assertFalse(service.evaluate(null, "plot_one", LandRole.VISITOR, action,
                    BlockKey.vanilla("stone")).allowed(), action + " must honor the land restriction");
        }
        assertTrue(service.evaluate(null, "plot_one", LandRole.VISITOR, BlockRuleAction.PLACE,
                BlockKey.vanilla("dirt")).allowed());
        assertFalse(service.evaluate(null, "plot_one", LandRole.VISITOR, BlockRuleAction.BREAK,
                BlockKey.vanilla("dirt")).allowed());
    }
}
