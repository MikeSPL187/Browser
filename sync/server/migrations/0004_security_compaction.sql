ALTER TABLE server_state ADD COLUMN token_pepper BLOB;

ALTER TABLE v2_workspace_state ADD COLUMN compacted_before_sequence INTEGER NOT NULL DEFAULT 0
    CHECK(compacted_before_sequence >= 0);

CREATE TABLE v2_checkpoints (
    workspace_id TEXT NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    target_device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    revision INTEGER NOT NULL CHECK(revision >= 0),
    schema_version INTEGER NOT NULL CHECK(schema_version = 2),
    crypto_version INTEGER NOT NULL CHECK(crypto_version = 1),
    key_version INTEGER NOT NULL CHECK(key_version >= 1),
    nonce TEXT NOT NULL,
    ciphertext TEXT NOT NULL,
    updated_at INTEGER NOT NULL,
    PRIMARY KEY(workspace_id, target_device_id)
);
