# Listen Room

Listen Room is an unofficial native Android fork of NewPipe v0.29.3. Open the navigation drawer and choose **Jam**. Each phone streams the selected track through NewPipe’s existing extractor and foreground audio player. A small Node server shares the queue and playback clock. Everyone in a room needs the same server address and access to the tracks.

## Try it over USB

1. Install Node.js 22 or later on the computer. Extract the matching source archive, open a terminal in its root and start the server with the command below. It uses Node built-ins and binds to the computer’s loopback interface.
2. Install the supplied debug APK on each phone. With USB debugging enabled, connect the devices and use the Android SDK’s platform tools to list them.
3. Run the reverse-port command once per connected device, substituting its serial. Keep the USB connections and server running for this test.
4. On the first phone, open **Jam**, leave the room server at `http://127.0.0.1:8787`, and tap **Host a Jam**. On the other phone, enter the five-character code and tap **Join room**.

```sh
node jam-server/server.mjs
```

In a second terminal:

```sh
adb devices
adb -s DEVICE_SERIAL install -r Listen-Room-debug.apk
adb -s DEVICE_SERIAL reverse tcp:8787 tcp:8787
```

## Use Wi-Fi or the internet

Run a single server process on an always-on computer. Put it behind a reverse proxy using an HTTPS hostname reachable by every participant and a certificate their Android devices trust. For example, with Caddy, point a domain you control at the host and use this site block, replacing the example hostname.

```caddy
jam.example.org {
    reverse_proxy 127.0.0.1:8787
}
```

Start the Node server, run the proxy and enter the same `https://jam.example.org` in each phone’s **Room server** field. The server supports the `PORT` and `HOST` environment variables. With a local reverse proxy, the default loopback bind is sufficient. USB forwarding works without a domain. No public server is bundled.

## Listen together

- **Add track or playlist** accepts a supported NewPipe stream or remote playlist URL. The app extracts the title, artist or uploader, duration, service and canonical URL. Playlist pages are fetched in order and added as one operation. For a saved local playlist, open it while connected and select **Add playlist to Jam** from its menu.
- The room holds up to 250 on-demand tracks of known duration. A full queue or unsupported track causes the whole import to fail. Duplicate tracks receive distinct queue IDs.
- Guests can add tracks by default. The host can switch adding permissions in the room, select or remove a track by tapping its queue row, or use **Play**, **Pause**, the seek bar, **Previous** and **Next**. Selecting a row preserves the current play/pause state.
- Back returns to NewPipe. While Jam playback is active, Android’s media notification stays available and playback continues with the screen off. Starting a separate NewPipe playback action returns control to the normal player on that device.
- Lost connections retry automatically with backoff. The phone pauses after consecutive failed polls and catches up to the server clock when it reconnects. After an app restart, open **Jam** to resume the saved membership. **End room** closes it for everyone. **Leave room** removes a guest.
- Rooms last until the host ends them, the server restarts, or six hours pass without authenticated activity. The room code is an invitation. Host and guest credentials are separate random tokens kept in app-private, backup-excluded storage.

## Build and test

Install JDK 21 and the Android SDK with platform 37.0, build tools, and platform tools. Set `JAVA_HOME` and `ANDROID_HOME`. Use a short extraction path on Windows. From the source root run:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
node --test jam-server/server.test.mjs
```

On Windows use `.\gradlew.bat` in place of `./gradlew`. Gradle downloads the pinned toolchain dependencies on first build. The installable output is `app/build/outputs/apk/debug/app-debug.apk`. Its application ID is `org.listenroom.player.debug`, so it installs alongside upstream. This build uses a development signature. Use your own signing configuration and retain its key if you distribute a release and want to provide upgrades.

For a two-device check, host and join, import a short playlist, start playback and seek. Check the guest’s time, pause, and skip from the host. Send both apps to the background and verify their media sessions continue. Disconnect the guest and seek on the host, then reconnect and check the track and position. End the room and confirm that both devices leave it.

### Verified on 6 December 2026

The debug APK installed on two independent Android 11 (API 30) x86-64 emulators. Android's signing tool verified its v1 and v2 signatures. All 155 Android-module JVM tests and all five Node room-protocol test groups passed.

Using the navigation drawer, a host created a room and a guest joined with its code. The guest imported a two-track PeerTube-format playlist of locally generated AAC audio. Both devices extracted and played it through NewPipe. Android media sessions reported exactly 35.000 seconds on both devices after a paused seek. Background play, pause, next and previous worked. The host's permission toggle removed and restored the guest's add action. A guest media-session pause left the room playing.

A guest-only network interruption paused the guest while the host continued and skipped. On reconnect, Android reported the same track playing at 2.477 seconds on the host and 2.590 seconds on the guest in one sample. Opening Jam after the app process restarted restored the room and role. Ending the room returned both devices to the lobby.

The ordinary NewPipe background-player entry point played a public media.ccc.de talk. In a fresh Jam, the host added that talk through a saved local playlist's **Add playlist to Jam** menu. Both Android media sessions reported the talk playing with both displays off. These checks used emulators and a local room server. Physical-device audio latency and a public HTTPS deployment were not measured.

## Synchronization

The backend exposes JSON endpoints under `/rooms`. Creating or joining yields a private bearer token. Authenticated polls return the current track index, playing state and position. Queue metadata is omitted when the client already has the current revision. Mutations run serially in the server’s event loop. Track IDs protect against stale commands after a skip, and request IDs deduplicate retried edits. The backend checks roles on each mutation.

The server uses a monotonic clock, advances automatically across duration boundaries and pauses at the end. Android polls approximately every 650 ms, estimates elapsed time using half the request round trip, and corrects playing drift over 750 ms. Device buffering and network conditions affect convergence. The room server receives track metadata and transport events. Media bytes flow between each device and its chosen streaming service.

## Source and licensing

The Android base is TeamNewPipe/NewPipe v0.29.3, commit `8e15d04efea1285839c9e1f9fcd0792d8476770b`. The Jam changes are dated 6 December 2026 and distributed under GPL-3.0-or-later. They add the native Jam screen, playback integration, playlist action, independent application ID, room server, tests and this guide. Upstream copyright notices, license text, attribution and third-party notices remain in the source. See [LICENSE](LICENSE), the [upstream project](https://github.com/TeamNewPipe/NewPipe/tree/v0.29.3), the [pinned extractor](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1) and the app’s license notices.

The downloadable source bundle also includes upstream source copies for NewPipeExtractor v0.27.1, NoNonsense-FilePicker 5.0.0, Rhino 1.8.1 and Rhino Engine 1.8.1 under `third-party-sources/`. The Gradle files record dependency coordinates and versions.

When distributing the APK, provide recipients the matching source archive and build scripts under the same terms, preserve the notices, and make the corresponding source available wherever you offer the binary. NewPipe is a trademark of its owners. Spotify has no affiliation with this fork.
