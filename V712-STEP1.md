# Step1 only: public glass layer. Land files immediately, do not read whole repo.

Workspace: /home/hatch/workspace/phone-agent
Context: v7.1.1 light-mode settings cards are solid white; dark cards solid. Root cause: all palettes cardAlpha=1, museCardFillAlpha returns 1f for dark and cardAlpha for light non-glass.

Edit exactly:
1. droidbridge/root-frontend/src/main/java/com/droidbridge/root/ThemeEngine.kt
   - basePalette: every theme cardAlpha translucent (light ~0.62, dark ~0.68)
   - light outline: visible highlight border (white highlight + subtle edge); MATERIAL_YOU outline not Transparent
   - Monet branch: cardAlpha translucent too
   - MuseThemeProvider: cardSurface must NOT compositeOver into opaque; M3 surfaces translucent glass
2. droidbridge/root-frontend/src/main/java/com/droidbridge/root/DesignSystem.kt
   - museCardFillAlpha: dark no longer always 1f; light non-glass no longer always cardAlpha; both translucent glass, blur/cardOpacity slider still works, readable floor
   - MuseCard: visible highlight border
3. Create V712-GLOBAL-GLASS-REPORT.md: root cause, step1 changes with file+line+before/after, and a per-page checklist table listing all pages unchecked (chat, drawer, settings, appearance, home/library, search, diagnostics, keypool, agent, trust, pairing, tailscale, root subpages, oss, reply, bubbles, node card, voice bar).

No gradle, no packaging, no version bump. Finish after landing these.
