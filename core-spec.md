# VIZOR vizor-neural 核心视觉规格（1:1 还原参数清单）

> 来源（只读文本，未执行仓库代码）：`/tmp/vizor/desktop-plugins/vizor-neural/plugin.js`（v20.0.0，13,841 行）、
> `/tmp/vizor/vizor-feed/tools/core-strip/core-capture.html`（明文核心引擎，2,856 行，与插件内嵌核心同 `{type:'vizor-silk'}` 协议）、
> `/tmp/vizor/vizor-feed/src/{feed,scan}.js`、`page.tpl.html`、`/tmp/vizor/skins/vizor-neural.yaml`。
> 插件内核心页以 `SILK_B64`（plugin.js:28，167,623 字符单行）内嵌，本规格未解码它；几何/shader 参数取自明文 core-capture.html，
> 宿主层（色阶/HUD 面板/协议/增益）取自 plugin.js 明文。两者若有版本差，以 SILK_B64 为准，需另行核对。
>
> **纠正一个常见误述**：不是「silk 五层丝线」。原作是**厚玻璃莫比乌斯带 + 玻璃内三层桁架**（front skin / back skin / through-thickness web），
> 且明确「No rings, no ticks」——核心周围没有刻度环；刻度只出现在顶部罗盘条（每 5°）与 HUD 引线里。

---

## 1. 几何

### 1.1 形态 FORMS（core-capture:1003-1016，采样 N=180 段/圈）

四种形态是同一条半扭（tw=1，即 0.5 turn）莫比乌斯带的参数变形，玻璃与桁架在 morph 中保持完整。

| 形态 | R | w(半宽) | wob/lob | yA/yF | ph | cz | th0 | rk | tx | prec | 备注 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| mobius | 1.55 | .43 | .035/2 | .07/2 | 0 | 0 | .35 | 1 | 0 | 0 | 待机默认 |
| crown | 1.47 | .45 | .05/3 | .12/3 | .8 | 0 | .35+π/2 | 1 | .12 | .05 | thinking/tool |
| halo | 1.64 | .50 | 0/1 | 0/1 | 0 | .94 | −π/2 | 0 | 0 | 0 | 扭转集中成一次快速翻转 |
| infinity | 2.10 | .34 | 0/1 | 0/1 | 0 | 0 | .35 | .6 | 0 | 0 | lem=1, lh=.5（Bernoulli 双纽线，两叶错高） |

- FORM_INFO pitch（相机俯仰目标）：mobius .52 / crown .40 / halo .80 / infinity .62；HUD 文案 twist 恒 `0.5 TURN`、surf 恒 `SINGLE-SIDED`。
- 中心线：`r=R(1+wob·sin(lob·t+ph))·(1+env·0.03·sin(6t−8·time))`，`ph` 随时间 `+0.12·dir·time`；
  y 向波 `yA·sin(yF·t+ph)+mic·0.05·sin(5t+7·time)`。infinity 中心线 `x=rr·cos t/(1+sin²t), y=lh·sin t, z=rr·sin t·cos t/(1+sin²t)·1.6`。
- 扭转角 `θ=tw·(t/2+cz/2·sin(t−tc))+th0+roll+rollMods(u)`；roll 速率见 §6。
- rollMods：wring（thinking）`wring·0.68π·sin(6πu−1.3T)`；INVERT 结 `amp·π/2·(1+cos πx)`，x=(u−F)/.16，|x|<1。
- frame 每采样 12 float（C 中心 / W 半宽向量 / H 法线 / T 切线）；bandAt(tu∈[0,2),a,b)：第二圈自动翻面（sg=−1），一面覆盖双面。

### 1.2 玻璃体 GLASS SLAB（:1100-1119）

- 沿圈扫掠的圆角矩形（超椭圆）截面管：半厚 `GH=.095`，边缘外扩 `GPAD=.05`，超椭圆指数 `GEXP=7`（e=2/7）。
- 网格 `GU=220 × GP=36`，顶点 7,956，三角形 15,840；圈末 = 圈首翻面闭合。
- 截面半宽 A=|W|+GPAD·|H|，半厚 B=GH·|H|。IOR 1.50（折射率写死在 shader `refract(-V,Nf,1/1.5)` 与 HUD 标签）。

### 1.3 桁架 LATTICE（三层，:1120-1153）

- `LC=96` 列/圈，`LR=4` 行，展开双圈 `NC=192`，节点 `NN=768`。
- 行位置 `ROW_S=[-0.86,-0.2867,0.2867,0.86]`（(−1+2r/3)·.86）；奇数行错半列 → 背面 skin 与正面错半格，透过玻璃呈交叉。
- skin 高度 `LN=GH·.52=.0494`，节点高度带晶体不齐 `LN·(1+(rng−.5)·.5)`；随机种子 `MESH_SEED=20261208`（mulberry 式 rng，须同种子才 1:1）。
- 边：skin 边 1,920（横 768 + 行间斜 1,152）+ web 边 384（`nid(r,c)→nid(3−r,c+96)` 穿厚连接）= **EDGES 2,304**（HUD 显示 `2304 STRUTS`）。
- 三角面 CELLS **1,152**。线宽（辉光半宽，css px）`LW={skin:1.9, web:1.6, spark:1.9, shard:1.25, crack:1.5}`。
- 线段总池 SEGN=2,832 = 桁架 2,304 + 火花 SPKN 420 + 碎片边 22×3 + 裂纹 3×14。
- 点精灵池 PTSN=2,494 = dust 1,500 + embers 200 + hot nodes 768 + flares 18 + runners 8。
- 玻璃碎片 SHN=22：轨道半径 2.05–2.75，y ±.75，角速 ±(.04–.11)，自旋 .25–.85，尺寸 .07–.18，35% 带内红光。
- 投影光源：EMY=−1.58（环下），BEAM_R=.8；只有辉光+光束，无环无刻度。

### 1.4 相机

