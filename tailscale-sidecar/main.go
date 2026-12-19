// Muse Phone Agent — Tailscale (tsnet) sidecar.
//
// Reads an auth key from a root-only config file, joins the user's tailnet
// under a per-device hostname (env MUSE_TS_HOSTNAME, else the
// tailscale-hostname file service.sh seeds from the device model —
// e.g. muse-mi10pro / muse-mix4 — else "muse-phone"), and forwards HTTP
// on tailnet :8766 to the on-device MCP
// service at 127.0.0.1:8766, rewriting the Host header to 127.0.0.1:8766
// (the MCP service only accepts localhost Host values).
//
// If no auth key is configured the process exits 0 quietly so the module's
// restart loop can retry slowly instead of spinning.
//
// v4.7: every state transition (no_key/joining/joined/failed/restarting) is
// written to a status JSON file next to the auth key so the app's tunnel
// page can show state, failure reason and last retry time even while the
// tunnel itself is down. The status file never contains the auth key.
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"tailscale.com/tsnet"
)

func envOr(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

// hostnamePattern is one DNS label: lowercase letters/digits/hyphens, not
// starting or ending with a hyphen. Node names must be unique per device —
// two phones both asking for "muse-phone" is exactly the collision this
// guards against (the tailnet silently suffixes the later one with -2 and
// the name then depends on registration order).
var hostnamePattern = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`)

func validHostname(name string) bool {
	return hostnamePattern.MatchString(name)
}

// resolveHostname picks the requested tailnet node name: explicit env wins,
// then the per-device hostname file (seeded by service.sh from the device
// model, editable on-device), then the legacy default. Invalid values are
// ignored rather than passed to tsnet.
func resolveHostname(envValue, hostnameFile string) string {
	if v := strings.ToLower(strings.TrimSpace(envValue)); validHostname(v) {
		return v
	}
	if raw, err := os.ReadFile(hostnameFile); err == nil {
		if v := strings.ToLower(strings.TrimSpace(string(raw))); validHostname(v) {
			return v
		}
	}
	return "muse-phone"
}

// actualHostname extracts the short node name the tailnet actually assigned
// from Self.DNSName ("muse-mi10pro.<suffix>."). Empty when unknown, so the
// caller can keep showing the requested name instead of a blank.
func actualHostname(dnsName string) string {
	name := strings.TrimSuffix(strings.TrimSpace(dnsName), ".")
	if i := strings.Index(name, "."); i >= 0 {
		name = name[:i]
	}
	if validHostname(name) {
		return name
	}
	return ""
}

// tunnelStatus is the on-disk status the app reads via su. Times are RFC3339
// local time. Reason is sanitized (no keys) and length-bounded.
type tunnelStatus struct {
	State string `json:"state"` // no_key | joining | joined | failed | restarting
	// Hostname is what the app displays: the requested name before joining,
	// the name the tailnet actually assigned once joined (they differ when
	// the requested name was already taken and got a -2 style suffix).
	Hostname          string   `json:"hostname"`
	RequestedHostname string   `json:"requested_hostname,omitempty"`
	IPs               []string `json:"ips,omitempty"`
	Reason            string   `json:"reason,omitempty"`
	Attempt           int      `json:"attempt"`
	LastAttemptAt     string   `json:"last_attempt_at,omitempty"`
	LastRetryAt       string   `json:"last_retry_at,omitempty"`
	UpdatedAt         string   `json:"updated_at"`
}

type statusWriter struct {
	mu   sync.Mutex
	path string
	cur  tunnelStatus
}

// newStatusWriter carries the attempt counter across process restarts (the
// service.sh loop restarts us on every failure) unless the previous run had
// already joined or had no key, in which case a fresh round starts at 1.
func newStatusWriter(path, hostname string) *statusWriter {
	w := &statusWriter{path: path, cur: tunnelStatus{Hostname: hostname, RequestedHostname: hostname}}
	if raw, err := os.ReadFile(path); err == nil {
		var prev tunnelStatus
		if json.Unmarshal(raw, &prev) == nil &&
			prev.State != "joined" && prev.State != "no_key" && prev.Attempt > 0 {
			w.cur.Attempt = prev.Attempt
			w.cur.LastAttemptAt = prev.LastAttemptAt
			w.cur.LastRetryAt = prev.LastRetryAt
		}
	}
	return w
}

// set records a state transition and persists it atomically (tmp + rename),
// so the app never reads a half-written file.
func (w *statusWriter) set(state, reason string, ips []string) {
	w.mu.Lock()
	defer w.mu.Unlock()
	now := time.Now().Format(time.RFC3339)
	w.cur.State = state
	w.cur.Reason = sanitizeReason(reason)
	if ips != nil {
		w.cur.IPs = ips
	}
	if state == "joining" {
		w.cur.Attempt++
		w.cur.LastAttemptAt = now
		w.cur.LastRetryAt = now
		w.cur.IPs = nil
	}
	w.cur.UpdatedAt = now
	w.writeLocked()
}

// joined records a successful join, replacing the displayed hostname with
// the name the tailnet actually assigned when it is known.
func (w *statusWriter) joined(ips []string, actual string) {
	if actual != "" {
		w.mu.Lock()
		w.cur.Hostname = actual
		w.mu.Unlock()
	}
	w.set("joined", "", ips)
}

// heartbeat refreshes updated_at so the app can tell a live sidecar from a
// stale status file left by a dead one.
func (w *statusWriter) heartbeat() {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.cur.State == "" {
		return
	}
	w.cur.UpdatedAt = time.Now().Format(time.RFC3339)
	w.writeLocked()
}

func (w *statusWriter) writeLocked() {
	raw, err := json.Marshal(w.cur)
	if err != nil {
		return
	}
	if err := os.MkdirAll(filepath.Dir(w.path), 0o700); err != nil {
		return
	}
	tmp := w.path + ".tmp"
	if err := os.WriteFile(tmp, append(raw, '\n'), 0o600); err != nil {
		return
	}
	_ = os.Rename(tmp, w.path)
}

var (
	tsKeyPattern  = regexp.MustCompile(`tskey-[A-Za-z0-9_-]+`)
	bearerPattern = regexp.MustCompile(`(?i)(authorization|basic|bearer)\s+\S+`)
)

// sanitizeReason strips anything credential-shaped and bounds the length
// before a failure reason reaches the status file or the app.
func sanitizeReason(reason string) string {
	reason = tsKeyPattern.ReplaceAllString(reason, "tskey-***")
	reason = bearerPattern.ReplaceAllString(reason, "$1 ***")
	reason = strings.TrimSpace(reason)
	if r := []rune(reason); len(r) > 500 {
		reason = string(r[:500]) + "…"
	}
	return reason
}

// authInvalidMarkers are explicit authentication/identity failures: only
// these justify clearing tsnet state (destroying the node identity) so the
// current auth key can register a fresh node.
var authInvalidMarkers = []string{
	"invalid auth key", "auth key invalid", "authkey invalid",
	"invalid authkey", "auth key expired", "authkey expired",
	"invalid key", "key revoked", "auth key revoked",
	"node key expired", "machine key expired",
	"unauthorized", "authentication failed", "auth failed",
	"401", "403 forbidden",
}

// networkMarkers are transient reachability failures (VPN interception, no
// network, control plane unreachable). These must never clear node identity:
// the same node rejoins once the network recovers, instead of a new node
// appearing while the old one stays grey forever.
var networkMarkers = []string{
	"context deadline exceeded", "context canceled", "timeout",
	"i/o timeout", "connection refused", "connection reset",
	"no such host", "network is unreachable", "no route to host",
	"tls handshake", "eof", "temporary failure", "dial tcp", "dial udp",
}

// isAuthInvalidError reports whether an Up() failure explicitly says the
// credentials/identity are invalid. Anything unrecognized is treated as
// transient (identity kept, backoff retry) — clearing state is destructive,
// so it requires positive evidence, not absence of a network marker.
func isAuthInvalidError(err error) bool {
	if err == nil {
		return false
	}
	msg := strings.ToLower(err.Error())
	// Strong auth phrases win even if the message also mentions a timeout
	// while reporting them; weaker markers lose to network markers.
	for _, m := range authInvalidMarkers[:11] {
		if strings.Contains(msg, m) {
			return true
		}
	}
	for _, m := range networkMarkers {
		if strings.Contains(msg, m) {
			return false
		}
	}
	for _, m := range authInvalidMarkers[11:] {
		if strings.Contains(msg, m) {
			return true
		}
	}
	return false
}

func main() {
	log.SetFlags(log.LstdFlags)
	log.SetPrefix("[tailscale-sidecar] ")

	authKeyFile := envOr("MUSE_TS_AUTHKEY_FILE", "/data/adb/droidbridge/muse-phone-agent/tailscale-authkey")
	stateDir := envOr("MUSE_TS_STATE_DIR", "/data/adb/droidbridge/muse-phone-agent/tsnet-state")
	statusFile := envOr("MUSE_TS_STATUS_FILE", "/data/adb/droidbridge/muse-phone-agent/tailscale-status.json")
	target := envOr("MUSE_TS_TARGET", "127.0.0.1:8766")
	hostnameFile := envOr("MUSE_TS_HOSTNAME_FILE", "/data/adb/droidbridge/muse-phone-agent/tailscale-hostname")
	hostname := resolveHostname(os.Getenv("MUSE_TS_HOSTNAME"), hostnameFile)

	status := newStatusWriter(statusFile, hostname)

	raw, err := os.ReadFile(authKeyFile)
	if err != nil || strings.TrimSpace(string(raw)) == "" {
		status.set("no_key", "未配置 auth key", nil)
		log.Printf("no auth key configured (%s missing or empty); exiting quietly", authKeyFile)
		os.Exit(0)
	}
	authKey := strings.TrimSpace(string(raw))

	// Android keeps CA certificates in a non-standard location that Go's
	// x509 loader does not search by default. Point it there when present so
	// TLS to the Tailscale control plane can verify.
	if _, err := os.Stat("/system/etc/security/cacerts"); err == nil {
		if os.Getenv("SSL_CERT_DIR") == "" {
			os.Setenv("SSL_CERT_DIR", "/system/etc/security/cacerts")
		}
	}
	if os.Getenv("HOME") == "" {
		os.Setenv("HOME", stateDir)
	}

	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		log.Fatalf("create state dir: %v", err)
	}

	// Rate-limited tsnet logger: at most ~20 lines/minute, never logs keys
	// (tsnet itself does not log the auth key).
	var logCount atomic.Int64
	windowStart := time.Now()
	logf := func(format string, args ...any) {
		line := fmt.Sprintf(format, args...)
		// Never let credentials reach the log, even if a library logs them.
		if strings.Contains(line, "tskey-") || strings.Contains(line, "Authorization") || strings.Contains(line, "Basic ") {
			return
		}
		if time.Since(windowStart) > time.Minute {
			windowStart = time.Now()
			logCount.Store(0)
		}
		if logCount.Add(1) <= 20 {
			log.Print(line)
		}
	}

	// Watch the auth key and hostname files: if the user pastes a new key
	// in the app or the per-device node name is changed, exit with code 3
	// so service.sh restarts us immediately instead of requiring a phone
	// reboot. Stale tsnet state is kept: tsnet resumes the existing node
	// identity and only uses the auth key when re-authentication is
	// actually required.
	go func() {
		stamp := func(path string) time.Time {
			if fi, err := os.Stat(path); err == nil {
				return fi.ModTime()
			}
			return time.Time{}
		}
		lastKeyMod := stamp(authKeyFile)
		lastHostMod := stamp(hostnameFile)
		for {
			time.Sleep(10 * time.Second)
			if mod := stamp(authKeyFile); !mod.Equal(lastKeyMod) {
				status.set("restarting", "auth key 已更新，正在重新加入", nil)
				log.Printf("auth key file changed; restarting to apply new key")
				os.Exit(3)
			}
			if mod := stamp(hostnameFile); !mod.Equal(lastHostMod) {
				status.set("restarting", "节点名已更新，正在重新加入", nil)
				log.Printf("hostname file changed; restarting to apply new node name")
				os.Exit(3)
			}
		}
	}()

	srv := &tsnet.Server{
		Hostname: hostname,
		AuthKey:  authKey,
		Dir:      stateDir,
		Logf:     logf,
	}
	defer srv.Close()

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()

	// Heartbeat while joining (Up can take up to 3 minutes) and while joined,
	// so the app can distinguish "still trying" from a dead sidecar.
	go func() {
		for {
			time.Sleep(60 * time.Second)
			status.heartbeat()
		}
	}()

	status.set("joining", "", nil)
	upCtx, cancel := context.WithTimeout(ctx, 3*time.Minute)
	upStatus, err := srv.Up(upCtx)
	cancel()
	if err != nil {
		reason := sanitizeReason(err.Error())
		if isAuthInvalidError(err) {
			// Explicit auth/identity failure: stale node identity
			// (revoked/expired) can wedge Up forever. Clear tsnet state
			// once and restart fresh with the current key.
			marker := stateDir + "/.state-cleared-once"
			if _, statErr := os.Stat(marker); os.IsNotExist(statErr) {
				status.set("failed", reason+"（认证失效，清除旧节点身份后重试）", nil)
				log.Printf("tsnet up failed with auth error (%v); clearing stale state once and restarting", err)
				entries, _ := os.ReadDir(stateDir)
				for _, e := range entries {
					os.RemoveAll(stateDir + "/" + e.Name())
				}
				os.WriteFile(marker, []byte("1"), 0o600)
				os.Exit(3)
			}
			status.set("failed", reason+"（认证失效，请检查 auth key 是否有效/过期）", nil)
			log.Fatalf("tsnet up failed with auth error: %v", err)
		}
		// Network/transient failure (e.g. VPN interception, no network):
		// keep node identity, exit non-zero so service.sh backs off
		// (5/15/30/60s) and retries; the same node rejoins when the
		// network recovers instead of spawning a new grey node.
		status.set("failed", reason, nil)
		log.Fatalf("tsnet up failed (transient/network, keeping node identity, backoff retry): %v", err)
	}
	os.Remove(stateDir + "/.state-cleared-once")
	var ips []string
	actual := ""
	if upStatus != nil {
		for _, ip := range upStatus.TailscaleIPs {
			ips = append(ips, ip.String())
		}
		if upStatus.Self != nil {
			actual = actualHostname(upStatus.Self.DNSName)
		}
	}
	status.joined(ips, actual)
	displayName := hostname
	if actual != "" {
		displayName = actual
	}
	if actual != "" && actual != hostname {
		log.Printf("joined tailnet as %s (requested %s; name was taken) (%v)", actual, hostname, ips)
	} else if len(ips) > 0 {
		log.Printf("joined tailnet as %s (%v)", displayName, ips)
	} else {
		log.Printf("joined tailnet as %s", displayName)
	}

	ln, err := srv.Listen("tcp", ":8766")
	if err != nil {
		status.set("failed", sanitizeReason("listen on tailnet :8766: "+err.Error()), nil)
		log.Fatalf("listen on tailnet :8766: %v", err)
	}
	defer ln.Close()

	targetURL := &url.URL{Scheme: "http", Host: target}
	proxy := &httputil.ReverseProxy{
		Rewrite: func(r *httputil.ProxyRequest) {
			r.SetURL(targetURL)
			r.Out.Host = target // MCP Host check only accepts localhost
		},
		FlushInterval: -1, // stream SSE / chunked responses immediately
		Transport: &http.Transport{
			DialContext: (&net.Dialer{Timeout: 10 * time.Second}).DialContext,
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			log.Printf("proxy error %s %s: %v", r.Method, r.URL.Path, err)
			http.Error(w, "upstream unavailable", http.StatusBadGateway)
		},
	}

	httpSrv := &http.Server{
		Handler:           proxy,
		ReadHeaderTimeout: 30 * time.Second,
	}

	go func() {
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		httpSrv.Shutdown(shutdownCtx)
	}()

	log.Printf("forwarding tailnet :8766 -> http://%s (Host rewritten)", target)
	if err := httpSrv.Serve(ln); err != nil && err != http.ErrServerClosed {
		status.set("failed", sanitizeReason("serve: "+err.Error()), nil)
		log.Fatalf("serve: %v", err)
	}
	fmt.Println("tailscale-sidecar stopped")
}
