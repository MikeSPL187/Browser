package api

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"

	"github.com/sk2andy/candy-browser/sync/server/internal/config"
	"github.com/sk2andy/candy-browser/sync/server/internal/store"
	"github.com/sk2andy/candy-browser/sync/server/internal/store/sqlite"
)

const (
	testUsername   = "candy"
	testPassword   = "correct horse battery staple"
	testNonce      = "AAAAAAAAAAAAAAAA"
	testCiphertext = "AAAAAAAAAAAAAAAAAAAAAA"
)

func TestDiscoveryAndHealthAreUnauthenticated(t *testing.T) {
	server := newTestServer(t, 1<<20)
	for _, path := range []string{"/.well-known/candy-sync", "/healthz", "/readyz"} {
		response := get(t, server.URL+path, "")
		defer response.Body.Close()
		if response.StatusCode != http.StatusOK {
			t.Fatalf("GET %s status = %d", path, response.StatusCode)
		}
		if response.Header.Get("Content-Type") != "application/json" {
			t.Fatalf("GET %s content type = %q", path, response.Header.Get("Content-Type"))
		}
	}
}

func TestDiscoveryAdvertisesEncryptedDeviceIcons(t *testing.T) {
	server := newTestServer(t, 1<<20)
	response := get(t, server.URL+"/.well-known/candy-sync", "")
	var discovery struct {
		Features  []string `json:"features"`
		AllowHTTP bool     `json:"allowHttp"`
	}
	decodeResponse(t, response, &discovery)
	if !slices.Contains(discovery.Features, "encrypted-device-icons") {
		t.Fatalf("features = %v", discovery.Features)
	}
	if !slices.Contains(discovery.Features, "tab-mutations-v2") || !slices.Contains(discovery.Features, "realtime") {
		t.Fatalf("v2 features = %v", discovery.Features)
	}
	if discovery.AllowHTTP {
		t.Fatal("test server unexpectedly advertises remote HTTP")
	}
}

func TestBootstrapRejectsInvalidBasicWithProblemJSON(t *testing.T) {
	server := newTestServer(t, 1<<20)
	request, err := http.NewRequest(http.MethodGet, server.URL+"/v1/bootstrap", nil)
	if err != nil {
		t.Fatal(err)
	}
	request.SetBasicAuth(testUsername, "wrong password value")
	response := do(t, request)
	defer response.Body.Close()
	if response.StatusCode != http.StatusUnauthorized {
		t.Fatalf("status = %d", response.StatusCode)
	}
	if response.Header.Get("Content-Type") != "application/problem+json" {
		t.Fatalf("content type = %q", response.Header.Get("Content-Type"))
	}
	var value problem
	decodeResponse(t, response, &value)
	if value.Code != "invalid_credentials" || value.RequestID == "" {
		t.Fatalf("unexpected problem: %+v", value)
	}
}

