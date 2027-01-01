# Sudoku Lens AI

Floating on-screen Android Sudoku solver with hybrid **AI Vision (Gemini / Custom Server)** + **Offline ML Kit OCR**, automatic multi-variant box detection, optional **Auto-Fill** & **Loop** automation, and a deterministic `<5ms` backtracking solver.

## Direct APK Download (Android 8.0–16)
👉 [**Download SudokuLensAI-v1.4.0.apk (46 MB, Latest)**](https://github.com/anythingpossible648274-cell/sudoku-lens-ai/raw/main/dist/SudokuLensAI-v1.4.0.apk)

- **SHA-256:** `45fa9faaac6a1f691e14a234b22db9e898dbd1fdf8086ea8395b0bd229ab790e`
- **Signing note:** Signed with the same key as `v1.2.0` and `v1.3.0` — **install right over `v1.2.0` / `v1.3.0` without uninstalling**. (If upgrading from `v1.1.0`, uninstall `v1.1.0` first because `sudoku-lens.jks` is not stored in this repository.)

### What's New in v1.4.0
- **Continuous `↻ Loop` Mode:** Tap **`↻ Loop`** on the floating bar to automatically run **Clear old overlay → Solve → Auto-Fill → wait for done → wait 1s → repeat** until you tap **`■ Stop`** (also stops cleanly on `Hide`, `✕`, `Edit`, `Align`, or `Hint`). Transient capture/board/keypad misses automatically retry after 1 second.
- **Compact 2-Row Floating Bar:** Keeps `Solve | Hint | Edit | Align | Hide | ✕` on Row 1 and `Auto-Fill | ↻ Loop | status` on Row 2 so buttons stay easy to tap without overflowing narrow screens.
- **Dev Info Card:** Added at the top of the dashboard with **`Creator :- [Instagram logo] @NaahNotMeDude`** (tapping opens the Instagram profile).

### Previous: v1.3.0
- **Fixed `"Capture failed"` Bug:** Drains stale buffered frames *before* hiding the floating overlay, increases `ImageReader` `maxImages` to `3`, uses `image.use` to prevent leaks, and polls on a worker thread for up to ~900 ms.
- **Auto-Fill Automation (Optional):** Tap **`Auto-Fill`** after Solve to automatically tap each blank cell and its matching bottom digit button (with **`Fast` / `Normal` / `Safe`** speed control).
- **3-Tier Bottom Keypad Detector:** Accessibility UI tree → Offline ML Kit OCR → Gemini Vision AI fallback.

### Previous: v1.2.0
- **Auto-Detect & Solve All Sudoku Box Types:** Supports `2×2` (4×4), `2×3` & `3×2` (6×6), `2×4` & `4×2` (8×8), `3×3` (9×9), `2×5` & `5×2` (10×10), `3×4` & `4×3` (12×12), and `4×4` (16×16).
- **Upgraded Multi-Size `GridDetector`:** Coverage-based comb scoring with sub-harmonic line penalty + thickness/energy contrast distinguishes both grid size and sub-box orientation.

### Previous: v1.1.0
- **Gemini API Fixed:** Default model `gemini-3.5-flash-lite` with auto-migration & live `/v1beta/models` discovery.
- **Offline OCR Accuracy Upgrade (`6↔9`, `5↔7`, `8`, `1↔7`):** Per-cell background removal, Otsu thresholding, topological `DigitVerifier`, and conflict-aware auto-repair.

## Build from Source
```bash
gradle testReleaseUnitTest assembleRelease
```
