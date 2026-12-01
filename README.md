<div align="center">

<img src="docs/app-icon.png" width="120" height="120" alt="Looplab app icon">

# Looplab ➰

**Convert GIF, WebP and MP4 on your Android phone. Nothing is uploaded, and the app needs no storage permission.**

![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Target SDK](https://img.shields.io/badge/targetSdk-37-7C4DFF)
![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)
![C++](https://img.shields.io/badge/C%2B%2B-native%20codecs-00599C?logo=cplusplus&logoColor=white)
![No FFmpeg](https://img.shields.io/badge/FFmpeg-not%20used-lightgrey)

</div>

---

## 🎯 Goal

Animated images move between three formats: GIF, WebP and MP4. Most converters either upload your files to a server or carry a large FFmpeg build.

Looplab does the conversion **on the phone** instead. It uses the hardware video codecs Android already has, plus small native codecs for the image formats. The aim is a converter that is:

- **Fast:** hardware H.264 encoding, with GPU scaling.
- **Stable:** every path is covered by on-device tests, and damaged files are repaired where possible.
- **Private:** files never leave the phone.
- **Small:** about 3 MB, with no FFmpeg.

Looplab is a personal app. It is not published on the Play Store.

## ✨ Features

| | |
|---|---|
| 🔁 **Two-way conversion** | GIF ⇄ WebP ⇄ MP4, in any direction |
| 💎 **Gifski mode** | High-quality GIFs from the [Gifski](https://gif.ski) encoder |
| 📦 **Batch conversion** | Pick up to 50 files and convert them all with the same settings |
| 📏 **Size presets** | Aim for a file size limit (for example, for a messenger), or pick an output resolution |
| ⏩ **Speed control** | 0.5× to 3× |
| ✂️ **Trim** | Keep only part of a clip |
| 🌐 **Share from the browser** | Share an image or a link, or paste a copied image; Looplab finds the original animation on the page |
| 💾 **Auto-save** | Results go to `Pictures/Looplab` or `Movies/Looplab` as soon as conversion finishes |
| ℹ️ **Source info** | Format, resolution, length and file size of what you opened |
| 🩹 **Damaged WebP repair** | Truncated files, or files with a wrong RIFF size, still open |

## 🧩 How it works

Every conversion goes through the same simple pipeline: frames are read as **RGBA images with a duration**.

```
            FrameSource                         FrameSink
  ┌──────────────────────────┐       ┌──────────────────────────────┐
  │ AnimSource  (GIF, WebP)  │──┐ ┌─▶│ NativeSink  (GIF, WebP)      │
  │ VideoSource (MP4, …)     │──┴─┴─▶│ Mp4Sink     (H.264, AAC copy)│
  └──────────────────────────┘ RGBA  └──────────────────────────────┘
                              + duration
```

| Piece | Built on |
|---|---|
| Video decoding | `MediaExtractor` + `MediaCodec` → `SurfaceTexture`, scaled with OpenGL ES |
| Video encoding | `MediaCodec` Surface input + `MediaMuxer`; hardware encoder first, then the software one. AAC audio is copied without re-encoding |
| WebP | [libwebp](https://chromium.googlesource.com/webm/libwebp) 1.6.0 (animation decoder and encoder) |
| GIF | Own C++ decoder and encoder: median-cut palette, serpentine Floyd–Steinberg dithering, frame differencing, LZW |
| GIF (high quality) | [Gifski](https://github.com/ImageOptim/gifski) 1.35.0, built from Rust as a static library |
| UI | Jetpack Compose, dark theme with a backdrop tinted by the media's own colours |

### 🔒 Permissions

| Permission | Why |
|---|---|
| *(no storage permission)* | Input comes from the Photo Picker or the system file picker. Output goes to MediaStore, and sharing uses a FileProvider. |
| `INTERNET` | Only used to download the original animation when you share a link from a browser |

## 🛠️ Building

**Requirements:** JDK 17, Android SDK 37, NDK `28.2.13676358`. Only an arm64 phone (`arm64-v8a`) is supported.

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. Release builds are signed with the debug key, so they install without a keystore.

The Gifski library is checked in at `app/src/main/cpp/third_party/gifski/`, so you don't need Rust. To rebuild it:

```bash
brew install rustup && rustup default stable && rustup target add aarch64-linux-android
sh scripts/build-gifski.sh
rm -rf app/.cxx   # so CMake picks up the new library
```

## 🧪 Testing

| Command | What it checks |
|---|---|
| `sh scripts/host-test.sh` | Builds the GIF codec and resizer on the computer and compares them with FFmpeg's output |
| `sh scripts/device-test.sh` | Runs the conversion tests on a phone connected over adb, and leaves the results there to inspect |

## 📁 Project layout

```
app/src/main/
├── kotlin/app/looplab/
│   ├── MainActivity.kt      share and send intents
│   ├── MainViewModel.kt     single and batch conversion state
│   ├── codec/               Converter, sources, sinks, EGL, link Fetcher, JNI bridge
│   └── ui/                  Compose screens, glass components, preview
└── cpp/
    ├── gif_decoder.cpp      GIF decoder
    ├── gif_encoder.cpp      GIF encoder (quantizer, dithering, LZW)
    ├── gifski_encoder.cpp   Gifski bridge
    ├── webp_codec.cpp       libwebp wrapper, with RIFF repair
    ├── resize.cpp           RGBA scaler
    └── third_party/         libwebp, Gifski
```

## 📜 License

Looplab links **Gifski**, which is licensed under **AGPL-3.0**, so builds that include it fall under the AGPL. **libwebp** is BSD-licensed.