- FOV 36°，near 1.5 / far 40，camZ 默认 7.5，zoomDelta 每单位 0.003，camT 钳制 [5.5, 9.8]，竖屏 camT≥9。
- model 矩阵链 `tr(jitter)·rz(.2)·rx(pitch)·ry(yaw)`；pitch=pitchT+userPitch+my·.05，yaw=yaw+autoYaw+mx·.07+spin。
- Rpx = (H/2)/(tan(18°)·camZ)·1.62（环屏幕半径基准，HUD/粒子掩膜都用它）。
- 宿主 fit：`fitZ=clamp(7.5·0.8·vh/(1.03·max(240,bottom−top)),6.2,8.6)`，中心 cy=top+(bottom−top)·.51，语音舱 cy=top+(vh−top)·.39。

---

## 2. Shader 清单（GLSL ES 1.00 编写，WebGL2 时自动升 3.00）

程序：`LINE / CELL / GLASS / BACK / WALL_P / RAIN_P / HEART_P / SHARD / PTS / COPY / BLUR / COMP`，共用 `COMMON+ENV`。
GL 上下文：`{antialias:false, alpha:true, premultipliedAlpha:true, depth:false, powerPreference:'high-performance'}`；
WebGL2+EXT_color_buffer_float 时半浮点 HDR 渲染目标，否则 8-bit 回退。

### 2.1 COMMON（:347-406）

- uniform：uTime/uDark/uEmit/uNear/uFar/uBuildT0/uBuildDur/uRpx/uCC/uRes/uCenter/uE0..E4/uOrange/uGold/uEmber/uBlue/uBlueHi/uFocusY/uFocusK/uField/uPing/uHolo/uFieldF/uPx。
- 热色阶 ember(x)：E0→E1 smoothstep(0,.2) →E2 (.16,.42) →E3 (.4,.72) →E4 (.7,1)。
- heatC(t)=ember(.1+.3·ss(0,.15,t)+.22·ss(.15,.85,t)+.38·ss(.88,1,t))——冷端深红、长段亮红、热端只在最顶。
- depthFade：mix(.5,1,ss(uFar,uNear,z))，远面减半。
- buildVis：`age=uTime−(uBuildT0+(lap·.82+seed·.1)·uBuildDur)`，age<.22 时 34Hz 闪烁显形，flash=exp(−4·age)。
- holo：隔行线每 3 css px（cos(p.y·2.0944)），刷新带宽 .055 环半径，drop-out 按 5px 切片 hash。
- focusScan/scanHair/scanTrail：曲面扫描线，hair 宽以 device px 计，trail 长度参数化（桁架 .022、玻璃 .06）。
- centerClear：uCC=.7，中心 .1–.45 Rpx 内压暗。
- fieldMask：投影场（侧栏间、composer 上）软边 64/H。

### 2.2 ENV 影棚反射（:407-438）

- envMap(r,soft)：lo→mid 地平线 ss(−.13−.16soft, −.1+.05soft, r.y)；mid→hi 天顶 ss(.58−.2soft,.64+.1soft)，hi 混合 dark .22 / light .55。
- 5 块黑色 flag 板（rectLight，方向/半尺寸/soft 见源码 :424-428）+ key 光（方向 normalize(−.45,.55,.7)，半尺寸 .42×.3，带一条 75% 深的竖缝 qx=.05）+ strip（.9,.25,.35)/(.05,.7) + top（.1,1,.15)/(.6,.12)×.8 + rim 带（|r.y−.08|，soft 相关，×(.6−.35soft)）。
- key 方向 KEYL=normalize(−.52,.5,.69)（碎片 glint 用，pow36×1.6，只最强一片全亮、余 .2）。

### 2.3 LINE 桁架/火花/碎片边/裂纹（:440-522）

- 屏幕空间四边形线段：宽 wp=w·dpr·clamp(uRefW/w,0.7,1.4)，硬核 coreW=clamp((kind<1.5?.62:.85)·dpr/wp,.04,.95)，halo=exp(−6d²)。
- kind：0 skin / 1 web（亮度×.5）/ 2 spark / 3 shard edge / 4 crack。
- 桁架：draw-on 笔尖 pen=age/.2，笔尖光 exp(−((along−pen)·9)²)·1.6；电流头 head=exp(−((along−headX)·7)²)·headI；e=clamp(heat+head,0,2.4)；
  own=ss(.02,.45,e)；e>.95 时线芯转金 ss(.95,1.7,e)·.85；扫描蓝 fs=max(focusScan,pingFront(.045))，afterglow sb=scanTrail(.022)。
- 远面点阵化 dotK：far=1−ss(.08,.5,nz)，dash=step(.38,fract(along·5+seed·7.13))，最多压 .8。
- uLatA：dark .3 / light .18；uEmitK：dark .85 / light 1。dark 合成 L=core·(base·dotK+e·.75+fs·1.2+sb·.45)+halo·(e·.25+fs·.3+sb·.08)，alpha=L·.35。
- spark：col=mix(heatC(.55),uOrange,temp)，L=(core·1.35+halo·.45)·I。crack：暗底近白 vec3(.9,.93,1)/纸面 uLat·.35，红光封口 heatC(.62)。

### 2.4 CELL 三角面（:525-572）

- 镜像马赛克：envMap 反射亮度 lum，tone=.45+.8·hash(量化 seed)，uCellA dark .1 / light .035。
- 电流填充 glow=ss(.45,1.45,heat)·(dark .38/light .45)，色 heatC(max(temp,.3))。
- 游离面（hover 脱离，pass1）：金红边 ec=mix(heatC(.6),uGold,.35+.45·det)，Fresnel pow3，边宽 ss(.6,1.8,barycentric)。

### 2.5 GLASS 玻璃（:577-633）

