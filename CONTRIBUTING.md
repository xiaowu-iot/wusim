# 参与贡献 / Contributing

简体中文 | [English](#english)

感谢你愿意改进 Wusim！

## 反馈问题

- 先搜一下 [Issues](https://github.com/xiaowu-iot/wusim/issues) 有没有人提过。
- 报 bug 请写：Wusim 版本（设置 → 关于）、系统、复现步骤、期望和实际结果；和报文有关的附上十六进制报文（可以在日志里点一条复制），以及数据目录 `logs/core.log` 里相关的几行。
- 需求请说清楚使用场景：对接的是什么平台、哪条消息、想测什么。

## 提交代码

1. Fork 后从 `main` 拉分支：`feature/简短说明` 或 `fix/简短说明`。
2. 本地构建和测试（见 README「从源码构建」）：
   - `cd core && mvn package`：Java 全部测试要过；
   - `cd app && npm run build`：类型检查和语言包键一致性检查要过。
3. 界面文字只写语言包的键：`app/src/locales/zh-CN.json` 和 `en.json` 都要加；协议字段的英文名在 `en.json` 的 `jt808.*` 下。
4. 新增消息表单放在 `core/wusim-schema`，并在 `Jt808FormsTest` 里保持「生成 → 解析 → 回填 → 再生成字节一致」。
5. 提交信息写清楚改了什么，一个 PR 只做一件事；PR 描述里说明怎么验证的。

## 代码风格

- Java 21，4 空格缩进，注释用中文说明「为什么」；不引入 Spring 之类的重框架（内核要启动快、包要小）。
- 前端 Vue 3 + TypeScript，`<script setup>`；样式沿用 `app/src/style.css` 的变量。

## 许可证

提交的代码按 [Apache License 2.0](LICENSE) 授权。

---

## English

Thanks for helping improve Wusim!

### Reporting issues

- Search existing [issues](https://github.com/xiaowu-iot/wusim/issues) first.
- For bugs, include the Wusim version (Settings → About), OS, steps to reproduce, expected and actual results; for packet problems, the hex (copy it from the log) and the relevant lines of `logs/core.log` in the data folder.
- For feature requests, describe the use case: which platform, which message, what you want to test.

### Pull requests

1. Fork and branch from `main`: `feature/short-name` or `fix/short-name`.
2. Build and test locally (see "Build from source" in the README):
   - `cd core && mvn package` — all Java tests must pass;
   - `cd app && npm run build` — type checks and the locale key check must pass.
3. UI text goes through locale keys only: add them to both `app/src/locales/zh-CN.json` and `en.json`; English protocol field names live under `jt808.*` in `en.json`.
4. New message forms go in `core/wusim-schema`, and `Jt808FormsTest` must still show build → parse → fill back → rebuild with identical bytes.
5. Write clear commit messages, keep one topic per PR, and say how you verified it.

### Style

- Java 21, 4-space indent; don't add heavy frameworks such as Spring (the core must start fast and stay small).
- Vue 3 + TypeScript with `<script setup>`; reuse the variables in `app/src/style.css`.

### License

Contributions are licensed under the [Apache License 2.0](LICENSE).
