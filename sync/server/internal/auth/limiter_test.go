package auth

import (
	"fmt"
	"testing"
	"time"
)

func TestAttemptLimiterBlocksAfterFiveFailuresAndRecovers(t *testing.T) {
	limiter := NewAttemptLimiter()
	now := time.Date(2026, 9, 2, 10, 0, 0, 0, time.UTC)
	limiter.now = func() time.Time { return now }
	for range 4 {
		limiter.Failure("client-a")
		if allowed, _ := limiter.Allow("client-a"); !allowed {
			t.Fatal("client blocked before fifth failure")
		}
	}
	limiter.Failure("client-a")
	if allowed, retry := limiter.Allow("client-a"); allowed || retry != time.Minute {
		t.Fatalf("blocked = %v retry = %v", !allowed, retry)
	}
	if allowed, _ := limiter.Allow("client-b"); !allowed {
		t.Fatal("independent client was blocked")
	}
	now = now.Add(time.Minute)
	if allowed, _ := limiter.Allow("client-a"); !allowed {
		t.Fatal("client did not recover after block period")
	}
}

func TestAttemptLimiterSuccessClearsFailures(t *testing.T) {
	limiter := NewAttemptLimiter()
	for range 4 {
		limiter.Failure("client")
	}
	limiter.Success("client")
	for range 4 {
		limiter.Failure("client")
	}
	if allowed, _ := limiter.Allow("client"); !allowed {
		t.Fatal("success did not clear prior failures")
	}
}

func TestAttemptLimiterPrunePreservesActiveBlocks(t *testing.T) {
	limiter := NewAttemptLimiter()
	now := time.Date(2026, 9, 2, 10, 0, 0, 0, time.UTC)
	limiter.now = func() time.Time { return now }

	for range maxBasicFailures {
		limiter.Failure("attacker")
	}
	if allowed, _ := limiter.Allow("attacker"); allowed {
		t.Fatal("attacker should be blocked before flood")
	}

	for i := range maxLimiterKeys + 20 {
		limiter.Failure(fmt.Sprintf("noise-%d", i))
	}

	if allowed, retry := limiter.Allow("attacker"); allowed || retry != basicBlockPeriod {
		t.Fatalf("attacker block evicted by prune: allowed=%v retry=%v", allowed, retry)
	}
}

func TestRateLimiterEnforcesBurstAndRefills(t *testing.T) {
	limiter := NewRateLimiter(3, 2*time.Second)
	now := time.Date(2026, 9, 2, 10, 0, 0, 0, time.UTC)
	limiter.now = func() time.Time { return now }

	for i := range 3 {
		if allowed, _ := limiter.Allow("k1"); !allowed {
			t.Fatalf("request %d unexpectedly limited", i)
		}
	}
	if allowed, retry := limiter.Allow("k1"); allowed || retry < time.Second {
		t.Fatalf("expected rate limit, got allowed=%v retry=%v", allowed, retry)
	}
	if allowed, _ := limiter.Allow("k2"); !allowed {
		t.Fatal("independent key was limited")
	}
	now = now.Add(2 * time.Second)
	if allowed, _ := limiter.Allow("k1"); !allowed {
		t.Fatal("bucket did not refill after interval")
	}
}

func TestRateLimiterBoundsUnderHighCardinality(t *testing.T) {
	rl := NewRateLimiter(10, time.Second)
	now := time.Date(2026, 12, 2, 10, 0, 0, 0, time.UTC)
	rl.now = func() time.Time { return now }

	for i := range 20000 {
		if allowed, _ := rl.Allow(fmt.Sprintf("ip-%d", i)); !allowed {
			t.Fatalf("unexpectedly denied fresh key %d", i)
		}
	}
	if len(rl.buckets) > maxLimiterKeys {
		t.Fatalf("RateLimiter buckets grew to %d > maxLimiterKeys %d", len(rl.buckets), maxLimiterKeys)
	}

	al := NewAttemptLimiter()
	al.now = func() time.Time { return now }
	for i := range 20000 {
		al.Failure(fmt.Sprintf("ip-%d", i))
	}
	if len(al.entries) > maxLimiterKeys {
		t.Fatalf("AttemptLimiter entries grew to %d > maxLimiterKeys %d", len(al.entries), maxLimiterKeys)
	}
}

func TestAttemptLimiterBlocksNewAttackerWhenSaturatedWithActiveBlocks(t *testing.T) {
	al := NewAttemptLimiter()
	now := time.Date(2026, 12, 2, 10, 0, 0, 0, time.UTC)
	al.now = func() time.Time { return now }

	for i := range maxLimiterKeys {
		key := fmt.Sprintf("blocked-%d", i)
		for range maxBasicFailures {
			al.Failure(key)
		}
		now = now.Add(time.Millisecond)
	}

	for range maxBasicFailures {
		al.Failure("real-attacker")
	}
	if allowed, retry := al.Allow("real-attacker"); allowed || retry != basicBlockPeriod {
		t.Fatalf("attacker not blocked under active-block saturation: allowed=%v retry=%v", allowed, retry)
	}
	if len(al.entries) > maxLimiterKeys {
		t.Fatalf("AttemptLimiter entries grew to %d > maxLimiterKeys %d", len(al.entries), maxLimiterKeys)
	}
}
