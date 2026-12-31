# Sudoku Lens AI

Floating on-screen Android Sudoku solver with hybrid **AI Vision (Gemini / Custom Server)** + **Offline ML Kit OCR**, automatic multi-variant box detection, optional **Auto-Fill** gesture automation, and a deterministic `<5ms` backtracking solver.

## Direct APK Download (Android 8.0–16)
👉 [**Download SudokuLensAI-v1.3.0.apk (46 MB, Latest)**](https://github.com/anythingpossible648274-cell/sudoku-lens-ai/raw/main/dist/SudokuLensAI-v1.3.0.apk)

- **SHA-256:** `b12bc466c0bb45666dcebb2bd1df85ae8878d663e0426f275c4178f926154216`
- **Signing note:** Signed with the same Android debug key as `v1.2.0` — **install right over `v1.2.0` without uninstalling**. (If upgrading from `v1.1.0`, uninstall `v1.1.0` first because `sudoku-lens.jks` is not stored in this repository.)

### What's New in v1.3.0
- **Fixed `"Capture failed"` Bug:** Drains stale buffered frames *before* hiding the floating overlay (instead of discarding the fresh post-hide frame), increases `ImageReader` `maxImages` to `3`, uses `image.use` to prevent buffer leaks, and polls on a background worker thread for up to ~900 ms — fixes static-screen captures in both AI Vision and Offline OCR modes.
- **Auto-Fill Automation (Optional):** Tap **`Auto-Fill`** after Solve displays the solution to automatically tap each blank cell and then its matching digit button below the board (with an instant red **`Stop`** button and **`Fast` / `Normal` / `Safe`** speed control in Settings).
- **3-Tier Bottom Keypad Detector:** Finds keypad buttons `1..N` via **Accessibility UI tree** (0 ms) → **Offline ML Kit OCR** (filters out small remaining-count badges) → **Gemini Vision AI fallback** (when API key is set, supports custom 2×3, 3×3, 1×9 keypads).
- **Accessibility Permission Checklist:** Added a one-tap **Auto-Fill Permission (Accessibility)** row in the dashboard.

### Previous: v1.2.0
- **Auto-Detect & Solve All Sudoku Box Types:** Supports `2×2` (4×4), `2×3` & `3×2` (6×6), `2×4` & `4×2` (8×8), `3×3` (9×9), `2×5` & `5×2` (10×10), `3×4` & `4×3` (12×12), and `4×4` (16×16).
- **Upgraded Multi-Size `GridDetector`:** Coverage-based comb scoring with sub-harmonic line penalty + thickness/energy contrast distinguishes both grid size and sub-box orientation.
- **Orientation Auto-Correction & Large-Grid Solver:** Automatically flips box orientation (`2×3 ↔ 3×2`, `4×3 ↔ 3×4`, etc.) when needed, supports `10..16` and hex symbols `A..G`, and adds hidden-single propagation for `10×10+` boards.
- **Dynamic Align, Edit & Overlay Views:** Renders exact `boxRows × boxCols` guide lines, a matching `1..N` keypad, live box-type switcher chips, and adds a `6×6 (2×3)` puzzle to the Practice Board.

### Previous: v1.1.0
- **Gemini API Fixed:** Updated default model to `gemini-3.5-flash-lite`, auto-migrates saved `gemini-2.5-flash` preferences, and adds automatic fallback + live `/v1beta/models` discovery.
- **Offline OCR Accuracy Upgrade (`6↔9`, `5↔7`, `8`, `1↔7`):** Per-cell local background removal + Otsu thresholding, border-line stripping, isolated 128×128 ML Kit OCR, topological `DigitVerifier`, and conflict-aware auto-repair.

## Build from Source
```bash
gradle testReleaseUnitTest assembleRelease
```
