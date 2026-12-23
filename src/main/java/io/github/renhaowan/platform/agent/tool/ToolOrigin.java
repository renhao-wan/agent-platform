package io.github.renhaowan.platform.agent.tool;

import java.util.Locale;
import java.util.Optional;

/** 工具来源：业务工具由契约同步产生，内置工具由平台代码注册。 */
public enum ToolOrigin {

    BUSINESS("business"),
    BUILTIN("builtin");

    private final String value;

    ToolOrigin(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static Optional<ToolOrigin> from(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        for (ToolOrigin origin : values()) {
            if (origin.value.equals(normalized)) {
                return Optional.of(origin);
            }
        }
        return Optional.empty();
    }
}
