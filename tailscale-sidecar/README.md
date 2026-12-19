# tailscale-sidecar

Go + `tailscale.com/tsnet` (v1.106.4) sidecar for Muse Phone Agent v2.
Joins the user's tailnet as `muse-phone` and forwards HTTP on tailnet
:8766 to 127.0.0.1:8766 with the Host header rewritten to 127.0.0.1:8766.

- Auth key file: `/data/adb/droidbridge/muse-phone-agent/tailscale-authkey`
  (override `MUSE_TS_AUTHKEY_FILE`). Missing/empty → exit 0 quietly.
- State dir: `/data/adb/droidbridge/muse-phone-agent/tsnet-state`
  (override `MUSE_TS_STATE_DIR`), 0700, identity reused across reboots.
- Target: `MUSE_TS_TARGET` (default `127.0.0.1:8766`).
- Android CA path `/system/etc/security/cacerts` is wired via SSL_CERT_DIR.
- Logs are rate-limited and filtered so keys/Authorization never print.
- Status file (v4.7): `/data/adb/droidbridge/muse-phone-agent/tailscale-status.json`
  (override `MUSE_TS_STATUS_FILE`), atomically rewritten on every transition
  (`no_key`/`joining`/`joined`/`failed`/`restarting`) with sanitized failure
  reason, attempt count, last retry time and a 60s heartbeat `updated_at`.
  The app tunnel page displays it plus the log tail and a copy-log button.
- v4.7 identity rule: `Up()` failure clears tsnet state only on explicit
  auth-invalid errors (invalid/expired/revoked key, unauthorized); network
  failures (VPN interception, timeouts, DNS) keep node identity and exit
  non-zero so `service.sh` backs off and retries the same node.

Build (arm64 static, runs as root on Android):

```sh
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -tags netgo -ldflags="-s -w" -o tailscale-sidecar .
```

Self-test (amd64 build, 2026-12-09):
- No auth key file → one log line, exit code 0. ✔
- Fake auth key → tsnet retries control plane; process exits non-zero
  after the 3-minute Up timeout (module loop then backs off). ✔
- arm64 binary: ELF aarch64, statically linked, ~21MB. ✔
