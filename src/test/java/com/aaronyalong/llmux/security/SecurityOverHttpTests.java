package com.aaronyalong.llmux.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.apikey.ApiKeyService;

/**
 * Starts the real web server on a free port and calls it over HTTP. The other tests use
 * MockMvc, which calls the filters directly and has no server around them, so it cannot
 * show what happens when a failure is re-dispatched to the /error page.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "llmux.claude.api-key=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class SecurityOverHttpTests {

	@LocalServerPort
	private int port;

	@MockitoBean
	private ApiKeyService apiKeys;

	private final HttpClient http = HttpClient.newHttpClient();

	private HttpResponse<String> postChat(String authorization) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/chat"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString("{\"message\": \"Hello\"}"));
		if (authorization != null) {
			request.header("Authorization", authorization);
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void noKeyIs401WithAProblemBodyOnTheWire() throws Exception {
		HttpResponse<String> response = postChat(null);

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("application/problem+json"));
		assertThat(response.body()).contains("\"code\":\"unauthenticated\"");
	}

	@Test
	void aFailureWhileCheckingTheKeyIs500AndNot401() throws Exception {
		// For example the database is down. The caller's key may be fine, so 401 would be a lie.
		given(apiKeys.findActive(anyString())).willThrow(new IllegalStateException("database is down"));

		HttpResponse<String> response = postChat("Bearer llmux_any-key");

		assertThat(response.statusCode()).isEqualTo(500);
		assertThat(response.body()).doesNotContain("database is down");
	}

}
