# Step2a only: drawer + settings + node card + bubbles. Land immediately.

Workspace /home/hatch/workspace/phone-agent. Step1 public glass done.
Edit only these files (plus report):
- ChatDrawer.kt: drawer panel/rows/headers translucent glass + highlight border, no solid white/black. Grep its background/containerColor/palette.card/Color.White first, fix each.
- SettingsUi.kt + V70ThemeSettingsUi.kt: every group card/list glass (MuseCard already glass after step1; fix direct solid fills bypassing it). Preview mockup may stay, note in report.
- AiChatUi.kt: user bubble + Muse bubble liquid glass; node status expanded card glass real blur no text bleed; expanded card spacing adaptive ~10px below top bar (derive from topbar height/density, remove fixed 104dp if too wide; MIX4 overlap + Mi10 too-wide both fixed); top bar title/pill/new-chat no text overlap.
Reuse MuseCard/LiquidGlassBox/museCardFillAlphaV70. No locked files. No gradle/packaging.
Append to V712-GLOBAL-GLASS-REPORT.md: step2a changes file+line before/after, tick drawer/settings/chat/node/bubbles in checklist.
