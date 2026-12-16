# Muse Companion — Complete Feature Inventory for Porting

> Purpose: everything a porter (iOS / macOS / Windows / a fresh rewrite) must
> re-implement to be feature-equivalent to this Android build. Derived from a
> full read of `app/lib/main.dart`, `app/lib/app/*.dart`,
> `app/lib/src/gadget/*.dart`, `app/lib/ui/*.dart`, the Kotlin bridges in
> `app/android/app/src/main/kotlin/dev/musecompanion/muse_companion/`,
> `app/android/app/src/main/AndroidManifest.xml`, `app/pubspec.yaml`, the
> repo `README.md`, and `app/test/testdata/link_pairing_v5.json`.
>
> **Status caveat (from README, Oct 2026):** chat, BLE pairing, avatar display
> and spoken replies work end-to-end. The full `phone.*` / `usb.*` / most
> `device.*` command set is implemented in Dart + Kotlin and unit-tested, but
> the Muse platform's `device.invoke` pipeline was broken platform-side at
> time of writing (commands time out, Dashboard shows "Invokes seen: 0").
> The LM Studio on-device agent (section 8) is the in-app workaround that
> bypasses `device.invoke`. A porter must reproduce the command surface
> regardless — it is the contract.

---

## 1. App identity

| Item | Value |
|---|---|
| App name / label | Muse Companion (`android:label="Muse Companion"`, MaterialApp title `Muse Companion`) |
| applicationId / namespace | `dev.musecompanion.muse_companion` |
| Dart package | `muse_companion` (`app/pubspec.yaml`) |
| Version (pubspec) | `0.3.2+14` (versionName/versionCode taken from Flutter) |
| Version constant in `main.dart` | `_appVersion = '0.2.7'` — **note the drift**: the service/health layer reports 0.2.7 while the package is 0.3.2+14. Surprising; a porter should unify this. |
| Dart SDK | `^3.11.1` |
| minSdk | 24 (comment: `model_viewer_plus` 3D WebView needs API 24+) |
| compileSdk / targetSdk | `flutter.compileSdkVersion` / `flutter.targetSdkVersion` (not pinned in the repo) |
| Java/Kotlin target | Java 17, core-library desugaring enabled (required by `flutter_local_notifications`) |
| Release signing | Debug keys (TODO in `build.gradle.kts`) |
| Extra Android dep | `com.github.mik3y:usb-serial-for-android:3.7.0` via JitPack; desugar_jdk_libs 2.1.4 |
| Platforms claimed | Android ships; iOS, macOS, Windows "to follow". Gadget protocol is pure Dart by design. |
| License | Apache-2.0; protocol code derived from Meta's muse-gadget-sdk |

Entry point: `app/lib/main.dart` (680 lines) — wires identity, `GadgetService`,
`CompanionExecutor`, BLE peripheral manager, chat history, presentation state,
foreground service, approval plumbing, auto-capture scheduler, USB-toggle and
voice-provider sync listeners, then `runApp(MuseCompanionApp)` whose home is
`ApprovalPromptListener(child: HomeTabs())`. The app forces immersive-sticky
edge-to-edge UI on resume.

Bundled assets (`pubspec.yaml`): `assets/brand/juno-logo-glossy.png` (default
character on fresh installs), `assets/brand/juno-bg-glossy.png`,
`assets/avatar/juno_{typing,idle,orb,talking}.mp4`, `assets/avatar/duck.glb`,
`assets/js/mermaid.min.js` (offline Mermaid), and three openWakeWord TFLite
models (`melspectrogram.tflite`, `embedding_model.tflite`,
`hey_jarvis_v0.1.tflite`).

---

## 2. Screens

Navigation (`ui/home_tabs.dart`): six destinations in an `IndexedStack`
(state preserved per tab), reached from a slide-in drawer (the header comment
says "floating side-dock"; the shipped code is a drawer). Tabs:
**Home, Chat, Device, Activity, Media, Settings**. Settings is treated as a
detail page — back returns to the previous tab and the drawer drag is disabled
there.

| # | Screen (file) | Purpose | Key UI / interactions |
|---|---|---|---|
| 1 | Companion / Home (`ui/companion_screen.dart`, 1038 lines) | The gadget face: avatar stage + caption | Pixel/3D/video stage (section 6), status caption, pose states, tap-to-pet, hold-to-talk (~220 ms), tap-avatar barge-in to stop speech, "Say it again", camera + mic buttons, wake-word + live-mode entry, keep-screen-on handling, RouteAware lifecycle |
| 2 | Chat (`ui/chat_screen.dart`, 2163 lines) | Full conversation with the Muse / local AI | Message list, composer, hold-to-record mic, camera attach, share-intake tray, slash-command autocomplete popup, choice cards, canvas-document cards, agent-status line, local-AI ask path, see section 7 |
| 3 | Device (`ui/device_screen.dart`) | Phone/device status & controls surface | Device snapshot, USB summary, screen-control status, capability/permission state |
| 4 | Activity (`ui/activity_screen.dart`) | Activity log | Chronological `ActivityLog` entries (system / tool calls / results / errors) fed by `EventBus` |
| 5 | Media (`ui/media_screen.dart`) | Media playback queue UI | Queue list, current track, play/pause/next/previous/stop/clear for the `media.*` queue |
| 6 | Settings (`ui/settings_screen.dart`, 2297 lines) | Every user setting (section 10) | Sectioned cards; also hosts Pairing card, Dashboard/Diagnostics/Memory shortcuts |
| 7 | Pairing (`ui/pairing_screen.dart`, 715 lines) | BLE gadget pairing wizard | SDK-token entry, start/stop advertising, device name `MuseGadgetXXXXXX`, setup-event progress (hello → confirmed → provisioning → auth), re-pair / unpair with confirmation dialog |
| 8 | Dashboard (`ui/dashboard_screen.dart`) | Link health at a glance (opened from Settings) | Agent name, character preview, caption, connection state, command-channel stats (invokes seen / results sent / last command + result), last 12 link-log lines, USB summary |
| 9 | Diagnostics (`ui/diagnostics_screen.dart`) | Deep link diagnostics | Link state, device identity (node id / MAC-derived id), setup log ring buffer, token/pairing state |
| 10 | Canvas list (`ui/canvas_screen.dart`: `CanvasListScreen`) | Shared canvas documents | List/create/open/delete documents produced by user or agent |
| 11 | Canvas document (`CanvasScreen` + `_VersionScreen`) | View/edit one canvas doc | Markdown view, code view, sandboxed HTML view (WebView, section 14), version history + diff view, history sheet |
| 12 | Live (`ui/live_screen.dart`) | Hands-free live conversation | Live-mode loop UI: listening/speaking states, transcript, start/stop (section 5) |
| 13 | Agent Memory (`ui/memory_screen.dart`) | On-device agent long-term memory | List/search/delete remembered facts stored in `agent_memory.json` |
| — | Approval prompt (`ui/approval_prompt.dart`) | Not a tab: global overlay | `ApprovalPromptListener` wraps the whole app; modal Allow / Deny / Always allow for gated tool calls (section 9) |
| — | Stages (not screens) | `ui/pixel_stage.dart`, `ui/avatar_3d_stage.dart`, `ui/avatar_video_stage.dart` | See section 6 |
| — | Theme (`ui/muse_theme.dart`) | MuseBubble aesthetic: ink/mist/blue palette, bubble widgets, logo | Light/dark/system from settings |

---

## 3. Link protocol (`app/lib/src/gadget/` — pure Dart, no platform code)

This stack is a Dart port of Meta's `muse-gadget-sdk` Linux gadget
(`musegadget`): same Noise handshake, service envelopes, pairing transcript
and BLE UUIDs. `device_family` is always `companion`, `platform: android`,
`model_id: companion-app`, `appId: musegadget`.

### 3.1 Transports

Two distinct transports, for two distinct phases — **there is no raw-TCP
gadget transport**:

