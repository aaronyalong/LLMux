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
	 * Sends one user message and returns the reply, with {@link ChatResponse#provider()}
	 * set to {@link #name()}.
	 * @throws ProviderException for every failure; its kind says what went wrong
	 */
	ChatResponse chat(String message);

}
