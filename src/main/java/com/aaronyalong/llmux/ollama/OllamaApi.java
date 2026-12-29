package com.aaronyalong.llmux.ollama;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The JSON shapes of Ollama's chat endpoint ({@code POST /api/chat}), limited to the
 * fields this gateway sends and reads. Fields not listed here are ignored when reading.
 * Reference: https://docs.ollama.com/api/chat
 */
final class OllamaApi {

	private OllamaApi() {
	}

	/**
	 * @param stream sent as true every time: the answer is read as it is produced
	 * @param think sent every time, because a model that can think does so unless told not to
	 */
	record ChatRequest(String model, List<Message> messages, boolean stream, boolean think) {
	}

	/**
	 * When thinking is on, the reasoning comes in a separate {@code thinking} field, which
	 * is not read here, so {@code content} is the answer alone.
	 */
	record Message(String role, String content) {
	}

	/**
	 * One line of the answer. Ollama streams one JSON object per line: each carries the
	 * next piece of text in {@code message.content}, and the last one has {@code done}
	 * true, the stop reason and the token counts. A failure in the middle of an answer is
	 * a line with only {@code error}.
	 *
	 * <p>The counts are objects, not primitives, because all lines but the last leave them out.
	 *
	 * @param done true on the last line of a complete answer
	 * @param doneReason why the model stopped, for example "stop" or "length"
	 * @param promptEvalCount tokens in the prompt
	 * @param evalCount tokens the model generated
	 */
	record ChatResult(
			String model,
			Message message,
			Boolean done,
			@JsonProperty("done_reason") String doneReason,
			@JsonProperty("prompt_eval_count") Long promptEvalCount,
			@JsonProperty("eval_count") Long evalCount,
			String error) {
	}

	/** Every error has this one shape: {@code {"error": "..."}}. */
	record ErrorBody(String error) {
	}

}
