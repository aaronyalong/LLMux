-- Every call is authenticated now, so every usage row belongs to a project and was
-- made with one API key.

-- Rows written before authentication existed have no project and cannot be assigned
-- to one. They were test traffic and are removed.
DELETE FROM usage_log WHERE project_id IS NULL;

ALTER TABLE usage_log ALTER COLUMN project_id SET NOT NULL;

-- Which key made the call. A project can have several keys, so this says more than
-- project_id does, for example when one key leaks. Keys are revoked, never deleted,
-- so the reference stays valid.
--
-- This statement fails on purpose if a row with a project is still present: such a
-- row cannot name its key, and this migration does not guess or delete it. The whole
-- migration then rolls back, including the DELETE above.
ALTER TABLE usage_log
    ADD COLUMN api_key_id bigint NOT NULL,
    ADD CONSTRAINT usage_log_api_key_id_fkey FOREIGN KEY (api_key_id) REFERENCES api_keys (id);
