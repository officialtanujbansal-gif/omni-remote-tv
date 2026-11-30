# OmniRemote TV

OmniRemote TV is a phone remote for Android TV, Google TV and compatible Fire TV devices. The TV is the **receiver**; the Android phone is the **sender/controller**.

## Download APKs

- **[Download OmniRemote TV receiver APK](https://raw.githubusercontent.com/officialtanujbansal-gif/omni-remote-tv/apk-download-tv/OmniRemote-TV.apk)** — install on the TV / Fire TV.
- **[Download OmniRemote Phone APK](https://raw.githubusercontent.com/officialtanujbansal-gif/omni-remote-tv/apk-download-phone/OmniRemote-Phone.apk)** — install on the Android phone.

The links are refreshed by the corresponding GitHub Actions workflows after successful builds. These are debug-signed APKs for sideload testing, not store releases.

## Two local connection modes

Both receiver transports are started by the TV app. The user changes the active mode in the phone app; the TV remains the receiver in both modes.

### Bluetooth

- Uses one persistent Bluetooth Classic RFCOMM connection.
- Pair the phone and TV once in Android Bluetooth Settings.
- On the phone, select **Bluetooth** and tap the paired TV.
- Commands use the already-open socket; no repeated connect-per-button behavior.

### Wi-Fi Sync

- Uses one persistent local TCP connection; it does not use WebSockets.
- Connect the phone and TV to the same Wi-Fi router / local network.
- On the phone, select **Wi-Fi Sync**, find the TV, and connect.
- First-time Wi-Fi pairing requires the six-digit code shown on the TV screen. The phone then stores a per-phone token so later connections do not require the code again.
- If discovery does not list the TV, enter its local IP address manually. The receiver listens on TCP port `39871`.

### Change mode

Open **OmniRemote Phone** and switch between **Bluetooth** and **Wi-Fi Sync** at the top of the app. Changing mode closes the old connection and displays the devices for the selected transport.

## Controls

The phone remote sends D-pad directions, Select, Back, Home, Volume Up/Down, Mute and Power Menu. D-pad support is dependent on the TV operating-system version and firmware. The TV's **Enable Remote Input** button opens Accessibility settings; enable OmniRemote TV input for the supported system actions.

## Important compatibility limits

- Bluetooth requires the phone to be within normal Bluetooth range.
- Wi-Fi Sync requires both devices to be on the same local network. It does not work across different routers or from another city.
- The current Android projects target API 35. Android 17's local-network permission enforcement applies to apps targeting API 37 or higher; when raising the target SDK to 37, add and request `ACCESS_LOCAL_NETWORK` before local Wi-Fi discovery / TCP connections. See the [Android local network permission guide](https://developer.android.com/privacy-and-security/local-network-permission).
- Full system-wide D-pad actions through AccessibilityService require Android API 33 / Android 13 or newer. Older Fire OS builds may connect but may not support directional control through this implementation.
- Some TV / Fire TV firmware may restrict hosting incoming RFCOMM or local TCP servers. CI compilation cannot prove the vendor permits those services; test on the exact TV model.
- Power Menu opens the system power dialog. It does not guarantee waking a fully powered-off TV.
- The Android phone companion is required for Bluetooth Classic. The browser remote is not the Bluetooth client.

## Install and pair

1. Install the TV APK on the television.
2. Open OmniRemote TV and press **Start Bluetooth + Wi-Fi Receivers**.
3. For Bluetooth, allow Bluetooth permissions and discoverability, then pair the TV once in phone Bluetooth Settings.
4. For Wi-Fi, connect both devices to the same router.
5. Install OmniRemote Phone and grant Nearby devices permission when requested.
6. Choose Bluetooth or Wi-Fi Sync in the phone app. For first Wi-Fi pairing, enter the six-digit code displayed on the TV.
7. Enable OmniRemote TV input under Accessibility settings on the TV if system navigation controls need it.
8. Keep the TV receiver service running while using the remote.

## Build from source

Requirements: JDK 17, Android SDK Platform 35 and Gradle 8.10.2.

TV receiver:

```bash
cd omni-remote-tv
gradle --no-daemon :app:assembleDebug
```

Phone companion:

```bash
cd omni-remote-phone
gradle --no-daemon :app:assembleDebug
```

Both output to `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds and uploads each APK as a workflow artifact and updates the stable download branch after a successful build.

## Wi-Fi protocol

The phone and TV use newline-delimited JSON over one TCP connection. The TV validates the first connection using a six-digit pairing code and persists the remote token hash. Later connections authenticate using that saved token. Only an allow-list of remote actions is accepted.

Bluetooth uses the secure RFCOMM service UUID:

```
6f6d6e69-7265-6d6f-7465-74762d303031
```

## Cloud relay backend for a new web front end

The repository also contains a cloud WebSocket relay in `cloud-relay/`. This is the backend contract intended for a Google AI Studio-generated phone/controller front end.

- WebSocket endpoint: `wss://YOUR_BACKEND_HOST/ws`
- Health check: `https://YOUR_BACKEND_HOST/healthz`
- Protocol and JSON message contract: [cloud-relay/PROTOCOL.md](cloud-relay/PROTOCOL.md)
- Copy-paste Google AI Studio front-end prompt: [cloud-relay/GOOGLE_AI_STUDIO_FRONTEND_PROMPT.md](cloud-relay/GOOGLE_AI_STUDIO_FRONTEND_PROMPT.md)
- Pairing is approved on the TV, not silently on the phone.
- The relay authenticates both roles, forwards only allow-listed commands, routes acknowledgements to the requesting phone, and returns a timeout error if the TV does not acknowledge a command.
- Configure `OR_ALLOWED_ORIGINS` to the exact deployed front-end origin(s), and keep `OR_DATA_DIR` on persistent storage.

**Important integration gap:** the current Android TV and phone APKs still use their direct Bluetooth / local TCP implementation. The Android TV APK has not yet been connected to the cloud relay. A web front end can authenticate with this backend, but it cannot control the TV until the TV app implements the `tv_hello`, `pair_request`, `control`, and `command_result` WebSocket messages described in the protocol document.

## Validation status

The TV and phone APK projects compile in GitHub Actions. The receiver has separate Bluetooth and Wi-Fi listeners, and the phone has a mode selector for both transports. Physical connection tests on actual Android TV / Fire TV hardware are still required, particularly because some vendor firmware may block incoming sockets or background services.