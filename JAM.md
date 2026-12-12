# Listen Room

Listen Room is an unofficial native Android fork of NewPipe v0.29.3. Open a video and tap **Jam** beside the video actions. Tap **Start a Jam** to share the current video and queued tracks. Tap **Jam** again to reopen the room controls. The host and guests who join by invitation stream the video through NewPipe’s extractor and foreground player. A small Node server shares the queue and playback clock. Everyone in a room needs the same server address and access to the tracks.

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

In a regular saved or online playlist, tap the video where you want to start. The player keeps the playlist and advances as each video finishes. Open the player queue to turn **Shuffle** on. The selected video continues, followed by the rest of the shuffled queue. **Play All**, background and popup playback also use the playlist queue. The player's repeat setting still applies.

- **Add track or playlist** accepts a supported NewPipe stream or remote playlist URL. The app extracts the title, artist or uploader, duration, service and canonical URL. Playlist pages are fetched in order and added as one operation. For a saved local playlist, open it while connected and select **Add playlist to Jam** from its menu.
- The room holds up to 250 on-demand tracks of known duration. A full queue or unsupported track causes the whole import to fail. Duplicate tracks receive distinct queue IDs.
- In Jam, the host can tap **Shuffle upcoming tracks**. Everyone sees the same order. Switching back to normal restores insertion order for the remaining tracks. When the host's player finishes a video, all devices advance once. Playback stops after the last track.
- Guests can add tracks by default. The host can switch adding permissions in the room, select or remove a track by tapping its queue row, or use **Play**, **Pause**, the seek bar, **Previous** and **Next**. Selecting a row preserves the current play/pause state.
- Back returns to NewPipe. While Jam playback is active, Android’s media notification stays available and playback continues with the screen off. Starting a separate NewPipe playback action returns control to the normal player on that device.
- Lost connections retry automatically with backoff. The phone pauses after consecutive failed polls and catches up to the server clock when it reconnects. After an app restart, open **Jam** to resume the saved membership. **End room** closes it for everyone. **Leave room** removes a guest.
- Rooms last until the host ends them, the server restarts, or six hours pass without authenticated activity. The room code is an invitation. Host and guest credentials are separate random tokens kept in app-private, backup-excluded storage.

## Import playlists from links or TXT

Open **Bookmarked playlists → ⋮ → Import playlist**, or choose **Import a saved playlist** from the Jam lobby. Paste a playlist URL, paste several video links, or choose a UTF-8 text file. **Save playlist** creates a local playlist under your chosen name. Links keep their order and duplicates. NewPipe’s text export with titles and lines beginning with `#` are supported. If a link fails, correct it and retry. In a room, **Add track or playlist → Import links or TXT** imports directly into the shared queue.

## Watch together by link

Host a Jam using a public HTTPS server reachable by the other phone, then tap **Share Jam link**. The invite contains the server address and room code. Android guests with Listen Room installed can open the app from the link to join immediately. If the browser asks, tap **Open Jam in Listen Room**. The host controls play, pause, seek and skip. Both Android players show the video on the Jam screen and continue audio in the background.

## Nearby Bluetooth controllers

The host taps **Make Jam discoverable** and allows nearby-device access. On the other Android phone, tap **Find nearby Jams**, then **Control nearby room** for the host’s code. Bluetooth shares the room address and a separate controller invitation. The nearby phone displays the queue and can play, pause, skip or add songs while guest controls are unlocked. The video plays on the host. Both phones need access to the room server for control messages. **Stop nearby sharing** ends discovery. **Lock guest controls** disables controllers that already joined.

## Join from an iPhone

On Android, host a Jam using your public HTTPS room server. On the iPhone, open that same server address in Safari, enter the host's five-letter code and tap **Join room**. **Add song** accepts YouTube and YouTube Music links. When YouTube withholds details, enter the title and track length. **Play** and **Pause** control the Android playback. The iPhone acts as a remote. Reloading the same tab restores its membership. The Android host can tap **Lock guest controls** to disable additions and remote playback controls.

For the standalone Render server repository, keep the server files at the repository root with the `web` folder alongside `server.mjs` and `song.mjs`. Use one Node web service with build command `node --check server.mjs` and start command `node server.mjs`. It listens on Render's assigned port. An existing start command that sets `HOST=0.0.0.0` also works. Deploy the updated server for browser controls and Jam shuffle. Each deploy clears rooms held in memory.

## Build and update the Android app

