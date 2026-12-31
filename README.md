# Sudoku Lens AI

Floating on-screen Android Sudoku solver with hybrid **AI Vision (Gemini / Custom Server)** + **Offline ML Kit OCR** and a deterministic `<5ms` backtracking solver.

## Direct APK Download (Android 8.0–16)
👉 [**Download SudokuLensAI-v1.1.0.apk (46 MB, Latest)**](https://github.com/anythingpossible648274-cell/sudoku-lens-ai/raw/main/dist/SudokuLensAI-v1.1.0.apk)

- **SHA-256:** `8268712f6c0f769486f2e86603e70d02205b4f3e1a79426d5efb94d12b5673f8`
- Signed with the same persistent key as v1.0.0 — **install right over v1.0.0 without uninstalling**.

### What's New in v1.1.0
- **Gemini API Fixed:** Updated default model to `gemini-3.5-flash-lite`, auto-migrates saved `gemini-2.5-flash` preferences, and adds automatic fallback + live `/v1beta/models` discovery.
- **Huge Offline OCR Accuracy Upgrade (`6↔9`, `5↔7`, `8`, `1↔7`):**
  - Per-cell local background removal + Otsu thresholding (works on dark mode and blue-highlighted cells)
  - Thick border / blue selection box line stripping + central connected-component filtering
  - Isolated 128×128 ML Kit OCR on every ink cell cross-checked with full-grid OCR
  - Topological `DigitVerifier` (loop/hole vertical centroid + bottom-bar/upper-left-stem geometry)
  - Conflict-aware auto-repair for remaining OCR duplicates
- **Cleaner Screen Capture:** Drains stale buffered frames and waits 260 ms after hiding the floating bar so Row 0 is never obscured.

## Build from Source
```bash
gradle testReleaseUnitTest assembleRelease
```
