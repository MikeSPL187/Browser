package config

import (
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

const (
	defaultListenAddress = ":8080"
	defaultDatabasePath  = "/data/candy-sync.sqlite3"
	defaultMaxBodyBytes  = int64(1 << 20)
	defaultMaxBatch      = 250
)

type Config struct {
	Username       string
	Password       string
	ListenAddress  string
	DatabasePath   string
	PublicURL      *url.URL
	AllowHTTP      bool
	LogLevel       string
	TokenTTL       time.Duration
	MaxBodyBytes   int64
	MaxBatch       int
	ClientIPHeader string
	TrustedProxies []netip.Prefix
	TokenPeppers   [][]byte
}

func Load() (Config, error) {
	return load(os.LookupEnv)
}

func load(lookup func(string) (string, bool)) (Config, error) {
	if _, ok := lookup("CANDY_SYNC_PASSPHRASE"); ok {
		return Config{}, errors.New("CANDY_SYNC_PASSPHRASE must not be configured on the server: the E2EE passphrase belongs only on client devices")
	}

	username, _ := lookup("CANDY_SYNC_USERNAME")
	password, _ := lookup("CANDY_SYNC_PASSWORD")
	if err := validateCredential("CANDY_SYNC_USERNAME", username, 1); err != nil {
		return Config{}, err
	}
	if strings.TrimSpace(username) != username || strings.Contains(username, ":") {
		return Config{}, errors.New("CANDY_SYNC_USERNAME must not start or end with whitespace or contain ':'")
	}
	if err := validateCredential("CANDY_SYNC_PASSWORD", password, 16); err != nil {
		return Config{}, err
	}

	cfg := Config{
		Username:       username,
		Password:       password,
		ListenAddress:  valueOrDefault(lookup, "CANDY_SYNC_LISTEN_ADDR", defaultListenAddress),
		DatabasePath:   valueOrDefault(lookup, "CANDY_SYNC_DB_PATH", defaultDatabasePath),
		LogLevel:       valueOrDefault(lookup, "CANDY_SYNC_LOG_LEVEL", "info"),
		MaxBodyBytes:   defaultMaxBodyBytes,
		MaxBatch:       defaultMaxBatch,
		ClientIPHeader: valueOrDefault(lookup, "CANDY_SYNC_CLIENT_IP_HEADER", ""),
	}
	if raw, ok := lookup("CANDY_SYNC_ALLOW_HTTP"); ok && raw != "" {
		switch raw {
		case "true":
			cfg.AllowHTTP = true
		case "false":
		default:
			return Config{}, errors.New("CANDY_SYNC_ALLOW_HTTP must be true or false")
		}
	}

	if strings.TrimSpace(cfg.ListenAddress) == "" {
		return Config{}, errors.New("CANDY_SYNC_LISTEN_ADDR must not be empty")
	}
	if strings.TrimSpace(cfg.DatabasePath) == "" {
		return Config{}, errors.New("CANDY_SYNC_DB_PATH must not be empty")
	}
	if cfg.LogLevel != "debug" && cfg.LogLevel != "info" && cfg.LogLevel != "warn" && cfg.LogLevel != "error" {
		return Config{}, fmt.Errorf("CANDY_SYNC_LOG_LEVEL must be one of debug, info, warn, error")
	}
	if cfg.ClientIPHeader != "" && cfg.ClientIPHeader != "X-Forwarded-For" && cfg.ClientIPHeader != "X-Real-IP" {
		return Config{}, errors.New("CANDY_SYNC_CLIENT_IP_HEADER must be empty, X-Forwarded-For, or X-Real-IP")
	}
	if raw, ok := lookup("CANDY_SYNC_TRUSTED_PROXIES"); ok && strings.TrimSpace(raw) != "" {
		for _, item := range strings.Split(raw, ",") {
			trimmed := strings.TrimSpace(item)
			if trimmed == "" {
				continue
			}
			prefix, err := parseTrustedProxy(trimmed)
			if err != nil {
				return Config{}, fmt.Errorf("CANDY_SYNC_TRUSTED_PROXIES contains invalid IP or CIDR %q: %w", trimmed, err)
			}
			cfg.TrustedProxies = append(cfg.TrustedProxies, prefix)
		}
	}
	if cfg.ClientIPHeader != "" && len(cfg.TrustedProxies) == 0 {
		return Config{}, errors.New("CANDY_SYNC_CLIENT_IP_HEADER requires non-empty CANDY_SYNC_TRUSTED_PROXIES")
	}

	singlePepper, hasSinglePepper := lookup("CANDY_SYNC_TOKEN_PEPPER")
	multiPeppers, hasMultiPeppers := lookup("CANDY_SYNC_TOKEN_PEPPERS")
	if hasSinglePepper && strings.TrimSpace(singlePepper) != "" && hasMultiPeppers && strings.TrimSpace(multiPeppers) != "" {
		return Config{}, errors.New("CANDY_SYNC_TOKEN_PEPPER and CANDY_SYNC_TOKEN_PEPPERS must not both be set")
	}
	if hasSinglePepper && strings.TrimSpace(singlePepper) != "" {
		pepper, err := parseTokenPepper(strings.TrimSpace(singlePepper))
		if err != nil {
			return Config{}, fmt.Errorf("CANDY_SYNC_TOKEN_PEPPER: %w", err)
		}
		cfg.TokenPeppers = append(cfg.TokenPeppers, pepper)
	}
	if hasMultiPeppers && strings.TrimSpace(multiPeppers) != "" {
		for _, item := range strings.Split(multiPeppers, ",") {
			trimmed := strings.TrimSpace(item)
			if trimmed == "" {
				return Config{}, errors.New("CANDY_SYNC_TOKEN_PEPPERS must not contain empty entries")
			}
			pepper, err := parseTokenPepper(trimmed)
			if err != nil {
				return Config{}, fmt.Errorf("CANDY_SYNC_TOKEN_PEPPERS: %w", err)
			}
			cfg.TokenPeppers = append(cfg.TokenPeppers, pepper)
		}
	}

	if raw, ok := lookup("CANDY_SYNC_PUBLIC_URL"); ok && raw != "" {
		parsed, err := url.Parse(raw)
		if err != nil || parsed.Host == "" || parsed.User != nil || parsed.RawQuery != "" || parsed.Fragment != "" {
			return Config{}, errors.New("CANDY_SYNC_PUBLIC_URL must be an absolute URL without credentials, query, or fragment")
		}
		allowedHTTP := parsed.Scheme == "http" && (isLocalHost(parsed.Hostname()) || cfg.AllowHTTP)
		if parsed.Scheme != "https" && !allowedHTTP {
			return Config{}, errors.New("CANDY_SYNC_PUBLIC_URL must use HTTPS; remote HTTP requires CANDY_SYNC_ALLOW_HTTP=true")
		}
		cfg.PublicURL = parsed
	}

	if raw, ok := lookup("CANDY_SYNC_TOKEN_TTL"); ok && raw != "" {
		ttl, err := time.ParseDuration(raw)
		if err != nil || ttl < 0 {
			return Config{}, errors.New("CANDY_SYNC_TOKEN_TTL must be zero or a positive Go duration")
		}
		cfg.TokenTTL = ttl
	}
	if raw, ok := lookup("CANDY_SYNC_MAX_BODY_BYTES"); ok && raw != "" {
		value, err := strconv.ParseInt(raw, 10, 64)
		if err != nil || value < 1024 || value > 16<<20 {
			return Config{}, errors.New("CANDY_SYNC_MAX_BODY_BYTES must be between 1024 and 16777216")
		}
		cfg.MaxBodyBytes = value
	}
	if raw, ok := lookup("CANDY_SYNC_MAX_BATCH"); ok && raw != "" {
		value, err := strconv.Atoi(raw)
		if err != nil || value < 1 || value > 250 {
			return Config{}, errors.New("CANDY_SYNC_MAX_BATCH must be between 1 and 250")
		}
		cfg.MaxBatch = value
	}

	return cfg, nil
}

func validateCredential(name, value string, minimum int) error {
	if len(value) < minimum || len(value) > 1024 {
		return fmt.Errorf("%s must contain between %d and 1024 bytes", name, minimum)
	}
	if strings.ContainsAny(value, "\r\n\x00") {
		return fmt.Errorf("%s must not contain control delimiters", name)
	}
	return nil
}

func valueOrDefault(lookup func(string) (string, bool), name, fallback string) string {
	if value, ok := lookup(name); ok {
		return value
	}
	return fallback
}

func isLocalHost(host string) bool {
	return host == "localhost" || host == "127.0.0.1" || host == "::1"
}

func parseTrustedProxy(raw string) (netip.Prefix, error) {
	if strings.Contains(raw, "/") {
		prefix, err := netip.ParsePrefix(raw)
		if err != nil || !prefix.IsValid() {
			return netip.Prefix{}, errors.New("invalid CIDR prefix")
		}
		addr := prefix.Addr().Unmap()
		if addr != prefix.Addr() {
			// Normalize IPv4-mapped IPv6 prefix lengths into pure IPv4 prefixes when valid.
			bits := prefix.Bits() - 96
			if bits < 0 || bits > 32 {
				return netip.Prefix{}, errors.New("invalid IPv4-mapped CIDR prefix")
			}
			return netip.PrefixFrom(addr, bits).Masked(), nil
		}
		return prefix.Masked(), nil
	}
	addr, err := netip.ParseAddr(raw)
	if err != nil || !addr.IsValid() {
		return netip.Prefix{}, errors.New("invalid IP address")
	}
	addr = addr.Unmap()
	return netip.PrefixFrom(addr, addr.BitLen()), nil
}

func parseTokenPepper(raw string) ([]byte, error) {
	if decoded, err := hex.DecodeString(raw); err == nil && len(decoded) >= 32 {
		return decoded, nil
	}
	if decoded, err := base64.RawURLEncoding.DecodeString(raw); err == nil && len(decoded) >= 32 {
		return decoded, nil
	}
	if decoded, err := base64.StdEncoding.DecodeString(raw); err == nil && len(decoded) >= 32 {
		return decoded, nil
	}
	return nil, errors.New("must be hex, base64url, or base64 encoding at least 32 bytes")
}
