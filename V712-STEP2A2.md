# Step2a2 precise edits only (lines verified by supervisor). Land now.

Workspace /home/hatch/workspace/phone-agent, files in droidbridge/root-frontend/src/main/java/com/droidbridge/root/

1. LiquidGlass.kt ~429: `if (panel) { Box(...background(solidSurface)) ; return }` makes drawer/dialog panels OPAQUE solid (v7.0.7 MIX4 workaround) — user: drawer not glass, node card solid white. Remove opaque panel early-return: panel must go through real glass path (Haze blur + frost + tint + highlight) in light AND dark. Keep anti-text-bleed: panel frost/tint thickness stays (museGlassTintAlphaFor/FrostAlphaFor panel values), blur radius panelBlur 40dp. If glassAvailable false, fallback must be translucent glass tint (alpha ~0.72-0.85) + highlight border, NOT solidSurface opaque. Note MIX4 alpha-stacking risk in comment/report; performance is ample, do not shrink.
2. DesignSystem.kt MuseBubble ~604: mine = solid accent gradient, theirs = palette.card alpha=1f. Make both liquid glass: mine accent gradient at translucent alpha (~0.72) + 1dp highlight border; theirs palette.card at museCardFillAlphaV70 alpha + highlight border. Text readable both modes.
3. AiChatUi.kt assistant reply currently no bubble (铺背景). Wrap Muse reply in glass bubble/card (MuseBubble mine=false or equivalent) so both bubbles glass; keep markdown/long-press/swipe working, width sensible.
4. AiChatUi.kt node status expanded card: spacing adaptive ~10px below top bar (derive from measured topbar height + ~4dp, remove fixed 104dp topPad if present); card glass blur no text bleed (via panel glass fix + its inner layers: check ~1413-1460 cardAlpha/bgBitmap layers, no opaque white layer).
5. ChatDrawer.kt ~216 mask bgBottom alpha: keep only if needed anti-bleed, reduce so flow/wallpaper shows; rows/headers glass highlight where solid.
Append report step2a2 with file+line before/after, tick drawer/chat/bubbles/node. No gradle/packaging. Locked files untouched.
