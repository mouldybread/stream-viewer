# Home Assistant (ESPHome)

Stream Viewer can appear in Home Assistant as an ESPHome device. Home Assistant then shows the controls and states of the app as entities, and can call two services. The app is not an ESP device: it speaks the ESPHome native API on port 6055 (or the next free port up to 6074) and nothing more. The HTTP API on port 9090 does not change. For how it works inside, see `docs/design/esphome.md`.

The feature is off until you turn it on.

## Turn it on

1. Open the control page of the app: `http://<DEVICE_IP>:9090`.
2. Find the box **Home Assistant (ESPHome)** and turn the switch on.
3. The box shows the device name (`stream-viewer-` and four letters or digits), the port in use (6055 unless another program holds it) and the number of connected clients. The switch says **On** when the server is listening. If another app already uses port 6055, Stream Viewer takes the next free port (6056, 6057 and so on up to 6074) and the box shows it. If it stays on **Starting**, all of those ports are in use.

Turning the switch off closes the port, disconnects every client and removes the device from mDNS.


## The port

Each of these ESPHome apps has its own default port, so several of them on one device do not take each other's port when they start in a different order: Glasshouse 6053, DisplayLauncher 6054, Stream Viewer 6055, ADB Auto Enable 6056. Before this change the app started at 6053. The fallback to the next free port is kept for anything else that holds the port.

## Add it to Home Assistant

1. On the control page press **Show key** (the key is hidden again after a minute) or **Copy key**. Copy puts the key on the clipboard without showing it.
2. In Home Assistant open **Settings**, **Devices & services**. If the device was found it is listed under discovered devices: press **Configure**. If it is not listed, press **Add integration**, choose **ESPHome**, and enter the IP address of the device and the port shown in the box (6055 unless another app holds it). If the port in the box changes later, give Home Assistant the new port: a device added by hand keeps the port it was given.
3. Paste the key when Home Assistant asks for the encryption key.

Release builds of the app accept encrypted connections only. A connection without the right key is refused and Home Assistant reports a wrong or missing key.

## The key

- The key is 32 random bytes written as base64 (44 characters). The app makes it the first time it is needed and keeps it in its private storage until you replace it.
- The control page shows it only when you ask, hides it again after 60 seconds at most, and never stores it in the browser.
- **Regenerate key** needs two presses within three seconds. It makes a new key and disconnects every client at once. Home Assistant cannot connect again until you give it the new key. There is no undo: the old key is gone.
- The key travels over plain HTTP on port 9090, like the access code. Read it only on a network you trust.

## Entities

These are always there:

| Entity | Kind | What it does |
|---|---|---|
| Stop playback | button | Stops the tour and playback, and returns to the idle screen |
| Tour | switch | On starts the tour with the Tour interval below (nothing happens if it is already running). Off stops the tour and the current camera keeps playing |
| Burn-in protection | switch (config) | Same as the page setting |
| Low-power mode | switch (config) | Same as the page setting |
| Player | select (config) | `webview` or `media3`, applies to the next camera that starts |
| Tour interval | number (config) | 5 to 3600 seconds, used when the Tour switch starts the tour |
| Playing now | text sensor | The stream that is playing |
| Playing | binary sensor | Whether something is playing |
| Screen open | binary sensor (diagnostic) | Whether the Stream Viewer screen is open |
| Protocol | text sensor (diagnostic) | The protocol of the playing stream |
| Default stream | select (config) | The stream played by default; `None` clears it |

Only when the app's device admin is active:

| Entity | Kind | What it does |
|---|---|---|
| Screen power | switch | Off turns the screen off (`DevicePolicyManager.lockNow()`), on wakes it. The state is whether the screen is on |

The device admin is turned on once with `adb shell dpm set-active-admin com.tpn.streamviewer/.service.ScreenAdminReceiver`. Home Assistant gets the switch the next time the app checks the list (it closes the connection and Home Assistant reads the new list). While the admin is active, Android does not let the app be uninstalled; turn it off first with `adb shell dpm remove-active-admin com.tpn.streamviewer/.service.ScreenAdminReceiver`.

With at least one saved camera there are two more kinds:

| Entity | Kind | What it does |
|---|---|---|
| Show camera | select | Plays the chosen camera |
| Tour: <camera name> | switch, one per camera | Whether the camera is part of the tour (enabled) |

Notes:

- A command that needs the screen follows the same rule as the HTTP API: if the screen is not open the command is kept and runs when it opens.
- A change made on the device or over HTTP reaches Home Assistant within about a second.
- When a camera is added, renamed or removed, the app closes its connections. Home Assistant connects again within moments and reads the new list. This is expected.

## Services

| Service | Arguments | What it does |
|---|---|---|
| `play_stream` | `stream_name` (a saved camera), `protocol` (optional, default `webrtc`) | Plays the camera with the go2rtc server saved in the app. Refused when no go2rtc address is saved or the name is not a saved camera |
| `start_tour` | `duration` (optional, 5 to 3600 seconds; 0 or left out uses the Tour interval) | Starts the tour |

A refused call does nothing and is logged by service name only.

## What it does not do

- There is no password login. The key is the only login.
- `add_stream` is not available, because its source URL carries camera passwords and Home Assistant would store it.
- Nothing that is specific to an ESP device (Bluetooth proxy, voice assistant, OTA updates, log streaming) is supported.

## Troubleshooting

| Problem | What to check |
|---|---|
| The switch stays on **Starting** | Every port from 6055 to 6074 is in use. Close the other app, or turn the switch off and on |
| Home Assistant does not find the device | Add it by IP address and the port shown in the box (6055 unless another app holds it). Discovery uses multicast, which some routers and VLANs block |
| Home Assistant says the key is wrong | Copy the key again from the control page. If you regenerated the key, give Home Assistant the new one |
| The device name in Home Assistant is not the one in the box | The app can only advertise Android's own host name; Home Assistant takes the name from the app once it has connected |
| All entities disappeared for a moment | A camera was added, renamed or removed; Home Assistant reconnects by itself |
