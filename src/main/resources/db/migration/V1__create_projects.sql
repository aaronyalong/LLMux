-- A project is one caller of the gateway (for example Alfred), the unit that
-- API keys, rate limits, budgets and usage are attached to.
CREATE TABLE projects (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       varchar(100) NOT NULL,
    created_at timestamptz NOT NULL,
    CONSTRAINT projects_name_key UNIQUE (name)
);
