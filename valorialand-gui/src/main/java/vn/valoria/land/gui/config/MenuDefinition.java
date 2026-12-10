package vn.valoria.land.gui.config;

import vn.valoria.land.gui.action.GuiAction;
import vn.valoria.land.gui.expr.ExpressionEngine;
import vn.valoria.land.gui.item.MenuItemDefinition;

import java.util.List;
import java.util.Map;

public record MenuDefinition(
        String id,
        String title,
        Map<String, String> titleStates,
        String titleFont,
        String bedrockTitle,
        int rows,
        int updateIntervalTicks,
        String guiType,
        ExpressionEngine.CompiledExpression openRequirement,
        List<GuiAction> openActions,
        List<GuiAction> closeActions,
        CollectionDefinition collection,
        Map<String, MenuItemDefinition> items
) {
    public record CollectionDefinition(
            String source,
            List<Integer> slots,
            List<String> defaultStatusFilter,
            String defaultTypeFilter,
            String defaultSort,
            String entryItemId,
            String iconSource,
            Map<String, List<GuiAction>> actionsByClick
    ) {}
}
