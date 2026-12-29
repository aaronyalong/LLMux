package com.aaronyalong.llmux.claude;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.claude.ClaudeApi.ErrorDetail;
import com.aaronyalong.llmux.claude.ClaudeApi.ErrorResponse;
import com.aaronyalong.llmux.claude.ClaudeApi.Message;
import com.aaronyalong.llmux.claude.ClaudeApi.MessagesRequest;
import com.aaronyalong.llmux.claude.ClaudeApi.OutputConfig;
import com.aaronyalong.llmux.claude.ClaudeApi.StreamBlock;
import com.aaronyalong.llmux.claude.ClaudeApi.StreamDelta;
import com.aaronyalong.llmux.claude.ClaudeApi.StreamEvent;
import com.aaronyalong.llmux.claude.ClaudeApi.StreamUsage;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.provider.ChatListener;
import com.aaronyalong.llmux.provider.ChatProvider;
import com.aaronyalong.llmux.provider.TransportFailures;

/**
 * Calls the Claude Messages API. Every failure leaves this class as a
 * {@link ProviderException}; nothing HTTP-specific leaks to the controller.
 *
 * <p>The answer is always read as a stream of events, also for a caller that wants the
 * whole reply at once. A long answer then arrives over a connection that is never idle
 * for long, and there is one way of reading a response instead of two.
 */
public class ClaudeClient implements ChatProvider {

	private static final String NAME = "claude";

	private static final Logger log = LoggerFactory.getLogger(ClaudeClient.class);

	private static final String API_VERSION = "2026-10-21";

	/** Lets the API re-run a request on another model when a safety classifier declines it. */
	private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

	/** Reads one event at a time. RestClient's own JSON conversion only handles a whole body. */
	private static final JsonMapper JSON = JsonMapper.builder().build();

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
	public ChatResponse chat(String message, ChatListener listener) {
		if (!props.hasApiKey()) {
			throw new ProviderException(Kind.NOT_CONFIGURED, "The Claude provider has no API key configured.");
		}
		MessagesRequest request = new MessagesRequest(props.model(), props.maxTokens(),
				List.of(new Message("user", message)), new OutputConfig(props.effort()), "default", true);

		long start = System.nanoTime();
		try {
			// exchange(), not retrieve(): it hands over the response while its body is still
			// arriving. When the function returns, the client reads whatever is left of the
			// body and keeps the connection for the next call. When reading stops early that
			// is the wrong thing to do, hence hangUp().
			return http.post()
				.uri("/v1/messages")
				.header("x-api-key", props.apiKey())
				.contentType(MediaType.APPLICATION_JSON)
				.body(request)
				.exchange((sent, response) -> {
					if (response.getStatusCode().isError()) {
						// An error before the stream starts is an ordinary JSON error response.
						throw response.createException();
					}
					InputStream body = response.getBody();
					try {
						return readStream(body, listener);
					}
					catch (IOException | RuntimeException stoppedEarly) {
						TransportFailures.hangUp(body);
						throw stoppedEarly;
					}
				});
		}
		catch (RestClientResponseException ex) {
			// The API answered with a 4xx or 5xx status.
			throw fromErrorResponse(ex);
		}
		catch (ResourceAccessException ex) {
			// No answer at all, or the connection failed while the answer was arriving.
			throw fromIoFailure(ex, Duration.ofNanos(System.nanoTime() - start));
		}
		catch (RestClientException ex) {
			log.warn("Claude API response could not be read: {}", ex.getMessage());
			throw new ProviderException(Kind.UNAVAILABLE, "The Claude API returned a response that could not be read.",
					ex);
		}
	}

