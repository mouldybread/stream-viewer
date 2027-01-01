# Stream Viewer API

The server listens on port 9090 of the device: `http://<DEVICE_IP>:9090`. Use the device's IP address, not a hostname; requests with another `Host` header are refused with 403. The port never changes: if 9090 is busy the app keeps retrying it.

The server runs in a background service with a notification, so it answers when the Stream Viewer screen is closed, after a reboot and after an update. Commands that need the screen (play, tour) are kept until it opens, see 202 below.

## Endpoints

### Camera Management
- `GET /api/cameras` - Get all cameras (full JSON)
- `GET /api/camera-names` - Get camera names as comma-separated list
- `POST /api/cameras` - Save cameras
- `POST /api/camera/{id}/toggle` - Toggle camera enabled/disabled

### Streaming
- `POST /api/config` - Configure stream
- `GET /api/status` - What is playing, the player in use, the saved settings and the playback numbers
- `POST /api/stop` - Stop playback and any tour, and return to the idle screen
- `GET /api/settings`, `POST /api/settings` - Player (Live, Media3 or WebView), low-power mode and tour interval

### Tour
- `POST /api/tour/start` - Start camera tour
- `POST /api/tour/stop` - Stop the tour only; the camera that is playing keeps playing
- `GET /api/tour/status` - Get tour status

### Configuration
- `POST /api/discover` - Discover cameras from go2rtc
- `POST /api/add-stream` - Create a stream on go2rtc from a source URL and add the camera
- `POST /api/scan-cameras` - Import every go2rtc stream that is not saved yet
- `POST /api/save-server-url` - Save go2rtc server URL
- `POST /api/default` - Set default camera
- `GET /api/default` - Get default camera

### Home Assistant (ESPHome)
- `GET /api/esphome/status` - Switch, device name, port and connected clients (never the key)
- `POST /api/esphome/settings` - Turn the ESPHome server on or off
- `GET /api/esphome/key` - Get the encryption key
- `POST /api/esphome/regenerate-key` - Make a new key and disconnect every client

### API token
- `GET /api/token` - Whether an API token exists (never the token)
- `POST /api/token/regenerate` - Make a new API token, replacing any old one
- `POST /api/token/revoke` - Remove the API token

### System
- `GET /api/health` - Health check (no code needed)
- `POST /api/login`, `POST /api/logout` - Browser sign-in
- `GET /api/logs` - Get server logs
- `GET /api/burn-in/status` - Get burn-in protection status
- `POST /api/burn-in/toggle` - Toggle burn-in protection

## Access

Every route except `GET /api/health` and `POST /api/login` needs one of these:

- **API token (Home Assistant and scripts):** `Authorization: Bearer <token>`. Generate the token on the web page (**API Token**, **Generate token**) or with `POST /api/token/regenerate`. It is 64 hex characters, shown once; the device keeps only its hash. It is not rate limited, so it keeps working while wrong access codes have locked other clients out. A wrong token is 401 and never falls back to the access code.
- **Access code:** the 6-digit code in the `X-Access-Code` header. The code is shown on the TV (hold the select button on the remote). Wrong codes are rate limited: five from one address lock that address, and twenty from any addresses within ten minutes lock every access-code client out until the window clears. An attacker on the network can keep that global lockout going for as long as they keep sending new wrong codes. An address that repeats the same wrong code, such as a script with a stale code, counts towards its own lockout but only once towards the twenty. The API token and signed-in browsers are not affected.
- **Browser session:** sign in once with `POST /api/login` and keep the `sv_session` cookie.

**New code** on the TV replaces the code, ends every browser session and removes the API token.

The examples use `curl.exe`, which is what Windows ships. In PowerShell, put JSON in single quotes and escape each inner double quote as `\"`.

## Requests and responses

- Bodies are JSON, at most 64 KiB, and need a `Content-Length` header. Chunked bodies get 411.
- Every JSON error is `{"success": false, "message": "..."}`. Success bodies are `{"success": true, "message": "..."}` plus the fields listed per route. The read routes (`/api/cameras`, `/api/status`, `/api/tour/status`, `/api/default`, `/api/settings`, `/api/burn-in/status`, `/api/discover`, `/api/esphome/status`, `/api/esphome/key`, `/api/token`) return their data directly.
- Fields must have the right type. A missing field or a wrong type is a 400 that names the field.

