package api

import (
	"context"
	"crypto/elliptic"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
	"github.com/sk2andy/candy-browser/sync/server/internal/config"
	"github.com/sk2andy/candy-browser/sync/server/internal/store"
	"github.com/sk2andy/candy-browser/sync/server/internal/store/sqlite"
)

func TestV2DeltaCommitsBeforeWorkspaceFanoutAndPullRecovers(t *testing.T) {
	server := newTestServer(t, 1<<20)
	target := enrollV2Device(t, server.URL, true)
	writer := enrollV2Device(t, server.URL, false)
	targetSocket := dialRealtime(t, server.URL, target.Token)
	writerSocket := dialRealtime(t, server.URL, writer.Token)

	change := v2Envelope(writer.WorkspaceID, writer.DeviceID, target.DeviceID, "change_delta_a", "mutation_delta_a", "0")
	response := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", writer.Token, "change_delta_a", map[string]any{"changes": []any{change}})
	if response.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(response.Body)
		response.Body.Close()
		t.Fatalf("push status=%d body=%s", response.StatusCode, body)
	}
	var pushed struct {
		Cursor  string `json:"cursor"`
		Results []struct {
			ChangeID string `json:"changeId"`
			Revision string `json:"revision"`
		} `json:"results"`
	}
	decodeResponse(t, response, &pushed)
	if pushed.Cursor == "" || len(pushed.Results) != 1 || pushed.Results[0].Revision != "1" {
		t.Fatalf("push result = %+v", pushed)
	}

	for name, conn := range map[string]*websocket.Conn{"sender": writerSocket, "target": targetSocket} {
		t.Run(name, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
			defer cancel()
			var frame realtimeFrame
			if err := wsjson.Read(ctx, conn, &frame); err != nil {
				t.Fatal(err)
			}
			if frame.Type != "change" || frame.Cursor != pushed.Cursor || frame.Change.ChangeID != "change_delta_a" || frame.Change.MutationID != "mutation_delta_a" || frame.Change.Revision != "1" {
				t.Fatalf("frame = %+v", frame)
			}
		})
	}

	pull := get(t, server.URL+"/v2/sync/pull?after="+target.Cursor, target.Token)
	var pulled struct {
		Changes    []v2ChangeDTO `json:"changes"`
		NextCursor string        `json:"nextCursor"`
		HasMore    bool          `json:"hasMore"`
	}
	decodeResponse(t, pull, &pulled)
	if len(pulled.Changes) != 1 || pulled.Changes[0].ChangeID != "change_delta_a" || pulled.NextCursor != pushed.Cursor || pulled.HasMore {
		t.Fatalf("pull after realtime = %+v", pulled)
	}
	legacy := bearerJSON(t, http.MethodPut, server.URL+"/v1/devices/"+target.DeviceID+"/tabs", writer.Token, "legacy_after_v2", map[string]any{
		"changeId": "legacy_after_v2", "expectedRevision": "1", "revision": "2",
		"schemaVersion": 1, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	})
	if legacy.StatusCode != http.StatusConflict {
		body, _ := io.ReadAll(legacy.Body)
		legacy.Body.Close()
		t.Fatalf("legacy write status=%d body=%s", legacy.StatusCode, body)
	}
	var legacyProblem problem
	decodeResponse(t, legacy, &legacyProblem)
	if legacyProblem.Code != "protocol_upgrade_required" {
		t.Fatalf("legacy write problem=%+v", legacyProblem)
	}
}

func TestV2RejectsUntrustedTenantAndWriterMetadata(t *testing.T) {
	server := newTestServer(t, 1<<20)
	device := enrollV2Device(t, server.URL, true)
	for _, mutation := range []func(map[string]any){
		func(value map[string]any) { value["workspaceId"] = "workspace_other" },
		func(value map[string]any) { value["deviceId"] = "device_other" },
		func(value map[string]any) { value["keyVersion"] = 2 },
	} {
		change := v2Envelope(device.WorkspaceID, device.DeviceID, device.DeviceID, "change_rejected", "mutation_rejected", "0")
		mutation(change)
		response := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", device.Token, "change_rejected", map[string]any{"changes": []any{change}})
		response.Body.Close()
		if response.StatusCode != http.StatusUnprocessableEntity {
			t.Fatalf("metadata mismatch status=%d", response.StatusCode)
		}
	}
}

