package sqlite

import (
	"bytes"
	"context"
	"database/sql"
	"errors"
	"fmt"
	"time"

	"github.com/sk2andy/candy-browser/sync/server/internal/store"
)

func (s *Store) PushDelta(ctx context.Context, auth store.AuthContext, change store.Change) (store.PushResult, string, error) {
	tx, err := s.writer.BeginTx(ctx, nil)
	if err != nil {
		return store.PushResult{}, "", err
	}
	defer tx.Rollback()

	epoch, err := epochFrom(tx.QueryRowContext(ctx, `SELECT server_epoch FROM server_state WHERE singleton = 1`))
	if err != nil {
		return store.PushResult{}, "", err
	}
	if err := requireActiveDevice(ctx, tx, auth.WorkspaceID, auth.AccountID, auth.DeviceID); err != nil {
		return store.PushResult{}, "", err
	}

	change.WorkspaceID = auth.WorkspaceID
	change.DeviceID = auth.DeviceID
	change.Entity = "tabs"
	change.Operation = "delta"
	change.Revision = change.BaseRevision + 1
	digest, err := changeHash(change)
	if err != nil {
		return store.PushResult{}, "", err
	}
	var existing store.PushResult
	var existingHash []byte
	err = tx.QueryRowContext(ctx, `
		SELECT sequence, revision, envelope_hash
		FROM v2_changes
		WHERE workspace_id = ? AND writer_device_id = ? AND change_id = ?`,
		auth.WorkspaceID, auth.DeviceID, change.ChangeID,
	).Scan(&existing.Sequence, &existing.Revision, &existingHash)
	if err == nil {
		if !bytes.Equal(existingHash, digest) {
			return store.PushResult{}, "", fmt.Errorf("%w: change %s", store.ErrIdempotencyConflict, change.ChangeID)
		}
		existing.ChangeID = change.ChangeID
		existing.Duplicate = true
		if err := tx.Commit(); err != nil {
			return store.PushResult{}, "", err
		}
		return existing, formatCursor(epoch, existing.Sequence), nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return store.PushResult{}, "", err
	}
	if err := requireActiveTarget(ctx, tx, auth.WorkspaceID, change.EntityID); err != nil {
		return store.PushResult{}, "", err
	}

	var current int64
	err = tx.QueryRowContext(ctx, `
		SELECT revision FROM v2_tab_heads
		WHERE workspace_id = ? AND target_device_id = ?`, auth.WorkspaceID, change.EntityID).Scan(&current)
	if errors.Is(err, sql.ErrNoRows) {
		current = 0
	} else if err != nil {
		return store.PushResult{}, "", err
	}
	if current != change.BaseRevision {
		return store.PushResult{}, "", fmt.Errorf("%w: tabs/%s is at %d", store.ErrRevisionConflict, change.EntityID, current)
	}
	if _, err := tx.ExecContext(ctx, `UPDATE workspaces SET protocol_floor = 2 WHERE id = ?`, auth.WorkspaceID); err != nil {
		return store.PushResult{}, "", err
	}

	var sequence int64
	err = tx.QueryRowContext(ctx, `
		UPDATE v2_workspace_state
		SET head_sequence = head_sequence + 1
		WHERE workspace_id = ?
		RETURNING head_sequence`, auth.WorkspaceID).Scan(&sequence)
	if errors.Is(err, sql.ErrNoRows) {
		return store.PushResult{}, "", store.ErrConflict
	}
	if err != nil {
		return store.PushResult{}, "", err
	}
	_, err = tx.ExecContext(ctx, `
		INSERT INTO v2_changes(
			workspace_id, sequence, change_id, mutation_id, writer_device_id,
			target_device_id, base_revision, revision, schema_version,
			crypto_version, key_version, nonce, ciphertext, envelope_hash, created_at
		) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		auth.WorkspaceID, sequence, change.ChangeID, change.MutationID, auth.DeviceID,
		change.EntityID, change.BaseRevision, change.Revision, change.SchemaVersion,
		change.CryptoVersion, change.KeyVersion, change.Nonce, change.Ciphertext, digest,
		time.Now().UnixMilli(),
	)
	if err != nil {
		if isConstraintError(err) {
			return store.PushResult{}, "", fmt.Errorf("%w: change or mutation already exists", store.ErrIdempotencyConflict)
		}
		return store.PushResult{}, "", err
	}
	_, err = tx.ExecContext(ctx, `
		INSERT INTO v2_tab_heads(workspace_id, target_device_id, revision)
		VALUES(?, ?, ?)
		ON CONFLICT(workspace_id, target_device_id) DO UPDATE SET revision = excluded.revision`,
		auth.WorkspaceID, change.EntityID, change.Revision,
	)
	if err != nil {
		return store.PushResult{}, "", err
	}
	if err := tx.Commit(); err != nil {
		return store.PushResult{}, "", err
	}
	return store.PushResult{
		ChangeID: change.ChangeID,
		Sequence: sequence,
		Revision: change.Revision,
	}, formatCursor(epoch, sequence), nil
}

func (s *Store) PullDeltas(ctx context.Context, auth store.AuthContext, epoch string, after int64, limit int) (store.PullResult, error) {
	tx, err := s.reader.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return store.PullResult{}, err
	}
	defer tx.Rollback()

	var currentEpoch string
	var head int64
	var compactedBefore int64
	err = tx.QueryRowContext(ctx, `
		SELECT ss.server_epoch, v.head_sequence, v.compacted_before_sequence
		FROM server_state ss
		JOIN v2_workspace_state v ON v.workspace_id = ?
		WHERE ss.singleton = 1`, auth.WorkspaceID).Scan(&currentEpoch, &head, &compactedBefore)
	if err != nil {
		return store.PullResult{}, err
	}
	if (epoch != "" && epoch != currentEpoch) || after < 0 || after > head || ((after > 0 || epoch != "") && after < compactedBefore) {
		return store.PullResult{}, store.ErrCursorReset
	}
	rows, err := tx.QueryContext(ctx, `
		SELECT sequence, change_id, mutation_id, workspace_id, writer_device_id,
		       target_device_id, base_revision, revision, schema_version,
		       crypto_version, key_version, nonce, ciphertext
		FROM v2_changes
		WHERE workspace_id = ? AND sequence > ?
		ORDER BY sequence
		LIMIT ?`, auth.WorkspaceID, after, limit+1)
	if err != nil {
		return store.PullResult{}, err
	}
	defer rows.Close()
	changes := make([]store.Change, 0, limit)
	responseBytes := 0
	truncatedBySize := false
	for rows.Next() {
		var change store.Change
		if err := rows.Scan(
			&change.Sequence, &change.ChangeID, &change.MutationID, &change.WorkspaceID,
			&change.DeviceID, &change.EntityID, &change.BaseRevision, &change.Revision,
			&change.SchemaVersion, &change.CryptoVersion, &change.KeyVersion,
			&change.Nonce, &change.Ciphertext,
		); err != nil {
			return store.PullResult{}, err
		}
		change.Entity = "tabs"
		change.Operation = "delta"
		changeBytes := len(change.Nonce) + len(change.Ciphertext) + 768
		if changeBytes > maxResponseOpaqueBytes {
			return store.PullResult{}, store.ErrResponseTooLarge
		}
		if len(changes) > 0 && responseBytes+changeBytes > maxResponseOpaqueBytes {
			truncatedBySize = true
			break
		}
		changes = append(changes, change)
		responseBytes += changeBytes
	}
	if err := rows.Err(); err != nil {
		return store.PullResult{}, err
	}
	hasMore := truncatedBySize || len(changes) > limit
	if len(changes) > limit {
		changes = changes[:limit]
	}
	return store.PullResult{
		Epoch:                   currentEpoch,
		Changes:                 changes,
		Head:                    head,
		CompactedBeforeSequence: compactedBefore,
		HasMore:                 hasMore,
	}, nil
}

func (s *Store) PutCheckpoint(ctx context.Context, auth store.AuthContext, checkpoint store.Checkpoint) (store.CheckpointResult, error) {
	tx, err := s.writer.BeginTx(ctx, nil)
	if err != nil {
		return store.CheckpointResult{}, err
	}
	defer tx.Rollback()

	epoch, err := epochFrom(tx.QueryRowContext(ctx, `SELECT server_epoch FROM server_state WHERE singleton = 1`))
	if err != nil {
		return store.CheckpointResult{}, err
	}
	if err := requireActiveDevice(ctx, tx, auth.WorkspaceID, auth.AccountID, auth.DeviceID); err != nil {
		return store.CheckpointResult{}, err
	}
	if checkpoint.TargetDeviceID != auth.DeviceID {
		return store.CheckpointResult{}, store.ErrForbidden
	}
	if err := requireActiveTarget(ctx, tx, auth.WorkspaceID, checkpoint.TargetDeviceID); err != nil {
		return store.CheckpointResult{}, err
	}

	var headRevision int64
	err = tx.QueryRowContext(ctx, `
		SELECT revision FROM v2_tab_heads
		WHERE workspace_id = ? AND target_device_id = ?`, auth.WorkspaceID, checkpoint.TargetDeviceID).Scan(&headRevision)
	if errors.Is(err, sql.ErrNoRows) {
		headRevision = 0
	} else if err != nil {
		return store.CheckpointResult{}, err
	}
	if checkpoint.Revision > headRevision {
		return store.CheckpointResult{}, fmt.Errorf("%w: checkpoint revision %d exceeds head %d", store.ErrRevisionConflict, checkpoint.Revision, headRevision)
	}

	var existingRevision int64
	err = tx.QueryRowContext(ctx, `
		SELECT revision FROM v2_checkpoints
		WHERE workspace_id = ? AND target_device_id = ?`, auth.WorkspaceID, checkpoint.TargetDeviceID).Scan(&existingRevision)
	if err == nil && checkpoint.Revision < existingRevision {
		return store.CheckpointResult{}, fmt.Errorf("%w: checkpoint revision %d precedes existing %d", store.ErrRevisionConflict, checkpoint.Revision, existingRevision)
	} else if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return store.CheckpointResult{}, err
	}

	now := time.Now().UTC().UnixMilli()
	if _, err := tx.ExecContext(ctx, `
		INSERT INTO v2_checkpoints(
			workspace_id, target_device_id, revision, schema_version,
			crypto_version, key_version, nonce, ciphertext, updated_at
		) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT(workspace_id, target_device_id) DO UPDATE SET
			revision = excluded.revision,
			schema_version = excluded.schema_version,
			crypto_version = excluded.crypto_version,
			key_version = excluded.key_version,
			nonce = excluded.nonce,
			ciphertext = excluded.ciphertext,
			updated_at = excluded.updated_at`,
		auth.WorkspaceID, checkpoint.TargetDeviceID, checkpoint.Revision,
		checkpoint.SchemaVersion, checkpoint.CryptoVersion, checkpoint.KeyVersion,
		checkpoint.Nonce, checkpoint.Ciphertext, now,
	); err != nil {
		return store.CheckpointResult{}, err
	}

	// Compute the contiguous compacted prefix: a v2_changes row is covered once a
	// checkpoint for its target_device_id exists at revision >= change.revision.
	// Never delete rows beyond compacted_before_sequence, or pull consumers would
	// silently skip deleted deltas without triggering 410 cursor_reset.
	var minUncoveredSeq int64
	if err := tx.QueryRowContext(ctx, `
		SELECT COALESCE(MIN(c.sequence), 0)
		FROM v2_changes c
		LEFT JOIN v2_checkpoints cp
			ON cp.workspace_id = c.workspace_id
			AND cp.target_device_id = c.target_device_id
		WHERE c.workspace_id = ?
			AND (cp.revision IS NULL OR c.revision > cp.revision)`,
		auth.WorkspaceID,
	).Scan(&minUncoveredSeq); err != nil {
		return store.CheckpointResult{}, err
	}

	var headSeq int64
	if err := tx.QueryRowContext(ctx, `
		SELECT head_sequence
		FROM v2_workspace_state
		WHERE workspace_id = ?`,
		auth.WorkspaceID,
	).Scan(&headSeq); err != nil {
		return store.CheckpointResult{}, err
	}

	safeCompactedPrefix := headSeq
	if minUncoveredSeq > 0 {
		safeCompactedPrefix = minUncoveredSeq - 1
	}

	var compactedBefore int64
	if err := tx.QueryRowContext(ctx, `
		UPDATE v2_workspace_state
		SET compacted_before_sequence = MAX(compacted_before_sequence, ?)
		WHERE workspace_id = ?
		RETURNING compacted_before_sequence`,
		safeCompactedPrefix, auth.WorkspaceID,
	).Scan(&compactedBefore); err != nil {
		return store.CheckpointResult{}, err
	}

	if _, err := tx.ExecContext(ctx, `
		DELETE FROM v2_changes
		WHERE workspace_id = ? AND sequence <= ?`,
		auth.WorkspaceID, compactedBefore,
	); err != nil {
		return store.CheckpointResult{}, err
	}

	if err := tx.Commit(); err != nil {
		return store.CheckpointResult{}, err
	}
	return store.CheckpointResult{
		WorkspaceID:             auth.WorkspaceID,
		TargetDeviceID:          checkpoint.TargetDeviceID,
		Revision:                checkpoint.Revision,
		CompactedBeforeSequence: compactedBefore,
		Cursor:                  formatCursor(epoch, headSeq),
	}, nil
}

func (s *Store) GetCheckpoint(ctx context.Context, auth store.AuthContext, targetDeviceID string) (store.Checkpoint, error) {
	tx, err := s.reader.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return store.Checkpoint{}, err
	}
	defer tx.Rollback()

	var result store.Checkpoint
	var updatedAt int64
	err = tx.QueryRowContext(ctx, `
		SELECT workspace_id, target_device_id, revision, schema_version,
		       crypto_version, key_version, nonce, ciphertext, updated_at
		FROM v2_checkpoints
		WHERE workspace_id = ? AND target_device_id = ?`,
		auth.WorkspaceID, targetDeviceID,
	).Scan(
		&result.WorkspaceID, &result.TargetDeviceID, &result.Revision,
		&result.SchemaVersion, &result.CryptoVersion, &result.KeyVersion,
		&result.Nonce, &result.Ciphertext, &updatedAt,
	)
	if errors.Is(err, sql.ErrNoRows) {
		var exists int
		deviceErr := tx.QueryRowContext(ctx, `
			SELECT 1 FROM devices WHERE workspace_id = ? AND id = ?`,
			auth.WorkspaceID, targetDeviceID,
		).Scan(&exists)
		if errors.Is(deviceErr, sql.ErrNoRows) {
			return store.Checkpoint{}, store.ErrDeviceNotFound
		}
		if deviceErr != nil {
			return store.Checkpoint{}, deviceErr
		}
		return store.Checkpoint{}, store.ErrCheckpointNotFound
	}
	if err != nil {
		return store.Checkpoint{}, err
	}
	result.UpdatedAt = time.UnixMilli(updatedAt).UTC()
	return result, nil
}

func requireActiveDevice(ctx context.Context, tx *sql.Tx, workspaceID, accountID, deviceID string) error {
	var revoked sql.NullInt64
	err := tx.QueryRowContext(ctx, `
		SELECT revoked_at FROM devices
		WHERE workspace_id = ? AND account_id = ? AND id = ?`,
		workspaceID, accountID, deviceID,
	).Scan(&revoked)
	if errors.Is(err, sql.ErrNoRows) {
		return store.ErrDeviceNotFound
	}
	if err != nil {
		return err
	}
	if revoked.Valid {
		return fmt.Errorf("%w: %w", store.ErrWriterDeviceRevoked, store.ErrDeviceRevoked)
	}
	return nil
}

func requireActiveTarget(ctx context.Context, tx *sql.Tx, workspaceID, deviceID string) error {
	var revoked sql.NullInt64
	err := tx.QueryRowContext(ctx, `
		SELECT revoked_at FROM devices WHERE workspace_id = ? AND id = ?`, workspaceID, deviceID,
	).Scan(&revoked)
	if errors.Is(err, sql.ErrNoRows) {
		return store.ErrDeviceNotFound
	}
	if err != nil {
		return err
	}
	if revoked.Valid {
		return store.ErrDeviceRevoked
	}
	return nil
}
