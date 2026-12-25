package io.github.renhaowan.platform.common;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.renhaowan.platform.agent.auth.CallerDisabledException;
import org.junit.jupiter.api.Test;

class GlobalExceptionHandlerTest {

    @Test
    void callerDisabledMapsToServiceUnavailableWithoutInternalDetail() {
        ApiResponse<Void> response = new GlobalExceptionHandler()
                .handleCallerDisabled(new CallerDisabledException("console"));

        assertThat(response.code()).isEqualTo(503);
        assertThat(response.message()).isEqualTo("服务暂不可用");
        assertThat(response.data()).isNull();
    }
}
