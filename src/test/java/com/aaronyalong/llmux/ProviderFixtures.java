package com.aaronyalong.llmux;

import java.util.ArrayList;
import java.util.List;

/**
 * What the two providers send, for tests to answer with. The shapes are the ones in
 * https://platform.claude.com/docs/en/build-with-claude/streaming and
 * https://docs.ollama.com/api/chat. Text given to these methods is put into JSON as it
 * is, so it must not contain quotes, backslashes or line breaks.
 */
public final class ProviderFixtures {

	public static final String CLAUDE_STREAM_TYPE = "text/event-stream";

	public static final String OLLAMA_STREAM_TYPE = "application/x-ndjson";

	public static final String CLAUDE_MESSAGE_STOP = claudeEvent("message_stop", """
			{"type": "message_stop"}""");

	public static final String CLAUDE_PING = claudeEvent("ping", """
			{"type": "ping"}""");

	private ProviderFixtures() {
	}

	/** One server-sent event: its name, its data, and the empty line that ends it. */
	public static String claudeEvent(String type, String json) {
		return "event: " + type + "\ndata: " + json + "\n\n";
	}

	public static String claudeMessageStart(String model, long inputTokens) {
		return claudeEvent("message_start", """
				{"type": "message_start", "message": {"id": "msg_test", "type": "message", "role": "assistant", \
				"content": [], "model": "%s", "stop_reason": null, "stop_sequence": null, \
				"usage": {"input_tokens": %d, "output_tokens": 1}}}""".formatted(model, inputTokens));
	}

	/** A whole text block with one piece of text in it. */
	public static String claudeText(String text) {
		return claudeEvent("content_block_start", """
				{"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}}""")
				+ claudeEvent("content_block_delta", """
						{"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "%s"}}"""
					.formatted(text))
				+ claudeEvent("content_block_stop", """
						{"type": "content_block_stop", "index": 0}""");
	}

	public static String claudeMessageDelta(String stopReason, long outputTokens) {
		return claudeEvent("message_delta", """
				{"type": "message_delta", "delta": {"stop_reason": "%s", "stop_sequence": null}, \
				"usage": {"output_tokens": %d}}""".formatted(stopReason, outputTokens));
	}

	public static String claudeError(String errorType, String message) {
		return claudeEvent("error", """
				{"type": "error", "error": {"type": "%s", "message": "%s"}}""".formatted(errorType, message));
	}

	/** A complete answer, one list element per event group, so that it can be sent piece by piece. */
	public static List<String> claudeEvents(String model, long inputTokens, long outputTokens, String stopReason,
			String... texts) {
		List<String> events = new ArrayList<>();
		events.add(claudeMessageStart(model, inputTokens));
		events.add(CLAUDE_PING);
		for (String text : texts) {
			events.add(claudeText(text));
		}
		events.add(claudeMessageDelta(stopReason, outputTokens));
		events.add(CLAUDE_MESSAGE_STOP);
		return events;
	}

	/** A complete answer as one body. */
	public static String claudeStream(String model, long inputTokens, long outputTokens, String stopReason,
			String... texts) {
		return String.join("", claudeEvents(model, inputTokens, outputTokens, stopReason, texts));
	}

	public static String ollamaText(String model, String text) {
		return """
				{"model": "%s", "created_at": "2026-12-28T10:00:00.000000Z", \
				"message": {"role": "assistant", "content": "%s"}, "done": false}
				""".formatted(model, text);
	}

	public static String ollamaDone(String model, String doneReason, long inputTokens, long outputTokens) {
		return """
				{"model": "%s", "created_at": "2026-12-28T10:00:01.000000Z", \
				"message": {"role": "assistant", "content": ""}, "done": true, "done_reason": "%s", \
				"total_duration": 174560334, "prompt_eval_count": %d, "eval_count": %d}
				""".formatted(model, doneReason, inputTokens, outputTokens);
	}

	/** A complete answer, one list element per line. */
	public static List<String> ollamaLines(String model, long inputTokens, long outputTokens, String doneReason,
			String... texts) {
		List<String> lines = new ArrayList<>();
		for (String text : texts) {
			lines.add(ollamaText(model, text));
		}
		lines.add(ollamaDone(model, doneReason, inputTokens, outputTokens));
		return lines;
	}

	/** A complete answer as one body. */
	public static String ollamaStream(String model, long inputTokens, long outputTokens, String doneReason,
			String... texts) {
		return String.join("", ollamaLines(model, inputTokens, outputTokens, doneReason, texts));
	}

}
