# WE 场景壁纸格式与渲染规格（第一阶段：JVM 桌面预览）

- 版本: v0.9（首轮，基于真实样本 + 反编译交叉验证）
- 日期: 2026-12-12
- 作者: format-research（task-4）
- 证据来源:
  - 真实包: /sdcard/Download/Steam/酒鬼女神的酒诡   梵·醺儿动态壁纸（多动作，音乐）/scene.pkg
    （PKGV0024，71 条目，126,713,440 B，包头 3185 B）
  - 真实解包目录: /tmp/we_scene（同一壁纸的 scene.json + 13 个 .tex + 18 mp3 + effects/shaders）
  - 反编译 A: /tmp/decA（mpkg 转换 App，含完整 Pkg/TEX/DXT/LZ4/ETC2 解码与场景合成源码）
  - 反编译 B: /tmp/decB（旧导出工具，含 Pkg/Tex/Scene 实现）
  - 本仓库脚本: tools/pkgscan.py（本文所有统计数字均可用它复现）
  - 交叉验证可视化: /tmp/comp_yup.png 与 /tmp/comp_ydown.png（见第 6 节，用真实 tex 合成的对照图）

> 标注约定: **[实测]** = 本机真实文件逐字节验证；**[decA]/[decB]** = 只有反编译源码依据；
> **[推断]** = 由实测数据推出但样本不足；**[未知]** = 尚无证据，不作臆测。

---

## 0. TL;DR 与支持矩阵

**结论**：project.json + scene.pkg 的桌面场景壁纸可以完整解析；渲染保真度的关键在 3 件事：
① scene 坐标是 **y 轴向上、origin 为层中心**（decA/decB 都算错了 y）；
② 纹理约 80% 是 **LZ4 压缩的原始像素**（不是 PNG）：解压后 bpp=4 是 RGBA8、bpp=1 是 GREY8，本样本没有 DXT；
③ 动画靠 **SPRITESHEET 图集 + TEXS 帧时长**，本样本 6~8 帧、0.12/0.16 s 每帧。

| 能力 | 状态 | 说明 |
|---|---|---|
| PKG 容器解析（PKGV0001~0024） | 支持 | 头 + 条目表 + 相对偏移，[实测] PKGV0024 |
| PKGM（移动/ETC2 包） | 暂不支持 | 仅 [decA] 有分支，无样本验证 |
| TEX 固定头 + TEXB0004 | 支持 | [实测] 13/13 样本均 TEXB0004 |
| TEXB0001/0002/0003 | 暂不支持 | [decA] 有解析分支，无样本 |
| PNG 编码纹理（imageFormat=13） | 支持 | mip0 即完整 PNG，PIL/BitmapFactory 直接解 |
| LZ4 纹理（RGBA8 / GREY8） | 支持（已验证） | 10/13 样本；bpp=decompressed/(w*h): 4=RGBA8, 1=GREY8；已解压出图验证 |
| DXT5/DXT3/DXT1 纹理 | 暂不适用（保留） | 本样本 0 个；仅当 bpp 异常时按 [decA] Dxt 解码 |
| ETC2/EAC（移动包） | 暂不支持 | [decA] Etc2CpuDecoder 可参考 |
| TEX 多 mip（PNG 5 级 / 压缩 1 级） | 支持 | 只需 mip0 |
| 多页图集（粉毛小人 2 页 / 8 帧） | 部分 | 当前只取第 1 页 6 帧，需补第 2 页 2 帧 |
| TEXS0003 序列帧信息 | 支持 | frameCount/frameW/frameH/frameDur [实测] |
| 内嵌 MP4 视频纹理（flags&32） | 暂不支持 | 样本 0 个；[decA] 有 looksLikeMp4 |
| scene.json 解析（version 5） | 支持 | objects/camera/general/effects |
| 层级坐标/缩放/alpha | 支持（公式已定） | [实测] 对照合成图（第 6 节） |
| angles Z 旋转 | 近似 | 样本角度极小（<0.05 度）；旋转方向符号未验证 |
| 动作切换（visible.user.condition） | 支持 | project.properties.action，本样本 5 个动作 |
| 文本/时钟层（text.script） | 静态近似 | 不执行 WE 的 JS 脚本；可用 text.value 快照或系统字体近似 |
| 音频（18 个 mp3 + music 选项） | 支持（映射已解出） | volume 脚本里的 THIS_VALUE 对应 music 选项值 |
| 特效 waterwaves（水波） | 近似（P1 必做） | 代价中：网格顶点位移 + mask；参数/遮罩已拿到 |
| 特效 blur（模糊） | 近似（P1 做） | 代价低-中：整层 1/4 分辨率高斯近似 4-pass |
| 特效 Simple_Audio_Bars（音频条） | 暂不支持（P3 暂跳+warning） | 需要实时音频频谱 g_AudioSpectrumXX，FFT 成本高 |
| 特效 change_3d（3D 透视） | 暂不支持（P2 暂跳+warning） | 代价高：透视变换 shader；可退化 2D |
| bloom/hdr/相机视差 | 忽略 | 样本 general 里均为关闭；视频导出用固定相机 |

