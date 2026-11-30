# Google AI Studio prompt: OmniRemote phone front end

Build a production-minded, mobile-first **front end only** for OmniRemote. It is a phone remote for Android TV / Fire TV. The TV is the receiver and the phone is the controller.

## Important architecture constraints

- The existing backend is the Node.js WebSocket relay in `cloud-relay/`.
- The WebSocket endpoint is supplied at build/runtime through `VITE_OMNIREMOTE_WS_URL`, for example `wss://YOUR_BACKEND_HOST/ws`.
- Follow the exact message contract in `cloud-relay/PROTOCOL.md`.
- Do not create another backend, database, authentication provider, Firebase project, Supabase project, REST command API, or fake device-discovery service.
- Browser clients must use WebSocket over WSS. Do not attempt Bluetooth Classic RFCOMM, raw TCP sockets, mDNS/NSD, or local IP scanning from the browser.
- This browser UI supports **Cloud Sync only**. Do not show non-working Bluetooth or Local Wi-Fi mode switches. Those require a separate native Android transport.
- Do not claim that the TV is online just because the phone's WebSocket is connected.

## Technology and code organization

Use React + TypeScript with reusable components and a clean, small architecture. Inspect the starter project first and preserve its working build setup. Create:
- `src/config.ts`: read and validate `VITE_OMNIREMOTE_WS_URL`.
- `src/lib/relayClient.ts`: typed WebSocket client, message parsing, connection lifecycle, reconnect policy, and command correlation.
- `src/hooks/useOmniRemote.ts`: React state hook that subscribes to the relay client.
- Components for pairing, connection status, remote controls, and toast/error feedback.

Keep socket operations out of React render functions. Create one WebSocket per app session, not one socket per button. Clean up event listeners and timers on unmount. Do not use polling for remote commands.

## Connection and pairing flow

On first launch:
1. Create a stable `remoteId` using `crypto.randomUUID()` (remove hyphens if needed).
2. Create a 32-byte random `remoteToken` using `crypto.getRandomValues()`, encoded as base64url.
3. Persist `remoteId` and `remoteToken` in localStorage for this prototype. Never print or log them.
4. Open the WebSocket from `VITE_OMNIREMOTE_WS_URL`.
5. Show a pairing screen with a six-digit code input. The code is displayed by the TV receiver app.
6. After the user enters the code, send:
   ```json
   {
     "type": "phone_pair",
     "code": "123456",
     "remoteId": "stable-phone-id",
     "remoteToken": "random-phone-token",
     "remoteName": "My phone"
   }
   ```
7. On `pair_waiting`, show “Approve this phone on your TV” and a clear waiting state.
8. On `paired`, save the returned `deviceId` with the existing phone credentials and show the remote view.
9. On `pair_denied`, explain that pairing was declined and allow another attempt.
10. On `pair_code_expired` or another pairing error, keep the user on the pairing screen and explain the next step.

On later launches, if saved `deviceId`, `remoteId`, and `remoteToken` exist, send `phone_auth` after the WebSocket opens:
```json
{
  "type": "phone_auth",
  "deviceId": "saved-device-id",
  "remoteId": "saved-phone-id",
  "remoteToken": "saved-phone-token"
}
```
Treat `phone_ready` as authenticated. If the server returns `auth_failed`, remove the invalid saved pairing and show the pairing screen. Do not erase valid credentials for temporary network errors.

## Typed WebSocket protocol

Handle these server messages:
- `paired`: pairing succeeded. Save its `deviceId`.
- `pair_waiting`: waiting for approval on the TV.
- `pair_denied`: TV declined pairing.
- `phone_ready`: stored phone credentials accepted.
- `tv_status`: update TV online/offline state and device name.
- `tv_capabilities`: display whether D-pad/accessibility support is available.
- `command_result`: resolve the matching pending command by ID.
- `error`: show a readable, actionable message. Handle `auth_failed`, `pair_code_expired`, `pair_rate_limited`, and connection errors separately.
- `unpaired`: clear the stored TV pairing and return to the pairing screen.

