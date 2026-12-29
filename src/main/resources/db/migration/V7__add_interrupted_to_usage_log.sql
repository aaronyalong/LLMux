-- A streamed answer can be cut short: the caller stops listening, or the provider fails
-- partway. The provider has produced tokens by then, so the call is still logged, but its
-- final token counts never arrived. Such a row holds the last counts that were seen: the
-- output count, and so the cost, is a lower bound.
--
-- Existing rows are all complete answers, hence the default.
ALTER TABLE usage_log ADD COLUMN interrupted boolean NOT NULL DEFAULT false;
