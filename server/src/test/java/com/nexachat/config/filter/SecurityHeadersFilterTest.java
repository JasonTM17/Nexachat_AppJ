package com.nexachat.config.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.assertj.core.api.Assertions.assertThat;
public class SecurityHeadersFilterTest {

    private final SecurityHeadersFilter filter = new SecurityHeadersFilter();

    @Test
    public void setsSandboxedCspOnlyOnUntrustedMediaContentPaths() throws Exception {
        for (String mediaUri : new String[] {
                "/api/v1/files/attachments/a.png",
                "/api/v1/%66iles/attachments/a.png",
                "/api/v1/attachments/11111111-1111-1111-1111-111111111111/content",
                "/api/v1/attachments/11111111-1111-1111-1111-111111111111/%63ontent",
                "/api/v1/feed/images/11111111-1111-1111-1111-111111111111",
                "/api/v1/feed/videos/11111111-1111-1111-1111-111111111111",
                // B-M2: social media mirrors and notes image endpoints.
                "/api/social/v1/images/11111111-1111-1111-1111-111111111111",
                "/api/social/v1/videos/11111111-1111-1111-1111-111111111111",
                "/api/v1/notes/11111111-1111-1111-1111-111111111111/image",
                "/api/social/v1/notes/11111111-1111-1111-1111-111111111111/image",
                // B-M2: duplicate slashes are normalized before matching.
                "//api//v1//files//attachments//a.png",
                "/api/social//v1//images/11111111-1111-1111-1111-111111111111"
        }) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", mediaUri);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getHeader("Content-Security-Policy"))
                    .as("CSP on %s", mediaUri)
                    .isEqualTo("default-src 'none'; sandbox");
        }

        for (String nonMediaUri : new String[] {
                "/api/v1/messages",
                "/api/v1/notes/11111111-1111-1111-1111-111111111111",
                "/api/social/v1/posts",
                "/api/v1/attachments/11111111-1111-1111-1111-111111111111",
                "/api/social/v1/notes/11111111-1111-1111-1111-111111111111/reply"
        }) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", nonMediaUri);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getHeader("Content-Security-Policy"))
                    .as("no CSP on %s", nonMediaUri)
                    .isNull();
        }
    }

    @Test
    public void explicitCrawlerPolicyProtectsDirectApiWithoutBlockingQaOrNativeApps() throws Exception {
        for (String agent : new String[] { "Mozilla/5.0 (compatible; GPTBot/1.2)", "claude-cli/1", "Cursor/1.0" }) {
            var request = new MockHttpServletRequest("GET", "/api/social/v1/config");
            request.addHeader("User-Agent", agent);
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(chain.getRequest()).isNull();
        }
        for (String agent : new String[] { "HeadlessChrome/131", "NexaChat/1.0", "CustomCursor/1", "okhttp/4" }) {
            var request = new MockHttpServletRequest("GET", "/api/v1/users/me");
            request.addHeader("User-Agent", agent);
            var chain = new MockFilterChain();
            filter.doFilter(request, new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
        }
    }

    @Test
    public void encodedAuthPathStillGetsNoStore() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/%61uth/login");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertThat(res.getHeader("Cache-Control")).isEqualTo("no-store");
    }
}