func TestEncryptedSyncLifecycle(t *testing.T) {
	server := newTestServer(t, 1<<20)
	testPublicKey, testFingerprint := publicIdentity(t, elliptic.P256())
	bootstrapRequest, err := http.NewRequest(http.MethodGet, server.URL+"/v1/bootstrap", nil)
	if err != nil {
		t.Fatal(err)
	}
	bootstrapRequest.SetBasicAuth(testUsername, testPassword)
	bootstrapResponse := do(t, bootstrapRequest)
	if bootstrapResponse.StatusCode != http.StatusOK {
		t.Fatalf("bootstrap status = %d", bootstrapResponse.StatusCode)
	}
	var bootstrap struct {
		WorkspaceID string `json:"workspaceId"`
		Initialized bool   `json:"initialized"`
		ServerEpoch string `json:"serverEpoch"`
	}
	decodeResponse(t, bootstrapResponse, &bootstrap)
	if bootstrap.WorkspaceID == "" || bootstrap.ServerEpoch == "" || bootstrap.Initialized {
		t.Fatalf("unexpected bootstrap: %+v", bootstrap)
	}

	enrollment := map[string]any{
		"deviceKeyFingerprint": testFingerprint,
		"publicKeyAlgorithm":   "ECDH-P256-SPKI",
		"publicKey":            testPublicKey,
		"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"capabilities":         []string{"tabs", "bookmarks"},
		"recoveryEnvelope": map[string]any{
			"cryptoVersion": 1,
			"nonce":         testNonce,
			"ciphertext":    testCiphertext,
		},
	}
	enrollResponse := basicJSON(t, server.URL+"/v1/devices", enrollment)
	if enrollResponse.StatusCode != http.StatusCreated {
		body, _ := io.ReadAll(enrollResponse.Body)
		t.Fatalf("enroll status = %d body=%s", enrollResponse.StatusCode, body)
	}
	var enrolled struct {
		WorkspaceID string `json:"workspaceId"`
		DeviceID    string `json:"deviceId"`
		Token       string `json:"token"`
		Cursor      string `json:"cursor"`
	}
	decodeResponse(t, enrollResponse, &enrolled)
	if enrolled.WorkspaceID != bootstrap.WorkspaceID || enrolled.DeviceID == "" || !strings.HasPrefix(enrolled.Token, "cst1_") {
		t.Fatalf("unexpected enrollment: %+v", enrolled)
	}

	change := map[string]any{
		"changeId":      "change_a",
		"deviceId":      enrolled.DeviceID,
		"entity":        "tabs",
		"entityId":      enrolled.DeviceID,
		"operation":     "snapshot",
		"baseRevision":  "0",
		"schemaVersion": 1,
		"cryptoVersion": 1,
		"keyVersion":    1,
		"nonce":         testNonce,
		"ciphertext":    testCiphertext,
	}
	pushResponse := bearerJSON(t, http.MethodPost, server.URL+"/v1/sync/push", enrolled.Token, "change_a", map[string]any{"changes": []any{change}})
	if pushResponse.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(pushResponse.Body)
		t.Fatalf("push status = %d body=%s", pushResponse.StatusCode, body)
	}
	var pushed struct {
		Cursor    string            `json:"cursor"`
		Revisions map[string]string `json:"revisions"`
	}
	decodeResponse(t, pushResponse, &pushed)
	if pushed.Cursor == "" || pushed.Revisions["change_a"] != "1" {
		t.Fatalf("unexpected push: %+v", pushed)
	}

	retryResponse := bearerJSON(t, http.MethodPost, server.URL+"/v1/sync/push", enrolled.Token, "change_a", map[string]any{"changes": []any{change}})
	if retryResponse.StatusCode != http.StatusOK {
		t.Fatalf("retry status = %d", retryResponse.StatusCode)
	}
	retryResponse.Body.Close()

	mismatchedKey := bearerJSON(t, http.MethodPost, server.URL+"/v1/sync/push", enrolled.Token, "different_key", map[string]any{"changes": []any{change}})
	if mismatchedKey.StatusCode != http.StatusUnprocessableEntity {
		t.Fatalf("mismatched idempotency key status = %d", mismatchedKey.StatusCode)
	}
	mismatchedKey.Body.Close()

	tampered := make(map[string]any, len(change))
	for key, value := range change {
		tampered[key] = value
	}
	tampered["ciphertext"] = "BBBBBBBBBBBBBBBBBBBBBA"
	tamperedRetry := bearerJSON(t, http.MethodPost, server.URL+"/v1/sync/push", enrolled.Token, "change_a", map[string]any{"changes": []any{tampered}})
	if tamperedRetry.StatusCode != http.StatusConflict {
		t.Fatalf("tampered idempotent retry status = %d", tamperedRetry.StatusCode)
	}
	tamperedRetry.Body.Close()

	pullRequest, err := http.NewRequest(http.MethodGet, server.URL+"/v1/sync/pull?after="+enrolled.Cursor, nil)
	if err != nil {
		t.Fatal(err)
	}
	pullRequest.Header.Set("Authorization", "Bearer "+enrolled.Token)
	pullResponse := do(t, pullRequest)
	if pullResponse.StatusCode != http.StatusOK {
		t.Fatalf("pull status = %d", pullResponse.StatusCode)
	}
	var pulled struct {
		Changes    []changeDTO `json:"changes"`
		NextCursor string      `json:"nextCursor"`
	}
	decodeResponse(t, pullResponse, &pulled)
	if len(pulled.Changes) != 1 || pulled.Changes[0].Ciphertext != testCiphertext || pulled.Changes[0].Revision != "1" {
		t.Fatalf("unexpected pull: %+v", pulled)
	}

	ackResponse := bearerJSON(t, http.MethodPost, server.URL+"/v1/sync/ack", enrolled.Token, "", map[string]string{"cursor": pulled.NextCursor})
	if ackResponse.StatusCode != http.StatusNoContent {
		t.Fatalf("ack status = %d", ackResponse.StatusCode)
	}
	ackResponse.Body.Close()

	snapshotRequest, err := http.NewRequest(http.MethodGet, server.URL+"/v1/sync/snapshot", nil)
	if err != nil {
		t.Fatal(err)
	}
	snapshotRequest.Header.Set("Authorization", "Bearer "+enrolled.Token)
	snapshotResponse := do(t, snapshotRequest)
	if snapshotResponse.StatusCode != http.StatusOK {
		t.Fatalf("snapshot status = %d", snapshotResponse.StatusCode)
	}
	var snapshot struct {
		Cursor string           `json:"cursor"`
		Tabs   []map[string]any `json:"tabSnapshots"`
	}
	decodeResponse(t, snapshotResponse, &snapshot)
	if snapshot.Cursor != pushed.Cursor || len(snapshot.Tabs) != 1 {
		t.Fatalf("unexpected snapshot: %+v", snapshot)
	}
	if snapshot.Tabs[0]["changeId"] != "change_a" || snapshot.Tabs[0]["baseRevision"] != "0" || snapshot.Tabs[0]["entity"] != "tabs" {
		t.Fatalf("snapshot is missing authenticated metadata: %+v", snapshot.Tabs[0])
	}

	devicesRequest, err := http.NewRequest(http.MethodGet, server.URL+"/v1/devices", nil)
	if err != nil {
		t.Fatal(err)
	}
	devicesRequest.Header.Set("Authorization", "Bearer "+enrolled.Token)
	devicesResponse := do(t, devicesRequest)
	if devicesResponse.StatusCode != http.StatusOK {
		t.Fatalf("devices status = %d", devicesResponse.StatusCode)
	}
	var devices struct {
		Devices []struct {
			EncryptedIcon encryptedValueDTO `json:"encryptedIcon"`
		} `json:"devices"`
	}
	decodeResponse(t, devicesResponse, &devices)
	if len(devices.Devices) != 1 || devices.Devices[0].EncryptedIcon.Nonce != testNonce || devices.Devices[0].EncryptedIcon.Ciphertext != testCiphertext {
		t.Fatalf("unexpected encrypted device icon: %+v", devices)
	}

	revokeRequest, err := http.NewRequest(http.MethodDelete, server.URL+"/v1/devices/"+enrolled.DeviceID, nil)
	if err != nil {
		t.Fatal(err)
	}
	revokeRequest.SetBasicAuth(testUsername, testPassword)
	revokeResponse := do(t, revokeRequest)
	if revokeResponse.StatusCode != http.StatusNoContent {
		t.Fatalf("revoke status = %d", revokeResponse.StatusCode)
	}
	revokeResponse.Body.Close()

	afterRevoke := get(t, server.URL+"/v1/devices", enrolled.Token)
	defer afterRevoke.Body.Close()
	if afterRevoke.StatusCode != http.StatusUnauthorized {
		t.Fatalf("revoked token status = %d", afterRevoke.StatusCode)
	}
}