func TestRealtimeTicketIsSingleUse(t *testing.T) {
	server := newTestServer(t, 1<<20)
	device := enrollV2Device(t, server.URL, true)
	ticket := createTicket(t, server.URL, device.Token)
	conn := dialTicket(t, server.URL, ticket)
	conn.CloseNow()

	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	_, response, err := websocket.Dial(ctx, realtimeURL(server.URL, ticket), nil)
	if err == nil {
		t.Fatal("replayed ticket unexpectedly connected")
	}
	if response == nil || response.StatusCode != http.StatusUnauthorized {
		t.Fatalf("replay response=%v error=%v", response, err)
	}
	response.Body.Close()
}

func TestRealtimeTicketExpiry(t *testing.T) {
	now := time.Unix(1_700_000_000, 0).UTC()
	tickets := newTicketStore(func() time.Time { return now })
	authenticated := store.AuthContext{AccountID: "account", WorkspaceID: "workspace", DeviceID: "device"}
	ticket, _, err := tickets.create(authenticated)
	if err != nil {
		t.Fatal(err)
	}
	now = now.Add(realtimeTicketTTL)
	if _, ok := tickets.consume(ticket); ok {
		t.Fatal("expired ticket was accepted")
	}
}

func TestRealtimeTicketRevocationAndReplacement(t *testing.T) {
	tickets := newTicketStore(time.Now)
	authenticated := store.AuthContext{AccountID: "account", WorkspaceID: "workspace", DeviceID: "device"}
	first, _, err := tickets.create(authenticated)
	if err != nil {
		t.Fatal(err)
	}
	second, _, err := tickets.create(authenticated)
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := tickets.consume(first); ok {
		t.Fatal("replaced ticket was accepted")
	}
	tickets.revokeDevice(authenticated.DeviceID)
	if _, ok := tickets.consume(second); ok {
		t.Fatal("revoked device ticket was accepted")
	}
}

func TestRealtimeHubScopesWorkspacesAndDisconnectsSlowOrRevokedDevices(t *testing.T) {
	hub := newRealtimeHub()
	firstCancelled := make(chan struct{})
	first := hub.register(store.AuthContext{WorkspaceID: "workspace_a", DeviceID: "device_a"}, func() { close(firstCancelled) })
	secondCancelled := make(chan struct{})
	second := hub.register(store.AuthContext{WorkspaceID: "workspace_b", DeviceID: "device_b"}, func() { close(secondCancelled) })

	frame := realtimeFrame{Type: "change", Cursor: "epoch.1"}
	hub.publish("workspace_a", frame)
	select {
	case <-first.queue:
	default:
		t.Fatal("matching workspace did not receive frame")
	}
	select {
	case <-second.queue:
		t.Fatal("different workspace received frame")
	default:
	}

	for range realtimeQueueSize + 1 {
		hub.publish("workspace_a", frame)
	}
	select {
	case <-firstCancelled:
	case <-time.After(time.Second):
		t.Fatal("slow client was not disconnected")
	}
	hub.disconnectDevice("device_b")
	select {
	case <-secondCancelled:
	case <-time.After(time.Second):
		t.Fatal("revoked device was not disconnected")
	}
}