1. **BLE (pairing/provisioning only)** — the phone is a BLE *peripheral*
   (section 6). GATT service `7fdd3d1c-38ea-46cf-8b46-314ecf5f240c`,
   RX (write) `4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01`,
   TX (notify) `d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c`, CCCD standard.
   Advertised name `MuseGadget` + last 6 of the identity MAC.
2. **WebSocket + Noise (the live link)** — `LinkSession` opens a WebSocket to
   `wss://<noiseHost>/v1/noise?vm_id=<url-encoded vm id>` (default noise host
   `hatch.metaaivm.com`, from the pairing record), with the per-VM bearer in
   an `Authorization` header, then runs the Noise XX handshake *inside* the
   socket. All application traffic is Noise-encrypted service frames over
   that one socket (multiplexed by stream id).

### 3.2 Identity (`identity.dart`, `storage.dart`)

- `Identity(mac)` — a stable, locally generated MAC-like identifier,
  persisted in secure storage under `muse_identity_mac`, validated by
  `isValidIdentityMac`, surviving unpairing/upgrades.
- Derived: `device_id = hatch-link:<mac>`, `node_id = homelink-<…>`,
  BLE name `MuseGadget<last6>`.

### 3.3 BLE pairing, protocol v5 (`pairing.dart`, `ble_setup.dart`, `p256.dart`, `ble_framing.dart`)

Device side only; **community mode**: `pairing_auth = none`,
policy `confirm_app` (official/fleet variant uses
`pairing_auth = fleet_ecdsa_p256_v1`, epoch ≥ 1, policy `confirm_press`,
60 s confirm timeout).

Test-vector payload shape (`app/test/testdata/link_pairing_v5.json` —
public synthetic data only: locally-administered example MAC, P-256 private
scalars 1/2/3, counter-pattern nonces; no real device/account data). Fields
per vector: `name, community, version (5), pairing_auth, pairing_auth_epoch,
device_id, node_id, mac, model (hatch_link), firmware_version,
selected_cipher_suite (p256-hkdf-sha256-aes-gcm-v1), pairing_policy,
confirm_timeout_seconds, mobile_private_scalar_hex, device_private_scalar_hex,
mobile_pub, device_pub` (65-byte uncompressed P-256 points, base64url),
`mobile_nonce, device_nonce` (16 bytes each, base64url),
`ecdh_secret_hex, transcript, transcript_hash, session_secret_hex,
mobile_tx_key_hex, mobile_rx_key_hex, session_id, device_proof` (official
vector only), `auth_public_key` (official only),
`client_finished_plaintext / _aad / _ciphertext / _tag`.

Flow:

1. Mobile (initiator) and device (responder) exchange hello messages with
   ephemeral P-256 public keys + 16-byte nonces over the BLE GATT
   characteristics, chunked by `ble_framing.dart` (magic `0xFE`, 3-byte
   header, ≤160-byte packets, ≤255 chunks, ≤8192-byte messages, default ATT
   MTU 23, 50 ms stagger between notifications to avoid truncating bursts).
2. Canonical transcript is built as newline-joined `key=value` lines headed
   `hatch-link-pairing-v5` (roles, ids, model, firmware, cipher suite, auth,
   epoch, policy, confirm timeout, both pubs, both nonces);
   `transcript_hash = base64url(SHA-256(transcript))`.
3. P-256 ECDH (`p256.dart`, pure Dart) → HKDF-SHA256 over the ECDH secret +
   transcript hash → session secret → directional AES-256-GCM keys
   (`mobile_tx_key` decrypts what the device receives, `mobile_rx_key`
   encrypts what it sends) and a 16-byte `session_id`
   (labels `hatch-link ble setup v1`, `hatch-link session id v1`).
   Records are AES-GCM-sealed with AAD `hatch-link ble setup v1|<session_id>|<m2d|d2m>|<counter>`.
4. Official mode additionally verifies the fleet ECDSA P-256 device proof
   against `auth_public_key`.
5. Mobile sends encrypted `{"action":"pairing_client_finished"}`; in
   community/`confirm_app` mode a valid client-finished confirms the session
   (no physical button). Timeouts: client-finished 60 s, confirmed 120 s,
   provisioning 120 s.
6. `SetupController` (`ble_setup.dart`) then handles setup actions one at a
   time, in order, under one TX lock. Plaintext statuses are limited to
   encryption/pairing errors; sensitive actions (`provision`, `provision_v2`,
   `wifi_scan`, `ota`, `device.ota`, `unpair`, `set_wifi`, `set_auth`)
   require the encrypted confirmed session. Provisioning delivers
   `Credentials {accessToken, refreshToken, username, apiUrl, apiUrlV2,
   noiseHost}`; the app verifies them against the Muse API
   (`fetch_vms` must not return 401) before committing them, under the
   pairing lock, to the secure pairing record. Setup lifecycle events
   (`started, helloReceived, pairingConfirmed, wifiConnecting, wifiConnected,
   wifiFailed, provisioning, authOk, failed, clientDisconnected`) drive the
   pairing UI.

### 3.4 Session crypto (`noise_xx.dart`, `envelope.dart`, `framing.dart`, `proto.dart`)

- Suite: **Noise_XX_25519_AESGCM_SHA256** — X25519 DH, AES-256-GCM,
  SHA-256/HMAC/HKDF via `package:cryptography`. Low-order X25519 points are
  rejected; nonce ceiling `2^53-1`; a transport that errors once is dead
  (`NoiseTransport: dead after prior failure`) and the session restarts.
- Handshake (standard Noise XX, phone is initiator):
  1. `-> e` (ephemeral key, hashed into handshake hash)
  2. `<- e, ee, s, es` (responder ephemeral + encrypted static key)
  3. `-> s, se` (initiator encrypted static key) → `Split()` into two
     `CipherState`s (send/recv) with independent nonces.
- Envelope (`envelope.dart`): protobuf-wire `ServiceRequest{service,
  payload}` / `ServiceResponse{payload}` (`proto.dart` is a hand-rolled
  protobuf varint/delimited codec). `service` is `ServiceType.daemon` for
  all app traffic. Payload is a `ServiceFrame`: one of
  `ApplicationRequest{verb, path, headers, body, endBody}`,
  `ApplicationResponse{status, headers, body, endBody}`, `BodyChunk{data,
  endBody}`, or `Reset{code, reason}` — i.e. **HTTP semantics tunnelled
  inside Noise**, multiplexed by monotonically increasing stream ids
  (starting at 1).
- Framing (`framing.dart`): Noise plaintext is chunked into transport frames
  of ≤ 65 489 payload bytes; the decoder reassembles with limits
  (≤16 pending assemblies, ≤256 chunks, ≤16 MiB per assembly, 60 s TTL).

### 3.5 Muse device API (`muse_api.dart`)

Base `https://api.muse.ai` (or the pairing record's `apiUrlV2`; plain
`apiUrl` is ignored), `User-Agent: musecompanion/<version> (<OS> <ver>) Dart/<ver>`,
15 s timeouts.

| Endpoint | Method | Auth | Purpose |
|---|---|---|---|
| `/fetch_vms` | GET | `Bearer <device access token>`, `X-API-Version: 1.0.0` | List leased VMs: `vm_list[] {vm_ws_url|vm_url, vm_auth_token, vm_name, vm_id, default}`. 401 = token dead. |
| `/device_token/refresh` | POST JSON `{device_id, sdk_token?}` | `Bearer hatch_refresh:<refresh token>` (scheme prefix assembled from split literals in source) | Rotate the token pair; returns `{access_token, refresh_token}` (possibly under `payload`). The access token is deliberately never presented here. |
| TCP connect to `api.muse.ai:443` | — | — | `isOnline()` connectivity probe used during BLE provisioning. |

On the VM itself (paths inside the Noise tunnel): `POST /link-control`
(control stream), `POST /chat/stream`, `POST /chat/subscribe`,
`GET /identity` (agent name + avatar URL discovery — keys probed:
`avatar_url, avatar, image_url, image, portrait_url, portrait,
character_url, character_image, picture_url, picture, photo_url, photo,
icon_url`, incl. nested maps/lists and `data:image/`/`data:model/` URLs).

