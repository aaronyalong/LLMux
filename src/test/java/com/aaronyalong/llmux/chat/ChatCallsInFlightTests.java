package com.aaronyalong.llmux.chat;

import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_STREAM_TYPE;
import static com.aaronyalong.llmux.ProviderFixtures.claudeEvents;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.aaronyalong.llmux.FakeHttpServer;
import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * How many calls can wait for a provider at the same time, with the real web server on a
 * free port. MockMvc cannot show this: it calls the controller on the test's own thread
 * and never touches the web server's threads.
 *
 * <p>With a pool of request threads, a call that is not streamed holds one thread while
 * the provider works, and Tomcat's pool has 200. With {@code spring.threads.virtual.enabled}
 * every request has a virtual thread of its own, and a waiting one costs almost nothing.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "llmux.claude.api-key=key-from-test")
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class ChatCallsInFlightTests {

	/** More than the 200 request threads Tomcat has when virtual threads are off. */
	private static final int CALLS = 250;

	private static final FakeHttpServer claudeApi = new FakeHttpServer();

	@DynamicPropertySource
	static void pointClaudeAtTheFakeServer(DynamicPropertyRegistry registry) {
		registry.add("llmux.claude.base-url", claudeApi::baseUrl);
	}

	@AfterAll
	static void stopTheFakeServer() {
		claudeApi.close();
	}

	@LocalServerPort
	private int port;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	@AfterEach
	void emptyTheTablesAndTheFakeServer() {
		// Before the tables are checked, so that no call is still writing its usage row.
		claudeApi.reset();
		UsageTotals.checkThenEmptyTheTables(jdbc);
	}

	@Test
	void moreCallsThanTomcatHasPooledThreadsWaitForTheProviderAtOnce() {
		Project alfred = new Project("alfred");
		// Limits that refuse none of these calls: the default burst is 10.
		alfred.setLimits(new BigDecimal("1000"), 10_000, 600_000);
		String key = apiKeys.issue(projects.save(alfred)).key();

		String answer = String.join("", claudeEvents("claude-opus-5-6", 12, 34, "end_turn", "Hi"));
		for (int i = 0; i < CALLS; i++) {
			claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ZERO, List.of(answer, ""));
		}
		// The provider takes every call and answers none of them yet.
		claudeApi.holdAnswers();

		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/chat"))
			.header("Content-Type", "application/json")
			.header("Authorization", "Bearer " + key)
			.POST(HttpRequest.BodyPublishers.ofString("{\"message\": \"Hello\"}"))
			.build();
		List<CompletableFuture<HttpResponse<String>>> callers = new ArrayList<>();
		// HTTP/1.1, so that every call has a connection of its own, as separate callers would.
		try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
			try {
				for (int i = 0; i < CALLS; i++) {
					callers.add(http.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
				}
				// All of them are at the provider at the same moment. With 200 pooled request
				// threads this number stops at 200 and the wait runs out.
				await().atMost(Duration.ofSeconds(30))
					.untilAsserted(() -> assertThat(claudeApi.requestsBeingAnswered()).isEqualTo(CALLS));
				assertThat(callers).noneMatch(CompletableFuture::isDone);
			}
			finally {
				// Also when the check above fails: closing the client waits for its calls.
				claudeApi.releaseAnswers();
			}

			for (CompletableFuture<HttpResponse<String>> caller : callers) {
				HttpResponse<String> response = caller.join();
				assertThat(response.statusCode()).isEqualTo(200);
				assertThat(response.body()).contains("\"reply\":\"Hi\"").contains("\"provider\":\"claude\"");
			}
		}
		assertThat(jdbc.sql("SELECT count(*) FROM usage_log").query(Long.class).single()).isEqualTo(CALLS);
	}

}
