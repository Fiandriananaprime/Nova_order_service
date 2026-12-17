package org.example.nova_order_service.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class GatewayServiceAuthFilterTest {
    private static final String TOKEN = "order-gateway-test-token-with-more-than-32-bytes";

    @Test
    void allowsHealthEndpointsWithoutToken() throws Exception {
        GatewayServiceAuthFilter filter = new GatewayServiceAuthFilter(TOKEN);
        for (String path : new String[]{"/health", "/ready", "/actuator/health/readiness"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);

            verify(chain).doFilter(request, response);
            assertEquals(200, response.getStatus());
        }
    }

    @Test
    void refusesRequestsWhenServerTokenIsMisconfigured() throws Exception {
        GatewayServiceAuthFilter filter = new GatewayServiceAuthFilter("too-short");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(503, response.getStatus());
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void rejectsMissingAndIncorrectGatewayTokens() throws Exception {
        GatewayServiceAuthFilter filter = new GatewayServiceAuthFilter(TOKEN);
        for (String header : new String[]{null, "incorrect", TOKEN + "-suffix"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
            if (header != null) request.addHeader("x-internal-service-token", header);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);

            assertEquals(401, response.getStatus());
            verify(chain, never()).doFilter(request, response);
        }
    }

    @Test
    void acceptsTheExactGatewayToken() throws Exception {
        GatewayServiceAuthFilter filter = new GatewayServiceAuthFilter(TOKEN);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
        request.addHeader("x-internal-service-token", TOKEN);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(chain).doFilter(request, response);
    }
}
