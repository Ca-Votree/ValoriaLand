package vn.valoria.land.gui.config;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import vn.valoria.land.gui.action.GuiAction;
import vn.valoria.land.gui.expr.ExpressionEngine;
import vn.valoria.land.gui.item.MenuItemDefinition;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Loads, merges templates/components, and validates GUI YAML definitions atomically (spec section 21-22).
 */
public final class GuiConfigLoader {
    public record GlobalSettings(
            Material fallbackItem,
            String bedrockMode,
            boolean allowCommandActions,
            List<String> allowedCommands,
            String reloadAction,
            String defaultSound
    ) {
        public static GlobalSettings defaults() {
            return new GlobalSettings(Material.STONE, "auto", false, List.of(), "RERENDER", "UI_BUTTON_CLICK");
        }
    }

    public record ValidationReport(List<String> errors, List<String> warnings) {
        public boolean isValid() { return errors.isEmpty(); }
    }

    public record RegistrySnapshot(
            GlobalSettings global,
            Map<String, MenuDefinition> menus,
            ValidationReport report
    ) {}

    public RegistrySnapshot loadFromDirectory(Path guiRoot) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        GlobalSettings global = loadGlobal(guiRoot.resolve("_global.yml"), warnings);

        Map<String, YamlConfiguration> templates = loadYamlFolder(guiRoot.resolve("_templates"), errors);
        Map<String, YamlConfiguration> components = loadYamlFolder(guiRoot.resolve("_components"), errors);
        Map<String, YamlConfiguration> rawMenus = new LinkedHashMap<>();

        if (Files.isDirectory(guiRoot)) {
            try (var stream = Files.list(guiRoot)) {
                for (Path file : stream.toList()) {
                    String name = file.getFileName().toString();
                    if (!Files.isRegularFile(file) || !name.endsWith(".yml") || name.startsWith("_")
                            || name.equals("menu.yml")) {
                        continue;
                    }
                    YamlConfiguration cfg = new YamlConfiguration();
                    try {
                        cfg.load(file.toFile());
                        rawMenus.put(name.substring(0, name.length() - 4), cfg);
                    } catch (IOException | InvalidConfigurationException e) {
                        errors.add("gui/" + name + ": YAML syntax error: " + e.getMessage());
                    }
                }
            } catch (IOException e) {
                errors.add("gui/: could not scan directory: " + e.getMessage());
            }
        }

        Map<String, MenuDefinition> parsedMenus = new LinkedHashMap<>();
        for (Map.Entry<String, YamlConfiguration> entry : rawMenus.entrySet()) {
            String fileId = entry.getKey();
            MenuDefinition def = parseMenu("gui/" + fileId + ".yml", fileId, entry.getValue(),
                    templates, components, new HashSet<>(), errors, warnings);
            if (def != null) {
                parsedMenus.put(def.id().toLowerCase(Locale.ROOT), def);
            }
        }

        // Cross-menu validation: target menu IDs exist
        for (MenuDefinition menu : parsedMenus.values()) {
            for (MenuItemDefinition item : menu.items().values()) {
                for (List<GuiAction> list : item.actionsByClick().values()) {
                    validateActionTargets(menu.id(), item.id(), list, parsedMenus.keySet(), warnings);
                }
            }
        }

