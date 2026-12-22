# Frigate Viewer for Android: implementation plan

Status: first version built. See section 17 for what has and has not been verified.

API contracts were checked against the Frigate v0.18.4 source and the OpenAPI spec behind
<https://docs.frigate.video/integrations/api/frigate-http-api/>. Items that still need a logged-in
session on the real node are marked **[verify live]**.

## 1. What is known about the node

Checked without credentials on `https://192.168.40.167:8971`:

- It is reachable, serves HTTP/2, and returns 401 for every API route, so auth is enforced.
- It uses Frigate's default self-signed certificate (`CN=*`, no subject alternative name). Android
  rejects this by default, so the app needs explicit certificate trust (section 4).
- The Frigate version, camera list, codecs, user role and go2rtc stream names are all unknown until
  someone logs in. **[verify live]**

## 2. Stack

| Item | Choice |
|---|---|
| Language and UI | Kotlin 2.4.21, Jetpack Compose (BOM 2026.12.00) |
| Design system | Material3 1.5.0 stable, which contains the M3 Expressive APIs |
| Video | Media3 ExoPlayer 1.11.2 (HLS, progressive, custom data source) |
| Network | OkHttp 5.5.1 for REST, WebSocket and media, so cookies and trust are shared |
| Other | kotlinx.serialization, Coil 3, DataStore, Navigation Compose |
| Build | AGP 9.5.3, Gradle 9.9.3, compileSdk 37 (Compose requires it), minSdk 29 |

Exact versions may move if they prove incompatible at the first build.

minSdk is 29 because `MediaCodecInfo.isHardwareAccelerated()` starts there, and the
no-software-decoding rule depends on it.

The app is a single Gradle module with a small hand-written dependency container.
Package name: `dev.frigateviewer`.

```
data/      api, models, session and cookies, certificate trust, WebSocket state
player/    codec policy, go2rtc live source, recording player, preview scrubber, clock
ui/        theme, login, live, camera, timeline, review, exports, system
```

## 3. Screens

Navigation uses a short navigation bar on phones and a wide navigation rail on large screens.

1. **Login**: server URL, username and password, or "Sign in with SSO".
2. **Live**: every camera on one page, in an adaptive grid.
3. **Camera detail**: full-screen live view with audio, zoom, toggles and extended info.
4. **Timeline**: all cameras in sync, or one camera, with the vertical scrubber.
5. **Review**: recent alerts, detections and motion. Tapping an item opens the timeline there.
6. **Exports**: list, progress, play, rename, share, save to device, delete.
7. **System**: host statistics.

M3 Expressive elements: `MaterialExpressiveTheme` with the expressive motion scheme, dynamic colour,
connected button groups (mode and speed), floating toolbar (player controls), `LoadingIndicator`,
wavy progress for exports, shape morphing on selection, and emphasised type. Video surfaces stay
plain and unanimated so motion never competes with footage.

## 4. Authentication and trust

**Username and password.** `POST /api/login` returns a JWT cookie. Frigate refreshes the cookie on
ordinary responses, and a persistent cookie jar stores each refresh. The password itself is not
stored. The cookie is encrypted with an Android Keystore key.

**SSO.** Frigate has no OIDC support of its own. Authentik works as a proxy in front of it. The app
opens the server URL in a WebView, the user completes the Authentik login there, and the app copies
the cookies for the Frigate origin once `GET /api/profile` returns 200. If a request is later
redirected to the identity provider, the app treats the session as expired and asks for login again.

- SSO needs the URL that Authentik protects. The direct address on port 8971 will probably show only
  Frigate's own login page.
- Some upstream providers, notably Google, refuse to run inside a WebView. Passkey support also
  varies. Authentik's own username, password and TOTP forms are expected to work.

**Self-signed certificate.** On first connection the app shows the certificate's SHA-256 fingerprint
and asks the user to trust it. It then pins that exact certificate for that host, for REST, media,
WebSocket and WebView alike. A changed certificate triggers a new, clearly worded warning. There is
no "trust everything" switch. The current certificate expires on 2027-11-03, so the warning is
expected after it is replaced.

**Roles.** `/api/profile` supplies the role and allowed cameras. Admin-only controls, such as
the detect and record toggles, are hidden for other roles.

## 5. Live view, hardware decoded

**Transport.** `wss://<host>/live/mse/api/ws?src=<stream>` is Frigate's authenticated go2rtc proxy.
The app sends the MSE codec request, receives fragmented MP4 over the WebSocket, and feeds it to
ExoPlayer through a custom data source. This supports H.264 and H.265 on the already open port and
needs no extra native library. WebRTC would have slightly lower latency, but it needs UDP access,
a large native library, and has weak H.265 support.

**Decoder policy.** A custom `MediaCodecSelector` returns only decoders where
`isHardwareAccelerated` is true. There is no silent software fallback.

