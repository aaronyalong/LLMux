-- One row for every call a provider answered: who called, which model answered,
-- how many tokens it used and how long the provider took.
--
-- project_id is nullable for now: until requests are authenticated (Phase 4) the
-- gateway does not know which project is calling. A later migration deletes the rows
-- without a project and makes the column NOT NULL.
CREATE TABLE usage_log (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_id    bigint,
    provider      varchar(32) NOT NULL,
    model         varchar(100) NOT NULL,
    input_tokens  bigint NOT NULL,
    output_tokens bigint NOT NULL,
    duration_ms   bigint NOT NULL,
    created_at    timestamptz NOT NULL,
    CONSTRAINT usage_log_project_id_fkey FOREIGN KEY (project_id) REFERENCES projects (id)
);
