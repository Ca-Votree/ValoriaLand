package vn.valoria.land.gui.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Parses GUI slot specifications: single int, ranges (0-8,45-53), border, corners, row:N, column:N.
 */
public final class SlotParser {
    private SlotParser() {}

    public static List<Integer> parse(Object raw, int rows) {
        if (raw == null) return List.of();
        int size = rows * 9;
        Set<Integer> slots = new LinkedHashSet<>();
        if (raw instanceof Number n) {
            addIfValid(slots, n.intValue(), size);
            return List.copyOf(slots);
        }
        if (raw instanceof List<?> list) {
            for (Object elem : list) {
                slots.addAll(parse(elem, rows));
            }
            return List.copyOf(slots);
        }
        String expr = raw.toString().trim();
        if (expr.isEmpty()) return List.of();
        for (String part : expr.split(",")) {
            String token = part.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) continue;
            if ("border".equals(token)) {
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < 9; c++) {
                        if (r == 0 || r == rows - 1 || c == 0 || c == 8) {
                            slots.add(r * 9 + c);
                        }
                    }
                }
            } else if ("corners".equals(token)) {
                addIfValid(slots, 0, size);
                addIfValid(slots, 8, size);
                addIfValid(slots, (rows - 1) * 9, size);
                addIfValid(slots, rows * 9 - 1, size);
            } else if (token.startsWith("row:")) {
                int r = Integer.parseInt(token.substring(4));
                if (r < 0 || r >= rows) throw new IllegalArgumentException("Row out of bounds: " + r);
                for (int c = 0; c < 9; c++) slots.add(r * 9 + c);
            } else if (token.startsWith("column:")) {
                int c = Integer.parseInt(token.substring(7));
                if (c < 0 || c >= 9) throw new IllegalArgumentException("Column out of bounds: " + c);
                for (int r = 0; r < rows; r++) slots.add(r * 9 + c);
            } else if (token.contains("-")) {
                String[] bounds = token.split("-", 2);
                int from = Integer.parseInt(bounds[0].trim());
                int to = Integer.parseInt(bounds[1].trim());
                if (from > to || from < 0 || to >= size) {
                    throw new IllegalArgumentException("Slot range out of bounds [0-" + (size - 1) + "]: " + token);
                }
                for (int s = from; s <= to; s++) slots.add(s);
            } else {
                int slot = Integer.parseInt(token);
                if (slot < 0 || slot >= size) {
                    throw new IllegalArgumentException("Slot out of bounds [0-" + (size - 1) + "]: " + slot);
                }
                slots.add(slot);
            }
        }
        return new ArrayList<>(slots);
    }

    private static void addIfValid(Set<Integer> slots, int slot, int size) {
        if (slot < 0 || slot >= size) {
            throw new IllegalArgumentException("Slot out of bounds [0-" + (size - 1) + "]: " + slot);
        }
        slots.add(slot);
    }
}
