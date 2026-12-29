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
	 * @param stream sent as false every time: Ollama streams unless told not to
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
	 * The counts are objects, not primitives, so that a count Ollama leaves out is seen
	 * as missing instead of failing the whole reply.
	 *
	 * @param done true when the reply is complete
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
			@JsonProperty("eval_count") Long evalCount) {
	}

	/** Every error has this one shape: {@code {"error": "..."}}. */
	record ErrorBody(String error) {
	}

}
