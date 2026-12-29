package com.aaronyalong.llmux.chat;

/**
 * What a streamed answer is made of. Each record is the JSON in the {@code data:} line of
 * one server-sent event; the event's name is the constant next to it.
 */
final class ChatStreamEvents {

	/** Any number of these, in order: the answer, piece by piece. */
	static final String DELTA = "delta";

	/** Exactly one, last, when the answer is complete. */
	static final String DONE = "done";

	/**
	 * Instead of {@link #DONE}, when no complete answer could be given. Its data is the
	 * same problem JSON, with the same {@code code}, as the body of an HTTP error.
	 */
	static final String ERROR = "error";

	private ChatStreamEvents() {
	}

	record Delta(String text) {
	}

	/** The fields of a {@link ChatResponse} without the reply, which the deltas already carried. */
	record Done(String provider, String model, StopReason stopReason, ChatResponse.Usage usage) {
	}

}
