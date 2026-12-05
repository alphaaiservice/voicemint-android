# VoiceMint live voice — mobile client protocol

**Protocol 1.** The contract every VoiceMint mobile SDK implements:
[voicemint-android](https://github.com/alphaaiservice/voicemint-android),
[voicemint-ios](https://github.com/alphaaiservice/voicemint-ios),
[voicemint-react-native](https://github.com/alphaaiservice/voicemint-react-native) and
[voicemint-flutter](https://github.com/alphaaiservice/voicemint-flutter).
It is the VoiceMint live voice socket (public API docs: "Live voice") as seen
from a phone, plus the client-side rules (state machine, errors, audio) that
make the four SDKs behave identically. The test vectors in
[`test-vectors/`](test-vectors/README.md) are the executable form of this
document: when the two disagree, fix whichever is wrong and keep them in step.

The canonical copy of this folder lives with the VoiceMint server
(`sdks/MOBILE-PROTOCOL.md` + `sdks/mobile-test-vectors/`); every SDK
repository carries a byte-identical copy in `protocol/`, and each SDK's tests
check `test-vectors/manifest.json` says `"protocol": 1`. A protocol change
bumps that number in all five places together.

SDKs 0.1.0 implement protocol 1. Server: VoiceMint as of December 2026.

## 1. Credentials

A mobile app **never** holds a secret key (`vm_sk_…`). The app asks the
customer's own backend for a **live-session token**; that backend mints it
with its secret key:

```
POST /api/v1/agents/{agent_id}/live-sessions      Authorization: Bearer vm_sk_…
{"variables": {...}, "language": "hi-IN", "visitor_id": "..."}   (all optional)

201 {"ws_url": "wss://…/api/v1/agents/{agent_id}/live",
     "token": "vm_lst_…", "expires_at": "…Z", "expires_in": 60,
     "subprotocol": "voicemint.live"}
```

- `vm_lst_` + 43 URL-safe base64 characters (`secrets.token_urlsafe(32)`).
- Single use: the first handshake that presents it deletes it.
- Valid for **60 s**: mint it right before `start()`, after the microphone
  permission has been granted (an SDK never shows the permission prompt
  inside `start()`).
- Bound to the agent and the key's owner; dies if the key is revoked first.

Server SDKs: `client.live_sessions.create(agent_id, variables=…)` (Python),
`client.liveSessions.create(agentId, {variables})` (Node).

Client rule **C1**: an SDK refuses a token that does not start with `vm_lst_`
(error `invalid-token`, no network traffic). In particular a `vm_sk_` key is
refused loudly so it cannot be shipped by accident.

## 2. Handshake

```
GET wss://voicemint-api.alphaaiservice.com/api/v1/agents/{agent_id}/live
Sec-WebSocket-Protocol: voicemint.live, vm_lst_…
```

- The token travels in the **subprotocol list** `["voicemint.live", token]`
  (kept out of URLs and proxy logs). The server echoes `voicemint.live`
  (never the token). `?token=vm_lst_…` also works but SDKs do not use it.
- No `Origin`, cookie or `Authorization` header is needed (the server checks
  `Origin` only for cookie-authenticated handshakes).
- The URL is the mint response's `ws_url`, or built from a base URL and the
  agent id (rule **C2**): `https://host[/prefix]` → `wss://host[/prefix]/api/v1/agents/{agent_id}/live`
  (`http` → `ws`), trailing slashes dropped, the agent id percent-encoded as
  one path segment. Plain `ws://`/`http://` is accepted only for `localhost`,
  `127.0.0.1`, `[::1]` and `10.0.2.2` (the Android emulator's host); any other
  cleartext URL is a programming error (the constructor throws).
- The server **accepts the socket before authenticating**, so every refusal
  arrives as a WebSocket close with a code (section 6), not an HTTP status.
  An HTTP-level failure (DNS, TLS, 502 from the ingress) surfaces as a
  transport failure (treated as close 1006).

Optional query parameter `language=` is ignored for token sessions (the
token's own `language` wins); SDKs do not send it.

## 3. Frames

All JSON frames are UTF-8 text frames holding one object with a `type`.
Audio is always binary frames: **16-bit signed little-endian PCM, mono**.

### Client → server

| frame | when |
|---|---|
| binary, PCM16 LE mono @ `sample_rate_in` (16 000 Hz) | microphone, ~100 ms per frame (3 200 bytes); only after `ready`, never while muted |
| `{"type":"text","text":"…"}` | typed input; text trimmed, never empty |
| `{"type":"stop"}` | end the session (then close 1000) |

The server ignores text frames that are not JSON objects or have another
`type`, and empty binary frames.

### Server → client

| frame | meaning |
|---|---|
| `{"type":"ready","session_id":"…","voice_path":"…","sample_rate_in":16000,"sample_rate_out":24000}` | session started: start the audio |
| binary, PCM16 LE mono @ `sample_rate_out` (24 000 Hz) | the agent's voice, chunks of any size |
| `{"type":"interrupted"}` | the user barged in: drop all queued playback now |
| `{"type":"transcript","role":"…","text":"…","is_final":true\|false,"at_seconds":12.3}` | live transcript of either side |
| `{"type":"error","message":"…"}` | a human-readable reason; usually followed by a close |

Parsing rules (rule **C3**, vectors in `server-messages.json`):

- Malformed JSON, a non-object, a missing or unknown `type` → ignored.
- `ready`: `sample_rate_in` / `sample_rate_out` must be positive JSON
  numbers, else the defaults 16 000 / 24 000. `session_id` is a string or null.
- `transcript`: `role` defaults to `"persona"`, `text` to `""`, `is_final` is
  true only for JSON `true`, `at_seconds` defaults to 0.
  Roles `user` and `host` are the person (**`user`**); anything else
  (`persona`, `agent`, `assistant`, …) is the agent (**`agent`**).
  Transcripts may be partial (`is_final:false`) and, depending on the voice
  engine, carry either the whole text so far or a delta; SDKs pass them
  through as they come. A transcript whose text is empty or whitespace is
  not delivered.
- `error`: `message` defaults to `""`; it is remembered (not delivered at
  once) and explains the close that follows.
- Binary frames before `ready` are ignored.

There are no application-level pings. Clients send WebSocket pings every
20 s (OkHttp `pingInterval`, `URLSessionWebSocketTask.sendPing`, dart:io
`pingInterval`); a missing pong is a transport failure.

## 4. Audio

- **Capture**: platform voice-communication path with echo cancellation, noise
  suppression and AGC from the OS — Android `AudioRecord` with
  `MediaRecorder.AudioSource.VOICE_COMMUNICATION` + `AcousticEchoCanceler` /
  `NoiseSuppressor` / `AutomaticGainControl` when available and
  `AudioManager.MODE_IN_COMMUNICATION`; iOS `AVAudioSession` category
  `.playAndRecord`, mode `.voiceChat`, options `.defaultToSpeaker`,
  `.allowBluetooth`, and `AVAudioEngine` input with
  `setVoiceProcessingEnabled(true)`.
- **Resampling**: capture at the protocol rate when the device allows it
  (Android records at 16 000 Hz directly); otherwise downsample with the
  shared box-filter `Downsampler` (`pcm.json`: mean of the input samples per
  output sample, fractional position carried across calls, so 44 100 Hz in
  gives exactly 16 000 samples a second) or `AVAudioConverter` on iOS.
  Float → PCM16: clamp to [-1, 1], negative × 32 768, positive × 32 767,
  rounded to nearest, ties away from zero.
- **Playback**: a streaming queue at `sample_rate_out` (Android `AudioTrack`
  `USAGE_VOICE_COMMUNICATION` in stream mode; iOS `AVAudioPlayerNode` on the
  same voice-processing engine so the echo canceller hears it).
  `flush()` drops everything queued *and* what the device has buffered.
- **Agent audio level**: for each agent chunk, RMS of its samples / 32 768
  (0..1), delivered with the chunk; 0 whenever the agent stops speaking.
- **Barge-in**: `interrupted` → flush playback immediately, then state
  `listening`. The server does its own voice activity detection; clients do
  not need local VAD.
- **Mute**: frames are dropped while muted (nothing is sent; the server sees
  silence). The microphone stays open so unmuting is instant.

## 5. Client state machine (rule **C4**, vectors in `scenarios.json`)

States delivered to the app: `connecting`, `listening`, `speaking`, `ended`,
`error` (a session object starts `idle`, which is never delivered).

| input | effect |
|---|---|
| `start()` while idle | state `connecting`; token check (C1) → else fail `invalid-token`; microphone permission check → else fail `mic-denied`; open the socket. Any later `start()` is ignored. |
| `ready` | start audio (`rate_in`, `rate_out` from `ready`); on failure fail `audio` (local teardown); else state `listening` |
| agent audio (live, non-empty) | play it at `rate_out`; state `speaking` if `listening`; deliver level |
| a second `ready` | ignored |
| playback drained | if `speaking`: state `listening`, level 0 |
| `interrupted` | flush (even before `ready`); if `speaking`: state `listening`, level 0 |
| transcript | deliver `(role, text, final)` (C3) |
| mic frame | send it if live and not muted |
| `sendText(t)` | if live and `t.trim()` non-empty: send `{"type":"text","text":t.trim()}`, return true; else false |
| `mute(b)` | set the flag (no event; allowed before `start()`; typed text still goes through) |
| `stop()` | local teardown, reason `user` (also before `start()`: the session just ends) |
| OS audio interruption (incoming phone call, another app takes audio focus permanently, route lost) | local teardown, reason `audio-interrupted` |
| socket closed with code / transport failure (= 1006) | remote end (section 6) |

**Local teardown** (stop, audio failure, audio interruption): send
`{"type":"stop"}` if the socket is open, stop audio, close the socket with
1000. **Every** end stops audio (even if it never started) and closes the
socket unless the server already closed it. Only the first end counts; later
calls and late callbacks are ignored.

Errors raised on the client (`invalid-token`, `mic-denied`, `audio`) carry
`close_code: null`; an error with no remembered server message carries
`message: null` (an empty `error` message counts as none).

End delivery order: on error → `onError(kind, message, closeCode)`,
`onState(error)`, `onEnd("error")`; otherwise `onState(ended)`,
`onEnd(reason)` with reason `user` | `server` | `audio-interrupted`.

v1 is **foreground only**: SDKs do not keep the session alive in the
background. Android: the app should call `stop()` in `onStop` (a running
session holds the microphone; without a foreground service of type
`microphone`, Android 9+ records silence for a backgrounded app). iOS: without the `audio` background
mode the session is suspended with the app; the SDK ends it with
`audio-interrupted` on an `AVAudioSession` interruption.

## 6. Close codes and errors (rule **C5**, vectors in `close-codes.json`)

| code | sent when | error kind |
|---|---|---|
| 1000 | normal end (after `stop`, the time cap, or the server's own end) | none → `ended`, reason `server` |
| 4401 | no/invalid credential; token unknown, already used or expired | `unauthenticated` |
| 4402 | the account cannot cover the credit reservation (preceded by an `error` frame) | `no-credits` |
| 4403 | key lacks `agents.write`, token for another agent, owner inactive, or the agent's voice is unavailable | `forbidden` |
| 4404 | agent not found for the token's owner | `not-found` |
| 4429 | key rate limit or voice capacity full | `busy` |
| 1013 | wallet unreachable (try later) | `busy` |
| 1006 / transport failure | network lost, DNS/TLS failure, missed pong | `connection-lost` if live, else `connect-failed` |

Order of the checks: (1) if the last `error` message matches
`/credit|insufficient|balance|payment required/i` → `no-credits`; (2) the
codes above; (3) any other code with a remembered `error` message → no error
when live (the server explained, e.g. *"Sessions are capped at 30
minutes."*), `server` when not live; (4) 1000 → no error; (5) else
`connection-lost` / `connect-failed`. The error carries the remembered
server message (or null) and the close code.

Client-side error kinds: `invalid-token` (C1), `mic-denied` (permission not
granted), `audio` (the audio engine failed to start or died).

## 7. Reconnect

There is **no automatic reconnect**. A token opens one session and the
server-side conversation does not survive the socket, so a dropped session
ends with `connection-lost`; the app mints a new token and creates a new
session if the user wants to continue. A 4401 before `ready` means the
token was stale (more than 60 s old or already used): mint a new one.
`busy` (4429/1013) may be retried after a few seconds with a new token.

## 8. Billing notes (for app UX)

Credits for a few minutes are reserved when the socket opens (4402 if they
cannot be), and the session is billed per started minute when it closes;
sessions under 5 s are free; the cap is 30 minutes. Call `stop()` as soon as
the user is done: an idle open socket is still a billed session.
