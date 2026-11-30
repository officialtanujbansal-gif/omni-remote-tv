# OmniRemote cloud relay protocol

This document is the backend contract for the phone web front end and the Android TV receiver agent.

## Connection model

- The TV is the receiver. It opens one outbound WebSocket connection to the relay and registers with `tv_hello`.
- The phone is the controller. It opens one outbound WebSocket connection and authenticates with `phone_auth` or pairs with `phone_pair`.
- The relay forwards allow-listed commands from an authenticated phone to the registered TV. The TV executes the action locally and returns `command_result`.
- Both clients connect to the relay. The TV does not need an inbound port, port forwarding, manual IP address, or mDNS discovery.
- Use `wss://YOUR_BACKEND_HOST/ws` in production. Do not use plain `ws://` over the public internet.

The cloud relay is not the same as direct Bluetooth RFCOMM or the local TCP listener on port 39871. Those are separate local transports. A Google AI Studio browser front end should use this WebSocket relay, not attempt to access Bluetooth Classic or open arbitrary TCP sockets.

## WebSocket endpoint

```
wss://YOUR_BACKEND_HOST/ws
```

The server accepts JSON messages. Maximum message size is 16 KiB. The server sends WebSocket ping frames every 30 seconds; standard WebSocket clients should answer pong frames automatically.

## TV receiver messages

### Register

The TV creates and stores a stable random `deviceId` and a high-entropy `deviceToken` on first launch. Keep both in private app storage. Never hard-code one shared credential across TVs.

```json
{
  "type": "tv_hello",
  "deviceId": "stable-device-id-at-least-16-chars",
  "deviceToken": "high-entropy-random-token-at-least-32-chars",
  "deviceName": "Living Room TV",
  "platform": "android-tv"
}
```

Use `platform: "android-tv"` or `platform: "fire-tv"`.

Expected responses:
- `tv_ready`: the TV is registered and connected.
- `pairing_code`: a six-digit code for first-time phone pairing. It expires after four minutes and is replaced when it expires or a pairing attempt completes.

### Approve or deny a phone

The TV receives:

```json
{
  "type": "pair_request",
  "requestId": "relay-generated-request-id",
  "remoteName": "My phone",
  "deviceName": "Living Room TV"
}
```

After the user approves or denies on the TV, send:

```json
{
  "type": "pair_decision",
  "requestId": "same-request-id",
  "approved": true
}
```

Do not approve a pairing request automatically. The person at the TV must explicitly approve it.

### Execute a command

The TV receives:

```json
{
  "type": "control",
  "id": "relay-generated-command-id",
  "clientCommandId": "phone-generated-id",
  "action": "left"
}
```

Execute only the supported action. Return:

```json
{
  "type": "command_result",
  "id": "same-relay-generated-command-id",
  "success": true,
  "reason": "ok"
}
```

Allowed actions: `up`, `down`, `left`, `right`, `select`, `back`, `home`, `volume_up`, `volume_down`, `mute`, `power_menu`.

### Report capabilities

After registration and whenever they change, send:

```json
{
  "type": "tv_capabilities",
  "apiLevel": 35,
  "androidVersion": "15",
  "dpad": true,
  "accessibilityEnabled": true
}
```

The phone receives a `tv_capabilities` event.

## Phone controller messages

### First-time pairing

The user enters the current six-digit code displayed on the TV. The browser creates a random `remoteId` and a high-entropy `remoteToken`, then stores them locally so the same phone can reconnect. Send:

```json
{
  "type": "phone_pair",
  "code": "123456",
  "remoteId": "stable-phone-id-at-least-16-chars",
  "remoteToken": "high-entropy-random-token-at-least-32-chars",
  "remoteName": "My phone"
}
```

Expected events:
- `pair_waiting`: show “Approve this phone on your TV”.
- `paired`: pairing approved; save the returned `deviceId` with the phone credentials.
- `pair_denied`: show that pairing was denied.
- `error`: show the supplied human-readable message and allow retry.

### Reconnect

After a successful pairing, reconnect using the saved credentials:

```json
{
  "type": "phone_auth",
  "deviceId": "device-id-returned-by-the-relay",
  "remoteId": "saved-phone-id",
  "remoteToken": "saved-phone-token"
}
```

Expected events:
- `phone_ready`: authentication succeeded.
- `tv_status`: current online/offline state.
- `tv_capabilities`: supported TV capabilities.

If the server returns `auth_failed`, clear the invalid saved pairing and ask the user to pair again.

### Send a remote command

```json
{
  "type": "control",
  "deviceId": "paired-device-id",
  "id": "unique-phone-command-id",
  "action": "select"
}
```

The relay returns a correlated `command_result` to the same phone. The `id` matches the phone-generated ID. Possible failure reasons include `unsupported_action`, `tv_offline`, and `command_timeout`.

### Unpair

```json
{ "type": "phone_unpair" }
```

On `unpaired`, delete the stored device and remote credentials from the browser.

## Front-end state machine

Keep connection status separate from TV online status and pairing status.

1. `disconnected`: no WebSocket.
2. `connecting`: WebSocket opening.
3. `authenticating`: sending `phone_auth` or `phone_pair`.
4. `waiting_for_tv_approval`: received `pair_waiting`.
5. `paired_tv_online`: authenticated and `tv_status.online === true`.
6. `paired_tv_offline`: authenticated but `tv_status.online === false`.
7. `reconnecting`: socket closed; retrying with exponential backoff and jitter.
8. `error`: show a useful error, retain valid credentials unless the server specifically reports `auth_failed`.

Disable remote buttons until the phone is authenticated and the TV is online. A button press sends one command; directional repeat may send at a controlled interval while held. Never send commands in a tight render loop.

## Reliability and security requirements

- Use a single WebSocket per app session. Do not open a new socket for every button press.
- Reconnect automatically after close/error using exponential backoff (1, 2, 4, 8, 16, then 30 seconds maximum) plus random jitter.
- Do not mark the TV online merely because the phone WebSocket is open. Wait for `tv_status`.
- Correlate each command with its `id`; the relay returns `command_timeout` if the TV does not acknowledge it within the configured interval.
- Treat all server messages as untrusted input and validate `type`, `action`, and expected field types.
- Do not log pairing codes, device tokens, remote tokens, or full credential-bearing messages.
- Store phone credentials only in the browser's local storage for this prototype. For a production mobile app, use platform secure storage.
- Pairing requires explicit approval on the TV. Never bypass that approval.
- Configure `OR_ALLOWED_ORIGINS` to the exact deployed front-end origin(s), comma-separated. Do not allow every origin in production.
- Deploy behind HTTPS/TLS so browser clients use WSS.
- Persist `OR_DATA_DIR` on a persistent disk. The relay stores token hashes, not raw tokens.
- This relay does not itself provide encryption for local Bluetooth or local TCP transports. Use the WSS relay for internet or untrusted networks.

## Deployment

The repository includes `render.yaml` and a Dockerfile for the relay. Deploy the repository using the Render Blueprint. Set `OR_ALLOWED_ORIGINS` to the actual front-end origin after the front end is deployed. The service health endpoint is:

```
https://YOUR_BACKEND_HOST/healthz
```

Optional environment variable:
- `OR_COMMAND_TIMEOUT_MS`: command acknowledgement timeout in milliseconds; default 5000, limited to 1000–15000.

The server does not automatically connect the existing Android TV APK to the relay. The TV app must implement the TV receiver messages above before a web front end can control it.
