package vn.valoria.land.rules;

import org.bukkit.entity.Player;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class RuleEngine {
    public interface Condition {
        boolean check(Player player, String landId);
        String failureKey();
    }

    private final Map<String, Condition> conditions = new ConcurrentHashMap<>();

    public void register(String id, Condition condition) {
        conditions.put(id, condition);
    }

    public boolean test(Player player, String landId, Iterable<String> ids) {
        for (String id : ids) {
            Condition condition = conditions.get(id);
            if (condition != null && !condition.check(player, landId)) return false;
        }
        return true;
    }
}
