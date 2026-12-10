package vn.valoria.land.gui.item;

import vn.valoria.land.gui.action.GuiAction;
import vn.valoria.land.gui.expr.ExpressionEngine;

import java.util.List;
import java.util.Map;

public final class MenuItemDefinition {
    public record LoreLine(String text, ExpressionEngine.CompiledExpression showIf) {}

    public record StateVariant(
            String itemSpec,
            String fallbackMaterial,
            String name,
            List<LoreLine> lore,
            Integer customModelData,
            boolean glow,
            boolean hideFlags
    ) {}

    private final String id;
    private final String itemType; // normal | toggle | cycle | land-slot
    private final String bind;
    private final List<Integer> slots;
    private final int priority;
    private final StateVariant primary;
    private final Map<String, StateVariant> states;
    private final ExpressionEngine.CompiledExpression viewRequirement;
    private final ExpressionEngine.CompiledExpression clickRequirement;
    private final List<GuiAction> clickDenyActions;
    private final Map<String, List<GuiAction>> actionsByClick;
    private final int amount;
    private final String dyedColor;
    private final boolean unbreakable;
    private final String itemModel;

    public MenuItemDefinition(
            String id, String itemType, String bind, List<Integer> slots, int priority,
            StateVariant primary, Map<String, StateVariant> states,
            ExpressionEngine.CompiledExpression viewRequirement,
            ExpressionEngine.CompiledExpression clickRequirement,
            List<GuiAction> clickDenyActions,
            Map<String, List<GuiAction>> actionsByClick,
            int amount, String dyedColor, boolean unbreakable, String itemModel) {
        this.id = id;
        this.itemType = itemType;
        this.bind = bind;
        this.slots = List.copyOf(slots);
        this.priority = priority;
        this.primary = primary;
        this.states = states == null ? Map.of() : Map.copyOf(states);
        this.viewRequirement = viewRequirement;
        this.clickRequirement = clickRequirement;
        this.clickDenyActions = clickDenyActions == null ? List.of() : List.copyOf(clickDenyActions);
        this.actionsByClick = actionsByClick == null ? Map.of() : Map.copyOf(actionsByClick);
        this.amount = Math.max(1, Math.min(amount, 64));
        this.dyedColor = dyedColor;
        this.unbreakable = unbreakable;
        this.itemModel = itemModel;
    }

    public String id() { return id; }
    public String itemType() { return itemType; }
    public String bind() { return bind; }
    public List<Integer> slots() { return slots; }
    public int priority() { return priority; }
    public StateVariant primary() { return primary; }
    public Map<String, StateVariant> states() { return states; }
    public ExpressionEngine.CompiledExpression viewRequirement() { return viewRequirement; }
    public ExpressionEngine.CompiledExpression clickRequirement() { return clickRequirement; }
    public List<GuiAction> clickDenyActions() { return clickDenyActions; }
    public Map<String, List<GuiAction>> actionsByClick() { return actionsByClick; }
    public int amount() { return amount; }
    public String dyedColor() { return dyedColor; }
    public boolean unbreakable() { return unbreakable; }
    public String itemModel() { return itemModel; }
}