func TestBasicAuthenticationRateLimit(t *testing.T) {
	server := newTestServer(t, 1<<20)
	for attempt := 1; attempt <= 6; attempt++ {
		request, err := http.NewRequest(http.MethodGet, server.URL+"/v1/bootstrap", nil)
		if err != nil {
			t.Fatal(err)
		}
		request.SetBasicAuth(testUsername, "wrong password value")
		response := do(t, request)
		response.Body.Close()
		if attempt < 6 && response.StatusCode != http.StatusUnauthorized {
			t.Fatalf("attempt %d status = %d", attempt, response.StatusCode)
		}
		if attempt == 6 && (response.StatusCode != http.StatusTooManyRequests || response.Header.Get("Retry-After") == "") {
			t.Fatalf("rate limit status = %d retry-after = %q", response.StatusCode, response.Header.Get("Retry-After"))
		}
	}
}

func TestRequestBodyLimit(t *testing.T) {
	server := newTestServer(t, 256)
	request, err := http.NewRequest(http.MethodPost, server.URL+"/v1/devices", strings.NewReader(`{"padding":"`+strings.Repeat("a", 512)+`"}`))
	if err != nil {
		t.Fatal(err)
	}
	request.Header.Set("Content-Type", "application/json")
	request.SetBasicAuth(testUsername, testPassword)
	response := do(t, request)
	defer response.Body.Close()
	if response.StatusCode != http.StatusRequestEntityTooLarge {
		body, _ := io.ReadAll(response.Body)
		t.Fatalf("status = %d body=%s", response.StatusCode, body)
	}
}

func TestEnrollmentRequiresEncryptedDeviceIcon(t *testing.T) {
	server := newTestServer(t, 1<<20)
	testPublicKey, testFingerprint := publicIdentity(t, elliptic.P256())
	enrollment := map[string]any{
		"deviceKeyFingerprint": testFingerprint,
		"publicKeyAlgorithm":   "ECDH-P256-SPKI",
		"publicKey":            testPublicKey,
		"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"capabilities":         []string{"tabs"},
		"recoveryEnvelope": map[string]any{
			"cryptoVersion": 1,
			"nonce":         testNonce,
			"ciphertext":    testCiphertext,
		},
	}
	response := basicJSON(t, server.URL+"/v1/devices", enrollment)
	defer response.Body.Close()
	if response.StatusCode != http.StatusUnprocessableEntity {
		t.Fatalf("status = %d", response.StatusCode)
	}
	var value problem
	if err := json.NewDecoder(response.Body).Decode(&value); err != nil {
		t.Fatal(err)
	}
	if value.Code != "invalid_encrypted_icon" {
		t.Fatalf("unexpected problem: %+v", value)
	}
}

func TestEnrollmentRejectsInvalidPublicDeviceIdentity(t *testing.T) {
	server := newTestServer(t, 1<<20)
	validKey, validFingerprint := publicIdentity(t, elliptic.P256())
	p384Key, p384Fingerprint := publicIdentity(t, elliptic.P384())
	cases := []struct {
		name        string
		algorithm   string
		publicKey   string
		fingerprint string
	}{
		{name: "algorithm", algorithm: "X25519", publicKey: validKey, fingerprint: validFingerprint},
		{name: "malformed SPKI", algorithm: "ECDH-P256-SPKI", publicKey: strings.Repeat("A", 122), fingerprint: validFingerprint},
		{name: "wrong curve", algorithm: "ECDH-P256-SPKI", publicKey: p384Key, fingerprint: p384Fingerprint},
		{name: "mismatched fingerprint", algorithm: "ECDH-P256-SPKI", publicKey: validKey, fingerprint: base64.RawURLEncoding.EncodeToString(make([]byte, sha256.Size))},
		{name: "missing fingerprint", algorithm: "ECDH-P256-SPKI", publicKey: validKey, fingerprint: ""},
	}
	for _, testCase := range cases {
		t.Run(testCase.name, func(t *testing.T) {
			enrollment := map[string]any{
				"deviceKeyFingerprint": testCase.fingerprint,
				"publicKeyAlgorithm":   testCase.algorithm,
				"publicKey":            testCase.publicKey,
				"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
				"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
				"capabilities":         []string{"tabs"},
				"recoveryEnvelope": map[string]any{
					"cryptoVersion": 1,
					"nonce":         testNonce,
					"ciphertext":    testCiphertext,
				},
			}
			response := basicJSON(t, server.URL+"/v1/devices", enrollment)
			defer response.Body.Close()
			if response.StatusCode != http.StatusUnprocessableEntity {
				t.Fatalf("status = %d", response.StatusCode)
			}
			var value problem
			if err := json.NewDecoder(response.Body).Decode(&value); err != nil {
				t.Fatal(err)
			}
			if value.Code != "invalid_public_key" {
				t.Fatalf("unexpected problem: %+v", value)
			}
		})
	}
}

func TestEnrollmentRejectsCapabilitiesOutsideProtocolSchema(t *testing.T) {
	server := newTestServer(t, 1<<20)
	publicKey, fingerprint := publicIdentity(t, elliptic.P256())
	for _, capabilities := range [][]string{{"tabs", "tabs"}, {"tabs", "history"}, {}, {"groups", "unknown"}} {
		enrollment := map[string]any{
			"deviceKeyFingerprint": fingerprint,
			"publicKeyAlgorithm":   "ECDH-P256-SPKI",
			"publicKey":            publicKey,
			"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
			"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
			"capabilities":         capabilities,
			"recoveryEnvelope": map[string]any{
				"cryptoVersion": 1,
				"nonce":         testNonce,
				"ciphertext":    testCiphertext,
			},
		}
		response := basicJSON(t, server.URL+"/v1/devices", enrollment)
		defer response.Body.Close()
		if response.StatusCode != http.StatusUnprocessableEntity {
			t.Fatalf("capabilities=%v status=%d", capabilities, response.StatusCode)
		}
		var value problem
		if err := json.NewDecoder(response.Body).Decode(&value); err != nil {
			t.Fatal(err)
		}
		if value.Code != "invalid_capabilities" {
			t.Fatalf("capabilities=%v problem=%+v", capabilities, value)
		}
	}
}