- 折射偏移 `off=(Rr.xy+V.xy)·uRefr·(aspect,1)`，**uRefr=GLASS_REFR=.045**（屏幕比例），无色散（v12 去彩虹）。
- 散射 sc=heatC(.5)·softclip(scL,.8)·uScat，uScat dark .42/light .34，采样偏移 off·1.4；散射恒红。
- Fresnel F=.04+.96(1−ndv)^5；厚度 thick=1−exp(−.55/max(ndv,.12))；rim=1−ss(0,.32,ndv)，uRimA dark .35/light .3，uGlassA dark .12/light .04。
- 红 rim rr=(1−ndv)^3.4·uRedRim·(.5+.5·clamp(3·scL))，uRedRim=(dark .6/light .36)+ctxWarn·(.45+.2·sin πt)。
- 暗底加无色影棚高光 env.a·(1−ndv)^1.6·.3。截面扫描切口宽 ss(.05,.075,sd)，唇光 exp(−((sd−.062)/.01)²)，色 ember(.97)。
- 扫描接触点：scanHair(2.4)·rim^1.6，暗底蓝×2.2+白×.6，纸面混蓝 alpha≤.9。

### 2.6 BACK 背光/光束（:636-669）

- halo=exp(−.9r²)·.65+exp(−3.2r²)·.35（q.y/= .82 椭圆）；光束柱宽随高 ×(1+.28·up/Rpx)，竖条 bars=.4+.6·hash(floor(26a+60))³·(.8+.2sin(1.3t+19a))。
- 暗底：deep·halo·.14·act+red·beam·.08+red·src·.2+deep·pool·.07·act；纸面 alpha 版 .05/.03/.1/.025。焦散 cau=0（v15 关闭，函数保留）。

### 2.7 WALL_P 深场三角墙（:677-746）

- 曲面墙 f=1.15，网格 g=(θ·7.5+yaw·.5, yy·7.5)，三族 60° 线（1.1547=2/√3），节点 node=1−ss(.03,.11,Σfr)。
- 扫描揭示 rv=exp(−2.2·since)，since<.035 时 40Hz 闪烁；feed 电路 carrier=step(.6,hash)，流速 uFeed；撕裂 tear：bandId=floor(46·q.y)，step(.986,hash) 时横移 ≤.025·uTear，7Hz 换带。
- 口袋 pocket=mix(.3,1,ss(.85,1.4,dist))（环周围留净空）；边缘衰减 fm=mix(.5,1,…)；干涉 inter=.84+.16sin(1.3p.y)，roll 带 exp(−260(fract(.6q.y−.06t)−.5)²)。
- 扫描发丝 hair=1 device px，两侧渐隐 ss(.02,.16,fx)·ss(.98,.84,fx)；纸面只在环附近 nearRing=1−ss(1.05,1.9,dist)，hair×.22。
- 场边红三角标记 7×3.6 css px，内缩 9px。暗底蓝光/纸面墨线（aInk≤.5，aEdge≤.6）。

### 2.8 RAIN_P 代码雨（:749-771）+ 图集（:1327-1376）

- 8×8 图集每格 32px（256²），字形：0-9A-F（16）+ 16 机器符号（细线三角/菱形/六边形/刻度）+ G-Z（20）+ `_.:/-%#·`（8）+ 4 符号；
  字体 `700 23px Bourgeois`，线宽 1.7。解码词左竖线 rule 宽 ss(.035,.07,|pc.x−.04|)，标记菱形 ss(.17,.21,manhattan)。
- 列 COLN=64（活跃列数 clamp((field宽)/21,10,64)），每列 GLN=30 字形；深度 z∈{.3,.6,1}，字号 9+7z，步距 sz·1.2，列长 6–25，速度 (24+62z)·rnd(.7,1.3) px/s×DEEP.speed。
- 字形选取 72% hex / 28% 机器符号；头字 alpha 1，尾 .72(1−i/len)^1.5；环掩膜椭圆 rx=1.02R/ry=.78R，内 .28→1。
- 解码词：WORDS=[VIZOR,HERMES,GLASS,MOBIUS,CORE,SYNC,LINK,FOCUS,SIGNAL,TOPOLOGY,LATTICE,NODE]+实时 CTX%/TOK/S/TOOLS；
  词长≤14，持续 2.8s，逐字锁定 .25+.07k s，乱码 20Hz（fT=8t，ihash）；工具名在环两侧各一列。

### 2.9 HEART_P 事件辉光 BLOOM（:776-809）

- core=exp(−700r²)，inner=exp(−90r²)，halo=exp(−7r)·.6+exp(−16r²)·.4，outer=exp(−2.6r)，wash=exp(−4.5r²)；uHR=.85·Rpx。
- 色：中心 mix(amber,gold,.55)→heatC(.66) ss(.07,.26,r)→ember ss(.16,.5,r)·.85。闪烁 fl=1+.12(.45sin23t·sin(7.3t+1.3)+.25sin(41t+2))。
- BLOOM 包络：.14s 升、保持到 .55s、exp(−(t−.55)/.6) 衰，uHI=be·1.4。bokeh 已关（BOKEH=[]），star 环已关（循环 0 次）。

### 2.10 PTS 点精灵（:838-901）

kind：0 红尘（pin exp(−7r²)+.22exp(−2.2r²)，离焦转 disc）/ 1 玻璃内余烬 / 2 热点·runner 头 / 3 flare（四芒 streak+hot exp(−90r²)，size 20+8I）/
4 bokeh disc（未用）/ 5 节点光 / 6 reticle（环 r=.8、12 段 dash 旋转 .25/s、4 tick）/ 7 金粉（四芒星旋转 .6/s，白心 mix .6 dark/.15 light）。
景深 coc=clamp(|w−(camZ−.2)|·.35)，尺寸 base·clamp(camZ/w,.7,1.4)+coc·(尘/金 15、flare 90、余 5)，强度按面积守恒 vI·min(1,(base²+4)/sz²)。
纸面 alpha 放大：尘×2.1、金×2.6、余×1.15。

### 2.11 后期 COMP（:914-978）