func TestV2CheckpointEndpointsAndCompaction410Recovery(t *testing.T) {
	server := newTestServer(t, 1<<20)
	device := enrollV2Device(t, server.URL, true)

	// Missing checkpoint returns 404.
	missing := get(t, server.URL+"/v2/sync/checkpoint", device.Token)
	missing.Body.Close()
	if missing.StatusCode != http.StatusNotFound {
		t.Fatalf("missing checkpoint status = %d", missing.StatusCode)
	}

	// Push 3 deltas (revisions 1, 2, 3).
	var cursorAfter1 string
	for i := 1; i <= 3; i++ {
		baseRev := "0"
		if i > 1 {
			baseRev = string(rune('0' + i - 1))
		}
		changeID := "change_cp_" + baseRev
		change := v2Envelope(device.WorkspaceID, device.DeviceID, device.DeviceID, changeID, "mutation_cp_"+baseRev, baseRev)
		resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", device.Token, changeID, map[string]any{"changes": []any{change}})
		if resp.StatusCode != http.StatusOK {
			body, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			t.Fatalf("push %d status=%d body=%s", i, resp.StatusCode, body)
		}
		var pushed struct {
			Cursor string `json:"cursor"`
		}
		decodeResponse(t, resp, &pushed)
		if i == 1 {
			cursorAfter1 = pushed.Cursor
		}
	}

	// Upload checkpoint at revision 2.
	putResp := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", device.Token, "", map[string]any{
		"workspaceId":    device.WorkspaceID,
		"targetDeviceId": device.DeviceID,
		"revision":       "2",
		"schemaVersion":  2,
		"cryptoVersion":  1,
		"keyVersion":     1,
		"nonce":          testNonce,
		"ciphertext":     testCiphertext,
	})
	if putResp.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(putResp.Body)
		putResp.Body.Close()
		t.Fatalf("put checkpoint status=%d body=%s", putResp.StatusCode, body)
	}
	var putBody struct {
		Revision                string `json:"revision"`
		CompactedBeforeSequence string `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, putResp, &putBody)
	if putBody.Revision != "2" || putBody.CompactedBeforeSequence != "2" {
		t.Fatalf("put checkpoint response = %+v", putBody)
	}

	// Pull with stale cursor returns 410 cursor_reset.
	stalePull := get(t, server.URL+"/v2/sync/pull?after="+cursorAfter1, device.Token)
	stalePull.Body.Close()
	if stalePull.StatusCode != http.StatusGone {
		t.Fatalf("stale pull status = %d, want 410", stalePull.StatusCode)
	}

	// Hydrate checkpoint + pull from after="".
	cpResp := get(t, server.URL+"/v2/sync/checkpoint", device.Token)
	if cpResp.StatusCode != http.StatusOK {
		t.Fatalf("get checkpoint status = %d", cpResp.StatusCode)
	}
	var cp struct {
		Revision   string `json:"revision"`
		Ciphertext string `json:"ciphertext"`
		UpdatedAt  string `json:"updatedAt"`
	}
	decodeResponse(t, cpResp, &cp)
	if cp.Revision != "2" || cp.Ciphertext != testCiphertext || cp.UpdatedAt == "" {
		t.Fatalf("unexpected checkpoint: %+v", cp)
	}

	recoverPull := get(t, server.URL+"/v2/sync/pull?after=", device.Token)
	var recovered struct {
		Changes                 []v2ChangeDTO `json:"changes"`
		NextCursor              string        `json:"nextCursor"`
		CompactedBeforeSequence string        `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, recoverPull, &recovered)
	if recovered.CompactedBeforeSequence != "2" || len(recovered.Changes) != 1 || recovered.Changes[0].BaseRevision != "2" || recovered.Changes[0].Revision != "3" {
		t.Fatalf("unexpected recovered pull: %+v", recovered)
	}
}

func TestRealtimeEndpointsEnforceRateLimit(t *testing.T) {
	server := newTestServer(t, 1<<20)
	device := enrollV2Device(t, server.URL, true)

	var limited *http.Response
	for range 15 {
		resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/realtime/tickets", device.Token, "", map[string]any{})
		if resp.StatusCode == http.StatusTooManyRequests {
			limited = resp
			break
		}
		resp.Body.Close()
	}
	if limited == nil {
		t.Fatal("expected 429 rate_limited on rapid realtime ticket requests")
	}
	defer limited.Body.Close()
	if limited.Header.Get("Retry-After") == "" {
		t.Fatal("missing Retry-After header on 429")
	}
	var value problem
	decodeResponse(t, limited, &value)
	if value.Code != "rate_limited" {
		t.Fatalf("problem code = %q, want rate_limited", value.Code)
	}
}

