package vn.valoria.land.api.model;

public record BlockRuleDecision(
        boolean allowed,
        String ruleSource,
        String reason,
        boolean auditOnly
) {
    public static BlockRuleDecision allow(String source, String reason) {
        return new BlockRuleDecision(true, source, reason, false);
    }

    public static BlockRuleDecision deny(String source, String reason, boolean auditOnly) {
        return new BlockRuleDecision(auditOnly, source, reason, auditOnly);
    }
}
