package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestIsAuthInvalidError(t *testing.T) {
	auth := []string{
		"invalid auth key",
		"tsnet: authkey invalid",
		"auth key expired",
		"node key expired",
		"key revoked by admin",
		"unauthorized",
		"control: 401 Unauthorized",
		"403 forbidden",
		// Strong auth phrase wins even with a timeout mention.
		"invalid auth key (after timeout)",
	}
	for _, msg := range auth {
		if !isAuthInvalidError(errors.New(msg)) {
			t.Errorf("expected auth-invalid: %q", msg)
		}
	}
	transient := []string{
		"context deadline exceeded",
		"dial tcp 1.2.3.4:443: i/o timeout",
		"dial tcp: lookup controlplane.tailscale.com: no such host",
		"connection refused",
		"network is unreachable",
		"tls handshake timeout",
		// Unknown errors keep identity (destructive clear needs evidence).
		"some unexpected tsnet failure",
		// Weak marker + network marker = network.
		"unauthorized proxy: dial tcp timeout",
	}
	for _, msg := range transient {
		if isAuthInvalidError(errors.New(msg)) {
			t.Errorf("expected transient (keep identity): %q", msg)
		}
	}
	if isAuthInvalidError(nil) {
		t.Error("nil must not be auth-invalid")
	}
}

func TestSanitizeReason(t *testing.T) {
	got := sanitizeReason("failed with tskey-api-abc123_XYZ and Authorization BearerXYZ")
	if strings.Contains(got, "abc123") || strings.Contains(got, "BearerXYZ") {
		t.Errorf("credential leaked: %q", got)
	}
	long := sanitizeReason(strings.Repeat("错", 600))
	if len([]rune(long)) > 501 {
		t.Errorf("not truncated: %d runes", len([]rune(long)))
	}
}

func TestStatusWriterTransitionsAndAttemptCarryOver(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sub", "tailscale-status.json")

	w := newStatusWriter(path, "muse-phone")
	w.set("joining", "", nil)
	w.set("failed", "dial tcp timeout", nil)

	read := func() tunnelStatus {
		raw, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		var s tunnelStatus
		if err := json.Unmarshal(raw, &s); err != nil {
			t.Fatal(err)
		}
		return s
	}
	s := read()
	if s.State != "failed" || s.Attempt != 1 || s.Reason != "dial tcp timeout" ||
		s.LastRetryAt == "" || s.UpdatedAt == "" || s.Hostname != "muse-phone" {
		t.Errorf("unexpected status: %+v", s)
	}
	if fi, _ := os.Stat(path); fi.Mode().Perm() != 0o600 {
		t.Errorf("status file mode = %v, want 0600", fi.Mode().Perm())
	}

	// Restart after failure: attempt counter carries over.
	w2 := newStatusWriter(path, "muse-phone")
	w2.set("joining", "", nil)
	if s = read(); s.State != "joining" || s.Attempt != 2 {
		t.Errorf("attempt not carried over: %+v", s)
	}
	w2.set("joined", "", []string{"100.64.0.1"})
	if s = read(); s.State != "joined" || len(s.IPs) != 1 || s.Reason != "" {
		t.Errorf("joined status wrong: %+v", s)
	}

	// Restart after joined: fresh round starts at attempt 1.
	w3 := newStatusWriter(path, "muse-phone")
	w3.set("joining", "", nil)
	if s = read(); s.Attempt != 1 || s.IPs != nil {
		t.Errorf("fresh round wrong: %+v", s)
	}

	// no_key carries no attempt.
	w3.set("no_key", "未配置 auth key", nil)
	w4 := newStatusWriter(path, "muse-phone")
	w4.set("joining", "", nil)
	if s = read(); s.Attempt != 1 {
		t.Errorf("no_key round wrong: %+v", s)
	}
}

func TestResolveHostname(t *testing.T) {
	dir := t.TempDir()
	file := filepath.Join(dir, "tailscale-hostname")
	if err := os.WriteFile(file, []byte("muse-mi10pro\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if got := resolveHostname("", file); got != "muse-mi10pro" {
		t.Errorf("file hostname = %q, want muse-mi10pro", got)
	}
	if got := resolveHostname("Muse-MIX4", file); got != "muse-mix4" {
		t.Errorf("env hostname = %q, want muse-mix4 (env wins, lowercased)", got)
	}
	if got := resolveHostname("bad name!", file); got != "muse-mi10pro" {
		t.Errorf("invalid env must fall through to file, got %q", got)
	}
	if got := resolveHostname("", filepath.Join(dir, "missing")); got != "muse-phone" {
		t.Errorf("missing file = %q, want legacy default muse-phone", got)
	}
	if err := os.WriteFile(file, []byte("-leading-hyphen\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if got := resolveHostname("", file); got != "muse-phone" {
		t.Errorf("invalid file value = %q, want muse-phone", got)
	}
}

func TestActualHostname(t *testing.T) {
	if got := actualHostname("muse-mi10pro.tail1234.ts.net."); got != "muse-mi10pro" {
		t.Errorf("actual = %q, want muse-mi10pro", got)
	}
	if got := actualHostname("muse-phone-2.example."); got != "muse-phone-2" {
		t.Errorf("suffixed actual = %q, want muse-phone-2", got)
	}
	if got := actualHostname(""); got != "" {
		t.Errorf("empty DNSName = %q, want empty", got)
	}
}

func TestJoinedReportsActualHostname(t *testing.T) {
	path := filepath.Join(t.TempDir(), "tailscale-status.json")
	w := newStatusWriter(path, "muse-mi10pro")
	w.set("joining", "", nil)
	w.joined([]string{"100.64.0.2"}, "muse-mi10pro-2")
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var s tunnelStatus
	if err := json.Unmarshal(raw, &s); err != nil {
		t.Fatal(err)
	}
	if s.Hostname != "muse-mi10pro-2" || s.RequestedHostname != "muse-mi10pro" {
		t.Errorf("status must show actual name, keep requested: %+v", s)
	}
}