---

## 1. PKG 容器

### 1.1 布局 [实测]

~~~
u32   magicLen            // =8（本样本），ASCII 长度
bytes magic[magicLen]     // "PKGV0024"；PKGV=桌面，PKGM=移动
u32   entryCount          // 71；合理范围 1..100000
repeat entryCount:
  u32   nameLen           // 文件名 UTF-8 字节数（1..4096 合理）
  bytes name[nameLen]     // 相对路径，用 / 分隔（部分工具写反斜杠，读到后应统一）
  u32   offset            // 相对“数据区起点”的偏移（不是绝对文件偏移）
  u32   size              // 条目字节数
dataStart = 当前文件位置   // 条目表之后，本样本 = 3185
条目绝对偏移 = dataStart + offset
~~~

- [实测] 本样本 magicLen=8，entryCount=71，dataStart=3185，
  max(offset+size)+dataStart = 126,713,440 = 文件大小（数据区无对齐/填充）。
- [实测] 条目**不保证按名字排序、不保证按 offset 递增**：首个条目是
  sounds/BACCHANAL.mp3 (offset 0)，第 2 个才是 scene.json (offset 3832917)。
  读取实现必须走条目表查找，不能顺序读。
- [decA] 用 readStringI32Size(32) 读 magic，等价于本布局（u32 长度 + 字符串）；
  [decB] 固定读 12 字节、判断 byte0==8 且 [4:12] 以 PKGV/PKGM 开头，只适用于 8 字符 magic。
- [实测] 包内 28 个 .json 包含 scene.json、models/、materials/、effects/；**不含 project.json**
  （project.json 在 .pkg 同级目录，是 WE 工程文件）。
- 文件名/路径 UTF-8；本样本无空目录条目。size 为 u32，单条目 <= 4 GiB。

### 1.2 校验与容错建议

1. magic 长度 1..64、匹配 ^PKG[VM][0-9]{4}$；
2. 条目数 1..100000；名字长度 1..4096；截断即报错；
3. dataStart+maxEnd 必须 <= 文件大小（更严格可要求 ==，本样本相等）；
4. 只在需要时 seek 读条目内容：127MB 包若整包读入，手机内存会爆。

### 1.3 pkgscan.py 复现 [实测]

~~~bash
python3 tools/pkgscan.py '<pkg路径>'     # -> /tmp/pkgscan/<name>.json + .report.md
python3 tools/pkgscan.py /tmp/we_scene   # 解包目录同样支持
~~~
本样本扫描耗时 0.06 s（只读包头 + 各 json + 每个 tex 头 256B/尾 8KB）。

---

## 2. TEX 纹理

### 2.1 固定头 [实测]（偏移从文件 0 开始，C 字符串以 NUL 结尾）

~~~
0    char[9]  "TEXV0005\0"
9    char[9]  "TEXI0001\0"        // 若头字段 flags&32 = 视频纹理
18   i32      fmt_a               // 样本恒为 0；[decA] 把它当 texFormat，语义存疑
22   i32      fmt_b               // [实测] 7 对应 RGBA8 数据, 2 对应 PNG 或 GREY8（语义未定，勿用于判定）
26   u32      w                   // 图像宽（显示尺寸，== TEXB 的 mip0 宽）
30   u32      h                   // 图像高
34   u32      tex_w               // 纹理宽（== 26，裁剪时可能不同）
38   u32      tex_h
42   u32      unknown             // 样本为随机值，未用
46   char[9]  "TEXB0004\0"        // 容器版本（本样本全部 0004）
~~~

### 2.2 TEXB0004 容器 [实测]

在 TEXB magic（偏移 46，9 字节）之后：

~~~
55   u32  blocks                 // 实测 1 或 2：数据块/页数（1=普通，2=粉毛小人多页）
59   i32  imageFormat            // 13=PNG（mip0 为完整 PNG 文件）；-1=LZ4 压缩的原始像素
63   u32  unknown0               // 样本 0
67   u32  mipCount               // PNG: 5；压缩: 1（本样本）
71   u32  block_w                // mip0 宽
75   u32  block_h                // mip0 高
79   u32  isLz4                 // 1 = 该块数据是 LZ4 block 压缩
83   u32  decompressedSize       // LZ4 解压后字节数（bpp=该值/(w*h): 4=RGBA8, 1=GREY8；PNG：0）
87   u32  byteCount              // 紧随其后的数据字节数
91   bytes data[byteCount]       // PNG 或 LZ4 压缩的原始像素（RGBA8/GREY8）
~~~

