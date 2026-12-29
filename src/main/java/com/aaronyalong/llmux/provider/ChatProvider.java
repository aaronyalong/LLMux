package com.aaronyalong.llmux.provider;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.error.ProviderException;

/**
 * One LLM provider the gateway can send a chat message to. The controller depends on
 * this interface, not on a particular provider, so that providers can be added and
 * tried in turn without the controller changing.
 */
public interface ChatProvider {

	/** A short fixed name, for example "claude". It is stored with every usage row. */
	String name();

	/**
	 * Sends one user message and returns the reply.
	 * @throws ProviderException for every failure; its kind says what went wrong
	 */
	ChatResponse chat(String message);

}
