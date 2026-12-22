package io.github.renhaowan.platform.gateway.registry;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService.CredentialInspection;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService.CredentialSummary;
import io.github.renhaowan.platform.gateway.credential.entity.SourceConnection;
import io.github.renhaowan.platform.gateway.forward.identity.OutboundIdentityMode;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.usertoken.OAuthClientConfig;
import java.util.List;
import java.util.Map;

/** 来源状态视图装配：把来源行、连接配置与凭证检查结果整理为管理端只读视图。 */
public final class SourceViewAssembler {

    private static final ObjectMapper JSON = new ObjectMapper();

    private SourceViewAssembler() {
    }

    public static ContractSyncService.SourceView load(ToolSource source,
                                                      SourceConnectionService connectionService) {
        return assemble(source,
                connectionService.findConnection(source.getSourceKey()).orElse(null),
                connectionService.inspectCredential(source.getSourceKey(), SourceConnectionService.PURPOSE_INVOKE),
                connectionService.inspectCredential(source.getSourceKey(),
                        SourceConnectionService.PURPOSE_CONTRACT_FETCH),
                connectionService.inspectCredential(source.getSourceKey(),
                        SourceConnectionService.PURPOSE_OAUTH_CLIENT));
    }

    public static ContractSyncService.SourceView assemble(ToolSource source, SourceConnection connection,
                                                          CredentialInspection invoke,
                                                          CredentialInspection fetch,
                                                          CredentialInspection oauth) {
        String identityMode = connection == null || connection.getIdentityMode() == null
                ? SourceConnectionService.IDENTITY_DELEGATION_HEADER : connection.getIdentityMode();
        OutboundIdentityMode mode = OutboundIdentityMode.from(identityMode).orElse(null);
        boolean mappingEligible = mode != null && mode.mappingEligible();
        boolean userTokenEligible = mode != null && mode.userTokenEligible();
        String headerName = connection == null || connection.getOnBehalfHeaderName() == null
                ? SourceConnectionService.DEFAULT_ON_BEHALF_HEADER : connection.getOnBehalfHeaderName();
        String fetchMode = connection == null || connection.getContractFetchMode() == null
                ? SourceConnectionService.FETCH_NONE : connection.getContractFetchMode();
        CredentialSummary invokeSummary = summaryOf(invoke);
        CredentialSummary fetchSummary = summaryOf(fetch);
        return new ContractSyncService.SourceView(source.getSourceKey(), source.getGatewayId(),
                source.getContractUrl(), source.getBaseUrl(), source.getOrigin(),
                source.getEnabled() == null || source.getEnabled() == 1,
                source.getStatus(), source.getContractHash(), intOf(source.getToolCount()),
                intOf(source.getLastAdded()), intOf(source.getLastUpdated()), intOf(source.getLastStale()),
                intOf(source.getLastBreaking()),
                parseList(source.getLastStaleTools(), String.class),
                parseList(source.getLastBreakingChanges(), ToolRegistryService.BreakingChange.class),
                source.getLastAttemptAt(), source.getLastSuccessAt(), source.getLastError(),
                identityMode, mappingEligible, userTokenEligible, headerName, fetchMode,
                invokeSummary == null ? null : invokeSummary.strategyType(),
                invokeSummary == null ? Map.of() : invokeSummary.publicConfig(),
                invokeSummary != null && invokeSummary.secretConfigured(),
                fetchSummary == null ? null : fetchSummary.strategyType(),
                fetchSummary == null ? Map.of() : fetchSummary.publicConfig(),
                fetchSummary != null && fetchSummary.secretConfigured(),
                connection == null || connection.getUserTokenHeaderName() == null
                        ? SourceConnectionService.DEFAULT_USER_TOKEN_HEADER
                        : connection.getUserTokenHeaderName(),
                connection == null || connection.getUserTokenPrefix() == null
                        ? SourceConnectionService.DEFAULT_USER_TOKEN_PREFIX
                        : connection.getUserTokenPrefix(),
                connection == null ? null : connection.getUserTokenVerifyUrl(),
                connection == null ? null : connection.getUserTokenUsernameJsonPath(),
                oauthView(summaryOf(oauth)),
                errorOf(invoke), errorOf(fetch), errorOf(oauth));
    }

    private static CredentialSummary summaryOf(CredentialInspection inspection) {
        return inspection != null && inspection.state() == CredentialInspection.State.OK
                ? inspection.summary() : null;
    }

    private static String errorOf(CredentialInspection inspection) {
        return inspection != null && inspection.state() == CredentialInspection.State.CORRUPTED
                ? "凭证配置损坏或无法解密，请重新录入" : null;
    }

    private static ContractSyncService.SourceView.UserTokenOAuthView oauthView(CredentialSummary oauth) {
        if (oauth == null) {
            return new ContractSyncService.SourceView.UserTokenOAuthView(false, null, null, null, null, false);
        }
        Map<String, String> pub = oauth.publicConfig() == null ? Map.of() : oauth.publicConfig();
        return new ContractSyncService.SourceView.UserTokenOAuthView(true,
                pub.get(OAuthClientConfig.CONFIG_AUTHORIZE_URL),
                pub.get(OAuthClientConfig.CONFIG_TOKEN_URL),
                pub.get(OAuthClientConfig.CONFIG_CLIENT_ID),
                pub.get(OAuthClientConfig.CONFIG_SCOPE),
                oauth.secretConfigured());
    }

    private static int intOf(Integer value) {
        return value == null ? 0 : value;
    }

    /** 明细列是观测信息：解析失败按"无明细"处理，不能让来源列表整个 500。 */
    private static <T> List<T> parseList(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return JSON.readValue(json, JSON.getTypeFactory().constructCollectionType(List.class, type));
        } catch (Exception e) {
            return List.of();
        }
    }
}
