package vn.valoria.land.localization;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MessageServiceTest {
    @Test
    void escapedUserInputRemainsTextInsteadOfMiniMessageTags() {
        String input = "<click:run_command:'/op me'>claim</click>";
        Component rendered = MiniMessage.miniMessage().deserialize(MessageService.escapeUserInput(input));

        assertEquals(input, PlainTextComponentSerializer.plainText().serialize(rendered));
        assertNull(rendered.clickEvent());
    }

        @Test
        void localizationFallsBackFromCustomToLocaleToDefaultToEnglish() throws Exception {
        YamlConfiguration custom = new YamlConfiguration();
        custom.loadFromString("message: custom\n");
        YamlConfiguration locale = new YamlConfiguration();
        locale.loadFromString("message: locale\nlocale-only: localized\n");
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.loadFromString("message: default\ndefault-only: defaulted\n");
        YamlConfiguration english = new YamlConfiguration();
        english.loadFromString("message: english\nenglish-only: english\n");

        Map<String, YamlConfiguration> customByLanguage = Map.of("vi_VN", custom);
        Map<String, YamlConfiguration> bundles = Map.of(
            "vi_VN", locale,
            "en_US", english,
            "fr_FR", defaults);

        assertEquals("custom", MessageService.resolveMessage(
            customByLanguage, bundles, "message", "vi_VN", "fr_FR"));
        assertEquals("localized", MessageService.resolveMessage(
            Map.of(), bundles, "locale-only", "vi_VN", "fr_FR"));
        assertEquals("defaulted", MessageService.resolveMessage(
            Map.of(), bundles, "default-only", "vi_VN", "fr_FR"));
        assertEquals("english", MessageService.resolveMessage(
            Map.of(), bundles, "english-only", "vi_VN", "fr_FR"));
        }
}