func TestRealtimeWebsocketEndpointEnforcesRateLimit(t *testing.T) {
	server := newTestServer(t, 1<<20)
	device := enrollV2Device(t, server.URL, true)

	for i := range 10 {
		ticket := createTicket(t, server.URL, device.Token)
		conn := dialTicket(t, server.URL, ticket)
		_ = conn.CloseNow()
		_ = i
	}

	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	_, resp, err := websocket.Dial(ctx, realtimeURL(server.URL, "rt2_flood_check"), nil)
	if err == nil {
		t.Fatal("expected 11th realtime websocket request to be rate-limited")
	}
	if resp == nil {
		t.Fatalf("expected HTTP 429 response, got nil (err=%v)", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusTooManyRequests || resp.Header.Get("Retry-After") == "" {
		t.Fatalf("realtime ws rate limit status = %d retry-after = %q", resp.StatusCode, resp.Header.Get("Retry-After"))
	}
	var value problem
	decodeResponse(t, resp, &value)
	if value.Code != "rate_limited" {
		t.Fatalf("problem code = %q, want rate_limited", value.Code)
	}
}

func TestV2CheckpointCompactionMultiDevicePullAndRecovery(t *testing.T) {
	server := newTestServer(t, 1<<20)
	deviceA := enrollV2Device(t, server.URL, true)
	deviceB := enrollV2Device(t, server.URL, false)

	var staleCursor string
	for i := 1; i <= 3; i++ {
		baseRev := fmt.Sprintf("%d", i-1)
		changeID := fmt.Sprintf("change_md_a_%d", i)
		change := v2Envelope(deviceA.WorkspaceID, deviceA.DeviceID, deviceA.DeviceID, changeID, fmt.Sprintf("mut_md_a_%d", i), baseRev)
		resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", deviceA.Token, changeID, map[string]any{"changes": []any{change}})
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("push A %d status = %d", i, resp.StatusCode)
		}
		var pushed struct {
			Cursor string `json:"cursor"`
		}
		decodeResponse(t, resp, &pushed)
		if i == 1 {
			staleCursor = pushed.Cursor
		}
	}
	respB := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", deviceB.Token, "change_md_b_1", map[string]any{
		"changes": []any{v2Envelope(deviceB.WorkspaceID, deviceB.DeviceID, deviceB.DeviceID, "change_md_b_1", "mut_md_b_1", "0")},
	})
	respB.Body.Close()
	if respB.StatusCode != http.StatusOK {
		t.Fatalf("push B status = %d", respB.StatusCode)
	}

	// Device A checkpoints at revision 2 -> compacts A's rev 1..2.
	putResp := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", deviceA.Token, "", map[string]any{
		"workspaceId":    deviceA.WorkspaceID,
		"targetDeviceId": deviceA.DeviceID,
		"revision":       "2",
		"schemaVersion":  2,
		"cryptoVersion":  1,
		"keyVersion":     1,
		"nonce":          testNonce,
		"ciphertext":     testCiphertext,
	})
	putResp.Body.Close()
	if putResp.StatusCode != http.StatusOK {
		t.Fatalf("put checkpoint status = %d", putResp.StatusCode)
	}

	// Device B pulling with stale cursor receives 410 cursor_reset.
	stalePull := get(t, server.URL+"/v2/sync/pull?after="+staleCursor, deviceB.Token)
	stalePull.Body.Close()
	if stalePull.StatusCode != http.StatusGone {
		t.Fatalf("device B stale pull status = %d, want 410", stalePull.StatusCode)
	}

	// Device B resets to after="" and receives compactedBeforeSequence=2 plus remaining deltas for A (rev 3) and B (rev 1).
	recoveredPull := get(t, server.URL+"/v2/sync/pull?after=", deviceB.Token)
	var pulled struct {
		Changes                 []v2ChangeDTO `json:"changes"`
		CompactedBeforeSequence string        `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, recoveredPull, &pulled)
	if pulled.CompactedBeforeSequence != "2" || len(pulled.Changes) != 2 {
		t.Fatalf("multi-device recovered pull = %+v", pulled)
	}
	if pulled.Changes[0].EntityID != deviceA.DeviceID || pulled.Changes[0].Revision != "3" ||
		pulled.Changes[1].EntityID != deviceB.DeviceID || pulled.Changes[1].Revision != "1" {
		t.Fatalf("unexpected remaining changes for multi-device pull: %+v", pulled.Changes)
	}

	// Device B can hydrate Device A's checkpoint explicitly by targetDeviceId.
	cpResp := get(t, server.URL+"/v2/sync/checkpoint?targetDeviceId="+deviceA.DeviceID, deviceB.Token)
	if cpResp.StatusCode != http.StatusOK {
		t.Fatalf("get targetDeviceId checkpoint status = %d", cpResp.StatusCode)
	}
	var cp struct {
		TargetDeviceID string `json:"targetDeviceId"`
		Revision       string `json:"revision"`
	}
	decodeResponse(t, cpResp, &cp)
	if cp.TargetDeviceID != deviceA.DeviceID || cp.Revision != "2" {
		t.Fatalf("unexpected cross-device checkpoint: %+v", cp)
	}
}

func TestV2MultiDeviceCompactionDoesNotDeadlockPaginatedPull(t *testing.T) {
	server := newTestServer(t, 1<<20)
	devA := enrollV2Device(t, server.URL, true)
	devB := enrollV2Device(t, server.URL, false)

	// Device A pushes 3 deltas (seq 1, 2, 3), never checkpoints.
	for i := range 3 {
		baseRev := fmt.Sprintf("%d", i)
		chID := fmt.Sprintf("change_md_pg_a_%d", i)
		resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", devA.Token, chID, map[string]any{
			"changes": []any{v2Envelope(devA.WorkspaceID, devA.DeviceID, devA.DeviceID, chID, fmt.Sprintf("mut_md_pg_a_%d", i), baseRev)},
		})
		resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("push A %d status = %d", i, resp.StatusCode)
		}
	}

	// Device B pushes 1 delta (seq 4) and checkpoints at rev 1. Because seq 1..3
	// remain uncovered, seq 4 must NOT be deleted ahead of compactedBeforeSequence.
	respB := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", devB.Token, "change_md_pg_b_0", map[string]any{
		"changes": []any{v2Envelope(devB.WorkspaceID, devB.DeviceID, devB.DeviceID, "change_md_pg_b_0", "mut_md_pg_b_0", "0")},
	})
	respB.Body.Close()
	if respB.StatusCode != http.StatusOK {
		t.Fatalf("push B status = %d", respB.StatusCode)
	}
	cpResp := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", devB.Token, "", map[string]any{
		"workspaceId": devB.WorkspaceID, "targetDeviceId": devB.DeviceID,
		"revision": "1", "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	})
	var cpBody struct {
		CompactedBeforeSequence string `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, cpResp, &cpBody)
	if cpBody.CompactedBeforeSequence != "0" {
		t.Fatalf("compactedBeforeSequence = %q, want 0 while seq 1..3 remain", cpBody.CompactedBeforeSequence)
	}

	// Paginated pull from after="" with limit=2 must complete without mid-stream 410
	// and MUST still deliver devB's seq 4 delta (no silent missed deltas).
	page1 := get(t, server.URL+"/v2/sync/pull?after=&limit=2", devA.Token)
	var p1 struct {
		Changes                 []v2ChangeDTO `json:"changes"`
		NextCursor              string        `json:"nextCursor"`
		HasMore                 bool          `json:"hasMore"`
		CompactedBeforeSequence string        `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, page1, &p1)
	if len(p1.Changes) != 2 || !p1.HasMore || p1.CompactedBeforeSequence != "0" {
		t.Fatalf("unexpected page1: %+v", p1)
	}

	page2 := get(t, server.URL+"/v2/sync/pull?after="+p1.NextCursor+"&limit=2", devA.Token)
	if page2.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(page2.Body)
		page2.Body.Close()
		t.Fatalf("page2 status = %d body=%s, want 200", page2.StatusCode, body)
	}
	var p2 struct {
		Changes    []v2ChangeDTO `json:"changes"`
		NextCursor string        `json:"nextCursor"`
		HasMore    bool          `json:"hasMore"`
	}
	decodeResponse(t, page2, &p2)
	if len(p2.Changes) != 2 || p2.Changes[0].EntityID != devA.DeviceID || p2.Changes[0].Revision != "3" ||
		p2.Changes[1].EntityID != devB.DeviceID || p2.Changes[1].Revision != "1" || p2.HasMore {
		t.Fatalf("unexpected page2: %+v", p2)
	}

	// Now Device A checkpoints rev 2 (deletes seq 1..2; seq 3..4 remain) -> compactedBeforeSequence advances to 2.
	cpRespA := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", devA.Token, "", map[string]any{
		"workspaceId": devA.WorkspaceID, "targetDeviceId": devA.DeviceID,
		"revision": "2", "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	})
	var cpABody struct {
		CompactedBeforeSequence string `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, cpRespA, &cpABody)
	if cpABody.CompactedBeforeSequence != "2" {
		t.Fatalf("after A checkpoint rev 2, compactedBeforeSequence = %q, want 2", cpABody.CompactedBeforeSequence)
	}

	// Once Device A checkpoints rev 3, both seq 3 and already-checkpointed seq 4 are covered -> compactedBeforeSequence advances to 4.
	cpRespA3 := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", devA.Token, "", map[string]any{
		"workspaceId": devA.WorkspaceID, "targetDeviceId": devA.DeviceID,
		"revision": "3", "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	})
	var cpA3Body struct {
		CompactedBeforeSequence string `json:"compactedBeforeSequence"`
	}
	decodeResponse(t, cpRespA3, &cpA3Body)
	if cpA3Body.CompactedBeforeSequence != "4" {
		t.Fatalf("after A checkpoint rev 3, compactedBeforeSequence = %q, want 4", cpA3Body.CompactedBeforeSequence)
	}
}

