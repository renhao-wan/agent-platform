package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class PermissionCodesTest {

    @Test
    void validPermissionsAllowWildcardExactAndPrefixWildcard() {
        assertThat(PermissionCodes.isValidPermission("*")).isTrue();
        assertThat(PermissionCodes.isValidPermission("admin:users")).isTrue();
        assertThat(PermissionCodes.isValidPermission("a:b:c")).isTrue();
        assertThat(PermissionCodes.isValidPermission("booking:*")).isTrue();
        assertThat(PermissionCodes.isValidPermission("booking_cancel:v2")).isTrue();
    }

    @Test
    void invalidPermissionsAreRejected() {
        assertThat(PermissionCodes.isValidPermission(null)).isFalse();
        assertThat(PermissionCodes.isValidPermission("")).isFalse();
        assertThat(PermissionCodes.isValidPermission("admin")).isFalse();
        assertThat(PermissionCodes.isValidPermission("admin:")).isFalse();
        assertThat(PermissionCodes.isValidPermission("Admin:Users")).isFalse();
        assertThat(PermissionCodes.isValidPermission("a:*:b")).isFalse();
        assertThat(PermissionCodes.isValidPermission("a:b*")).isFalse();
    }

    @Test
    void requiredPermissionRejectsWildcards() {
        assertThat(PermissionCodes.isValidRequiredPermission("booking:cancel")).isTrue();
        assertThat(PermissionCodes.isValidRequiredPermission("*")).isFalse();
        assertThat(PermissionCodes.isValidRequiredPermission("booking:*")).isFalse();
    }

    @Test
    void matchesSupportsExactWildcardAndPrefixWildcard() {
        assertThat(PermissionCodes.matches("*", "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matches("booking:cancel", "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matches("booking:*", "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matches("booking:*", "booking:a:b")).isTrue();
        assertThat(PermissionCodes.matches("admin:*", "admin:rbac")).isTrue();
        assertThat(PermissionCodes.matches("booking:*", "booking")).isFalse();
        assertThat(PermissionCodes.matches("booking:*", "expense:approve")).isFalse();
        assertThat(PermissionCodes.matches("booking:cancel", "booking:*")).isFalse();
        assertThat(PermissionCodes.matches(null, "booking:cancel")).isFalse();
    }

    @Test
    void matchesAnyChecksEveryGrantedCode() {
        assertThat(PermissionCodes.matchesAny(Set.of("expense:approve", "booking:*"), "booking:cancel")).isTrue();
        assertThat(PermissionCodes.matchesAny(Set.of("expense:approve"), "booking:cancel")).isFalse();
        assertThat(PermissionCodes.matchesAny(Set.of(), "booking:cancel")).isFalse();
    }
}
