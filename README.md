# NanoAgent — On-Device Android AI Agent (AICore + LiteRT-LM + Sherpa-ONNX)

NanoAgent is a native Kotlin + Jetpack Compose Android AI agent with multi-model local LLM, local neural ASR, local neural TTS, and natural hands-free voice interaction.

## Key Features

- **Top-Bar Model Selector Dropdown (AICore + LiteRT-LM)**
  - **Android AICore (`com.google.mlkit:genai-prompt:1.0.0`)**: **Gemma 4 E4B** (Preview Full / `nano-v4-full`), **Gemma 4 E2B** (Preview Fast / `nano-v4-fast`, 3x faster), **Gemini Nano 4 Stable (Full & Fast)**.
  - **LiteRT-LM Standalone (`com.google.ai.edge.litertlm:litertlm-android:0.21.0`)**: **Gemma 4 E4B Local**, **Gemma 4 E2B Local**, **Qwen 3 0.6B Local**, plus **Custom `.litertlm` File** import with GPU/CPU backend selection, Thinking Mode, multimodal images, and bridged agent tools.
- **Advanced On-Device ASR Models (`Sherpa-ONNX v2.0.4` + ML Kit)**
  - ML Kit GenAI Speech (Advanced & Basic)
  - **Moonshine Tiny EN** (~48 MB) & **Moonshine Base EN** (~102 MB)
  - **NVIDIA Parakeet TDT 0.6B v2** (~640 MB)
  - **Whisper Tiny EN** (~110 MB) & **Whisper Base EN** (~195 MB)
  - **SenseVoice Small Multilingual** (EN/ZH/JA/KO/YUE, ~230 MB)
  - Android Offline `SpeechRecognizer` fallback
- **Advanced On-Device Neural TTS & Multiple Voices (`Sherpa-ONNX v2.0.4` + ML Kit)**
  - ML Kit GenAI Neural TTS (8 Google voices: Clara, Marcus, Orion, Nova, Leo, Aria, Atlas, Luna)
  - **Kokoro v0.19 EN (int8)** — 11 US/UK studio voices (Heart, Bella, Sarah, Nicole, Sky, Adam, Michael, Emma, Isabella, George, Lewis)
  - **Kokoro v1.0 Multilingual (int8)** — 16 curated multi-accent voices
  - **KittenTTS Nano v0.2 (fp16)** — ~28 MB lightweight 8-voice neural TTS
  - **Piper VITS** — Lessac (US Female), Ryan (US Male), Amy (US Female), Alba (UK Female)
  - Android Platform TTS fallback
- **Natural Hands-Free Voice Mode**
  - **Neural Silero VAD v5** (~2 MB) + **Adaptive Noise Floor** + **Smart Trailing-Pause Extension** (extends wait automatically when you pause mid-thought on words like *"and..."*, *"um..."*, *"because..."*, and responds crisply after complete questions/commands).
  - Live **End-of-Prompt Lock-in Countdown Arc** around the reactive orb and an in-call **Speaker On/Off (TTS)** toggle (plus a persistent **"Speak Replies in Voice Mode"** setting in Settings).
  - **Natural Barge-In Interruption**: hardware `AcousticEchoCanceler` + `NoiseSuppressor` + Silero VAD + **480ms PCM pre-roll buffer** captures your opening interruption words without clipping while immediately aborting TTS (`AudioTrack` + native Sherpa abort) and LLM streaming.
- **Multimodal Chat, Attachments & Tools**
  - Camera photos, multi-image gallery, native PDF page rendering (`PdfRenderer`), text/code/JSON/CSV files.
  - Local device tools (`calculate`, `set_timer`, `set_alarm`, `get_device_status`, `open_app`, `open_device_settings`), Room-persisted Notes/Tasks, Conversational Memory, and optional Web Search (blocked in Strict 100% Offline Mode).
- **Live App Updates (OTA)**
  - Built-in [`AppUpdateManager`](app/src/main/java/com/nanoagent/app/data/updates/AppUpdateManager.kt) checks either a hosted `latest.json` manifest or GitHub Releases API, downloads the updated APK with progress, and launches Android's package installer via `FileProvider`.
  - Includes `.github/workflows/live-release.yml` to automatically build, test, publish a GitHub Release APK, and deploy a GitHub Pages `latest.json` + download page on every push to `main`.

## Build & Test

```bash
./gradlew assembleDebug testDebugUnitTest
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