**Many cameras at once.** Phones limit the number of simultaneous hardware decoders.

- The grid uses each camera's low-resolution stream when one is configured in `live.streams`, and
  the detail screen uses the best one.
- Only visible tiles hold a decoder. They are released when scrolled away or in the background.
- When no hardware decoder is free, or the codec is unsupported, the tile shows
  `/api/<camera>/latest.webp`, refreshed about once per second, with a "Snapshot" label.
- Small buffers and a slight catch-up speed keep latency low. Reconnection uses backoff.

**State badges.** The `/ws` socket's `camera_activity` topic provides detect and record state,
current motion and active objects. Each tile shows separate indicators for:

- recording enabled,
- detection enabled,
- motion happening now, and objects currently tracked (with an outline on the tile),
- offline (no frames, taken from `/api/stats`).

"Recording enabled" means the setting is on. Frigate may still discard footage without motion,
depending on retention settings.

## 6. Timeline and scrubbing

**Layout.** The vertical bar sits at the right edge, within thumb reach. The newest time is at the
top, as in Frigate's web UI. The playhead stays fixed while the time scale moves beneath it. Pinch
changes the scale from about 5 minutes to 24 hours. Dragging gives haptic ticks, and a date picker
and "Now" button allow larger jumps.

The bar draws motion intensity, alert and detection spans, and hatched gaps with no recording.
Sources: `/review/activity/motion`, `/review`, and `/recordings/unavailable`.

**Modes.** "All cameras" shows a synchronised grid. "Single" shows one large camera. Switching keeps
the current time.

**Low-quality scrubbing.** Frigate already generates 180-pixel-high preview videos.

1. When a drag starts, recordings pause and tiles switch to previews from
   `/preview/{camera}/start/{start}/end/{end}`.
2. Preview files are cached on disk, and neighbouring hours are fetched ahead.
3. Each tile has at most one seek in flight, and only the newest requested time is kept. Media3's
   scrubbing mode is enabled.
4. The current hour has no finished preview video, so the app uses the frame list at
   `/preview/{camera}/start/{start}/end/{end}/frames` and the matching WebP images.
5. On release, the last preview frame stays visible until the full-quality recording has drawn its
   first frame. This avoids a black flash.

Previews have few frames per second and a keyframe every 40 frames, so scrubbing shows moments
rather than smooth motion. If a camera has no previews, a still from
`/{camera}/recordings/{time}/snapshot.jpg` is used, at a reduced request rate.

**Recording playback.** HLS from `/vod/{camera}/start/{start}/end/{end}/master.m3u8`, in windows of
about one hour, with the next window preloaded. HLS time skips over recording gaps, so the app maps
wall-clock time to media time using the segment list from `/{camera}/recordings`.

**Synchronisation.** One shared wall clock drives all tiles. Small drift is corrected by adjusting
speed, and large drift by seeking. A camera with a gap shows "No recording" and rejoins later.

## 7. Playback speed: 1x, 2x, 4x, 8x, 16x

A connected button group offers exactly these five steps. A phone cannot decode every resolution at
16x: 4K at 30 fps would need 480 frames per second. The app therefore picks a source for each tile:

- Use the full recording while the hardware decoder's reported limits allow resolution x frame rate
  x speed.
- Otherwise use the preview video at that speed, with a "Preview quality" label.

Audio plays at 1x and 2x in single-camera mode, and is muted at other times.

## 8. Export

- A scissors button on the timeline adds start and end handles to the vertical bar. Presets cover the
  last 1, 5 and 15 minutes. A review item can also be exported directly.
- **Save to server**: `POST /export/{camera}/start/{start}/end/{end}` with an optional name.
  Progress comes from `/jobs/export` when available, otherwise from `in_progress` in `/exports`.
- **Save to phone**: downloads the finished export into `Movies/Frigate` through MediaStore, with a
  progress notification. The Android share sheet is also available.
- In all-cameras mode, the user picks which cameras to include. Each becomes its own export.
- Deleting an export always asks for confirmation.

## 9. System page

Data comes from `/api/stats`, refreshed through the WebSocket `stats` topic:

- CPU and memory from the `frigate.full_system` entry in `cpu_usages`
- each GPU's load, memory, encoder and decoder use, where the driver reports them
- detector inference time, and CPU per detector
- disk use for recordings, clips, cache and `/dev/shm`, plus recording storage per camera (admin)
- uptime, Frigate version and available update
- per camera: camera, process, skipped and detection FPS, FFmpeg CPU and connection quality

Short sparklines cover values collected while the app is open.

## 10. "Open camera web page" button

Shown in each camera's extended info. It resolves the original address like this:

1. Read `cameras.<name>.ffmpeg.inputs[].path` from `/api/config`.
2. If the host is the go2rtc restream (`127.0.0.1`, `localhost`, or the Frigate host on port 8554),
   take the stream name from the path and look it up in `go2rtc.streams`.
