package com.aaronyalong.llmux.chat;

/**
 * @param reply the text of the answer; may be cut short, see {@code stopReason}
 * @param provider the provider that answered, which is not the first configured one after a
 * fallback
 * @param model the model that produced the answer, which can differ from the configured one
 * after a fallback
 * @param stopReason why the model stopped, in the provider's own words: Claude says
 * "end_turn" or "max_tokens" where Ollama says "stop" or "length"
 */
public record ChatResponse(String reply, String provider, String model, String stopReason, Usage usage) {

	public record Usage(long inputTokens, long outputTokens) {
	}

}
