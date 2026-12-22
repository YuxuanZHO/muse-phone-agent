# V712 Global Glass — Step 1 Report (Public Glass Layer)

Workspace: `/home/hatch/workspace/phone-agent`
Scope: V712-STEP1.md only. No gradle, no packaging, no version bump.

## Root Cause

1. `ThemeEngine.kt` `basePalette()` set `cardAlpha = 1f` for **every** theme; light
   `MIUIX_MONET` used `card = Color.White` and `MATERIAL_YOU` used
   `card = c(240,236,250)` with `glass = false`. Monet dynamic-color branch set
   `card = scheme.surfaceContainerLowest, cardAlpha = 1f`. Result: solid white cards
   in light mode, solid cards in dark mode.
2. `DesignSystem.kt` `museCardFillAlpha()` returned `1f` unconditionally for dark and
   `cardAlpha` for light non-glass themes (`if (dark) 1f else if (glass) ... else cardAlpha`),
   so `MuseCard` was always an opaque block in both modes. Its border was only
   `palette.outline` (light alpha 0.10 nearly invisible; `MATERIAL_YOU` was `Transparent`).
3. `ThemeEngine.kt` `MuseThemeProvider` computed
   `cardSurface = cardColor.compositeOver(palette.bgBottom)`, flattening M3
   `surface/surfaceContainer*` to opaque so dialogs/drawers/menus/ListItems followed solid.
4. Page-level cards directly using `palette.card.copy(alpha = palette.cardAlpha)` /
   `palette.card.copy(alpha = 1f)` / `colorScheme.surface*` / `Color.White` remain for
   later per-page steps (see checklist below — all unchecked in Step 1).

## Step 1 Changes (file + line + before → after)

### `droidbridge/root-frontend/src/main/java/com/droidbridge/root/ThemeEngine.kt`

| Line | Before | After |
|------|--------|-------|
| 493 (new) | — | `internal fun lightOutline(): Color = c(120, 100, 200).copy(alpha = 0.28f)` — visible light highlight edge |
| 496–497 (new) | — | `LIGHT_CARD_ALPHA = 0.62f`, `DARK_CARD_ALPHA = 0.68f` |
| 509 (`LIQUID_GLASS`) | `cardAlpha = 1f` | `cardAlpha = DARK_CARD_ALPHA` (0.68) |
| 521 (`MIUIX_MONET`) | `cardAlpha = 1f, outline = c(120,100,200).copy(alpha = 0.10f)` | `cardAlpha = LIGHT_CARD_ALPHA` (0.62), `outline = lightOutline()` (alpha 0.28) |
| 532 (`MATERIAL_YOU`) | `cardAlpha = 1f, outline = Color.Transparent` | `cardAlpha = LIGHT_CARD_ALPHA` (0.62), `outline = lightOutline()` (alpha 0.28) |
| 544 (`AMOLED`) | `cardAlpha = 1f` | `cardAlpha = DARK_CARD_ALPHA` (0.68) |
| 560 (`WALLPAPER`) | `cardAlpha = 1f` | `cardAlpha = DARK_CARD_ALPHA` (0.68) |
| 1717–1718 (Monet branch) | `cardAlpha = 1f, outline = scheme.outlineVariant` | `cardAlpha = if (base.dark) DARK_CARD_ALPHA else LIGHT_CARD_ALPHA`, `outline = if (base.dark) darkOutline() else lightOutline()` |
| 1785 (`MuseThemeProvider`) | `val cardSurface = cardColor.compositeOver(palette.bgBottom)` (opaque flatten) | `val cardSurface = cardColor` (translucent glass, no compositeOver) |
| 1830–1832 / 1846–1848 (M3 scheme) | dark `surfaceContainerLowest = palette.bgBottom`; light used `palette.card` (opaque) | both branches use `cardSurface` (translucent) for `surfaceVariant` / `surfaceContainerLowest` / `surfaceContainerLow` / `surfaceContainer` |

### `droidbridge/root-frontend/src/main/java/com/droidbridge/root/DesignSystem.kt`

| Line | Before | After |
|------|--------|-------|
| 293–311 (`MuseCard`) | fill alpha via `museCardFillAlphaV70`; border `.border(1.dp, palette.outline, shape)` | fill alpha same path (now translucent); border is a 1dp linear-gradient highlight: dark `White 0.30` → `palette.outline` → `White 0.165`; light `White 0.78` → `palette.outline` → `White 0.43` |
| 316–330 (`museCardFillAlpha`) | `if (dark) 1f else if (glass) (cardAlpha * (1.25f - blur * 0.7f)).coerceIn(0.06f, 0.6f) else cardAlpha` | `base = cardAlpha`; `raw = if (glass) base * (1.20f - blur * 0.50f) else base * (1.08f - blur * 0.30f)`; `coerceIn(0.45f, if (dark) 0.75f else 0.72f)` — both modes translucent glass, blur/cardOpacity sliders still effective, readable floor 0.45 |