3. Follow references between streams, with loop protection, and remove prefixes such as `ffmpeg:`
   and suffixes such as `#video=copy`.
4. If the config yields nothing, try `producers[].url` from `/go2rtc/streams/{stream}`, then
   `onvif.host`.
5. Open `http://<ip>` in the browser. The camera's web port is not in the config, so it can be
   edited and remembered per camera.

Frigate masks credentials as `*:*@`, which is not a valid URI, so parsing is tolerant and unit
tested. Credentials are never passed to the browser. The button only works when the phone can reach
the camera's network, which a separate camera VLAN may prevent.

## 11. Extra features included

Picture-in-picture for a single live camera, pinch zoom, mark as reviewed, filters by camera and
label, snapshot to gallery, and an option to stream only on unmetered networks.

Not included in the first version: push notifications, PTZ control, two-way audio, config editing,
face and plate management, and multiple servers.

## 12. Build order

1. Project skeleton, theme, trust, both login methods, config and profile. **Check: real login works.**
2. Live grid, codec policy, state badges, camera detail, web page button.
3. System page and review list.
4. Timeline: scrubber, previews, single camera, then all cameras in sync.
5. Speed steps and source selection.
6. Exports and downloads.
7. Large-screen layouts, accessibility, error and empty states, release build.

## 13. Testing

- Unit tests: camera address resolution, gap-aware time mapping, speed and source selection, seek
  conflation, stats parsing, cookie handling.
- A local mock server with generated video for repeatable tests that never touch the real node.
- Runs on the installed `Pixel_8a` emulator for layout and flows. The emulator cannot prove
  hardware decoding or realistic decoder limits, so **a physical phone is needed** for that, for
  multi-camera performance and for 16x playback.
- On the real node, automated checks only read data. Creating an export, changing a toggle or
  marking an item reviewed is tested there only with your agreement.

## 14. Main risks

| Risk | Response |
|---|---|
| Too many cameras for the phone's decoders | Low-resolution streams, visible tiles only, labelled snapshots |
| go2rtc fragmented MP4 confuses ExoPlayer after a reconnect | Prepare a new source for each connection. Prove this first in step 2 |
| Older Frigate version on the node | Read the version at login, and fall back where endpoints differ |
| Previews missing or disabled | Recording stills at a reduced rate |
| H.265 or 4K beyond the hardware limits | Preview playback or snapshots, never software decoding |

## 15. Decisions made

1. **SSO.** Authentik is not set up yet. The WebView login is included, but cannot be tested against
   a real identity provider for now.
2. **Test access.** The `viewer` account is used for read-only checks. Its password is not stored in
   this project. Admin controls remain untested.
3. **Test device.** A phone will be connected later. Until then, only the emulator is available.
4. **Software decoding.** Used as a fallback when no hardware decoder is available or it fails. The
   app labels it. Snapshots are the last resort. This replaces the stricter rule in section 5.

## 16. Findings from the live node (Frigate 0.18.2)

- Three cameras: `driveway`, `back_yard` and `front_door`. Main streams are H.264 2560x1920 at
  30 fps with AAC audio. Sub streams are H.264 896x672 without audio.
- `live.streams` points at go2rtc streams that do not exist (`driveway` instead of `driveway_main`).
  The app therefore checks names against `go2rtc.streams` and otherwise derives them from the
  FFmpeg inputs.
- Recordings are kept only around motion, so the timeline has many gaps. Playback skips a gap when
  no visible camera has footage.
- Preview videos are 240x180, one per hour, in real time. The current hour is available as WebP frames.
- Renaming and deleting exports requires the admin role. Creating an export does not.

## 17. Changes made while building, and test status

- Recording and detection icons appear only when "Show auxiliary info on cameras" is on (System page,
  off by default). The motion icon and activity outline are always shown.
- The Motion tab in Review shows a frame of the matching recording.
- On the timeline, "All cameras" is exclusive and the other cameras can be combined. Selecting every
  camera switches back to "All cameras".
- With one camera selected in portrait, nearby events are listed below the video.
- Full quality is always tried at 1x. Decoder limits are only checked at higher speeds.

- The login screen detects whether a server uses passwords, single sign-on, or no login. The choice can
  be changed by hand. Detection sends no credentials.

Verified on the emulator against the live node with the viewer account: login, certificate approval,
live view, scrubbing, synced playback, preview playback at 16x, review, clip download, system page,
camera web page button, and the SSO web view using Frigate's
own login page. SSO detection was checked against a mock proxy only.

Not verified: a real phone (hardware decoder limits, smoothness, battery), Authentik, admin controls,
creating, renaming or deleting server exports, marking items as reviewed, and picture-in-picture.
