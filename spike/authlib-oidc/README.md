# Spike: OIDC for `/ops` inside FastAPI (Authlib + Starlette sessions)

Throwaway validation for the decision recorded in
[`backend/docs/ops-console-auth.md`](../../backend/docs/ops-console-auth.md). It is **not** product
code, is not imported by the backend and is not wired into CI. The console itself belongs to #32.

```
uv sync --python /opt/homebrew/bin/python3.12   # arm64 Python; the x86_64 one cannot load cryptography's wheel here
uv run pytest -v
```

`test_spike.py` starts `fake_idp.py` on loopback (discovery, JWKS, authorize, token, userinfo) and
drives the full redirect → callback → session flow through `TestClient`. It covers:

- state, nonce and PKCE (S256) delegated to Authlib, asserted on the login redirect;
- a callback that creates a session holding only `sub`, `email`, `exp`, `login_at`;
- the cookie being signed but readable, and no token material inside it;
- fixed session lifetime, logout, and allowlist removal invalidating an existing session;
- sessions surviving a restart with the same key and not surviving a different key;
- anonymous HTML → 302, anonymous API → 401 JSON, no sibling route leaking, `/v1/*` untouched;
- wrong or missing nonce, forged state, unverified email and non-allowlisted email refused;
- no email, `code`, `state` or token appearing in the **server** logs, checked with a real uvicorn
  (access logs off) during a refused login and a revocation of the existing session; the test
  client's transport logs are kept out of that evidence.
- what the spike does not do: it protects each endpoint with an explicit check, not with the
  `APIRouter` + dependency structure the ADR prescribes; #32 implements and tests that shape.

What it does **not** prove: anything about Google's real responses, consent screens, refresh-token
issuance or provider-side revocation. The fake provider is deliberately malleable to test failures;
it is not a conformance suite.
