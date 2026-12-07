简体中文 | [English](README.en.md)

# Wusim 车辆设备模拟器

开源、跨平台的车辆设备模拟器：不用真机，用真实协议连平台，调试、测试、压测都在一个窗口里。

官网：<https://wusim.xiaowuiot.com>　使用文档：<https://wusim.xiaowuiot.com/guide.html>

> **开发中**，首个版本还没有发布。可以 Watch 本仓库，发布时会收到通知。

## 打算做成什么样

- **选消息就出报文**：选一个协议、一种消息，自动生成表单和默认报文；改任何参数，消息头、转义、校验码实时重算。
- **粘贴报文就能解析**：粘贴十六进制，自动识别协议，拆成带字节位置的字段树，校验错、长度不对直接标出来，能回填表单改完再发。
- **多设备与批量**：单台调试，也能按规则一次生成上千台，终端号、车牌自动递增，错开上线。
- **轨迹与场景**：沿真实道路行驶、超速、疲劳、紧急报警、断网盲区补传、心跳、断线重连。
- **平台指令自动应答**：参数、拍照、文本、音视频、附件上传像真终端一样应答，也能故意不回、延迟、回失败。
- **收发日志**：每条报文可查、可筛选、可重发、可导出。

## 协议

| 协议 | 版本 / 说明 |
|---|---|
| JT/T 808 | 2011 / 2013 / 2019 |
| 主动安全 | 苏标、粤标等地方标准，含报警附件上传 |
| JT/T 1078 | 音视频信令和 H.264 推流 |
| GB/T 19056 | 行驶记录仪（经 808 透传） |
| GB/T 32960 | 新能源车 |
| HJ 1239 | 重型柴油车远程排放监控 |
| JT/T 809 | 规划中（下级平台模拟） |

编解码基于开源协议库 [iot-protocols](https://github.com/xiaowu-iot/iot-protocols)。

## 下载

发布后在 [Releases](https://github.com/xiaowu-iot/wusim/releases) 下载：

- Windows：安装版、免安装版（zip，解压即用）
- Linux：AppImage（免安装）、deb
- macOS：规划中

软件内自动检查更新，界面支持简体中文和英文。

## 从源码运行

需要 JDK 21、Maven、Node.js 22。协议库 [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) 先 `mvn install` 到本地。

```bash
cd core && mvn package                 # 内核：core/wusim-core/target/wusim-core.jar
cd ../app && npm ci && npm run build   # 界面：app/dist

# 起一个简易 808 平台（终端注册即通过），再起内核，用浏览器打开界面
java -jar core/wusim-core/target/wusim-core.jar platform --port 7808
java -jar core/wusim-core/target/wusim-core.jar --web-dir app/dist --open-browser
```

命令行批量模拟（不用界面）：`java -jar wusim-core.jar sim --help`，见 [core/wusim-engine](core/wusim-engine/README.md)。

## 许可证

[Apache License 2.0](LICENSE)

---

小物学长出品
