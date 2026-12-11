# Cartoon Studio (Android)

An on-device Android video stylizer prototype. It extracts frames locally, runs an AnimeGANv2 Hayao ONNX model with ONNX Runtime, then rebuilds an MP4 locally with FFmpegKit-maintained.

## Important status

This is a **source project / first prototype**, not a tested release APK. It has not been built on a real device in this environment. The GitHub Actions workflow builds a debug APK and publishes it as an Actions artifact.

The app processes frames independently. Expect some frame-to-frame flicker; this is not a temporally-consistent video diffusion system. It uses a 12 FPS output to limit phone load. Portrait and landscape videos are preserved in a 720p canvas (720x1280 or 1280x720).

## Model and licensing warning

The model download is `vumichien/AnimeGANv2_Hayao/AnimeGANv2_Hayao.onnx` (8.65 MB). Its Hugging Face page labels the file Apache-2.0, but the model card points back to the original AnimeGAN terms, whose upstream repository states non-commercial use unless separate permission is obtained. Treat the model as **non-commercial / personal-use only** unless you independently resolve the rights. The app source is MIT; that does not change model licensing.

The workflow downloads the model during the build and packages it in the APK. Runtime conversion does not upload video, frames, or audio anywhere. Internet is not required by the app after installation.

## Build with GitHub Actions

1. Create a public or private GitHub repository and upload this folder's contents.
2. Open **Actions** and enable workflows.
3. Run **Build Android APK** manually, or push to `main`.
4. Open the successful workflow run, download `cartoon-studio-debug-apk`, and install `app-debug.apk`.
5. On Android, allow installation from the browser/file manager used to open the APK.

No signing key is configured. This is a debug APK for testing, not a Play Store release.

## Local build

Requires JDK 17, Android SDK platform 35 and Gradle 8.9.

```bash
gradle assembleDebug
```

The build expects `app/src/main/assets/hayao.onnx`. Download it from:
`https://huggingface.co/vumichien/AnimeGANv2_Hayao/resolve/main/AnimeGANv2_Hayao.onnx`

## Use

1. Open Cartoon Studio.
2. Tap **Choose video** and select an MP4.
3. Tap **Convert to Hayao 2D**.
4. Keep the app open while processing. Long clips can take a long time and need free storage.
5. The output is saved to Movies/CartoonStudio.

## Limits

- Best tested target: arm64 Android; model inference is CPU ONNX Runtime (no guaranteed NPU/GPU delegate).
- Input videos with unusual codecs may fail during FFmpeg decoding.
- Output uses MPEG-4 Part 2 video encoding for broad software availability; quality/size are not as good as H.264.
- Processing is offline after installation, but GitHub Actions needs internet to download dependencies and model at build time.
- This prototype is not optimized for background execution, cancellation, or very long videos.
