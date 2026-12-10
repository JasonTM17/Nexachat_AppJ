package com.nexachat.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityHeadersFilterTest {

    private final SecurityHeadersFilter filter = new SecurityHeadersFilter();

    @Test
    void setsSandboxedCspOnlyOnUntrustedMediaContentPaths() throws Exception {
        for (String mediaUri : new String[] {
                "/api/v1/files/attachments/a.png",
                "/api/v1/attachments/11111111-1111-1111-1111-111111111111/content",
                "/api/v1/feed/images/11111111-1111-1111-1111-111111111111",
                "/api/v1/feed/videos/11111111-1111-1111-1111-111111111111"
        }) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", mediaUri);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getHeader("Content-Security-Policy"))
                    .as("CSP on %s", mediaUri)
                    .isEqualTo("default-src 'none'; sandbox");
        }

        MockHttpServletRequest apiReq = new MockHttpServletRequest("GET", "/api/v1/messages");
        MockHttpServletResponse apiRes = new MockHttpServletResponse();
        filter.doFilter(apiReq, apiRes, new MockFilterChain());
        assertThat(apiRes.getHeader("Content-Security-Policy")).isNull();
    }
}
