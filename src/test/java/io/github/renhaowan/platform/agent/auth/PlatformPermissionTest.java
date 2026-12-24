package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PlatformPermissionTest {

    @Test
    void registersElevenSpecificPermissionsAndNoConsoleCatchAll() {
        assertThat(PlatformPermission.codes()).containsExactlyInAnyOrder(
                "admin:users", "admin:rbac", "admin:audit", "admin:sources", "admin:tools",
                "admin:tool-permissions", "admin:mappings", "admin:identities", "admin:user-tokens",
                "admin:clients", "admin:models");
        assertThat(PlatformPermission.codes()).doesNotContain("admin:console");
    }

    @Test
    void everyCodeIsValidAndHasLabelAndDescription() {
        for (PlatformPermission permission : PlatformPermission.values()) {
            assertThat(PermissionCodes.isValidRequiredPermission(permission.code())).isTrue();
            assertThat(permission.label()).isNotBlank();
            assertThat(permission.description()).isNotBlank();
        }
    }

    @Test
    void ofLookupsKnownCodeAndIgnoresUnknown() {
        assertThat(PlatformPermission.of("admin:rbac")).contains(PlatformPermission.ADMIN_RBAC);
        assertThat(PlatformPermission.of("admin:console")).isEmpty();
        assertThat(PlatformPermission.of(null)).isEmpty();
    }
}
