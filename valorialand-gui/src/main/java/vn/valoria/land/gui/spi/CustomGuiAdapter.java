package vn.valoria.land.gui.spi;

import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

/**
 * SPI for Custom GUI adapters (ItemsAdder/Oraxen textured GUIs); falls back to standard Chest GUI when absent.
 */
public interface CustomGuiAdapter {
    String adapterId();

    boolean isReady();

    default String transformTitle(Player player, String rawTitle, String titleFont) {
        return rawTitle;
    }

    default void onOpen(Player player, Inventory inventory, String menuId) {}
}
