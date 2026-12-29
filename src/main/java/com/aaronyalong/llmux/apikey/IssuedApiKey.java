package com.aaronyalong.llmux.apikey;

/**
 * The result of issuing a key, and the only place the key itself ever appears. It is
 * not an entity and is never saved: once the caller drops it, the key cannot be
 * recovered, only revoked and replaced.
 */
public record IssuedApiKey(Long id, String key, String keyPrefix) {

	/** Keeps the key out of logs if this object is ever printed. */
	@Override
	public String toString() {
		return "IssuedApiKey[id=" + id + ", key=" + keyPrefix + "...]";
	}

}