func TestV2PutCheckpointEnforcesDeviceOwnership(t *testing.T) {
	server := newTestServer(t, 1<<20)
	devA := enrollV2Device(t, server.URL, true)
	devB := enrollV2Device(t, server.URL, false)

	pushResp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", devA.Token, "change_own_1", map[string]any{
		"changes": []any{v2Envelope(devA.WorkspaceID, devA.DeviceID, devA.DeviceID, "change_own_1", "mut_own_1", "0")},
	})
	pushResp.Body.Close()
	if pushResp.StatusCode != http.StatusOK {
		t.Fatalf("push status = %d", pushResp.StatusCode)
	}

	// Device B must NOT be allowed to checkpoint Device A's stream.
	crossResp := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", devB.Token, "", map[string]any{
		"workspaceId": devA.WorkspaceID, "targetDeviceId": devA.DeviceID,
		"revision": "1", "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	})
	defer crossResp.Body.Close()
	if crossResp.StatusCode != http.StatusForbidden {
		body, _ := io.ReadAll(crossResp.Body)
		t.Fatalf("cross-device checkpoint status = %d body=%s, want 403", crossResp.StatusCode, body)
	}
}

func TestRealtimeRejectsRevokedDeviceTicketEvenIfTicketNotEvicted(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "realtime-revoked.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = repo.Close() })
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	apiServer := New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger)
	server := httptest.NewServer(apiServer)
	t.Cleanup(server.Close)

	dev := enrollV2Device(t, server.URL, true)
	ticket := createTicket(t, server.URL, dev.Token)

	// Revoke directly in the store without evicting in-memory tickets so the
	// realtime handler must reach the s.store.IsDeviceActive check after consume.
	if err := repo.RevokeDeviceForWorkspace(t.Context(), dev.WorkspaceID, dev.DeviceID); err != nil {
		t.Fatalf("RevokeDeviceForWorkspace: %v", err)
	}

	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	_, wsResp, err := websocket.Dial(ctx, realtimeURL(server.URL, ticket), nil)
	if err == nil {
		t.Fatal("revoked device ticket unexpectedly connected")
	}
	if wsResp == nil || wsResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("revoked realtime dial resp=%v err=%v", wsResp, err)
	}
	wsResp.Body.Close()
}

