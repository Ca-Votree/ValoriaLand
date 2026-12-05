package vn.valoria.land.gui;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LandMenuConfigTest {
    @Test
    void bundledConfigDeclaresEconomyNamesAndNoticeSettings() throws Exception {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(input);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
            assertEquals("VAULT", config.getString("economy.provider"));
            assertTrue(config.isConfigurationSection("land-names"));
            assertTrue(config.getBoolean("land-notices.enabled"));
            assertTrue(config.getBoolean("land-notices.notify-owner"));
        }
    }

    @Test
    void bundledMenuDefinesUniqueLandSlotsAndLocalizedLabels() throws Exception {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("gui/menu.yml")) {
            assertNotNull(input);
            YamlConfiguration menu = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));

            List<Integer> slots = menu.getIntegerList("browse.item-slots");
            assertFalse(slots.isEmpty());
            assertEquals(slots.size(), new HashSet<>(slots).size());
            assertTrue(slots.stream().allMatch(slot -> slot >= 0 && slot < menu.getInt("browse.size")));
            assertTrue(menu.contains("detail.rent.slot"));
            assertTrue(menu.contains("detail.buy.slot"));
            assertTrue(menu.contains("localized.vi_VN.browse.title"));
            assertTrue(menu.contains("localized.vi_VN.detail.title"));
        }
    }
}