- PNG 纹理：byteCount 就是 PNG 文件长度，[实测] PIL 可直接打开（3840x2160 RGBA）。
- 压缩纹理：isLz4=1，按 LZ4 block 解压，输出长度必须等于 decompressedSize。
  解压后是**原始像素**，用 bpp = decompressedSize/(w*h) 判定：bpp=4 为 RGBA8
  （本样本 5 个彩色纹理），bpp=1 为 GREY8（本样本 5 个遮罩），其它值才可能是 DXT/BCn（见 2.3）。
  [实测] 3.tex: decompressedSize=49,766,400 = 3840*3240*4，byteCount=3,633,223，
  解压后 reshape 成 3840x3240x4 即得到干净人物帧、背景 alpha=0（/tmp/3_frames_grid.png）。
- **多 mip**：PNG 纹理 mipCount=5，mip0 数据之后是 4 个 [w,h,isLz4,decomp,byteCount,data] 块，
  依次 3840x2160 / 1920x1080 / 960x540 / 480x270 / 240x135（21scayl 为 645x800 到 322x400 等）。
  预览/导出只需 mip0；若要采样质量可用 mip1。
- **多页图集**：blocks=2 时 mip0 之后还有一块（结构为
  [u32 1][w][h][isLz4][decompressed][byteCount][data]）。[实测] 粉毛小人_4K.tex:
  blocks=2，页0 = 7680x6480（LZ4），页1 = 3840x4320（LZ4，decompressed=66,355,200）。
  结合 TEXS0003 的 frameCount=8 / frameW=3840 / frameH=2160：
  **页0 装 6 帧（2 列 x 3 行），页1 装 2 帧（1 列 x 2 行）**，合计 8 帧。
  只解页0 会丢第 7、8 帧 —— 这是当前样本里唯一的多页纹理。

### 2.3 压缩像素格式（本样本无 DXT）

- [实测] 10 个 imageFormat=-1 的纹理全部是 LZ4 压缩的**原始像素**：
  - bpp=4 -> RGBA8：3.tex / 4.tex / 5.tex / 动图_1080 / 粉毛小人_4K（5 个）
  - bpp=1 -> GREY8：masks/blur_combine_mask_*、masks/waterwaves_mask_*（5 个遮罩）
  验证方法：lz4 block 解压后 numpy reshape 成 (h,w,4) 直接出图，人物帧干净、透明背景
  alpha=0（/tmp/3_frames_grid.png、/tmp/fenmao_page0.png、/tmp/fenmao_page1.png）。
- 因此**解码判定用 bpp，不要用 fmt_a/fmt_b**：fmt_a/fmt_b 语义未定，样本里只是相关性：
  RGBA8 纹理 fmt_a=0/fmt_b=7；GREY8 遮罩 fmt_a=9/fmt_b=2；PNG 纹理 fmt_a=0/fmt_b=2。
- DXT/BCn 在其它包里可能存在：只有 bpp=0.5（DXT1）、bpp=1 但 fmt_a 非 9、bpp=2 等异常
  情况才需要；[decA] decodePixels 的 4=DXT5、6=DXT3、7=DXT1、8=RGB16、9=GREY。
  本样本 **0 个 DXT**，DXT 解码可先实现但本包用不到。
- ETC2：只有 PKGM（移动包）才用；[decA] 的 TEX_FORMAT_ETC2_EAC=5 分支。

### 2.4 TEXS0003 序列帧描述 [实测]（在数据块之后，文件末尾）

~~~
TEXS  +0    char[9] "TEXS0003\0"
      +9    u32 frameCount          // 3.tex=6, 5.tex=8, 粉毛=8, 动图=8
      +13   u32 frame_w             // 单帧宽（= 模型宽）
      +17   u32 frame_h             // 单帧高（= 模型高）
      +21   u32 unknown0            // 0
      +25   f32 frameDuration       // 0.16 / 0.12 秒
      之后还有若干 float/u32（本样本 213~277 B），未用于预览
~~~

[实测] 样本帧率表：3.tex/4.tex（3840x3240，2x3=6 帧）：0.16 s；
5.tex、动图_1080（7680x2160，4x2=8 帧）：0.12 s；粉毛小人（7680x6480+页1，8 帧）：0.12 s。
帧数 6 或 8，循环播放（无一次性动画证据）。

### 2.5 视频纹理 [decA]，样本 0 个

TEXI 头字段 flags&32 = 视频纹理，mip0 数据是 MP4（[decA] 以 byte[4:12] 是否
ftypisom/ftypmsnv/ftypmp42 判定）。遇到时不能当图片解码，应直接导出 mp4 或抽帧。
本样本 flags=2/7，无视频纹理。

---

## 3. model JSON（models/<name>.json）

[实测] 样本两种形态：

~~~json
// 非 autosize：显式设计尺寸  （models/3.json / 动图_1080.json / 粉毛小人_4K.json）
{ "width": 1920, "height": 1080, "material": "materials/3.json", "nopadding": true }

// autosize：尺寸=纹理尺寸，cropoffset 记录裁剪来源 （models/D17D*.json / D179*.json / 21scayl*.json）
{ "autosize": true, "cropoffset": "0.00000 -668.00000", "material": "materials/..." }
~~~

