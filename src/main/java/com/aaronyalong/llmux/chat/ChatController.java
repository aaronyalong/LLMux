package com.aaronyalong.llmux.chat;

import java.time.Duration;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.usage.UsageRecorder;

@RestController
@RequestMapping("/v1")
public class ChatController {

	private final ClaudeClient claude;

	private final UsageRecorder usage;

	ChatController(ClaudeClient claude, UsageRecorder usage) {
		this.claude = claude;
		this.usage = usage;
	}

	/**
	 * No database transaction is open while the provider is being called, so a slow
	 * answer does not hold a database connection. A failed call throws before the usage
	 * line and writes no row.
	 */
	@PostMapping("/chat")
	ChatResponse chat(@Valid @RequestBody ChatRequest request) {
		long start = System.nanoTime();
		ChatResponse response = claude.chat(request.message());
		Duration duration = Duration.ofNanos(System.nanoTime() - start);

		// The project is null until Phase 4 adds authentication.
		usage.record(null, ClaudeClient.PROVIDER, response.model(), response.usage().inputTokens(),
				response.usage().outputTokens(), duration);
		return response;
	}

}