func TestActiveDeviceCanCASWriteAnotherDeviceTabProfile(t *testing.T) {
	server := newTestServer(t, 1<<20)
	publicKey, fingerprint := publicIdentity(t, elliptic.P256())
	firstEnrollment := map[string]any{
		"deviceKeyFingerprint": fingerprint,
		"publicKeyAlgorithm":   "ECDH-P256-SPKI",
		"publicKey":            publicKey,
		"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"capabilities":         []string{"tabs"},
		"recoveryEnvelope":     map[string]any{"cryptoVersion": 1, "nonce": testNonce, "ciphertext": testCiphertext},
	}
	var target struct {
		DeviceID string `json:"deviceId"`
		Token    string `json:"token"`
	}
	decodeResponse(t, basicJSON(t, server.URL+"/v1/devices", firstEnrollment), &target)
	secondEnrollment := map[string]any{
		"deviceKeyFingerprint": fingerprint,
		"publicKeyAlgorithm":   "ECDH-P256-SPKI",
		"publicKey":            publicKey,
		"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"capabilities":         []string{"tabs"},
	}
	var writer struct {
		DeviceID string `json:"deviceId"`
		Token    string `json:"token"`
		Cursor   string `json:"cursor"`
	}
	decodeResponse(t, basicJSON(t, server.URL+"/v1/devices", secondEnrollment), &writer)
	body := map[string]any{
		"changeId":         "android-edits-desktop-1",
		"expectedRevision": "0",
		"revision":         "1",
		"schemaVersion":    1,
		"cryptoVersion":    1,
		"keyVersion":       1,
		"nonce":            testNonce,
		"ciphertext":       testCiphertext,
	}
	response := bearerJSON(t, http.MethodPut, server.URL+"/v1/devices/"+target.DeviceID+"/tabs", writer.Token, "android-edits-desktop-1", body)
	if response.StatusCode != http.StatusOK {
		payload, _ := io.ReadAll(response.Body)
		response.Body.Close()
		t.Fatalf("cross-device PUT status=%d body=%s", response.StatusCode, payload)
	}
	response.Body.Close()
	pull := get(t, server.URL+"/v1/sync/pull?after="+writer.Cursor, writer.Token)
	var result struct {
		Changes []changeDTO `json:"changes"`
	}
	decodeResponse(t, pull, &result)
	if len(result.Changes) != 1 || result.Changes[0].DeviceID != writer.DeviceID || result.Changes[0].EntityID != target.DeviceID {
		t.Fatalf("writer/target metadata = %+v", result.Changes)
	}
	conflict := bearerJSON(t, http.MethodPut, server.URL+"/v1/devices/"+target.DeviceID+"/tabs", writer.Token, "android-edits-desktop-2", map[string]any{
		"changeId": "android-edits-desktop-2", "expectedRevision": "0", "revision": "1",
		"schemaVersion": 1, "cryptoVersion": 1, "keyVersion": 1, "nonce": testNonce, "ciphertext": testCiphertext,
	})
	defer conflict.Body.Close()
	if conflict.StatusCode != http.StatusConflict {
		t.Fatalf("stale cross-device PUT status=%d", conflict.StatusCode)
	}
}

func publicIdentity(t *testing.T, curve elliptic.Curve) (string, string) {
	t.Helper()
	x, y := curve.ScalarBaseMult([]byte{1})
	spki, err := x509.MarshalPKIXPublicKey(&ecdsa.PublicKey{Curve: curve, X: x, Y: y})
	if err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(spki)
	return base64.RawURLEncoding.EncodeToString(spki), base64.RawURLEncoding.EncodeToString(digest[:])
}

func newTestServer(t *testing.T, maxBody int64) *httptest.Server {
	t.Helper()
	repository, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "candy-sync.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := repository.Close(); err != nil {
			t.Errorf("close repository: %v", err)
		}
	})
	cfg := config.Config{
		Username:     testUsername,
		Password:     testPassword,
		MaxBodyBytes: maxBody,
		MaxBatch:     250,
	}
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	server := httptest.NewServer(New(cfg, repository, logger))
	t.Cleanup(server.Close)
	return server
}