| Status | Meaning |
|---|---|
| 200 | Done. |
| 202 | Accepted but waiting: the Stream Viewer screen is not open, so the play or tour command is kept and runs when it opens. The body has `queued: true`. |
| 400 | Bad JSON, a missing or wrong-typed field, a value that is not allowed, or a go2rtc address that is refused. |
| 401 | No code, a wrong code, or a wrong or removed API token. |
| 403 | Wrong `Host` or `Origin`. |
| 404 | Unknown path, or an unknown camera id. |
| 405 | The path exists but not for this method. The `Allow` header lists the methods that work. |
| 411 | A body without `Content-Length`. |
| 413 | A body over 64 KiB. |
| 429 | Too many wrong codes. `Retry-After` gives the seconds to wait. Requests with the API token or a session cookie are not affected. |
| 500 | A real failure, for example go2rtc cannot be reached or the camera list could not be saved. The message is generic. |

A browser that opens a page without signing in is sent to `/login.html` (302).

## Routes

### GET /api/health

Public. Returns `{"status": "ok"}`.

Required fields: none

```powershell
curl.exe http://<DEVICE_IP>:9090/api/health
```

### POST /api/login

Signs in and sets the `sv_session` cookie (HttpOnly, SameSite=Strict, 30 days). A wrong code is 401; five wrong codes lock the address (429).

Required fields: code

```powershell
curl.exe -X POST -H "Content-Type: application/json" -d '{\"code\": \"123456\"}' -c cookies.txt http://<DEVICE_IP>:9090/api/login
```

### POST /api/logout

Ends the session and clears the cookie.

Required fields: none

```powershell
curl.exe -X POST -b cookies.txt http://<DEVICE_IP>:9090/api/logout
```

### GET /api/cameras

Returns an array of `{id, name, streamName, enabled, protocol, order}` with optional `lowPowerStreamName`. This is the name of another existing go2rtc stream, not a source URL.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/cameras
```

### GET /api/camera-names

Returns the camera names as plain text, separated by commas. A comma inside a name is replaced by a space; `GET /api/cameras` has the exact names.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/camera-names
```

### POST /api/cameras

Replaces the whole camera list. The body is a JSON array of up to 200 objects. Each object needs `name` and `streamName` (strings, 1 to 128 characters). Optional: `lowPowerStreamName` (same validation as `streamName`; omitted, null or blank clears it), `id` (letters, digits, `_` and `-`, up to 64; a new one is made when left out), `protocol` (`mse`, `webrtc` or `auto`; default `webrtc`), `enabled` (default true), `order` (a whole number; default the position). A problem names the camera, for example `Camera 2: Invalid stream name`. Returns `count`. 500 when the list could not be written.

Required fields: none

### POST /api/camera/{id}/toggle

Turns a camera on or off. The change is made under a lock, so two toggles or a scan at the same time cannot overwrite each other. 400 for an id with characters that are not allowed, 404 for an id that is not saved. Returns `cameraId`, `cameraName` and `enabled`.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/camera/abc-123/toggle
```

### POST /api/config

Plays a stream. `go2rtcUrl` must be the go2rtc server saved in the app or another private network address; internet addresses are refused with 400. Optional: `protocol` (`mse`, `webrtc` or `auto`; default `webrtc`). Returns `streamName` and `protocol` with 200 when the screen plays it. When the screen is not open the answer is 202 with `queued: true`, and the stream plays when the screen opens.

Required fields: go2rtcUrl, streamName

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"go2rtcUrl\": \"http://192.168.1.10:1984\", \"streamName\": \"frontdoor\", \"protocol\": \"mse\"}' http://<DEVICE_IP>:9090/api/config
```

### POST /api/discover

Saves the go2rtc address and returns the stream names as an object whose keys are the names (the values are empty objects). Source URLs from go2rtc are never returned. 500 when go2rtc does not answer with 200.