### 3.6 Link session & service lifecycle (`link_client.dart`, `service.dart`)

- Control stream framing: each JSON message prefixed with a little-endian
  u32 length. The decoder also tolerates what Hatch has been seen to send
  instead: bare JSON objects, JSON lists, and NDJSON on the same stream.
  Max inbound message 4 MiB; empty frames are keepalives; malformed JSON is
  dropped.
- Session sequence: WebSocket connect (20 s handshake timeout) → Noise XX →
  open `POST /link-control` → send **`link.register`** with
  `{node_id, display_name, platform, version, device_family: companion,
  model_id: companion-app, is_wakeup_supported: false, commands_v2: <specs>}`
  → on ack, open `POST /chat/subscribe` → serve invokes; ping every 20 s;
  per-request timeout 60 s; response cap 1 MiB; **max 4 concurrent invokes**.
- Outbound chat: `sendChat` = separate `POST /chat/stream` request on the
  same Noise session (section 3.8). Results: **`link.result`** on the control
  stream. Other control methods: `link.heartbeat`, `link.ping`,
  `link.unpaired` (→ outcome `unpaired`, pairing must be redone).
  Session outcomes: `closed, authRejected, forbidden, unpaired, stopped`.
- `GadgetService` loop: load pairing → refresh token if ≥ 3 h old (tokens
  live ~4 h; retry a failed refresh after 300 s; refresh immediately on API
  rejection) → `fetch_vms` → connect to the **default** VM → serve until the
  session ends → exponential backoff 2 s × 2^n capped at 60 s, ±20 % jitter,
  15 s minimum floor after auth failures; a session healthy ≥ 30 s resets
  backoff; unpaired devices poll every 30 s. UI states:
  `unpaired / connecting / connected / waiting / stopped`, plus counters
  (invokes seen, results sent, last command, last result), a 30-line link
  log, and streams for chat events, server display cards, notices, and
  working-status text. On first registration it sends a one-time intro/setup
  chat message (persisted `muse_intro_sent` so relaunches don't repeat it)
  and fetches `GET /identity` to draw the character.
- `service.wake` is called when BLE provisioning completes.

### 3.7 Invoke mechanism (`invoke.dart`)

`parseInvoke` accepts every shape seen on the wire and always produces an
answerable result (an unanswered command looks like a timeout to the Muse):

1. `link.invoke` / `invoke` with top-level `command` + `params`;
2. `device.invoke` with the command nested under `params.command|name|method`
   and args under `params.params|args|arguments`;
3. The command name itself as `method` (e.g. `method: "device.health"`)
   for any dotted method not in the control set
   (`link.register, link.heartbeat, link.result, link.ping`).

An invoke needs a non-empty string/number `id` (echoed verbatim in
`link.result`; doubles are rounded), optional `timeout_ms|timeout`, and
`type: "req"` is answered with `type: "res"`. Invokes are also scavenged
from non-control streams (`invokeMapsIn`: length-prefixed or NDJSON chunks).
Executor results are `{ok: true, payload: {...}}` or `{ok: false, error}`.

### 3.8 Chat events (`chat_events.dart`, `app/chat.dart`, `app/chat_store.dart`)

- Send: `POST /chat/stream` body `{message, output_modality: "text",
  device_id, session_id?, items?: [{type: file, mime_type, filename,
  data_base64}]}`. Note: even voice notes are sent as `text` modality with
  the transcript as the message and the WAV attached — the backend `voice`
  modality produced duplicate `[Voice note]`/`[Auto-transcript]` markers.
  (README describes voice turns as `output_modality: voice`; the shipped
  code deliberately avoids it — another drift to note.) The endpoint only
  acks the post.
- Receive: NDJSON on `POST /chat/subscribe`, lines
  `{type: "event", seq, event, payload}`; replayed/duplicate `seq` values
  are dropped; line cap 1 MiB. Event names handled by `ChatHistory` include
  `delta.message_start`, `delta.text_append` (streaming tokens),
  `delta.message_done`, `message.assistant` (final copy), plus activity
  codes surfaced via `onActivity`, heard-transcript via `onHeard`, and
  caption updates via `onCaption`. A finished reply containing an `https`
  image URL ending in png/jpg/jpeg/webp/gif is auto-drawn as the character.
- Server-pushed side channels on the session: `display` cards → shown as
  button-less choice cards; `notice` → transient one-liners; `status` →
  live working-status line (suppressed while a local phone tool's own label
  is active).

### 3.9 Commands catalogue (`commands.dart` — `companionCommandSpecs` + `CompanionExecutor`)

**86 commands are registered in `commands_v2`.** Every spec carries a
description, `required`/`optional` typed params, and some a `timeout_ms`
(60 000 for image/voice commands). All are fully implemented (Dart executor
→ `PhoneBridge` → Kotlin) — **none are stubs**. The "stub status" is
transport-level, per the README: everything except the chat-pushed paths
(`display.draw_url` via chat/identity, `vision.capture` and `voice.listen`
via on-phone buttons) currently depends on the broken platform
`device.invoke` path. Executor-side gating: `phone.call` requires the
allow-calls setting, direct-send `phone.sms` requires allow-send-SMS,
`usb.*` requires the USB storage/serial toggles, `local_ai.run_task`
requires LM Studio enabled, `home.*`/`mqtt.*` require their opt-ins.

#### Display / companion (6)
| Command | Params | Notes |
|---|---|---|
| `display.draw_url` | req `url`; opt `row` (ignored, Pocket compat) | Download JPEG/PNG/WebP/GIF (or GLB) and draw as character; cached; survives restarts |
| `display.show_animation` | — | Clear character to neutral placeholder; caption kept |
| `companion.set_status` | req `text` (≤ 4000 chars) | Caption under character, full Unicode |
| `pocket.set_status` | req `text` | Alias of the above |
| `companion.set_display` | opt `theme` (light/dark/system), `keep_screen_on`, `speak_replies` | Applied together, persisted |
| `device.health` | — | Battery %, charging, model, OS, app version |

#### USB storage (5) — confined to mounted removable volumes, canonical-path checked
| Command | Params |
|---|---|
| `usb.list_devices` | — (name, VID/PID, class, has_permission) |
| `usb.request_permission` | req `device` (system dialog) |
| `usb.list_volumes` | — (path, label, total/free) |
| `usb.list_files` | req `path` (≤ 500 entries, folders first) |
| `usb.read_file` | req `path` (base64, 10 MB cap) |

#### USB serial (12) — drivers CDC-ACM, FTDI, CP210x, CH340, PL2303
`usb.serial_list` (—) · `usb.serial_open` (req `device`; opt `baud_rate`
default 115200, `port` default 0; 8N1; returns session id) ·
`usb.serial_write` (req `session`, `data`; opt `encoding` utf8/base64) ·
`usb.serial_write_line` (same + `\n`) · `usb.serial_read` (req `session`;
opt `timeout_ms` 100–30000, default 2000; returns base64 + text) ·
`usb.serial_read_lines` (opt `max_lines` default 50, `timeout_ms`) ·
`usb.serial_drain` (req `session`) · `usb.serial_set_baud` (req `session`,
`baud_rate`) · `usb.serial_set_dtr_rts` (req `session`; opt `dtr`, `rts`) ·
`usb.serial_port_info` (req `session`) · `usb.serial_purge` (req `session`;
opt `direction` rx/tx/both) · `usb.serial_close` (req `session`).

#### Workspace files (4) — sandboxed app-storage workspace, traversal refused
`file.list` (opt `path`; 500 cap) · `file.read` (req `path`; opt `encoding`
text 64 k chars / base64 10 MB) · `file.write` (req `path`, `content`;
opt `append`, `encoding`; 5 MB, atomic temp+rename) · `file.delete`
(req `path`).

#### Scenes (4) — named offline routines, 1–10 steps, no nested `scene.*`
`scene.save` (req `id` `[a-z0-9_-]{1,32}`; opt `title`, `steps_json`
`[{command, params}]`) · `scene.list` · `scene.run` (req `id`; stops at
first failure, per-step results) · `scene.delete` (req `id`).

#### Sensors / media / cards (9)
`sensors.read` (accelerometer m/s², gyroscope rad/s, magnetometer µT +
per-sensor availability) · `media.enqueue` (req `url` http(s) only, 50-track
cap; opt `title`, `mime`, `next`) · `media.queue` · `media.play`
(opt `index`) · `media.control` (req `action` pause/resume/stop/next/
previous) · `media.clear` · `display.show_card` (req `title`; opt `text`,
`image_url`, `buttons_json` ≤ 4 buttons `[{id,label}]`, `ttl_s` 1–3600
default 60; choice is recorded, not pushed) · `display.card_status` ·
`display.clear_card`.

#### Vision / voice / local AI (5)
`vision.capture` (opt `prompt`, `facing`; photo posted into chat) ·
`vision.analyze` (req `path` workspace image; opt `mode` text/barcode/both —
on-device ML Kit OCR + barcodes, image never leaves phone) ·
`voice.listen` (opt `seconds` 1–20 default 5, `prompt`; voice note posted
to chat) · `voice.stop` (stop speech) · `local_ai.run_task`
(req `instruction`; runs the section-8 agent).

#### Home (5) — opt-in via Settings, secrets never returned
`home.status` (HA + MQTT config state, no secrets) · `home.states`
(opt `entity_id`; capped list or one entity) · `home.call` (req `domain`,
`service`; opt `entity_id`, `data_json`) · `mqtt.status` ·
`mqtt.publish` (req `topic` — must sit under the configured prefix,
wildcards/absolute/escapes refused — and `message`).

#### Phone (37) — Dart side in `phone_actions.dart` (abstract `PhoneActions`:
`captureJpeg`, `recordWav`, `speak`, `stopSpeak`, `openNotificationAccess`,
`run(command, params)`), implemented by Kotlin `PhoneBridge`
| Command | Params |
|---|---|
| `phone.open_url` | req `url` (http(s) only) |
| `phone.launch_app` | req `name` (package or app name; ambiguous → candidate list) |
| `phone.list_apps` | opt `query` (≤ 200 unfiltered / ≤ 40 matches) |
| `phone.clipboard` | req `action` get/set; opt `text` |
| `phone.flashlight` | req `on` (bool) |
| `phone.volume` | req `level` 0–100; opt `stream` music/ring/alarm/notification/voice |
| `phone.brightness` | req `level` 0–100; opt `mode` manual/auto (needs write-settings grant) |
| `phone.location` | — (last known, then one fresh update in the bridge) |
| `phone.notify` | req `title`, `text` (channel `muse_companion_alerts`) |
| `phone.alarm` | req `hour` 0–23, `minute` 0–59; opt `message` |
| `phone.timer` | req `seconds` 1–86400; opt `message` |
| `phone.dial` | req `number` (dialer only) |
| `phone.call` | req `number` (places call; settings-gated) |
| `phone.sms` | req `number`, `text`; opt `send` (direct send settings-gated, else composer) |
| `phone.messages` | — (latest 12 inbox SMS: from/body/when) |
| `phone.notifications` | — (`enabled` + last ≤ 30 from the listener service) |
| `phone.contacts` | req `query` (≤ 20 matches) |
| `phone.events` | — (next ≤ 15 calendar events) |
| `phone.share` | req `text` (system share sheet) |
| `phone.speak` | req `text` |
| `phone.media` | req `action` play/pause/play_pause/next/previous/stop (media keys) |
| `phone.capabilities` | — (available controls + granted permissions) |
| `phone.ringer` | opt `action` get/set, `mode` normal/vibrate/silent |
| `phone.vibrate` | opt `ms` 1–5000, default 200 |
| `phone.dnd` | opt `action` get/set, `mode` all/priority/alarms/none |
| `phone.rotation` | opt `action` get/set, `mode` auto/portrait/landscape/locked |
| `phone.radio` | req `kind` wifi/bluetooth/nfc/airplane/mobile; opt `action` status/open (status/open-panel only — no silent radio toggles) |
| `phone.settings` | req `page` (wifi, bluetooth, nfc, display, sound, apps, battery, location, notifications, wireless, date, accessibility, storage, about, dnd, airplane, data, security, write, app); opt `package` |
| `phone.device` | — (model, Android, battery, storage, screen, ringer, radios; **no IMEI/serial**) |
| `phone.screen` | opt `action` status/wake (wake brings the app forward) |
| `phone.screenshot` | opt `prompt` (needs Screen control; posted into chat) |
| `phone.ui` | opt `query` (≤ 60 controls: text, bounds, clickable/editable/focused; needs Screen control) |
| `phone.tap` | opt `text`, `x`/`y`, `x_percent`/`y_percent` 0–100, `long` (needs Screen control) |
| `phone.swipe` | opt pixel/percent start+end, `duration` 80–2000 ms default 300 (needs Screen control) |
| `phone.type` | req `text`; opt `target` field hint (needs Screen control) |
| `phone.press` | req `key` back/home/recents/notifications/quick_settings/lock/power (needs Screen control) |
| `phone.screen_control` | opt `action` status/open (report or open the system page; the Muse cannot enable it) |

