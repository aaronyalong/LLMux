package com.aaronyalong.llmux.provider;

/**
 * Hears about an answer while a provider is still producing it. A provider calls these
 * methods on the thread that is reading its response, in the order things arrive.
 *
 * <p>Only {@link #onText} has to be implemented, so a lambda can be a listener.
 */
@FunctionalInterface
public interface ChatListener {

	/** For a caller that only wants the finished reply. */
	ChatListener NONE = text -> {
	};

	/**
	 * The next piece of the answer. Throwing from here stops the provider call: the
	 * exception comes back out of {@link ChatProvider#chat} unchanged, and the connection
	 * to the provider is closed.
	 */
	void onText(String text);

	/**
	 * What the provider has reported about this call so far. It can be called more than
	 * once; the latest call replaces the earlier ones. When a stream is cut short, the
	 * last values heard here are all that is known about its usage.
	 * @param model the model that is answering
	 * @param outputTokens a lower bound until the answer is complete
	 */
	default void onUsage(String model, long inputTokens, long outputTokens) {
	}

}
