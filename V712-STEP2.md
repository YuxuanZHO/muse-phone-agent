# Step2: per-page direct solid fills -> glass (drawer/settings/subpages/node card/bubbles)

Workspace /home/hatch/workspace/phone-agent. Step1 public layer done (cardAlpha light0.62/dark0.68, MuseCard glass). Read V712-BRIEF.md追加 sections + V712-GLOBAL-GLASS-REPORT.md checklist.

Grep all root-frontend kt for: palette.card.copy(alpha = 1f), palette.card.copy(alpha = palette.cardAlpha) bypassing museCardFillAlpha, colorScheme.surface, Color.White backgrounds, solid black backgrounds, Surface/Card containerColor solid. Fix every card/list/panel/dialog/menu to translucent glass + highlight border (reuse MuseCard/LiquidGlassBox/museCardFillAlphaV70, no second style). Small controls (dots/badges/accent circles) and theme-preview mockups may stay solid, note reason in report.

Must cover and tick in report checklist with file+line before/after:
- ChatDrawer: panel, conversation rows, section headers (user: drawer not changed)
- SettingsUi all groups + V70ThemeSettingsUi (preview mockup noted)
- RootUi subpages (execution env/capability/diagnostics), ChatDiagnosticsPage, KeyPoolDiagnostics, AgentSections, TrustSection, WishPairingSections, HomeUi/Library, SearchUi, OssUi, ReplyUi, ChatComponents, DesignSystem dialogs/menus/inputs/buttons
- AiChatUi: user bubble + Muse bubble liquid glass (translucent+highlight+blur where feasible, readable); node status expanded card glass with real blur no text bleed, spacing adaptive ~10px from top bar (compute from actual topbar height/density, not fixed 104dp; MIX4 overlap vs Mi10 too-wide both fixed)
- TailscaleSection is locked/read-only: note its cards go through public MuseCard if true, do not edit locked files.

No gradle/packaging/version. Update report checklist ticks only for verified items. Land files, finish.
