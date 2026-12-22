package dev.nikhil.payments.provider.oauth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class SandboxTokenServiceTest {
    private static final String TOKEN_URL =
            SandboxTokenService.SANDBOX_BASE_URL + "/v1/oauth2/token";
    private static final String ID = "demo-id";
    private static final String SECRET = "demo-secret";
    private final Clock clock = Clock.fixed(Instant.parse("2025-01-01T00:00:00Z"), ZoneOffset.UTC);

    private MockRestServiceServer server;
    private RestClient client;
    private SandboxTokenService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(SandboxTokenService.SANDBOX_BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = builder.build();
        service = new SandboxTokenService(client, ID, SECRET, clock);
    }

    @Test
    void requestsTokenUsingBasicAuthAndReusesItBeforeExpiry() {
        server.expect(requestTo(TOKEN_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Basic ZGVtby1pZDpkZW1vLXNlY3JldA=="))
                .andExpect(content().string("grant_type=client_credentials"))
                .andRespond(withSuccess(tokenResponse("mock-token-one", 3600), MediaType.APPLICATION_JSON));

        assertEquals("mock-token-one", service.accessToken());
        assertEquals("mock-token-one", service.accessToken());
        server.verify();
    }

    @Test
    void refreshesTokensInsideTheRenewalMargin() {
        server.expect(requestTo(TOKEN_URL))
                .andRespond(withSuccess(tokenResponse("short-lived", 30), MediaType.APPLICATION_JSON));
        server.expect(requestTo(TOKEN_URL))
                .andRespond(withSuccess(tokenResponse("renewed", 3600), MediaType.APPLICATION_JSON));

        assertEquals("short-lived", service.accessToken());
        assertEquals("renewed", service.accessToken());
        server.verify();
    }

    @Test
    void missingCredentialsFailBeforeMakingAnHttpRequest() {
        SandboxTokenService unconfigured = new SandboxTokenService(client, "", "", clock);
        assertThrows(PaypalOAuthException.class, unconfigured::accessToken);
        server.verify();
    }

    @Test
    void rejectsMalformedOAuthResponse() {
        server.expect(requestTo(TOKEN_URL))
                .andRespond(withSuccess("{\"token_type\":\"Bearer\",\"expires_in\":3600}",
                        MediaType.APPLICATION_JSON));

        assertThrows(PaypalOAuthException.class, service::accessToken);
        server.verify();
    }

    @Test
    void excludesUpstreamErrorBodyFromExceptionMessage() {
        server.expect(requestTo(TOKEN_URL))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .body("private-upstream-diagnostic")
                        .contentType(MediaType.TEXT_PLAIN));

        PaypalOAuthException error = assertThrows(PaypalOAuthException.class, service::accessToken);
        assertFalse(error.getMessage().contains("private-upstream-diagnostic"));
        assertFalse(error.getMessage().contains(SECRET));
        server.verify();
    }

    private static String tokenResponse(String token, long seconds) {
        return "{\"access_token\":\"" + token
                + "\",\"token_type\":\"Bearer\",\"expires_in\":" + seconds + "}";
    }
}
