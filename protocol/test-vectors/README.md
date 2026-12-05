# Mobile SDK test vectors (protocol 1)

Language-neutral JSON fixtures for [`../MOBILE-PROTOCOL.md`](../MOBILE-PROTOCOL.md).
Every VoiceMint mobile SDK repository carries a byte-identical copy of this
folder and its tests load it, so Android, iOS, React Native and Flutter
cannot drift apart on the wire format or the state machine. Do not edit a
copy alone: change the canonical version (kept with the VoiceMint server)
and copy it to every SDK repository.

| file | rule | used by |
|---|---|---|
| `manifest.json` | the protocol version (`"protocol": 1`) | every SDK checks it |
| `server-messages.json` | C3 — parsing server text frames | Android, iOS |
| `client-messages.json` | client text frames (`text`, `stop`) | Android, iOS |
| `close-codes.json` | C5 — close code → error kind | Android, iOS; React Native and Flutter (the error kinds are the bridge's vocabulary) |
| `urls.json` | C2 — base URL + agent id → socket URL | Android, iOS, React Native, Flutter |
| `pcm.json` | float → PCM16, little-endian layout, RMS level, the box-filter downsampler | Android, iOS |
| `scenarios.json` | C4 — the session state machine with a fake socket and audio engine | Android, iOS (the full log); React Native, Flutter (the `event` entries replayed through the bridge) |

React Native and Flutter wrap the native Android/iOS sessions, so the
protocol and state machine run in Kotlin/Swift; their own tests replay the
`event` entries of every scenario through a mocked native module and check
the app sees exactly those callbacks.
