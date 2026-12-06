package vn.valoria.land;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IntegrationRegistryTest {
    @Test
    void reportsMissingRequiredPluginsAndAvailableOptionalPlugins() {
        IntegrationRegistry.Report report = IntegrationRegistry.inspect(Set.of("worldguard", "PlaceholderAPI"));

        assertEquals(java.util.List.of("WorldEdit", "Vault"), report.missingRequired());
        assertEquals(java.util.List.of("PlaceholderAPI"), report.availableOptional());
    }

    @Test
    void returnsNoMissingRequiredPluginsWhenAllHardDependenciesAreEnabled() {
        IntegrationRegistry.Report report = IntegrationRegistry.inspect(
                Set.of("WorldGuard", "WorldEdit", "Vault", "Oraxen"));

        assertEquals(java.util.List.of(), report.missingRequired());
        assertEquals(java.util.List.of("Oraxen"), report.availableOptional());
    }
}