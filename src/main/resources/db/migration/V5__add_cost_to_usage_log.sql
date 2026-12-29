-- What each call cost, in US dollars, worked out from the price table when the row is
-- written. Storing it per row means a later price change does not rewrite the past.
-- numeric is exact; 8 decimal places are enough for a single token at $0.01 per million.
ALTER TABLE usage_log ADD COLUMN cost_usd numeric(16, 8);

-- Rows written before this column existed are priced at the list prices of 2026-12-28,
-- in dollars per million tokens (input, output). A model without a price here gets the
-- highest one, as the application does.
UPDATE usage_log
SET cost_usd = CASE
        WHEN model IN ('claude-opus-5-6', 'claude-opus-5-5') THEN input_tokens * 4 + output_tokens * 20
        ELSE input_tokens * 5 + output_tokens * 25
    END / 1000000.0;

ALTER TABLE usage_log ALTER COLUMN cost_usd SET NOT NULL;

-- The budget check sums one project's rows for the current month on every chat request.
CREATE INDEX usage_log_project_id_created_at_idx ON usage_log (project_id, created_at);
