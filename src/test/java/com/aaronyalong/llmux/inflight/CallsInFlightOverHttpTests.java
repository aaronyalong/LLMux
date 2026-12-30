package com.aaronyalong.llmux.inflight;

import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_STREAM_TYPE;
import static com.aaronyalong.llmux.ProviderFixtures.claudeEvents;
import static com.aaronyalong.llmux.ProviderFixtures.claudeMessageStart;
import static com.aaronyalong.llmux.ProviderFixtures.claudeText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * The cap on calls in flight, set to 3 here, with the real web server on a free port, a
 * real HTTP client and a fake provider that takes every call and answers none until told
 * to. MockMvc cannot show this: it runs one request at a time on the test's own thread.
 *
 * <p>Claude is the only provider and nothing is retried, so one failing answer from the
 * fake provider is one failed call.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "llmux.claude.api-key=key-from-test", "llmux.providers=claude", "llmux.retry-delays=",
				"llmux.calls-in-flight.max=" + CallsInFlightOverHttpTests.CAP,
				"LLMUX_ADMIN_TOKEN=" + CallsInFlightOverHttpTests.ADMIN_TOKEN })
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class CallsInFlightOverHttpTests {

	static final int CAP = 3;

	/** Made up for these tests; not a real token. */
	static final String ADMIN_TOKEN = "admin-token-for-tests-0123456789-abcdefghij";

	private static final String PLAIN = "{\"message\": \"Hello\"}";

	private static final String STREAMED = "{\"message\": \"Hello\", \"stream\": true}";

	/** A complete answer, in two pieces so that the fake provider sends it as a stream. */
	private static final List<String> ANSWER = List
		.of(String.join("", claudeEvents("claude-opus-5-6", 12, 34, "end_turn", "Hi")), "");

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
	private CallsInFlight callsInFlight;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	// HTTP/1.1, so that every call has a connection of its own, as separate callers would.
	private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

	private Project alfred;

	private String alfredKey;

	@BeforeEach
	void createAProjectThatNoOtherLimitRefuses() {
		alfred = new Project("alfred");
		alfred.setLimits(new BigDecimal("1000"), 10_000, 600_000);
		alfred = projects.save(alfred);
		alfredKey = apiKeys.issue(alfred).key();
	}

	@AfterEach
	void letEverythingFinishThenEmptyTheTables() {
		// Also after a failed test: answers are let go first, because closing the client
		// waits for its calls, and the tables are checked only when no call is still writing.
		claudeApi.reset();
		http.close();
		try {
			await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(callsInFlight.inFlight()).isZero());
		}
		finally {
			UsageTotals.checkThenEmptyTheTables(jdbc);
		}
	}

	private HttpRequest chat(String key, String body) {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/chat"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (key != null) {
			request.header("Authorization", "Bearer " + key);
		}
		return request.build();
	}

	private HttpResponse<String> send(String key, String body) throws Exception {
		return http.send(chat(key, body), HttpResponse.BodyHandlers.ofString());
	}

	private void queueAnswers(int howMany) {
		for (int i = 0; i < howMany; i++) {
			claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ZERO, ANSWER);
		}
	}

	/**
	 * Starts one call for each body and returns when all of them are at the provider,
	 * which keeps them there until {@code claudeApi.releaseAnswers()}.
	 */
	private List<CompletableFuture<HttpResponse<String>>> holdInFlight(String... bodies) {
		queueAnswers(bodies.length);
		claudeApi.holdAnswers();
		List<CompletableFuture<HttpResponse<String>>> callers = new ArrayList<>();
		for (String body : bodies) {
			callers.add(http.sendAsync(chat(alfredKey, body), HttpResponse.BodyHandlers.ofString()));
		}
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> assertThat(claudeApi.requestsBeingAnswered()).isEqualTo(bodies.length));
		return callers;
	}

	private static void assertRefusedForLackOfASlot(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.headers().firstValue("Retry-After")).hasValue("1");
		// Also for a caller that asked for a stream: the refusal is an HTTP error, not an event.
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(response.body()).contains("\"code\":\"at_capacity\"")
			.contains("\"status\":503")
			.contains("\"detail\":\"The gateway is handling as many calls as it is set to. Try again shortly.\"");
	}

	private void awaitNoCallInFlight() {
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(callsInFlight.inFlight()).isZero());
	}

	private long usageRows() {
		return jdbc.sql("SELECT count(*) FROM usage_log").query(Long.class).single();
	}

	@Test
	void theCallAfterTheLastSlotIsRefusedAndNeverReachesTheProvider() throws Exception {
		List<CompletableFuture<HttpResponse<String>>> held = holdInFlight(PLAIN, PLAIN, PLAIN);
		assertThat(callsInFlight.inFlight()).isEqualTo(CAP);

		HttpResponse<String> fourth = send(alfredKey, PLAIN);

		assertRefusedForLackOfASlot(fourth);
		assertThat(claudeApi.requestCount()).isEqualTo(CAP);
		// The refusal did not disturb the calls that are in flight, and took no slot itself.
		assertThat(held).noneMatch(CompletableFuture::isDone);
		assertThat(callsInFlight.inFlight()).isEqualTo(CAP);

		claudeApi.releaseAnswers();
		for (CompletableFuture<HttpResponse<String>> caller : held) {
			HttpResponse<String> response = caller.join();
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.body()).contains("\"reply\":\"Hi\"");
		}
		awaitNoCallInFlight();

		// The slots are back: a later call is let in.
		queueAnswers(1);
		assertThat(send(alfredKey, PLAIN).statusCode()).isEqualTo(200);
		// One row for each answered call, none for the refused one.
		assertThat(usageRows()).isEqualTo(CAP + 1);
	}

	@Test
	void openStreamsHoldTheirSlotsAfterTheControllerHasReturned() throws Exception {
		List<CompletableFuture<HttpResponse<String>>> streams = holdInFlight(STREAMED, STREAMED, STREAMED);
		// All three are at the provider, so all three controller calls returned long ago.
		assertThat(callsInFlight.inFlight()).isEqualTo(CAP);

		assertRefusedForLackOfASlot(send(alfredKey, STREAMED));
		assertRefusedForLackOfASlot(send(alfredKey, PLAIN));
		assertThat(claudeApi.requestCount()).isEqualTo(CAP);

		claudeApi.releaseAnswers();
		for (CompletableFuture<HttpResponse<String>> stream : streams) {
			HttpResponse<String> response = stream.join();
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.body()).contains("event:delta").contains("event:done");
		}
		awaitNoCallInFlight();
		assertThat(usageRows()).isEqualTo(CAP);
	}

	@Test
	void streamedAndPlainCallsShareTheSameSlots() throws Exception {
		holdInFlight(STREAMED, PLAIN, STREAMED);

		assertRefusedForLackOfASlot(send(alfredKey, PLAIN));
		assertRefusedForLackOfASlot(send(alfredKey, STREAMED));
	}

	// However a call ends, its slot comes back. Each ending happens more often than there
	// are slots: if it kept them, the fourth time would be a 503.

	@Test
	void aCallTheProviderFailsGivesItsSlotBack() throws Exception {
		for (int i = 0; i <= CAP; i++) {
			claudeApi.replyWith(500, "{\"type\": \"error\", \"error\": {\"type\": \"api_error\", \"message\": \"down\"}}");
			assertThat(send(alfredKey, PLAIN).statusCode()).as("call %d", i + 1).isEqualTo(502);
		}
		awaitNoCallInFlight();
	}

	@Test
	void aStreamNoProviderCouldStartGivesItsSlotBack() throws Exception {
		for (int i = 0; i <= CAP; i++) {
			claudeApi.replyWith(500, "{\"type\": \"error\", \"error\": {\"type\": \"api_error\", \"message\": \"down\"}}");
			HttpResponse<String> response = send(alfredKey, STREAMED);
			assertThat(response.statusCode()).as("stream %d", i + 1).isEqualTo(200);
			assertThat(response.body()).contains("event:error").contains("\"code\":\"provider_unavailable\"");
			// The stream's own thread gives the slot back, a moment after the last event.
			awaitNoCallInFlight();
		}
	}

	@Test
	void aStreamTheProviderCutsShortGivesItsSlotBack() throws Exception {
		for (int i = 0; i <= CAP; i++) {
			// Some text and then the end of the response, with no final counts and no stop event.
			claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ZERO,
					List.of(claudeMessageStart("claude-opus-5-6", 12), claudeText("Hi from ")));
			HttpResponse<String> response = send(alfredKey, STREAMED);
			assertThat(response.statusCode()).as("stream %d", i + 1).isEqualTo(200);
			assertThat(response.body()).contains("event:delta").contains("event:error");
			awaitNoCallInFlight();
		}
	}

	@Test
	void aCallerThatHangsUpInTheMiddleOfAStreamGivesItsSlotBack() throws Exception {
		for (int i = 0; i <= CAP; i++) {
			// An answer that would take six seconds: 30 pieces of text, 200 ms apart.
			List<String> pieces = new ArrayList<>();
			pieces.add(claudeMessageStart("claude-opus-5-6", 12));
			for (int piece = 0; piece < 30; piece++) {
				pieces.add(claudeText("word "));
			}
			claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ofMillis(200), pieces);

			// A bare socket: closing it is hanging up, with no connection pool in between.
			try (Socket caller = new Socket("localhost", port)) {
				caller.getOutputStream()
					.write(("POST /v1/chat HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
							+ "Authorization: Bearer " + alfredKey + "\r\nContent-Length: " + STREAMED.length()
							+ "\r\n\r\n" + STREAMED)
						.getBytes(StandardCharsets.UTF_8));
				BufferedReader reader = new BufferedReader(
						new InputStreamReader(caller.getInputStream(), StandardCharsets.UTF_8));
				assertThat(reader.readLine()).as("stream %d", i + 1).isEqualTo("HTTP/1.1 200 ");
				String line = reader.readLine();
				while (!line.startsWith("data:")) {
					line = reader.readLine();
				}
				assertThat(callsInFlight.inFlight()).isEqualTo(1);
			}
			// The gateway notices at one of its next writes. Nobody is left to tell, and the
			// slot comes back all the same.
			awaitNoCallInFlight();
		}
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(usageRows()).isEqualTo(CAP + 1));
	}

	@Test
	void aRequestRefusedForItsBodyGivesItsSlotBack() throws Exception {
		for (int i = 0; i <= CAP; i++) {
			assertThat(send(alfredKey, "{\"message\": \" \"}").statusCode()).as("request %d", i + 1).isEqualTo(400);
			assertThat(send(alfredKey, "{not json").statusCode()).as("request %d", i + 1).isEqualTo(400);
		}
		awaitNoCallInFlight();
	}

	@Test
	void aRequestRefusedByTheRateLimitGivesItsSlotBack() throws Exception {
		Project logbook = new Project("logbook");
		logbook.setLimits(null, 1, 1);
		String logbookKey = apiKeys.issue(projects.save(logbook)).key();
		queueAnswers(1);
		assertThat(send(logbookKey, PLAIN).statusCode()).isEqualTo(200);

		for (int i = 0; i <= CAP; i++) {
			assertThat(send(logbookKey, PLAIN).statusCode()).as("request %d", i + 1).isEqualTo(429);
		}
		awaitNoCallInFlight();
	}

	@Test
	void aRequestRefusedByTheBudgetGivesItsSlotBack() throws Exception {
		Project oracle = new Project("oracle");
		oracle.setLimits(BigDecimal.ZERO, 10_000, 600_000);
		String oracleKey = apiKeys.issue(projects.save(oracle)).key();

		for (int i = 0; i <= CAP; i++) {
			assertThat(send(oracleKey, PLAIN).statusCode()).as("request %d", i + 1).isEqualTo(402);
		}
		awaitNoCallInFlight();
	}

	// Where the cap sits: after the key check, before the rate limit and the budget.

	@Test
	void aCallRefusedForLackOfASlotDoesNotUseUpARequestOfItsProject() throws Exception {
		Project logbook = new Project("logbook");
		// One request, and the next one a minute later.
		logbook.setLimits(null, 1, 1);
		String logbookKey = apiKeys.issue(projects.save(logbook)).key();
		holdInFlight(PLAIN, PLAIN, PLAIN);

		assertRefusedForLackOfASlot(send(logbookKey, PLAIN));

		claudeApi.releaseAnswers();
		awaitNoCallInFlight();
		queueAnswers(1);
		// Its one request is still there...
		assertThat(send(logbookKey, PLAIN).statusCode()).isEqualTo(200);
		// ...and is used up now, which shows that the limit was at work all along.
		assertThat(send(logbookKey, PLAIN).statusCode()).isEqualTo(429);
	}

	@Test
	void whileTheGatewayIsFullAProjectWithoutBudgetIsTold503AndOnlyLater402() throws Exception {
		Project oracle = new Project("oracle");
		oracle.setLimits(BigDecimal.ZERO, 10_000, 600_000);
		String oracleKey = apiKeys.issue(projects.save(oracle)).key();
		holdInFlight(PLAIN, PLAIN, PLAIN);

		assertRefusedForLackOfASlot(send(oracleKey, PLAIN));

		claudeApi.releaseAnswers();
		awaitNoCallInFlight();
		assertThat(send(oracleKey, PLAIN).statusCode()).isEqualTo(402);
	}

	@Test
	void aCallerWithoutAValidKeyIsTold401EvenWhenTheGatewayIsFull() throws Exception {
		holdInFlight(PLAIN, PLAIN, PLAIN);

		assertThat(send(null, PLAIN).statusCode()).isEqualTo(401);
		assertThat(send("llmux_not-a-key-that-was-ever-issued", STREAMED).statusCode()).isEqualTo(401);
	}

	@Test
	void pingAndTheAdminEndpointsAnswerWhenTheGatewayIsFull() throws Exception {
		holdInFlight(PLAIN, PLAIN, PLAIN);

		HttpResponse<String> ping = http.send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ping")).build(),
				HttpResponse.BodyHandlers.ofString());
		HttpResponse<String> admin = http.send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/admin/projects/" + alfred.getId() + "/keys"))
					.header("Authorization", "Bearer " + ADMIN_TOKEN)
					.build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(ping.statusCode()).isEqualTo(200);
		assertThat(admin.statusCode()).isEqualTo(200);
		assertThat(callsInFlight.inFlight()).isEqualTo(CAP);
	}

}