| 字段 | 含义 | 渲染处理 |
|---|---|---|
| width/height | 层设计尺寸（模型空间） | 帧尺寸 = TEXS.frameW/H（有 TEXS 时）；否则 = width/height；autosize 时 = 纹理 dims |
| material | 指向 material JSON | 先读 material；缺失时把 models/ 换成 materials/ |
| autosize | true 时用纹理尺寸 | [实测] 背景/酒台/21scayl 都是 autosize |
| cropoffset | 裁剪偏移（相对原图中心）[推断] | 不影响最终层位置：scene 的 origin 已经是裁剪后中心（D179 验证: 1080-668=412=originY） |
| nopadding | 图集无 padding | 计算 SPRITESHEET 列行时用整除 |
| vertices/uvs/indices/vertexcount | 显式几何体 | [decA] 遇到即跳过（暂不支持）；本样本没有 |

---

## 4. material JSON（materials/**.json）

[实测] 结构：一个 passes 数组，每个 pass：

~~~json
{ "blending": "translucent", "combos": { "SPRITESHEET": 1 },
  "cullmode": "nocull", "depthtest": "disabled", "depthwrite": "disabled",
  "shader": "genericimage4", "textures": [ "粉毛小人_4K" ] }
~~~

| 字段 | 样本取值 | 处理 |
|---|---|---|
| shader | genericimage4（普通层）；effects/waterwaves、effects/blur_*；workshop/.../Simple_Audio_Bars、change_3d | 普通层 genericimage4 = 直接贴图；特效 shader 走特效解释器 |
| textures | 纹理名数组，对应 materials/<name>.tex | 依次找 materials/<name>.tex，再按后缀匹配（decB 的 findEnds） |
| combos | SPRITESHEET=1（动画图集）、VERTICAL=1（blur y 方向）等 | SPRITESHEET 决定是否按图集切帧 |
| blending | translucent / normal | translucent = 标准 SRC_ALPHA 混合；normal = 不透明覆盖 |
| depthtest/write | disabled | 2D 场景忽略深度 |
| constantshadervalues | 普通层多为空 | 材质级 shader 参数默认值；scene 的 pass 会覆盖 |

[实测] 15 个 material（含 effects/ masks 的引用关系）：
- genericimage4 x8（普通图层）
- effects/waterwaves, effects/blur_downsample4/gaussian/combine（内建特效）
- workshop/3021673417/effects/Simple_Audio_Bars, workshop/2870426903/effects/change_3d（工坊特效）

---

## 5. scene.json（version 5）

顶层：camera / general / objects / version。

### 5.1 camera / general

- camera: center/eye/up（[实测] 正交相机：eye=(0,0,0), center=(0,0,-1), up=(0,1,0)）。
- general 关键项（[实测] 本样本）：orthogonalprojection = {width:3840, height:2160}；
  clearenabled=true, clearcolor="0.7 0.7 0.7"；fov=50, zoom=1, nearz=0.01, farz=10000；
  bloom=false, hdr=false, cameraparallax=false, camerashake=false, camerafade=true,
  windenabled=false, gravitystrength=1。
  视频导出**不需要**实现 bloom/hdr/相机视差/风；画布固定 3840x2160 正交。
- 背景：general.clearenabled 为 true 时先填 clearcolor（本样本第一层就是全屏背景图，
  看不到 clearcolor；导出时仍应按 clearcolor 填充底色）。

### 5.2 objects 字段 [实测]（本样本 31 个对象）

| 字段 | 说明 | 渲染处理 |
|---|---|---|
| id | 数字 id | 仅调试 |
| name / image | 名称；image 指向 model JSON | 有 image 才是纹理层 |
| size | 设计尺寸 "w h" | 画布尺寸来源（第一个层 size 判断 3840x2160） |
| origin | 层中心 "x y z"，**y 轴向上、原点在画布左下** | 见第 6 节 |
| scale | "sx sy sz"（缺省=1） | 层尺寸 = 帧尺寸 x sx/sy |
| angles | "rx ry rz"，rz 为屏幕内旋转（度） | 样本 rz 约 -0.02 到 -0.04 度，可忽略或按弧度旋转 |
| alpha | 0..1，缺省 1 | 乘到层透明度（Seconds=0.45, Date=0.48） |
| visible | true/false 或 {value, user} | 动作过滤 |
| effects | 特效数组（file/passes/constants/textures/visible） | 特效解释器输入 |
| parallaxDepth | 视差深度 "x y" | 固定相机导出可忽略 |
| disablepropagation | 特效是否向下传播 | 可忽略（2D 逐层处理） |
| config.passthrough | composelayer 透传 | Audio bar 层用；无纹理时跳过 |
| text / font / pointsize / padding / horizontalalign / verticalalign / maxwidth | 文本层 | 见 5.4 |
| sound / volume / playbackmode / startsilent / solid / mintime / maxtime | 音频层 | 见第 9 节 |

### 5.3 可见性 / 动作（actions）[实测]

