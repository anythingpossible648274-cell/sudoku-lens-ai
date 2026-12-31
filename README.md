# Sudoku Lens AI

Floating on-screen Android Sudoku solver with hybrid **AI Vision (Gemini / Custom Server)** + **Offline ML Kit OCR** and a deterministic `<5ms` backtracking solver.

## Direct APK Download (Android 8.0–16)
👉 [**Download SudokuLensAI-v1.0.0.apk (46 MB, Universal)**](https://github.com/anythingpossible648274-cell/sudoku-lens-ai/raw/main/dist/SudokuLensAI-v1.0.0.apk)

- **SHA-256:** `e41c4f71eb3c85f9c668506ef4def6b1d2b7bc285ed7cec000577a62637df80f`
- Signed with APK Signature Scheme v2 (universal `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).

## Features
- **Floating Overlay Bubble** over any Sudoku app (Android 8.0–16, `MediaProjection` compliant)
- **Click-Through On-Screen Solution Overlay** — tap directly through solved numbers to play
- **Hint Mode** — reveals 1 cell at a time with a glowing highlight
- **Align Tool** — drag & resize the 9×9 box manually if a game has unusual borders
- **Edit Grid** — fix any misread digit with red conflict highlights and re-solve instantly
- **Offline + AI Vision Hybrid**:
  - Works offline out of the box using `GridDetector` + Google ML Kit OCR
  - Optional Gemini API key (configured inside the app; never hardcoded) for top accuracy on dark/styled apps
  - Optional Custom OpenAI-compatible Vision URL & Remote JSON Config URL for remote model/endpoint updates without reinstalling
- **Built-in Practice Sudoku Board** (Light & Dark mode toggle) to test the overlay right inside the app

## Build from Source
```bash
gradle testReleaseUnitTest assembleRelease
```
