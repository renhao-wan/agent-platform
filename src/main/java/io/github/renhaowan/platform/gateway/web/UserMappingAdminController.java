package io.github.renhaowan.platform.gateway.web;

import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.common.ApiResponse;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.gateway.mapping.UserMappingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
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
 * 出站映射管理（admin:mappings）：维护平台用户 → 业务系统用户号。
 * <p>
 * 单条增删改用 PUT/DELETE；真实后台用户量大时用 CSV 批量导入。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/mappings")
@RequiresPermission("admin:mappings")
public class UserMappingAdminController {

    public record UpsertRequest(
            @NotBlank(message = "业务系统用户号不能为空")
            @Size(max = 128, message = "业务系统用户号不能超过 128 字符")
            String externalUserId) {
    }

    private final UserMappingService userMappingService;

    @GetMapping
    public ApiResponse<PageResult<UserMappingService.MappingView>> list(
            @RequestParam(required = false) String sourceKey,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(userMappingService.page(sourceKey, PageQuery.of(page, size), keyword));
    }

    @PutMapping("/{sourceKey}/{userId}")
    public ApiResponse<UserMappingService.MappingView> upsert(
            @PathVariable String sourceKey, @PathVariable Long userId,
            @RequestBody @Valid UpsertRequest request) {
        return ApiResponse.ok(userMappingService.upsert(sourceKey, userId, request.externalUserId()));
    }

    @DeleteMapping("/{sourceKey}/{userId}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable String sourceKey, @PathVariable Long userId) {
        if (!userMappingService.delete(sourceKey, userId)) {
            return ResponseEntity.status(404)
                    .body(ApiResponse.error(404, "映射不存在：" + sourceKey + "/" + userId));
        }
        return ResponseEntity.ok(ApiResponse.ok());
    }

    @PostMapping(value = "/import", consumes = {MediaType.TEXT_PLAIN_VALUE, "text/csv"})
    public ApiResponse<UserMappingService.ImportResult> importCsv(@RequestBody String csv) {
        return ApiResponse.ok(userMappingService.importCsv(csv));
    }
}