- project.json: general.properties.action = {type:"combo", value:"1",
  options:[{label:"动作 1",value:"1"} 到 {label:"动作 5",value:"5"}]}。
- scene 对象 visible 三种写法：
  1. true/false（明显可见/隐藏）；
  2. { "value": true, "user": { "name": "action", "condition": "3" } }
     —— 当用户属性 action == condition 时显示；
  3. 旧格式 { "value": true, "user": "newproperty" }（user 是属性名字符串，
     没有 condition）—— 本样本的 Audio bar 层，按 value 显示即可。
- [实测] 动作可见性（pkgscan 统计）：action 1 显示粉毛小人（name="1"）+ 背景 + 酒台 +
  21scayl + Audio bar + 钟表/日期/星期/秒 + 18 个音频层；action 2 到 5 分别换成
  动图_1080 / 3 / 4 / 5 层。
  多动作壁纸的导出策略：选一个 action（默认项目 value），只渲染该 action 可见的层。

### 5.4 文本/时钟层（无 image、有 text）[实测]

样例（Clock）：

~~~json
{ "name": "Clock", "font": "systemfont_cambria", "pointsize": 33.0,
  "horizontalalign": "center", "verticalalign": "center",
  "size": "362 225", "origin": "2802.18 1170.08", "scale": "0.66156 ...",
  "alpha": 1, "angles": "... -0.00020",
  "text": { "script": "'use strict'; ... export function update(value){...}",
            "scriptproperties": {"delimiter": "：", "use12hFormat": {...}},
            "value": "0236" } }
~~~

- 值由 WE 内嵌 JS 定时更新（Date/Week/Clock/Seconds 都是脚本）。**JVM/Android 不应执行**
  WE 的 JS 沙箱脚本；第一版用 text.value 静态快照，或按脚本语义用系统时间近似
  （Clock/Date/Week/Seconds 语义明确，可从 value 里的格式推断）。
- 渲染：pointsize x scale 决定字号（样本 33 x 0.66 约 22 设计像素），size 是文本层设计框
  （用于对齐/裁剪），origin/scale 同普通层。
- 字体 systemfont_<name>：本样本 consolas / cambria；手机端用等宽/衬线替代字体即可
  （近似，字形不保证一致）。

### 5.5 音频层（sound 对象）[实测]

~~~json
{ "name": "ABSOLUTION.mp3", "sound": ["sounds/ABSOLUTION.mp3"],
  "volume": { "script": "...const THIS_VALUE = '1'; ... engine.userProperties.music ...",
              "value": 0.23 },
  "playbackmode": "loop", "startsilent": true, "solid": true,
  "mintime": 1.0, "maxtime": 5.0, "muteineditor": false, "id": 321 }
~~~

- 18 个 sound 对象各管一首 mp3；同一时刻只有用户属性 music 对应的那个在播
  （脚本里 THIS_VALUE 与 engine.userProperties.music 比较，play/stop）。
- [实测] pkgscan 已从 volume 脚本抽出映射：THIS_VALUE 1..18 对应 project music 选项值
  1..18 对应 18 个 mp3；每首音量 0.18 到 0.34（value 字段）。见第 9 节。

---

## 6. 坐标与变换（关键！）

### 6.1 画布与坐标系 [实测 + 可见性验证]

- 设计画布 **3840 x 2160**（scene.general.orthogonalprojection，也是首个全屏层的 size）。
- **y 轴向上，原点在画布左下角**；对象的 origin 是层中心（单位=设计像素）。
- 层尺寸 = 单帧纹理尺寸 x scale：
  layerW = frameW * scaleX，layerH = frameH * scaleY（autosize 时 frameW/H=纹理宽高；
  有 TEXS 时用 TEXS.frameW/H；否则 model.width/height）。
- 屏幕（左上原点、y 向下）坐标：
  left = originX - layerW/2
  top  = 2160 - originY - layerH/2
  旋转以层中心为轴（y 向上时逆时针为正；屏幕坐标下等价于旋转 -angleZ）。
- 输出缩放：k = outW / 3840（1080p 导出 k=0.5），所有几何乘 k；outH 应保持 16:9，
  否则按 fill/contain 裁剪策略处理。

**证据（可复现）**：用 /tmp/we_scene 的真实 tex 按上述公式合成（背景 + 酒台 + 21scayl），
得到 /tmp/comp_yup.png：酒台（吧台+烛台）在画面底部、21scayl 挂在右侧墙上，物理合理；
而用 y 向下公式得到 /tmp/comp_ydown.png：吧台跑到画面顶部倒挂，明显错误。
另外 models/D179（酒台）cropoffset y=-668 与 originY=412 满足 1080-668=412，
说明 cropoffset 以原图中心为基准、origin 已是裁剪后中心（y 向上）。

**与 decA/decB 的差异（重要）**：
- decA SceneLayout.placement: top = originY*k - layerH/2（**未做 y 翻转**），且层尺寸用
  画布宽 x scale（把 645x800 的图层拉成 3840 宽）—— 它只适合做“场景卡片缩略图”，
  **不能作为渲染坐标参考**；其解码部分（Pkg/TEX/DXT/LZ4）才是有价值的参考。
