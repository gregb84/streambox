# StreamBox for Android

An IPTV player for Android TV, Fire TV, phones and tablets, Android 6 and later. This is also the source code of apps with other names that say so in Settings, Licence.

## Building

You need JDK 17 and the Android SDK, with `ANDROID_HOME` set to where the SDK is.

    ./gradlew :app:assembleRelease -PPANEL_URL=https://example.com/panel

`PANEL_URL` is the address of the panel that lists the servers. Two other versions:

- `-POWN_SERVERS=true`, without a panel: people type in their own servers.
- `-PBRAND_TEMPLATE=true`, the blank app that renamed apps are made from. To make one of your own, change the name, panel address and version in `app/src/brand/assets/brand.json`, the pictures in `app/src/brand`, and the app id and `appName` in `app/build.gradle.kts`.

To sign the app with your own key, create `keystore.properties` with `storeFile`, `alias` and `password`. To find shows through TMDB, put your own key in `tmdb.key`.

## Licence

GNU General Public License version 3; see `LICENSE`. There is no warranty.

It includes [NextLib](https://github.com/anilbeesetti/nextlib) (GPL 3), which contains [FFmpeg](https://ffmpeg.org) (LGPL). It also uses AndroidX, Jetpack Compose, Media3, OkHttp, Coil and Gson, all under the Apache License 2.0.
