-- An API key lets one project call the gateway. The key itself is never stored:
-- key_hash is its SHA-256 digest in hex, and key_prefix is the first characters of
-- the key, kept only so that a key can be recognised in a list.
CREATE TABLE api_keys (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_id bigint NOT NULL,
    key_hash   varchar(64) NOT NULL,
    key_prefix varchar(16) NOT NULL,
    created_at timestamptz NOT NULL,
    revoked_at timestamptz,
    CONSTRAINT api_keys_project_id_fkey FOREIGN KEY (project_id) REFERENCES projects (id),
    CONSTRAINT api_keys_key_hash_key UNIQUE (key_hash)
);
