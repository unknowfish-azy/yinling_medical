package com.example.ylysh.config;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接口前缀剥离测试：jar 直出前端时 /backend/** 必须等价于 /**。
 */
class ApiPrefixFilterTest {

    private final ApiPrefixFilter filter = new ApiPrefixFilter();

    /** 跑一遍过滤器，返回真正到达下游的请求对象。 */
    private HttpServletRequest run(String uri) throws Exception {
        AtomicReference<ServletRequest> seen = new AtomicReference<>();
        filter.doFilter(new MockHttpServletRequest("POST", uri), new MockHttpServletResponse(),
                (req, res) -> seen.set(req));
        return (HttpServletRequest) seen.get();
    }

    @Test
    void stripsBackendPrefixForApiCall() throws Exception {
        HttpServletRequest wrapped = run("/backend/api/auth/login");

        assertThat(wrapped.getRequestURI()).isEqualTo("/api/auth/login");
        assertThat(wrapped.getServletPath()).isEqualTo("/api/auth/login");
        assertThat(wrapped.getRequestURL().toString()).isEqualTo("http://localhost/api/auth/login");
    }

    @Test
    void barePrefixBecomesRoot() throws Exception {
        assertThat(run("/backend").getRequestURI()).isEqualTo("/");
    }

    @Test
    void doesNotStripLookAlikePrefix() throws Exception {
        assertThat(run("/backendx/api/auth/login").getRequestURI()).isEqualTo("/backendx/api/auth/login");
    }

    @Test
    void keepsNonPrefixedPathUntouched() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/kg/graph");
        AtomicReference<ServletRequest> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.set(req));

        assertThat(seen.get()).isSameAs(request);
    }
}
