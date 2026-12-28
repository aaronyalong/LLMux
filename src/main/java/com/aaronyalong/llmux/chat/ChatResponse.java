package com.aaronyalong.llmux.chat;

/**
 * @param reply the text of the answer; may be cut short when {@code stopReason} is "max_tokens"
 * @param model the model that produced the answer, which can differ from the configured one
 * after a fallback
 * @param stopReason why the model stopped, as reported by the provider
 */
public record ChatResponse(String reply, String model, String stopReason, Usage usage) {

	public record Usage(long inputTokens, long outputTokens) {
	}

}