- BLUR 9-tap 高斯权重 .227027/.316216/.070270，偏移 1.3846/3.2308 texel；两级：半分辨率（步 1.0）+ 四分之一（步 1.8）。
- tone：保色相 AgX 式——m=max 通道，knee 点 .6，mo=.6+.4(1−exp(−(m−.6)/.4))；仅金色（g/m ss(.35,.7)）在 m ss(2.5,8) 时向白热 mix(.1,.5)。
- glow：G0=mix(glowC·l1,B1,.82)·uG1+mix(glowC·l2,B2,.28)·uG2；uG1=(dark .85/light .8)·gk，uG2=(dark 1.15/light 1.1)·gk，
  gk=1+hover·.15+charge·.3+flash·.3+env·.25；HDR 时 knee(gL,1.6)；最终 G=mix(glowC·gL,Gh,.85)（红主导、金保留）。
- 纸面：ga=knee(Ga·.62,uHazeMax=.2)+ghost·.16，红渍 hz=mix(glowC,G/gL,.55)，墨不亮于覆盖率。
- 光线 rays：14 步径向采样 B2，衰减 .88/步，9 瓣 sin(9θ+.4t)，uRayK=min(1,best·.85+flash·.25)·(dark 1/light .75)，仅 pri≥2 事件。
- ghost 红影：uGhost=min(.75,.2−restK·.1+|yawVel|·.35+glitch·.6+morph .35)，偏移 (.0035+gk·.004)·(cos .31t·H/W, sin .31t·.6)。
- scanline uScanK dark .05/light .03，sin(2.2·fragY)；roll bar .06·uScanK·8·exp(−300(fract(.6uv.y−.05t)−.5)²)。
- glitch 撕裂：38 带，step(.82,hash)，横移 (band−.4)·glitch·.012，uGlitch=glitch²·(dark 1/light .35)。
- master=gain 映射 clamp(gain/2.05,.3,1.35)，reading 时 ×(alive .8/静 .56)；flick 每帧 50% 概率 .985–1.0。

### 2.12 渲染管线（:2597-2664）

1. inner（全分辨率）：WALL→RAIN→BACK→HEART→CELL(pass0)→SHARD→LINE(桁架+碎片边+裂纹)→PTS。混合 dark ONE/ONE，light ONE/ONE_MINUS_SRC_ALPHA。
2. emit（半分辨率，additive）：HEART→CELL→SHARD→LINE(全部)→PTS → BLUR 两级得 b1/b2。
3. scene（全分辨率+DEPTH16）：COPY inner → GLASS（深度 LESS，只留最近面，采样 inner+b2 散射）→ CELL(pass1 游离面)→LINE(spark，玻璃前)。
4. COMP 合成到透明 canvas；FX 2D overlay（罗盘/扫描标签）；HUD DOM。
- DPR：pr=clamp(dpr,1.25, embed?1.6:2)，像素预算 embed 4.4M / 独立 5.4M，超限每次 −.125。reading 时 ~30fps，否则 ~60fps（帧间隔门 1/31、1/61），dt 上限 .05。
- RT：inner/scene 全尺寸，e/a1/b1 半尺寸，a2/b2 四分之一尺寸。

---

## 3. 颜色

### 3.1 核心 GL 变量（core-capture:22-42；setGrade 仅 obsidian/dark→dark，paper 与 dim 共用 light 组）

| 变量 | light（paper/dim） | dark（obsidian） |
|---|---|---|
| --ink / --ink3 | #141619 / #636972 | #e8ecf2 / #939dae |
| --char / --on-char | #54575c / #fff | #2c323a / #e8ecf2 |
| --paper / --vig | #f1f4f7 / #c2ccd6 | #141922 / #07090c |
| --red / --title | #8e0a18 / #8e0a18（无辉光） | #ff5a3c / #ff6a42（0 0 18px rgba(255,80,40,.55)） |
| --gl-lat / --gl-rim / --gl-tint | #3d3234 / #1d2127 / #b6b2b4 | #9aa5b1 / #c9d3de / #0b0d10 |
| --gl-env-lo/mid/hi | #1a1d22 / #c9d0d8 / #ffffff | #000000 / #1e242c / #ffffff |
| --gl-e0/e1/e2/e3/e4 | #5b1710/#a8101c/#e8141e/#ff3b2a/#ffcf5c | #3a0806/#a0101a/#e8141e/#ff3b2a/#ffcf6a |
| --gl-glow / --gl-ember | #e8141e / #e8141e | #ff1e14 / #ff3b2a |
| --gl-orange / --gl-gold / --gl-amber | #f2a516 / #eaa412 / #ffd88a | #ffc24a / #ffd27a / #ffd690 |
| --gl-blue / --gl-blue-hi | #4d6f94 / #1f3d63 | #2f86ff / #c4e4ff |
| --panel | rgba(246,248,250,.84) | rgba(13,15,19,.8) |
| --dot（背景点阵） | rgba(64,74,86,.22) | rgba(226,232,240,.08) |

核心主红恒为 **#e8141e**（e2），金为高光、蓝为扫描层，三色分工不混大面积橙。

### 3.2 宿主三档色阶（plugin.js GRADE_META:476-480 + CSS 变量；默认 obsidian，循环 paper→dim→obsidian，Ctrl+Alt+G）

| 令牌 | PAPER 冷银灰纸 | DIM 深夜柔雾灰 | OBSIDIAN 暗室阳极黑 |
|---|---|---|---|
| --vz-paper | #eaeef2（skin 基 #EEF2F5） | #d5dae1 | #0d0f13 |
| --vz-sidebar | #e4e8ed | #cbd0d9 | #141820 |
| --vz-surface | #ffffff | #e4e8ee | #191e27（elevated #1c222c） |
| --vz-ink/2/3/4 | #141619/#34383f/#636972/#8d949e | #16191f/#343941/#5e6570/#818894 | #e8ecf2/#bec5d0/#8c96a6/#626c7c |
| --vz-red / --vz-crimson | #e04a3a / #c0392b | #cb2229 / #ad1c22 | #f03e46 / #e04a3a（dt-primary #e6323a） |
| --vz-line/2/strong | rgba(18,22,28,.135/.085/.28) | .13/.08/.28 | rgba(226,232,240,.11/.065/.24) |
| composer-fill | rgba(255,255,255,.86) | rgba(232,236,242,.88) | rgba(24,29,38,.90) |