There is **no shell command** anywhere in the surface.

---

## 4. Foreground service (`app/foreground.dart`)

- Plugin: `flutter_foreground_task`, service id `0xC0FFEE`, Android service
  `com.pravera.flutter_foreground_task.service.ForegroundService`,
  `foregroundServiceType="connectedDevice"`, declared in the manifest.
- It holds **no work**: the link loop runs in the main isolate. The service
  is a keep-alive so Android doesn't kill the process (and the BLE
  advertising / VM socket) when the app backgrounds. The background-isolate
  `LinkTaskHandler` is empty except for the notification **Stop** button.
- Notification: channel `muse_link` ("Muse link"), LOW importance,
  `onlyAlertOnce`, title "Muse Companion", one Stop button, initial route
  `/`. Text mirrors live link state via `linkNotificationText`:
  "Connected to <agent|your Muse>" / connecting detail / waiting detail /
  "Not paired — open the app to pair" / "Link stopped". Updated on every
  `onStateChanged` event.
- No wake lock, no Wi-Fi lock, no periodic task, `autoRunOnBoot: false`,
  `autoRunOnMyPackageReplaced: false`. Start requires the notification
  permission and a *granted* `BLUETOOTH_CONNECT` (Android 14+ refuses a
  connectedDevice FGS otherwise). All entry points fail soft off-Android.
