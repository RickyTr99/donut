<p align="center">
  <img src=".github/donut-banner.png" alt="Donut" width="640">
</p>

<p align="center">
  <em>The Simpsons Game</em> (Xbox 360) running natively on Android.
</p>

Donut turns your own copy of the game into native ARM64 code, directly on your device. It is based on
[The Simpsons Game Recompiled](https://github.com/YesterMester/TheSimpsonsGameRecomp) by YesterMester.

> [!NOTE]
> Donut is in early development and has only been tested on an AYN Odin 3. No game files are included.

## Features

- **Graphics profiles**: 720p, 1080p or 1440p, up to 60 fps.
- **Quick menu** while playing: brightness, volume, frame limit and touch controls.
- **Touch controls** you can move, resize and hide.
- **Mods**.
- **Save backups**.

## Requirements

- Android 10 or later (arm64) with Vulkan 1.1
- 8 GB of free space
- The European (PAL) version of the game, as an ISO file or an extracted folder

## Installation

1. Download the APK from the [latest release](https://github.com/RickyTr99/donut/releases/latest) and install it.
2. Tap **Install game** and choose your copy.
3. Wait for the game to be built, about two minutes on an Odin 3, then press **Play**.

While playing, **Back** or **L3 + R3** opens the quick menu.

## How it works

- **Game**: the ReXGlue recompiler translates the game's executable to C++, then clang compiles it on the device.
- **Engine**: the ReXGlue runtime, derived from Xenia, with a Vulkan renderer.
- **App**: Java and Android views.

## Building

Requires JDK 17, Python 3, Ninja and the Android SDK with platform 36, NDK 29.0.14206865 and CMake 3.31.6.

```sh
git clone https://github.com/RickyTr99/donut.git
cd donut
ANDROID_HOME=/path/to/sdk ./build.sh
```

The APK is written to `android/app/build/outputs/apk/debug/`. On Windows, use Git Bash.

## Credits

- [The Simpsons Game Recompiled](https://github.com/YesterMester/TheSimpsonsGameRecomp) by YesterMester (GPL-3.0)
- ReXGlue SDK by Tom Clay, derived from [Xenia](https://xenia.jp) ([license](engine/LICENSE))
- [LLVM](https://llvm.org) (Apache-2.0 with LLVM exceptions), packaged by [Termux](https://github.com/termux/termux-packages)
- [SDL](https://github.com/libsdl-org/SDL), [FFmpeg](https://ffmpeg.org) and the other libraries in `engine/thirdparty`
- [Luckiest Guy](https://fonts.google.com/specimen/Luckiest+Guy) (Apache-2.0), used in the menus
- [Outfit](https://github.com/Outfitio/Outfit-Fonts) (OFL), used in the banner

Donut is not affiliated with Electronic Arts, Fox or Microsoft.

## License

[GPL-3.0](LICENSE)