Required fields: serverUrl

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"serverUrl\": \"http://192.168.1.10:1984\"}' http://<DEVICE_IP>:9090/api/discover
```

### POST /api/add-stream

Creates a stream on the saved go2rtc server from a source URL and adds a camera for it. The device asks go2rtc to make the stream (`PUT /api/streams` on the go2rtc server), so a go2rtc address must already be saved (see `POST /api/discover` and `POST /api/save-server-url`). Whether go2rtc keeps the stream after it restarts depends on go2rtc, not on this app.

`source` is an `rtsp://`, `rtsps://`, `rtmp://`, `http://` or `https://` URL with no spaces, up to 2048 characters. Other kinds of source, such as `exec:`, are refused with 400. The source can contain the camera's user name and password. It is sent to go2rtc and nowhere else: it is not saved, not logged and not returned, and no error message repeats it. `streamName` is the name go2rtc will use: letters, digits, `_`, `-` and `.`, up to 64 characters. 400 when go2rtc already has a stream with that name, when no go2rtc address is saved, or when a field is not allowed; 500 when go2rtc cannot be reached or does not accept the stream. `name` is the camera name shown in the list. Optional: `protocol` (`mse`, `webrtc` or `auto`; default `webrtc`). Returns `id`, `streamName` and `cameraAdded`; `cameraAdded` is false when the list already had a camera for that stream name.

Required fields: name, streamName, source

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"name\": \"Front door\", \"streamName\": \"frontdoor\", \"source\": \"rtsp://user:pass@192.168.1.20/stream1\"}' http://<DEVICE_IP>:9090/api/add-stream
```

### POST /api/save-server-url

Saves the go2rtc address without contacting it.

Required fields: url

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"url\": \"http://192.168.1.10:1984\"}' http://<DEVICE_IP>:9090/api/save-server-url
```

### POST /api/scan-cameras

Adds a camera for every go2rtc stream that is not saved yet. The new cameras use the WebRTC protocol. 400 when no go2rtc server is saved, 500 when it cannot be read. Returns `count`.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/scan-cameras
```

### GET /api/status

Returns `playing`, `streamName`, `protocol`, `tourActive`, `go2rtcUrl` (credentials removed), `defaultStream`, `displayAttached`, `player`, `lowPower`, `tourInterval` and `playback`. `displayAttached` is false when the Stream Viewer screen is closed; nothing plays then, and `playing` is false. `player`, `lowPower` and `tourInterval` are the saved settings (see `GET /api/settings`). `playback` says what the screen is doing and has `player`, `droppedFrames`, `totalFrames`, `fps`, `width`, `height`, `codec`, `transport`, `liveEdgeLagMs` and `reconnects`. `playback.player` is the player in use (`webview`, `media3` or `live`), which differs from `player` after a fallback. A value that cannot be measured is `null`, never a guess. The Media3 player reports actual video outputs, and `transport` is `rtp-tcp`. The WebView reports what the stream page measures: the frame counters, `fps`, the size, `codec`, `transport` (`webrtc` or `mse`), `liveEdgeLagMs` (MSE only) and `reconnects`; right after a start only `player` is set until the page's first report. See `docs/design/playback.md`. The top-level `protocol` is a WebView preference, not the active transport. Live and Media3 both use RTSP over TCP.

Native metrics also include `decoder`, `firstFrameMs`, `firstMotionMs`, `maxFrameGapMs`, `bufferedMs`, `queueBytes`, `queueDepth`, `queueAgeMs` and `queueOverflows`. Frame count, arrival rate and gaps measure frames sent to the surface for the current decoder attempt, not panel refresh or the advertised frame rate. Startup is measured from opening the attempt to first output and first later presentation timestamp. The receive queue is sampled, not a peak. Unavailable values are null.

Native `droppedFrames` is **not** a subset of `totalFrames`. Media3 counts reported renderer drops. Live counts skipped access units, including loss recovery, queue eviction and waiting for a keyframe. Compare steady output and gaps rather than ranking the two players by raw drop counts.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/status
```

### POST /api/stop