- decB Scene.layout: top = (1080 - originY) - layerH/2 —— 也错（把 2160 画布当 1080）。

### 6.2 其它变换

- alpha：层透明度（0..1）；translucent 混合 = 标准 src-alpha。
- angles rz：样本极小，可忽略；若实现，绕层中心旋转。
- parallaxDepth/cameraParallax：吃鼠标位置的视差，视频导出用固定相机，忽略。
- disablepropagation：特效是否向后续层传播，2D 近似可忽略。
- 裁剪：纹理可能大于帧（图集）；按 SPRITESHEET 切帧（第 7 节）。autosize + cropoffset 时
  以 origin 为裁剪后中心（见上）。

---

## 7. 序列帧（SPRITESHEET 图集）

### 7.1 规则

- material.passes[0].combos 含 SPRITESHEET 才是动画图集：
  - cols = texW / frameW，rows = texH / frameH（frameW/H = TEXS.frameW/H 或 model 宽高；
    nopadding 时整除；有 padding 时需按纹理实际排布，暂未遇到）。
  - 第 i 帧 = 图集第 row = i / cols, col = i % cols 格，像素区
    (col*frameW, row*frameH, frameW, frameH)，即 **row-major（先左到右、再上到下）**。
    [实测] 3.tex 2x3 六帧按 row-major 播放时相邻帧表情连续（/tmp/3_frames_grid.png）。
  - 多页图集（blocks=2）：帧序 = 第 1 页 row-major 之后接第 2 页 row-major
    [推断，基于粉毛页1 两帧视觉连续]；页内 cols/rows 用该页 w/h 与 frameW/H 计算。
- 帧时长 frameDur = TEXS.frameDuration（[实测] 0.16 / 0.12 s）；
  没有 TEXS 但帧数>1 时 WE 默认 0.1 s（[decB] 1036831949 = 0.1f）。
- 播放：t2 = t % (frameCount * frameDur)，i = floor(t2 / frameDur)，循环。
- 非 SPRITESHEET 的纹理（背景、酒台、21scayl、mask）都是单帧。

### 7.2 本样本图集 [实测]

| 纹理 | 图集尺寸 | frameW x H | 帧数 | cols x rows | frameDur |
|---|---|---|---|---|---|
| materials/3.tex | 3840x3240 | 1920x1080 | 6 | 2x3 | 0.16 s |
| materials/4.tex | 3840x3240 | 1920x1080 | 6 | 2x3 | 0.16 s |
| materials/5.tex | 7680x2160 | 1920x1080 | 8 | 4x2 | 0.12 s |
| materials/动图_1080.tex | 7680x2160 | 1920x1080 | 8 | 4x2 | 0.12 s |
| materials/粉毛小人_4K.tex | 页0 7680x6480 + 页1 3840x4320 | 3840x2160 | 8 | 页0 2x3 + 页1 1x2 | 0.12 s |

- 粉毛小人：只解 mip0（页0）只能拿到 6 帧；第 7/8 帧在页1（blocks=2 的追加块）。
  预览阶段若纹理太贵，可只用页0 循环 6 帧（近似），完整实现再拼页1。
- 3/4/5 层当前 action 不可见（action 2 到 5 才显示），预览 action 1 时不会用到。

---

## 8. 特效（effects）

### 8.1 数据结构

scene 对象 effects[]：{ file: "effects/…/effect.json", visible: true,
  passes: [{ id, combos:{…}, constantshadervalues:{…}, textures:[…] }] }。
effect.json 定义渲染 pass 链、fbos（离屏缓冲）与依赖；pass 的 constantshadervalues
对应 shader 里以注释声明的 material 参数名。

### 8.2 本样本特效清单 [实测]

| 特效 | effect.json | performance | pass 数 | scene 引用次数 | 关键参数/机制 |
|---|---|---|---|---|---|
| waterwaves 水波 | effects/waterwaves/effect.json | 未标注 | 1 | 4（都在酒台层） | UV 正弦位移：strength^2 x mask x sin(t*speed+dot(uv,dir)*scale)，exponent 控制波形；mask 纹理在 pass.textures[1] |
| blur 模糊 | effects/blur/effect.json | expensive | 4 | 2（背景层、酒台层） | 4 pass：downsample4 -> gaussian_x -> gaussian_y -> combine；fbos 两个 1/4 分辨率 |
| Simple_Audio_Bars 音频条 | effects/workshop/3021673417/.../effect.json | 未标注 | 1 | 1（Audio bar 层） | shader 用 g_AudioSpectrum16/32/64 Left/Right 实时频谱画 52 根条；combos: ANTIALIAS, CLIP_HIGH, RESOLUTION=64, SHAPE=7, TRANSPARENCY=5 |
| change_3d | effects/workshop/2870426903/.../effect.json | 未标注 | 1 | 1（Clock 文本层） | 3D 透视变换（rotate/scale/viewPoint/rotateMoveDeg），作用在时钟文本上 |

