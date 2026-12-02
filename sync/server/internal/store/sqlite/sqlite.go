package sqlite

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/sk2andy/candy-browser/sync/server/internal/store"
	"github.com/sk2andy/candy-browser/sync/server/migrations"
	_ "modernc.org/sqlite"
)

const currentMigrationVersion = 4

type Store struct {
	writer *sql.DB
	reader *sql.DB
}

func Open(ctx context.Context, path string) (*Store, error) {
	if path != ":memory:" {
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			return nil, fmt.Errorf("create database directory: %w", err)
		}
	}
	writerDSN := path
	if path != ":memory:" {
		writerDSN = "file:" + filepath.ToSlash(path)
	}
	writer, err := sql.Open("sqlite", writerDSN)
	if err != nil {
		return nil, fmt.Errorf("open sqlite writer: %w", err)
	}
	writer.SetMaxOpenConns(1)
	writer.SetMaxIdleConns(1)

	result := &Store{writer: writer, reader: writer}
	if err := result.configure(ctx); err != nil {
		_ = writer.Close()
		return nil, err
	}
	if err := result.migrate(ctx); err != nil {
		_ = writer.Close()
		return nil, err
	}
	if err := result.initialize(ctx); err != nil {
		_ = writer.Close()
		return nil, err
	}
	if path != ":memory:" {
		_ = os.Chmod(path, 0o600)
		readerDSN := "file:" + filepath.ToSlash(path) + "?mode=ro&_txlock=deferred&_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)&_pragma=query_only(1)"
		reader, err := sql.Open("sqlite", readerDSN)
		if err != nil {
			_ = writer.Close()
			return nil, fmt.Errorf("open sqlite reader: %w", err)
		}
		reader.SetMaxOpenConns(4)
		reader.SetMaxIdleConns(4)
		if err := reader.PingContext(ctx); err != nil {
			_ = reader.Close()
			_ = writer.Close()
			return nil, fmt.Errorf("ping sqlite reader: %w", err)
		}
		result.reader = reader
	}
	return result, nil
}

func (s *Store) Close() error {
	var readerErr error
	if s.reader != nil && s.reader != s.writer {
		readerErr = s.reader.Close()
	}
	var writerErr error
	if s.writer != nil {
		writerErr = s.writer.Close()
	}
	return errors.Join(readerErr, writerErr)
}

func (s *Store) Ready(ctx context.Context) error {
	if err := s.writer.PingContext(ctx); err != nil {
		return err
	}
	if err := s.reader.PingContext(ctx); err != nil {
		return err
	}
	var version int
	if err := s.reader.QueryRowContext(ctx, `SELECT COALESCE(MAX(version), 0) FROM schema_migrations`).Scan(&version); err != nil {
		return err
	}
	if version != currentMigrationVersion {
		return fmt.Errorf("database migration version %d, want %d", version, currentMigrationVersion)
	}
	return nil
}

func (s *Store) TokenPepper(ctx context.Context) ([]byte, error) {
	var pepper []byte
	err := s.reader.QueryRowContext(ctx, `SELECT token_pepper FROM server_state WHERE singleton = 1`).Scan(&pepper)
	if err != nil {
		return nil, err
	}
	if len(pepper) == 0 {
		return nil, errors.New("server_state token_pepper is empty")
	}
	copyPepper := make([]byte, len(pepper))
	copy(copyPepper, pepper)
	return copyPepper, nil
}

func (s *Store) configure(ctx context.Context) error {
	for _, statement := range []string{
		`PRAGMA foreign_keys = ON`,
		`PRAGMA busy_timeout = 5000`,
		`PRAGMA synchronous = FULL`,
		`PRAGMA journal_mode = WAL`,
		`PRAGMA wal_autocheckpoint = 1000`,
	} {
		if _, err := s.writer.ExecContext(ctx, statement); err != nil {
			return fmt.Errorf("configure sqlite: %w", err)
		}
	}
	return nil
}

