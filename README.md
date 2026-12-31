# StreamBox

An IPTV player for Android TV, Fire TV, phones and tablets, Android 6 and later. This is also the source code of apps with other names that say so in Settings, Licence.

## Screenshots

| Live TV and guide | Movies |
|---|---|
| ![Live TV and guide](screenshots/live.png) | ![Movies](screenshots/movies.png) |

| Film | Series |
|---|---|
| ![A film's page](screenshots/film.png) | ![A series' page](screenshots/series.png) |

| Settings | Sign in |
|---|---|
| ![Settings](screenshots/settings.png) | ![Sign in](screenshots/sign-in.png) |

The channels and programmes shown are made up. The films are open films: see [Picture credits](#picture-credits). StreamBox comes with no channels, films or series.

## Building

You need JDK 17 and the Android SDK, with `ANDROID_HOME` set to where the SDK is.

    ./gradlew :app:assembleRelease -PPANEL_URL=https://example.com/panel

`PANEL_URL` is the address of the panel that lists the servers. Two other versions:

- `-POWN_SERVERS=true`, without a panel: people type in their own servers.
- `-PBRAND_TEMPLATE=true`, the blank app that renamed apps are made from. To make one of your own, change the name, panel address and version in `app/src/brand/assets/brand.json`, the pictures in `app/src/brand`, and the app id and `appName` in `app/build.gradle.kts`.

To sign the app with your own key, create `keystore.properties` with `storeFile`, `alias` and `password`. To find shows through TMDB, put your own key in `tmdb.key`.

## Windows, Mac and Linux

These share the Android app's screens and are in `desktop`.

- Mac with an M1 or later: `PANEL_URL=https://example.com/panel bash build-mac.sh`, on such a Mac. The "Mac app" workflow does the same on GitHub and needs two secrets: `PANEL_URL`, and `APP_PASSWORD`, which the finished app is locked with.
- Windows: put VLC 3 in `desktop/bundle/windows-x64/vlc`, then `gradlew.bat -p desktop createDistributable -PPANEL_URL=https://example.com/panel`
- Linux: put Temurin's Java 17 runtime at `desktop/tools/linux/jre-17-linux-x64.tar.gz`, then the same with `linuxBundle -PLINUX=true`. It uses the VLC that is installed.

## Licence

GNU General Public License version 3; see `LICENSE`. There is no warranty.

It includes [NextLib](https://github.com/anilbeesetti/nextlib) (GPL 3), which contains [FFmpeg](https://ffmpeg.org) (LGPL). It also uses AndroidX, Jetpack Compose, Media3, OkHttp, Coil and Gson, all under the Apache License 2.0.

## Picture credits

The screenshots contain these pictures, scaled and cropped by the app. They keep their own licences, and their makers have no connection with StreamBox.

- [Big Buck Bunny](https://commons.wikimedia.org/wiki/File:Big_buck_bunny_poster_big.jpg), (c) Blender Foundation, peach.blender.org, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0)
- [Sintel](https://commons.wikimedia.org/wiki/File:Sintel_poster.jpg), (c) Blender Foundation, durian.blender.org, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0)
- [Tears of Steel](https://commons.wikimedia.org/wiki/File:Tos-poster.png), (CC) Blender Foundation, Project Mango, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0)
- [Cosmos Laundromat](https://commons.wikimedia.org/wiki/File:CosmosLaundromatPoster.jpg), Andy Goralczyk and the Blender Foundation, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0)
- [Sprite Fright](https://commons.wikimedia.org/wiki/File:Sprite_Fright-movie_poster.jpg), Blender Studio, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0)
- [Elephants Dream](https://commons.wikimedia.org/wiki/File:Elephants_Dream_s5_both.jpg), Ton Roosendaal et al., [CC BY 2.5](https://creativecommons.org/licenses/by/2.5)
- [Caminandes: Llamigos](https://commons.wikimedia.org/wiki/File:Blender_Foundation_-_Caminandes_-_Episode_3_-_Llamigos_-_Cover_thumbnail.png), Blender Foundation, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0)
