# Security

## Never ship a secret key in an app

A VoiceMint **secret key** (`vm_sk_live_…` / `vm_sk_test_…`) acts as your whole
account: anyone who extracts it from an app binary (which takes minutes) can
run your agents, spend your credits and read your data. Keep it on your
server.

The app gets a **live-session token** (`vm_lst_…`) instead, minted by your
backend with `POST /api/v1/agents/{agent_id}/live-sessions`:

- it opens **one** session, with **one** agent, and is deleted on first use;
- it expires **60 seconds** after it is minted;
- it dies if the key that minted it is revoked.

This SDK refuses any token that does not start with `vm_lst_` (error
`invalid-token`) and never sends a token in a URL (it travels in the
`Sec-WebSocket-Protocol` header over TLS).

Protect the endpoint that mints tokens like any other endpoint that costs
money: require your user to be signed in and rate-limit it.

If a secret key was ever committed to a repository or shipped in an app,
revoke it now (VoiceMint → Settings → Developers) and create a new one.

## Reporting a vulnerability

Please do not open a public issue. Use GitHub's private vulnerability
reporting on this repository ("Security" → "Report a vulnerability"). We
answer within a few working days.

If you cannot use GitHub's form, email **developers@alphaaiservice.com** with the subject
"Security: voicemint-android". Do not include live secret keys in the report.
