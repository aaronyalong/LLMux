package com.aaronyalong.llmux.provider;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.error.ProviderException;

/**
 * One LLM provider the gateway can send a chat message to. A provider knows nothing about
 * retries or about other providers: it makes one attempt and reports what happened.
 * {@link ProviderChain} decides what to do with a failure.
 */
public interface ChatProvider {

	/**
	 * A short fixed name, for example "claude". It is the name used in
	 * {@code llmux.providers}, returned to the caller and stored with every usage row.
	 */
	String name();

	/**
	 * Sends one user message and returns the finished reply, with
	 * {@link ChatResponse#provider()} set to {@link #name()}. While the answer is being
	 * produced, the listener is told each piece of text and the token counts seen so far.
	 * A caller that does not stream passes {@link ChatListener#NONE}; there is one method
	 * for both, so that retries and fallback are written once.
	 * @throws ProviderException for every failure of the provider, also one in the middle
	 * of an answer; its kind says what went wrong
	 * @throws RuntimeException whatever the listener threw, unchanged
	 */
	ChatResponse chat(String message, ChatListener listener);

}