func basicJSON(t *testing.T, url string, value any) *http.Response {
	t.Helper()
	body, err := json.Marshal(value)
	if err != nil {
		t.Fatal(err)
	}
	request, err := http.NewRequest(http.MethodPost, url, bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	request.Header.Set("Content-Type", "application/json")
	request.SetBasicAuth(testUsername, testPassword)
	return do(t, request)
}

func bearerJSON(t *testing.T, method, url, token, idempotencyKey string, value any) *http.Response {
	t.Helper()
	body, err := json.Marshal(value)
	if err != nil {
		t.Fatal(err)
	}
	request, err := http.NewRequest(method, url, bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Authorization", "Bearer "+token)
	if idempotencyKey != "" {
		request.Header.Set("Idempotency-Key", idempotencyKey)
	}
	return do(t, request)
}

func get(t *testing.T, url, token string) *http.Response {
	t.Helper()
	request, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		t.Fatal(err)
	}
	if token != "" {
		request.Header.Set("Authorization", "Bearer "+token)
	}
	return do(t, request)
}

func do(t *testing.T, request *http.Request) *http.Response {
	t.Helper()
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	return response
}

func decodeResponse(t *testing.T, response *http.Response, destination any) {
	t.Helper()
	defer response.Body.Close()
	if err := json.NewDecoder(response.Body).Decode(destination); err != nil {
		t.Fatalf("decode response: %v", err)
	}
}

func TestCursorParserRejectsMalformedValues(t *testing.T) {
	for _, value := range []string{"epoch", ".1", "epoch.-1", "epoch.+1", "epoch.1.2"} {
		t.Run(fmt.Sprintf("%q", value), func(t *testing.T) {
			if _, _, err := parseCursor(value); err == nil {
				t.Fatalf("parseCursor(%q) succeeded", value)
			}
		})
	}
}

func TestRateLimitPeerUsesRightmostTrustedProxyAddress(t *testing.T) {
	// Empty TrustedProxies must NEVER trust forwarded headers even when ClientIPHeader is set.
	untrustedServer := &Server{cfg: config.Config{ClientIPHeader: "X-Forwarded-For"}}
	untrustedReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	untrustedReq.RemoteAddr = "10.0.0.2:1234"
	untrustedReq.Header.Set("X-Forwarded-For", "198.51.100.9, 203.0.113.7")
	if peer := untrustedServer.rateLimitPeer(untrustedReq); peer != "10.0.0.2" {
		t.Fatalf("empty TrustedProxies trusted header: peer = %q", peer)
	}

	server := &Server{cfg: config.Config{
		ClientIPHeader: "X-Forwarded-For",
		TrustedProxies: []netip.Prefix{netip.MustParsePrefix("10.0.0.0/8")},
	}}
	request := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	request.RemoteAddr = "10.0.0.2:1234"
	request.Header.Set("X-Forwarded-For", "198.51.100.9, 203.0.113.7")
	if peer := server.rateLimitPeer(request); peer != "203.0.113.7" {
		t.Fatalf("peer = %q", peer)
	}
	request.Header.Add("X-Forwarded-For", "198.51.100.42")
	if peer := server.rateLimitPeer(request); peer != "198.51.100.42" {
		t.Fatalf("multi-header peer = %q", peer)
	}
	request.Header.Set("X-Forwarded-For", "not-an-ip")
	if peer := server.rateLimitPeer(request); peer != "10.0.0.2" {
		t.Fatalf("fallback peer = %q", peer)
	}

	// Multiple X-Forwarded-For headers must still resolve the rightmost proxy-appended IP.
	multi := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	multi.RemoteAddr = "10.0.0.2:1234"
	multi.Header.Add("X-Forwarded-For", "198.51.100.1")
	multi.Header.Add("X-Forwarded-For", "198.51.100.2, 203.0.113.55")
	if peer := server.rateLimitPeer(multi); peer != "203.0.113.55" {
		t.Fatalf("multi-header peer = %q", peer)
	}

	// Untrusted RemoteAddr must ignore ClientIPHeader when TrustedProxies is configured.
	strictServer := &Server{cfg: config.Config{
		ClientIPHeader: "X-Forwarded-For",
		TrustedProxies: []netip.Prefix{netip.MustParsePrefix("10.0.0.99/32")},
	}}
	if peer := strictServer.rateLimitPeer(multi); peer != "10.0.0.2" {
		t.Fatalf("untrusted proxy peer = %q", peer)
	}
}

func TestRequireTransportSecurityRejectsRemotePlainHTTP(t *testing.T) {
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "sync.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = repo.Close() })

	baseCfg := config.Config{
		Username:     testUsername,
		Password:     testPassword,
		MaxBodyBytes: 1 << 20,
		MaxBatch:     250,
	}

	handler := New(baseCfg, repo, logger)
	request := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	request.RemoteAddr = "198.51.100.20:1234"
	request.Header.Set("X-Forwarded-Proto", "https")
	request.SetBasicAuth(testUsername, testPassword)
	recorder := httptest.NewRecorder()
	handler.ServeHTTP(recorder, request)
	if recorder.Code != http.StatusUpgradeRequired {
		t.Fatalf("untrusted proxy status = %d, want 426", recorder.Code)
	}
	var value problem
	if err := json.NewDecoder(recorder.Body).Decode(&value); err != nil {
		t.Fatalf("decode problem: %v", err)
	}
	if value.Code != "https_required" {
		t.Fatalf("problem code = %q, want https_required", value.Code)
	}

	// ClientIPHeader alone without TrustedProxies must STILL reject X-Forwarded-Proto.
	headerOnlyCfg := baseCfg
	headerOnlyCfg.ClientIPHeader = "X-Forwarded-For"
	headerOnlyHandler := New(headerOnlyCfg, repo, logger)
	headerOnlyReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	headerOnlyReq.RemoteAddr = "10.0.0.2:1234"
	headerOnlyReq.Header.Set("X-Forwarded-Proto", "https")
	headerOnlyReq.SetBasicAuth(testUsername, testPassword)
	headerOnlyRecorder := httptest.NewRecorder()
	headerOnlyHandler.ServeHTTP(headerOnlyRecorder, headerOnlyReq)
	if headerOnlyRecorder.Code != http.StatusUpgradeRequired {
		t.Fatalf("empty TrustedProxies accepted X-Forwarded-Proto: status = %d, want 426", headerOnlyRecorder.Code)
	}

	proxiedCfg := baseCfg
	proxiedCfg.ClientIPHeader = "X-Forwarded-For"
	proxiedCfg.TrustedProxies = []netip.Prefix{netip.MustParsePrefix("10.0.0.0/8")}
	proxiedHandler := New(proxiedCfg, repo, logger)
	proxiedReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	proxiedReq.RemoteAddr = "10.0.0.2:1234"
	proxiedReq.Header.Add("X-Forwarded-Proto", "https")
	proxiedReq.Header.Add("X-Forwarded-Proto", "http")
	proxiedReq.SetBasicAuth(testUsername, testPassword)
	downgradedRecorder := httptest.NewRecorder()
	proxiedHandler.ServeHTTP(downgradedRecorder, proxiedReq)
	if downgradedRecorder.Code != http.StatusUpgradeRequired {
		t.Fatalf("multi-header http status = %d, want 426", downgradedRecorder.Code)
	}

	httpsReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	httpsReq.RemoteAddr = "10.0.0.2:1234"
	httpsReq.Header.Set("X-Forwarded-Proto", "https")
	httpsReq.SetBasicAuth(testUsername, testPassword)
	httpsRecorder := httptest.NewRecorder()
	proxiedHandler.ServeHTTP(httpsRecorder, httpsReq)
	if httpsRecorder.Code != http.StatusOK {
		t.Fatalf("trusted proxy https status = %d, want 200", httpsRecorder.Code)
	}

	allowHTTPCfg := baseCfg
	allowHTTPCfg.AllowHTTP = true
	allowHTTPHandler := New(allowHTTPCfg, repo, logger)
	allowReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	allowReq.RemoteAddr = "198.51.100.20:1234"
	allowReq.SetBasicAuth(testUsername, testPassword)
	allowRecorder := httptest.NewRecorder()
	allowHTTPHandler.ServeHTTP(allowRecorder, allowReq)
	if allowRecorder.Code != http.StatusOK {
		t.Fatalf("allowHttp status = %d, want 200", allowRecorder.Code)
	}
}

func TestPasswordChangePreservesEnrolledDeviceTokens(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "pepper-restart.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer repo.Close()
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))

	firstHandler := New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger)
	firstServer := httptest.NewServer(firstHandler)
	enrolled := enrollV2Device(t, firstServer.URL, true)
	firstServer.Close()

	secondHandler := New(config.Config{
		Username: testUsername, Password: "rotated server password value", MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger)
	secondServer := httptest.NewServer(secondHandler)
	defer secondServer.Close()

	response := get(t, secondServer.URL+"/v1/devices", enrolled.Token)
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		t.Fatalf("existing token failed after password change: status = %d", response.StatusCode)
	}
}

