package auth

import (
	"math"
	"sync"
	"time"
)

const (
	maxBasicFailures = 5
	basicBlockPeriod = time.Minute
	maxLimiterKeys   = 4096
)

type attemptState struct {
	failures     int
	blockedUntil time.Time
	updatedAt    time.Time
}

// AttemptLimiter bounds online password guessing without storing credentials.
// It deliberately keys on the transport peer rather than trusting forwarded headers.
type AttemptLimiter struct {
	mu      sync.Mutex
	entries map[string]attemptState
	now     func() time.Time
}

func NewAttemptLimiter() *AttemptLimiter {
	return &AttemptLimiter{entries: make(map[string]attemptState), now: time.Now}
}

func (l *AttemptLimiter) Allow(key string) (bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	state, ok := l.entries[key]
	if !ok || !now.Before(state.blockedUntil) {
		if ok && !state.blockedUntil.IsZero() {
			delete(l.entries, key)
		}
		return true, 0
	}
	return false, state.blockedUntil.Sub(now)
}

func (l *AttemptLimiter) Failure(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	state := l.entries[key]
	if !state.blockedUntil.IsZero() && !now.Before(state.blockedUntil) {
		state = attemptState{}
	}
	state.failures++
	state.updatedAt = now
	if state.failures >= maxBasicFailures {
		state.blockedUntil = now.Add(basicBlockPeriod)
	}
	l.entries[key] = state
	if len(l.entries) > maxLimiterKeys {
		l.prune(now, key)
	}
}

func (l *AttemptLimiter) Success(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.entries, key)
}

func (l *AttemptLimiter) prune(now time.Time, protectedKey string) {
	for key, state := range l.entries {
		if key == protectedKey {
			continue
		}
		if !now.Before(state.blockedUntil) && now.Sub(state.updatedAt) >= basicBlockPeriod {
			delete(l.entries, key)
		}
	}
	if len(l.entries) <= maxLimiterKeys {
		return
	}
	for key, state := range l.entries {
		if key == protectedKey || now.Before(state.blockedUntil) {
			continue
		}
		delete(l.entries, key)
		if len(l.entries) <= maxLimiterKeys/2 {
			return
		}
	}
	for len(l.entries) > maxLimiterKeys {
		var victimKey string
		var victimState attemptState
		hasVictim := false
		for key, state := range l.entries {
			if key == protectedKey {
				continue
			}
			if !hasVictim ||
				state.blockedUntil.Before(victimState.blockedUntil) ||
				(state.blockedUntil.Equal(victimState.blockedUntil) && state.updatedAt.Before(victimState.updatedAt)) {
				victimKey = key
				victimState = state
				hasVictim = true
			}
		}
		if !hasVictim {
			return
		}
		delete(l.entries, victimKey)
	}
}

type tokenBucket struct {
	tokens     float64
	lastRefill time.Time
}

// RateLimiter bounds sustained request rates per key with bounded memory.
type RateLimiter struct {
	mu              sync.Mutex
	buckets         map[string]tokenBucket
	burst           float64
	refillPerSecond float64
	now             func() time.Time
}

func NewRateLimiter(burst int, refillInterval time.Duration) *RateLimiter {
	if burst < 1 {
		burst = 1
	}
	if refillInterval <= 0 {
		refillInterval = time.Second
	}
	return &RateLimiter{
		buckets:         make(map[string]tokenBucket),
		burst:           float64(burst),
		refillPerSecond: 1.0 / refillInterval.Seconds(),
		now:             time.Now,
	}
}

func (r *RateLimiter) Allow(key string) (bool, time.Duration) {
	r.mu.Lock()
	defer r.mu.Unlock()
	now := r.now()
	bucket, ok := r.buckets[key]
	if !ok {
		bucket = tokenBucket{tokens: r.burst, lastRefill: now}
	} else {
		elapsed := now.Sub(bucket.lastRefill)
		if elapsed > 0 {
			bucket.tokens = min(r.burst, bucket.tokens+elapsed.Seconds()*r.refillPerSecond)
			bucket.lastRefill = now
		}
	}
	if bucket.tokens >= 1.0 {
		bucket.tokens -= 1.0
		r.buckets[key] = bucket
		if len(r.buckets) > maxLimiterKeys {
			r.prune(now)
		}
		return true, 0
	}
	r.buckets[key] = bucket
	needed := 1.0 - bucket.tokens
	retry := time.Duration(math.Ceil((needed / r.refillPerSecond) * float64(time.Second)))
	if retry < time.Second {
		retry = time.Second
	}
	return false, retry
}

func (r *RateLimiter) prune(now time.Time) {
	staleAge := time.Duration(math.Ceil(r.burst/r.refillPerSecond)) * time.Second
	if staleAge < time.Minute {
		staleAge = time.Minute
	}
	for key, bucket := range r.buckets {
		if now.Sub(bucket.lastRefill) >= staleAge {
			delete(r.buckets, key)
		}
	}
	if len(r.buckets) <= maxLimiterKeys {
		return
	}
	for key := range r.buckets {
		delete(r.buckets, key)
		if len(r.buckets) <= maxLimiterKeys/2 {
			return
		}
	}
}