- skin 基础（vizor-neural.yaml:7-64）：accent #E04A3A、primary #C0392B、warn/orange #D96520、selection #F7DAD6、border #CFD4DC；
  切角 clip-path --vz-ch 10px / --vz-ch-s 6px / --vz-ch-tr 8px（单角切）；ease cubic-bezier(.16,1,.3,1)。
- 背景：点阵 radial-gradient(circle, rgba(64,74,86,.25) .9px, transparent 1.3px) 46×46px 偏移 (23,17) +
  椭圆 64%×70% at 55% 44%：#f7f9fb 0% → #f1f4f7 28% → #e6ebf0 60% → #d4dce4 84% → #c2ccd6 100%。
- 核心宿主层（CSS 级联后段覆盖为准，plugin.js:10176-10183）：opacity .96、filter none；reading .22、reading+alive .36；
  obsidian reading .20 / +.32；dormant .9；voice-cockpit .80。早期 invert 滤镜方案已被覆盖，勿用。
- vizor-feed 色：RED #e04a3a、BRAND #b81d24、INK #141619、CHAR #3b4046、TEAL #33aeb1、LINE rgba(255,255,255,.82)；
  logo mark 深 #141619 + 红 #B81D24（viewBox 768，路径见 feed.js:16）。页面底 #0d1013，棋盘格 32px #2a2e33/#30353a。

---

## 4. HUD

### 4.1 悬停 HUD（core 内，Bourgeois，:57-88 CSS + :2013-2119 逻辑）

- 触发：光标在环足迹内（椭圆 Rpx·1.32，y×1.25）停留 >.16s 显示，离开 >.12s 隐藏；缩放 s=clamp(Rpx/240,.94,1.3)，基字号 12.5px·s，字距 .16em，大写。
- 组成：左上 headline（chip `GLASS CORE // LIVE` 高 1.5em、字距 .24em、红方点 .42em；title 2.6em/700/字距 .09em；strip 5 格 1.5×.55em（3 满+1 红+1 空）+ 百分比 1.5em tabular）；
  右 tag `‹‹‹ SIGNAL NODE / AZ 000.0 / EL 00.0`；左 tag `STRUCTURE / 2304 STRUTS / 1152 CELLS`；右下 data 表 FORM/TWIST/SURFACE/CORE(temp K)。
- 准星 reticle 44×44：红圈 r13、旋转刻度组（5s linear infinite，四向 6px 刻度+两红斜刻）、中心红点 r2.4；锚点取带上缘最右点，平滑系数 .14。
- 引线 1px var(--line)，红头点 r2.2，锚点空心点 r2.6；headline 位置 (cx−1.34R, cy−1.06R)，红规则线长 .86·宽；data 在 (cx+.74R, cy+.9R)。
- 入场：整体 90ms 淡入；sweep clip-path inset 动画 chip 220ms@110 / title 300@170 / strip 260@300 / tagR 240@120 / tagL 240@260 / data 260@360，
  easing cubic-bezier(.3,.7,.3,1)；reticle scale 1.9→1 240ms；文字 decode 乱码 34ms/帧、300–400ms 锁定（字集 ABCDEFGHJKLMNPQRSTUVWXYZ0123456789#%&*+=/<>）；
  title glitch 260ms steps(5) 红/蓝错位 ±3px。退场 150ms。
- 数值：pct thinking 97.4+1.9sin(3.1t)，余 99.987−.02|sin(.7t)|；temp=1180+rate·260+(heatK−1)·1400+Σheat(每4)·16+6sin(3.3t) K。

### 4.2 微排印 MICRO 三级（:2194-2286，常显，hover HUD 时让位）

- L1 事件 caption（环上 46px，10.5px/字距 .26em，char 底 chip 高 1.7em）：CALCULATING···→MODEL SUCCESSFUL 99.987% / TOOL CALL·DONE·FAILED / CONTEXT NEAR LIMIT / INVERSION 度数 / SECTION SCAN θ。
- L2 结构 tag（9.5px/字距 .24em，标题 700/.26em）：`GLASS MÖBIUS / 2304 STRUTS / 1152 CELLS / 1 SURFACE`，肘形引线锚带左缘；
  光源 tag `LIGHT SOURCE / λ 632.8 NM / 60 HZ / PHASE-LOCKED`，锚投影源下。
- L3 实时读数（8.5px/字距 .2em，右下，.5s 更新）：CTX% / SRC(LIVE·EST·DEMO·NO DATA) / TOOLS n·RUN·FAIL / TOK/S；warn 时红。
- 全部钳制在 safe 区内（四边内缩 12px）；opacity L2 .9/.85、L3 .75、引线 .8/.7；reading 时 ×.45，dormant 0，展开视图时让位。

### 4.3 FX 罗盘 + 扫描标签（2D overlay，:2304-2392）

- 罗盘：field 宽 >380 时显示，中心 (field 中，field.t+22)，半宽 min(230, fw·.27)，跨度 ±70°，刻度每 5°（高 3/15°→5/45°→7px，alpha .3/.55/.85×fade，
  fade=1−|d/70|^2.2），方位 N/NE/E… 每 45°（8.5px Bourgeois，字距 1.4px），中心红三角 notch 8×5 + `HDG 000`（8px）。
  工具菱形在 yb−24：运行红实心 r4.5+脉冲环 r7.5（.55+.45sin6t），失败红叉 7px，完成墨菱 r4。最多记 6 个工具（SEEN）。
