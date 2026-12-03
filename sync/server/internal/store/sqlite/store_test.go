package sqlite

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"fmt"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/sk2andy/candy-browser/sync/server/internal/auth"
	"github.com/sk2andy/candy-browser/sync/server/internal/store"
	"github.com/sk2andy/candy-browser/sync/server/migrations"
)

func TestStoreBootstrapPersistsAcrossRestart(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "candy-sync.sqlite3")
	first, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	before, err := first.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if before.Initialized || before.WorkspaceID == "" || before.ServerEpoch == "" || before.KDFSalt == "" {
		t.Fatalf("unexpected bootstrap: %+v", before)
	}
	if err := first.Close(); err != nil {
		t.Fatal(err)
	}
	second, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	defer second.Close()
	after, err := second.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if after.WorkspaceID != before.WorkspaceID || after.ServerEpoch != before.ServerEpoch || after.KDFSalt != before.KDFSalt {
		t.Fatalf("bootstrap identity changed across restart: before=%+v after=%+v", before, after)
	}
}

func TestEnrollmentRequiresFirstAndKeepsRecoveryEnvelopeImmutable(t *testing.T) {
	repository := openTestStore(t)
	ctx := context.Background()
	params := testEnrollment("device_a", "selector_a")
	if _, err := repository.EnrollDevice(ctx, params); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("first device without recovery error = %v", err)
	}
	params.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext"}
	if _, err := repository.EnrollDevice(ctx, params); err != nil {
		t.Fatal(err)
	}
	devices, err := repository.ListDevices(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(devices) != 1 || devices[0].EncryptedIconNonce != "icon_nonce" || devices[0].EncryptedIconCiphertext != "icon_ciphertext" {
		t.Fatalf("encrypted icon was not persisted: %+v", devices)
	}
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !bootstrap.Initialized || bootstrap.RecoveryCiphertext != "ciphertext" {
		t.Fatalf("recovery envelope missing: %+v", bootstrap)
	}
	second := testEnrollment("device_b", "selector_b")
	second.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "different", Ciphertext: "different"}
	if _, err := repository.EnrollDevice(ctx, second); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("recovery replacement error = %v", err)
	}
	second.Recovery = nil
	if _, err := repository.EnrollDevice(ctx, second); err != nil {
		t.Fatal(err)
	}
}