        return new RegistrySnapshot(global, Map.copyOf(parsedMenus),
                new ValidationReport(List.copyOf(errors), List.copyOf(warnings)));
    }

    private GlobalSettings loadGlobal(Path file, List<String> warnings) {
        if (!Files.isRegularFile(file)) return GlobalSettings.defaults();
        YamlConfiguration yml = new YamlConfiguration();
        try {
            yml.load(file.toFile());
        } catch (Exception e) {
            warnings.add("gui/_global.yml: failed to parse (" + e.getMessage() + "), using defaults");
            return GlobalSettings.defaults();
        }
        String fbRaw = yml.getString("fallback-item", "STONE");
        Material fb = Material.matchMaterial(fbRaw == null ? "STONE" : fbRaw);
        if (fb == null) fb = Material.STONE;
        return new GlobalSettings(
                fb,
                yml.getString("bedrock-mode", "auto").toLowerCase(Locale.ROOT),
                yml.getBoolean("allow-command-actions", false),
                yml.getStringList("allowed-commands"),
                yml.getString("reload-action", "RERENDER").toUpperCase(Locale.ROOT),
                yml.getString("sound", "UI_BUTTON_CLICK"));
    }

    private Map<String, YamlConfiguration> loadYamlFolder(Path dir, List<String> errors) {
        Map<String, YamlConfiguration> map = new LinkedHashMap<>();
        if (!Files.isDirectory(dir)) return map;
        try (var stream = Files.list(dir)) {
            for (Path file : stream.toList()) {
                String name = file.getFileName().toString();
                if (!Files.isRegularFile(file) || !name.endsWith(".yml")) continue;
                YamlConfiguration yml = new YamlConfiguration();
                try {
                    yml.load(file.toFile());
                    map.put(name.substring(0, name.length() - 4).toLowerCase(Locale.ROOT), yml);
                } catch (Exception e) {
                    errors.add(dir.getFileName() + "/" + name + ": YAML syntax error: " + e.getMessage());
                }
            }
        } catch (IOException ignored) {}
        return map;
    }

    private MenuDefinition parseMenu(
            String fileLabel, String fallbackId, YamlConfiguration raw,
            Map<String, YamlConfiguration> templates, Map<String, YamlConfiguration> components,
            Set<String> visitedTemplates, List<String> errors, List<String> warnings) {
        ConfigurationSection menuSec = raw.isConfigurationSection("menu") ? raw.getConfigurationSection("menu") : raw;
        if (menuSec == null) {
            errors.add(fileLabel + ": missing 'menu' section");
            return null;
        }

        // Resolve extends chain with cycle detection
        YamlConfiguration merged = new YamlConfiguration();
        String extendsName = menuSec.getString("extends");
        if (extendsName != null && !extendsName.isBlank()) {
            mergeTemplateChain(fileLabel + " -> menu.extends", extendsName.toLowerCase(Locale.ROOT),
                    templates, merged, new LinkedHashSet<>(), errors);
        }
        copySection(menuSec, merged);

        String id = merged.getString("id", fallbackId);
        int rows = Math.min(Math.max(merged.getInt("rows", 6), 1), 6);
        String title = merged.getString("title", "<gold>" + id);
        String bedrockTitle = merged.getString("bedrock-title", title);
        String titleFont = merged.getString("title-font", "");
        String guiType = merged.getString("gui-type", "CHEST").toUpperCase(Locale.ROOT);
        int updateInterval = merged.getInt("update-interval", 0);
        if (updateInterval > 0 && updateInterval < 10) {
            warnings.add(fileLabel + " -> menu.update-interval: clamped to minimum 10 ticks");
            updateInterval = 10;
        }

        Map<String, String> titleStates = new LinkedHashMap<>();
        ConfigurationSection tsSec = merged.getConfigurationSection("title-states");
        if (tsSec != null) {
            for (String k : tsSec.getKeys(false)) titleStates.put(k.toUpperCase(Locale.ROOT), tsSec.getString(k, title));
        }

        ExpressionEngine.CompiledExpression openReq = parseExpr(
                fileLabel + " -> menu.open-requirement", merged.get("open-requirement"), errors);
        List<GuiAction> openActions = parseActionList(
                fileLabel + " -> menu.open-actions", merged.getList("open-actions"), errors);
        List<GuiAction> closeActions = parseActionList(
                fileLabel + " -> menu.close-actions", merged.getList("close-actions"), errors);

        MenuDefinition.CollectionDefinition collection = null;
        if (merged.isConfigurationSection("collection")) {
            ConfigurationSection col = merged.getConfigurationSection("collection");
            List<Integer> slots = List.of();
            try {
                slots = SlotParser.parse(col.get("slots"), rows);
            } catch (IllegalArgumentException e) {
                errors.add(fileLabel + " -> menu.collection.slots: " + e.getMessage());
            }
            Map<String, List<GuiAction>> colActions = parseClickMap(
                    fileLabel + " -> menu.collection.actions", col.getConfigurationSection("actions"), errors);
            collection = new MenuDefinition.CollectionDefinition(
                    col.getString("source", "LANDS").toUpperCase(Locale.ROOT),
                    slots,
                    col.getStringList("filter.status"),
                    col.getString("filter.type", "ALL"),
                    col.getString("sort", "NAME_ASC").toUpperCase(Locale.ROOT),
                    col.getString("entry", "land-entry"),
                    col.getString("icon-source", "STATUS").toUpperCase(Locale.ROOT),
                    colActions);
        }

        // Expand components into items section
        Map<String, MenuItemDefinition> items = new LinkedHashMap<>();
        for (String compName : merged.getStringList("components")) {
            YamlConfiguration comp = components.get(compName.toLowerCase(Locale.ROOT));
            if (comp == null) {
                warnings.add(fileLabel + " -> menu.components: unknown component '" + compName + "'");
                continue;
            }
            ConfigurationSection compItems = comp.isConfigurationSection("items")
                    ? comp.getConfigurationSection("items") : comp;
            if (compItems != null) {
                for (String key : compItems.getKeys(false)) {
                    ConfigurationSection itemSec = compItems.getConfigurationSection(key);
                    if (itemSec != null) {
                        MenuItemDefinition parsed = parseItem(fileLabel + " -> component[" + compName + "]." + key,
                                key, itemSec, rows, errors, warnings);
                        if (parsed != null) items.put(key, parsed);
                    }
                }
            }
        }

        ConfigurationSection itemsSec = merged.getConfigurationSection("items");
        if (itemsSec != null) {
            for (String key : itemsSec.getKeys(false)) {
                ConfigurationSection itemSec = itemsSec.getConfigurationSection(key);
                if (itemSec != null) {
                    MenuItemDefinition parsed = parseItem(fileLabel + " -> menu.items." + key,
                            key, itemSec, rows, errors, warnings);
                    if (parsed != null) items.put(key, parsed);
                }
            }
        }

        // Check overlapping static slots (warn unless priority distinguishes them)
        Map<Integer, String> occupied = new HashMap<>();
        for (MenuItemDefinition item : items.values()) {
            for (int slot : item.slots()) {
                String prev = occupied.putIfAbsent(slot, item.id());
                if (prev != null) {
                    warnings.add(fileLabel + " -> slot " + slot + " is shared by '" + prev + "' and '" + item.id() + "'");
                }
            }
        }

        return new MenuDefinition(id, title, Map.copyOf(titleStates), titleFont, bedrockTitle,
                rows, updateInterval, guiType, openReq, openActions, closeActions, collection, Map.copyOf(items));
    }

    private void mergeTemplateChain(
            String path, String templateName, Map<String, YamlConfiguration> templates,
            YamlConfiguration target, Set<String> visiting, List<String> errors) {
        if (!visiting.add(templateName)) {
            errors.add(path + ": circular template inheritance detected involving '" + templateName + "'");
            return;
        }
        YamlConfiguration tpl = templates.get(templateName);
        if (tpl == null) {
            errors.add(path + ": unknown template '" + templateName + "'");
            return;
        }
        ConfigurationSection sec = tpl.isConfigurationSection("menu") ? tpl.getConfigurationSection("menu") : tpl;
        String parent = sec.getString("extends");
        if (parent != null && !parent.isBlank()) {
            mergeTemplateChain(path + " -> " + templateName, parent.toLowerCase(Locale.ROOT),
                    templates, target, visiting, errors);
        }
        copySection(sec, target);
        visiting.remove(templateName);
    }

    private static void copySection(ConfigurationSection from, ConfigurationSection to) {
        for (String key : from.getKeys(false)) {
            if ("extends".equals(key)) continue;
            ConfigurationSection child = from.getConfigurationSection(key);
            if (child != null) {
                ConfigurationSection targetChild = to.getConfigurationSection(key);
                if (targetChild == null) targetChild = to.createSection(key);
                copySection(child, targetChild);
            } else {
                to.set(key, from.get(key));
            }
        }
    }

    private MenuItemDefinition parseItem(
            String path, String id, ConfigurationSection sec, int rows,
            List<String> errors, List<String> warnings) {
        List<Integer> slots = new ArrayList<>();
        try {
            if (sec.contains("slot")) slots.addAll(SlotParser.parse(sec.get("slot"), rows));
            if (sec.contains("slots")) slots.addAll(SlotParser.parse(sec.get("slots"), rows));
            if (sec.contains("slot-range")) slots.addAll(SlotParser.parse(sec.get("slot-range"), rows));
        } catch (IllegalArgumentException e) {
            errors.add(path + ".slot: " + e.getMessage());
        }

        MenuItemDefinition.StateVariant primary = parseVariant(path, sec, errors, warnings);
        Map<String, MenuItemDefinition.StateVariant> states = new LinkedHashMap<>();
        ConfigurationSection statesSec = sec.getConfigurationSection("states");
        if (statesSec != null) {
            for (String stateKey : statesSec.getKeys(false)) {
                ConfigurationSection st = statesSec.getConfigurationSection(stateKey);
                if (st != null) {
                    states.put(stateKey, parseVariant(path + ".states." + stateKey, st, errors, warnings));
                }
            }
        }

        ExpressionEngine.CompiledExpression viewReq = parseExpr(
                path + ".view-requirement", sec.get("view-requirement"), errors);
        ExpressionEngine.CompiledExpression clickReq = parseExpr(
                path + ".click-requirement", sec.get("click-requirement"), errors);
        List<GuiAction> denyActions = sec.isConfigurationSection("click-requirement")
                ? parseActionList(path + ".click-requirement.deny-actions",
                sec.getConfigurationSection("click-requirement").getList("deny-actions"), errors)
                : List.of();
        Map<String, List<GuiAction>> clickActions = parseClickMap(
                path + ".actions", sec.getConfigurationSection("actions"), errors);

        return new MenuItemDefinition(
                id,
                sec.getString("type", "normal").toLowerCase(Locale.ROOT),
                sec.getString("bind", ""),
                slots,
                sec.getInt("priority", 0),
                primary,
                states,
                viewReq,
                clickReq,
                denyActions,
                clickActions,
                sec.getInt("amount", 1),
                sec.getString("dyed-color"),
                sec.getBoolean("unbreakable", false),
                sec.getString("item-model"));
    }

    private MenuItemDefinition.StateVariant parseVariant(
            String path, ConfigurationSection sec, List<String> errors, List<String> warnings) {
        String itemSpec;
        String fallback;
        if (sec.isConfigurationSection("item")) {
            ConfigurationSection itemSec = sec.getConfigurationSection("item");
            itemSpec = itemSec.getString("type", itemSec.getString("material", ""));
            fallback = itemSec.getString("fallback", sec.getString("fallback", "STONE"));
        } else {
            itemSpec = sec.getString("item", sec.getString("material", ""));
            fallback = sec.getString("fallback", "STONE");
        }
        if (itemSpec != null && !itemSpec.isBlank()
                && !itemSpec.contains(":") && Material.matchMaterial(itemSpec) == null) {
            warnings.add(path + ".item: unknown material '" + itemSpec + "', will use fallback '" + fallback + "'");
        }
        List<MenuItemDefinition.LoreLine> loreLines = new ArrayList<>();
        List<?> rawLore = sec.getList("lore");
        if (rawLore != null) {
            for (int i = 0; i < rawLore.size(); i++) {
                Object entry = rawLore.get(i);
                if (entry instanceof Map<?, ?> map) {
                    Object lineObj = map.get("line");
                    String text = lineObj == null ? "" : lineObj.toString();
                    Object showIfObj = map.get("show-if");
                    ExpressionEngine.CompiledExpression showIf = showIfObj == null ? null
                            : compileExprString(path + ".lore[" + i + "].show-if", showIfObj.toString(), errors);
                    loreLines.add(new MenuItemDefinition.LoreLine(text, showIf));
                } else if (entry != null) {
                    loreLines.add(new MenuItemDefinition.LoreLine(entry.toString(), null));
                }
            }
        }
        Integer cmd = sec.contains("custom-model-data") ? sec.getInt("custom-model-data") : null;
        return new MenuItemDefinition.StateVariant(
                itemSpec, fallback, sec.getString("name", ""), List.copyOf(loreLines),
                cmd, sec.getBoolean("glow", false), sec.getBoolean("hide-flags", false));
    }

    private ExpressionEngine.CompiledExpression parseExpr(String path, Object raw, List<String> errors) {
        if (raw == null) return null;
        if (raw instanceof String s) {
            return compileExprString(path, s, errors);
        }
        if (raw instanceof ConfigurationSection sec) {
            String type = sec.getString("type", "all").toLowerCase(Locale.ROOT);
            List<String> conds = sec.getStringList("conditions");
            if (conds.isEmpty()) return null;
            List<ExpressionEngine.CompiledExpression> compiled = new ArrayList<>();
            for (int i = 0; i < conds.size(); i++) {
                ExpressionEngine.CompiledExpression c = compileExprString(
                        path + ".conditions[" + i + "]", conds.get(i), errors);
                if (c != null) compiled.add(c);
            }
            if (compiled.isEmpty()) return null;
            return "any".equals(type)
                    ? ctx -> compiled.stream().anyMatch(c -> c.evaluate(ctx))
                    : ctx -> compiled.stream().allMatch(c -> c.evaluate(ctx));
        }
        if (raw instanceof Map<?, ?> map) {
            Object condObj = map.get("conditions");
            if (condObj instanceof List<?> list) {
                List<ExpressionEngine.CompiledExpression> compiled = new ArrayList<>();
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i) != null) {
                        ExpressionEngine.CompiledExpression c = compileExprString(
                                path + ".conditions[" + i + "]", list.get(i).toString(), errors);
                        if (c != null) compiled.add(c);
                    }
                }
                if (compiled.isEmpty()) return null;
                Object typeObj = map.get("type");
                boolean any = typeObj != null && "any".equalsIgnoreCase(typeObj.toString());
                return any
                        ? ctx -> compiled.stream().anyMatch(c -> c.evaluate(ctx))
                        : ctx -> compiled.stream().allMatch(c -> c.evaluate(ctx));
            }
        }
        return null;
    }

    private ExpressionEngine.CompiledExpression compileExprString(String path, String expr, List<String> errors) {
        try {
            return ExpressionEngine.compile(expr);
        } catch (IllegalArgumentException e) {
            errors.add(path + ": invalid expression '" + expr + "' -> " + e.getMessage());
            return null;
        }
    }

    private Map<String, List<GuiAction>> parseClickMap(
            String path, ConfigurationSection sec, List<String> errors) {
        Map<String, List<GuiAction>> map = new LinkedHashMap<>();
        if (sec == null) return map;
        for (String clickKey : sec.getKeys(false)) {
            map.put(normalizeClickType(clickKey),
                    parseActionList(path + "." + clickKey, sec.getList(clickKey), errors));
        }
        return map;
    }

    private List<GuiAction> parseActionList(String path, List<?> rawList, List<String> errors) {
        List<GuiAction> actions = new ArrayList<>();
        if (rawList == null) return actions;
        for (int i = 0; i < rawList.size(); i++) {
            Object entry = rawList.get(i);
            if (!(entry instanceof Map<?, ?> rawMap)) {
                errors.add(path + "[" + i + "]: expected action map");
                continue;
            }
            Object typeObj = rawMap.get("type");
            if (typeObj == null) {
                errors.add(path + "[" + i + "]: missing action 'type'");
                continue;
            }
            GuiAction.Type type;
            try {
                type = GuiAction.parseType(typeObj.toString());
            } catch (IllegalArgumentException e) {
                errors.add(path + "[" + i + "]: unknown action type '" + typeObj + "'");
                continue;
            }
            Map<String, Object> params = new LinkedHashMap<>();
            rawMap.forEach((k, v) -> {
                String ks = String.valueOf(k);
                if (!"type".equals(ks) && !"requirement".equals(ks) && !"then".equals(ks) && !"else".equals(ks) && v != null) {
                    params.put(ks, v);
                }
            });
            String req = rawMap.get("requirement") == null ? null : rawMap.get("requirement").toString();
            if (req != null) compileExprString(path + "[" + i + "].requirement", req, errors);
            List<GuiAction> thenList = rawMap.get("then") instanceof List<?> tl
                    ? parseActionList(path + "[" + i + "].then", tl, errors) : List.of();
            List<GuiAction> elseList = rawMap.get("else") instanceof List<?> el
                    ? parseActionList(path + "[" + i + "].else", el, errors) : List.of();
            actions.add(new GuiAction(type, params, req, thenList, elseList));
        }
        return actions;
    }

    private void validateActionTargets(
            String menuId, String itemId, List<GuiAction> actions,
            Set<String> validMenuIds, List<String> warnings) {
        for (GuiAction a : actions) {
            if (a.type() == GuiAction.Type.OPEN_MENU) {
                String target = a.param("menu", "").toLowerCase(Locale.ROOT);
                if (!target.isEmpty() && !validMenuIds.contains(target)) {
                    warnings.add("gui/" + menuId + ".yml -> items." + itemId
                            + ": OPEN_MENU target '" + target + "' does not exist");
                }
            }
            validateActionTargets(menuId, itemId, a.thenActions(), validMenuIds, warnings);
            validateActionTargets(menuId, itemId, a.elseActions(), validMenuIds, warnings);
        }
    }

    private static String normalizeClickType(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "click", "left", "left-click" -> "left";
            case "right", "right-click" -> "right";
            case "shift-left", "shift_left" -> "shift-left";
            case "shift-right", "shift_right" -> "shift-right";
            case "middle" -> "middle";
            case "drop" -> "drop";
            default -> s;
        };
    }
}
