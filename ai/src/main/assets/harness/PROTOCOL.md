# SGline session 协议

每本笔记用一个 `Session(context, dir)`。首次打开先调用 `event("restart")`，按顺序调度返回的 effects。在后台串行调用 `event`。有课程覆盖时，构造器的第三个参数传该课程的 `harness/` 目录。应用应过滤背面内容和已过期的场景。Session 也会拒绝显式标记 `side: "back"`、`face: "back"` 或 `back: true` 的事件及页面输入。

## 一轮手问

```text
ink     {"strokes":1,"lines":["L17"],"context":{"page":2,"pinned":"题目一","lines":[{"id":"L17","box":{"left":30,"top":40,"right":120,"bottom":60}}],"objects":[]}}
ask     {"verb":"check","target":"L17","context":{"page":2,"imageRef":"assets/page-2.png","image":"data:image/png;base64,…"},"crop":"data:image/png;base64,…"}
→ model {"id":1,"page":2,"generation":0,"messages":[…],"tools":[…]}
call    {"req":1,"id":"call_0","name":"mark","arguments":{"target":"L17","style":"circle"}}
→ apply {"req":1,"id":"call_0","page":2,"name":"mark","arguments":{"target":"L17","style":"circle"}}
result  {"req":1,"id":"call_0","ok":true}
end     {"req":1,"tokens":123,"cachedTokens":80}
```

事件类型是 `event` 的第一个参数，JSON 是第二个参数。模型请求和取消 effect 用 `id`。模型或应用回执用 `req` 指向请求，用字符串 `id` 指向工具调用。`call.arguments` 接受 JSON 对象或原始 JSON 字符串。坏参数和未知工具会形成失败回执，其他工具调用继续处理。模型请求的 `messages` 和 `tools` 可以直接用作对应 JSON 字段。文字和局部图在同一条用户消息内。

- `result` 在一项操作实际落纸后返回 `ok:true`。目标消失、写入失败或不合规时返回 `ok:false,error:"…"`。每个 apply 都要回执。应用负责页面校验及存储幂等，单个操作键由 `(req,id)` 组成。脚本产生的 apply 都带相同的 `batch`（原脚本调用 ID），应用应把 `(req,batch)` 作为原子落纸键。重开只重发未确认的操作，`batch` 保持不变。
- `script`、`query` 与 `apply` 共用 `req,id,page,name,arguments`。`Session.runScript(effect, frontPage)` 返回扁平 `result`，由调用方交回 `event("result", result)`。得到一批 apply 后，先校验全批并准备一条纸面 `Edit`，一次持久化之后再逐项确认。整批校验失败应逐项报告失败。恢复只有原批次的未确认子集时，可查已有的持久批次或 `qa.calls` 中记录的操作 ID 并直接补确认。查询成功默认继续，可用 `more:false` 停止。脚本返回值会继续，只有落纸操作时收尾。脚本异常会丢弃本次操作并最多重试一次。
- 流正常结束调用 `end`。网络失败或截断调用 `error`，数据为 `{"req":1,"error":"…"}`。正常结束及断流都会等待已发出的落纸操作回执。新手问会取消旧流，保留已落纸部分，再发送新请求。`cancel` 由应用显式取消当前请求。
- 默认被动。`configure(auto, every, talk)` 持久化主动开关、触发笔数和话语模式。`every` 范围为 20 到 200，`talk` 为 `quiet`、`normal` 或 `always`。设置立即供后续事件使用。如需立即为已积累的笔迹调度计时，使用 `event("config", …)` 并处理它返回的 effects。`ink.strokes` 表示计入触发阈值的笔数。收到 `timer{id,ms}` 后，调度 `event("timer", {"id":id,"crop":…})`。主动与手问分别最多两轮与六轮。
- `ask` 和 `ink` 接收正面页面的 `context` JSON，可直接传 `Sheets.capture` 返回的 `snapshot`。`context.page` 为 1 起页码，`pinned` 为钉题，`lines` 和 `objects` 含各编号的 `box`、分组或子式。`imageRef` 是可选的笔记相对文件引用，`image` 可附整页 data URI。文件引用作为元数据入日志。应用准备好图像后可传 `image` 或顶层局部 `crop`。顶层 `page` 和 `snapshot` 仍可使用。
- 同页 context 按顶层字段更新，传空数组可清除编号表，传 `imageRef:null` 可清除文件引用。当前 context 随下一条用户消息追加，已发送消息保持原样。跨页时保留钉题，编号框表和图像随新页面更新。完整页图在进入新页、第一次收到图像或压缩时追加。`erase.lines` 与 `ink.touch` 会进入下一条新增用户消息。

## 日志与热切换

`session.jsonl` 每条记录写入事件、状态与元数据的变更、当时已提交的消息。每 200 条和切换配置或 reducer 后更新 `session.snapshot.json`。重开以快照和其后的记录恢复，旧外部 effects 不会在日志读取阶段执行。显式 `restart` 会重发待确认的 apply，并在轮数上限内继续未完成的请求。

替换次序为课程 `harness.js`、全局 `filesDir/harness/harness.js`、内置文件。替换文件是一个接收 `{state,event,config,tools}`、返回 `{state,effects}` 的函数表达式。可从内置文件修改策略并保持状态字段及效果协议兼容。配置读取同目录 `config.json`，应用显式设置可覆盖文件值。语法、运行或协议错误会回退到内置版本，有问题的内容改过后才重试。模型工具定义和系统提示随笔记保存，已提交的消息按原序追加。超过 60,000 token 后在一轮收尾时可开新 `generation`。旧段保留在事件日志内。
