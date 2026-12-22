# v7.1.3 深色卡片真玻璃 brief（逐页清单，frontend-design 从头注入）

工作区 /home/hatch/workspace/phone-agent。用户真机截图 v7.1.2：设置页深色卡片仍近实黑、流光不透。没改好别出包；改好监工出 v7.1.3。

## frontend-design 审美注入（本轮从头生效，报告必须引用）
来源 ~/workspace/custom-skills/frontend-design/SKILL.md（Anthropic 官方）。先写令牌计划再改代码，报告引用你如何应用：
- 大胆只花一处：流光液态玻璃是记忆点，其余克制；删装饰渐变/统一灰影。
- 避 SaaS 卡片套件：圆角/alpha/描边按层级梯度，胶囊最透亮、内容卡次之、分组最静，不许全卡同一套实底。
- 结构即信息、字阶明确、动效只回应操作、流光低对比不抢字但必须可见透出。
- 两遍法：令牌计划（4-6色、字阶、层级alpha梯度）对照 brief 查模板默认，截图自批并写改动理由。

## 监工已定位根因（照此修+全面排查 alpha 叠加）
1. 深色卡色 darkCardSurface=#181A20 压在近黑画布 #0B0C10/#090A0E 上：alpha 约0.36-0.45 仍是黑叠黑，流光透不出，视觉=实黑。玻璃不是把黑卡调透，是浅色霜面：深色卡应为白色/冷色低 alpha 霜层（如白 0.07-0.16）+ 高光描边 + 真 Haze 模糊采样地面，让流光/壁纸颜色透进来；或显著抬高卡色亮度并降 alpha。二选一须截图证明流光色块在卡内可辨。
2. alpha 叠加链逐层查：palette.cardAlpha(0.68) × museCardFillAlpha(上限0.75) × cardOpacity默认0.6；M3 surface=cardSurface 同色叠在 MuseCard 上、elevatedSurface、抽屉 panel tint/frost、LiquidGlass tint、地面 museGround 渐变+光斑 restrainedBlobAlpha 上限0.32、壁纸 0.45 黑 scrim、bgScrim。任一层把流光压黑都算没改。有效合成色要在报告算出来（卡内像素 vs 卡外流光像素）。
3. MuseCard 目前只有 background 无 Haze 模糊（museCardGlassMode 未接入 MuseCard 本体？核查）：内容卡要真模糊采样或至少霜面透色，不许静态黑贴图。
4. 浅色同查：白卡 alpha0.62×0.6 叠浅底可能仍近实白，流光粉彩须透出。

## 目标口径
- 深/浅所有卡片/分组/抽屉/设置/二级/诊断/节点卡/气泡：真半透明霜面玻璃，卡内能辨流光/壁纸色，文字可读，高光描边可见。不要0.9假玻璃，不要透到看不清。
- 统一公共层（palette/MuseCard/M3 scheme/LiquidGlass tint）优先，再逐处直写实底。滑杆 cardOpacity/blur/bgScrim 仍真实生效。
- 不碰 chmod444 锁定文件；不改包名/模块id；无新增对外连接。

## 逐页清单（落盘 V713-GLOBAL-GLASS-REPORT.md 逐项打勾）
页面|组件|改前合成色/alpha链|改后霜面alpha+描边|深/浅截图
覆盖：chat气泡/状态卡/顶底胶囊、drawer、settings全分组、appearance、home/library、search、diagnostics、keypool、agent、trust、pairing、tailscale、RootUi二级、oss、reply、DesignSystem公共组件。grep background(/containerColor/palette.card/surface/Color.White/Black/Surface(/Card( 逐处判定。

## 截图验收（像素证据）
扩展截图门：settings/drawer/chat × 深/浅 ≥6张 screenshots-v713/。深色设置截图必须能辨卡内流光色（不是近实黑）；报告附像素采样：卡内 vs 卡外 RGB 对比。JVM Haze白条假象注明，但卡片霜面透色在JVM应可辨。
单测全过（更新钉旧口径断言并说明），版本升7.1.3/7103000。本步改代码+清单+截图，不打包（监工验收后打包）。
小步落盘：1令牌计划+公共层 2逐页直写 3截图+单测；每步报告记一笔。用 DSH Ops 工具面（ops_*）。

## 追加（用户补充：语音真机可用）
- 语音条端到端：Muse回复语音条点按播放/暂停、波形、秒数、进度；channel_call.py --file 发送语音消息全链路验证（生成测试音频→发送→App消息结构 type=voice 落盘证据）。不只是代码在，报告附真文件播放/发送证据，清单单独打勾。

## 追加真机反馈（全部纳入逐项清单，真机标准验收）
- 聊天顶栏文字重叠透字：顶栏真模糊不透字、标题/药丸/新建避让。
- 节点状态卡实黑：霜面玻璃透流光，间距自适应约10px。
- 抽屉实黑无玻璃：抽屉面板+列表霜面玻璃透流光。
- 接待员自称混元：接待员人设/系统提示必须自称沈晚晴/Muse，不许暴露底层模型名；查接待员提示词来源并修，报告引用改动文件。
- 截图门盲区如实标注：JVM看不到的（手势条/抽屉Haze/真机模糊）列明待真机验，不许声称已验。
