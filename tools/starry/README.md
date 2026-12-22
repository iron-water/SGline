# tools/starry

C-starry 的 Node 侧工具。核心与协议在 `ai/src/main/assets/starry/`（`starry.js` · `PROTOCOL.md` · `samples/`）。

```powershell
# 全量回归（39 条，无第三方依赖）
node tools/starry/test.js

# 回放内置 calc 样本：摘要 + 拒收代码 + 节点表 + 别名
node tools/starry/replay.js

# 倒着查定理 / 看给 AI 的背景
node tools/starry/replay.js --ways 可逐项积分 --known 每项连续,闭区间
node tools/starry/replay.js --remember p-int

# 换自己的日志回放；--check 只做「整批检查」（样本含故意写坏的 op，会返回非 0）
node tools/starry/replay.js --ops my.ops.json --raw my.raw.json
node tools/starry/replay.js --ops clean.ops.json --raw my.raw.json --check
```

样本 `samples/calc.*` 描述两台装置（`pad` / `pc`）离线各写各的、合并后重建：
改错名字被钉住（`rename-pinned`）、使用者 `apart` 挡 AI 合并（`merge-apart`）、
同名不同规则的命题不许合（`merge-rule`）、背面出处被拒（`src-back`）、
说法被推翻留痕（`void → replacedBy`）、拆开后旧编号仍指得到新的（`alias` / `splits`）、
三种坏操作各自带 `code` + `hint` 被拒而其余照算。