- A helper opens battery-optimization exemption settings (user's choice).

---

## 5. Voice (`app/wake_word.dart`, `app/live_mode.dart`, `app/phone_bridge.dart`, `app/openrouter_tts.dart`, `app/captions.dart`)

- **Wake word**: openWakeWord pipeline on-device — TFLite
  melspectrogram → embedding → `hey_jarvis_v0.1` classifier (the bundled
  stand-in; openWakeWord has no "Hey Muse" model). Audio arrives as
  16 kHz int16 mono PCM over the native EventChannel
  `dev.musecompanion/phone/wake_word_audio`. Sensitivity setting 0.0–1.0
  maps inversely to the detection threshold (default sensitivity 0.5).
  Opt-in, off by default (battery). Detection on the companion screen
  starts a voice turn.
- **Hold-to-talk**: hold the avatar ~220 ms (or the chat mic button) to
  record; release posts the turn with the WAV (`audio/wav`) attached and
  the transcript as the message. Short tap on the avatar = pet (does not
  dismiss the character). `voice.listen` records a timed 1–20 s note.
  Native recording is mono 16-bit PCM WAV (Kotlin `PhoneBridge`).
- **STT**: there is no on-device STT engine for chat turns — the WAV +
  transcript flow relies on the Muse backend's transcription of the
  attached note; Android speech recognition is not used for the main loop.
- **TTS**: master kill-switch is the *Speak replies* setting
  (`PhoneBridge.speakEnabled`, synced in `main.dart` — no TTS path may
  bypass it). Providers, chosen by `voice_provider`:
  1. **Android TTS** (default) — Kotlin `TextToSpeech`; voice picker lists
     installed voices (name/language/region/quality/network-required),
     "Automatic" picks the clearest for the phone's language; speech volume
     setting (0–100) is applied to the music stream before speaking.
  2. **OpenRouter TTS** — `POST https://openrouter.ai/api/v1/audio/speech`
     `{model, input, voice, response_format}` with the user's key from
     secure storage; returns MP3 bytes played in-memory via `audioplayers`.
     Text is chunked to the model's per-request limit. Default model
     `fish-audio/s2.1-pro-free:free` ("Fish (free)").
  3. **Local TTS servers** — same OpenRouter-shaped request, no auth header,
     to `local_tts_base` (default `http://192.168.1.96:8799`): "Drama 3"
     and "Qwen3" presets. (The base URL is a hardcoded LAN default in
     settings — user-editable, not a credential.)
  Barge-in: tapping the avatar / the stop button calls `stopSpeak`; the
  speaking pose is driven by the native TTS engine's actual state
  (`PhoneBridge.speaking`), so local-AI speech, `phone.speak`, previews and
  say-it-again all interrupt correctly. "Say it again" re-speaks the last
  reply.
- **Captions** (`captions.dart`): replies stream as live captions under the
  character (`captionFromReply` extracts a short speakable/caption form;
  `speakableReply` strips markdown/links for speech); the full text stays
  in chat. Activity codes map to caption lines and avatar poses.
- **Live mode** (`live_mode.dart`, `ui/live_screen.dart`):
  `LiveModeController` (a process-wide `active` singleton) runs a hands-free
  loop — listen → post turn → show + speak the reply itself → re-open the
  mic. While live, the normal `onAssistantDone` path defers to it to avoid
  double-speech.
- **Auto-capture** (in `main.dart`, not voice but related): optional timed
  camera capture posted to chat (section 10).

---

## 6. Avatar / stage

- **Pixel avatar** (`app/pixel_avatar.dart`, `ui/pixel_stage.dart`):
  Waveshare-style 64×64-aesthetic rendering of the full-color character
  inside a fixed round stage. `CustomPainter` stage with bezel, listen ring,
  waveform, thinking spinner; the portrait blinks and looks around
  (`app/avatar_motion.dart`: pose/blink/gaze animation) and has an idle
  "life" layer (`app/avatar_life.dart`: ambient behaviours). Poses:
  `idle, listening, thinking, speaking, boot, shutdown` (+ pet reaction).
  Character sources: `display.draw_url`, a chat-reply image link,
  `GET /identity` avatar URL, or the cached character on disk; fresh
  installs show the generic bundled Muse logo — never another user's art.
- **3D stage** (`ui/avatar_3d_stage.dart`): GLB models rendered with
  `flutter_3d_controller` (`Flutter3DViewer`, animation clips), with a
  listen-glow overlay. (A `model_viewer_plus` WebView viewer is also in the
  dependency set — see section 14.)
- **Video stage** (`ui/avatar_video_stage.dart`): four looping
  `video_player` clips keyed to state — idle, orb, typing, talking —
  cross-faded by pose, with the same listen glow.
- **Scenes**: named offline routines are section 3.9 (`scene.*`); the stage
  itself has no separate scene system — "scenes" in the UI sense are the
  avatar poses/animations above.
- **BLE peripheral role** (`app/ble_peripheral.dart` +
  `GadgetBlePeripheral.kt`): the phone *is* the gadget — it advertises
  (flags + full 128-bit service UUID + manufacturer data carrying the
  paired flag), hosts the GATT server (RX write char, TX notify char +
  CCCD), tracks MTU, restarts advertising after disconnect, and forwards
  writes/events to Dart. All protocol decisions live in Dart
  (`SetupController`); native only moves bytes. Manager states:
  `idle, starting, advertising, connected, done, error, unsupported`.
  On provisioning success it calls `GadgetService.wake`.

---

## 7. Chat features (`ui/chat_screen.dart`, `ui/markdown_builders.dart`, `ui/slash_autocomplete.dart`, `app/chat*.dart`, `app/outbox.dart`, `app/share_intake.dart`, `app/choice_cards.dart`)

- **Rendering**: `flutter_markdown_plus` with custom builders
  (`markdown_builders.dart`, 1568 lines): fenced code blocks (collapsible,
  copyable, syntax-coloured, diff-aware), sortable tables, tappable task
  lists, callouts, links opened via `url_launcher`.
- **KaTeX**: `flutter_math_fork` — `$…$` inline, `$$…$$` block.
- **Mermaid**: fenced ```mermaid blocks rendered to SVG in an offscreen
  WebView using the bundled `mermaid.min.js` (no network), displayed with
  `flutter_svg` in a pinch-to-zoom viewer.
- **Choice cards**: `display.show_card` cards and server `display` cards
  render as tappable button cards on the stage/in chat; the choice is
  recorded locally for `display.card_status` (not pushed).
- **Slash autocomplete**: leading `/` in the composer opens
  `SlashCommandMenu` (`kSlashCommands` in `chat_screen.dart`); picking one
  inserts it with a trailing space; known commands are handled locally
  (including asking the local AI), unknown slashes fall through as normal
  messages; tapping the message list dismisses the popup.
- **Share intake** ("Share to Juno"): manifest intent filters for
  `ACTION_SEND` text/plain, `ACTION_SEND` image/*, `ACTION_SEND_MULTIPLE`
  image/* via `receive_sharing_intent` (pinned 1.8.1 — 1.9.0 breaks the
  Gradle build). Shared text pre-fills the composer (**never auto-sends**);
  shared images collect in a thumbnail tray above the composer and are sent
  as chat attachments with the next message. Cold start via
  `getInitialMedia`, warm via `onNewIntent` (activity is `singleTop`).
- **Outbox** (`outbox.dart`): messages composed while offline/unpaired are
  queued in SharedPreferences (`chat_outbox_v1`) as a JSON list and flushed
  FIFO once the link registers.
- **Media in chat**: image attachments (camera, share tray, screenshots,
  `vision.capture` posts), voice notes (WAV), canvas-document cards that
  deep-link to the canvas screen, agent-status/tool-activity lines.
- **History**: `ChatHistory` applies server events (section 3.8);
  `chat_store.dart` persists text-only history to SharedPreferences
  (`chat_history_v1` + `chat_meta_v1`) and restores it on launch.

---

## 8. On-device agent (`app/lmstudio_client.dart`, `app/lmstudio_tools.dart`, `app/phone_tool_adapter.dart`, `app/systemone_*.dart`)

- **Loop**: pre-built **langchain_dart** `ToolsAgent` + `AgentExecutor`
  (max 10 iterations, 60 s per-request timeout) — not a hand-rolled loop.
  LLM access via `langchain_openai` `ChatOpenAI` pointed at
  `{baseUrl}/v1` (OpenAI-compatible `/v1/chat/completions`); the API key
  argument is the literal placeholder `'not-needed'` (LM Studio needs
  none — **not a credential**). Works against raw LM Studio or a LiteLLM
  proxy. Invoked via the `local_ai.run_task` gadget command or directly
  from chat/settings when "Enable local AI" is on.
- **LM Studio client surface**: `GET /v1/models` (10 s timeout) for model
  discovery + connection test; model resolution is deterministic:
  explicit user pick > role-based auto-pick from the live list (agent role
  prefers an id containing `clef`, chat role prefers the first non-`clef`
  id) > pick from the cached list (`lm_studio_model_list_cache`) > last
  persisted per-role pick (`lm_studio_agent_model_resolved` /
  `lm_studio_chat_model_resolved`) > omit `model` and let the server
  decide. Roles: separate chat model and agent model settings.
- **Tools** (`lmstudio_tools.dart`, 1150 lines): the `LmTool` registry is
  the phone-tool vocabulary of the local agent — `take_photo, speak_text,
  get_device_health, get_location, list_notifications, set_alarm, set_timer,
  show_notification, open_url, launch_app, vibrate, get_clipboard,
  set_clipboard, toggle_flashlight, usb_list_devices, usb_list_volumes,
  usb_list_files, usb_serial_list, file_list, file_read, file_write,
  scene_save, scene_list, scene_run, scene_delete, sensors_read,
  media_enqueue, media_queue, media_play, media_control, display_show_card,
  display_card_status, display_clear_card, vision_analyze, home_status,
  home_states, home_call, mqtt_status, mqtt_publish, canvas_create,
  canvas_update, canvas_list` — plus agent-memory tools `memory_remember` /
  `memory_recall`. USB tools are gated by the USB toggles. A natural-language
  capability guide is appended to the system prompt for small models.
- **phone_tool_adapter.dart**: adapts `LmTool`s to LangChain `Tool`s;
  approval-gated tools call the approver first and a denial is returned to
  the model as plain text (`denied: …`) so it can respond gracefully; every
  call emits `EventBus` toolCall/toolResult events and updates
  `AgentStatusBus` with a human label (e.g. "Taking a photo…").
- **SystemOne client** (`systemone_client.dart`): `POST
  {systemOneUrl}/v1/systemone/route` `{task}` → `route.ranked_tools[]
  {id, kind, relevance 0..1}`, 10 s timeout. **Fail-open**: any error
  returns [] and the full tool set is used. SystemOne never picks the
  model — it only narrows the tool list.
- **SystemOne toolmap** (`systemone_toolmap.dart`): maps each phone tool to
  concept keywords (e.g. `take_photo → camera/photo/vision/image/picture`)
  and fuzzy-matches SystemOne's vocabulary against them
  (case-insensitive contains, either direction). Selection: tools scoring
  ≥ 0.3 ∪ top-5 by score, capped at 8, with a ≥ 2-tool guarantee
  (fallbacks `speak_text`, `get_device_health`). Approval-gated tools and
  all `memory_*` tools are **never** filtered out.

---

## 9. Approvals + notifications (`app/approval_service.dart`, `app/approval_notifications.dart`, `ui/approval_prompt.dart`)

- Flow: a gated local-agent tool call → `ApprovalService.requestApproval
  (title, body, toolName?, timeout 60 s)` → if the tool is session-allowed
  or in the persisted always-allow set, it runs immediately → otherwise the
  in-app modal (`ApprovalPromptListener`, wraps the whole app) offers
  **Allow once / Deny / Always allow**. "Always allow" persists the tool
  name (section 10). Timeout or dismissal = denial.
- Background fallback: `ApprovalNotifications` (via
  `flutter_local_notifications`) posts a notification for a pending
  approval when the app isn't foregrounded, so the user can jump back in;
  wired as the service's `notificationSink` in `main.dart`.
- Settings has a Debug card with a "Test approval popup" button
  (`Allow "take_photo"?`).
- `MuseNotificationListener` (Kotlin `NotificationListenerService`,
  section 11) is unrelated to approvals: it lets `phone.notifications`
  read other apps' notifications. It keeps only the last 30 posted
  notifications in memory (package, title, text, postTime); the user must
  grant Notification Access in system settings — the app cannot grant it
  itself (`phone.openNotificationAccess` just opens that settings page).

---

## 10. Storage + settings

### Persisted stores
**Secure storage (`flutter_secure_storage`)** — secrets only:
| Key | Contents |
|---|---|
| `muse_pairing_record` | Pairing record JSON (device tokens, noise host, api URLs) via `SecurePairingStore` |
| `muse_identity_mac` | Stable identity MAC |
| `muse_sdk_token` | Optional gadgets.muse.ai SDK token |
| `muse_openrouter_api_key` | OpenRouter TTS key (never logged, never in prefs) |
| `muse_home_assistant_token` | Home Assistant long-lived token |
| `muse_mqtt_password` | MQTT broker password |

> Credential note: no hardcoded credential/token was found in the Dart or
> Kotlin source. The one credential-shaped literal is the LM Studio
> placeholder API key `'not-needed'` in `app/lmstudio_client.dart`
> (not a real credential). Default *URLs* containing LAN/tailnet addresses
> exist in settings defaults (LM Studio, SystemOne, local TTS) — they are
> user-editable defaults, not secrets.

**SharedPreferences** — non-secret state:
`muse_settings_<field>` for every settings field below; `muse_last_status`
(last caption); `muse_intro_sent` (bool); `muse_always_allowed_tools`
(JSON list of tool names); `chat_history_v1` + `chat_meta_v1`;
`chat_outbox_v1`; `lm_studio_model_list_cache`,
`lm_studio_agent_model_resolved`, `lm_studio_chat_model_resolved`.

**Files (app documents directory)**: cached character image
(`AppCompanionDisplay` cache), canvas documents (one JSON file per doc id
in the canvas root, atomic writes, full version history),
`agent_memory.json`, `scenes.json`, and the sandboxed agent workspace
(`workspace_files.dart` root) used by `file.*`.

### Settings screen — every option (`CompanionSettings` defaults in `app/model.dart`)
- **SDK token**: set/edit/clear (secure storage).
- **Background connection**: foreground-service state, **Battery settings**
  shortcut.
- **Shortcuts**: Dashboard (Open), Diagnostics (Open), Agent memory (Open).
- **Theme**: system/light/dark segmented control.
- **Keep screen on** (while companion screen visible): off.
- **Speak replies**: on. **Speech volume**: slider 0–100, default 80.
- **Voice**: Android-TTS voice picker (Automatic = clearest) + "Get clearer
  voices" (opens TTS settings).
- **Voice provider**: Android TTS / Fish (free) / Drama 3 (local) /
  Qwen3 (local); for OpenRouter/local: model field, voice presets or custom
  voice id, local TTS base URL, API-key set/replace, **Test** button with
  result line.
- **Wake word**: enable (off), keyword display ("Hey Jarvis"), Grant mic
  button, sensitivity slider.
- **Camera**: default facing Back/Front (default back).
- **USB**: USB storage (OTG) on, USB serial on — pushed live to native
  (`setUsbToggles`) so `phone.capabilities` reflects them.
- **Home**: Home Assistant enable + base URL + token set/replace; MQTT
  enable + host, port (default 1883), username, password set/replace,
  topic prefix (default `muse/`).
- **Local AI (LM Studio)**: enable (off), server URL
  (default `http://100.68.208.113:1234`), Chat model + Agent model dropdowns
  auto-fetched from `/v1/models` ("Auto (app picks the best model)" =
  empty), Test connection; **Use SystemOne tool routing** (off) + SystemOne
  URL (default `http://100.68.208.113:8765`).
- **Auto-capture**: enable (off), interval — settings UI offers
  Hourly/6 hr/12 hr/Daily segments (the model comment mentions
  15–240 min presets; stored as minutes, default 60).
- **ADB info sharing**: enable (off), Check ADB info, Send to Juno (posts
  ADB/wireless-ADB status — enabled flag, port, model — to chat for remote
  troubleshooting).
- **Screen control**: status text + open system Accessibility page.
- **Phone control** permission grants list, plus **Allow Muse to place
  calls** (off) and **Allow Muse to send texts** (off) — the two gates in
  section 3.9; the Muse cannot enable them itself.
- **Debug**: Test approval popup.
- **Pairing** (in Settings via `PairingScreen` sections / dedicated screen):
  advertise, re-pair, unpair.

---

## 11. Native bridges (Kotlin)

### Channels
| Channel | Direction | Owner |
|---|---|---|
| `dev.musecompanion/phone` (MethodChannel) | Dart → Kotlin | `PhoneBridge.kt` (1865 lines) |
| `dev.musecompanion/phone/wake_word_audio` (EventChannel, constant is `$CHANNEL/wake_word_audio`) | Kotlin → Dart | `PhoneBridge.kt` (16 kHz PCM mic stream) |
| `dev.musecompanion/ble` (MethodChannel) | Dart → Kotlin | `MainActivity.kt` → `GadgetBlePeripheral.kt` |
| `dev.musecompanion/ble_events` (EventChannel) | Kotlin → Dart | `MainActivity.kt` (write/connected/disconnected/mtu/error events) |

### `dev.musecompanion/phone` methods (Dart `PhoneBridge` → Kotlin)
Direct methods: `captureJpeg{facing}`, `adbInfo`, `startRecording`,
`stopRecording`, `recordingAmplitude`, `recordWav{seconds}`,
`speak{text}`, `stopSpeak`, `setSpeechVoice{name}`, `listVoices`,
`openTtsSettings`, `openNotificationAccess`, and the generic
`run{command, params}` which dispatches **every** `phone.*`, `usb.*` and
`device.health` command from section 3.9, plus the internal pseudo-command
`setUsbToggles{storage_enabled, serial_enabled}`. Event stream:
wake-word audio frames.
Kotlin-side extras: Camera2 JPEG capture (front/back, timeout-guarded),
TTS engine selection (prefers the Google TTS engine when present), voice
sanitisation (≤ 160 printable-ASCII chars), alarm/timer via `AlarmClock`
intents, SMS inbox read (latest 12), contacts search, calendar read
(next 15), media key events, ringer/DND/rotation/radio-status via system
settings intents (radios are status/open-only).

### BLE channel methods
`isSupported`, `isBluetoothOn`, `isAdvertising`, `currentMtu`,
`start{name, serviceUuid, rxUuid, txUuid, paired}`, `stop`,
`notify{packet}`, `disconnect`. Events: `{type: write|connected|
disconnected|mtu|error, data?, mtu?, message?}`.

### ScreenControl (`ScreenControl.kt` + `MuseAccessibilityService`)
An Android **AccessibilityService** (`BIND_ACCESSIBILITY_SERVICE`, config
`@xml/muse_accessibility_service`), enabled only by the user in system
Accessibility settings. Provides: `takeScreenshot` (API-30+
AccessibilityService screenshot → JPEG, scaled/compressed),
`dispatchGesture` taps (by coordinates/percent or by visible text) and
swipes, UI-tree walking for `phone.ui` (text, content description, bounds,
clickable/editable/focused/selected, ≤ 60 nodes), `ACTION_SET_TEXT` typing
into the focused/best-matching field, and global actions for
`phone.press` (back, home, recents, notifications, quick_settings,
lock screen, power dialog). It also resolves/launches apps and lists
launchable apps (used by `phone.launch_app`/`phone.list_apps`, which keeps
them working while the companion is backgrounded). Explicitly **not** a
shell and not a package-wide query.

### USB (`UsbOtgManager.kt`, `UsbSerialManager.kt`)
- OTG manager: `UsbManager` device enumeration, permission requests
  (broadcast-dialog flow), mounted-volume discovery via `StorageManager`,
  directory listing and file reads confined to removable volumes by
  canonical path.
- Serial manager: usb-serial-for-android probing (CDC-ACM, FTDI, CP210x,
  CH340, PL2303), session-keyed open ports with configurable baud
  (8N1 default), read/write/drain/purge, DTR/RTS control, port info
  (incl. CTS/DSR where the driver supports it). The manifest declares the
  `USB_DEVICE_ATTACHED` intent + `@xml/device_filter` on MainActivity.

### Other native pieces
`MainActivity.kt` (FlutterActivity, `singleTop`) also registers the BLE
channels and the share/USB intent handling. `MuseNotificationListener.kt`:
see section 9.

---

## 12. Other subsystems

- **MQTT** (`app/home_integrations.dart`): opt-in `mqtt_client` connection
  used **only** for `mqtt.publish`/`mqtt.status` — publish under one
  configured topic prefix (`muse/` default); absolute topics, wildcards
  and prefix escapes are refused. No subscription/command channel over MQTT.
- **Home integrations**: Home Assistant REST — `GET /api/states[/<entity>]`
  and `POST /api/services/<domain>/<service>` with the secure-storage
  long-lived token; status call reports config without secrets.
- **Sensors** (`app/sensors_snapshot.dart`): one-shot `sensors_plus`
  accelerometer/gyroscope/magnetometer snapshot for `sensors.read`;
  missing hardware reports unavailable rather than failing.
- **Vision / ML Kit** (`app/vision_analyze.dart`): Google ML Kit
  on-device text recognition + barcode scanning over workspace image
  files (`vision.analyze`); camera capture itself is native Camera2.
- **Dashboard + canvas**: Dashboard is a native Flutter screen (section 2),
  not a WebView. Canvas is the shared-document system: the agent creates
  documents with `canvas_create`/`canvas_update` (which fire a chat card),
  users browse/edit them in the canvas screens with version history and
  diffs; HTML-typed documents render in the sandboxed WebView below.
- **Agent memory** (`app/agent_memory.dart`): on-device long-term facts
  (`agent_memory.json`), injected into the local agent's system prompt and
  via `memory_remember`/`memory_recall`; contents never leave the phone
  except into the local model's prompt.
- **Event bus / status** (`app/event_bus.dart`, `app/agent_status.dart`,
  `app/activity_log.dart`): in-process pub/sub that feeds the Activity
  screen, the chat agent-status line, and tool labels.
- **Media queue** (`app/media_queue.dart`): `audioplayers`-backed queue
  (50 tracks) behind `media.*`.
- **Companion platform** (`app/companion_platform.dart`): app-side
  implementations of the executor's display/health interfaces (character
  download + cache, battery via `battery_plus`, device info via
  `device_info_plus`, connectivity via `connectivity_plus`, wakelock via
  `wakelock_plus`).

