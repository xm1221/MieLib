# MieLib Pattern Studio

本地 Hex Casting（咒法学）附属图案设计与代码自动填入工具（Python 标准库后端 + 浏览器六边形画板）。

完整说明与模板支持细节见仓库文档：[`docs/pattern-studio.md`](../../docs/pattern-studio.md)。

## 快速启动

```powershell
# 可选：复制模板（或直接启动后在页面“仓库管理”中点选文件夹添加）
copy tools\pattern-studio\.env.example tools\pattern-studio\.env

# 启动本地服务器（默认 127.0.0.1:8765 并自动打开浏览器）
python tools/pattern-studio/server.py
```

常用参数：`--port <n>`、`--no-browser`、`--env <path>`。

## 主要功能

- **画板与随机挑图案**：复用 MIT 协议的 [`PatternDrawing.js`](static/vendor/PatternDrawing.js)（来自 `hexcasting.cn`），对齐 Hex Casting `0.11.4` 的 `HexDir` / `HexAngle`，支持双向签名同步、旋转 `60°`、撤销与随机生成未占用图案。
- **已有图案库（查看与修改）**：矢量 SVG 网格浏览已扫描仓库的全部图案，支持搜索过滤及载入编辑器进行安全的就地修改。
- **仓库管理（`.env`）**：支持原生文件夹选择框、附近同级仓库一键加入及实时路径探测；本机路径仅写入被 `.gitignore` 忽略的 `.env`。
- **安全写入**：支持 `kt-make`、`java-helper`、`java-register` 与 `.json` / `.flatten.json5`、`ActionTags.kt`；写入前强制展示 Unified Diff 并核验文件 `SHA-256`。

## 运行测试

```powershell
python -m unittest discover -s tools/pattern-studio/tests -v
```
