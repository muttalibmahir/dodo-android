# Dodo — 100% On-Device Android Voice & Text Computer-Use Agent

Dodo is a privacy-first, open-source Android assistant (`minSdk 30`) powered by **Google AI Edge LiteRT-LM (`litertlm-android:0.21.0`)** with native C++/GPU/CPU multimodal inference, inspired by [`ClementineY/inside-skydive`](https://github.com/ClementineY/inside-skydive).

## First-Run Onboarding & User Experience

1. **Animated Welcome Intro (`WelcomeScreen`)** — Minimal, breathing-orb intro explaining voice control, live on-screen actions, and on-device privacy.
2. **Guided Permissions Setup (`PermissionsSetupScreen`)** — One-tap cards with live auto-refresh for **Accessibility Control**, **Microphone (`"Hey Dodo"`)**, and **Notifications**.
3. **Easy On-Device Model Picker (`ModelSetupScreen`)** — Automatically detects your phone's RAM and highlights the **★ Best Match** `.litertlm` model alongside every other model with plain-English explanations, RAM requirements, **one-tap Download**, a direct **Hugging Face Link**, and one-tap **Import File**.
4. **Clean Ready-to-Use Home (`DodoHomeScreen`)** — Uncluttered live voice/text workspace with an animated status orb, quick-try prompts, real-time step feed, and a **top-right Gear icon** opening the dedicated **Settings (`DodoSettingsScreen`)** page.
5. **Live Overlay + Floating Bottom Prompt Bar (`DodoOverlayController`)** — Highlights exact target elements in real time (`LiveActionHudView`) and keeps a focus-safe prompt bar floating at the bottom of any app so you can interrupt, redirect, toggle voice, or tap **Stop** anytime.
6. **Natural Full-Duplex Voice (`NaturalVoiceController`)** — Stops speaking immediately when you start talking, answers side questions and **automatically continues your task**, applies live mid-task steering updates, and halts instantly whenever you say **"Stop"**.

## Native LiteRT-LM On-Device Models (`.litertlm`)

Every downloadable model runs natively on Dodo's linked **LiteRT-LM C++/GPU/CPU** runtime inside the isolated `:inference` process:

| Model | Modalities | Recommended Phone RAM | Size & Source |
| :--- | :--- | :--- | :--- |
| **Gemma 4 E2B** | Text + Vision + Audio | **8 GB+ RAM** | [~2.6 GB · Hugging Face](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) |
| **Gemma 4 E4B** | Text + Vision + Audio | **12 GB+ RAM** | [~3.66 GB · Hugging Face](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm) |
| **Qwen 2.5 1.5B Instruct** | Text (UI-Tree Planner) | **6–8 GB RAM** | [~1.6 GB · Hugging Face](https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct) |
| **Gemma 3 1B IT** | Text (UI-Tree Planner) | **4–6 GB RAM** | [~650 MB · Hugging Face](https://huggingface.co/litert-community/Gemma3-1B-IT) |
| **Qwen 3 0.6B** | Text (Ultra-Light) | **4 GB+ RAM** | [614 MB · Hugging Face](https://huggingface.co/litert-community/Qwen3-0.6B) |
| **Dodo Instant Starter** | Built-in UI-Tree Router | Any Android phone | Included (0 MB) |

## Thermal & RAM Architecture

- **Isolated `:inference` Process (`InferenceEngineService`):** Runs native LiteRT-LM `Engine` & `Conversation` over AIDL so Android's `lmkd` never kills `DodoAccessibilityService`.
- **GPU-First with Automatic CPU Fallback:** Uses OpenCL GPU acceleration (`libOpenCL.so` + `libvndksupport.so`) with vision backend on multimodal Gemma 4 models, falling back cleanly to CPU when unsupported.
- **Adaptive Thermal Governor (`ThermalMemoryGovernor`):** Monitors `PowerManager.getThermalHeadroom(10)` (`FULL` → `TREE_ONLY_ECO` → `DUTY_CYCLED` → `PAUSED`), disables thinking tokens for short action opcodes, closes per-step conversations immediately to cap KV RAM, and evicts weights on `onTrimMemory()` or 45 s idle.

## Download & Build

- **Download APK:** Grab the latest installable `.apk` from [GitHub Releases](https://github.com/muttalibmahir/dodo-android/releases).
- **Build from source:**
  ```bash
  gradle testDebugUnitTest assembleDebug
  ```