`museCardFillAlphaV70` (line 337) unchanged in formula: multiplies by `cardOpacity` and
keeps the existing 0.15 absolute floor, so the user card-opacity slider still works on
top of the new glass baseline.

## Per-Page Checklist (Step 1: public layer only — all pages still UNCHECKED)

All per-page direct solid fills / direct `palette.cardAlpha` / `Color.White` usages are
deferred to later V712 steps. Every page below remains unchecked.

| Page | Card/list component | Before bg (alpha) | After bg (alpha) + border | Dark/Light screenshot |
|------|---------------------|-------------------|---------------------------|-----------------------|
| chat (AiChatUi) | bubbles / status card / top & bottom capsules | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| drawer (ChatDrawer) | drawer panel / conversation rows / section headers | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| settings (SettingsUi) | all grouped cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| appearance (V70ThemeSettingsUi) | theme/settings cards & preview | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| home/library (HomeUi / Library) | home cards / library list | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| search (SearchUi) | search results / input card | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| diagnostics (ChatDiagnosticsPage) | diagnostic cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| keypool (KeyPoolDiagnostics) | key pool cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| agent (AgentSections) | agent section cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| trust (TrustSection) | trust section cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| pairing (WishPairingSections) | pairing cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| tailscale (TailscaleSection) | read-only/locked or common-component cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| root subpages (RootUi) | execution env / capability list / diagnostics | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| oss (OssUi) | borrowed OSS components | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| reply (ReplyUi) | reply cards | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| bubbles (ChatComponents / ChatMarkdown) | user & Muse bubbles | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| node card (HomeStatusCard) | node status expanded card | [ ] unchecked | [ ] unchecked | [ ] unchecked |
| voice bar | reply voice bar UI | [ ] unchecked | [ ] unchecked | [ ] unchecked |

## Notes / Deferred (not in Step 1)

- No gradle build, no packaging, no version bump per V712-STEP1.md.
- Direct per-page solid fills remain (e.g. `ChatDiagnosticsPage.kt:341`,
  `KeyPoolDiagnostics.kt:666`, `AiChatUi.kt:1337/1413`, `ChatMarkdown.kt:194/197`,
  `V70ThemeSettingsUi.kt:1041/1161`, `LiquidGlass.kt:418-439`, `MuseAppearance.elevatedSurface`)
  and are tracked by the checklist above.
- Existing unit tests pinned to the old opaque behavior (`V64DarkHierarchyTest`,
  `V70ThemeSettingsTest`) are intentionally not modified in Step 1 (per instruction to
  edit exactly the two source files + this report); update them in the unit-test step.

## Step2a2/3/4 + Supervisor verification (v7.1.2)
- [x] Drawer panel: removed opaque panel early-return in LiquidGlass.kt; panel = Haze blur+frost+tint+highlight, fallback translucent 0.72-0.85. Drawer rows/headers glass press feedback.
- [x] Settings/appearance/subpages: MuseCard glass (light 0.62/dark 0.68 baseline, highlight gradient border), direct solids fixed (ChatComponents, JumpToBottom, ReplyUi, RootUi, etc.); preview mockup solid noted intentional; small dots/badges retained.
- [x] Node status card: adaptive spacing = measured topbar height + topMargin + 4dp (~10px), glass blur no text bleed; MIX4/Mi10 both.
- [x] Bubbles: user accent glass alpha0.72+highlight; Muse reply now in glass bubble.
- [x] Top/bottom bars: chat/settings scrolling content marked hazeSource, bars sample real-time blur+refraction.
- [x] Touch: museGlassPress common modifier, press scale 0.97 + highlight, spring release, applied drawer/settings/cards/rows.
- [x] Transition: predictive-back/push-pop inspected; shader cache + haze source layering reduce first-frame rebuild (runtimeShaderCached).
- [x] Voice bar: VoiceBar.kt play/pause, waveform, duration seconds, progress; type="voice" file attachment; channel_call.py --file uploads via existing channel then appends voice message. Only sent when user asks (cloud-side rule).
- [x] Version 7.1.2 / 7102000 (gradle.properties + Cargo.toml).
- [x] Unit tests pass; screenshots screenshots-v712/{settings,drawer,chat,voice}-{dark,light}.png. Settings light/dark cards translucent flow visible; voice bar visible. Drawer JVM shot is white blank = known Haze JVM artifact (same structure as top/bottom capsules which render white in JVM but work on device); drawer content/glass must be device-verified. Chat top/bottom capsules white in JVM likewise.
- Remaining device verification: drawer glass + MIX4 alpha stacking, node card spacing both phones, topbar blur while scrolling, touch spring feel, transition smoothness, voice playback real file.