func (s *Store) migrate(ctx context.Context) error {
	if _, err := s.writer.ExecContext(ctx, `
		CREATE TABLE IF NOT EXISTS schema_migrations (
			version INTEGER PRIMARY KEY,
			name TEXT NOT NULL,
			checksum TEXT NOT NULL,
			applied_at INTEGER NOT NULL
		)`); err != nil {
		return fmt.Errorf("create migration table: %w", err)
	}
	names, err := fs.Glob(migrations.Files, "*.sql")
	if err != nil {
		return err
	}
	sort.Strings(names)
	var newestApplied int
	if err := s.writer.QueryRowContext(ctx, `SELECT COALESCE(MAX(version), 0) FROM schema_migrations`).Scan(&newestApplied); err != nil {
		return err
	}
	if newestApplied > len(names) {
		return fmt.Errorf("database migration version %d is newer than supported version %d", newestApplied, len(names))
	}
	for version, name := range names {
		data, err := migrations.Files.ReadFile(name)
		if err != nil {
			return err
		}
		digest := sha256.Sum256(data)
		checksum := hex.EncodeToString(digest[:])
		migrationVersion := version + 1
		var existing string
		err = s.writer.QueryRowContext(ctx, `SELECT checksum FROM schema_migrations WHERE version = ?`, migrationVersion).Scan(&existing)
		if err == nil {
			if existing != checksum {
				return fmt.Errorf("migration %d checksum changed", migrationVersion)
			}
			continue
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		tx, err := s.writer.BeginTx(ctx, nil)
		if err != nil {
			return err
		}
		if _, err = tx.ExecContext(ctx, string(data)); err == nil {
			_, err = tx.ExecContext(ctx,
				`INSERT INTO schema_migrations(version, name, checksum, applied_at) VALUES(?, ?, ?, ?)`,
				migrationVersion, name, checksum, time.Now().UnixMilli())
		}
		if err != nil {
			_ = tx.Rollback()
			return fmt.Errorf("apply migration %s: %w", name, err)
		}
		if err := tx.Commit(); err != nil {
			return fmt.Errorf("commit migration %s: %w", name, err)
		}
	}
	return nil
}

func (s *Store) initialize(ctx context.Context) error {
	tx, err := s.writer.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var count int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM server_state`).Scan(&count); err != nil {
		return err
	}
	if count == 0 {
		epoch, err := randomID("epoch_", 16)
		if err != nil {
			return err
		}
		workspaceID, err := randomID("wsp_", 16)
		if err != nil {
			return err
		}
		salt, err := randomID("", 16)
		if err != nil {
			return err
		}
		pepper := make([]byte, 32)
		if _, err := rand.Read(pepper); err != nil {
			return err
		}
		now := time.Now().UnixMilli()
		if _, err := tx.ExecContext(ctx, `INSERT INTO server_state(singleton, server_epoch, created_at, token_pepper) VALUES(1, ?, ?, ?)`, epoch, now, pepper); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, `
			INSERT INTO workspaces(
				id, kdf_algorithm, kdf_salt, kdf_memory_kib, kdf_iterations, kdf_parallelism, created_at
			) VALUES(?, 'argon2id-v1', ?, 65536, 3, 4, ?)`, workspaceID, salt, now); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO accounts(id, created_at) VALUES('acct_default', ?)`, now); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO workspace_members(account_id, workspace_id, role, created_at) VALUES('acct_default', ?, 'owner', ?)`, workspaceID, now); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO v2_workspace_state(workspace_id, head_sequence) VALUES(?, 0)`, workspaceID); err != nil {
			return err
		}
	} else {
		var existingPepper []byte
		if err := tx.QueryRowContext(ctx, `SELECT token_pepper FROM server_state WHERE singleton = 1`).Scan(&existingPepper); err != nil {
			return err
		}
		if len(existingPepper) == 0 {
			pepper := make([]byte, 32)
			if _, err := rand.Read(pepper); err != nil {
				return err
			}
			if _, err := tx.ExecContext(ctx, `UPDATE server_state SET token_pepper = ? WHERE singleton = 1 AND (token_pepper IS NULL OR length(token_pepper) = 0)`, pepper); err != nil {
				return err
			}
		}
	}
	return tx.Commit()
}

func randomID(prefix string, bytes int) (string, error) {
	value := make([]byte, bytes)
	if _, err := rand.Read(value); err != nil {
		return "", err
	}
	return prefix + base64.RawURLEncoding.EncodeToString(value), nil
}

func placeholders(count int) string {
	if count <= 0 {
		return ""
	}
	return strings.TrimSuffix(strings.Repeat("?,", count), ",")
}

var _ store.Repository = (*Store)(nil)
