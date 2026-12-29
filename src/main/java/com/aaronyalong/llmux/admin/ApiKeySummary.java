package com.aaronyalong.llmux.admin;

import com.aaronyalong.llmux.apikey.ApiKey;

/**
 * What a key list shows. The key itself is not stored, so it cannot appear here, and
 * the hash is deliberately left out. The id is included because revoking needs it.
 *
 * @param status "active" or "revoked"
 */
record ApiKeySummary(Long id, String keyPrefix, String status) {

	static ApiKeySummary of(ApiKey apiKey) {
		return new ApiKeySummary(apiKey.getId(), apiKey.getKeyPrefix(), apiKey.isRevoked() ? "revoked" : "active");
	}

}
