package com.aaronyalong.llmux.ollama;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.ollama.OllamaApi.ChatRequest;
import com.aaronyalong.llmux.ollama.OllamaApi.ChatResult;
import com.aaronyalong.llmux.ollama.OllamaApi.ErrorBody;
import com.aaronyalong.llmux.ollama.OllamaApi.Message;
import com.aaronyalong.llmux.provider.ChatProvider;
import com.aaronyalong.llmux.provider.TransportFailures;

/**
 * Calls a local Ollama server. As with the Claude client, every failure leaves this
 * class as a {@link ProviderException}.
 */
public class OllamaClient implements ChatProvider {

	private static final String NAME = "ollama";

	private static final Logger log = LoggerFactory.getLogger(OllamaClient.class);

	private final RestClient http;

	private final OllamaProperties props;

	public OllamaClient(RestClient.Builder builder, OllamaProperties props) {
		this.props = props;
		this.http = builder.baseUrl(props.baseUrl()).build();
	}

	@Override
	public String name() {
		return NAME;
	}

	@Override
	public ChatResponse chat(String message) {
		ChatRequest request = new ChatRequest(props.model(), List.of(new Message("user", message)), false,
				props.think());

		ChatResult result;
		try {
			result = http.post()
				.uri("/api/chat")
				.contentType(MediaType.APPLICATION_JSON)
				.body(request)
				.retrieve()
				.body(ChatResult.class);
		}
		catch (RestClientResponseException ex) {
			// Ollama answered with a 4xx or 5xx status.
			throw fromErrorResponse(ex);
		}
		catch (ResourceAccessException ex) {
			// No answer at all. For a local server the usual reason is that it is not running.
			Kind kind = TransportFailures.kindOf(ex);
			log.warn("Ollama {}: {}", (kind == Kind.TIMEOUT) ? "timed out" : "could not be reached", ex.getMessage());
			throw (kind == Kind.TIMEOUT) ? new ProviderException(kind, "Ollama timed out.", ex)
					: new ProviderException(kind, "Ollama could not be reached.", ex);
		}
		catch (RestClientException ex) {
			// A 2xx answer whose body could not be read as JSON.
			log.warn("Ollama returned an unreadable success response: {}", ex.getMessage());
			throw new ProviderException(Kind.UNAVAILABLE, "Ollama returned a response that could not be read.", ex);
		}

		if (result == null || result.message() == null || result.message().content() == null) {
			throw new ProviderException(Kind.UNAVAILABLE, "Ollama returned an empty response.");
		}
		if (!Boolean.TRUE.equals(result.done())) {
			throw new ProviderException(Kind.UNAVAILABLE, "Ollama returned an incomplete response.");
		}

		String model = (result.model() != null) ? result.model() : props.model();
		ChatResponse.Usage usage = new ChatResponse.Usage(orZero(result.promptEvalCount()),
				orZero(result.evalCount()));
		return new ChatResponse(result.message().content(), NAME, model, stopReasonOf(result.doneReason()), usage);
	}

	/** Ollama's words for why it stopped ({@code done_reason}), in the gateway's. */
	static StopReason stopReasonOf(String doneReason) {
		return switch (doneReason) {
			case "stop" -> StopReason.END_TURN;
			case "length" -> StopReason.MAX_TOKENS;
			case null, default -> {
				log.warn("Ollama stopped for a reason the gateway has no word for: {}", doneReason);
				yield StopReason.OTHER;
			}
		};
	}

	private static long orZero(Long count) {
		return (count != null) ? count : 0;
	}

	private ProviderException fromErrorResponse(RestClientResponseException ex) {
		int status = ex.getStatusCode().value();
		String upstreamMessage = readErrorMessage(ex);
		log.warn("Ollama error: status={} message={}", status, upstreamMessage);

		Kind kind = switch (status) {
			case 400 -> Kind.REJECTED_REQUEST;
			// 404 is what Ollama answers when the configured model has not been pulled.
			case 401, 402, 403, 404 -> Kind.MISCONFIGURED;
			case 413 -> Kind.REQUEST_TOO_LARGE;
			case 429 -> Kind.RATE_LIMITED;
			// A local server answers 503 when its queue of waiting requests is full.
			case 503 -> Kind.OVERLOADED;
			default -> Kind.UNAVAILABLE;
		};
		// Only errors about the caller's own input pass the provider's wording through.
		String detail = switch (kind) {
			case REJECTED_REQUEST, REQUEST_TOO_LARGE ->
				(upstreamMessage != null) ? upstreamMessage : "Ollama rejected the request.";
			case MISCONFIGURED -> "Ollama did not accept the gateway's model or credentials.";
			case RATE_LIMITED -> "The Ollama rate limit was reached. Try again later.";
			case OVERLOADED -> "Ollama is overloaded. Try again later.";
			default -> "Ollama returned an error.";
		};
		return new ProviderException(kind, detail, ex);
	}

	private static String readErrorMessage(RestClientResponseException ex) {
		try {
			ErrorBody body = ex.getResponseBodyAs(ErrorBody.class);
			return (body != null) ? body.error() : null;
		}
		catch (RuntimeException notJson) {
			return null;
		}
	}

}
