# pool — Account / API Pool engine

Independent core logic for the on-device agent's model pool. No UI, no
wiring into the agent loop yet: the runtime agent (`crates/runtime`,
`agent.rs`) still uses its single-key config; swapping its `ask_model` to
`Pool::chat_completions` is a separate, later step.

## What it does

- Holds many `PoolCredential`s (one per account/API key): `id`,
  `provider_type`, `base_url`, `api_key`, `model`, `priority`, `enabled`,
  `state`, `cooldown_until`, `last_latency_ms`, `fail_count`,
  `success_count`.
- `Pool::chat_completions` sends one OpenAI-compatible chat request with
  failover across the pool and returns which credential served it.

## Failover rules

- **Selection**: enabled, non-cooldown credentials only; lowest `priority`
  first (lower number = tried first); round-robin start within the same
  priority level.
- **401/403** → `AuthFailed`, no retry of that key in this request (or any
  later request until an operator calls `Pool::reenable` after replacing
  the key).
- **429 / 5xx / timeout / network error** → `Cooldown` with exponential
  backoff from 60s, doubling to a 300s cap (`backoff_secs`: 60, 120, 240,
  300, 300…), and an immediate switch to the next key.
- **Other 4xx / malformed reply** → the request moves to the next key, but
  the key's health state is unchanged.
- **Cooldown expiry probe**: on the next request after `cooldown_until`, the
  credential returns to `Healthy` and is tried again.
- **Termination**: the candidate order is fixed before the first attempt
  and each credential is tried at most once per request — no infinite loop.
- **All keys down** → `PoolError::Exhausted(PoolExhausted)`:
  `{"code": "POOL_EXHAUSTED", "reasons": [{credential_id, state, reason}],
  "fallback": "…"}` — one reason per key (attempted or skipped), plus a
  human hint. Nothing is retried after that; the caller decides what to do
  (e.g. surface the error, wait, ask the user).

## Credential discipline

- The full `api_key` never appears in `Debug` output, `public_summary()`,
  or error text: `PoolCredential` has a hand-written `Debug` impl and
  `masked_api_key()` (`sk-t…alue`, `****` for short keys). Error reasons
  carry only an HTTP status / error kind, never a key or response body.
- Serde keeps the real key only for storage round-trips; anything shown to
  a user or written to a log must go through `public_summary()`.

## Tests

```sh
source ~/workspace/phone-agent/build-env.sh
cargo test -p pool --offline
```

Covers: bad-key → good-key failover, 401/403 not retried, 429/5xx/timeout
cooldown (60s → 300s cap, growth across requests), cooldown-expiry probe,
disabled keys skipped, round-robin within a priority, success resetting
`fail_count`, `reenable` recovery, `POOL_EXHAUSTED` shape, key masking,
and bounded attempts (call counts prove no infinite loop).