waterwaves 4 个 pass 的 constantshadervalues 与 mask [实测]：

| pass id | direction | exponent | scale | speed | strength | mask 纹理 |
|---|---|---|---|---|---|---|
| 55 | 0.0 | 0.81 | 10.65 | 5.0 | 0.03 | masks/waterwaves_mask_d26a20f0 |
| 75 | -2.7836229 | 1.0 | 26.61 | 5.0 | 0.03 | masks/waterwaves_mask_29af759c |
| 101 | 0.0 | 0.79 | 69.16 | 5.0 | 0.02 | masks/waterwaves_mask_14ac6553 |
| 128 | 0.0 | 0.68 | 106.39 | 5.0 | 0.01 | masks/waterwaves_mask_272a4a70 |

> 注意：4 个 waterwaves 是**叠加在同一个酒台层上的 4 个独立 pass**，每个有自己的 mask，
> 不能合并成一次位移。mask 是 LZ4 压缩的 1920x412 纹理，与酒台图尺寸比例一致
> （酒台 3840x824 的 1/2）。

### 8.3 按“出现频次 x 实现代价”排序（建议实现顺序）

| 优先级 | 特效 | 频次（本样本） | 实现代价 | 建议 |
|---|---|---|---|---|
| P0 | 无特效普通层 | 8 层 | 极低 | 先保证坐标/缩放/alpha/图集正确 |
| P1 | waterwaves | 4 | 中（网格位移 + mask + 参数） | CPU 顶点网格（如 48x12）双线性位移近似，或 Java2D/Android drawBitmapMesh；mask 按 alpha 乘 |
| P1 | blur | 2 | 低-中（整层高斯） | 第一版对层位图做 1/4 分辨率高斯再放大混合；参数从 effect.json fbos scale=4 取 |
| P2 | change_3d | 1 | 高（透视矩阵） | 第一版忽略/退化 2D（只影响时钟文本层，视觉影响小） |
| P3 | Simple_Audio_Bars | 1 | 很高（实时 FFT 频谱） | 第一版跳过或画静态占位；后续可用 mp3 解码 + FFT 模拟 g_AudioSpectrum |

（频次仅来自这 1 个真实样本；社群常见特效统计需要更多包样本，暂不臆测。）

---

## 9. 音频

- project.json: general.supportsaudioprocessing = true；
  general.properties.music = combo（选项 1..18），默认 value="1"。
- scene.json 里每个 mp3 是一个 sound 对象，volume 脚本用
  engine.userProperties.music 与 THIS_VALUE 比较选择播放哪一首（loop，startsilent）。
- **volume 脚本解析规则** [实测]：每个 sound 对象的 volume.script 里都有
  (1) `const THIS_VALUE = '<n>'`，(2) `engine.userProperties.music`（或
  `applyUserProperties(changed)` 里比较 `changed.music`）。脚本语义：
  music 值 == THIS_VALUE 时 play()，否则 stop()。用正则
  `THIS_VALUE\s*=\s*['\"]([^'\"]*)` 与 `userProperties\.(\w+)` 即可解析。
- [实测] pkgscan 抽出的完整映射（music 选项值 -> mp3 -> 音量；全部 playbackmode=loop、
  startsilent=true）：

| music 值 | mp3 路径 | 音量 | music 值 | mp3 路径 | 音量 |
|---|---|---|---|---|---|
| 1 | sounds/ABSOLUTION.mp3 | 0.23 | 10 | sounds/IDLE.mp3 | 0.26 |
| 2 | sounds/BACCHANAL.mp3 | 0.24 | 11 | sounds/LOUNGE.mp3 | 0.23 |
| 3 | sounds/BAD_TRIP.mp3 | 0.25 | 12 | sounds/OMEN.mp3 | 0.23 |
| 4 | sounds/BLACK_MASS.mp3 | 0.26 | 13 | sounds/PANDEMONIUM.mp3 | 0.26 |
| 5 | sounds/DAMNATION.mp3 | 0.25 | 14 | sounds/RECKONING.mp3 | 0.23 |
| 6 | sounds/DAYDREAM.mp3 | 0.26 | 15 | sounds/REVELATION.mp3 | 0.30 |
| 7 | sounds/DELIRIUM.mp3 | 0.26 | 16 | sounds/VELVET_WAKE.mp3 | 0.24 |
| 8 | sounds/DEMON'S_SHOT.mp3 | 0.24 | 17 | sounds/VICE.mp3 | 0.23 |
| 9 | sounds/GRACE.mp3 | 0.34 | 18 | sounds/WELCOME_SHOT.mp3 | 0.18 |

  导出 MP4 时：按所选 action + music 选项选 mp3，音量作为混音增益，循环播放，
  用 ffmpeg 与视频合成（-shortest / -stream_loop）。
- 音频播放语义：loop、startsilent、mintime/maxtime（过渡时间）、solid；导出成片通常
  循环整轨即可（视频长度 = 用户选择时长）。
