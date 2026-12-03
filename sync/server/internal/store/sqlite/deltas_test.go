package sqlite

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"

	"github.com/sk2andy/candy-browser/sync/server/internal/store"
)

func TestV2DeltaIsIdempotentAndUsesCAS(t *testing.T) {
	repository := enrolledTestStore(t)
	authenticated, err := repository.DefaultAuthContext(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	authenticated.DeviceID = "device_a"
	change := testDelta("change_delta_a", "mutation_a", "device_a", 0, "ciphertext_a")
	stored, cursor, err := repository.PushDelta(t.Context(), authenticated, change)
	if err != nil {
		t.Fatal(err)
	}
	if stored.Duplicate || stored.Revision != 1 || cursor == "" {
		t.Fatalf("unexpected first delta: %+v cursor=%q", stored, cursor)
	}
	if _, _, err := repository.PutTabSnapshot(t.Context(), "device_a", "device_a", 1, store.TabSnapshot{
		ChangeID: "legacy_after_promotion", Revision: 2, SchemaVersion: 1,
		CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext",
	}); !errors.Is(err, store.ErrProtocolUpgradeRequired) {
		t.Fatalf("v1 write after v2 promotion error = %v", err)
	}
	retry, retryCursor, err := repository.PushDelta(t.Context(), authenticated, change)
	if err != nil {
		t.Fatal(err)
	}
	if !retry.Duplicate || retryCursor != cursor {
		t.Fatalf("retry = %+v cursor=%q", retry, retryCursor)
	}
	tampered := change
	tampered.Ciphertext = "ciphertext_b"
	if _, _, err := repository.PushDelta(t.Context(), authenticated, tampered); !errors.Is(err, store.ErrIdempotencyConflict) {
		t.Fatalf("tampered retry error = %v", err)
	}
	stale := testDelta("change_delta_b", "mutation_b", "device_a", 0, "ciphertext_b")
	if _, _, err := repository.PushDelta(t.Context(), authenticated, stale); !errors.Is(err, store.ErrRevisionConflict) {
		t.Fatalf("stale delta error = %v", err)
	}
	second := testDelta("change_delta_c", "mutation_c", "device_a", 1, "ciphertext_c")
	_, _, err = repository.PushDelta(t.Context(), authenticated, second)
	if err != nil {
		t.Fatal(err)
	}
	_, oldRetryCursor, err := repository.PushDelta(t.Context(), authenticated, change)
	if err != nil {
		t.Fatal(err)
	}
	if oldRetryCursor != cursor {
		t.Fatalf("old retry cursor must identify original commit: got=%q original=%q", oldRetryCursor, cursor)
	}
}

func TestV2DeltaTenantIsolation(t *testing.T) {
	repository := enrolledTestStore(t)
	first, err := repository.DefaultAuthContext(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	first.DeviceID = "device_a"
	second := addSecondTenant(t, repository)

	if _, _, err := repository.PushDelta(t.Context(), first, testDelta("change_first", "mutation_first", "device_a", 0, "ciphertext_first")); err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.PushDelta(t.Context(), second, testDelta("change_second", "mutation_second", "device_b", 0, "ciphertext_second")); err != nil {
		t.Fatal(err)
	}
	firstPull, err := repository.PullDeltas(t.Context(), first, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	secondPull, err := repository.PullDeltas(t.Context(), second, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(firstPull.Changes) != 1 || firstPull.Changes[0].WorkspaceID != first.WorkspaceID || firstPull.Changes[0].Ciphertext != "ciphertext_first" {
		t.Fatalf("first tenant leaked or missed changes: %+v", firstPull)
	}
	if len(secondPull.Changes) != 1 || secondPull.Changes[0].WorkspaceID != second.WorkspaceID || secondPull.Changes[0].Ciphertext != "ciphertext_second" {
		t.Fatalf("second tenant leaked or missed changes: %+v", secondPull)
	}
	crossTenant := testDelta("change_cross", "mutation_cross", "device_b", 1, "ciphertext_cross")
	if _, _, err := repository.PushDelta(t.Context(), first, crossTenant); !errors.Is(err, store.ErrDeviceNotFound) {
		t.Fatalf("cross-tenant target error = %v", err)
	}
}

func TestV1CommittedRetryRemainsIdempotentAfterV2Promotion(t *testing.T) {
	repository := enrolledTestStore(t)
	authenticated, err := repository.DefaultAuthContext(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	authenticated.DeviceID = "device_a"
	snapshot := store.TabSnapshot{
		ChangeID: "legacy_committed", Revision: 1, SchemaVersion: 1,
		CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext",
	}
	first, firstCursor, err := repository.PutTabSnapshot(
		t.Context(), "device_a", "device_a", 0, snapshot,
	)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.PushDelta(
		t.Context(), authenticated,
		testDelta("change_after_legacy", "mutation_after_legacy", "device_a", 1, "delta_ciphertext"),
	); err != nil {
		t.Fatal(err)
	}
	retry, retryCursor, err := repository.PutTabSnapshot(
		t.Context(), "device_a", "device_a", 0, snapshot,
	)
	if err != nil {
		t.Fatal(err)
	}
	if retry.ChangeID != first.ChangeID || retryCursor != firstCursor {
		t.Fatalf("v1 retry changed after promotion: retry=%+v cursor=%q", retry, retryCursor)
	}
}

func TestV2CheckpointCompactionAndCursorReset(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	if _, err := repository.EnrollDevice(ctx, testEnrollment("device_b", "selector_b")); err != nil {
		t.Fatal(err)
	}
	authA, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA.DeviceID = "device_a"

	for rev := int64(0); rev < 3; rev++ {
		if _, _, err := repository.PushDelta(ctx, authA, testDelta(
			fmt.Sprintf("c_a_%d", rev), fmt.Sprintf("m_a_%d", rev), "device_a", rev, fmt.Sprintf("ct_a_%d", rev),
		)); err != nil {
			t.Fatal(err)
		}
	}
	if _, _, err := repository.PushDelta(ctx, authA, testDelta("c_b_0", "m_b_0", "device_b", 0, "ct_b_0")); err != nil {
		t.Fatal(err)
	}

	if _, err := repository.GetCheckpoint(ctx, authA, "device_a"); !errors.Is(err, store.ErrCheckpointNotFound) {
		t.Fatalf("missing checkpoint error = %v", err)
	}

	// Cannot checkpoint beyond current head revision.
	if _, err := repository.PutCheckpoint(ctx, authA, store.Checkpoint{
		WorkspaceID: authA.WorkspaceID, TargetDeviceID: "device_a", Revision: 4,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext",
	}); !errors.Is(err, store.ErrRevisionConflict) {
		t.Fatalf("future checkpoint error = %v", err)
	}

	res, err := repository.PutCheckpoint(ctx, authA, store.Checkpoint{
		WorkspaceID: authA.WorkspaceID, TargetDeviceID: "device_a", Revision: 2,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_2", Ciphertext: "cp_2",
	})
	if err != nil {
		t.Fatal(err)
	}
	if res.Revision != 2 || res.CompactedBeforeSequence != 2 {
		t.Fatalf("unexpected checkpoint result: %+v", res)
	}

	// Regression checkpoint rejected.
	if _, err := repository.PutCheckpoint(ctx, authA, store.Checkpoint{
		WorkspaceID: authA.WorkspaceID, TargetDeviceID: "device_a", Revision: 1,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_1", Ciphertext: "cp_1",
	}); !errors.Is(err, store.ErrRevisionConflict) {
		t.Fatalf("regressive checkpoint error = %v", err)
	}

	// Pull with 0 < after < compacted_before_sequence returns ErrCursorReset.
	if _, err := repository.PullDeltas(ctx, authA, "", 1, 10); !errors.Is(err, store.ErrCursorReset) {
		t.Fatalf("stale cursor pull error = %v, want ErrCursorReset", err)
	}

	// Pull with after == 0 succeeds and returns remaining uncompacted changes (rev 3 for device_a, rev 1 for device_b).
	pulled, err := repository.PullDeltas(ctx, authA, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if pulled.CompactedBeforeSequence != 2 || len(pulled.Changes) != 2 {
		t.Fatalf("unexpected pulled after compaction: %+v", pulled)
	}
	if pulled.Changes[0].EntityID != "device_a" || pulled.Changes[0].Revision != 3 {
		t.Fatalf("unexpected first remaining change: %+v", pulled.Changes[0])
	}

	gotCheckpoint, err := repository.GetCheckpoint(ctx, authA, "device_a")
	if err != nil {
		t.Fatal(err)
	}
	if gotCheckpoint.Revision != 2 || gotCheckpoint.Ciphertext != "cp_2" {
		t.Fatalf("unexpected stored checkpoint: %+v", gotCheckpoint)
	}
}

func TestV2OutOfOrderCheckpointDoesNotDeleteChangesAheadOfCompactedPrefix(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	if _, err := repository.EnrollDevice(ctx, testEnrollment("device_b", "selector_b")); err != nil {
		t.Fatal(err)
	}
	authA, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA.DeviceID = "device_a"
	authB := authA
	authB.DeviceID = "device_b"

	// Device A pushes seq 1, Device B pushes seq 2.
	if _, _, err := repository.PushDelta(ctx, authA, testDelta("c_oo_a1", "m_oo_a1", "device_a", 0, "ct_a1")); err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.PushDelta(ctx, authB, testDelta("c_oo_b1", "m_oo_b1", "device_b", 0, "ct_b1")); err != nil {
		t.Fatal(err)
	}

	// Device B checkpoints rev 1 while Device A's seq 1 is still uncovered.
	resB, err := repository.PutCheckpoint(ctx, authB, store.Checkpoint{
		WorkspaceID: authB.WorkspaceID, TargetDeviceID: "device_b", Revision: 1,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_b", Ciphertext: "cp_b1",
	})
	if err != nil {
		t.Fatal(err)
	}
	if resB.CompactedBeforeSequence != 0 {
		t.Fatalf("compactedBeforeSequence = %d, want 0", resB.CompactedBeforeSequence)
	}

	// Pulling from after=0 MUST still return both seq 1 (device_a) and seq 2 (device_b).
	pulled, err := repository.PullDeltas(ctx, authA, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulled.Changes) != 2 || pulled.Changes[0].EntityID != "device_a" || pulled.Changes[1].EntityID != "device_b" {
		t.Fatalf("pull after out-of-order checkpoint missed deltas: %+v", pulled.Changes)
	}

	// Pulling from after=1 MUST return seq 2 (device_b).
	pulledAfter1, err := repository.PullDeltas(ctx, authA, "", 1, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulledAfter1.Changes) != 1 || pulledAfter1.Changes[0].EntityID != "device_b" {
		t.Fatalf("pull after=1 missed device_b delta: %+v", pulledAfter1.Changes)
	}

	// Cross-device checkpoint must fail at store layer too.
	if _, err := repository.PutCheckpoint(ctx, authB, store.Checkpoint{
		WorkspaceID: authB.WorkspaceID, TargetDeviceID: "device_a", Revision: 1,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_x", Ciphertext: "cp_x",
	}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("cross-device PutCheckpoint error = %v, want ErrForbidden", err)
	}

	// Now Device A checkpoints rev 1 -> both seq 1 and seq 2 are covered and compacted.
	resA, err := repository.PutCheckpoint(ctx, authA, store.Checkpoint{
		WorkspaceID: authA.WorkspaceID, TargetDeviceID: "device_a", Revision: 1,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_a", Ciphertext: "cp_a1",
	})
	if err != nil {
		t.Fatal(err)
	}
	if resA.CompactedBeforeSequence != 2 {
		t.Fatalf("compactedBeforeSequence after both checkpoint = %d, want 2", resA.CompactedBeforeSequence)
	}
	pulledAfterAll, err := repository.PullDeltas(ctx, authA, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulledAfterAll.Changes) != 0 || pulledAfterAll.CompactedBeforeSequence != 2 {
		t.Fatalf("expected all covered rows compacted: %+v", pulledAfterAll)
	}
}

func TestV2PullExplicitEpochZeroReturnsCursorResetAfterCompaction(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA.DeviceID = "device_a"

	if _, _, err := repository.PushDelta(ctx, authA, testDelta("c_ez_1", "m_ez_1", "device_a", 0, "ct_ez_1")); err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.PushDelta(ctx, authA, testDelta("c_ez_2", "m_ez_2", "device_a", 1, "ct_ez_2")); err != nil {
		t.Fatal(err)
	}

	// Before compaction, explicit epoch.0 cursor succeeds.
	beforeCompaction, err := repository.PullDeltas(ctx, authA, bootstrap.ServerEpoch, 0, 10)
	if err != nil {
		t.Fatalf("pull epoch.0 before compaction: %v", err)
	}
	if len(beforeCompaction.Changes) != 2 {
		t.Fatalf("changes before compaction = %d, want 2", len(beforeCompaction.Changes))
	}

	// Compact sequence 1 via checkpoint at rev 1.
	if _, err := repository.PutCheckpoint(ctx, authA, store.Checkpoint{
		WorkspaceID: authA.WorkspaceID, TargetDeviceID: "device_a", Revision: 1,
		SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_ez", Ciphertext: "cp_ez_1",
	}); err != nil {
		t.Fatal(err)
	}

	// Explicit epoch.0 cursor MUST trigger ErrCursorReset once compactedBefore > 0.
	if _, err := repository.PullDeltas(ctx, authA, bootstrap.ServerEpoch, 0, 10); !errors.Is(err, store.ErrCursorReset) {
		t.Fatalf("explicit epoch.0 after compaction error = %v, want ErrCursorReset", err)
	}

	// Empty recovery cursor ("", 0) still succeeds and returns remaining delta rev 2.
	recovery, err := repository.PullDeltas(ctx, authA, "", 0, 10)
	if err != nil {
		t.Fatalf("recovery pull after compaction: %v", err)
	}
	if recovery.CompactedBeforeSequence != 1 || len(recovery.Changes) != 1 || recovery.Changes[0].Revision != 2 {
		t.Fatalf("unexpected recovery pull: %+v", recovery)
	}
}

func TestV2ConcurrentPullDeltasAndPutCheckpointNeverDropsChanges(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA.DeviceID = "device_a"

	const totalDeltas = 60
	// Seed initial delta so seq 1 exists before concurrent pullers start.
	if _, _, err := repository.PushDelta(ctx, authA, testDelta("c_conc_0", "m_conc_0", "device_a", 0, "ct_conc_0")); err != nil {
		t.Fatal(err)
	}

	done := make(chan struct{})
	errCh := make(chan error, 8)
	var wg sync.WaitGroup

	// Concurrent readers pulling from varying sequences across the compaction boundary.
	for readerIdx := range 4 {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			after := int64(0)
			for {
				select {
				case <-done:
					return
				default:
				}
				res, err := repository.PullDeltas(ctx, authA, bootstrap.ServerEpoch, after, 10)
				if errors.Is(err, store.ErrCursorReset) {
					// Reset and catch up via checkpoint + empty cursor.
					cp, cpErr := repository.GetCheckpoint(ctx, authA, "device_a")
					if cpErr != nil && !errors.Is(cpErr, store.ErrCheckpointNotFound) {
						errCh <- fmt.Errorf("reader %d GetCheckpoint: %w", idx, cpErr)
						return
					}
					_ = cp
					rec, recErr := repository.PullDeltas(ctx, authA, "", 0, 10)
					if recErr != nil {
						errCh <- fmt.Errorf("reader %d recovery PullDeltas: %w", idx, recErr)
						return
					}
					if len(rec.Changes) > 0 {
						after = rec.Changes[len(rec.Changes)-1].Sequence
					} else {
						after = rec.Head
					}
					continue
				}
				if err != nil {
					errCh <- fmt.Errorf("reader %d PullDeltas(after=%d): %w", idx, after, err)
					return
				}
				// Invariant: if PullDeltas succeeded with after < res.Head, the snapshot
				// guaranteed after >= res.CompactedBeforeSequence, so all changes in
				// (after, res.Head] must still exist and res.Changes cannot be empty!
				if after < res.Head && len(res.Changes) == 0 {
					errCh <- fmt.Errorf("reader %d TOCTOU drop: after=%d head=%d compacted=%d returned 0 changes", idx, after, res.Head, res.CompactedBeforeSequence)
					return
				}
				if len(res.Changes) > 0 && res.Changes[0].Sequence != after+1 {
					errCh <- fmt.Errorf("reader %d sequence gap: after=%d first=%d head=%d compacted=%d", idx, after, res.Changes[0].Sequence, res.Head, res.CompactedBeforeSequence)
					return
				}
				if len(res.Changes) > 0 {
					after = res.Changes[len(res.Changes)-1].Sequence
				}
			}
		}(readerIdx)
	}

	// Writer continuously pushes deltas and immediately checkpoints/compacts them.
	for i := int64(1); i < totalDeltas; i++ {
		if _, _, err := repository.PushDelta(ctx, authA, testDelta(
			fmt.Sprintf("c_conc_%d", i), fmt.Sprintf("m_conc_%d", i), "device_a", i, fmt.Sprintf("ct_conc_%d", i),
		)); err != nil {
			close(done)
			wg.Wait()
			t.Fatal(err)
		}
		if _, err := repository.PutCheckpoint(ctx, authA, store.Checkpoint{
			WorkspaceID: authA.WorkspaceID, TargetDeviceID: "device_a", Revision: i + 1,
			SchemaVersion: 2, CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce_conc", Ciphertext: fmt.Sprintf("cp_conc_%d", i+1),
		}); err != nil {
			close(done)
			wg.Wait()
			t.Fatal(err)
		}
	}
	close(done)
	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatal(err)
	}
}

func testDelta(changeID, mutationID, targetID string, baseRevision int64, ciphertext string) store.Change {
	return store.Change{
		ChangeID:      changeID,
		MutationID:    mutationID,
		Entity:        "tabs",
		EntityID:      targetID,
		Operation:     "delta",
		BaseRevision:  baseRevision,
		SchemaVersion: 2,
		CryptoVersion: 1,
		KeyVersion:    1,
		Nonce:         "nonce",
		Ciphertext:    ciphertext,
	}
}

func addSecondTenant(t *testing.T, repository *Store) store.AuthContext {
	t.Helper()
	now := time.Now().UnixMilli()
	statements := []struct {
		query string
		args  []any
	}{
		{`INSERT INTO accounts(id, created_at) VALUES('acct_second', ?)`, []any{now}},
		{`INSERT INTO workspaces(id, kdf_algorithm, kdf_salt, kdf_memory_kib, kdf_iterations, kdf_parallelism, created_at) VALUES('workspace_second', 'argon2id-v1', 'salt', 65536, 3, 4, ?)`, []any{now}},
		{`INSERT INTO workspace_members(account_id, workspace_id, role, created_at) VALUES('acct_second', 'workspace_second', 'owner', ?)`, []any{now}},
		{`INSERT INTO v2_workspace_state(workspace_id, head_sequence) VALUES('workspace_second', 0)`, nil},
		{`INSERT INTO devices(id, workspace_id, account_id, public_key_algorithm, public_key, encrypted_name_nonce, encrypted_name_ciphertext, encrypted_icon_nonce, encrypted_icon_ciphertext, capabilities_json, created_at, last_seen_at) VALUES('device_b', 'workspace_second', 'acct_second', 'X25519', 'public_key', 'nonce', 'ciphertext', 'nonce', 'ciphertext', '["tabs"]', ?, ?)`, []any{now, now}},
	}
	for _, statement := range statements {
		if _, err := repository.writer.ExecContext(context.Background(), statement.query, statement.args...); err != nil {
			t.Fatal(err)
		}
	}
	return store.AuthContext{AccountID: "acct_second", WorkspaceID: "workspace_second", DeviceID: "device_b"}
}
