package com.aaronyalong.llmux.claude;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The JSON shapes of the Claude Messages API ({@code POST /v1/messages}), limited to the
 * fields this gateway sends and reads. Fields not listed here are ignored when reading.
 */
final class ClaudeApi {

	private ClaudeApi() {
	}

	record MessagesRequest(
			String model,
			@JsonProperty("max_tokens") int maxTokens,
			List<Message> messages,
			@JsonProperty("output_config") OutputConfig outputConfig,
			String fallbacks) {
	}

	record Message(String role, String content) {
	}

	record OutputConfig(String effort) {
	}

	record MessagesResponse(
			String model,
			List<ContentBlock> content,
			@JsonProperty("stop_reason") String stopReason,
			Usage usage) {
	}

	/** One block of the reply. Only blocks of type "text" carry {@code text}. */
	record ContentBlock(String type, String text) {
	}

	record Usage(
			@JsonProperty("input_tokens") long inputTokens,
			@JsonProperty("output_tokens") long outputTokens) {
	}

	record ErrorResponse(ErrorDetail error, @JsonProperty("request_id") String requestId) {
	}

	record ErrorDetail(String type, String message) {
	}

}