Install JDK 21 and the Android SDK with platform 37.0, build tools, and platform tools. Set `JAVA_HOME` and `ANDROID_HOME`. Use a short extraction path on Windows. From the source root run:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
node --test jam-server/server.test.mjs
```

On Windows use `.\gradlew.bat` in place of `./gradlew`. Gradle downloads the pinned dependencies on the first build. The APK output is `app/build/outputs/apk/debug/app-debug.apk`.

This APK uses application ID `org.listenroom.player.debug`, version code 1019 and the same development signing key as builds 1017 and 1018. Open the APK on the phone and choose **Update** to keep your playlists and settings. For later updates, keep this source and back up the original signing keystore privately. On this Windows build machine the key is in `%USERPROFILE%\.android\debug.keystore`. Keep the application ID and signing key, and increase the version code for every new build. For example, build the next update with `.\gradlew.bat "-DversionCodeOverride=1020" :app:assembleDebug`. The signing certificate SHA-256 is `35e5e2f57bc0abbb227078c583868db81266f5b90af61cda61372f5df5c98d00`. Only the public fingerprint belongs in distributed source.

For a two-device check, host and join, import a short playlist, start playback and seek. Check the guest’s time, pause, and skip from the host. Send both apps to the background and verify their media sessions continue. Disconnect the guest and seek on the host, then reconnect and check the track and position. End the room and confirm that both devices leave it.

### Verified on 12 December 2026

Build 1019 upgraded two Android 15 emulators over build 1018. The second device discovered the host over virtual Bluetooth, read the invitation over GATT, and controlled play, skip and pause without starting its own media session. Opening a shared invitation as a listening guest displayed the video on both phones. Both advanced at the end of the clip. A TXT import through Android’s document picker preserved video order and played the next entry automatically. A pasted playlist URL created a three-video bookmark. In shuffle mode the ordinary player played videos 3, 1 and 2, then stopped. All 159 Android unit tests and ten room-server tests passed. The devices used a local server and synthetic video fixture.

### Verified on 9 December 2026

Build 1018 installed over 1017 on an Android 11 emulator and retained a playlist bookmark. In the ordinary video player, tapping the second of three 12-second test videos played videos 2 and 3 in order. With shuffle enabled on video 3, the player played videos 3, 1 and 2, then stopped. All 156 Android JVM tests and nine room-server tests passed. A mobile-sized browser test joined, added a song, controlled playback, reconnected and respected the host lock.

### Verified on 6 December 2026

The debug APK installed on two independent Android 11 (API 30) x86-64 emulators. Android's signing tool verified its v1 and v2 signatures. All 155 Android-module JVM tests and all five Node room-protocol test groups passed.

Using the navigation drawer, a host created a room and a guest joined with its code. The guest imported a two-track PeerTube-format playlist of locally generated AAC audio. Both devices extracted and played it through NewPipe. Android media sessions reported exactly 35.000 seconds on both devices after a paused seek. Background play, pause, next and previous worked. The host's permission toggle removed and restored the guest's add action. A guest media-session pause left the room playing.

A guest-only network interruption paused the guest while the host continued and skipped. On reconnect, Android reported the same track playing at 2.477 seconds on the host and 2.590 seconds on the guest in one sample. Opening Jam after the app process restarted restored the room and role. Ending the room returned both devices to the lobby.

The ordinary NewPipe background-player entry point played a public media.ccc.de talk. In a fresh Jam, the host added that talk through a saved local playlist's **Add playlist to Jam** menu. Both Android media sessions reported the talk playing with both displays off. These checks used emulators and a local room server. Physical-device audio latency and a public HTTPS deployment were not measured.

## Synchronization

The backend exposes JSON endpoints under `/rooms`. Creating or joining yields a private bearer token. Authenticated polls return the current track index, playing state and position. Queue metadata is omitted when the client already has the current revision. Mutations run serially in the server’s event loop. Track IDs protect against stale commands after a skip, and request IDs deduplicate retried edits. The backend checks roles on each mutation.

When the host is playing, it reports natural media completion to the server. A track ID and playback generation let the server ignore a late report after a seek or skip. If the host goes offline, the server falls back to its monotonic clock. The room pauses at the end of the queue. Android polls approximately every 650 ms, estimates elapsed time using half the request round trip, and corrects playing drift over 750 ms. Device buffering and network conditions affect convergence. The room server receives track metadata and transport events. Media bytes flow between each device and its chosen streaming service.

## Source and licensing

The Android base is TeamNewPipe/NewPipe v0.29.3, commit `8e15d04efea1285839c9e1f9fcd0792d8476770b`. This branch also includes the existing local NewPipe dev history through commit `a3e8fdeb0`. The fork changes dated 6, 9 and 12 December 2026 are distributed under GPL-3.0-or-later. They add the native Jam screen, shared playback, playlist actions, independent application ID, room server, browser controller, tests and this guide. Upstream copyright notices, license text, attribution and third-party notices remain in the source. See [LICENSE](LICENSE), the [upstream project](https://github.com/TeamNewPipe/NewPipe/tree/v0.29.3), the [pinned extractor](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1) and the app’s license notices.

The downloadable source bundle also includes upstream source copies for NewPipeExtractor v0.27.1, NoNonsense-FilePicker 5.0.0, Rhino 1.8.1 and Rhino Engine 1.8.1 under `third-party-sources/`. The Gradle files record dependency coordinates and versions.

When distributing the APK, provide recipients the matching source archive and build scripts under the same terms, preserve the notices, and make the corresponding source available wherever you offer the binary. NewPipe is a trademark of its owners. Spotify has no affiliation with this fork.
