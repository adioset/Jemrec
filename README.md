# Voice Convert (RVC on Android)

Records your voice and plays it back in your trained voice, fully on the phone.

## What's here
- `tools/export_onnx.py`: turns your Applio `.pth` into `voice.onnx` + `contentvec.onnx`
- `app/`: Android app module (Kotlin + ONNX Runtime)
  - `VoiceConverter.kt`: ContentVec -> pitch -> RVC generator
  - `PitchYin.kt`: simple pitch tracker (the weakest part, see "Improving quality")
  - `MainActivity.kt`: record button, convert, play

## Steps
1. **Export models** (PC or Colab, inside the Applio folder):
   `python tools/export_onnx.py my-project_200e_15000s.pth out`
   If an import fails, fix the two marked `(A)` and `(B)` lines for your Applio version.
2. **Create the Android project**: Android Studio -> New Project -> Empty Activity,
   package `com.example.voiceconv`, min SDK 26. Replace/copy in the `app/` files from this folder.
   Make sure the root `build.gradle.kts` has the `com.android.application` and
   `org.jetbrains.kotlin.android` plugins (a new project already does).
3. **Add the models**: copy `voice.onnx` and `contentvec.onnx` (or the int8 file renamed to
   `contentvec.onnx`) into `app/src/main/assets/`.
4. Build and run on a real phone (not the emulator). The first launch copies the models to
   internal storage, so it takes a moment.

Building without a PC: push this folder to GitHub and let a GitHub Actions Android build
produce the APK. Termux cannot easily build Android apps.

## Expected limits
- Conversion is **offline** (record, then convert). Expect several seconds per few seconds of speech.
- App size is large (hundreds of MB with fp32 ContentVec; the int8 version is much smaller).
- Not tested on a device. Expect to debug shapes or input names on first run.

## Improving quality / speed
- Replace `PitchYin` with an RMVPE or FCPE ONNX model for steadier pitch.
- Use the int8 ContentVec; try fp16 for the generator.
- Compare a few epoch checkpoints (100e / 150e / 200e) in Applio before exporting.
- Pitch shift: change `pitchShift` in `MainActivity.convertAndPlay` (+12 / -12 for male <-> female).
- Real-time streaming is a later step (chunking with overlap + a faster pitch model).
