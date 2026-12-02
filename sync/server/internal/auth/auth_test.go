package auth

import (
	"bytes"
	"testing"
)

func TestBasicAuthentication(t *testing.T) {
	pepper := bytes.Repeat([]byte{0x11}, 32)
	authenticator := New("candy", "correct horse battery staple", [][]byte{pepper})
	if !authenticator.CheckBasic("candy", "correct horse battery staple") {
		t.Fatal("valid credentials rejected")
	}
	if authenticator.CheckBasic("candy", "wrong horse battery staple") {
		t.Fatal("invalid credentials accepted")
	}
}

func TestDeviceTokenRoundTrip(t *testing.T) {
	pepper := bytes.Repeat([]byte{0x22}, 32)
	authenticator := New("candy", "correct horse battery staple", [][]byte{pepper})
	token, selector, wantHash, err := authenticator.NewToken()
	if err != nil {
		t.Fatal(err)
	}
	gotSelector, gotHash, err := authenticator.ParseAndHashToken(token)
	if err != nil {
		t.Fatal(err)
	}
	if gotSelector != selector || !EqualTokenHash(gotHash, wantHash) {
		t.Fatal("token did not round trip")
	}
	verifiedSelector, ok := authenticator.VerifyToken(token, wantHash)
	if !ok || verifiedSelector != selector {
		t.Fatal("VerifyToken rejected valid token")
	}
	if token == selector {
		t.Fatal("token secret missing")
	}
}

func TestPasswordChangePreservesTokenVerificationWithSamePepper(t *testing.T) {
	pepper := bytes.Repeat([]byte{0x33}, 32)
	oldAuth := New("candy", "correct horse battery staple", [][]byte{pepper})
	token, selector, storedHash, err := oldAuth.NewToken()
	if err != nil {
		t.Fatal(err)
	}
	newAuth := New("candy", "different horse battery staple", [][]byte{pepper})
	gotSelector, ok := newAuth.VerifyToken(token, storedHash)
	if !ok || gotSelector != selector {
		t.Fatal("password change with same pepper must preserve existing device tokens")
	}
}

func TestPepperKeyRingRotation(t *testing.T) {
	oldPepper := bytes.Repeat([]byte{0x44}, 32)
	newPepper := bytes.Repeat([]byte{0x55}, 32)
	oldAuth := New("candy", "correct horse battery staple", [][]byte{oldPepper})
	oldToken, _, oldHash, err := oldAuth.NewToken()
	if err != nil {
		t.Fatal(err)
	}

	rotated := New("candy", "correct horse battery staple", [][]byte{newPepper, oldPepper})
	if _, ok := rotated.VerifyToken(oldToken, oldHash); !ok {
		t.Fatal("rotated key ring must verify token from fallback pepper")
	}
	newToken, _, newHash, err := rotated.NewToken()
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := oldAuth.VerifyToken(newToken, newHash); ok {
		t.Fatal("new token unexpectedly verified under old pepper")
	}
	strict := New("candy", "correct horse battery staple", [][]byte{newPepper})
	if _, ok := strict.VerifyToken(oldToken, oldHash); ok {
		t.Fatal("token verified after old pepper removed")
	}
}
