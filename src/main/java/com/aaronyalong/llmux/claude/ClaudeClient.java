package com.aaronyalong.llmux.claude;

import java.util.List;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.claude.ClaudeApi.ContentBlock;
import com.aaronyalong.llmux.claude.ClaudeApi.ErrorResponse;
import com.aaronyalong.llmux.claude.ClaudeApi.Message;
import com.aaronyalong.llmux.claude.ClaudeApi.MessagesRequest;
import com.aaronyalong.llmux.claude.ClaudeApi.MessagesResponse;
import com.aaronyalong.llmux.claude.ClaudeApi.OutputConfig;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.provider.ChatProvider;
import com.aaronyalong.llmux.provider.TransportFailures;

/**
 * Calls the Claude Messages API. Every failure leaves this class as a
 * {@link ProviderException}; nothing HTTP-specific leaks to the controller.
 */
public class ClaudeClient implements ChatProvider {

	private static final String NAME = "claude";

	private static final Logger log = LoggerFactory.getLogger(ClaudeClient.class);

	private static final String API_VERSION = "2026-10-21";

	/** Lets the API re-run a request on another model when a safety classifier declines it. */
	private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

	private final RestClient http;

	private final ClaudeProperties props;

	public ClaudeClient(RestClient.Builder builder, ClaudeProperties props) {
		this.props = props;
		this.http = builder
			.baseUrl(props.baseUrl())
			.defaultHeader("anthropic-version", API_VERSION)
			.defaultHeader("anthropic-beta", FALLBACK_BETA)
			.build();
	}

	@Override
	public String name() {
		return NAME;
	}

	@Override
	public ChatResponse chat(String message) {
		if (!props.hasApiKey()) {
			throw new ProviderException(Kind.NOT_CONFIGURED, "The Claude provider has no API key configured.");
		}
		MessagesRequest request = new MessagesRequest(props.model(), props.maxTokens(),
				List.of(new Message("user", message)), new OutputConfig(props.effort()), "default");

		MessagesResponse response;
		try {
			response = http.post()
				.uri("/v1/messages")
				.header("x-api-key", props.apiKey())
				.contentType(MediaType.APPLICATION_JSON)
				.body(request)
				.retrieve()
				.body(MessagesResponse.class);
		}
		catch (RestClientResponseException ex) {
			// The API answered with a 4xx or 5xx status.
			throw fromErrorResponse(ex);
		}
		catch (ResourceAccessException ex) {
			// No answer at all: connection failure or timeout.
			throw fromIoFailure(ex);
		}
		catch (RestClientException ex) {
			// A 2xx answer whose body could not be read as JSON.
			log.warn("Claude API returned an unreadable success response: {}", ex.getMessage());
			throw new ProviderException(Kind.UNAVAILABLE, "The Claude API returned a response that could not be read.",
					ex);
		}

		if (response == null || response.content() == null) {
			throw new ProviderException(Kind.UNAVAILABLE, "The Claude API returned an empty response.");
		}
		// A refusal is an HTTP 200 with no usable text, so it has to be checked before reading content.
		if ("refusal".equals(response.stopReason())) {
			throw new ProviderException(Kind.REFUSED, "Claude declined to answer this request.");
		}

		String reply = response.content()
			.stream()
			.filter(block -> "text".equals(block.type()) && block.text() != null)
			.map(ContentBlock::text)
			.collect(Collectors.joining());
		ChatResponse.Usage usage = (response.usage() != null)
				? new ChatResponse.Usage(response.usage().inputTokens(), response.usage().outputTokens())
				: new ChatResponse.Usage(0, 0);
		return new ChatResponse(reply, NAME, response.model(), stopReasonOf(response.stopReason()), usage);
	}

	/**
	 * Claude's words for why it stopped, in the gateway's. "refusal" never gets here: it
	 * is turned into an error before this is called.
	 */
	static StopReason stopReasonOf(String claudeStopReason) {
		return switch (claudeStopReason) {
			case "end_turn", "stop_sequence" -> StopReason.END_TURN;
			// The second one means the model's whole context window filled up: also cut off.
			case "max_tokens", "model_context_window_exceeded" -> StopReason.MAX_TOKENS;
			case null, default -> {
				log.warn("Claude stopped for a reason the gateway has no word for: {}", claudeStopReason);
				yield StopReason.OTHER;
			}
		};
	}

	private ProviderException fromErrorResponse(RestClientResponseException ex) {
		int status = ex.getStatusCode().value();
		ErrorResponse body = readErrorBody(ex);
		String upstreamType = (body != null && body.error() != null) ? body.error().type() : null;
		String upstreamMessage = (body != null && body.error() != null) ? body.error().message() : null;
		log.warn("Claude API error: status={} type={} request_id={} message={}", status, upstreamType,
				(body != null) ? body.requestId() : null, upstreamMessage);

		Kind kind = switch (status) {
			case 400 -> Kind.REJECTED_REQUEST;
			case 401, 402, 403, 404 -> Kind.MISCONFIGURED;
			case 413 -> Kind.REQUEST_TOO_LARGE;
			case 429 -> Kind.RATE_LIMITED;
			case 504 -> Kind.TIMEOUT;
			case 529 -> Kind.OVERLOADED;
			default -> Kind.UNAVAILABLE;
		};
		// Only errors about the caller's own input pass the provider's wording through.
		String detail = switch (kind) {
			case REJECTED_REQUEST, REQUEST_TOO_LARGE ->
				(upstreamMessage != null) ? upstreamMessage : "The Claude API rejected the request.";
			case MISCONFIGURED -> "The Claude API did not accept the gateway's credentials or model.";
			case RATE_LIMITED -> "The Claude API rate limit was reached. Try again later.";
			case OVERLOADED -> "The Claude API is overloaded. Try again later.";
			case TIMEOUT -> "The Claude API timed out.";
			default -> "The Claude API returned an error.";
		};
		return new ProviderException(kind, detail, ex);
	}

	private static ErrorResponse readErrorBody(RestClientResponseException ex) {
		try {
			return ex.getResponseBodyAs(ErrorResponse.class);
		}
		catch (RuntimeException notJson) {
			// For example an HTML error page from a proxy. The status code is enough to go on.
			return null;
		}
	}

	private ProviderException fromIoFailure(ResourceAccessException ex) {
		boolean timedOut = TransportFailures.kindOf(ex) == Kind.TIMEOUT;
		log.warn("Claude API {}: {}", timedOut ? "timed out" : "could not be reached", ex.getMessage());
		return timedOut ? new ProviderException(Kind.TIMEOUT, "The Claude API timed out.", ex)
				: new ProviderException(Kind.UNAVAILABLE, "The Claude API could not be reached.", ex);
	}

}
