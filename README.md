# Rhythm for Windows

A Windows desktop port of [Rhythm](https://github.com/cromaguy/Rhythm), the open-source Android music player.

- **Library:** local folders and Navidrome/Subsonic servers (playlists, albums, search, starred, lyrics).
- **Playback:** gapless, crossfade, and WASAPI shared or exclusive output (bit-perfect where the device allows).
  Speed and pitch, skip silence, and Windows media controls.
- **Auto DJ:** builds a mix from a playlist or your library. You choose the energy shape, the blend lengths and
  which blend effects to use or rule out. True double drops.
- **Mixes:** saved Auto DJ mixes play back sample-accurately, with the song playing now shown inside the mix.
  Mixes are compatible with the phone app's saved-mix format.
- **Sound:** the phone's 10-band equalizer (double-precision parametric engine, same presets) and its ViPER effects.
- **Look:** the phone's audio-reactive chromatic aberration across the whole window.

The MilkDrop-style visualizer is a separate, optional add-on:
[Rhythm-Windows-Visualizer](https://github.com/Bbomby/Rhythm-Windows-Visualizer).

## Building

Windows 10 or 11, x64.

1. **JDK 21.** Any build works, for example Eclipse Temurin 21. Set `JAVA_HOME` to it.
2. **Rust** (stable) from https://rustup.rs, with the MSVC toolchain and the Visual Studio C++ build tools.
3. Build and install for your Windows user (no admin):

```
gradlew :desktopApp:createDistributable
powershell -File desktopApp\install-windows.ps1
```

`gradlew :desktopApp:run` starts it straight from the build. `gradlew :desktopApp:selfTest` runs the silent checks
(see `desktopApp/src/main/kotlin/chromahub/rhythm/desktop/SelfTest.kt` for the options).

The Android sources Rhythm for Windows shares with the phone app are under `app/src/main/java`. Only the files listed in
`desktopApp/shared-sources.txt` are included, and they compile unchanged against small JVM stand-ins in
`desktopApp/src/main/kotlin/android*`.

## Credits and licence

Rhythm for Windows is a port of [Rhythm](https://github.com/cromaguy/Rhythm) by Anjishnu Nandi and its contributors.
It shares Rhythm's code where it can and keeps its licence: **GPL-3.0-or-later** (see `LICENSE`).
Music, artwork and visualizer preset packs you add yourself are not part of this project.

## Support

If you find this useful, you can buy me a coffee: https://buymeacoffee.com/bbomby

<a href="https://buymeacoffee.com/bbomby"><img src=".github/buymeacoffee-qr.png" alt="Buy Me a Coffee QR code" width="180"></a>
