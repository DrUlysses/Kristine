# Kristine without a window: the server, the library and the player.
# Built from the jars that `./gradlew :serverApp:collectJars` collects (CI does both).

# GraalVM turns them into a program that needs no Java and a fraction of its memory. Takes about 2 minutes and 5 GB
# ol8, as newer variants link in a C library for newer processors: the server then doesn't start on older ones
FROM ghcr.io/graalvm/native-image-community:25-ol8 AS build
# Without a UTF-8 locale the program can't open files outside ASCII, whatever the locale it runs with
ENV LANG=C.UTF-8
WORKDIR /out
COPY serverApp/build/jars /jars
# Its options and metadata are in serverApp/src/main/resources/META-INF/native-image
RUN native-image -cp '/jars/*' MainKt kristine-server

FROM debian:trixie-slim

# libvlc plays; yt-dlp and ffmpeg download missing songs, and ffmpeg decodes WMA for the fingerprints (the rest of them
# comes from the app's own Rust library).
# yt-dlp is its latest release: Debian's is months old, and YouTube refuses it
# shortcut: without deno yt-dlp still gets YouTube's audio, but calls that deprecated; add it when downloads fail
RUN apt-get update \
    && apt-get install -y --no-install-recommends libvlc5 vlc-plugin-base ffmpeg ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL -o /usr/local/bin/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux \
    && mkdir -p /usr/share/doc/yt-dlp \
    && curl -fsSL -o /usr/share/doc/yt-dlp/THIRD_PARTY_LICENSES.txt https://raw.githubusercontent.com/yt-dlp/yt-dlp/master/THIRD_PARTY_LICENSES.txt \
    && chmod 755 /usr/local/bin/yt-dlp

# With the libraries that GraalVM puts next to the program
COPY --from=build /out /opt/kristine
# The licenses of Kristine and its libraries; Debian's packages bring their own in /usr/share/doc
COPY LICENSE shared/src/commonMain/composeResources/files/licenses.txt /usr/share/doc/kristine/
# Those of the parts of GraalVM and Java inside the program
COPY --from=build /usr/lib64/graalvm/graalvm-community-java25/LICENSE_NATIVEIMAGE.txt /usr/lib64/graalvm/graalvm-community-java25/legal /usr/share/doc/graalvm/

# The database and certificate live here; the music folder defaults to /data/music
ENV KRISTINE_HOME=/data
# Without a UTF-8 locale the server can't name files outside ASCII, e.g. Cyrillic songs: it can't read or write them
ENV LANG=C.UTF-8
ENTRYPOINT ["/opt/kristine/kristine-server"]
