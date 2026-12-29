package com.aaronyalong.llmux.chat;

import jakarta.validation.constraints.NotBlank;

/**
 * @param stream true to get the answer as server-sent events while it is produced;
 * false, or left out, to get it as one JSON response when it is complete. It is a
 * {@code Boolean} object, not a primitive, because a request may leave it out: the JSON
 * reader refuses a missing value for a primitive.
 */
public record ChatRequest(@NotBlank String message, Boolean stream) {

	public boolean wantsStream() {
		return Boolean.TRUE.equals(stream);
	}

}
