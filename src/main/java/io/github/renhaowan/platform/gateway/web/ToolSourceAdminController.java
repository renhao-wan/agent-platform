package io.github.renhaowan.platform.gateway.web;

import io.github.renhaowan.platform.agent.auth.AuthInterceptor;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.registry.ContractSyncService;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 契约来源的注册、启停、对账与可观测性入口。整个 /admin/** 由 {@link AuthInterceptor} 按 {@link RequiresPermission} 校验。
 * <p>
 * 这里能编辑的只有"来源"：契约地址、调用基地址、服务凭证、鉴权类型、启停。工具定义永远由拉到的
 * 契约推导；启用、权限要求与人工确认在工具目录（/admin/tools）维护。
 * <p>
 * 凭证只入不出：查询接口只披露"是否已配置"，不回显任何片段。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/sources")
@RequiresPermission("admin:sources")
public class ToolSourceAdminController {

    public record CredentialRequest(String strategyType, Map<String, String> publicConfig,
                                    Map<String, String> secretConfig) {

        SourceRegistryService.CredentialCommand toCommand() {
            return new SourceRegistryService.CredentialCommand(strategyType, publicConfig, secretConfig);
        }
    }

    public record OAuthClientRequest(String authorizeUrl, String tokenUrl, String clientId,
                                     String clientSecret, String scope) {

        SourceRegistryService.OAuthClientCommand toCommand() {
            return new SourceRegistryService.OAuthClientCommand(
                    authorizeUrl, tokenUrl, clientId, clientSecret, scope);
        }
    }

    public record CreateSourceRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,128}",
                    message = "只允许字母、数字、点、下划线和连字符，最长 128") String sourceKey,
            @NotBlank String contractUrl, String baseUrl, String identityMode, String onBehalfHeaderName,
            String contractFetchMode, CredentialRequest invokeCredential,
            CredentialRequest contractFetchCredential, Boolean enabled,
            String userTokenHeaderName, String userTokenPrefix,
            String userTokenVerifyUrl, String userTokenUsernameJsonPath,
            OAuthClientRequest oauthClient) {

        SourceRegistryService.SourceCommand toCommand() {
            return new SourceRegistryService.SourceCommand(sourceKey, contractUrl, baseUrl, enabled,
                    identityMode, onBehalfHeaderName, contractFetchMode,
                    invokeCredential == null ? null : invokeCredential.toCommand(),
                    contractFetchCredential == null ? null : contractFetchCredential.toCommand(),
                    userTokenHeaderName, userTokenPrefix, userTokenVerifyUrl, userTokenUsernameJsonPath,
                    oauthClient == null ? null : oauthClient.toCommand());
        }
    }

    public record UpdateSourceRequest(
            @NotBlank String contractUrl, String baseUrl, String identityMode, String onBehalfHeaderName,
            String contractFetchMode, CredentialRequest invokeCredential,
            CredentialRequest contractFetchCredential, Boolean enabled,
            String userTokenHeaderName, String userTokenPrefix,
            String userTokenVerifyUrl, String userTokenUsernameJsonPath,
            OAuthClientRequest oauthClient) {

        SourceRegistryService.SourceCommand toCommand(String sourceKey) {
            return new SourceRegistryService.SourceCommand(sourceKey, contractUrl, baseUrl, enabled,
                    identityMode, onBehalfHeaderName, contractFetchMode,
                    invokeCredential == null ? null : invokeCredential.toCommand(),
                    contractFetchCredential == null ? null : contractFetchCredential.toCommand(),
                    userTokenHeaderName, userTokenPrefix, userTokenVerifyUrl, userTokenUsernameJsonPath,
                    oauthClient == null ? null : oauthClient.toCommand());
        }
    }

    private final SourceRegistryService sourceRegistryService;
    private final ContractSyncService contractSyncService;

    /** 来源列表同时供业务系统映射页与工具目录页加载来源候选项，满足任一权限即可读取。 */
    @GetMapping
    @RequiresPermission({"admin:sources", "admin:mappings", "admin:tools"})
    public ApiResponse<PageResult<ContractSyncService.SourceView>> sources(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) String identityMode) {
        return ApiResponse.ok(contractSyncService.pageSources(
                PageQuery.of(page, size), keyword, status, enabled, identityMode));
    }

    /** 新建来源并立即对账；抓取失败不回滚来源，状态会记为 FAILED 供管理端观察。 */
    @PostMapping
    public ApiResponse<ContractSyncService.SourceView> create(
            @RequestBody @Valid CreateSourceRequest request) {
        ToolSource source = sourceRegistryService.create(request.toCommand());
        contractSyncService.syncByKey(source.getSourceKey());
        return ApiResponse.ok(viewOf(source.getSourceKey()));
    }

    /** 编辑来源的连接配置、凭证与契约地址。 */
    @PutMapping("/{sourceKey}")
    public ResponseEntity<ApiResponse<ContractSyncService.SourceView>> update(
            @PathVariable String sourceKey,
            @RequestBody @Valid UpdateSourceRequest request) {
        return sourceRegistryService.update(sourceKey, request.toCommand(sourceKey))
                .map(source -> {
                    contractSyncService.syncByKey(sourceKey);
                    return ResponseEntity.ok(ApiResponse.ok(viewOf(sourceKey)));
                })
                .orElseGet(() -> ResponseEntity.status(404)
                        .body(ApiResponse.error(404, "来源不存在：" + sourceKey)));
    }

    /** 下线来源：来源置 RETIRED，名下工具立即软下线（不删行，来源复活后可自动恢复）。 */
    @DeleteMapping("/{sourceKey}")
    public ResponseEntity<ApiResponse<Void>> retire(@PathVariable String sourceKey) {
        if (!sourceRegistryService.retire(sourceKey)) {
            return ResponseEntity.status(404).body(ApiResponse.error(404, "来源不存在：" + sourceKey));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    /** 彻底删除已下线的管理端来源及其工具、连接配置、凭证、映射与个人令牌。 */
    @DeleteMapping("/{sourceKey}/permanent")
    public ResponseEntity<ApiResponse<Void>> purge(@PathVariable String sourceKey) {
        if (!sourceRegistryService.purge(sourceKey)) {
            return ResponseEntity.status(404).body(ApiResponse.error(404, "来源不存在：" + sourceKey));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @PostMapping("/sync")
    public ApiResponse<List<ContractSyncService.SyncReport>> syncAll() {
        return ApiResponse.ok(contractSyncService.syncAll());
    }

    @PostMapping("/{sourceKey}/sync")
    public ResponseEntity<ApiResponse<ContractSyncService.SyncReport>> syncOne(
            @PathVariable String sourceKey) {
        return contractSyncService.syncByKey(sourceKey)
                .map(report -> ResponseEntity.ok(ApiResponse.ok(report)))
                .orElseGet(() -> ResponseEntity.status(404)
                        .body(ApiResponse.error(404, "来源不存在或已下线：" + sourceKey)));
    }

    private ContractSyncService.SourceView viewOf(String sourceKey) {
        return contractSyncService.sources().stream()
                .filter(view -> view.sourceKey().equals(sourceKey))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("来源写入后不可见：" + sourceKey));
    }
}