func TestBearerAuthenticationRateLimit(t *testing.T) {
	server := newTestServer(t, 1<<20)
	for attempt := 1; attempt <= 6; attempt++ {
		response := get(t, server.URL+"/v1/devices", "cst1_AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
		response.Body.Close()
		if attempt < 6 && response.StatusCode != http.StatusUnauthorized {
			t.Fatalf("attempt %d status = %d", attempt, response.StatusCode)
		}
		if attempt == 6 && (response.StatusCode != http.StatusTooManyRequests || response.Header.Get("Retry-After") == "") {
			t.Fatalf("bearer rate limit status = %d retry-after = %q", response.StatusCode, response.Header.Get("Retry-After"))
		}
	}
}

func TestTokenPepperKeyRingFallbackAcrossServers(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "keyring.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer repo.Close()
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	pepperA := bytes.Repeat([]byte{0xAA}, 32)
	pepperB := bytes.Repeat([]byte{0xBB}, 32)

	firstServer := httptest.NewServer(New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
		TokenPeppers: [][]byte{pepperA},
	}, repo, logger))
	enrolled := enrollV2Device(t, firstServer.URL, true)
	firstServer.Close()

	rotatedServer := httptest.NewServer(New(config.Config{
		Username: testUsername, Password: "rotated password with key ring", MaxBodyBytes: 1 << 20, MaxBatch: 250,
		TokenPeppers: [][]byte{pepperB, pepperA},
	}, repo, logger))
	defer rotatedServer.Close()

	response := get(t, rotatedServer.URL+"/v1/devices", enrolled.Token)
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		t.Fatalf("fallback pepper token rejected: status = %d", response.StatusCode)
	}
}

func TestEnrollDeviceReturns409OnThousandDeviceLimit(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "cap.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer repo.Close()
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	server := httptest.NewServer(New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger))
	defer server.Close()

	first := enrollV2Device(t, server.URL, true)
	for i := 1; i < 1000; i++ {
		if _, err := repo.EnrollDevice(t.Context(), store.EnrollDeviceParams{
			DeviceID:                fmt.Sprintf("cap_dev_%d", i),
			PublicKeyAlgorithm:      "ECDH-P256-SPKI",
			PublicKey:               "pk",
			EncryptedNameNonce:      testNonce,
			EncryptedNameCiphertext: testCiphertext,
			EncryptedIconNonce:      testNonce,
			EncryptedIconCiphertext: testCiphertext,
			CapabilitiesJSON:        `["tabs"]`,
			TokenSelector:           fmt.Sprintf("cap_sel_%d", i),
			TokenHash:               []byte(fmt.Sprintf("hash_%d", i)),
		}); err != nil {
			t.Fatalf("seed device %d: %v", i, err)
		}
	}

	publicKey, fingerprint := publicIdentity(t, elliptic.P256())
	resp := basicJSON(t, server.URL+"/v1/devices", map[string]any{
		"deviceKeyFingerprint": fingerprint,
		"publicKeyAlgorithm":   "ECDH-P256-SPKI",
		"publicKey":            publicKey,
		"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"capabilities":         []string{"tabs"},
	})
	if resp.StatusCode != http.StatusConflict {
		body, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		t.Fatalf("1001st enroll status = %d body=%s, want 409", resp.StatusCode, body)
	}
	var value problem
	decodeResponse(t, resp, &value)
	if value.Code != "device_limit_reached" {
		t.Fatalf("problem code = %q, want device_limit_reached (first=%s)", value.Code, first.DeviceID)
	}
}

