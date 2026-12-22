package io.github.renhaowan.platform.aimodel;

import io.github.renhaowan.platform.agent.auth.AuthInterceptor;
import io.github.renhaowan.platform.agent.auth.RequiresPermission;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelView;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.UpdateCommand;
import io.github.renhaowan.platform.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型配置管理入口（对话模型）。{@code /admin/**} 由 {@link AuthInterceptor} 按 {@link RequiresPermission} 校验。
 * <p>密钥只入不出：查询只披露是否已配置，不回显任何片段；更新时密钥留空表示保持原值。
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/admin/ai-models")
@RequiresPermission("admin:models")
public class AiModelAdminController {

    public record UpdateModelRequest(@NotBlank String baseUrl, @NotBlank String model, String apiKey,
                                     Map<String, Object> extraBody) {
    }

    private final AiModelConfigService configService;

    @GetMapping
    public ApiResponse<List<ModelView>> list() {
        return ApiResponse.ok(configService.list());
    }

    @PutMapping("/{capability}")
    public ApiResponse<ModelView> update(@PathVariable String capability,
            @RequestBody @Valid UpdateModelRequest request) {
        return ApiResponse.ok(configService.update(capability,
                new UpdateCommand(request.baseUrl(), request.model(), request.apiKey(), request.extraBody())));
    }
}