- 扫描标签：扫描线扫过部件（SEAM LAP 0.000 / TWIST 0.5 TURN·180° / LATTICE B 2304 STRUTS / GLASS SLAB IOR 1.50 / 工具位）时触发，
  同时≤2、间隔≥.7s、同部件冷却 9s、持续 2.6s；菱形 r5+锁定环 r17→5（.35s），引线 16px 斜+64px 横（.3s 生长），
  名称 700 10px 字距 1.8px 逐字 .035s/字，副行 `SCANNING nn%`（.55s 到 100）→ sub，8px 字距 1.4px。色：蓝 #1f3d63/#c4e4ff、红 #e8141e/#ff3b2a、墨 #141619/#e8ecf2。

### 4.4 展开视图标签（:2122-2187）

SKIN A `96 × 3 CELLS / FRONT`、WEB `384 STRUTS / THROUGH GLASS`、SKIN B `OFFSET ½ CELL / BACK`、GLASS `IOR 1.50 / DISPERSION`；
11px/字距 .18em，标题 700/.22em，引线肘形 46+54px，红点 r2.4，同侧防重叠最小距 30px，expl>.55 渐显（.35 区间）。

### 4.5 宿主双侧仪表台（plugin.js:3476-3678，仅首页）

左列：01 CORE MATRIX（canvas 144×144）/ 02 NEURAL WAVEFORM（420×92）/ 03 QUANTUM HELIX（440×108）/ 04 SUBSYSTEM；
右列：05 ATTITUDE（132×132）/ 06 ALLOCATION / 07 UPLINK NODE / 08 KERNEL LOG。
- flank 宽 204px（compact 184 / wide clamp(248,16.5vw,294) / ultrawide clamp(276,17.5vw,324)；后段覆盖 wide clamp(276,18.2vw,344)、ultrawide clamp(304,18.8vw,368)）；
  位置 left/right 24px、top 112、bottom 40（覆盖后），1.5px 外侧边线 + 横向渐隐底 rgba(242,245,248,.34→0)。
- 列扫描线高 28px，红渐变至 rgba(224,74,58,.24)，7.5s linear infinite（右列延迟 −3.75s）；静息时 16s 且暂停隐藏，thinking 时运行，opacity .7。
- flank opacity .95（thinking 1），transition 700ms ease；列头高 24px、7.5px/字距 .16em、红底线 28×1.5px。
- safe 区 = [左 flank 右缘, 0, 右 flank 左缘, composer 顶] 下发核心；投影场再内缩 l/r 14、t +max(28,.045H)、b −6，最小宽 2.3·Rpx、高 1.6·Rpx。

### 4.6 回复系绳 TETHER（2D canvas，:150-259 / plugin @@TETHER 同源）

- 三次贝塞尔 40 段：控制点 k1=min(.38L,160) 沿环外法线、k2=min(.3L,130) 从文本右侧入，漂移 sin(.7t)·7 等；亮度剖面 prof=.3+.7·max(1−ss(0,.22,u),ss(.72,1,u))。
- 三层描边 dark [[7px,255,40,30,.09],[2.6,255,46,31,.22],[1.1,255,120,80,.85]] lighter；light [[7,232,20,30,.06],[2.4,·,.16],[1,168,16,28,.78]]。
- 脉冲彗星尾长 .09，速度 1/(.5+.12rnd) /s，≤7 次/s（间隔 .14s），同时≤8；端点节点 r1.7/1.9+flash·1.1，辉光半径 6/8+6flash。
- 生长 .38s、收缩 .5s、alpha 升 τ=1/8、降 exp(−3t)（reduce 6）；核心锚点 30Hz 回报宿主，节点选取 .25s 重选、平滑 τ=1/10，锚点热 .55·k、temp .7。

---

## 5. 字体

- 显示/ HUD：**Bourgeois**（插件内以 "VIZOR UI" 名嵌入，@@FONTS；core 内 @font-face 500/700 两档 woff）。
  宿主栈 --vz-din: `"VIZOR UI","DIN Next LT Pro",Bahnschrift,"HarmonyOS Sans SC","Segoe UI",sans-serif`。
- 正文 --vz-sans: `"HarmonyOS Sans SC","HarmonyOS Sans","Segoe UI Variable Text","Microsoft YaHei UI","Segoe UI",sans-serif`。
- 等宽 --vz-mono: `"JetBrains Mono","Cascadia Mono",Consolas,ui-monospace,monospace`（代码 .86em）。
- 仓库字体包：Bourgeois Light/Medium/Bold/Heavy（含 Condensed/Italic，ttf/woff/woff2/eot）、HarmonyOS Sans SC、JetBrains Mono；
  vizor-feed 只嵌 Bourgeois-Medium/Bold woff，@font-face 权重段 100–500 / 600–900，族名 "VIZOR UI"。
- 排印习惯：HUD 全大写、字距 .16–.26em、tabular-nums；标题 700、正文 500；feed 文案字距 .12–.32em，字号 11–32px（1600×1150 画布）。

---

## 6. 动画节奏

### 6.1 状态机 STATES（:1025-1033，coreP 以 τ=1/3 平滑过渡）

| 状态 | 形态 | rate 簇/s | size | I | run/rspd/row | dust | ember | simmer | HUD title |
|---|---|---|---|---|---|---|---|---|---|
| idle | 待机(mobius) | .14 | .9 | .9 | 0/.5/.7 | .25 | .5 | .16 | TOPOLOGY LOCKED |
| listening | 待机 | .10 | .7 | .7 | 0/.4/1 | .20 | .45 | .14 | LISTENING |
| halo | halo | .14 | .9 | .9 | 0/.5/.7 | .25 | .5 | .17 | HALO EXPANDED |
| tool | crown | .60 | .85 | .95 | 3/1.8/1 | .80 | .8 | .22 | TOOL LINK ACTIVE |
| thinking | crown | 1.60 | 1.1 | 1.05 | 3/1.0/.3 | 1.20 | 1.0 | .30 | REASONING |
| speaking | infinity | .70 | 1.0 | 1.0 | 1/.9/.6 | .80 | .8 | .26 | VOICE CHANNEL OPEN |
| infinity | infinity | .14 | .9 | .9 | 0/.6/.8 | .25 | .5 | .16 | INFINITE LOOP |

