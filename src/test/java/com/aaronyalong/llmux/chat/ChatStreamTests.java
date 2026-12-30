package com.aaronyalong.llmux.chat;

import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_MESSAGE_STOP;
import static com.aaronyalong.llmux.ProviderFixtures.claudeError;
import static com.aaronyalong.llmux.ProviderFixtures.claudeEvent;
import static com.aaronyalong.llmux.ProviderFixtures.claudeMessageDelta;
import static com.aaronyalong.llmux.ProviderFixtures.claudeMessageStart;
import static com.aaronyalong.llmux.ProviderFixtures.claudeStream;
import static com.aaronyalong.llmux.ProviderFixtures.claudeText;
import static com.aaronyalong.llmux.ProviderFixtures.ollamaStream;
import static com.aaronyalong.llmux.ProviderFixtures.ollamaText;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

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
 * Streaming through the whole application with nothing mocked. As in ChatFallbackTests,
 * the two providers are fake HTTP servers on this machine and the waits between retries
 * are zero. The rate limit is set to two requests, to show that one stream uses one.
 */
@SpringBootTest(properties = { "llmux.claude.api-key=key-from-test", "llmux.retry-delays=0ms,0ms",
		"llmux.rate-limit.burst=2", "llmux.rate-limit.requests-per-minute=1" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class ChatStreamTests {

	private static final FakeHttpServer claudeApi = new FakeHttpServer();

	private static final FakeHttpServer ollama = new FakeHttpServer();

	private static final String CLAUDE_ANSWER = claudeStream("claude-opus-5-6", 12, 34, "end_turn", "Hi from ",
			"Claude");

	private static final String CLAUDE_OVERLOADED = """
			{"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}, "request_id": "req_test"}
			""";

	private static final String OLLAMA_ANSWER = ollamaStream("qwen3.5:9b", 11, 18, "stop", "Hi from ", "Ollama");

	private static final String STREAM_HELLO = """
			{"message": "Hello", "stream": true}
			""";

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

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UsageRecordRepository usageRecords;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	private Project alfred;

	private String alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		alfred = projects.save(new Project("alfred"));
		alfredKey = apiKeys.issue(alfred).key();
	}

	@AfterEach
	void emptyTheTablesAndTheFakeServers() {
		UsageTotals.checkThenEmptyTheTables(jdbc);
		claudeApi.reset();
		ollama.reset();
	}

	private MvcTestResult post(String key, String json) {
		var request = mvc.post().uri("/v1/chat").contentType(MediaType.APPLICATION_JSON).content(json);
		if (key != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key);
		}
		return request.exchange();
	}

	/** Sends the streaming request and reads the whole stream. */
	private List<SseEvent> stream() throws Exception {
		MvcTestResult result = post(alfredKey, STREAM_HELLO);
		assertThat(result).hasStatusOk().hasContentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM);
		return SseEvent.parse(result.getResponse().getContentAsString());
	}

	@Test
	void streamsThePrimarysAnswerAndLogsItAsComplete() throws Exception {
		claudeApi.replyWith(200, CLAUDE_ANSWER);

		List<SseEvent> events = stream();

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "delta", "done");
		assertThat(events.get(0).data()).isEqualTo("{\"text\":\"Hi from \"}");
		assertThat(events.get(1).data()).isEqualTo("{\"text\":\"Claude\"}");
		assertThat(events.get(2).data()).isEqualTo("{\"provider\":\"claude\",\"model\":\"claude-opus-5-6\","
				+ "\"stopReason\":\"end_turn\",\"usage\":{\"inputTokens\":12,\"outputTokens\":34}}");
		assertThat(ollama.requestCount()).isZero();
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProvider()).isEqualTo("claude");
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(34);
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.000728");
			assertThat(row.isInterrupted()).isFalse();
		});
	}

	@Test
	void fallsBackWhenThePrimaryFailsBeforeTheStreamStarts() throws Exception {
		claudeApi.replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED);
		ollama.replyWith(200, OLLAMA_ANSWER);

		List<SseEvent> events = stream();

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "delta", "done");
		assertThat(events.get(2).data()).contains("\"provider\":\"ollama\"").contains("\"model\":\"qwen3.5:9b\"");
		assertThat(claudeApi.requestCount()).isEqualTo(3);
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProvider()).isEqualTo("ollama");
			assertThat(row.getCostUsd()).isEqualByComparingTo("0");
			assertThat(row.isInterrupted()).isFalse();
		});
	}

	@Test
	void fallsBackWhenThePrimaryFailsInsideItsStreamBeforeAnyText() throws Exception {
		// Each attempt gets a 200 and a first event, then an error event. The caller has
		// been sent no text yet, so retries and fallback are still allowed.
		String startThenError = claudeMessageStart("claude-opus-5-6", 12)
				+ claudeError("overloaded_error", "Overloaded");
		claudeApi.replyWith(200, startThenError).replyWith(200, startThenError).replyWith(200, startThenError);
		ollama.replyWith(200, OLLAMA_ANSWER);

		List<SseEvent> events = stream();

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "delta", "done");
		assertThat(events.get(0).data()).isEqualTo("{\"text\":\"Hi from \"}");
		assertThat(events.get(2).data()).contains("\"provider\":\"ollama\"");
		assertThat(claudeApi.requestCount()).isEqualTo(3);
	}

	@Test
	void aProviderFailureAfterTextEndsTheStreamWithAnErrorAndAnInterruptedRow() throws Exception {
		claudeApi.replyWith(200, claudeMessageStart("claude-opus-5-6", 12) + claudeText("Hi from ")
				+ claudeError("overloaded_error", "Overloaded"));
		ollama.replyWith(200, OLLAMA_ANSWER);

		List<SseEvent> events = stream();

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "error");
		assertThat(events.get(1).data()).contains("\"code\":\"provider_overloaded\"").contains("\"status\":503");
		// Not retried and not sent to Ollama: the caller already holds half of Claude's answer.
		assertThat(claudeApi.requestCount()).isEqualTo(1);
		assertThat(ollama.requestCount()).isZero();
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.isInterrupted()).isTrue();
			assertThat(row.getProvider()).isEqualTo("claude");
			assertThat(row.getModel()).isEqualTo("claude-opus-5-6");
			// The input count is exact. The output count is the 1 that Claude's first event
			// reported: the final count never arrived, so this is a lower bound.
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(1);
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.000068");
		});
	}

	@Test
	void anOllamaFailureAfterTextIsLoggedWithNoTokens() throws Exception {
		claudeApi.replyWith(401, CLAUDE_OVERLOADED);
		ollama.replyWith(200, ollamaText("qwen3.5:9b", "Hi from ") + """
				{"error": "an error was encountered while running the model"}
				""");

		List<SseEvent> events = stream();

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "error");
		assertThat(events.get(1).data()).contains("\"code\":\"provider_unavailable\"");
		// Ollama counts tokens only at the end of an answer, so none were seen.
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.isInterrupted()).isTrue();
			assertThat(row.getProvider()).isEqualTo("ollama");
			assertThat(row.getModel()).isEqualTo("qwen3.5:9b");
			assertThat(row.getInputTokens()).isZero();
			assertThat(row.getOutputTokens()).isZero();
		});
	}

	@Test
	void whenNoProviderCanStartTheStreamHasOneErrorEventAndNoRow() throws Exception {
		claudeApi.replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED);
		// Ollama gets no queued answer, so the fake server answers 500 each time.

		List<SseEvent> events = stream();

		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.name()).isEqualTo("error");
			assertThat(event.data()).contains("\"code\":\"provider_overloaded\"");
		});
		assertThat(ollama.requestCount()).isEqualTo(3);
		assertThat(usageRecords.count()).isZero();
	}

	@Test
	void theModelThatTookOverInsideClaudesStreamIsTheOneLogged() throws Exception {
		claudeApi.replyWith(200, claudeMessageStart("claude-opus-5-6", 12) + claudeText("Start with ")
				+ claudeEvent("content_block_start", """
						{"type": "content_block_start", "index": 1, "content_block": {"type": "fallback", \
						"from": {"model": "claude-opus-5-6"}, "to": {"model": "claude-opus-5"}, \
						"trigger": {"type": "refusal", "category": "cyber"}}}""")
				+ claudeText("bounds checks.") + claudeMessageDelta("end_turn", 30) + CLAUDE_MESSAGE_STOP);

		List<SseEvent> events = stream();

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "delta", "done");
		assertThat(events.get(2).data()).contains("\"model\":\"claude-opus-5\"");
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getModel()).isEqualTo("claude-opus-5");
			// claude-opus-5: 12 x $5 + 30 x $25 per million tokens.
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.00081");
		});
	}

	@Test
	void aRefusalEndsTheStreamWithAnErrorEventAndIsNotSentToOllama() throws Exception {
		claudeApi.replyWith(200, claudeMessageStart("claude-opus-5-6", 12) + claudeMessageDelta("refusal", 0)
				+ CLAUDE_MESSAGE_STOP);

		List<SseEvent> events = stream();

		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.name()).isEqualTo("error");
			assertThat(event.data()).contains("\"code\":\"provider_refused\"").contains("\"status\":422");
		});
		assertThat(ollama.requestCount()).isZero();
	}

	// What is checked before a stream starts fails as an ordinary HTTP error.

	@Test
	void aStreamRequestWithoutAKeyIsAnOrdinary401() {
		MvcTestResult result = post(null, STREAM_HELLO);

		assertThat(result).hasStatus(401).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(claudeApi.requestCount()).isZero();
	}

	@Test
	void aStreamRequestOverBudgetIsAnOrdinary402() {
		alfred.setLimits(BigDecimal.ZERO, null, null);
		projects.save(alfred);

		MvcTestResult result = post(alfredKey, STREAM_HELLO);

		assertThat(result).hasStatus(402).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("budget_exceeded");
		assertThat(claudeApi.requestCount()).isZero();
	}

	@Test
	void oneStreamUsesOneRequestOfTheRateLimit() throws Exception {
		claudeApi.replyWith(200, CLAUDE_ANSWER).replyWith(200, CLAUDE_ANSWER);

		// The limit here is two requests. If the end of a stream were counted as a request
		// of its own, the second stream would already be refused.
		assertThat(stream()).extracting(SseEvent::name).contains("done");
		assertThat(stream()).extracting(SseEvent::name).contains("done");

		MvcTestResult third = post(alfredKey, STREAM_HELLO);
		assertThat(third).hasStatus(429).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(third).bodyJson().extractingPath("$.code").isEqualTo("rate_limited");
		assertThat(claudeApi.requestCount()).isEqualTo(2);
	}

	@Test
	void aStreamThatUsesUpTheBudgetStillEndsNormally() throws Exception {
		// The budget is checked when the request arrives, not again when the stream ends.
		// This answer costs more than the whole budget, and must still end with "done".
		alfred.setLimits(new BigDecimal("0.01"), null, null);
		projects.save(alfred);
		claudeApi.replyWith(200, claudeStream("claude-opus-5-6", 1000, 1000, "end_turn", "Hi"));

		assertThat(stream()).extracting(SseEvent::name).containsExactly("delta", "done");

		// The next request is the one that is refused.
		assertThat(post(alfredKey, STREAM_HELLO)).hasStatus(402);
	}

}
