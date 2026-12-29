package com.aaronyalong.llmux.ollama;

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
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.ollama.OllamaApi.ChatRequest;
import com.aaronyalong.llmux.ollama.OllamaApi.ChatResult;
import com.aaronyalong.llmux.ollama.OllamaApi.ErrorBody;
import com.aaronyalong.llmux.ollama.OllamaApi.Message;
import com.aaronyalong.llmux.provider.ChatListener;
import com.aaronyalong.llmux.provider.ChatProvider;
import com.aaronyalong.llmux.provider.TransportFailures;

/**
 * Calls a local Ollama server. As with the Claude client, every failure leaves this
 * class as a {@link ProviderException}, and the answer is always read as a stream.
 */
public class OllamaClient implements ChatProvider {

	private static final String NAME = "ollama";

	private static final Logger log = LoggerFactory.getLogger(OllamaClient.class);

	/** Reads one line at a time. RestClient's own JSON conversion only handles a whole body. */
	private static final JsonMapper JSON = JsonMapper.builder().build();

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
	public ChatResponse chat(String message, ChatListener listener) {
		ChatRequest request = new ChatRequest(props.model(), List.of(new Message("user", message)), true,
				props.think());

		long start = System.nanoTime();
		try {
			return http.post()
				.uri("/api/chat")
				.contentType(MediaType.APPLICATION_JSON)
				.body(request)
				.exchange((sent, response) -> {
					if (response.getStatusCode().isError()) {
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
			// Ollama answered with a 4xx or 5xx status.
			throw fromErrorResponse(ex);
		}
		catch (ResourceAccessException ex) {
			// No answer at all, or the connection failed while the answer was arriving. For a
			// local server the usual reason is that it is not running.
			Kind kind = TransportFailures.kindOf(ex, Duration.ofNanos(System.nanoTime() - start), props.readTimeout());
			log.warn("Ollama {}: {}", (kind == Kind.TIMEOUT) ? "timed out" : "could not be reached", ex.getMessage());
			throw (kind == Kind.TIMEOUT) ? new ProviderException(kind, "Ollama timed out.", ex)
					: new ProviderException(kind, "Ollama could not be reached.", ex);
		}
		catch (RestClientException ex) {
			log.warn("Ollama response could not be read: {}", ex.getMessage());
			throw new ProviderException(Kind.UNAVAILABLE, "Ollama returned a response that could not be read.", ex);
		}
	}

	/**
	 * Reads the answer to its end: one JSON object per line.
	 * @throws IOException when the connection fails while reading
	 */
	private ChatResponse readStream(InputStream body, ChatListener listener) throws IOException {
		BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
		StringBuilder reply = new StringBuilder();
		String model = null;
		ChatResult last = null;

		String line;
		while (last == null && (line = lines.readLine()) != null) {
			if (line.isBlank()) {
				continue;
			}
			ChatResult chunk = parse(line);
			if (chunk.error() != null) {
				// The status was already 200 when this went wrong, so the error is a line of the answer.
				log.warn("Ollama error inside the stream: {}", chunk.error());
				throw new ProviderException(Kind.UNAVAILABLE, "Ollama failed while answering.");
			}
			if (model == null && chunk.model() != null) {
				model = chunk.model();
				// Ollama counts tokens only at the end. Until then the model is all that is known.
				listener.onUsage(model, 0, 0);
			}
			String text = (chunk.message() != null) ? chunk.message().content() : null;
			if (text != null && !text.isEmpty()) {
				reply.append(text);
				listener.onText(text);
			}
			if (Boolean.TRUE.equals(chunk.done())) {
				last = chunk;
			}
		}

		if (last == null) {
			log.warn("Ollama stream ended without a line that says done.");
			throw new ProviderException(Kind.UNAVAILABLE, "Ollama returned an incomplete response.");
		}
		if (model == null) {
			model = props.model();
		}
		long inputTokens = orZero(last.promptEvalCount());
		long outputTokens = orZero(last.evalCount());
		listener.onUsage(model, inputTokens, outputTokens);
		return new ChatResponse(reply.toString(), NAME, model, stopReasonOf(last.doneReason()),
				new ChatResponse.Usage(inputTokens, outputTokens));
	}

	private static ChatResult parse(String json) {
		try {
			return JSON.readValue(json, ChatResult.class);
		}
		catch (JacksonException ex) {
			log.warn("Ollama sent a line that could not be read: {}", ex.getOriginalMessage());
			throw new ProviderException(Kind.UNAVAILABLE, "Ollama returned a response that could not be read.", ex);
		}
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