Stops a running tour and playback, and returns the TV to the idle screen. It is a 200 when nothing was playing, and it drops a command that was kept for a screen that is not open. Returns `playing: false` and `tourActive: false`.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/stop
```

### POST /api/tour/start

Starts the tour over the enabled cameras; 400 when none is enabled. Optional: `duration`, a whole number of seconds from 1 to 3600 (default: the saved tour interval, 10 until it is changed; see `POST /api/settings`). A tour never switches faster than every 5 seconds. Returns `cameraCount` and `duration`. The body can be left out. When the screen is not open the answer is 202 with `queued: true` and the tour starts when it opens.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"duration\": 10}' http://<DEVICE_IP>:9090/api/tour/start
```

### POST /api/tour/stop

Stops the tour only. The camera that is playing keeps playing; use `POST /api/stop` to stop both.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/tour/stop
```

### GET /api/tour/status

Returns `active`, `cameraCount` and `currentStream`. `active` is read from the tour itself, so it is false as soon as the tour ends for any reason.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/tour/status
```

### GET /api/default

Returns `defaultStream` (a string or null).

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/default
```

### POST /api/default

Sets the default stream. The field must be present; `null` clears the default.

Required fields: streamName

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"streamName\": \"frontdoor\"}' http://<DEVICE_IP>:9090/api/default
```

### GET /api/settings

Returns the playback settings: `player` (`live`, `media3` or `webview`; default `live`), `lowPower` (true or false; default false) and `tourInterval` (seconds per camera, 5 to 3600; default 10), the same value as the Tour interval in Home Assistant. The default applies when no valid player was saved. An explicit choice survives upgrades and camera-specific fallback.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/settings
```

### POST /api/settings

Saves one or more settings. `player` is `live`, `media3` or `webview`, in any letter case; `lowPower` is true or false; `tourInterval` is a whole number of seconds from 5 to 3600, the time each camera is shown by a tour, which the page and Home Assistant share. A field that is left out keeps its value. 400 when no field is sent or a value is not allowed. Returns `player`, `lowPower` and `tourInterval`. The setting is read when a stream starts, so it applies to the next camera that starts, not to the one on screen.

Both native players need RTSP port 8554 on go2rtc. The default `live` player accepts RTSP/TCP H.264 or H.265 video only. Unsupported input or exhausted retries send that camera to Media3. Three consecutive Media3 failures send it to WebView. Each failed player is skipped for that camera for 30 minutes. Choosing `media3` skips Live, and choosing `webview` skips both native players.

`lowPower` is a single global switch. All players prefer an existing `lowPowerStreamName` mapping, otherwise a saved stream named `<streamName>_sub` or `<streamName>-sub`, in that order. Without a usable match they play the normal stream. Controls and status keep the original `streamName`.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"player\": \"webview\"}' http://<DEVICE_IP>:9090/api/settings
```

### GET /api/logs

Returns the server log as plain text.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/logs
```

### GET /api/burn-in/status

Returns `enabled`, `interval` and `duration`, plus `intervalMinutes` (120) and `durationSeconds` (60). `interval` is in minutes and `duration` in seconds; they keep their names so Home Assistant sensors keep working.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/burn-in/status
```

### POST /api/burn-in/toggle

Turns burn-in protection on or off. `enabled` must be true or false. The setting is saved and takes effect on the screen at once, or when the screen opens.

Required fields: enabled

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"enabled\": true}' http://<DEVICE_IP>:9090/api/burn-in/toggle
```

### GET /api/esphome/status

Returns the state of the ESPHome API that Home Assistant connects to, which is a separate server. It listens on port 6055, or on the next free port up to 6074 when another program holds 6055 (see `docs/design/esphome.md`). `enabled` is the saved switch, `running` is whether the server is listening (it can lag a moment behind `enabled`, and stays false while every port from 6055 to 6074 is busy), `name` is the device name Home Assistant sees, `port` is the port the server really uses (6055 while it is not running) and `clients` is the number of clients connected now. The answer never holds the encryption key. A client that saved the port, such as a Home Assistant entry added by hand, must be given the port shown here.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/esphome/status
```

