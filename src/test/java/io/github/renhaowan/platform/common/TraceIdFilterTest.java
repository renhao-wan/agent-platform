package io.github.renhaowan.platform.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    @Test
    void assignsTraceIdToMdcAndResponseHeaderThenClears() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tools");
        request.addHeader(TraceContext.HEADER, "attacker-supplied");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> duringChain = new AtomicReference<>();
        FilterChain chain = (req, res) -> duringChain.set(TraceContext.currentTraceId());

        filter.doFilter(request, response, chain);

        String header = response.getHeader(TraceContext.HEADER);
        assertThat(header).matches("[0-9a-f]{16}")
                .isNotEqualTo("attacker-supplied");
        assertThat(duringChain.get()).isEqualTo(header);
        assertThat(TraceContext.currentTraceId()).isNull();
    }

    @Test
    void differentRequestsGetDifferentTraceIds() throws Exception {
        MockHttpServletResponse first = new MockHttpServletResponse();
        MockHttpServletResponse second = new MockHttpServletResponse();
        FilterChain pass = (req, res) -> { };

        filter.doFilter(new MockHttpServletRequest("GET", "/a"), first, pass);
        filter.doFilter(new MockHttpServletRequest("GET", "/a"), second, pass);

        assertThat(first.getHeader(TraceContext.HEADER)).isNotEqualTo(second.getHeader(TraceContext.HEADER));
    }

    @Test
    void mdcIsClearedEvenWhenChainThrows() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            throw new IllegalStateException("boom");
        };

        assertThatThrownBy(() -> filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/tools"), response, chain))
                .isInstanceOf(IllegalStateException.class);
        assertThat(TraceContext.currentTraceId()).isNull();
    }
}
