package vn.valoria.land.gui.action;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Whitelisted GUI action definitions (spec section 20) with requirement + then/else chains.
 */
public final class GuiAction {
    public enum Type {
        OPEN_MENU, CLOSE_MENU, NEXT_PAGE, PREVIOUS_PAGE, REFRESH_MENU, OPEN_CONFIRMATION,
        SEND_MESSAGE, SEND_TITLE, SEND_ACTIONBAR, PLAY_SOUND,
        SELECT_LANGUAGE, SELECT_LAND_TYPE, CYCLE_FILTER, SET_SORT, SET_VARIABLE,
        RENT_LAND, RENEW_RENTAL, PURCHASE_LAND, SELL_LAND, ABANDON_LAND,
        TRANSFER_LAND, ACCEPT_TRANSFER, REJECT_TRANSFER,
        ADD_MEMBER, REMOVE_MEMBER, TOGGLE_PERMISSION,
        CREATE_LAND, EDIT_LAND, DELETE_LAND, ENABLE_LAND, DISABLE_LAND, UNLOCK_LAND,
        TELEPORT_PREVIEW, TELEPORT_TO_LAND, SHOW_BORDER, DELAY,
        BLOCKRULE_ADD, BLOCKRULE_REMOVE, BLOCKRULE_SET_MODE, BLOCKRULE_APPLY_PRESET,
        RUN_PLAYER_COMMAND, RUN_CONSOLE_COMMAND
    }

    public static final Set<String> DANGEROUS_COMMANDS = Set.of("op", "deop", "stop", "reload", "lp", "luckperms", "pex");

    private final Type type;
    private final Map<String, Object> params;
    private final String requirement;
    private final List<GuiAction> thenActions;
    private final List<GuiAction> elseActions;

    public GuiAction(Type type, Map<String, Object> params, String requirement,
                     List<GuiAction> thenActions, List<GuiAction> elseActions) {
        this.type = type;
        this.params = params == null ? Map.of() : Map.copyOf(params);
        this.requirement = requirement;
        this.thenActions = thenActions == null ? List.of() : List.copyOf(thenActions);
        this.elseActions = elseActions == null ? List.of() : List.copyOf(elseActions);
    }

    public Type type() { return type; }
    public Map<String, Object> params() { return params; }
    public String requirement() { return requirement; }
    public List<GuiAction> thenActions() { return thenActions; }
    public List<GuiAction> elseActions() { return elseActions; }

    public String param(String key, String fallback) {
        Object v = params.get(key);
        return v == null ? fallback : v.toString();
    }

    public int paramInt(String key, int fallback) {
        Object v = params.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v == null) return fallback;
        try { return Integer.parseInt(v.toString()); } catch (NumberFormatException e) { return fallback; }
    }

    public static Type parseType(String raw) {
        if (raw == null) throw new IllegalArgumentException("Action type is null");
        return Type.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
    }

    public static boolean isSafeCommand(String commandLine, List<String> allowedPrefixes) {
        if (commandLine == null || commandLine.isBlank()) return false;
        if (commandLine.contains("{") && commandLine.contains("}")) return false; // prevent player input interpolation
        String first = commandLine.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (first.startsWith("/")) first = first.substring(1);
        if (DANGEROUS_COMMANDS.contains(first)) return false;
        if (allowedPrefixes == null || allowedPrefixes.isEmpty()) return true;
        return allowedPrefixes.stream().anyMatch(first::equalsIgnoreCase);
    }
}
