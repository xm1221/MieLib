# Pattern Studio（本地图案设计与自动填入工具）

`tools/pattern-studio/` 是 MieLib 仓库自带的**本地开发辅助工具**（Python 标准库后端 + 浏览器六边形画板），用于简化 Hex Casting（咒法学）附属模组新增、浏览与修改图案时的繁琐手工流程。

- 仅用于本地开发辅助，**不会打包进任何 mod jar**，也不改动 Gradle 构建。
- 本机仓库列表默认保存在 **系统环境变量 `PATTERN_STUDIO_REPOS`**（Windows 下自动读写当前用户环境变量，仓库目录下不留任何本机文件）；如需单独文件也可使用 `PATTERN_STUDIO_ENV` 指向外部 `.env` 文件或 `--env` 参数，仓库内仅保留通用模板 [`tools/pattern-studio/.env.example`](../tools/pattern-studio/.env.example)。

---

## 核心能力

1. **六边形画板 + 双向签名换算**
   - 前端画板复用了 MIT 协议的 [`PatternDrawing.js`](../tools/pattern-studio/static/vendor/PatternDrawing.js)（来自 `hexcasting.cn`），并在坐标换算上严格对齐 Hex Casting `0.11.4` 的 `HexDir` / `HexAngle`。
   - 支持鼠标拖拽绘制、撤销、清空、顺时针旋转 `60°`，以及 **🎲 随机生成未占用图案**（按指定边数自动避开已有签名与同形）。
   - 支持画板与 `HexDir + anglesSignature` 文本输入实时双向同步。

2. **毫秒级冲突检测**
   - 后端按文件 `mtime` 缓存已扫描仓库；前端在绘制与输入时于本地内存 **0 ms** 即时比对。
   - 区分**签名完全冲突**（错误）、**重复走边 / 180° 折返**（错误）、以及**同形异笔顺**（普通法术警告，勾选「卓越法术」时升级为错误），点击冲突条目可在画板上叠加虚线轮廓对比。

3. **3 步极简新建 & 安全就地修改**
   - **新建图案**：画好图形 → 选目标仓库并填写 `动作 ID`、`Op 表达式` 与多语言名称/手册文本 → 预览 Unified Diff → 确认写入。
   - **已有图案库（`📚 已有图案库`）**：以矢量 SVG 缩略图浏览所有已扫描仓库的图案，支持按仓库过滤及按 ID / 中英文名 / 签名 / Op 搜索。点击 **「✎ 修改」** 会将图形、起始方向、Op 表达式、各语言文本与卓越法术状态全部载入编辑器（默认锁定所属仓库与 ID 防误改，冲突检查自动排除自身）。
   - 修改时仅按精确源码区间做就地替换（支持多行 `make(...)`、`ActionRegistryHelper.register(...)`、`register(...)`、`.json` / `.flatten.json5` 字符串值以及 `ActionTags.kt` 增删），写入前强制展示 Unified Diff 并核验文件 `SHA-256` 哈希。

4. **傻瓜式 `.env` 仓库管理（`📁 仓库管理`）**
   - 点击 **「📂 浏览选择文件夹...」** 调用系统原生文件夹选择框（独立子进程运行 `tkinter.filedialog`），选中仓库根目录后自动识别 `modid`、注册风格、语言格式与 `ActionTags.kt`。
   - 自动扫描已加仓库的同级目录，列出**附近未加入的咒法仓库**支持一键加入，也支持单条路径实时校验与一键移除（仅从 `.env` 移出，不删除硬盘文件）。

---

## 支持的附属模板

| 注册风格 | 典型结构 | 自动读写内容 |
|---|---|---|
| `kt-make` | `object XxxActions` 中 `val CONST = make("id", HexDir.X, "sig", Op)` | 注册行与可选 `import`、语言文件（`.json` / `.flatten.json5`）、活动的 `ActionTags.kt` `arrayOf(...)` |
| `java-helper` | `ActionRegistryHelper.register(registerer, "id", "sig", HexDir.X, op)` | 注册行与可选 `import`、语言文件；卓越法术标签输出可复制片段 |
| `java-register` | `init()` 内 `register("id", "sig", HexDir.X, op)` | 注册行与可选 `import`、语言文件（空 `init()` 也可插入）；卓越法术标签输出可复制片段 |

> 注：如果 `ActionTags.kt` 中的 `arrayOf(...)` 被整段注释或大括号结构异常，或者 `.flatten.json5` 中缺少目标 `page` 嵌套块，工具不会强行破坏文件，而是降级生成可复制的代码片段。

---

## 快速启动

要求：Python 3.10+（零第三方依赖）。

1. 直接启动本地服务器（仅允许绑定 `127.0.0.1` / `localhost`，默认端口 `8765` 并自动打开浏览器）：

```powershell
python tools/pattern-studio/server.py
```

2. 首次使用在页面 **「📁 仓库管理」** 中通过 **「浏览选择文件夹...」** 添加附属仓库，工具会自动写入当前用户环境变量 `PATTERN_STUDIO_REPOS`（也可以手动提前设置该环境变量，用 `;` 分隔多个仓库路径，或通过 `--env <path>` / `PATTERN_STUDIO_ENV` 指定独立的 `.env` 文件）。

常用参数：
- `--port 8765`：指定端口（设为 `0` 可随机分配空闲端口）
- `--no-browser`：启动时不自动打开浏览器
- `--env <path>`：指定自定义 `.env` 路径

---

## 运行测试

```powershell
python -m unittest discover -s tools/pattern-studio/tests -v
```
