[简体中文](README.md) | English

# wusim-engine: Terminal Simulator

Connect to the platform over the real protocols without any hardware: a fleet of vehicles drives back and forth along real roads in Shenzhen, registers, authenticates and reports positions over JT/T 808, answers the commands the platform sends, generates active safety alarms and uploads attachments, pushes H.264 video over 1078, and can also simulate GB/T 32960 new energy vehicles. You can see the effect of every platform feature.

It is a command-line tool with no Spring dependency, depending only on the protocol library (iot-protocols). All vehicles share one Netty thread group and each vehicle gets one virtual thread, so the number of platform threads depends only on the number of IO threads, not on the number of vehicles. It can be used directly for load testing (measured locally with 3000 vehicles reporting every 5 seconds, with the simulator and the protocol library's server in the same process: all online, 600 position reports per second, 49 platform threads in total, about 100 MB of heap).

## Build and Run

```bash
cd core && mvn -B package          # output: wusim-core/target/wusim-core.jar
java -jar wusim-core.jar sim --help

# 20 vehicles connecting to the local platform (default options)
java -jar wusim-core.jar sim

# All three protocol versions mixed, plus 3 GB/T 32960 new energy vehicles
java -jar wusim-core.jar sim --server 192.168.1.10:7808 --count 50 --version mixed --gb-count 3

# Load test: 5000 vehicles, one point every 5 seconds, summary lines only, exit automatically after 30 minutes
java -jar wusim-core.jar sim --count 5000 --interval 5s --no-faults --quiet --ramp 500 --duration 30m
```

Requires JDK 21. On the platform side, either enable automatic terminal registration or create the records by terminal ID in advance (terminal IDs start at `13800000001` and increase by 1; plates start at `粤BA0001`).

## Options

| Option | Default | Description |
|---|---|---|
| `-s, --server host:port` | `127.0.0.1:7808` | 808 access address |
| `-n, --count N` | `20` | Number of 808 vehicles; 0 means run 32960 only |
| `--start-phone number` | `13800000001` | Starting terminal ID; later vehicles increase by 1. At most 12 digits for versions 2011 / 2013 |
| `-v, --version` | `2019` | `2011` / `2013` / `2019` / `mixed` (rotates through 2019, 2013, 2011 by vehicle number) |
| `--plate-prefix` | `粤B` | Plate prefix |
| `-i, --interval duration` | `10s` | Position report interval while driving; when the engine is off, it follows parameter 0x0027 (3 times by default) |
| `--heartbeat duration` | `30s` | Heartbeat interval (no heartbeat is sent if another message was sent within this period) |
| `-f, --fault scenario=vehicle numbers` | auto-assigned | Enable a fault scenario; can be given multiple times, see below |
| `--no-faults` | | No vehicle runs a fault scenario |
| `--no-safety` | | Do not generate active safety alarms |
| `--safety-interval duration` | `20m` | Average interval between active safety alarms per vehicle, counted in driving time (exponential distribution; generated only at speeds of 10 km/h or more), about two or three per vehicle per driving hour |
| `--no-video` | | Do not respond to 1078 commands (0x9101 / 0x9201 reply "not supported") |
| `--gb-count N` | `0` | Number of GB/T 32960 new energy vehicles |
| `--gb-server host:port` | `127.0.0.1:7814` | 32960 access address |
| `--gb-interval duration` | `10s` | 32960 real-time data report interval |
| `-d, --data-dir directory` | `./simulator-data` | Data directory: authentication codes are stored in `auth-codes.properties`, and each vehicle's position, direction, mileage and fuel / SOC in `vehicle-state.properties` |
| `--routes file` | built-in Shenzhen routes | Your own route file; see "Routes" below for the format |
| `-l, --log` | `info` | `quiet` (warnings and summary lines only) / `info` / `debug` (every message sent and received) |
| `--quiet` / `--verbose` | | Same as `--log quiet` / `--log debug` |
| `--ramp N` | `200` | Maximum number of new connections per second, so thousands of vehicles come online staggered without overwhelming the platform |
| `--duration duration` | run forever | Exit automatically when the time is up (load tests, CI) |
| `--stats-interval duration` | `10s` | Interval between summary lines |
| `--io-threads N` | CPU cores × 2 | Number of Netty IO threads |

Durations can be written as `10` (seconds), `500ms`, `30s`, `5m` or `1h`.

The console prints one summary line every 10 seconds (the output is in Chinese):

```
14:20:10 [汇总] 在线 20/20 | 发送 1534 条（52 条/秒） | 位置 1200 | 收到指令 3 | 视频 1 路 | 主动安全 4 次 / 附件 6
```

That is: online 20/20, 1534 messages sent (52 per second), 1200 positions, 3 commands received, 1 video stream, 4 active safety alarms / 6 attachments.

## Terminal Behavior

**Connection and authentication.** Each vehicle is a state machine: connect → register (when there is no local authentication code) → authenticate → online. The authentication code obtained at registration is saved in the data directory and used directly next time; if authentication fails (the platform cleared the record), the local code is discarded and the vehicle registers again on the same connection. After a disconnect it reconnects with exponential backoff of 1, 2, 4, ... 60 seconds plus random jitter. Version 2019 authentication carries the IMEI and software version, and after coming online the vehicle first sends 0x0004 to query the server time.

**Driving.** Vehicles travel back and forth between the two ends of 34 built-in Shenzhen routes (between ports, logistics parks, border crossings, the airport, railway stations, industrial parks and district centers, about 580 km in total, covering expressways, urban expressways, arterials and streets; see "Routes" below). Vehicle n uses route n, wrapping around when there are more vehicles. Positions are interpolated by distance along the road polyline, so vehicles never cut through buildings or fly over parks, and never teleport; the heading is the direction of the current road segment. Speeds behave like a real vehicle:

- Every segment has a speed limit (expressway 100, urban expressway 80, arterial 60, secondary road 50, street 30 km/h); each driver normally drives at 82% ~ 92% of the limit, with the speed drifting slowly around the target;
- Launch acceleration 1.2 ~ 1.8 m/s² (different per vehicle, decreasing with speed), planned braking 2 m/s², hardest braking 3.5 m/s²; the model looks one braking distance ahead and slows down early for curves, lower speed limits, red lights and the route end, taking a 90° junction turn at about 20 km/h;
- On urban roads there is a red light every 400 ~ 1800 m with a 15 ~ 75 second wait (none on expressways); on average one traffic jam per 40 minutes of driving, stop-and-go for 2 ~ 8 minutes; on average one overspeed episode per hour of driving, 10% ~ 25% over the limit for 20 ~ 60 seconds;
- At the route end the vehicle idles, then switches the engine off (ACC off) to load/unload for 3 ~ 10 minutes (20% of the time 10 ~ 20 minutes, 10% 20 ~ 40 minutes), warms up and drives back; on urban roads it occasionally makes a short stop of a few minutes; after more than one and a half hours of continuous driving it rests at least 20 minutes at the next route end, so normal vehicles never trigger fatigue driving.

Mileage 0x01 is exactly the sum of the distance actually travelled step by step, starting at a random 10,000 ~ 200,000 km for a new vehicle; fuel consumption is 9 ~ 14 L/100 km plus idling, and the tank is filled up when it is below a quarter at an engine-off stop. Position, direction, mileage and fuel are written to `vehicle-state.properties` in the data directory every 10 seconds, so **after a restart each vehicle continues from where it stopped and its mileage keeps growing**; tracks and mileage statistics on the platform do not jump back to the start because of a restart (delete the file to start again from random positions).

**Position report 0x0200.** Status bits: ACC, fix, door lock, GPS + BeiDou. Additional information: mileage 0x01, fuel 0x02, recorder speed 0x03 (from the speed sensor, -2% ~ +3% off the GPS speed, still present when satellites are lost), signal strength 0x30, satellite count 0x31 (different per vehicle, varying over time). The terminal evaluates alarm flags from its own parameters: overspeed (0x0055 speed limit, 100 km/h by default, 0x0056 duration, with 0x11), overspeed warning, fatigue driving and warning (0x0057 / 0x005C), emergency alarm (cleared after the platform confirms with 0x8203), and area enter/exit (bit20, with 0x12). With the default options a normal vehicle only briefly raises overspeed / overspeed warning when it occasionally drives too fast on an expressway; out of 30 vehicles usually no more than one or two are alarming at the same moment.

**Replying to platform commands.**

| Command | Simulator behavior |
|---|---|
| 0x8001 | Record the result |
| 0x8201 Position query | 0x0201 current position |
| 0x8202 Temporary tracking | Report at the new interval during the validity period; interval 0 stops it |
| 0x8203 Manual alarm confirmation | Clear the latched alarm and immediately report a position |
| 0x8300 Text | Print "语音播报：..." (voice announcement) on the console and send a general reply |
| 0x8103 / 0x8104 / 0x8106 | Parameters really take effect (heartbeat, report interval, speed limit, fatigue threshold, ...); queries return current values and mileage updates live |
| 0x8107 | 0x0107 terminal attributes (manufacturer, model, ICCID, firmware version) |
| 0x8105 | Reset, power off, close communication: reply, then disconnect and reconnect; other commands are only recorded |
| 0x8108 Upgrade | Reply 0x0001 for each packet; after all are received, reply 0x0108 upgrade success after 3 seconds, and the firmware version changes accordingly |
| 0x8500 Door | 0x0500 with position; status bit12 reflects the door lock |
| 0x8600 ~ 0x8607 | Circular, rectangular and polygon areas and routes are stored in the terminal, which evaluates enter/exit and raises alarms itself |
| 0x8608 | 0x0608 returns the areas stored in the terminal |
| 0x8801 Photo | 0x0805 replies with the multimedia ID → 0x0800 event → 0x0801 uploads in packets a JPEG carrying plate, channel, time and speed; 0x8800 / 0x8003 retransmission is supported |
| 0x8802 | Reply with an empty list (the terminal stores no multimedia) |
| 0x9003 | 0x1003 audio/video attributes |
| 0x9101 / 0x9102 | Push live audio/video / close, pause, resume, switch stream, close intercom; see below |
| 0x9205 | 0x1205 recording list (continuous recording from 07:00, one segment every 15 minutes, 4 channels) |
| 0x9201 / 0x9202 | Playback stream / pause, speed change, rewind, seek, stop |
| 0x9208 | Upload active safety attachments, see below |
| Other 0x8xxx | 0x0001 with result 3 (not supported) |

**1078 audio and video.** After receiving 0x9101, the simulator opens a separate connection to the address in the command and pushes a stream: 480×270, 10 frames per second, a keyframe every 4 seconds, with the plate, channel, Beijing time and speed drawn on the picture, and lane lines of the road camera flowing with the vehicle speed. H.264 is produced by a pure-Java encoder (using only I_PCM and P_Skip macroblocks; the stream conforms to Baseline and decodes in browsers and ffmpeg). Audio is G.711A (HiSilicon header). Data types: 0 audio and video, 1 video, 2 two-way intercom (the platform's audio is echoed back after 0.6 seconds), 3 monitoring, 4 broadcast. The picture time of a playback stream advances from the recording start time and stops automatically at the end time. All streams stop when the 808 connection drops. Rendering and encoding run in each stream's own virtual thread and do not occupy IO threads.

**Active safety (Jiangsu standard).** While driving, ADAS (forward collision, lane departure, short following distance, pedestrian collision, frequent lane change) or DSM (fatigue, phone call, smoking, distraction, driver abnormality) alarms are generated randomly at the average interval (counting driving time only: none while parked, and no catch-up alarm right after pulling away). The type follows the driving situation: lane departure only above 55 km/h, pedestrian collision only below 50 km/h, and fatigue becomes more likely the longer the continuous driving time. Alarms are attached to additional information 0x64 / 0x65 of 0x0200 with an alarm ID and an attachment count of 3. After receiving 0x9208, the simulator finds the alarm by its ID, draws three pictures (before, during and after the alarm), connects to the attachment server and uploads them as 0x1210 → 0x1211 → file data frames → 0x1212; when the attachment server replies 0x9212 asking for retransmission, only the missing segments are resent. About one in ten uploads deliberately omits one data frame to exercise the retransmission flow.

**GB/T 32960.** Each new energy vehicle (VIN starting at `LVHSM000000000001`) logs in with 0x01 → sends real-time data 0x02 at every report interval (vehicle, drive motor, position, extremes, alarms, cell voltages, temperatures) and a heartbeat 0x07 at the `--heartbeat` interval → logs out with 0x04 on stop. While driving, SOC falls with mileage (0.25% per km); at an engine-off stop with SOC below 40% the vehicle DC fast-charges (1% per minute, about -97 A) up to 90% and does not leave before it is done; an SOC below 20% raises a level-1 "low SOC" alarm. Mileage and SOC are kept in the vehicle state file like the 808 vehicles and continue after a restart.

## Fault Scenarios

When no `--fault` is given, scenarios are assigned automatically: vehicle 1 is normal, and from vehicle 2 on each vehicle gets one scenario in the order of the table below, so you can look at them one by one on the platform. If `--fault` is given, only what you write is used, for example `--fault backfill=2,5-7 --fault overspeed=all`; one vehicle can have several scenarios stacked.

The timing balances "easy to see" against "looks real": each scenario shows up once within a few minutes after going online, and later occurrences are spaced out; all alarms clear by themselves, so a vehicle with a scenario does not stay in alarm forever.

| Name | Scenario | Default timing |
|---|---|---|
| `backfill` | Backfill: after being online for a while, the network drops and positions are stored in the terminal; once restored they are sent in batches of 1000 bytes with 0x0704 (type 1, blind-spot backfill) | Online 10 minutes, offline 1 minute |
| `auth-fail` | Authentication failure: authenticates with a wrong code, and after being rejected retries after a while | Retry after 30 seconds |
| `invalid-fix` | Invalid fix: loses satellites at the end of each cycle, the status bit shows "not located", and longitude/latitude alternate between the last valid value and 0,0 | Lost for 60 seconds every 10 minutes |
| `clock-skew` | Clock skew: report time is in UTC, 8 hours behind Beijing time | Always |
| `bad-frame` | Bad frame: a 0x0200 is assembled correctly and then sent with a wrong checksum | 1 frame every 10 minutes |
| `drift` | Position drift: one point jumps 1 to 3 km away and the next comes back | Every 10 minutes |
| `overspeed` | Overspeed: while driving, speeds up to 8 ~ 20 km/h above the terminal speed limit (ignoring road limits and red lights, still slowing down for curves), sets the overspeed alarm flag after 10 seconds and clears it after slowing down | Speeds up for 60 seconds every 10 minutes |
| `fatigue` | Fatigue driving: never stops; when continuous driving exceeds the threshold, bit2 is set, and the warning bit14 is set 1 minute earlier; 3 minutes after the alarm the driver pulls over and rests with the engine off, after which continuous driving resets and the alarm clears | Threshold shortened to 5 minutes, minimum rest shortened to 3 minutes (parameters 0x0057 / 0x0059 can be queried) |
| `emergency` | Emergency alarm: the alarm button is pressed, and bit0 stays set until the platform confirms with 0x8203; if nobody confirms, the driver resets the button after 3 minutes | Every 30 minutes |
| `offline` | Offline and never reconnects: goes online, runs for a while, disconnects and never connects again | 2 minutes after going online |

## Routes

The built-in routes are in `src/main/resources/routes/shenzhen.routes` (about 22 KB), generated by `tools/generate-routes.mjs` from the start and end points in `tools/shenzhen.trips` using driving routes computed by [OSRM](https://project-osrm.org/): the geometry follows real OpenStreetMap roads and is simplified with a 2.5 m tolerance; each segment's speed limit is bucketed from OSRM's estimated travel speed (≥ 82 km/h is an expressway at 100, ≥ 72 an urban expressway at 80, ≥ 52 an arterial at 60, ≥ 33 a secondary road at 50, everything else a street at 30), and speed-limit runs shorter than 300 m are merged into a neighbor. The tool only needs to run when adding routes or switching cities; the simulator itself is fully offline. All coordinates are WGS-84 (what a terminal's GNSS module outputs; the platform converts to GCJ-02 itself when drawing on AMap). Road data © OpenStreetMap contributors (ODbL).

```bash
cd core/wusim-engine
node tools/generate-routes.mjs                                  # regenerate the built-in Shenzhen routes (Node 18+, no dependencies)
node tools/generate-routes.mjs my-city.trips my-city.routes     # another city: write your own trips file, then run with --routes my-city.routes
OSRM_URL=http://127.0.0.1:5000 node tools/generate-routes.mjs   # use your own OSRM (the default is the public demo server; requests are 1.5 seconds apart, do not use it for bulk jobs)
```

A trips file has one trip per line: `name | start lat,lng | [via lat,lng | ...] end lat,lng`; rough coordinates are enough, OSRM snaps them to the nearest road. Each route in the generated file takes three lines:

```
route 盐田港—平湖物流园
limits 0:30 5:50 9:30 27:60 44:100 ...        # from which point on, which speed limit in km/h; 60 if omitted
polyline <polyline6-encoded points>            # points can also be written one "lat,lng" per line
```

## Code Structure

| Package | Contents |
|---|---|
| `simulator` | Entry point `SimulatorApplication`, main class `Simulator` (shared thread group, vehicle creation, summary, graceful shutdown) |
| `config` | Command-line parsing `OptionParser`, options `SimulatorOptions` |
| `fault` | Fault scenarios, assignment, timing |
| `motion` | Road polylines (speed limits, curve speeds), route book, geo calculation, kinematic model `VehicleMotion`, vehicle state file |
| `jt808` | Terminal state machine `Terminal`, command replies `CommandHandler`, link, parameters, alarms, geofences, blind-spot backfill, authentication code storage |
| `safety` | Active safety alarm generation, attachment upload |
| `media` | H.264 encoder, picture rendering, photo capture, streaming, recording list |
| `gb32960` | 32960 vehicle and battery model |
| `stats` | Counters and summary line |
| `support` | Beijing time, key-value files in the data directory (flushed in batches) |

Threading model: Netty threads only put received messages into each vehicle's inbox; all state of a vehicle is read and written only in its own virtual thread, so no locks are needed. Waiting for connections and replies uses `CompletableFuture` / `BlockingQueue` rather than Netty's `await` (on JDK 21, waiting inside `synchronized` pins the carrier thread of a virtual thread).
