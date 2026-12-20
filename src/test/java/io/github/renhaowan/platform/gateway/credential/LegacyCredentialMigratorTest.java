package io.github.renhaowan.platform.gateway.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.credential.impl.LegacyCredentialMigrator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class LegacyCredentialMigratorTest {

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final SourceConnectionService connectionService = mock(SourceConnectionService.class);
    private final LegacyCredentialMigrator migrator =
            new LegacyCredentialMigrator(jdbcTemplate, connectionService);

    @Test
    void freshDatabaseWithoutLegacyColumnsIsNoop() {
        when(jdbcTemplate.queryForList(contains("information_schema"), eq(String.class)))
                .thenReturn(List.of());

        migrator.migrate();

        verify(jdbcTemplate, never()).queryForList(contains("SELECT source_key"));
        verify(jdbcTemplate, never()).execute(anyString());
        verify(connectionService, never()).saveCredential(anyString(), anyString(), anyString(), eqAny(), eqAny());
    }

    @Test
    void migratesLegacyStaticCredentialThenDropsColumns() {
        when(jdbcTemplate.queryForList(contains("information_schema"), eq(String.class)))
                .thenReturn(List.of("auth_type", "service_key_name", "service_key_value"));
        Map<String, Object> row = Map.of(
                "source_key", "booking",
                "auth_type", "static-header",
                "service_key_name", "X-Service-Key",
                "service_key_value", "legacy-key");
        when(jdbcTemplate.queryForList(contains("SELECT source_key"))).thenReturn(List.of(row));
        when(connectionService.findConnection("booking")).thenReturn(Optional.empty());
        when(connectionService.credentialSummary("booking", SourceConnectionService.PURPOSE_INVOKE))
                .thenReturn(Optional.empty());

        migrator.migrate();

        ArgumentCaptor<SourceConnection> connection = ArgumentCaptor.forClass(SourceConnection.class);
        verify(connectionService).saveConnection(connection.capture());
        assertThat(connection.getValue().getIdentityMode())
                .isEqualTo(SourceConnectionService.IDENTITY_DELEGATION_HEADER);
        assertThat(connection.getValue().getOnBehalfHeaderName())
                .isEqualTo(SourceConnectionService.DEFAULT_ON_BEHALF_HEADER);
        assertThat(connection.getValue().getContractFetchMode()).isEqualTo(SourceConnectionService.FETCH_NONE);
        verify(connectionService).saveCredential("booking", SourceConnectionService.PURPOSE_INVOKE,
                "static-header", Map.of("headerName", "X-Service-Key"),
                Map.of("headerValue", "legacy-key"));
        verify(jdbcTemplate).execute(contains("ALTER TABLE tool_source DROP COLUMN IF EXISTS auth_type"));
    }

    @Test
    void legacyAnonymousSourceMigratesToNone() {
        when(jdbcTemplate.queryForList(contains("information_schema"), eq(String.class)))
                .thenReturn(List.of("auth_type", "service_key_name", "service_key_value"));
        Map<String, Object> row = new HashMap<>();
        row.put("source_key", "public");
        row.put("auth_type", "none");
        row.put("service_key_name", null);
        row.put("service_key_value", null);
        when(jdbcTemplate.queryForList(contains("SELECT source_key"))).thenReturn(List.of(row));
        when(connectionService.findConnection("public")).thenReturn(Optional.empty());
        when(connectionService.credentialSummary("public", SourceConnectionService.PURPOSE_INVOKE))
                .thenReturn(Optional.empty());

        migrator.migrate();

        verify(connectionService).saveCredential("public", SourceConnectionService.PURPOSE_INVOKE,
                "none", Map.of(), Map.of());
    }

    @Test
    void existingConnectionAndCredentialAreNeverOverwrittenWhileColumnsAreDropped() {
        when(jdbcTemplate.queryForList(contains("information_schema"), eq(String.class)))
                .thenReturn(List.of("auth_type", "service_key_name", "service_key_value"));
        Map<String, Object> row = Map.of(
                "source_key", "booking",
                "auth_type", "static-header",
                "service_key_name", "X-Service-Key",
                "service_key_value", "legacy-key");
        when(jdbcTemplate.queryForList(contains("SELECT source_key"))).thenReturn(List.of(row));
        when(connectionService.findConnection("booking"))
                .thenReturn(Optional.of(SourceConnection.defaultFor("booking")));
        when(connectionService.credentialSummary("booking", SourceConnectionService.PURPOSE_INVOKE))
                .thenReturn(Optional.of(new SourceConnectionService.CredentialSummary(
                        "static-header", Map.of("headerName", "X-Service-Key"), true)));

        migrator.migrate();

        verify(connectionService, never()).saveConnection(org.mockito.ArgumentMatchers.any());
        verify(connectionService, never()).saveCredential(anyString(), anyString(), anyString(), eqAny(), eqAny());
        verify(jdbcTemplate).execute(contains("ALTER TABLE tool_source DROP COLUMN IF EXISTS"));
    }

    @Test
    void databaseErrorDoesNotBlockStartupAndKeepsColumns() {
        when(jdbcTemplate.queryForList(contains("information_schema"), eq(String.class)))
                .thenThrow(new IllegalStateException("db down"));

        migrator.run(null);

        verify(jdbcTemplate, never()).execute(anyString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> eqAny() {
        return org.mockito.ArgumentMatchers.any(Map.class);
    }
}
