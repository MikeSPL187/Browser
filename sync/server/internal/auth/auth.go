package auth

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"strings"
)

const tokenPrefix = "cst1_"

type Authenticator struct {
	usernameHash [sha256.Size]byte
	passwordHash [sha256.Size]byte
	tokenKeys    [][sha256.Size]byte
}

func New(username, password string, peppers [][]byte) *Authenticator {
	usernameHash := sha256.Sum256([]byte(username))
	passwordHash := sha256.Sum256([]byte(password))
	keys := make([][sha256.Size]byte, 0, len(peppers))
	for _, pepper := range peppers {
		if len(pepper) == 0 {
			continue
		}
		keys = append(keys, deriveTokenKey(pepper))
	}
	if len(keys) == 0 {
		ephemeral := make([]byte, 32)
		_, _ = rand.Read(ephemeral)
		keys = append(keys, deriveTokenKey(ephemeral))
	}
	return &Authenticator{
		usernameHash: usernameHash,
		passwordHash: passwordHash,
		tokenKeys:    keys,
	}
}

func deriveTokenKey(pepper []byte) [sha256.Size]byte {
	input := make([]byte, 0, len("candy-sync-token-hash-v2\x00")+len(pepper))
	input = append(input, "candy-sync-token-hash-v2\x00"...)
	input = append(input, pepper...)
	return sha256.Sum256(input)
}

func (a *Authenticator) CheckBasic(username, password string) bool {
	usernameHash := sha256.Sum256([]byte(username))
	passwordHash := sha256.Sum256([]byte(password))
	return subtle.ConstantTimeCompare(usernameHash[:], a.usernameHash[:]) == 1 &&
		subtle.ConstantTimeCompare(passwordHash[:], a.passwordHash[:]) == 1
}

func (a *Authenticator) NewToken() (token, selector string, hash []byte, err error) {
	selectorBytes := make([]byte, 12)
	secret := make([]byte, 32)
	if _, err = rand.Read(selectorBytes); err != nil {
		return "", "", nil, err
	}
	if _, err = rand.Read(secret); err != nil {
		return "", "", nil, err
	}
	selector = base64.RawURLEncoding.EncodeToString(selectorBytes)
	encodedSecret := base64.RawURLEncoding.EncodeToString(secret)
	token = tokenPrefix + selector + "." + encodedSecret
	return token, selector, a.HashTokenSecret(secret), nil
}

func (a *Authenticator) ParseToken(token string) (string, []byte, error) {
	if !strings.HasPrefix(token, tokenPrefix) {
		return "", nil, errors.New("invalid token prefix")
	}
	parts := strings.Split(strings.TrimPrefix(token, tokenPrefix), ".")
	if len(parts) != 2 || parts[0] == "" || parts[1] == "" {
		return "", nil, errors.New("invalid token format")
	}
	secret, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil || len(secret) != 32 {
		return "", nil, errors.New("invalid token secret")
	}
	if selector, err := base64.RawURLEncoding.DecodeString(parts[0]); err != nil || len(selector) != 12 {
		return "", nil, errors.New("invalid token selector")
	}
	return parts[0], secret, nil
}

func (a *Authenticator) ParseAndHashToken(token string) (string, []byte, error) {
	selector, secret, err := a.ParseToken(token)
	if err != nil {
		return "", nil, err
	}
	return selector, a.HashTokenSecret(secret), nil
}

func (a *Authenticator) VerifyToken(token string, expectedHash []byte) (string, bool) {
	selector, secret, err := a.ParseToken(token)
	if err != nil {
		return "", false
	}
	return selector, a.VerifyTokenSecret(secret, expectedHash)
}

func (a *Authenticator) VerifyTokenSecret(secret, expectedHash []byte) bool {
	if len(secret) != 32 || len(expectedHash) != sha256.Size {
		return false
	}
	matched := 0
	for i := range a.tokenKeys {
		mac := hmac.New(sha256.New, a.tokenKeys[i][:])
		_, _ = mac.Write(secret)
		candidate := mac.Sum(nil)
		matched |= subtle.ConstantTimeCompare(candidate, expectedHash)
	}
	return matched == 1
}

func (a *Authenticator) HashTokenSecret(secret []byte) []byte {
	mac := hmac.New(sha256.New, a.tokenKeys[0][:])
	_, _ = mac.Write(secret)
	return mac.Sum(nil)
}

func EqualTokenHash(left, right []byte) bool {
	return hmac.Equal(left, right)
}
