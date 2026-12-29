package com.aaronyalong.llmux.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

/**
 * The whole application with nothing mocked: the real Claude client, the real Ollama
 * client and the real chain between them. The two providers are fake HTTP servers on
 * this machine, so no test here reaches the real Claude API or a real Ollama. The waits
 * between retries are set to zero; the retries themselves still happen.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.retry-delays=0ms,0ms" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
@ExtendWith(OutputCaptureExtension.class)
class ChatFallbackTests {

	private static final FakeHttpServer claudeApi = new FakeHttpServer();

	private static final FakeHttpServer ollama = new FakeHttpServer();

	private static final String CLAUDE_ANSWER = """
			{"id": "msg_test", "type": "message", "role": "assistant", "model": "claude-opus-5-6",
			 "content": [{"type": "text", "text": "Hi from Claude"}],
			 "stop_reason": "end_turn",
			 "usage": {"input_tokens": 12, "output_tokens": 34}}
			""";

	private static final String CLAUDE_OVERLOADED = """
			{"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}, "request_id": "req_test"}
			""";

	private static final String CLAUDE_BAD_KEY = """
			{"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"},
			 "request_id": "req_test"}
			""";

	private static final String CLAUDE_BAD_REQUEST = """
			{"type": "error", "error": {"type": "invalid_request_error", "message": "the request is not valid"},
			 "request_id": "req_test"}
			""";

	private static final String OLLAMA_ANSWER = """
			{"model": "qwen3.5:9b", "created_at": "2026-12-28T10:00:00.000000Z",
			 "message": {"role": "assistant", "content": "Hi from Ollama"},
			 "done": true, "done_reason": "stop", "prompt_eval_count": 11, "eval_count": 18}
			""";

	private static final String OLLAMA_ERROR = """
			{"error": "the model failed to generate a response"}
			""";

	/**
	 * Runs before the application starts, because the servers' ports are only known at
	 * run time. Values registered here outrank every properties file.
	 */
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
		jdbc.sql("TRUNCATE usage_log, api_keys, projects").update();
		claudeApi.reset();
		ollama.reset();
	}

	private MvcTestResult postChat() {
		return mvc.post()
			.uri("/v1/chat")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + alfredKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"message": "Hello"}
					""")
			.exchange();
	}

	@Test
	void thePrimaryAnswersAndTheFallbackIsNotAsked() {
		claudeApi.replyWith(200, CLAUDE_ANSWER);

		assertThat(postChat()).hasStatusOk().bodyJson().isStrictlyEqualTo("""
				{"reply": "Hi from Claude",
				 "provider": "claude",
				 "model": "claude-opus-5-6",
				 "stopReason": "end_turn",
				 "usage": {"inputTokens": 12, "outputTokens": 34}}
				""");

		assertThat(claudeApi.requestCount()).isEqualTo(1);
		assertThat(ollama.requestCount()).isZero();
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProvider()).isEqualTo("claude");
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.000728");
		});
	}

	@Test
	void anOverloadedPrimaryIsRetriedTwiceThenTheFallbackAnswers() {
		claudeApi.replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED);
		ollama.replyWith(200, OLLAMA_ANSWER);

		// The caller can see who answered: provider and model are Ollama's. The stop reason
		// is in the same words as Claude's, although Ollama said "stop".
		assertThat(postChat()).hasStatusOk().bodyJson().isStrictlyEqualTo("""
				{"reply": "Hi from Ollama",
				 "provider": "ollama",
				 "model": "qwen3.5:9b",
				 "stopReason": "end_turn",
				 "usage": {"inputTokens": 11, "outputTokens": 18}}
				""");

		assertThat(claudeApi.requestCount()).isEqualTo(3);
		assertThat(ollama.requests()).singleElement().satisfies(request -> {
			assertThat(request.path()).isEqualTo("/api/chat");
			assertThat(request.body()).contains("\"model\":\"qwen3.5:9b\"")
				.contains("\"think\":false")
				.contains("\"content\":\"Hello\"");
		});
		// The call is logged with its tokens, and costs nothing.
		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProvider()).isEqualTo("ollama");
			assertThat(row.getModel()).isEqualTo("qwen3.5:9b");
			assertThat(row.getInputTokens()).isEqualTo(11);
			assertThat(row.getOutputTokens()).isEqualTo(18);
			assertThat(row.getCostUsd()).isEqualByComparingTo("0");
		});
	}

	@Test
	void aPrimaryThatRecoversOnARetryAnswersItself() {
		claudeApi.replyWith(529, CLAUDE_OVERLOADED).replyWith(200, CLAUDE_ANSWER);

		MvcTestResult result = postChat();

		assertThat(result).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("claude");
		assertThat(claudeApi.requestCount()).isEqualTo(2);
		assertThat(ollama.requestCount()).isZero();
	}

	@Test
	void aRejectedKeyFallsBackAtOnceAndIsLoggedAsAnError(CapturedOutput output) {
		claudeApi.replyWith(401, CLAUDE_BAD_KEY);
		ollama.replyWith(200, OLLAMA_ANSWER);

		MvcTestResult result = postChat();

		assertThat(result).hasStatusOk().bodyJson().extractingPath("$.provider").isEqualTo("ollama");
		// No retry with a key that was just rejected.
		assertThat(claudeApi.requestCount()).isEqualTo(1);
		assertThat(output.getAll().lines().filter(line -> line.contains("Provider claude cannot be used")))
			.singleElement()
			.asString()
			.contains("ERROR")
			.contains("MISCONFIGURED")
			.contains("Falling back to ollama");
		assertThat(output.getAll()).doesNotContain("key-from-test");
	}

	@Test
	void aRejectedRequestIsNotSentToTheFallback() {
		claudeApi.replyWith(400, CLAUDE_BAD_REQUEST);

		MvcTestResult result = postChat();

		assertThat(result).hasStatus(400).bodyJson().extractingPath("$.code").isEqualTo("provider_rejected_request");
		assertThat(claudeApi.requestCount()).isEqualTo(1);
		assertThat(ollama.requestCount()).isZero();
		assertThat(usageRecords.count()).isZero();
	}

	@Test
	void whenBothProvidersFailTheCallerGetsThePrimarysError() {
		claudeApi.replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED).replyWith(529, CLAUDE_OVERLOADED);
		ollama.replyWith(500, OLLAMA_ERROR).replyWith(500, OLLAMA_ERROR).replyWith(500, OLLAMA_ERROR);

		MvcTestResult result = postChat();

		// 503 "overloaded" is Claude's failure. Ollama's would have been a 502.
		assertThat(result).hasStatus(503).bodyJson().extractingPath("$.code").isEqualTo("provider_overloaded");
		assertThat(claudeApi.requestCount()).isEqualTo(3);
		assertThat(ollama.requestCount()).isEqualTo(3);
		assertThat(usageRecords.count()).isZero();
	}

	@Test
	void overBudgetIsStillA402AndNoProviderIsAsked() {
		// A budget of zero blocks every chat call, although Ollama would answer for free.
		alfred.setLimits(BigDecimal.ZERO, null, null);
		projects.save(alfred);
		ollama.replyWith(200, OLLAMA_ANSWER);

		MvcTestResult result = postChat();

		assertThat(result).hasStatus(402).bodyJson().extractingPath("$.code").isEqualTo("budget_exceeded");
		assertThat(claudeApi.requestCount()).isZero();
		assertThat(ollama.requestCount()).isZero();
	}

}
