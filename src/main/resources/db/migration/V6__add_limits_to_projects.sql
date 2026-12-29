-- Per-project settings. NULL in any of them means "use the default from the
-- application's configuration".
ALTER TABLE projects
    ADD COLUMN monthly_budget_usd numeric(10, 2),
    ADD COLUMN rate_limit_burst integer,
    ADD COLUMN rate_limit_requests_per_minute integer,
    ADD CONSTRAINT projects_monthly_budget_usd_check CHECK (monthly_budget_usd >= 0),
    ADD CONSTRAINT projects_rate_limit_burst_check CHECK (rate_limit_burst > 0),
    ADD CONSTRAINT projects_rate_limit_requests_per_minute_check CHECK (rate_limit_requests_per_minute > 0);
