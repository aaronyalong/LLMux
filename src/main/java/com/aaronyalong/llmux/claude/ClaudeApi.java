package com.aaronyalong.llmux.claude;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The JSON shapes of the Claude Messages API ({@code POST /v1/messages}), limited to the
 * fields this gateway sends and reads. Fields not listed here are ignored when reading.
 * The response is always asked for as a stream of events.
 * Reference: https://platform.claude.com/docs/en/build-with-claude/streaming
 */
final class ClaudeApi {

	private ClaudeApi() {
	}

	record MessagesRequest(
			String model,
			@JsonProperty("max_tokens") int maxTokens,
			List<Message> messages,
			@JsonProperty("output_config") OutputConfig outputConfig,
			String fallbacks,
			boolean stream) {
	}

	record Message(String role, String content) {
	}

	record OutputConfig(String effort) {
	}

	/**
	 * One event of the stream. Every event has a {@code type}; which of the other fields
	 * are present depends on it, so the rest are null most of the time:
	 * <ul>
	 * <li>{@code message_start}: {@code message}, with the model and the first token counts</li>
	 * <li>{@code content_block_start}: {@code contentBlock}</li>
	 * <li>{@code content_block_delta}: {@code delta}, with a piece of text</li>
	 * <li>{@code message_delta}: {@code delta}, with the stop reason, and {@code usage}</li>
	 * <li>{@code error}: {@code error}</li>
	 * <li>{@code message_stop}, {@code content_block_stop}, {@code ping}: nothing else</li>
	 * </ul>
	 */
	record StreamEvent(
			String type,
			StreamMessage message,
			@JsonProperty("content_block") StreamBlock contentBlock,
			StreamDelta delta,
			StreamUsage usage,
			ErrorDetail error) {
	}

	record StreamMessage(String model, StreamUsage usage) {
	}

	/**
	 * The start of one block of the reply. A block of type "fallback" marks the point where
	 * the API handed a declined request to another model; {@code to} names that model.
	 */
	record StreamBlock(String type, ModelRef to) {
	}

	record ModelRef(String model) {
	}

	/**
	 * In a {@code content_block_delta}: {@code type} "text_delta" and {@code text}. Other
	 * types (thinking, signatures) carry nothing this gateway passes on.
	 * In a {@code message_delta}: {@code stopReason}.
	 */
	record StreamDelta(String type, String text, @JsonProperty("stop_reason") String stopReason) {
	}

	/**
	 * Token counts. Objects, not primitives, because an event carries only some of them.
	 * The counts in a {@code message_delta} are running totals, not increments.
	 */
	record StreamUsage(
			@JsonProperty("input_tokens") Long inputTokens,
			@JsonProperty("output_tokens") Long outputTokens) {
	}

	record ErrorResponse(ErrorDetail error, @JsonProperty("request_id") String requestId) {
	}

	record ErrorDetail(String type, String message) {
	}

}
