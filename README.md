# Sudoku Lens AI

Floating on-screen Android Sudoku solver with hybrid **AI Vision (Gemini / Custom Server)** + **Offline ML Kit OCR**, automatic multi-variant box detection, and a deterministic `<5ms` backtracking solver.

## Direct APK Download (Android 8.0–16)
👉 [**Download SudokuLensAI-v1.2.0.apk (46 MB, Latest)**](https://github.com/anythingpossible648274-cell/sudoku-lens-ai/raw/main/dist/SudokuLensAI-v1.2.0.apk)

- **SHA-256:** `0360ec3629cb59c1801bb238350f74db547c323e60eb9129a3ec7c5f0fff6bd6`
- **Signing note:** Signed with the Android debug key because `sudoku-lens.jks` is not stored in this repository — **uninstall v1.1.0 before installing v1.2.0** (or rebuild locally with your `sudoku-lens.jks` key to update in place).

### What's New in v1.2.0
- **Auto-Detect & Solve All Sudoku Box Types:** Supports `2×2` (4×4), `2×3` & `3×2` (6×6), `2×4` & `4×2` (8×8), `3×3` (9×9), `2×5` & `5×2` (10×10), `3×4` & `4×3` (12×12), and `4×4` (16×16).
- **Upgraded Multi-Size `GridDetector`:** Coverage-based comb scoring with sub-harmonic line penalty + thickness/energy contrast distinguishes both grid size and sub-box orientation (including colored borders on dark themes).
- **Orientation Auto-Correction & Large-Grid Solver:** Automatically flips box orientation (`2×3 ↔ 3×2`, `4×3 ↔ 3×4`, etc.) when needed, supports `10..16` and hex symbols `A..G`, and adds hidden-single propagation for `10×10+` boards.
- **Dynamic Align, Edit & Overlay Views:** Renders exact `boxRows × boxCols` guide lines, a matching `1..N` keypad, live box-type switcher chips, and adds a `6×6 (2×3)` puzzle to the Practice Board.

### Previous: v1.1.0
- **Gemini API Fixed:** Updated default model to `gemini-3.5-flash-lite`, auto-migrates saved `gemini-2.5-flash` preferences, and adds automatic fallback + live `/v1beta/models` discovery.
- **Offline OCR Accuracy Upgrade (`6↔9`, `5↔7`, `8`, `1↔7`):** Per-cell local background removal + Otsu thresholding, border-line stripping, isolated 128×128 ML Kit OCR, topological `DigitVerifier`, and conflict-aware auto-repair.
- **Cleaner Screen Capture:** Drains stale buffered frames and waits 260 ms after hiding the floating bar so Row 0 is never obscured.

## Build from Source
```bash
gradle testReleaseUnitTest assembleRelease
```