---

## 13. Permissions (from `AndroidManifest.xml`)

- **Link**: `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, `BLUETOOTH` +
  `BLUETOOTH_ADMIN` (maxSdk 30), feature `android.hardware.bluetooth_le`
  (required), `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`,
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
- **Voice/vision**: `RECORD_AUDIO`, `CAMERA`, `FLASHLIGHT`,
  `MODIFY_AUDIO_SETTINGS`; features camera + camera.flash (not required).
- **Phone control**: `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`,
  `READ_CONTACTS`, `READ_CALENDAR`, `READ_SMS`, `SEND_SMS`, `CALL_PHONE`,
  `com.android.alarm.permission.SET_ALARM`, `VIBRATE`, `WAKE_LOCK`,
  `ACCESS_WIFI_STATE`, `ACCESS_NOTIFICATION_POLICY`, `WRITE_SETTINGS`.
- **USB**: feature `android.hardware.usb.host` (not required).
- **Services**: foreground service (connectedDevice), notification listener
  (`BIND_NOTIFICATION_LISTENER_SERVICE`), accessibility service
  (`BIND_ACCESSIBILITY_SERVICE`) — the latter two are user-granted in
  system settings, not runtime permissions.
- **Package-visibility queries**: `PROCESS_TEXT`, launcher `MAIN`,
  `VIEW https`, `DIAL`, `SENDTO smsto`, `SET_ALARM`, `SET_TIMER`,
  `TTS_SERVICE` — deliberately narrow, no package-wide query.
- Application: `usesCleartextTraffic="true"` (LAN LM Studio / local TTS /
  plain-http character images).

---

## 14. WebView uses — every place, and why

| Where | Engine | Why |
|---|---|---|
| 3D avatar stage (`model_viewer_plus`) | `flutter_inappwebview` (via the package; pinned by `dependency_overrides` to `flutter_inappwebview 6.2.0-beta.3` for an AGP-9 ProGuard fix) | Renders GLB character models (`display.draw_url` with a GLB, `assets/avatar/duck.glb`). This is why minSdk is 24. The primary 3D stage in `avatar_3d_stage.dart` uses `flutter_3d_controller` instead — both paths exist. |
| Canvas HTML documents (`ui/canvas_screen.dart` `_HtmlView`) | `webview_flutter` | Sandboxed rendering of HTML/SVG canvas documents; the controller loads only the document's own content — navigation is locked down so a document can never steer the WebView to an attacker URL. |
| Mermaid diagrams (`ui/markdown_builders.dart`) | Offscreen `webview_flutter` | Runs the bundled `mermaid.min.js` offline to turn fenced Mermaid source into SVG, then shows the SVG natively with pinch-to-zoom. No network, WebView never visible. |
| Dashboard / Diagnostics | — | **Not** WebViews — plain Flutter screens (a porter sometimes assumes a web dashboard; there is none). |

---

## Appendix: file map for the porter

- Protocol (pure Dart, port first): `app/lib/src/gadget/` —
  `proto.dart` (protobuf codec), `envelope.dart`, `framing.dart`,
  `noise_xx.dart`, `transport.dart`, `p256.dart`, `pairing.dart`,
  `ble_framing.dart`, `ble_setup.dart`, `link_client.dart`, `invoke.dart`,
  `muse_api.dart`, `identity.dart`, `service.dart`, `commands.dart`,
  `phone_actions.dart`, `chat_events.dart`.
- App layer: `app/lib/app/` (36 files — storage, chat, captions, avatar
  life/motion, BLE manager, foreground, voice, agent, integrations).
- UI: `app/lib/ui/` (21 files).
- Native: the 7 Kotlin files listed in section 11.
- Tests: `app/test/{app,gadget,ui,helpers}` + `testdata/link_pairing_v5.json`
  golden vectors — a port should pass the same vectors (pairing, Noise,
  envelope, framing, invoke shapes, chat events).

---

# Native port — results (2026-12-16)

The native Kotlin + Jetpack Compose port lives in `native-app/`
(applicationId `dev.musecompanion.muse_companion`; debug builds take
a `.dev` suffix so they install beside the shipping app). Version is
unified to **0.3.2-native.1** (the Flutter build's `main.dart`
hardcoded 0.2.7 against pubspec 0.3.2+14; the port follows pubspec).

## Architecture

- The Flutter build's own Kotlin bridges are carried over **byte-
  identical** (PhoneBridge, ScreenControl + MuseAccessibilityService,
  UsbOtgManager, UsbSerialManager, GadgetBlePeripheral,
  MuseNotificationListener). They were written against Flutter's
  MethodChannel/EventChannel, so the port ships a small in-process
  channel shim (`io.flutter.plugin.common`, `ChannelHub`) and the app
  plays Dart's role. `MuseBridge` is the app-side facade.
- Protocol layer ported 1:1 and validated before UI work: BLE pairing
  v5 (P-256 ECDH + HKDF-SHA256 + AES-256-GCM) replays the repo's
  golden test vector exactly (transcript, keys, session id, and the
  client-finished record all match); Noise_XX_25519_AESGCM_SHA256
  (X25519 via BouncyCastle), the protobuf service envelope, chunk
  framing, the link session (register / heartbeat / invokes, max 4
  concurrent / chat subscribe with seq dedupe), the BLE SetupController,
  and the token-refresh connection loop with its backoff rules.
- The persistent connection lives behind a real foreground service
  (`LinkForegroundService`, connectedDevice type, channel `muse_link`,
  state-mirroring notification with Stop) — the process class the
  low-memory killer reaps last, which is the property that fixes the
  LOW_MEMORY companion kills.
- The on-device agent is ported: LM Studio tool-calling loop
  (max 10 rounds, role-based model resolution), the 44-tool catalogue
  mapped onto the same command executor the link uses, approval-gated
  tools routed through the approval service (denial returns
  `denied: …` to the model), SystemOne narrowing (fail-open), canvas
  tools, and file-backed agent memory.

## Parity against the inventory

Ported: all 13 screens (6 drawer tabs + Dashboard, Diagnostics,
Agent Memory, Canvas list/document, Live, Pairing) + the approval
overlay; all 87 registered commands including `local_ai.run_task`;
BLE pairing v5 + provisioning (verify-then-commit, `provision_*`
failure statuses, session-gone direct save); Noise link session;
chat with history persistence, offline outbox, voice notes, share
intake, canvas cards; voice (hold-to-talk, Android/OpenRouter/local
TTS routing, openWakeWord "Hey Jarvis" pipeline with the same
threshold formula, Live listen→think→speak loop with 5-minute idle
end); approvals (once / always / deny, 60 s modal, notification
fallback with Allow/Deny actions); Home Assistant + publish-only
MQTT bridge (30 s state cadence, default prefix `muse/`); auto-
capture loop; USB storage/serial through the original bridges;
settings with the exact `muse_settings_` keys and secure-storage
key names of the Flutter build.

Partial / different, honestly:
- **Chat markdown** renders a subset (headers, bullets, bold,
  italic, inline code, fenced code, links). The Flutter build's
  KaTeX, Mermaid, and table rendering are not reproduced.
- **3D stage**: a GLB character falls back to the bundled pose
  videos (the video stage). The pixel stage and video stage are
  fully ported, including the avatar_motion pose curves.
- **Canvas** renders in one sandboxed WebView (no JS bridges, no
  file access) — the app's only WebView, justified because canvas
  documents are arbitrary agent-authored HTML, exactly as in the
  Flutter build.
- **Theme**: the port defaults to the dark palette (the glossy
  backdrop is dark in both Flutter themes); the light palette is
  available in Settings but is not the default. Material3 does not
  seed LocalContentColor from the color scheme, so the theme
  provides it explicitly.
- The Muse link protocol has **no per-turn cancel and no choice
  messages** (those were Hermes), so the native chat has no stop
  button and no choice dialog — matching the Flutter build's wire
  behavior.
- Untested end-to-end (no counterpart available during the port):
  a full BLE pairing + Noise session against a live Muse VM (the
  crypto is vector-verified and the wizard advertises/connects, but
  no second device completed a pairing), USB serial/OTG with a real
  device attached, HA/MQTT against a live broker, wake word against
  real speech, and the local agent against a live LM Studio model.

## Design parity

The look is ported, not approximated: exact palette from
`muse_theme.dart` (museBlue #1877F2, deep #0A3F86, ink #07101C,
night #0C1828, card #14305A, input #13233C, mist #F4F8FF), the
glossy bubble backdrop image, the floating bubble top bar (menu,
glossy Juno logo, pulse icon, white bold agent-name title, theme
moon, battery %), the slide-in drawer (ink, logo header, bubble
pill on the active row — there is no bottom navigation bar in the
original), bubble cards/buttons at radius 22 with the gloss band,
and the Companion layout (mic + letter-spaced status, round stage,
"Tap to pet, hold to talk", caption bubble, green-dot agent chip).
Muse has **no profile chip** (that was Hermes) and none was added.

Verified side-by-side on the Moto G (original vs native, Companion
screen, landscape): same backdrop, top bar, stage treatment, and
caption/chip arrangement. Remaining visual differences: (1) the
native stage on a fresh install shows the bundled Juno logo
pixelated at a 64-pixel grid — the original's pixel stage does the
same treatment of whatever character it holds; the comparison shot
of the original held a drawn 3D-style character while the native
install was unpaired and undrawn; (2) status read PAIRING on the
native shot (fresh, unpaired install) vs READY on the paired
original; (3) the native caption bubble renders at its minimum
height when the caption is empty.

## On-device verification (Moto G, 2026-12-16)

- `./gradlew assembleDebug` — BUILD SUCCESSFUL.
- Installed as `dev.musecompanion.muse_companion.dev` beside the
  shipping app; the shipping app was never uninstalled, overwritten,
  or data-cleared. One-client rule observed throughout: other
  companion clients were force-stopped before each launch and the
  .dev build was force-stopped when each round ended. (Note: the
  shipping app's process respawns after force-stop because Android
  keeps its notification-listener service bound; its link service
  does not resume from that stub.)
- Screenshots: Pairing wizard (identity generated —
  `homelink-<suffix>` / `MuseGadget<SUFFIX>` consistent), BLE
  advertising started from the wizard (button state + "Advertising…"
  line), Companion screen, drawer.
- Memory (dumpsys meminfo, same phone, idle at Companion):
  native .dev **TOTAL PSS 253,501 KB** (SwapPss 295 KB, Graphics
  59,976 KB, one process, WebViews: 0) vs the shipping Flutter app
  fully launched **TOTAL PSS 432,832 KB**. PSS swings with system
  pressure; the structural wins are the absence of the Flutter
  engine and of any Chromium renderer process, and the foreground-
  service link.
