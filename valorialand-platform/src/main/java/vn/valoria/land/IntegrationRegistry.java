package vn.valoria.land;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class IntegrationRegistry {
    private static final List<String> REQUIRED = List.of("WorldGuard", "WorldEdit", "Vault");
    private static final List<String> OPTIONAL = List.of(
            "LuckPerms", "PlaceholderAPI", "ItemsAdder", "Oraxen", "floodgate");

    private IntegrationRegistry() {
    }

    static Report inspect(Set<String> enabledPluginNames) {
        Set<String> normalizedNames = new LinkedHashSet<>();
        enabledPluginNames.forEach(name -> normalizedNames.add(name.toLowerCase(Locale.ROOT)));
        List<String> missingRequired = REQUIRED.stream()
                .filter(name -> !normalizedNames.contains(name.toLowerCase(Locale.ROOT)))
                .toList();
        List<String> availableOptional = OPTIONAL.stream()
                .filter(name -> normalizedNames.contains(name.toLowerCase(Locale.ROOT)))
                .toList();
        return new Report(missingRequired, availableOptional);
    }

    record Report(List<String> missingRequired, List<String> availableOptional) {
        Report {
            missingRequired = List.copyOf(missingRequired);
            availableOptional = List.copyOf(availableOptional);
        }
    }
}