	/**
	 * Reads the event stream to its end. The format is server-sent events: lines of
	 * {@code data: <json>}, with an empty line after each event. The {@code event:} lines
	 * are skipped, because the JSON repeats the event type.
	 * @throws IOException when the connection fails while reading; the caller of this
	 * method turns that into a ProviderException
	 */
	private ChatResponse readStream(InputStream body, ChatListener listener) throws IOException {
		BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
		StringBuilder data = new StringBuilder();
		StringBuilder reply = new StringBuilder();
		String model = null;
		long inputTokens = 0;
		long outputTokens = 0;
		String stopReason = null;
		boolean finished = false;

		String line;
		while (!finished && (line = lines.readLine()) != null) {
			if (line.startsWith("data:")) {
				data.append(line, 5, line.length());
				continue;
			}
			if (!line.isEmpty() || data.isEmpty()) {
				continue;
			}
			// An empty line: the event is complete.
			StreamEvent event = parse(data.toString());
			data.setLength(0);

			switch (event.type()) {
				case "message_start" -> {
					if (event.message() != null) {
						model = event.message().model();
						StreamUsage usage = event.message().usage();
						if (usage != null) {
							inputTokens = orElse(usage.inputTokens(), inputTokens);
							outputTokens = orElse(usage.outputTokens(), outputTokens);
						}
						listener.onUsage(model, inputTokens, outputTokens);
					}
				}
				case "content_block_start" -> {
					StreamBlock block = event.contentBlock();
					if (block != null && "fallback".equals(block.type()) && block.to() != null) {
						// The API handed a declined request to another model, which answers from here on.
						model = block.to().model();
						listener.onUsage(model, inputTokens, outputTokens);
					}
				}
				case "content_block_delta" -> {
					StreamDelta delta = event.delta();
					if (delta != null && "text_delta".equals(delta.type()) && delta.text() != null
							&& !delta.text().isEmpty()) {
						reply.append(delta.text());
						listener.onText(delta.text());
					}
				}
				case "message_delta" -> {
					if (event.delta() != null && event.delta().stopReason() != null) {
						stopReason = event.delta().stopReason();
					}
					if (event.usage() != null) {
						inputTokens = orElse(event.usage().inputTokens(), inputTokens);
						outputTokens = orElse(event.usage().outputTokens(), outputTokens);
						listener.onUsage(model, inputTokens, outputTokens);
					}
				}
				case "message_stop" -> finished = true;
				case "error" -> throw fromStreamError(event.error());
				// "ping", "content_block_stop" and event types added later.
				case null, default -> {
				}
			}
		}

		if (!finished) {
			log.warn("Claude API stream ended without a message_stop event.");
			throw new ProviderException(Kind.UNAVAILABLE, "The Claude API ended its answer early.");
		}
		// A refusal is an HTTP 200 like any answer, so it has to be checked for.
		if ("refusal".equals(stopReason)) {
			throw new ProviderException(Kind.REFUSED, "Claude declined to answer this request.");
		}
		return new ChatResponse(reply.toString(), NAME, model, stopReasonOf(stopReason),
				new ChatResponse.Usage(inputTokens, outputTokens));
	}

	private static long orElse(Long count, long otherwise) {
		return (count != null) ? count : otherwise;
	}

	private static StreamEvent parse(String json) {
		try {
			return JSON.readValue(json, StreamEvent.class);
		}
		catch (JacksonException ex) {
			log.warn("Claude API sent an event that could not be read: {}", ex.getOriginalMessage());
			throw new ProviderException(Kind.UNAVAILABLE, "The Claude API returned a response that could not be read.",
					ex);
		}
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
		return new ProviderException(kind, detailFor(kind, upstreamMessage), ex);
	}

	/**
	 * Once the stream has started the status is already 200, so an error arrives as an
	 * event instead. It names the same error types as the JSON error responses do.
	 */
	private ProviderException fromStreamError(ErrorDetail error) {
		String type = (error != null) ? error.type() : null;
		String upstreamMessage = (error != null) ? error.message() : null;
		log.warn("Claude API error inside the stream: type={} message={}", type, upstreamMessage);

		Kind kind = switch (type) {
			case "invalid_request_error" -> Kind.REJECTED_REQUEST;
			case "authentication_error", "billing_error", "permission_error", "not_found_error" -> Kind.MISCONFIGURED;
			case "request_too_large" -> Kind.REQUEST_TOO_LARGE;
			case "rate_limit_error" -> Kind.RATE_LIMITED;
			case "timeout_error" -> Kind.TIMEOUT;
			case "overloaded_error" -> Kind.OVERLOADED;
			case null, default -> Kind.UNAVAILABLE;
		};
		return new ProviderException(kind, detailFor(kind, upstreamMessage));
	}

	private static String detailFor(Kind kind, String upstreamMessage) {
		// Only errors about the caller's own input pass the provider's wording through.
		return switch (kind) {
			case REJECTED_REQUEST, REQUEST_TOO_LARGE ->
				(upstreamMessage != null) ? upstreamMessage : "The Claude API rejected the request.";
			case MISCONFIGURED -> "The Claude API did not accept the gateway's credentials or model.";
			case RATE_LIMITED -> "The Claude API rate limit was reached. Try again later.";
			case OVERLOADED -> "The Claude API is overloaded. Try again later.";
			case TIMEOUT -> "The Claude API timed out.";
			default -> "The Claude API returned an error.";
		};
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

	private ProviderException fromIoFailure(ResourceAccessException ex, Duration elapsed) {
		boolean timedOut = TransportFailures.kindOf(ex, elapsed, props.readTimeout()) == Kind.TIMEOUT;
		log.warn("Claude API {}: {}", timedOut ? "timed out" : "could not be reached", ex.getMessage());
		return timedOut ? new ProviderException(Kind.TIMEOUT, "The Claude API timed out.", ex)
				: new ProviderException(Kind.UNAVAILABLE, "The Claude API could not be reached.", ex);
	}

}
