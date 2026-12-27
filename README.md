# Dodo — 100% On-Device Android Voice & Text Computer-Use Agent

Dodo is a privacy-first Android assistant (`minSdk 30`) inspired by the architecture uncovered in [`ClementineY/inside-skydive`](https://github.com/ClementineY/inside-skydive) and engineered specifically for on-device smartphones (low RAM, adaptive thermal headroom, and Android Accessibility APIs).

## First-Run Onboarding & User Experience

1. **Animated Welcome Intro (`WelcomeScreen`)** — Minimal, breathing-orb intro explaining voice control, live on-screen actions, and on-device privacy.
2. **Guided Permissions Setup (`PermissionsSetupScreen`)** — One-tap cards with live auto-refresh for **Accessibility Control**, **Microphone (`"Hey Dodo"`)**, and **Notifications**.
3. **Easy On-Device Model Picker (`ModelSetupScreen`)** — Automatically detects your phone's RAM and highlights the **★ Best Match** VLM/LLM alongside every other model with plain-English explanations, RAM requirements, **one-tap Download**, a direct **Hugging Face Link**, and one-tap **Import File**.
4. **Clean Ready-to-Use Home (`DodoHomeScreen`)** — Uncluttered live voice/text workspace with an animated status orb, quick-try prompts, real-time step feed, and a **top-right Gear icon** opening the dedicated **Settings (`DodoSettingsScreen`)** page.
5. **Live Overlay + Floating Bottom Prompt Bar (`DodoOverlayController`)** — Highlights exact target elements in real time (`LiveActionHudView`) and keeps a focus-safe prompt bar floating at the bottom of any app so you can interrupt, redirect, toggle voice, or tap **Stop** anytime.
6. **Natural Full-Duplex Voice (`NaturalVoiceController`)** — Stops speaking immediately when you start talking, answers side questions and **automatically continues your task**, applies live mid-task steering updates, and halts instantly whenever you say **"Stop"**.

## Curated On-Device Models

| Model | Modalities | Recommended Phone RAM | Format / Source |
| :--- | :--- | :--- | :--- |
| **Gemma 4 E2B** | Text + Vision + Audio | **8 GB+ RAM** | [LiteRT-LM on Hugging Face](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) |
| **Gemma 4 E4B** | Text + Vision + Audio | **12 GB+ RAM** | [LiteRT-LM on Hugging Face](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm) |
| **Qwen 3.5 2B** | Text + Vision | **6–8 GB RAM** | [GGUF on Hugging Face](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF) |
| **Qwen 3.5 0.8B** | Text + Vision | **4–6 GB RAM** | [GGUF on Hugging Face](https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF) |
| **LFM 2.5 VL 450M** | Compact Vision | **4 GB+ RAM** | [GGUF on Hugging Face](https://huggingface.co/LiquidAI/LFM2.5-VL-450M-GGUF) |
| **Dodo Instant Starter** | Built-in UI Tree Planner | Any Android phone | Included (0 MB) |

## Thermal & RAM Architecture

- **Isolated `:inference` Process (`InferenceEngineService`):** Runs native model memory over AIDL so Android's `lmkd` never kills `DodoAccessibilityService`.
- **Adaptive Thermal Governor (`ThermalMemoryGovernor`):** Monitors `PowerManager.getThermalHeadroom(10)` (`FULL` → `TREE_ONLY_ECO` → `DUTY_CYCLED` → `PAUSED`) plus `onTrimMemory()` and 45 s idle weight eviction.
- **Safety & Privacy:** Internet access is used **only** when you explicitly tap **Download** on a model card. Zero screen data, voice audio, or prompts leave your phone. State-bound confirmation gates payments, messages, deletions, and permissions.

## Build & Test

```bash
gradle testDebugUnitTest assembleDebug
```
