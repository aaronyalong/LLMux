package com.aaronyalong.llmux.chat;

import java.time.Duration;

import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.provider.ProviderChain;
import com.aaronyalong.llmux.usage.UsageRecorder;

@RestController
@RequestMapping("/v1")
public class ChatController {

	private final ProviderChain providers;

	private final UsageRecorder usage;

	private final ChatStreamer streamer;

	ChatController(ProviderChain providers, UsageRecorder usage, ChatStreamer streamer) {
		this.providers = providers;
		this.usage = usage;
		this.streamer = streamer;
	}

	/**
	 * The security filter chain has already checked the API key before this method runs;
	 * {@code @AuthenticationPrincipal} hands over the key it found, with its project.
	 *
	 * <p>No database transaction is open while the provider is being called, so a slow
	 * answer does not hold a database connection. A failed call throws before the usage
	 * line and writes no row.
	 *
	 * <p>The usage row names the provider that answered. The duration is what the caller
	 * waited for the providers: it includes attempts that failed and the waits between them.
	 *
	 * <p>The return type is {@code Object} because there are two kinds of answer. Spring
	 * looks at what is actually returned: a {@link ChatResponse} is written as JSON, an
	 * {@link SseEmitter} keeps the response open as an event stream. The key, the rate
	 * limit, the budget and the request body have all been checked by the time either is
	 * chosen, so those fail as ordinary HTTP errors for a streaming caller too.
	 */
	@PostMapping("/chat")
	Object chat(@AuthenticationPrincipal ApiKey apiKey, @Valid @RequestBody ChatRequest request) {
		if (request.wantsStream()) {
			return streamer.start(apiKey, request.message());
		}
		long start = System.nanoTime();
		ChatResponse response = providers.chat(request.message());
		Duration duration = Duration.ofNanos(System.nanoTime() - start);

		usage.record(apiKey, response.provider(), response.model(), response.usage().inputTokens(),
				response.usage().outputTokens(), duration);
		return response;
	}

}
