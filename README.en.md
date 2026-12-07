[简体中文](README.md) | English

# Wusim — Vehicle Device Simulator

An open-source, cross-platform vehicle device simulator: connect to your platform over real protocols without real hardware, and do debugging, testing and load testing in one window.

Website: <https://wusim.xiaowuiot.com> · User guide: <https://wusim.xiaowuiot.com/guide-en.html>

> **In development.** The first release is not out yet. Watch this repository to be notified when it ships.

## What it will do

- **Message in, packet out**: pick a protocol and a message to get a form and a default packet; change any field and the header, escaping and checksum are recalculated live.
- **Paste to parse**: paste hex, the protocol is detected and decoded into a field tree with byte offsets; bad checksums and lengths are flagged, and the packet can be loaded back into the form, edited and resent.
- **Many devices at once**: debug a single device or generate thousands by rule, with auto-incrementing terminal numbers and plates and staggered logins.
- **Routes and scenarios**: driving along real roads, speeding, fatigue, emergency alarms, blind-area backfill after network loss, heartbeats, reconnects.
- **Auto-reply to platform commands**: parameters, photos, text, audio/video and attachment uploads are answered like a real terminal, or deliberately dropped, delayed or failed.
- **Traffic log**: every packet searchable, filterable, resendable and exportable.

## Protocols

| Protocol | Versions / notes |
|---|---|
| JT/T 808 | 2011 / 2013 / 2019 |
| Active safety | Jiangsu, Guangdong and other regional variants, with alarm attachment upload |
| JT/T 1078 | Audio/video signalling and H.264 streaming |
| GB/T 19056 | Driving recorder (over JT/T 808 pass-through) |
| GB/T 32960 | New energy vehicles |
| HJ 1239 | Heavy-duty diesel remote emissions monitoring |
| JT/T 809 | Planned (lower-platform simulation) |

Encoding and decoding are built on the open-source [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) library.

## Download

Once released, download from [Releases](https://github.com/xiaowu-iot/wusim/releases):

- Windows: installer, portable (zip, unzip and run)
- Linux: AppImage (portable), deb
- macOS: planned

The app checks for updates itself; the UI is available in Simplified Chinese and English.

## Run from source

You need JDK 21, Maven and Node.js 22. Install the protocol library [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) locally first (`mvn install`).

```bash
cd core && mvn package                 # core: core/wusim-core/target/wusim-core.jar
cd ../app && npm ci && npm run build   # UI: app/dist

# Start a simple JT/T 808 platform (accepts every registration), then the core, and open the UI in a browser
java -jar core/wusim-core/target/wusim-core.jar platform --port 7808
java -jar core/wusim-core/target/wusim-core.jar --web-dir app/dist --open-browser
```

Command-line bulk simulation without the UI: `java -jar wusim-core.jar sim --help`, see [core/wusim-engine](core/wusim-engine/README.md).

## License

[Apache License 2.0](LICENSE)

---

Made by 小物学长 (Xiaowu)