### POST /api/esphome/settings

Turns the ESPHome API on or off. `enabled` must be true or false. It is off until you turn it on. The setting is saved and the server starts or stops at once. Turning it off disconnects every client. Returns `enabled`.

Required fields: enabled

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" -H "Content-Type: application/json" -d '{\"enabled\": true}' http://<DEVICE_IP>:9090/api/esphome/settings
```

### GET /api/esphome/key

Returns `key`, the encryption key of the ESPHome API: 32 random bytes as base64 (44 characters), which is the form Home Assistant asks for when you add the device. The key is made the first time it is needed and stays the same until it is replaced. A release build accepts encrypted connections only. The key is in the answer of this route and of `POST /api/esphome/regenerate-key` and nowhere else, and it is never logged. It travels over plain HTTP like the access code, so only read it on a network you trust.

Required fields: none

```powershell
curl.exe -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/esphome/key
```

### POST /api/esphome/regenerate-key

Makes a new encryption key, saves it, then disconnects every ESPHome client, so a client that connects again must use the new key. Home Assistant stays disconnected until you give it the new key. Returns `key` and `disconnected` (the number of clients that were closed). There is no undo: the old key is gone.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/esphome/regenerate-key
```

### GET /api/token

Returns `{"exists": true}` or `{"exists": false}`. It never returns the token.

Required fields: none

```powershell
curl.exe -H "Authorization: Bearer <TOKEN>" http://<DEVICE_IP>:9090/api/token
```

### POST /api/token/regenerate

Makes a new API token and returns it in `token`. Any old token stops working at once. This is the only time the token is shown.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/token/regenerate
```

### POST /api/token/revoke

Removes the API token. Requests that send it get 401 from then on.

Required fields: none

```powershell
curl.exe -X POST -H "X-Access-Code: <CODE>" http://<DEVICE_IP>:9090/api/token/revoke
```

## Launching a camera with an intent

`com.tpn.streamviewer/.MainActivity` accepts the string extra `camera_name`. A launcher that sends the value as a number or a boolean (a camera named `1` or `true`) works too. The value is matched against the camera name or stream name, ignoring case, and can only select a camera that is already saved. Other extras are ignored.

```powershell
adb shell am start -n com.tpn.streamviewer/.MainActivity --es camera_name "FRONTDOOR"
```

## Changes from 1.1.x

- Failures return 400, 404 or 405 with `{success: false, message}` instead of 200, or 500 with `{error: ...}`. Check the HTTP status, and read `message`.
- `POST /api/stop` is new. `POST /api/tour/stop` stops the tour only and no longer clears the playing stream from `/api/status`.
- Field types are checked. `POST /api/tour/start` rejects a `duration` outside 1 to 3600 instead of clamping it, and `POST /api/default` needs the `streamName` field.
- `protocol` accepts only `mse`, `webrtc` and `auto`.
- `GET /api/camera-names` replaces commas inside names with spaces.
- The server runs in a foreground service with a notification, starts after a reboot or an update, and stays on port 9090. A play or tour command sent while the screen is closed answers 202. `GET /api/status` has `displayAttached`.
- `GET` and `POST /api/settings` are new (`player`, `lowPower`), and `GET /api/status` has `player`, `lowPower` and `playback`. All are additions; nothing was removed. Live replaces Media3 as the default. Send `{"player":"media3"}` to start with Media3 or `{"player":"webview"}` for WebView. A player that was saved earlier is kept.
- New cameras from `POST /api/add-stream`, `POST /api/scan-cameras` and the web page's Discover Cameras use `webrtc` unless a protocol is given.
- The API token is new: `Authorization: Bearer <token>`, with `GET /api/token`, `POST /api/token/regenerate` and `POST /api/token/revoke`. It is optional; `X-Access-Code` and the session cookie work as before. **New code** on the TV now also removes the token.
- The `/api/esphome/` routes are new: `GET /api/esphome/status`, `POST /api/esphome/settings`, `GET /api/esphome/key` and `POST /api/esphome/regenerate-key`. They are additions; nothing was removed.