func TestEncryptedDeviceIconMigrationPreservesLegacyRows(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "legacy.sqlite3")
	db, err := sql.Open("sqlite", "file:"+filepath.ToSlash(path))
	if err != nil {
		t.Fatal(err)
	}
	migrationOne, err := migrations.Files.ReadFile("0001_initial.sql")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `
		CREATE TABLE schema_migrations (
			version INTEGER PRIMARY KEY,
			name TEXT NOT NULL,
			checksum TEXT NOT NULL,
			applied_at INTEGER NOT NULL
		)`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, string(migrationOne)); err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(migrationOne)
	if _, err := db.ExecContext(ctx, `INSERT INTO schema_migrations(version, name, checksum, applied_at) VALUES(1, ?, ?, 0)`, "0001_initial.sql", hex.EncodeToString(digest[:])); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO server_state(singleton, server_epoch, created_at) VALUES(1, 'epoch_legacy', 0)`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `
		INSERT INTO workspaces(
			id, kdf_algorithm, kdf_salt, kdf_memory_kib, kdf_iterations,
			kdf_parallelism, recovery_crypto_version, recovery_nonce,
			recovery_ciphertext, created_at
		) VALUES('workspace_legacy', 'argon2id-v1', 'salt', 65536, 3, 4, 1, 'nonce', 'ciphertext', 0)`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `
		INSERT INTO devices(
			id, workspace_id, public_key_algorithm, public_key,
			encrypted_name_nonce, encrypted_name_ciphertext, capabilities_json,
			created_at, last_seen_at
		) VALUES('device_legacy', 'workspace_legacy', 'ECDH-P256-SPKI', 'public_key',
			'name_nonce', 'name_ciphertext', '["tabs"]', 0, 0)`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `
		INSERT INTO changes(
			change_id, device_id, entity, entity_id, operation, base_revision,
			revision, schema_version, crypto_version, key_version, nonce,
			ciphertext, envelope_hash, created_at
		) VALUES('legacy_tab_snapshot', 'device_legacy', 'tabs', 'device_legacy',
			'snapshot', 6, 7, 1, 1, 1, 'nonce', 'ciphertext', X'01', 0)`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `
		INSERT INTO tab_snapshots(
			device_id, revision, schema_version, crypto_version, key_version,
			nonce, ciphertext, updated_sequence
		) SELECT 'device_legacy', 7, 1, 1, 1, 'nonce', 'ciphertext', sequence
		  FROM changes WHERE change_id = 'legacy_tab_snapshot'`); err != nil {
		t.Fatal(err)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}

	repository, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	defer repository.Close()
	devices, err := repository.ListDevices(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(devices) != 1 || devices[0].ID != "device_legacy" || devices[0].EncryptedIconNonce != "" || devices[0].EncryptedIconCiphertext != "" {
		t.Fatalf("legacy device changed during migration: %+v", devices)
	}
	authenticated, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authenticated.DeviceID = "device_legacy"
	if result, _, err := repository.PushDelta(ctx, authenticated, testDelta(
		"first_v2_delta", "first_v2_mutation", "device_legacy", 7, "v2_ciphertext",
	)); err != nil {
		t.Fatalf("first v2 delta after v1 migration: %v", err)
	} else if result.Revision != 8 {
		t.Fatalf("first v2 revision = %d, want 8", result.Revision)
	}
	if _, err := repository.EnrollDevice(ctx, testEnrollment("device_new", "selector_new")); err != nil {
		t.Fatal(err)
	}
	devices, err = repository.ListDevices(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(devices) != 2 || devices[1].EncryptedIconCiphertext != "icon_ciphertext" {
		t.Fatalf("new encrypted icon missing after migration: %+v", devices)
	}
}

func TestPushPullAckAndSnapshot(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	change := testChange("change_a", "bookmark_a", 0, "ciphertext_a")
	results, cursor, err := repository.Push(ctx, "device_a", []store.Change{change})
	if err != nil {
		t.Fatal(err)
	}
	if len(results) != 1 || results[0].Duplicate || results[0].Revision != 1 || cursor == "" {
		t.Fatalf("unexpected push result: %+v cursor=%s", results, cursor)
	}
	duplicates, duplicateCursor, err := repository.Push(ctx, "device_a", []store.Change{change})
	if err != nil {
		t.Fatal(err)
	}
	if !duplicates[0].Duplicate || duplicateCursor != cursor {
		t.Fatalf("retry was not idempotent: %+v %s", duplicates, duplicateCursor)
	}
	tampered := change
	tampered.Ciphertext = "different_ciphertext"
	if _, _, err := repository.Push(ctx, "device_a", []store.Change{tampered}); !errors.Is(err, store.ErrIdempotencyConflict) {
		t.Fatalf("tampered retry error = %v", err)
	}
	stale := testChange("change_b", "bookmark_a", 0, "ciphertext_b")
	if _, _, err := repository.Push(ctx, "device_a", []store.Change{stale}); !errors.Is(err, store.ErrRevisionConflict) {
		t.Fatalf("stale revision error = %v", err)
	}
	pulled, err := repository.Pull(ctx, bootstrap.ServerEpoch, 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulled.Changes) != 1 || pulled.Changes[0].Ciphertext != "ciphertext_a" || pulled.HasMore {
		t.Fatalf("unexpected pull: %+v", pulled)
	}
	authA, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA.DeviceID = "device_a"
	if err := repository.Ack(ctx, authA, bootstrap.ServerEpoch, pulled.Head); err != nil {
		t.Fatal(err)
	}
	if err := repository.Ack(ctx, authA, "wrong_epoch", 0); !errors.Is(err, store.ErrCursorReset) {
		t.Fatalf("wrong epoch ack error = %v", err)
	}
	snapshot, err := repository.Snapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(snapshot.Entities) != 1 || snapshot.Entities[0].Ciphertext != "ciphertext_a" {
		t.Fatalf("unexpected snapshot: %+v", snapshot)
	}
}

func TestTabSnapshotStateUsesCASAndAuditsCrossDeviceWriter(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	second := testEnrollment("device_b", "selector_b")
	if _, err := repository.EnrollDevice(ctx, second); err != nil {
		t.Fatal(err)
	}
	first := store.TabSnapshot{
		ChangeID: "change_tabs_a",
		Revision: 1, SchemaVersion: 1, CryptoVersion: 1, KeyVersion: 1,
		Nonce: "nonce_a", Ciphertext: "ciphertext_a",
	}
	stored, cursor, err := repository.PutTabSnapshot(ctx, "device_b", "device_a", 0, first)
	if err != nil {
		t.Fatal(err)
	}
	if stored.Sequence == 0 || cursor == "" {
		t.Fatalf("snapshot missing sequence: %+v", stored)
	}
	if _, _, err := repository.PutTabSnapshot(ctx, "device_b", "device_a", 0, store.TabSnapshot{
		ChangeID: "change_tabs_a",
		Revision: 1, SchemaVersion: 1, CryptoVersion: 1, KeyVersion: 1,
		Nonce: "nonce_b", Ciphertext: "ciphertext_b",
	}); !errors.Is(err, store.ErrIdempotencyConflict) {
		t.Fatalf("changed retry error = %v", err)
	}
	snapshot, err := repository.Snapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(snapshot.Tabs) != 1 || snapshot.Tabs[0].Ciphertext != "ciphertext_a" || snapshot.Tabs[0].ChangeID == "" || snapshot.Tabs[0].BaseRevision != 0 || snapshot.Tabs[0].WriterDeviceID != "device_b" || snapshot.Tabs[0].DeviceID != "device_a" {
		t.Fatalf("unexpected tab snapshot: %+v", snapshot.Tabs)
	}
	pulled, err := repository.Pull(ctx, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulled.Changes) != 1 || pulled.Changes[0].DeviceID != "device_b" || pulled.Changes[0].EntityID != "device_a" {
		t.Fatalf("writer/target audit metadata was not preserved: %+v", pulled.Changes)
	}
}

func TestConcurrentCompareAndSwapHasOneWinner(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	changes := []store.Change{
		testChange("change_a", "bookmark_a", 0, "ciphertext_a"),
		testChange("change_b", "bookmark_a", 0, "ciphertext_b"),
	}
	start := make(chan struct{})
	errorsSeen := make(chan error, len(changes))
	var group sync.WaitGroup
	for _, change := range changes {
		change := change
		group.Add(1)
		go func() {
			defer group.Done()
			<-start
			_, _, err := repository.Push(ctx, "device_a", []store.Change{change})
			errorsSeen <- err
		}()
	}
	close(start)
	group.Wait()
	close(errorsSeen)
	var successes int
	var conflicts int
	for err := range errorsSeen {
		switch {
		case err == nil:
			successes++
		case errors.Is(err, store.ErrRevisionConflict):
			conflicts++
		default:
			t.Fatalf("unexpected concurrency error: %v", err)
		}
	}
	if successes != 1 || conflicts != 1 {
		t.Fatalf("successes=%d conflicts=%d", successes, conflicts)
	}
}

func TestTokenHashStoredWithoutSecret(t *testing.T) {
	repository := openTestStore(t)
	ctx := context.Background()
	params := testEnrollment("device_a", "selector_a")
	params.TokenHash = []byte("hash-only-value")
	params.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext"}
	if _, err := repository.EnrollDevice(ctx, params); err != nil {
		t.Fatal(err)
	}
	var storedHash []byte
	if err := repository.reader.QueryRow(`SELECT token_hash FROM device_tokens WHERE selector = ?`, params.TokenSelector).Scan(&storedHash); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(storedHash, params.TokenHash) {
		t.Fatalf("stored hash = %q", storedHash)
	}
}

func TestPullPaginatesBeforeResponseLimitAndSnapshotFailsClosed(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	for index := range 6 {
		change := testChange(
			fmt.Sprintf("change_%d", index),
			fmt.Sprintf("bookmark_%d", index),
			0,
			strings.Repeat("A", 140<<10),
		)
		if _, _, err := repository.Push(ctx, "device_a", []store.Change{change}); err != nil {
			t.Fatal(err)
		}
	}
	pulled, err := repository.Pull(ctx, bootstrap.ServerEpoch, 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulled.Changes) >= 6 || !pulled.HasMore {
		t.Fatalf("large pull was not paginated: changes=%d hasMore=%v", len(pulled.Changes), pulled.HasMore)
	}
	if _, err := repository.Snapshot(ctx); !errors.Is(err, store.ErrSnapshotTooLarge) {
		t.Fatalf("large snapshot error = %v", err)
	}
}

func TestOpenRejectsDatabaseFromFutureMigration(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "future.sqlite3")
	repository, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := repository.writer.ExecContext(ctx, `
		INSERT INTO schema_migrations(version, name, checksum, applied_at)
		VALUES(999, 'future.sql', 'future', 0)`); err != nil {
		t.Fatal(err)
	}
	if err := repository.Close(); err != nil {
		t.Fatal(err)
	}
	if _, err := Open(ctx, path); err == nil || !strings.Contains(err.Error(), "newer than supported") {
		t.Fatalf("future database error = %v", err)
	}
}

func TestPullRejectsLegacySingleChangeAboveResponseLimit(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	change := testChange("legacy_oversize", "bookmark_oversize", 0, strings.Repeat("A", 800<<10))
	if _, _, err := repository.Push(ctx, "device_a", []store.Change{change}); err != nil {
		t.Fatal(err)
	}
	if _, err := repository.Pull(ctx, bootstrap.ServerEpoch, 0, 1); !errors.Is(err, store.ErrResponseTooLarge) {
		t.Fatalf("oversized pull error = %v", err)
	}
}

func TestTokenPepperPersistsAcrossRestartAndBackfillsLegacyDB(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "pepper.sqlite3")
	first, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	pepper1, err := first.TokenPepper(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(pepper1) != 32 {
		t.Fatalf("pepper length = %d, want 32", len(pepper1))
	}
	if err := first.Close(); err != nil {
		t.Fatal(err)
	}
	second, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	defer second.Close()
	pepper2, err := second.TokenPepper(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(pepper1, pepper2) {
		t.Fatal("token_pepper changed across restart")
	}

	// Simulate NULL token_pepper backfill on reopen.
	if _, err := second.writer.ExecContext(ctx, `UPDATE server_state SET token_pepper = NULL WHERE singleton = 1`); err != nil {
		t.Fatal(err)
	}
	if err := second.Close(); err != nil {
		t.Fatal(err)
	}
	third, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	defer third.Close()
	pepper3, err := third.TokenPepper(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(pepper3) != 32 {
		t.Fatalf("backfilled pepper length = %d, want 32", len(pepper3))
	}
}

func TestReaderPoolIsReadOnly(t *testing.T) {
	repository := openTestStore(t)
	if repository.reader == repository.writer {
		t.Fatal("file-backed store must separate reader and writer pools")
	}
	if _, err := repository.reader.ExecContext(t.Context(), `INSERT INTO accounts(id, created_at) VALUES('acct_ro', 0)`); err == nil {
		t.Fatal("reader pool unexpectedly allowed write")
	}
}

func TestEnrollDeviceEnforcesThousandDeviceCap(t *testing.T) {
	repository := openTestStore(t)
	ctx := context.Background()
	first := testEnrollment("device_0", "selector_0")
	first.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext"}
	if _, err := repository.EnrollDevice(ctx, first); err != nil {
		t.Fatal(err)
	}
	authCtx, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	tx, err := repository.writer.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	for i := 1; i < 1000; i++ {
		if _, err := tx.ExecContext(ctx, `
			INSERT INTO devices(
				id, workspace_id, account_id, public_key_algorithm, public_key,
				encrypted_name_nonce, encrypted_name_ciphertext,
				encrypted_icon_nonce, encrypted_icon_ciphertext, capabilities_json,
				created_at, last_seen_at
			) VALUES(?, ?, ?, 'ECDH-P256-SPKI', 'pk', 'nn', 'nc', 'in', 'ic', '["tabs"]', 0, 0)`,
			fmt.Sprintf("device_%d", i), authCtx.WorkspaceID, authCtx.AccountID,
		); err != nil {
			t.Fatal(err)
		}
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	if _, err := repository.EnrollDevice(ctx, testEnrollment("device_1000", "selector_1000")); !errors.Is(err, store.ErrDeviceLimitReached) {
		t.Fatalf("1001st device error = %v, want ErrDeviceLimitReached", err)
	}
}

func TestWALReaderWriterSplitConcurrentReadsAndWrites(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	authCtx, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authCtx.DeviceID = "device_a"

	const writeCount = 25
	errCh := make(chan error, writeCount+80)
	var wg sync.WaitGroup

	// Single writer stream pushing sequential deltas while multiple reader goroutines query concurrently.
	wg.Add(1)
	go func() {
		defer wg.Done()
		for rev := range writeCount {
			_, _, err := repository.PushDelta(ctx, authCtx, testDelta(
				fmt.Sprintf("wal_c_%d", rev),
				fmt.Sprintf("wal_m_%d", rev),
				"device_a",
				int64(rev),
				fmt.Sprintf("wal_ct_%d", rev),
			))
			if err != nil {
				errCh <- fmt.Errorf("writer rev %d: %w", rev, err)
				return
			}
		}
	}()

	for r := range 4 {
		wg.Add(1)
		go func(worker int) {
			defer wg.Done()
			for i := range 20 {
				if _, err := repository.PullDeltas(ctx, authCtx, "", 0, 50); err != nil {
					errCh <- fmt.Errorf("reader %d pull %d: %w", worker, i, err)
					return
				}
				if _, err := repository.ListDevicesForWorkspace(ctx, authCtx.WorkspaceID); err != nil {
					errCh <- fmt.Errorf("reader %d list %d: %w", worker, i, err)
					return
				}
				if err := repository.Ready(ctx); err != nil {
					errCh <- fmt.Errorf("reader %d ready %d: %w", worker, i, err)
					return
				}
			}
		}(r)
	}

	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatal(err)
	}

	pulled, err := repository.PullDeltas(ctx, authCtx, "", 0, 50)
	if err != nil {
		t.Fatal(err)
	}
	if len(pulled.Changes) != writeCount {
		t.Fatalf("pulled %d changes after concurrent WAL reads/writes, want %d", len(pulled.Changes), writeCount)
	}
}

func TestConcurrentEnrollDeviceRaceAtThousandLimit(t *testing.T) {
	repository := openTestStore(t)
	ctx := context.Background()
	first := testEnrollment("device_0", "selector_0")
	first.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext"}
	if _, err := repository.EnrollDevice(ctx, first); err != nil {
		t.Fatal(err)
	}
	authCtx, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	tx, err := repository.writer.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	for i := 1; i < 995; i++ {
		if _, err := tx.ExecContext(ctx, `
			INSERT INTO devices(
				id, workspace_id, account_id, public_key_algorithm, public_key,
				encrypted_name_nonce, encrypted_name_ciphertext,
				encrypted_icon_nonce, encrypted_icon_ciphertext, capabilities_json,
				created_at, last_seen_at
			) VALUES(?, ?, ?, 'ECDH-P256-SPKI', 'pk', 'nn', 'nc', 'in', 'ic', '["tabs"]', 0, 0)`,
			fmt.Sprintf("device_%d", i), authCtx.WorkspaceID, authCtx.AccountID,
		); err != nil {
			t.Fatal(err)
		}
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}

	const racers = 20
	start := make(chan struct{})
	results := make(chan error, racers)
	var wg sync.WaitGroup
	for i := range racers {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			<-start
			_, err := repository.EnrollDevice(ctx, testEnrollment(
				fmt.Sprintf("racer_%d", idx),
				fmt.Sprintf("sel_racer_%d", idx),
			))
			results <- err
		}(i)
	}
	close(start)
	wg.Wait()
	close(results)

	var okCount, limitCount int
	for err := range results {
		switch {
		case err == nil:
			okCount++
		case errors.Is(err, store.ErrDeviceLimitReached):
			limitCount++
		default:
			t.Fatalf("unexpected concurrent enroll error: %v", err)
		}
	}
	if okCount != 5 || limitCount != 15 {
		t.Fatalf("ok=%d limitReached=%d, want 5 and 15", okCount, limitCount)
	}
	devices, err := repository.ListDevicesForWorkspace(ctx, authCtx.WorkspaceID)
	if err != nil {
		t.Fatal(err)
	}
	if len(devices) != 1000 {
		t.Fatalf("final device count = %d, want 1000", len(devices))
	}
}

func TestV3DatabaseMigrationBackfillsPepperAndSurvivesPasswordRotation(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "v3_upgrade.sqlite3")
	db, err := sql.Open("sqlite", "file:"+filepath.ToSlash(path))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `
		CREATE TABLE schema_migrations (
			version INTEGER PRIMARY KEY,
			name TEXT NOT NULL,
			checksum TEXT NOT NULL,
			applied_at INTEGER NOT NULL
		)`); err != nil {
		t.Fatal(err)
	}
	for version, name := range []string{
		"0001_initial.sql",
		"0002_encrypted_device_icons.sql",
		"0003_protocol_v2_tenants.sql",
	} {
		data, err := migrations.Files.ReadFile(name)
		if err != nil {
			t.Fatal(err)
		}
		if version == 0 {
			if _, err := db.ExecContext(ctx, string(data)); err != nil {
				t.Fatal(err)
			}
			if _, err := db.ExecContext(ctx, `INSERT INTO server_state(singleton, server_epoch, created_at) VALUES(1, 'epoch_v3', 100)`); err != nil {
				t.Fatal(err)
			}
			if _, err := db.ExecContext(ctx, `
				INSERT INTO workspaces(
					id, kdf_algorithm, kdf_salt, kdf_memory_kib, kdf_iterations,
					kdf_parallelism, recovery_crypto_version, recovery_nonce,
					recovery_ciphertext, created_at
				) VALUES('wsp_v3', 'argon2id-v1', 'salt', 65536, 3, 4, 1, 'nonce', 'ct', 100)`); err != nil {
				t.Fatal(err)
			}
		} else {
			if _, err := db.ExecContext(ctx, string(data)); err != nil {
				t.Fatal(err)
			}
		}
		digest := sha256.Sum256(data)
		if _, err := db.ExecContext(ctx,
			`INSERT INTO schema_migrations(version, name, checksum, applied_at) VALUES(?, ?, ?, 100)`,
			version+1, name, hex.EncodeToString(digest[:]),
		); err != nil {
			t.Fatal(err)
		}
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}

	repo, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	pepper1, err := repo.TokenPepper(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(pepper1) != 32 {
		t.Fatalf("backfilled pepper len = %d, want 32", len(pepper1))
	}

	auth1 := auth.New("candy", "old-password-very-long-secret", [][]byte{pepper1})
	token, selector, hash, err := auth1.NewToken()
	if err != nil {
		t.Fatal(err)
	}
	params := testEnrollment("dev_v4", selector)
	params.TokenHash = hash
	if _, err := repo.EnrollDevice(ctx, params); err != nil {
		t.Fatal(err)
	}
	if err := repo.Close(); err != nil {
		t.Fatal(err)
	}

	repo2, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	defer repo2.Close()
	pepper2, err := repo2.TokenPepper(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(pepper1, pepper2) {
		t.Fatal("backfilled pepper mutated across reopen")
	}
	auth2 := auth.New("candy", "new-rotated-password-secret", [][]byte{pepper2})
	storedTok, err := repo2.Token(ctx, selector)
	if err != nil {
		t.Fatal(err)
	}
	if gotSel, ok := auth2.VerifyToken(token, storedTok.Hash); !ok || gotSel != selector {
		t.Fatalf("bearer token failed after password rotation: ok=%v sel=%q", ok, gotSel)
	}
}

func TestPushChecksWriterRevocationAndPutTabSnapshotRespectsProtocolFloorAndTenantScope(t *testing.T) {
	repository := enrolledTestStore(t)
	ctx := context.Background()
	if _, err := repository.EnrollDevice(ctx, testEnrollment("device_c", "selector_c")); err != nil {
		t.Fatal(err)
	}
	secondTenant := addSecondTenant(t, repository)
	if err := repository.RevokeDeviceForWorkspace(ctx, secondTenant.WorkspaceID, secondTenant.DeviceID); err != nil {
		t.Fatal(err)
	}

	// PutTabSnapshot targeting a revoked device in another workspace must return ErrDeviceNotFound, not ErrDeviceRevoked.
	if _, _, err := repository.PutTabSnapshot(ctx, "device_a", secondTenant.DeviceID, 0, store.TabSnapshot{
		ChangeID: "cross_ws_revoked", Revision: 1, SchemaVersion: 1,
		CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext",
	}); !errors.Is(err, store.ErrDeviceNotFound) {
		t.Fatalf("cross-workspace revoked target error = %v, want ErrDeviceNotFound", err)
	}

	// Promote default workspace to v2, revoke device_c, then attempt v1 PutTabSnapshot targeting device_c.
	// Must return ErrProtocolUpgradeRequired rather than leaking target_device_revoked first.
	authA, err := repository.DefaultAuthContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	authA.DeviceID = "device_a"
	if _, _, err := repository.PushDelta(ctx, authA, testDelta("promote_v2", "mut_promote_v2", "device_a", 0, "ct")); err != nil {
		t.Fatal(err)
	}
	if err := repository.RevokeDeviceForWorkspace(ctx, authA.WorkspaceID, "device_c"); err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.PutTabSnapshot(ctx, "device_a", "device_c", 0, store.TabSnapshot{
		ChangeID: "after_v2_revoked_target", Revision: 1, SchemaVersion: 1,
		CryptoVersion: 1, KeyVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext",
	}); !errors.Is(err, store.ErrProtocolUpgradeRequired) {
		t.Fatalf("v1 PutTabSnapshot after v2 promotion error = %v, want ErrProtocolUpgradeRequired", err)
	}

	// Push from a revoked writer device must fail inside transaction with ErrDeviceRevoked.
	if _, _, err := repository.Push(ctx, "device_c", []store.Change{testChange("revoked_writer_push", "bookmark_1", 0, "ct")}); !errors.Is(err, store.ErrDeviceRevoked) {
		t.Fatalf("revoked writer Push error = %v, want ErrDeviceRevoked", err)
	}
}

func TestAckRejectsRevokedDeviceAndScopesHeadToWorkspace(t *testing.T) {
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
	authB := addSecondTenant(t, repository)

	// Push 1 change in workspace A (seq 1) and 2 changes in workspace B (seq 2, 3).
	if _, _, err := repository.Push(ctx, "device_a", []store.Change{testChange("ch_a_1", "bm_a_1", 0, "ct_a_1")}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.Push(ctx, "device_b", []store.Change{testChange("ch_b_1", "bm_b_1", 0, "ct_b_1")}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := repository.Push(ctx, "device_b", []store.Change{testChange("ch_b_2", "bm_b_2", 0, "ct_b_2")}); err != nil {
		t.Fatal(err)
	}

	// Workspace A head must be 1, not workspace B's 3.
	snapA, err := repository.SnapshotForWorkspace(ctx, authA.WorkspaceID)
	if err != nil {
		t.Fatal(err)
	}
	if snapA.Head != 1 {
		t.Fatalf("workspace A snapshot head = %d, want 1", snapA.Head)
	}
	if _, err := repository.PullForWorkspace(ctx, authA.WorkspaceID, bootstrap.ServerEpoch, 3, 10); !errors.Is(err, store.ErrCursorReset) {
		t.Fatalf("workspace A pull at workspace B sequence error = %v, want ErrCursorReset", err)
	}
	if err := repository.Ack(ctx, authA, bootstrap.ServerEpoch, 3); !errors.Is(err, store.ErrCursorReset) {
		t.Fatalf("workspace A ack at workspace B sequence error = %v, want ErrCursorReset", err)
	}
	if err := repository.Ack(ctx, authA, bootstrap.ServerEpoch, 1); err != nil {
		t.Fatalf("workspace A valid ack error = %v", err)
	}
	if err := repository.Ack(ctx, authB, bootstrap.ServerEpoch, 3); err != nil {
		t.Fatalf("workspace B valid ack error = %v", err)
	}

	// Revoked device must not be able to Ack.
	if err := repository.RevokeDeviceForWorkspace(ctx, authA.WorkspaceID, authA.DeviceID); err != nil {
		t.Fatal(err)
	}
	if err := repository.Ack(ctx, authA, bootstrap.ServerEpoch, 1); !errors.Is(err, store.ErrWriterDeviceRevoked) {
		t.Fatalf("revoked device ack error = %v, want ErrWriterDeviceRevoked", err)
	}
}

func TestAckResetsSequenceOnServerEpochRotation(t *testing.T) {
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

	for i := range 3 {
		if _, _, err := repository.Push(ctx, "device_a", []store.Change{
			testChange(fmt.Sprintf("ch_rot_%d", i), fmt.Sprintf("bm_rot_%d", i), 0, "ct"),
		}); err != nil {
			t.Fatal(err)
		}
	}
	if err := repository.Ack(ctx, authA, bootstrap.ServerEpoch, 3); err != nil {
		t.Fatal(err)
	}

	// Rotate server_epoch and ack sequence 1 under the new epoch.
	newEpoch := "epoch_rotated_2"
	if _, err := repository.writer.ExecContext(ctx, `UPDATE server_state SET server_epoch = ? WHERE singleton = 1`, newEpoch); err != nil {
		t.Fatal(err)
	}
	if err := repository.Ack(ctx, authA, newEpoch, 1); err != nil {
		t.Fatalf("ack under rotated epoch error = %v", err)
	}

	var storedEpoch string
	var storedSeq int64
	if err := repository.reader.QueryRowContext(ctx, `SELECT server_epoch, sequence FROM device_cursors WHERE device_id = ?`, authA.DeviceID).Scan(&storedEpoch, &storedSeq); err != nil {
		t.Fatal(err)
	}
	if storedEpoch != newEpoch || storedSeq != 1 {
		t.Fatalf("device_cursors after epoch rotation = (%q, %d), want (%q, 1)", storedEpoch, storedSeq, newEpoch)
	}
}

func TestEnrollDeviceReturnsWorkspaceIDAndServerEpoch(t *testing.T) {
	repository := openTestStore(t)
	ctx := context.Background()
	bootstrap, err := repository.Bootstrap(ctx)
	if err != nil {
		t.Fatal(err)
	}
	params := testEnrollment("device_enroll_meta", "selector_enroll_meta")
	params.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext"}
	enrolled, err := repository.EnrollDevice(ctx, params)
	if err != nil {
		t.Fatal(err)
	}
	if enrolled.WorkspaceID != bootstrap.WorkspaceID || enrolled.ServerEpoch != bootstrap.ServerEpoch || enrolled.Device.ID != "device_enroll_meta" {
		t.Fatalf("unexpected EnrollResult: %+v vs bootstrap=%+v", enrolled, bootstrap)
	}
}

func openTestStore(t *testing.T) *Store {
	t.Helper()
	repository, err := Open(context.Background(), filepath.Join(t.TempDir(), "candy-sync.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := repository.Close(); err != nil {
			t.Errorf("close store: %v", err)
		}
	})
	return repository
}

func enrolledTestStore(t *testing.T) *Store {
	t.Helper()
	repository := openTestStore(t)
	params := testEnrollment("device_a", "selector_a")
	params.Recovery = &store.RecoveryEnvelope{CryptoVersion: 1, Nonce: "nonce", Ciphertext: "ciphertext"}
	if _, err := repository.EnrollDevice(context.Background(), params); err != nil {
		t.Fatal(err)
	}
	return repository
}

func testEnrollment(deviceID, selector string) store.EnrollDeviceParams {
	return store.EnrollDeviceParams{
		DeviceID:                deviceID,
		PublicKeyAlgorithm:      "X25519",
		PublicKey:               "public_key",
		EncryptedNameNonce:      "name_nonce",
		EncryptedNameCiphertext: "name_ciphertext",
		EncryptedIconNonce:      "icon_nonce",
		EncryptedIconCiphertext: "icon_ciphertext",
		CapabilitiesJSON:        `["tabs","bookmarks"]`,
		TokenSelector:           selector,
		TokenHash:               []byte("token_hash_" + selector),
	}
}

func testChange(changeID, entityID string, baseRevision int64, ciphertext string) store.Change {
	return store.Change{
		ChangeID:      changeID,
		Entity:        "bookmark",
		EntityID:      entityID,
		Operation:     "upsert",
		BaseRevision:  baseRevision,
		SchemaVersion: 1,
		CryptoVersion: 1,
		KeyVersion:    1,
		Nonce:         "nonce",
		Ciphertext:    ciphertext,
	}
}