func TestProxyIPSpoofingAndIPv4MappedIPv6(t *testing.T) {
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "proxy.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = repo.Close() })

	cfg := config.Config{
		Username:       testUsername,
		Password:       testPassword,
		MaxBodyBytes:   1 << 20,
		MaxBatch:       250,
		ClientIPHeader: "X-Forwarded-For",
		TrustedProxies: []netip.Prefix{
			netip.MustParsePrefix("10.0.0.0/8"),
			netip.MustParsePrefix("127.0.0.1/32"),
		},
	}
	srv := &Server{cfg: cfg}

	req1 := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	req1.RemoteAddr = "[::ffff:10.0.0.2]:1234"
	req1.Header.Set("X-Forwarded-For", "198.51.100.1, 10.0.0.5")
	if peer := srv.rateLimitPeer(req1); peer != "10.0.0.5" {
		t.Fatalf("multi-hop XFF with IPv4-mapped trusted peer = %q, want 10.0.0.5", peer)
	}

	req2 := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	req2.RemoteAddr = "[::ffff:10.0.0.2]:1234"
	req2.Header.Set("X-Forwarded-For", "198.51.100.1, ::ffff:203.0.113.9")
	if peer := srv.rateLimitPeer(req2); peer != "203.0.113.9" {
		t.Fatalf("IPv4-mapped XFF = %q, want 203.0.113.9", peer)
	}

	handler := New(cfg, repo, logger)
	untrustedReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	untrustedReq.RemoteAddr = "[::ffff:198.51.100.55]:1234"
	untrustedReq.Header.Set("X-Forwarded-Proto", "https")
	untrustedReq.SetBasicAuth(testUsername, testPassword)
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, untrustedReq)
	if rec.Code != http.StatusUpgradeRequired {
		t.Fatalf("untrusted ::ffff peer with X-Forwarded-Proto=https got %d, want 426", rec.Code)
	}

	trustedReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	trustedReq.RemoteAddr = "[::ffff:10.0.0.2]:1234"
	trustedReq.Header.Set("X-Forwarded-Proto", "https")
	trustedReq.SetBasicAuth(testUsername, testPassword)
	rec2 := httptest.NewRecorder()
	handler.ServeHTTP(rec2, trustedReq)
	if rec2.Code != http.StatusOK {
		t.Fatalf("trusted ::ffff peer with X-Forwarded-Proto=https got %d, want 200", rec2.Code)
	}

	emptyHandler := New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger)
	rec3 := httptest.NewRecorder()
	emptyHandler.ServeHTTP(rec3, trustedReq)
	if rec3.Code != http.StatusUpgradeRequired {
		t.Fatalf("empty TrustedProxies with X-Forwarded-Proto=https got %d, want 426", rec3.Code)
	}

	loopReq := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
	loopReq.RemoteAddr = "[::ffff:127.0.0.1]:1234"
	loopReq.SetBasicAuth(testUsername, testPassword)
	rec4 := httptest.NewRecorder()
	emptyHandler.ServeHTTP(rec4, loopReq)
	if rec4.Code != http.StatusOK {
		t.Fatalf("loopback ::ffff:127.0.0.1 got %d, want 200", rec4.Code)
	}
}

func TestConcurrentHTTPWALTraffic(t *testing.T) {
	server := newTestServer(t, 1<<20)
	devA := enrollV2Device(t, server.URL, true)
	devB := enrollV2Device(t, server.URL, false)

	for i := range 10 {
		baseRev := fmt.Sprintf("%d", i)
		chID := fmt.Sprintf("init_wal_a_%d", i)
		resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", devA.Token, chID, map[string]any{
			"changes": []any{v2Envelope(devA.WorkspaceID, devA.DeviceID, devA.DeviceID, chID, fmt.Sprintf("m_init_wal_%d", i), baseRev)},
		})
		resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("init push %d status = %d", i, resp.StatusCode)
		}
	}

	errCh := make(chan error, 100)
	var wg sync.WaitGroup

	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := range 20 {
			baseRev := fmt.Sprintf("%d", i)
			chID := fmt.Sprintf("conc_wal_b_%d", i)
			resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", devB.Token, chID, map[string]any{
				"changes": []any{v2Envelope(devB.WorkspaceID, devB.DeviceID, devB.DeviceID, chID, fmt.Sprintf("m_conc_wal_b_%d", i), baseRev)},
			})
			body, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			if resp.StatusCode != http.StatusOK {
				errCh <- fmt.Errorf("push B %d status=%d body=%s", i, resp.StatusCode, body)
				return
			}
			if i%5 == 4 {
				cpResp := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", devB.Token, "", map[string]any{
					"workspaceId": devB.WorkspaceID, "targetDeviceId": devB.DeviceID,
					"revision": fmt.Sprintf("%d", i+1), "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
					"nonce": testNonce, "ciphertext": testCiphertext,
				})
				cpBody, _ := io.ReadAll(cpResp.Body)
				cpResp.Body.Close()
				if cpResp.StatusCode != http.StatusOK {
					errCh <- fmt.Errorf("put checkpoint B %d status=%d body=%s", i, cpResp.StatusCode, cpBody)
					return
				}
			}
		}
	}()

	for w := range 4 {
		wg.Add(1)
		go func(worker int) {
			defer wg.Done()
			tok := devA.Token
			if worker%2 == 1 {
				tok = devB.Token
			}
			for j := range 25 {
				r1 := get(t, server.URL+"/v2/sync/pull?after=", tok)
				r1.Body.Close()
				if r1.StatusCode != http.StatusOK {
					errCh <- fmt.Errorf("reader %d iter %d pull status=%d", worker, j, r1.StatusCode)
					return
				}
				r2 := get(t, server.URL+"/v2/sync/checkpoint?targetDeviceId="+devB.DeviceID, tok)
				r2.Body.Close()
				if r2.StatusCode != http.StatusOK && r2.StatusCode != http.StatusNotFound {
					errCh <- fmt.Errorf("reader %d iter %d getCheckpoint status=%d", worker, j, r2.StatusCode)
					return
				}
				r3 := get(t, server.URL+"/v1/devices", tok)
				r3.Body.Close()
				if r3.StatusCode != http.StatusOK {
					errCh <- fmt.Errorf("reader %d iter %d listDevices status=%d", worker, j, r3.StatusCode)
					return
				}
			}
		}(w)
	}

	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatal(err)
	}
}

func TestLoopbackTrustedProxyRejectsForwardedHTTP(t *testing.T) {
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "loopback-proxy.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = repo.Close() })

	handler := New(config.Config{
		Username:       testUsername,
		Password:       testPassword,
		MaxBodyBytes:   1 << 20,
		MaxBatch:       250,
		ClientIPHeader: "X-Forwarded-For",
		TrustedProxies: []netip.Prefix{
			netip.MustParsePrefix("127.0.0.1/32"),
			netip.MustParsePrefix("::1/128"),
		},
	}, repo, logger)

	for _, tc := range []struct {
		name       string
		remoteAddr string
		proto      string
		wantStatus int
	}{
		{name: "ipv4 loopback http", remoteAddr: "127.0.0.1:41234", proto: "http", wantStatus: http.StatusUpgradeRequired},
		{name: "ipv4 loopback missing proto", remoteAddr: "127.0.0.1:41234", proto: "", wantStatus: http.StatusUpgradeRequired},
		{name: "ipv6 loopback http", remoteAddr: "[::1]:41234", proto: "http", wantStatus: http.StatusUpgradeRequired},
		{name: "ipv4 loopback https", remoteAddr: "127.0.0.1:41234", proto: "https", wantStatus: http.StatusOK},
		{name: "ipv6 loopback https", remoteAddr: "[::1]:41234", proto: "https", wantStatus: http.StatusOK},
	} {
		t.Run(tc.name, func(t *testing.T) {
			req := httptest.NewRequest(http.MethodGet, "http://sync.example/v1/bootstrap", nil)
			req.RemoteAddr = tc.remoteAddr
			if tc.proto != "" {
				req.Header.Set("X-Forwarded-Proto", tc.proto)
			}
			req.SetBasicAuth(testUsername, testPassword)
			rec := httptest.NewRecorder()
			handler.ServeHTTP(rec, req)
			if rec.Code != tc.wantStatus {
				t.Fatalf("%s: status = %d, want %d", tc.name, rec.Code, tc.wantStatus)
			}
		})
	}
}

