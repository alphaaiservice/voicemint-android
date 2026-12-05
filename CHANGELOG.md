# Changelog

This project follows [semantic versioning](https://semver.org). While the
major version is 0, a breaking change bumps the minor version.

## 0.1.0 — 2026-12-05

First release. Implements mobile protocol 1.

- `VoiceMintSession` (`start`, `stop`, `mute`, `sendText`) with events as a
  `SharedFlow`, a `StateFlow` and a main-thread `VoiceMintListener`
  (`onState`, `onTranscript`, `onAgentAudioLevel`, `onError`, `onEnd`).
- Live-session tokens only (`vm_lst_…`, sent as a WebSocket subprotocol);
  secret keys are refused.
- Audio: `AudioRecord` on `VOICE_COMMUNICATION` with the platform echo
  canceller, noise suppressor and AGC; 16 kHz capture (48/44.1 kHz fallback
  through a box-filter downsampler); `AudioTrack` playback at 24 kHz; barge-in
  flush; speakerphone unless a headset is connected.
- Audio focus loss (incoming call) ends the session (`AUDIO_INTERRUPTED`).
- `voicemint-core`: the pure-Kotlin protocol, state machine and PCM helpers,
  tested against the shared protocol test vectors.
- Foreground only.
