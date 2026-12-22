# Step3: assistant bubble + remaining pages + topbar blur + touch spring + transition

Workspace /home/hatch/workspace/phone-agent, kt in droidbridge/root-frontend/src/main/java/com/droidbridge/root/
Done already: step1 public glass, step2a2 panel glass/bubbles/node spacing (verify, don't redo).

1. AiChatUi.kt assistant reply (~811, currently no bubble): wrap in MuseBubble(mine=false) glass, keep markdown/long-press/swipe/menu. Width: fillMaxWidth minus margins ok.
2. Remaining direct solids (grep verified): ChatComponents.kt:84 palette.card alpha=1f; JumpToBottom.kt:86 surfaceContainerHigh; V70ThemeSettingsUi.kt:963 preview (note if preview). Plus grep all kt background/containerColor/palette.card/Color.White/surface: fix card/list/dialog/menu solids to glass; small controls/preview noted. Cover RootUi subpages, ChatDiagnosticsPage, KeyPoolDiagnostics, AgentSections, TrustSection, WishPairingSections, HomeUi, SearchUi, OssUi, ReplyUi, SettingsUi groups (MuseCard already glass - verify direct bypasses only).
3. Top/bottom bar real-time blur: verify Haze source = chat/settings scrolling content, bars sample it (hazeEffect/hazeBlur), refraction highlight; if bars only static tint, wire haze source. No text bleed overlap.
4. Glass touch feedback: common Modifier (e.g. in DesignSystem/LiquidGlass) press scale ~0.97 + highlight flow + spring release; apply to clickable glass cards/rows/buttons/capsules/drawer rows/settings rows uniformly; keep click/longpress/haptics.
5. Transition jank secondary/tertiary: inspect navigation AnimatedContent/predictive back; reduce recomposition (remember/derivedState, avoid rebuilding blur layers in transition, defer heavy list), smooth duration/easing. Report root cause.
Append V712-GLOBAL-GLASS-REPORT.md step3 + tick checklist items verified. No gradle/packaging/version. Locked files untouched.
