# Kristine

A music player and library manager for Android, iPhone, desktop and the [web](https://drulysses.github.io/Kristine/).
It sorts and tags your songs (by name or by sound), finds duplicates, shows synced lyrics, and plays on its own or
as a remote control for another Kristine or an MPD server.

## Setup

1. Get the app: Android APK, Linux AppImage, Windows or Mac build from the latest
   [Actions](https://github.com/DrUlysses/Kristine/actions) run.
   The iPhone app comes unsigned: sign it with your own Apple account, e.g. with
   [Sideloadly](https://sideloadly.io) or [AltStore](https://altstore.io), and copy songs to its folder in the Files
   app.
   The desktop app needs [VLC](https://www.videolan.org/vlc/) to play. On a Mac, see [below](#mac).
2. In **Settings**, set the **Music folder**, and optionally:
    - **AcoustID key**: a free key from [acoustid.org](https://acoustid.org), to identify songs by their sound.
3. To use another device's library: **Connections**, then pick a nearby server or enter its address.
   The web app reaches MPD and YouTube through the Kristine server it was last connected to.
4. To play music from a Nextcloud in the web app, its administrator installs the app
   [WebAppPassword](https://apps.nextcloud.com/apps/webapppassword) and adds `https://drulysses.github.io` to its
   allowed origins. Then choose **Open from Nextcloud** and sign in with an app password.

### Mac

For Macs with Apple Silicon and macOS 14 or newer. Install VLC for Apple Silicon into **Applications**; downloads
from YouTube also need `brew install yt-dlp ffmpeg`.

The app isn't notarized by Apple, so macOS blocks it the first time. Try to open it once, then choose **System
Settings**, **Privacy & Security**, **Open Anyway**. Allow access to the local network, or it finds no servers.

### Server (Docker)

Set `MUSIC_FOLDER` and start [docker-compose.yml](docker-compose.yml):

```sh
MUSIC_FOLDER=/path/to/music docker compose up -d
```

It listens on port 45679 (TCP) and announces itself on 45678 (UDP).

## License

The source code in this repository is under the [MIT license](LICENSE). The Android and desktop apps and the Docker
image
also contain GPL libraries (vlcj, youtubedl-android), so those builds as a whole are under the
[GPL 3.0](https://www.gnu.org/licenses/gpl-3.0.html).
All libraries and their licenses are listed in the app under **Settings**, **Licenses**, and in
[licenses.txt](shared/src/commonMain/composeResources/files/licenses.txt).