func TestV2PullExplicitEpochZeroCursorReturns410AfterCompaction(t *testing.T) {
	server := newTestServer(t, 1<<20)
	devA := enrollV2Device(t, server.URL, true)
	devB := enrollV2Device(t, server.URL, false)

	// Push 2 deltas and checkpoint rev 1 so compactedBeforeSequence = 1.
	for i := range 2 {
		baseRev := fmt.Sprintf("%d", i)
		chID := fmt.Sprintf("change_ez_http_%d", i)
		resp := bearerJSON(t, http.MethodPost, server.URL+"/v2/sync/push", devA.Token, chID, map[string]any{
			"changes": []any{v2Envelope(devA.WorkspaceID, devA.DeviceID, devA.DeviceID, chID, fmt.Sprintf("mut_ez_http_%d", i), baseRev)},
		})
		resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("push %d status = %d", i, resp.StatusCode)
		}
	}
	putResp := bearerJSON(t, http.MethodPut, server.URL+"/v2/sync/checkpoint", devA.Token, "", map[string]any{
		"workspaceId": devA.WorkspaceID, "targetDeviceId": devA.DeviceID,
		"revision": "1", "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	})
	putResp.Body.Close()
	if putResp.StatusCode != http.StatusOK {
		t.Fatalf("put checkpoint status = %d", putResp.StatusCode)
	}

	// Pulling with enrolled cursor (<epoch>.0) MUST return 410 cursor_reset.
	staleZero := get(t, server.URL+"/v2/sync/pull?after="+devB.Cursor, devB.Token)
	defer staleZero.Body.Close()
	if staleZero.StatusCode != http.StatusGone {
		body, _ := io.ReadAll(staleZero.Body)
		t.Fatalf("pull with explicit epoch.0 status = %d body=%s, want 410", staleZero.StatusCode, body)
	}
}

func TestRealtimeWebsocketSurvivesHTTPServerReadAndWriteTimeouts(t *testing.T) {
	repo, err := sqlite.Open(t.Context(), filepath.Join(t.TempDir(), "realtime-timeouts.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = repo.Close() })
	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	handler := New(config.Config{
		Username: testUsername, Password: testPassword, MaxBodyBytes: 1 << 20, MaxBatch: 250,
	}, repo, logger)

	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	httpServer := &http.Server{
		Handler:      handler,
		ReadTimeout:  100 * time.Millisecond,
		WriteTimeout: 100 * time.Millisecond,
	}
	go func() { _ = httpServer.Serve(listener) }()
	t.Cleanup(func() {
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		_ = httpServer.Shutdown(shutdownCtx)
	})

	baseURL := "http://" + listener.Addr().String()
	dev := enrollV2Device(t, baseURL, true)
	conn := dialRealtime(t, baseURL, dev.Token)

	// Wait longer than ReadTimeout/WriteTimeout (100ms) to prove deadlines were cleared before Hijack.
	time.Sleep(250 * time.Millisecond)

	change := v2Envelope(dev.WorkspaceID, dev.DeviceID, dev.DeviceID, "change_after_timeout", "mut_after_timeout", "0")
	resp := bearerJSON(t, http.MethodPost, baseURL+"/v2/sync/push", dev.Token, "change_after_timeout", map[string]any{"changes": []any{change}})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("push after timeout status = %d", resp.StatusCode)
	}

	readCtx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	var frame realtimeFrame
	if err := wsjson.Read(readCtx, conn, &frame); err != nil {
		t.Fatalf("websocket died before delivering frame past HTTP ReadTimeout/WriteTimeout: %v", err)
	}
	if frame.Type != "change" || frame.Change.ChangeID != "change_after_timeout" {
		t.Fatalf("unexpected frame: %+v", frame)
	}
}

type v2EnrolledDevice struct {
	WorkspaceID string `json:"workspaceId"`
	DeviceID    string `json:"deviceId"`
	Token       string `json:"token"`
	Cursor      string `json:"cursor"`
}

func enrollV2Device(t *testing.T, serverURL string, first bool) v2EnrolledDevice {
	t.Helper()
	publicKey, fingerprint := publicIdentity(t, elliptic.P256())
	body := map[string]any{
		"deviceKeyFingerprint": fingerprint,
		"publicKeyAlgorithm":   "ECDH-P256-SPKI",
		"publicKey":            publicKey,
		"encryptedName":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"encryptedIcon":        map[string]string{"nonce": testNonce, "ciphertext": testCiphertext},
		"capabilities":         []string{"tabs"},
	}
	if first {
		body["recoveryEnvelope"] = map[string]any{"cryptoVersion": 1, "nonce": testNonce, "ciphertext": testCiphertext}
	}
	response := basicJSON(t, serverURL+"/v1/devices", body)
	if response.StatusCode != http.StatusCreated {
		payload, _ := io.ReadAll(response.Body)
		response.Body.Close()
		t.Fatalf("enroll status=%d body=%s", response.StatusCode, payload)
	}
	var result v2EnrolledDevice
	decodeResponse(t, response, &result)
	return result
}

func v2Envelope(workspaceID, writerID, targetID, changeID, mutationID, baseRevision string) map[string]any {
	return map[string]any{
		"changeId": changeID, "mutationId": mutationID, "workspaceId": workspaceID,
		"deviceId": writerID, "entity": "tabs", "entityId": targetID, "operation": "delta",
		"baseRevision": baseRevision, "schemaVersion": 2, "cryptoVersion": 1, "keyVersion": 1,
		"nonce": testNonce, "ciphertext": testCiphertext,
	}
}

func dialRealtime(t *testing.T, serverURL, token string) *websocket.Conn {
	t.Helper()
	return dialTicket(t, serverURL, createTicket(t, serverURL, token))
}

func createTicket(t *testing.T, serverURL, token string) string {
	t.Helper()
	response := bearerJSON(t, http.MethodPost, serverURL+"/v2/realtime/tickets", token, "", map[string]any{})
	if response.StatusCode != http.StatusCreated {
		body, _ := io.ReadAll(response.Body)
		response.Body.Close()
		t.Fatalf("ticket status=%d body=%s", response.StatusCode, body)
	}
	var value struct {
		Ticket string `json:"ticket"`
	}
	decodeResponse(t, response, &value)
	return value.Ticket
}

func dialTicket(t *testing.T, serverURL, ticket string) *websocket.Conn {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	conn, response, err := websocket.Dial(ctx, realtimeURL(serverURL, ticket), nil)
	if err != nil {
		if response != nil {
			payload, _ := io.ReadAll(response.Body)
			response.Body.Close()
			t.Fatalf("dial status=%d body=%s error=%v", response.StatusCode, payload, err)
		}
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.CloseNow() })
	return conn
}

func realtimeURL(serverURL, ticket string) string {
	return "ws" + strings.TrimPrefix(serverURL, "http") + "/v2/realtime?ticket=" + ticket
}