- 本样本 18 首 mp3 共 82.1 MB（占包体 68%）；视频导出应只取选中那首，避免整包转码。

---

## 10. pkgscan.py 与首轮扫描摘要

~~~bash
# 真实包（PKGV0024）
python3 tools/pkgscan.py '<...>/scene.pkg'
#   -> /tmp/pkgscan/酒鬼女神的酒诡_..._pkg.json / .report.md
# 解包目录
python3 tools/pkgscan.py /tmp/we_scene
#   -> /tmp/pkgscan/we_scene.json / .report.md
~~~

首轮扫描（真实包）关键数字：
- PKGV0024，71 条目，120.8 MB，包头 3185 B，数据区 126,710,255 B（无填充）。
- 顶层目录字节：sounds 82.1 MB (18)、materials 38.7 MB、scene.json 34.8 KB、shaders 26.9 KB、
  effects 3.7 KB、models 890 B。
- 扩展名：.json x28、.mp3 x18、.tex x13、.vert x6、.frag x6。
- scene.json：version 5，31 objects（10 纹理层 + 4 文本层 + 18 音频层，其中 1 层无图仅特效）。
- 纹理：TEXB0004 x13；imageFormat: -1(compressed) x10 + 13(PNG) x3；
  fmt_b: 7 x5 + 2 x8；mipCount: 1 x10 + 5 x3；LZ4 x10、raw x3；
  序列帧：0.16 s x6 帧 x2 + 0.12 s x8 帧 x3；无视频纹理。
- 特效：waterwaves x4、blur x2、Simple_Audio_Bars x1、change_3d x1。
- 音频：18 mp3，82.1 MB，music 选项 1..18 一一对应（完整表见第 9 节）。
- JSON 里另有 layers[]：已按第 6 节公式解析出每层的 texture / 帧数 / frameDur /
  1080p 屏幕矩形（left/top/w/h），SceneRenderer 可直接对照，不必自己再解析一遍 scene.json。
- 解码验证产物（/tmp）: 3_frames_grid.png（3.tex 六帧 row-major）、fenmao_page0.png /
  fenmao_page1.png（粉毛两页）、comp_yup.png / comp_ydown.png（坐标对照）。
- 设备上只找到 1 个真实 .pkg：Steam 目录下另有 4 个 project.json 但都是 mp4 视频壁纸
  （DEMON'S SHOT 1、DEMON'S SHOT、PUKEY GODDESS SHOT TRICK、梵醺儿2.0）。

---

## 11. 给 SceneRenderer / Android 的实现建议

1. **先落地坐标公式**（第 6 节），用 /tmp/we_scene + 单帧合成对比 /tmp/comp_yup.png 验证；
   注意 3840x2160 设计坐标到 1920x1080 输出时 k=0.5。
2. **解码优先级**：PNG 直接解码（3/13）-> LZ4 解压后按 bpp 出 RGBA8/GREY8（10/13，本样本无 DXT）-> mip0 即够用；
   多页纹理先只取页0。
3. **动画**：TEXS.frameDur + SPRITESHEET 切帧；输出帧序列后 ffmpeg 合成；
   循环时长 = 各层动画时长公倍数（本样本 0.96 s），或用户指定时长。
4. **动作**：从 project.properties.action.value 选一个 action，按 visible 过滤层；
   非可见层不加载纹理（省内存，粉毛 7680x6480 太大）。
5. **音视频**：选中的 mp3 + ffmpeg mux；不要尝试合成全部 18 首。
6. **文本层**：第一版用 text.value 静态值 + 系统字体（近似），别执行 WE JS。
7. **特效**：waterwaves（P1）与 blur（P1）优先；Audio bars/change_3d 先跳过并记 warning。
8. **内存**：粉毛页0 解压 199 MB RGBA、动图 66 MB、3/4 各 50 MB —— Android 上应
   解码到 1080p（或按输出尺寸降采样）后再渲染，避免 4K 中间缓冲。

---

## 12. 待确认 / 下一步

- [x] LZ4 纹理的像素格式：已确认本包为 Raw RGBA8 / GREY8（按 bpp 判定），DXT 不适用。
- [ ] fmt_a(@18)/fmt_b(@22) 精确语义仍未定（样本相关性见 2.3）；blocks/unknown0 同。
- [ ] DXT 变体判定：设备上只有 1 个真实 pkg（其余 4 个 Steam 壁纸均为 mp4 视频包），暂时无法做第二样本对照。
- [ ] 多页图集帧序：粉毛页1 的 2 帧判定为第 7/8 帧（视觉连续），仍需渲染连播验证。
- [ ] 文本脚本语义：Clock/Date/Week/Seconds 用系统时间重算 vs 静态值，待产品决定。
- [ ] Simple_Audio_Bars：是否需要按 mp3 做 FFT；若需要，成本单列。
- [ ] PKGM 移动包 / ETC2：本阶段不做，保持拒绝并提示。