宿主状态优先级：tool > speaking/streaming > thinking > listening > userForm(点击循环 idle→thinking→halo→infinity) > 有草稿 listening > idle。
静息克制：约 7s 一簇电流、无 runner、细尘；LEAD 仲裁 pri 0 环境/1 状态/2 真实信号/3 手势，环境只在空台时发生。

### 6.2 全局节奏

- 呼吸：10s 周期（6 次/分）breathe=.5+.5sin(2πt/10)，缩放 breath=(breathe−.5)·.012，heatK 静息调制 −(.14−.24·breathe)；thinking 缩放 sin(2.4t)·.012。
- 自转 autoYaw .09 rad/s（thinking×1.45、charge×(1+1.4c)、静息×.4）；band roll .09 rad/s（静息×.45）；S.T thinking×1.45、静息×.55、dormant×.56、reduce×.25。
- morph：1.05s easeBack(c1=1.25 过冲)，同时 spin ±π/2（随机向），glitch=1；rebuild BUILD_DUR=1.3s（lap·.82 推进 + .12 前沿）。
- 扫描墙：WALLS.y −.62→.62，静息 .2/s（全程约 6.2s）、忙 .36/s（约 3.4s），tool 触发 boost=1（×(1+1.6boost)，boost 以 .35/s 衰）。
- 全息刷新带：y −1.5→1.5 速度忙 1.4/静 1 /s，间隔忙 1.5–3s/静 4–7s；drop-out 间隔忙 5–9s/静 9–17s，持续 .12–.22s，强度 rnd(.35,.7)（60% 帧）。
- 深场：speed 目标 thinking 1/tool .9/speak .7+min(1,tps/50)·.9/listening .25/静 .32（τ=1/1.4）；dens 忙 .92/静 .6；bright .95/.55；blink .4–1.3+tps/40；feed .45–1.2+tps/40·.8；tear dark .8/light .5 ×(忙1/静.55)。
- 解码词间隔忙 1.4–2.2s/静 2.6–4s。PING 脉冲已禁用（focusPing no-op，参数保留 1.7s）。

### 6.3 光系统

- patch ignite：BFS 随机生长（邻居 .62 概率），size 3–64 节点，hold 后 fall rnd(.35,.6)，总 dur=hold+1.8；包络升 .06s，冷却 .8s（temp 1.05→.55，边缘 −.3d²），闪烁 .84+.16sin(31t+5.7j)。
  环境簇 size=coreP.size·rnd(6,16)、I=coreP.I·rnd(1.2,1.9)、hold rnd(.15,.45)；rate 另加 env·2.4+hover·.5，listening×.7，reduce×.35。
- flare（FLN=18）：rise rnd(.05,.14)，env=ease(t/rise)(1−ease((t−.3dur)/.7dur))，半径 R(.4+.6ease(t/2.5rise))，高斯 exp(−1.3d²/rr²)，
  温度 .22+.5(1−ease(age))+.28exp(−t/.06)；爬行 hop rnd(.09,.3)、crawl rnd(.35,.85)；闪烁 .025–.06s 重掷（16% 跌至 .25–.55）。
- runner（RUNN=8）：寿命 rnd(2.5,6)s，I rnd(.8,1.2)，速度 rspd·rnd(.75,1.3)/.08 边/s，尾 trail .5I（衰减 exp(−1.6t)，temp .85），头光 1.3g。
- simmer：sin(5πu+.23t+1.3v)·sin(3πu−.17t−.9v+1.7) 波峰 >.45 才亮，×2·simmer，temp .32。
- ctx 量规：弧 u<fill 恒 +.15·gb（gb=(.85+.15breathe)(1+.5warn)），前沿高斯宽 .011、+.34+.08sin(2.3t+.7j)，temp .6；warn=clamp((ctx−.85)/.12)，ctx 平滑 τ=1/1.6。
- 工具：名 hash（FNV-1a）→固定节点 nid(1+(h>>11)%2, h%192)；start ignite(18,2,.5)+截面扫描+解码词×2，运行心跳每 rnd(.7,1)s ignite(7,1.3,.15)；
  成功 ignite(30,2.6,.7)+bigLight+火花 6+边缘喷粉 26/12+金尘 14；失败裂纹 3–4 支（每支 3–5 段，段长 .012–.023 lap），保持 1.5s、愈合 2.2s，glitch .45。
- 截面扫描：dur rnd(1.3,1.9)s，平面 d −2.4→2.4，thinking 时每约 6s 一次，tool start 必触发；点亮 |d|<.06 节点 +.9k、temp .97。
- 扫描点火：节点距扫描线 −7..3px 时 +.42(dark)/.34(light)·k，temp .93，trail .32。

### 6.4 粒子

- 红尘 seep (4+18·dust+40env)/s，金尘 (1.2+8·dust+20env)/s，热区尘 Σmax(0,heat−.3)/3·6·dust/s（60% 金）；
  边缘喷粉 6 个游走站点（u 速 ±.008–.018/s），每站 (7+8·dust+14env)/s，70% 金 30% 红，速度 rnd(.16,.5)。
- 尘寿命红 rnd(2,4)s/金 rnd(2.4,4.4)s，阻力 exp(−.8t)，漂移 sin(1.3t)·.025 等；尺寸红 1.6–3.0（8% 3.4–4.6）、金 2.4–4.0（15% 4.4–6.0），
  闪烁 .55+.45sin((9+14seed)t+60seed)，包络 min(1,8a)(1−a)^1.3，红尘温度随龄 ×(1−.75a)。
- 边缘火花：静息 110/s、忙 170/s（×(1+.8env)，reduce×.15），寿命 rnd(2,4)s，初速 rnd(.1,.26)（热处×1.35），
  阻力 exp(−.25t)、微重力 −.006，短划长 rnd(.035,.065)，亮度 min(1,6a)(1−a)^1.4(.75+.25sin(9t+seed))。
