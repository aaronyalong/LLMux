-- What each project has spent in each month: a running total, so that the budget check
-- reads one row instead of adding up the project's usage rows on every request.
--
-- month is the first day of the month in UTC. The application adds to cost_usd in the
-- same transaction that inserts a usage row, so the total is always the sum of that
-- project's usage_log.cost_usd for the month. cost_usd has the type it has in usage_log.
CREATE TABLE project_monthly_spend (
    project_id bigint NOT NULL,
    month      date NOT NULL,
    cost_usd   numeric(16, 8) NOT NULL,
    CONSTRAINT project_monthly_spend_pkey PRIMARY KEY (project_id, month),
    CONSTRAINT project_monthly_spend_project_id_fkey FOREIGN KEY (project_id) REFERENCES projects (id),
    CONSTRAINT project_monthly_spend_month_is_a_first CHECK (extract(day FROM month) = 1)
);

-- The totals for the usage rows that exist already. "AT TIME ZONE 'UTC'" makes the
-- month the UTC one whatever time zone the session that runs this migration is in.
INSERT INTO project_monthly_spend (project_id, month, cost_usd)
SELECT project_id, date_trunc('month', created_at AT TIME ZONE 'UTC')::date, sum(cost_usd)
FROM usage_log
GROUP BY 1, 2;
