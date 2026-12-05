# VoiceMint Android SDK

Let your Android app talk to a [VoiceMint](https://voicemint.alphaaiservice.com)
agent by voice: microphone in, the agent's voice out, live transcripts, barge-in.

- Kotlin, minSdk 24, OkHttp WebSocket, coroutines `Flow` or a listener for events.
- Echo cancellation from the platform: `AudioRecord` on `VOICE_COMMUNICATION`
  with `AcousticEchoCanceler` / `NoiseSuppressor` / `AutomaticGainControl`,
  `MODE_IN_COMMUNICATION`, `AudioTrack` with `USAGE_VOICE_COMMUNICATION`.
- Barge-in: when the server says the user interrupted, queued agent audio is dropped at once.
- Audio focus: an incoming phone call (or another app taking audio focus) ends the session.
- Implements the [mobile protocol 1](protocol/MOBILE-PROTOCOL.md), the same
  contract as the iOS, React Native and Flutter SDKs.

> **Never put a VoiceMint secret key (`vm_sk_…`) in an app.** Your backend
> mints a single-use live-session token (`vm_lst_…`, valid 60 s) and gives it
> to the app. The SDK refuses anything else. See [SECURITY.md](SECURITY.md).

## Install

Until the first release is published (Maven Central, coordinates below), build
from source:

```bash
git clone https://github.com/alphaaiservice/voicemint-android
cd voicemint-android && ./gradlew :voicemint-android:publishToMavenLocal   # needs ANDROID_HOME
```

```kotlin
// settings.gradle.kts: repositories { mavenLocal(); google(); mavenCentral() }
dependencies {
    implementation("com.alphaaiservice.voicemint:voicemint-android:0.1.0")
}
```

(Or include the two modules as a composite build: `includeBuild("../voicemint-android")`.)

The library's manifest merges `INTERNET`, `RECORD_AUDIO` and
`MODIFY_AUDIO_SETTINGS` into your app; nothing to add by hand.

## 1. Mint a token on your backend

Your server holds the secret key and exposes an endpoint your app calls when
the user taps "talk". With the VoiceMint server SDKs:

```ts
// Node (@voicemint/sdk)
app.post("/voicemint-token", requireUser, async (req, res) => {
  const s = await voicemint.liveSessions.create(req.body.agent_id, {
    variables: { name: req.user.firstName },   // optional: fills {name} in the agent's prompt
  });
  res.json({ ws_url: s.ws_url, token: s.token });
});
```

```python
# Python (voicemint)
@app.post("/voicemint-token")
def voicemint_token(body: dict, user=Depends(current_user)):
    s = client.live_sessions.create(body["agent_id"], variables={"name": user.first_name})
    return {"ws_url": s["ws_url"], "token": s["token"]}
```

Or plain HTTP: `POST https://voicemint-api.alphaaiservice.com/api/v1/agents/{agent_id}/live-sessions`
with `Authorization: Bearer $VOICEMINT_API_KEY` (a key with `agents.write`).
Authenticate *your* user on that endpoint: each token spends your credits.

## 2. Ask for the microphone

```kotlin
private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) startTalking() else showMicExplanation()
}

fun onTalkClicked() {
    if (VoiceMintPermissions.hasMicrophone(this)) startTalking()
    else askMic.launch(VoiceMintPermissions.MICROPHONE)
}
```

(Without AndroidX: `VoiceMintPermissions.requestMicrophone(activity, requestCode)`.)
`start()` never prompts: without the permission the session ends with `mic-denied`.

## 3. Talk

```kotlin
// Fetch the token right before start(): it is valid for 60 s and opens one session.
val minted = myApi.voicemintToken(agentId)          // {ws_url, token} from your backend
val session = VoiceMintSession.fromLiveSession(this, token = minted.token, wsUrl = minted.wsUrl)
// or: VoiceMintSession(this, token = minted.token, agentId = agentId)   // default production URL

lifecycleScope.launch {
    session.events.collect { e ->
        when (e) {
            is VoiceMintEvent.State -> statusView.text = e.state.wire        // connecting, listening, speaking, ended, error
            is VoiceMintEvent.Transcript -> transcript.show(e.role, e.text, e.isFinal)
            is VoiceMintEvent.AgentAudioLevel -> orb.scale(e.level)
            is VoiceMintEvent.Error -> showError(e.error.kind, e.error.message)
            is VoiceMintEvent.End -> onCallEnded(e.reason)
        }
    }
}
session.start()

muteButton.setOnClickListener { session.mute(!session.isMuted) }
sendButton.setOnClickListener { session.sendText(input.text.toString()) }
hangUpButton.setOnClickListener { session.stop() }

override fun onStop() { super.onStop(); session.stop() }   // foreground only (v1)
```

Prefer callbacks? Set `session.listener = object : VoiceMintListener { override fun onState(state: SessionState) { … } }`
(all on the main thread).

## API

| | |
|---|---|
| `VoiceMintSession(context, token, agentId, baseUrl = "https://voicemint-api.alphaaiservice.com", speakerphone = true, httpClient = null)` | socket `wss://…/api/v1/agents/{agentId}/live`; `http://` only for `localhost` / `10.0.2.2` |
| `VoiceMintSession.fromLiveSession(context, token, wsUrl, …)` | use the mint response's `ws_url` |
| `start()` | connect and talk; returns at once; once per session |
| `stop()` | hang up (`{"type":"stop"}`); safe any time, any number of times |
| `mute(Boolean)` / `isMuted` | stop sending the microphone (the session stays open) |
| `sendText(String): Boolean` | typed input while live; false if not sent |
| `events: SharedFlow<VoiceMintEvent>` | `State`, `Transcript(role, text, isFinal)`, `AgentAudioLevel(level)`, `Error(error)`, `End(reason)` |
| `state: StateFlow<SessionState?>` | `CONNECTING`, `LISTENING`, `SPEAKING`, `ENDED`, `ERROR` |
| `listener: VoiceMintListener?` | `onState`, `onTranscript`, `onAgentAudioLevel`, `onError`, `onEnd` (main thread) |
| `sessionId` | the server's session id once live |

`Speaker`: `USER`, `AGENT`. `EndReason`: `USER` (you called `stop()`), `SERVER`
(the server ended it, e.g. the 30-minute cap), `ERROR`, `AUDIO_INTERRUPTED`
(phone call / audio focus lost). `ErrorKind` (`error.kind.wire`):

| kind | what to do |
|---|---|
| `invalid-token` | the app was given something other than a `vm_lst_` token — fix your backend |
| `mic-denied` | ask for `RECORD_AUDIO` first |
| `audio` | the microphone or speaker could not be opened (in use by a call?) |
| `unauthenticated` (4401) | token expired (> 60 s), already used, or revoked: mint a new one |
| `no-credits` (4402) | the VoiceMint account is out of credits |
| `forbidden` (4403) | key lacks `agents.write`, token for another agent, or the agent's voice is unavailable |
| `not-found` (4404) | no such agent for the key's owner |
| `busy` (4429 / 1013) | rate limit or capacity: retry in a few seconds with a new token |
| `connection-lost` / `connect-failed` | network: there is no automatic reconnect; start a new session |
| `server` | the server explained (`error.message`) before closing |

A session is single-use. After `End`, create a new `VoiceMintSession` with a new token.

## Background, focus and routing

- **Foreground only (v1).** Call `stop()` in `onStop`. A backgrounded app gets
  silence from the microphone on Android 9+ unless it runs a foreground service
  of type `microphone`, which this SDK does not start.
- While a session runs the SDK sets `MODE_IN_COMMUNICATION`, holds transient
  audio focus and routes to the loudspeaker unless a wired/USB/Bluetooth headset
  is connected (`speakerphone = false` keeps the earpiece). Everything is restored
  when the session ends.
- Losing audio focus (incoming call, another app) ends the session with
  `AUDIO_INTERRUPTED`; ducking is ignored.
- Each session is billed per started minute while the socket is open
  (under 5 s is free; 30-minute cap): stop it as soon as the user is done.

## Layout

| module | what | tests |
|---|---|---|
| `voicemint-core` | pure Kotlin: protocol codec, state machine (`SessionCore`), PCM helpers, URLs — no Android | JVM unit tests against [`protocol/test-vectors`](protocol/test-vectors/README.md) |
| `voicemint-android` | `VoiceMintSession`, OkHttp transport, `AudioRecord`/`AudioTrack` engine, permissions | compiled + Android lint; audio needs a device |

```bash
./gradlew :voicemint-core:test                 # no Android SDK needed (add -PcoreOnly=true if one is installed)
./gradlew :voicemint-android:assembleRelease   # needs ANDROID_HOME
```

## Not verified by CI

The audio layer (echo cancellation quality, routing, focus, the 48 kHz
downsampling fallback) needs a physical device; CI compiles it and runs the
protocol/state-machine tests on the JVM.

## License

See [LICENSE](LICENSE).
