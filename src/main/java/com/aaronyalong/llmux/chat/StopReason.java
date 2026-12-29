package com.aaronyalong.llmux.chat;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Why a model stopped, in the gateway's own words. Every provider has its own words for
 * this; each provider class translates them, so a caller checks one vocabulary whoever
 * answered. Being an enum, nothing outside this list can reach a caller.
 */
public enum StopReason {

	/** The model finished its answer. */
	END_TURN("end_turn"),

	/** The answer was cut off because a length limit was reached. */
	MAX_TOKENS("max_tokens"),

	/** The provider gave a reason this gateway has no word for. The provider's word is in the log. */
	OTHER("other");

	private final String value;

	StopReason(String value) {
		this.value = value;
	}

	/** {@code @JsonValue}: this text, not the constant's name, is what appears in the JSON response. */
	@JsonValue
	public String value() {
		return value;
	}

}
