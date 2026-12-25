package io.github.renhaowan.platform.aimodel;

import io.github.renhaowan.platform.agent.auth.AuthInterceptor;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelView;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.SaveCommand;
import io.github.renhaowan.platform.aimodel.AiModelTestService.TestCommand;
import io.github.renhaowan.platform.aimodel.AiModelTestService.TestResult;
import io.github.renhaowan.platform.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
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
 * 模型配置管理入口（对话模型，可保存多份）。{@code /admin/**} 由 {@link AuthInterceptor} 按 {@link RequiresPermission} 校验。
 * <p>列表按优先级返回（第一条启用配置为主模型，其余按顺序作为降级候选）；
 * 密钥只入不出：查询只披露是否已配置，不回显任何片段；更新时密钥留空表示保持原值。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/ai-models")
@RequiresPermission("admin:models")
public class AiModelAdminController {

    public record SaveModelRequest(@NotBlank String name, @NotBlank String baseUrl, @NotBlank String model,
                                   String apiKey, Map<String, Object> extraBody) {
    }

    public record ReorderRequest(@NotNull List<Long> ids) {
    }

    public record TestModelRequest(Long id, @NotBlank String baseUrl, @NotBlank String model,
                                   String apiKey, Map<String, Object> extraBody) {
    }

    private final AiModelConfigService configService;
    private final AiModelTestService testService;

    @GetMapping
    public ApiResponse<List<ModelView>> list() {
        return ApiResponse.ok(configService.list());
    }

    @PostMapping
    public ApiResponse<ModelView> create(@RequestBody @Valid SaveModelRequest request) {
        return ApiResponse.ok(configService.create(
                new SaveCommand(request.name(), request.baseUrl(), request.model(), request.apiKey(),
                        request.extraBody())));
    }

    @PutMapping("/{id}")
    public ApiResponse<ModelView> update(@PathVariable Long id, @RequestBody @Valid SaveModelRequest request) {
        return ApiResponse.ok(configService.update(id,
                new SaveCommand(request.name(), request.baseUrl(), request.model(), request.apiKey(),
                        request.extraBody())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        configService.delete(id);
        return ApiResponse.ok();
    }

    @PutMapping("/{id}/enabled")
    public ApiResponse<ModelView> setEnabled(@PathVariable Long id, @RequestParam boolean enabled) {
        return ApiResponse.ok(configService.setEnabled(id, enabled));
    }

    @PutMapping("/order")
    public ApiResponse<List<ModelView>> reorder(@RequestBody @Valid ReorderRequest request) {
        return ApiResponse.ok(configService.reorder(request.ids()));
    }

    @PostMapping("/test")
    public ApiResponse<TestResult> test(@RequestBody @Valid TestModelRequest request) {
        return ApiResponse.ok(testService.test(new TestCommand(request.id(), request.baseUrl(), request.model(),
                request.apiKey(), request.extraBody())));
    }
}
