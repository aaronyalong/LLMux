package com.aaronyalong.llmux.chat;

import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_STREAM_TYPE;
import static com.aaronyalong.llmux.ProviderFixtures.claudeEvents;
import static com.aaronyalong.llmux.ProviderFixtures.claudeMessageStart;
import static com.aaronyalong.llmux.ProviderFixtures.claudeText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.aaronyalong.llmux.FakeHttpServer;
import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.SseEvent;
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

/**
 * Streaming over a real connection: the real web server on a free port, a real HTTP
 * client, and a fake provider that sends its answer slowly. MockMvc hands a test the
 * whole response when it is over, so it cannot show the two things that make a stream a
 * stream: that text reaches the caller while the provider is still answering, and what
 * happens when the caller hangs up in the middle.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "llmux.claude.api-key=key-from-test", "llmux.retry-delays=0ms,0ms" })
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
@ExtendWith(OutputCaptureExtension.class)
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatStreamOverHttpTests {

	private static final FakeHttpServer claudeApi = new FakeHttpServer();

	private static final FakeHttpServer ollama = new FakeHttpServer();

	@DynamicPropertySource
	static void pointTheProvidersAtTheFakeServers(DynamicPropertyRegistry registry) {
		registry.add("llmux.claude.base-url", claudeApi::baseUrl);
		registry.add("llmux.ollama.base-url", ollama::baseUrl);
	}

	@AfterAll
	static void stopTheFakeServers() {
		claudeApi.close();
		ollama.close();
	}

	@LocalServerPort
	private int port;

	@Autowired
	private UsageRecordRepository usageRecords;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	private final HttpClient http = HttpClient.newHttpClient();

	private String alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		Project alfred = projects.save(new Project("alfred"));
		alfredKey = apiKeys.issue(alfred).key();
	}

	@AfterEach
	void emptyTheTablesAndTheFakeServers() {
		UsageTotals.checkThenEmptyTheTables(jdbc);
		claudeApi.reset();
		ollama.reset();
	}

	// Both tests look only at what is logged after they begin. The output captured for a
	// test can include the application's startup, and that has warnings of its own, such
	// as the one about a missing admin token on a machine with no .env file.

	/** Sends the streaming request and returns as soon as the status line and headers are in. */
	private HttpResponse<InputStream> startStream() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/chat"))
			.header("Content-Type", "application/json")
			.header("Authorization", "Bearer " + alfredKey)
			.POST(HttpRequest.BodyPublishers.ofString("{\"message\": \"Hello\", \"stream\": true}"))
			.build();
		return http.send(request, HttpResponse.BodyHandlers.ofInputStream());
	}

	private static BufferedReader reading(HttpResponse<InputStream> response) {
		return new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
	}

	/** Waits for the next event. Returns null when the stream has ended. */
	private static SseEvent nextEvent(BufferedReader reader) throws IOException {
		StringBuilder event = new StringBuilder();
		String line;
		while ((line = reader.readLine()) != null) {
			event.append(line).append('\n');
			if (line.isEmpty() && event.length() > 1) {
				return SseEvent.parse(event.toString()).get(0);
			}
		}
		return null;
	}

	@Test
	void textReachesTheCallerWhileTheProviderIsStillAnswering(CapturedOutput output) throws Exception {
		int loggedBefore = output.getAll().length();
		// Six pieces, 300 ms apart: start, ping, two pieces of text, the final counts, stop.
		List<String> pieces = claudeEvents("claude-opus-5-6", 12, 34, "end_turn", "Hi from ", "Claude");
		claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ofMillis(300), pieces);

		HttpResponse<InputStream> response = startStream();
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("text/event-stream"));

		try (BufferedReader reader = reading(response)) {
			SseEvent first = nextEvent(reader);
			int sentByTheProviderSoFar = claudeApi.piecesSent();

			assertThat(first).isEqualTo(new SseEvent("delta", "{\"text\":\"Hi from \"}"));
			// The caller holds the first text, and the provider has not sent its last piece yet.
			assertThat(sentByTheProviderSoFar).isLessThan(pieces.size());

			List<SseEvent> rest = new ArrayList<>();
			for (SseEvent event = nextEvent(reader); event != null; event = nextEvent(reader)) {
				rest.add(event);
			}
			assertThat(rest).extracting(SseEvent::name).containsExactly("delta", "done");
			assertThat(rest.get(1).data()).contains("\"provider\":\"claude\"").contains("\"outputTokens\":34");
		}

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getOutputTokens()).isEqualTo(34);
			assertThat(row.isInterrupted()).isFalse();
		});
		// The end of a stream is one more pass of the request through the server. Nothing in
		// that pass may fail: not the security rules, not the rate limit, not the budget.
		assertThat(output.getAll().substring(loggedBefore)).doesNotContain(" ERROR ").doesNotContain(" WARN ");
	}

	@Test
	void whenTheCallerHangsUpTheProviderCallStopsAndAnInterruptedRowIsWritten(CapturedOutput output)
			throws Exception {
		int loggedBefore = output.getAll().length();
		// An answer that would take six seconds: 30 pieces of text, 200 ms apart.
		List<String> pieces = new ArrayList<>();
		pieces.add(claudeMessageStart("claude-opus-5-6", 12));
		for (int i = 0; i < 30; i++) {
			pieces.add(claudeText("word "));
		}
		claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ofMillis(200), pieces);

		// A bare socket and not the HTTP client: closing a socket is hanging up, with no
		// connection pool in between that might keep the connection open for later.
		String body = "{\"message\": \"Hello\", \"stream\": true}";
		try (Socket caller = new Socket("localhost", port)) {
			caller.getOutputStream().write(("POST /v1/chat HTTP/1.1\r\nHost: localhost\r\n"
					+ "Content-Type: application/json\r\nAuthorization: Bearer " + alfredKey + "\r\n"
					+ "Content-Length: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
			BufferedReader reader = new BufferedReader(
					new InputStreamReader(caller.getInputStream(), StandardCharsets.UTF_8));
			assertThat(reader.readLine()).isEqualTo("HTTP/1.1 200 ");
			String line = reader.readLine();
			while (!line.startsWith("data:")) {
				line = reader.readLine();
			}
			assertThat(line).endsWith("{\"text\":\"word \"}");
			// Leaving this block closes the socket with most of the answer still to come.
		}

		// The gateway notices at one of its next writes, and hangs up on the provider in turn.
		await().atMost(Duration.ofSeconds(5))
			.untilAsserted(() -> assertThat(claudeApi.abandonedReplies()).isEqualTo(1));
		assertThat(claudeApi.piecesSent()).isLessThan(pieces.size());
		assertThat(claudeApi.requestCount()).isEqualTo(1);
		assertThat(ollama.requestCount()).isZero();

		await().atMost(Duration.ofSeconds(5)).untilAsserted(
				() -> assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
					assertThat(row.isInterrupted()).isTrue();
					assertThat(row.getProvider()).isEqualTo("claude");
					assertThat(row.getModel()).isEqualTo("claude-opus-5-6");
					// What the provider had reported when the caller left: the exact input
					// count, and the output count of its first event.
					assertThat(row.getInputTokens()).isEqualTo(12);
					assertThat(row.getOutputTokens()).isEqualTo(1);
				}));
		// A caller hanging up is ordinary. It is logged, but not as something that went wrong.
		assertThat(output.getAll().substring(loggedBefore)).contains("the caller stopped listening")
			.doesNotContain(" ERROR ");
	}

}