func TestStrictBase64URLValidationRejectsCRLFAndNonCanonicalBits(t *testing.T) {
	if err := validateNonce("AAAAAAAA\nAAAAAAAA"); err == nil {
		t.Fatal("validateNonce accepted LF")
	}
	if err := validateNonce("AAAAAAAA\rAAAAAAAA"); err == nil {
		t.Fatal("validateNonce accepted CR")
	}
	if err := validateOpaque("AAAAAAAAAAA\nAAAAAAAAAAA", 22, 1024); err == nil {
		t.Fatal("validateOpaque accepted LF")
	}
	// 22 chars of 'B' has non-zero trailing pad bits in the final base64url sextet.
	if err := validateOpaque("BBBBBBBBBBBBBBBBBBBBBB", 22, 1024); err == nil {
		t.Fatal("validateOpaque accepted non-canonical trailing bits")
	}
	if err := validateOpaque("BBBBBBBBBBBBBBBBBBBBBA", 22, 1024); err != nil {
		t.Fatalf("validateOpaque rejected canonical value: %v", err)
	}
	if err := validateEncryptedName(encryptedValueDTO{Nonce: testNonce, Ciphertext: strings.Repeat("A", 4097)}); err == nil {
		t.Fatal("validateEncryptedName accepted >4096 char ciphertext")
	}
}

func TestExplicitTokenPepperOverrideInvalidatesExistingSQLitePepperTokens(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "pepper-invalidate.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer repo.Close()
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))

	firstServer := httptest.NewServer(New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger))
	enrolled := enrollV2Device(t, firstServer.URL, true)
	firstServer.Close()

	rotatedServer := httptest.NewServer(New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
		TokenPeppers: [][]byte{bytes.Repeat([]byte{0xCC}, 32)},
	}, repo, logger))
	defer rotatedServer.Close()

	resp := get(t, rotatedServer.URL+"/v1/devices", enrolled.Token)
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("token signed by old SQLite pepper was accepted after explicit pepper override: status = %d", resp.StatusCode)
	}
}

func TestPutTabsReturnsUnauthorizedWhenWriterRevokedConcurrently(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "put-tabs-revoked.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = repo.Close() })
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	cfg := config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}
	httpServer := httptest.NewServer(New(cfg, repo, logger))
	t.Cleanup(httpServer.Close)
	srv := &Server{cfg: cfg, store: repo, logger: logger}

	writer := enrollV2Device(t, httpServer.URL, true)
	target := enrollV2Device(t, httpServer.URL, false)

	// Revoke target first: active writer targeting a revoked peer should get 409 target_device_revoked.
	if err := repo.RevokeDeviceForWorkspace(t.Context(), target.WorkspaceID, target.DeviceID); err != nil {
		t.Fatalf("revoke target: %v", err)
	}
	payload := `{"changeId":"chg_target_revoked","expectedRevision":"0","revision":"1","schemaVersion":1,"cryptoVersion":1,"keyVersion":1,"nonce":"` + testNonce + `","ciphertext":"` + testCiphertext + `"}`
	reqTarget := httptest.NewRequest(http.MethodPut, "https://sync.example/v1/devices/"+target.DeviceID+"/tabs", strings.NewReader(payload))
	reqTarget.SetPathValue("deviceId", target.DeviceID)
	reqTarget.Header.Set("Content-Type", "application/json")
	reqTarget.Header.Set("Idempotency-Key", "chg_target_revoked")
	recTarget := httptest.NewRecorder()
	srv.putTabs(recTarget, reqTarget, store.AuthContext{WorkspaceID: writer.WorkspaceID, DeviceID: writer.DeviceID})
	if recTarget.Code != http.StatusConflict {
		t.Fatalf("revoked target status = %d body=%s, want 409", recTarget.Code, recTarget.Body.String())
	}

	// Now revoke the writer concurrently (simulating revocation between requireBearer and PutTabSnapshot):
	// putTabs must return 401 invalid_token, not 409 target_device_revoked.
	if err := repo.RevokeDeviceForWorkspace(t.Context(), writer.WorkspaceID, writer.DeviceID); err != nil {
		t.Fatalf("revoke writer: %v", err)
	}
	payloadWriter := `{"changeId":"chg_writer_revoked","expectedRevision":"0","revision":"1","schemaVersion":1,"cryptoVersion":1,"keyVersion":1,"nonce":"` + testNonce + `","ciphertext":"` + testCiphertext + `"}`
	reqWriter := httptest.NewRequest(http.MethodPut, "https://sync.example/v1/devices/"+writer.DeviceID+"/tabs", strings.NewReader(payloadWriter))
	reqWriter.SetPathValue("deviceId", writer.DeviceID)
	reqWriter.Header.Set("Content-Type", "application/json")
	reqWriter.Header.Set("Idempotency-Key", "chg_writer_revoked")
	recWriter := httptest.NewRecorder()
	srv.putTabs(recWriter, reqWriter, store.AuthContext{WorkspaceID: writer.WorkspaceID, DeviceID: writer.DeviceID})
	if recWriter.Code != http.StatusUnauthorized {
		t.Fatalf("concurrently revoked writer status = %d body=%s, want 401", recWriter.Code, recWriter.Body.String())
	}
}