- 爆发火花：初速 rnd(.55,1.2)，寿命 rnd(.38,.85)s，阻力 exp(−3.2t)、重力 .25，尾长 .1·v。
- 玻璃内余烬 200：u 漂移 ±rnd(.002,.008)·.016(1+ember)/帧，s ±.95，n ±.85·GH·.9，尺寸 3，亮度随邻近 heat。
- 碎片 glintK：空台 1 / 忙 .1（τ=1/4）；shardT 静息×.45。

### 6.5 交互（宿主→核心协议 {type:'vizor-silk'}）

- 拖拽 orbit：dragDx→yaw +=dx·.0045，惯性 yawVel=dx·.0045·50、衰减 exp(−2.4t)；dragDy→userPitch +=dy·.0038 钳 ±.95。移动 ≥8px 取消充能。
- 长按 >280ms 充能：charge 升 1.45/s、降 5.2/s；缩放 ×(1−.09c)，抖动 ±.006c，尘被吸向按压点（pull 1.6c），
  释放（或 c>.18）→展开视图（expl 弹簧 k=70/d=10，钳 [−.08,1.15]，保持 3.4s，skin 抬升 .3、横扩 ×1.14）+lightBurst(5+6c)+flash。
- 单击（移动<6px）：循环形态+impulse（rebuild+lightBurst 3）；双击 <340ms：INVERT（1.9s，结绕圈一周）+lightBurst 6。
- 滚轮 zoomDelta=deltaY。按键 keyVib .24、回车发送 keyVib .45+intentCatch（.28 压缩 −.11→回弹 .08，1/1.65s）+rebuild+lightBurst 4；exhale .09 峰、1/.72s。
- hover 脱离面：半径 .17·Rpx，出 τ=1/7、回 τ=1/3.2，抬升 d·(.24+.42h)+bob .02sin(1.7t+20h)，缩小 1−.38d，倾角 d·(.5+.7h)，侧漂 .16d。
- gain：宿主默认 94（钳 20–100，步进 5），下发 gain=(gain/100)·(voiceCockpit?1.48:1.42)·distComp，
  distComp=1.42+max(0,fitZ−7.15)·.16；核心默认 gain=2.05，master=clamp(gain/2.05,.3,1.35)。
  例：fitZ=7.5 时 distComp=1.476，gain≈.94·1.42·1.476≈1.97。
- 下发字段：state/paused/blurred/reading/alive/gain/grade/standby=mobius/hud=true/mx,my(−.5..5)/ox,oy/safe[4]/ctx{used,src}/toolStats{n,failed}/snap；
  事件：dragDx,Dy / hold,hx,hy,releaseBurst / impulse / burst(invert) / explode / scan / zoomDelta / tokenRate,tps / tether{on,x,y} / tetherPulse（≤1/.22s）/ keyVib / intentCatch / exhale / lockOn,lx,ly。
  核心回报 {type:'vizor-silk-out', anchor, center} 30Hz。mx/my 50ms 节流，中心跟踪 60fps、偏移 >.5px 下发 snap。
- speaking env：max(tokenRate·.88, .18+.48|sin5.8t·sin(2.1t+1)|)，τ=1/14；tokenRate 衰减 1.45/s；mic listening .35+vib·.65，τ=1/12。
- reduceMotion：slow×.25、扫描/雨速 0、粒子×.3、火花数/3、HUD decode 直显、reticle 不转、ghost .15、rays 0。

---

## 7. vizor-feed（影视后期叠层）

- 画布 PW×PH=1600×1150，面板 X0,Y0,W,H=250,130,1200,900，时长 DUR=17.2s（feed/scan 同）。
- feed：城市格 LOT=10/ST=3.6，目标格 (TI,TJ)=(−1,−2)，路线 YOU=(TI+4,TJ−2)；天空 #d5dbe0→#edf0f2，地面 #e4e8eb，
  建筑顶 #fbfcfc/面 #e5e9ec/#d3d9de，目标染红 #c83a2c/#a92e22；logo 宽 560（源 3074×588），30×3 碎片显形 t=2.25+rnd·.85+c·.008；
  文案 INCOMING FEED / HANGZHOU // BINJIANG / CORE NODE / VIZOR // GLASS CORE / ID 0726 / END OF TRANSMISSION。
- scan：镜像构图（RY feed 45 / scan −45），扫描段 S0=5.3→S1=9.3s，部件标签 cpu/gpu/brace/ram/cool/fans，
  读数 CPU 3.90 GHZ / GPU 12 GB / MEMORY 32 GB / STORAGE 47%（示例值），INTEGRITY 百分比+SYSTEM NOMINAL 章。
- 两者共用 kit：lin/eo/eio/lerp/hash/flick/decode（乱码字集 ABCDEFGHJKLMNPQRSTUVWXYZ0123456789/#<>）/text（字距 ls 以 em 计）。
- core-strip 捕获：虚拟时钟每帧恰 1/30s，随机种子 20261208（与 MESH_SEED 同），保证逐帧可复现导出。

---

## 8. 1:1 还原检查表 / 未核对项

- [ ] 同种子 rng（20261208）生成桁架高度/碎片/线 seed，否则节点不齐与 glint 分布不同。
- [ ] HDR 半浮点 + 保色相 tone + 红主导 glow，缺一则红会漂橙/粉。
- [ ] 纸面（light）是「墨」不是「光」：alpha 合成、尘×2.1、glow 变红渍，勿直接套暗底 additive。
- [ ] dim 档核心走 light 组变量（宿主 UI 才变灰），勿给核心单独做 dim 色。
- [ ] 静息克制与 LEAD 仲裁是观感核心：idle 几乎静止、呼吸 10s、簇 7s 一次。
- [ ] 未核对：SILK_B64 内嵌核心与 core-capture 明文的逐行差异（本规格未解码）；plugin.js 后段 CSS 覆盖层较多，
  flank/host 尺寸已按后段覆盖取值，仍建议以浏览器 computed style 复核；boot-screen、voice 插件不在本规格内。