For each remote press, send:
```json
{
  "type": "control",
  "deviceId": "paired-device-id",
  "id": "unique-command-id",
  "action": "select"
}
```
Generate a unique command ID for every action. Supported actions are exactly:
`up`, `down`, `left`, `right`, `select`, `back`, `home`, `volume_up`, `volume_down`, `mute`, `power_menu`.

The relay sends a correlated `command_result` to the same phone. Show a brief failure message for `tv_offline`, `command_timeout`, `unsupported_action`, or TV execution failure. Do not display “sent successfully” before an acknowledgement arrives.

## Reconnection and responsiveness

- Use one persistent WebSocket. Reconnect after an unexpected close using exponential backoff of 1, 2, 4, 8, 16, then 30 seconds maximum, with random jitter.
- Do not create duplicate reconnect loops. Reset the backoff only after a stable authenticated connection.
- Preserve the pairing credentials during temporary outages.
- Maintain separate states for WebSocket connection, phone authentication, TV online/offline, and TV capability.
- Disable remote controls until the phone is authenticated and the TV is online.
- Track pending commands. Remove them on acknowledgement, timeout, disconnect, or unmount.
- Use a short UI acknowledgement timeout consistent with the backend's command timeout. Never leave a spinner running forever.
- For directional buttons, send immediately on pointer-down, optionally repeat at a controlled 180–220 ms interval while held, and stop on pointer-up, pointer-cancel, pointer-leave, or lost focus. Do not flood the relay.
- Support touch, mouse, keyboard, and screen readers. Prevent text selection and accidental page zoom on the directional pad without blocking normal page accessibility.
- Add clear empty, loading, pairing, connected, TV-offline, reconnecting, and error states.

## UI design

Create a polished dark remote-control interface:
- Mobile-first, responsive from 320 px phone widths upward.
- Graphite/near-black background, restrained deep-red accent, muted grey secondary text, subtle borders, rounded panels, and clear contrast.
- Compact top bar with OmniRemote branding and a connection status pill.
- Pairing screen: simple TV icon/illustration, code input with six separated visual digits but one accessible input, Connect button, and precise instructions.
- Remote screen: connected TV name, “TV Online” / “TV Offline” status, large thumb-friendly circular D-pad with a prominent Select center button, then Back, Home, Power Menu, Mute, Volume Down and Volume Up controls.
- Keep the D-pad centered and never let buttons overlap at narrow widths. Use CSS grid/flexbox and safe-area insets.
- Use visible pressed states and subtle motion only. Do not use heavy animations, fake scan results, fake battery values, or decorative controls that do nothing.
- If the TV reports that accessibility is disabled or D-pad is unsupported, show a clear compatibility note without hiding supported buttons.
- Include a Settings sheet with the paired TV name, connection diagnostics, and an Unpair action. Unpair sends `{"type":"phone_unpair"}`, then clears local pairing data only after `unpaired`.
- Add an unobtrusive Diagnostics section showing WebSocket status, authenticated status, TV status, last event, and last error. Never expose tokens or pairing secrets there.

## Configuration and completion requirements

- If `VITE_OMNIREMOTE_WS_URL` is missing or is not a `wss://` URL in production, show a clear configuration error. Do not silently substitute a fake URL.
- Do not hard-code a deployment hostname. Do not expose server-side secrets in the browser.
- Ensure the deployed front-end origin is added to the backend's `OR_ALLOWED_ORIGINS` environment variable.
- Provide a README with the environment variable and run/build instructions.
- Add unit tests for message parsing, connection state transitions, reconnect behavior, and command correlation.
- Run the app build and tests. Fix TypeScript errors, broken imports, and mobile overflow before declaring completion.
- Do not change the backend protocol. If something appears missing, report it instead of inventing a new message type.

Deliver a working responsive front end connected to the existing WebSocket protocol, not a static mockup.
