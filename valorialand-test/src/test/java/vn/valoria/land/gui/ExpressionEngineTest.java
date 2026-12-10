package vn.valoria.land.gui;

import org.junit.jupiter.api.Test;
import vn.valoria.land.gui.expr.ExpressionEngine;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExpressionEngineTest {
    private final ExpressionEngine.EvalContext context = new ExpressionEngine.EvalContext() {
        private final Map<String, Object> values = Map.of(
                "status", "AVAILABLE", "player.lands_rented", 1, "limit.rent", 2,
                "balance", 125.0, "rent_price", 100.0);

        @Override public Object variable(String name) { return values.get(name); }
        @Override public boolean hasPermission(String node) { return "valorialand.rent".equals(node); }
        @Override public boolean hasItem(String name) { return "DIAMOND".equals(name); }
        @Override public boolean isMine() { return false; }
        @Override public boolean isAdmin() { return true; }
        @Override public String resolvePlaceholder(String placeholder) { return "ready"; }
    };

    @Test
    void evaluatesAppendixBComparisonsFunctionsAndPrecedence() {
        assertTrue(ExpressionEngine.compile("status == AVAILABLE && player.lands_rented < limit.rent")
                .evaluate(context));
        assertTrue(ExpressionEngine.compile("balance >= rent_price && permission valorialand.rent")
                .evaluate(context));
        assertTrue(ExpressionEngine.compile("has-item DIAMOND && is_admin && !is_mine")
                .evaluate(context));
        assertTrue(ExpressionEngine.compile("false || true && placeholder %land% == 'ready'")
                .evaluate(context));
        assertFalse(ExpressionEngine.compile("status != AVAILABLE || player.lands_rented >= limit.rent")
                .evaluate(context));
    }

    @Test
    void rejectsUnknownVariablesWhileCompiling() {
        assertThrows(IllegalArgumentException.class,
                () -> ExpressionEngine.compile("player.private_balance > 0"));
        assertThrows(IllegalArgumentException.class,
                () -> ExpressionEngine.compile("balance >>> 0"));
    }

    @Test
    void enforcesLengthLimitAtTheBoundary() {
        String atLimit = "\"" + "x".repeat(ExpressionEngine.MAX_LENGTH - 2) + "\"";
        String overLimit = "\"" + "x".repeat(ExpressionEngine.MAX_LENGTH - 1) + "\"";
        assertTrue(ExpressionEngine.compile(atLimit).evaluate(context));
        assertThrows(IllegalArgumentException.class, () -> ExpressionEngine.compile(overLimit));
    }

    @Test
    void allowsSixteenNestedGroupsAndRejectsSeventeen() {
        String atLimit = "(".repeat(ExpressionEngine.MAX_DEPTH) + "true"
                + ")".repeat(ExpressionEngine.MAX_DEPTH);
        String overLimit = "(".repeat(ExpressionEngine.MAX_DEPTH + 1) + "true"
                + ")".repeat(ExpressionEngine.MAX_DEPTH + 1);
        assertTrue(ExpressionEngine.compile(atLimit).evaluate(context));
        assertThrows(IllegalArgumentException.class, () -> ExpressionEngine.compile(overLimit));
    }
}
