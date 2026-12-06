package vn.valoria.land.configuration;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConfigManagerTest {
    @Test
    void mergeDefaultsAddsMissingNestedKeysAndPreservesConfiguredValues() throws Exception {
        YamlConfiguration configured = new YamlConfiguration();
                configured.loadFromString("""
                                language:
                                    default: fr_FR
                                economy:
                                    provider: NONE
                                """);

        YamlConfiguration defaults = new YamlConfiguration();
                defaults.loadFromString("""
                                language:
                                    default: vi_VN
                                    fallback: en_US
                                economy:
                                    provider: VAULT
                                    enabled: true
                                """);

        ConfigManager.mergeDefaults(configured, defaults);

        assertEquals("fr_FR", configured.getString("language.default"));
        assertEquals("en_US", configured.getString("language.fallback"));
        assertEquals("NONE", configured.getString("economy.provider"));
        assertEquals(true, configured.getBoolean("economy.enabled"));
    }
}