package io.github.xiaowuiot.wusim.core.device;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.wusim.core.traffic.Traffic;
import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.github.xiaowuiot.wusim.engine.Fleet;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import io.github.xiaowuiot.wusim.engine.gb28181.GbConfig;
import io.github.xiaowuiot.wusim.engine.gb28181.GbFault;
import io.github.xiaowuiot.wusim.engine.jt808.Terminal;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 设备管理：设备档案（持久化）+ 运行状态（内存）+ 引擎里的 {@link Fleet}。
 * <p>
 * 状态：idle 没上线 → connecting → registering → authenticating → online；
 * 连不上、握手失败、掉线是 offline（带原因，引擎会自动重连）；下线后回到 idle。
 */
public final class DeviceService implements Traffic.Sink, AutoCloseable {

    /** 一台设备的运行状态 */
    static final class Runtime {
        String status = "idle";
        String detail;
        long since = System.currentTimeMillis();
        long onlineSince;
        long up;
        long down;
        String lastMsgId;
        String lastMsgName;
        long lastAt;
        /** 最近的握手过程（状态变化），最多 30 条 */
        final Deque<Map<String, Object>> events = new ArrayDeque<>();
    }

    private static final Pattern PLATE_NUMBER = Pattern.compile("\\{(\\d+)}");
    private static final int MAX_DEVICES = 10_000;
    private static final int MAX_EVENTS = 30;

    private final DeviceStore store;
    private final DeviceStore.Data data;
    private final Map<String, DeviceStore.Device> devices = new LinkedHashMap<>();
    private final Map<String, Runtime> runtime = new LinkedHashMap<>();
    private final Fleet fleet;
    private final Consumer<Map<String, ?>> push;
    private final Object lock = new Object();
    /** 国标设备推本地视频文件用的 ffmpeg，null 用 PATH 里的 */
    private volatile String ffmpeg;

    // 每秒速率
    private long rateWindowStart = System.currentTimeMillis();
    private long upInWindow;
    private long downInWindow;
    private double upRate;
    private double downRate;

    public DeviceService(DeviceStore store, Fleet fleet, Consumer<Map<String, ?>> push) {
        this.store = store;
        this.data = store.load();
        this.fleet = fleet;
        this.push = push;
        for (DeviceStore.Device d : data.devices) {
            devices.put(d.phone, d);
            runtime.put(d.phone, new Runtime());
        }
    }

    // ================================================================ 查询

    public Map<String, Object> list() {
        synchronized (lock) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("connection", data.connection);
            List<Map<String, Object>> list = new ArrayList<>();
            for (DeviceStore.Device d : devices.values()) {
                list.add(view(d));
            }
            m.put("devices", list);
            m.put("stats", stats());
            return m;
        }
    }

    public Map<String, Object> detail(String phone) {
        synchronized (lock) {
            DeviceStore.Device d = require(phone);
            Map<String, Object> m = view(d);
            Runtime r = runtime.get(phone);
            m.put("events", new ArrayList<>(r.events));
            m.put("authCode", fleet.authCode(phone));
            fleet.terminal(phone).ifPresent(t -> {
                TerminalInfo.put(m, t);
            });
            fleet.ev(phone).ifPresent(ev -> {
                MotionSnapshot s = ev.motionSnapshot();
                Map<String, Object> pos = new LinkedHashMap<>();
                pos.put("lat", s.position().lat());
                pos.put("lng", s.position().lng());
                pos.put("speed", s.speedKmh());
                pos.put("route", s.routeName());
                m.put("position", pos);
                m.put("soc", Math.round(ev.soc() * 10) / 10.0);
            });
            fleet.gb(phone).ifPresent(gb -> {
                MotionSnapshot s = gb.motionSnapshot();
                Map<String, Object> pos = new LinkedHashMap<>();
                pos.put("lat", s.position().lat());
                pos.put("lng", s.position().lng());
                pos.put("speed", s.speedKmh());
                pos.put("route", s.routeName());
                m.put("position", pos);
                m.put("gbRuntime", gb.view());
            });
            return m;
        }
    }

    /** 当前设备的变量：报文工作台里 ${phone}、${authCode} 这类 */
    public Map<String, String> variables(String phone) {
        Map<String, String> v = new LinkedHashMap<>();
        synchronized (lock) {
            DeviceStore.Device d = devices.get(phone);
            if (d != null) {
                v.put("phone", d.phone);
                v.put("plate", d.plate);
                if (d.gb != null) {
                    v.put("deviceId", d.phone);
                    v.put("platformId", d.gb.platformId);
                    v.put("domain", d.gb.domain);
                    v.put("channelId", d.gb.channels.isEmpty() ? "" : d.gb.channels.get(0).id);
                    fleet.gb(phone).ifPresent(g -> v.putAll(g.variables()));
                    return v;
                }
                String code = fleet.authCode(phone);
                v.put("authCode", code == null ? "" : code);
                fleet.terminal(phone).ifPresent(t -> {
                    v.put("imei", t.profile().imei());
                    v.put("terminalId", t.profile().terminalId());
                    MotionSnapshot s = t.motionSnapshot();
                    if (s != null) {
                        v.put("lat", String.format(java.util.Locale.ROOT, "%.6f", s.position().lat()));
                        v.put("lng", String.format(java.util.Locale.ROOT, "%.6f", s.position().lng()));
                        v.put("speed", String.format(java.util.Locale.ROOT, "%.1f", s.speedKmh()));
                        v.put("direction", String.valueOf(s.heading()));
                        v.put("mileage", String.format(java.util.Locale.ROOT, "%.1f", s.mileageKm()));
                    }
                });
            }
        }
        return v;
    }

    public Map<String, Object> stats() {
        synchronized (lock) {
            int online = 0;
            for (Runtime r : runtime.values()) {
                if ("online".equals(r.status)) {
                    online++;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("total", devices.size());
            m.put("online", online);
            m.put("upRate", Math.round(upRate * 10) / 10.0);
            m.put("downRate", Math.round(downRate * 10) / 10.0);
            return m;
        }
    }

    public boolean exists(String phone) {
        synchronized (lock) {
            return devices.containsKey(phone);
        }
    }

    // ================================================================ 增删改

    public Map<String, Object> create(JsonNode req) {
        synchronized (lock) {
            DeviceStore.Device d = fromRequest(req, null);
            if (devices.containsKey(d.phone)) {
                throw new IllegalArgumentException("终端号 " + d.phone + " 已经有了");
            }
            checkCapacity(1);
            add(d);
            store.save(snapshot());
            if (req.path("online").asBoolean(false)) {
                online(List.of(d.phone), 0);
            }
            pushDevices(List.of(d.phone));
            return view(d);
        }
    }

    /**
     * 批量生成：终端号从 startPhone 起依次加 1（保留前导 0），车牌按规则里的 {0001} 递增，版本按列表轮流
     */
    public Map<String, Object> batch(JsonNode req) {
        synchronized (lock) {
            int count = req.path("count").asInt(0);
            if (count <= 0 || count > MAX_DEVICES) {
                throw new IllegalArgumentException("数量要在 1 ~ " + MAX_DEVICES + " 之间");
            }
            checkCapacity(count);
            String protocol = req.path("protocol").asText(Fleet.Device.JT808);
            boolean gb = Fleet.Device.GB32960.equals(protocol);
            boolean gb28181 = Fleet.Device.GB28181.equals(protocol);
            String start = req.path("startPhone").asText(gb ? "LWSIM000000000001" : gb28181 ? "34020000001320000001" : "13800000001")
                    .trim().toUpperCase();
            Matcher sm = Pattern.compile("^(.*?)(\\d+)$").matcher(start);
            if (!sm.matches() || !gb && !sm.group(1).isEmpty()) {
                throw new IllegalArgumentException(gb ? "起始 VIN 要以数字结尾" : gb28181 ? "起始设备编码只能是数字" : "起始终端号只能是数字");
            }
            if (gb28181 && start.length() != 20) {
                throw new IllegalArgumentException("设备编码要 20 位数字");
            }
            String prefix = sm.group(1);
            String digits = sm.group(2);
            String platePattern = req.path("plate").asText("粤B{0001}");
            Matcher pm = PLATE_NUMBER.matcher(platePattern);
            boolean hasNumber = pm.find();
            int plateWidth = hasNumber ? pm.group(1).length() : 0;
            long plateStart = hasNumber ? Long.parseLong(pm.group(1)) : 0;
            List<String> versions = new ArrayList<>();
            req.path("versions").forEach(v -> versions.add(v.asText()));
            if (versions.isEmpty()) {
                versions.add(req.path("version").asText("2019"));
            }
            List<DeviceStore.Device> created = new ArrayList<>();
            BigInteger phone = new BigInteger(digits);
            for (int i = 0; i < count; i++) {
                String p = prefix + pad(phone.add(BigInteger.valueOf(i)).toString(), digits.length());
                if (gb && p.length() != 17) {
                    throw new IllegalArgumentException("VIN 递增后不是 17 位：" + p);
                }
                if (p.length() > 20) {
                    throw new IllegalArgumentException("终端号超过 20 位：" + p);
                }
                if (devices.containsKey(p)) {
                    throw new IllegalArgumentException("终端号 " + p + " 已经有了");
                }
                String plate = hasNumber ? pm.replaceFirst(pad(String.valueOf(plateStart + i), plateWidth)) : platePattern;
                com.fasterxml.jackson.databind.node.ObjectNode one = ((com.fasterxml.jackson.databind.node.ObjectNode) req).deepCopy();
                one.put("phone", p);
                one.put("plate", plate);
                one.put("version", versions.get(i % versions.size()));
                if (gb28181) {
                    // 通道按每台设备自己的编码重新生成
                    if (one.path("gb").isObject()) {
                        ((com.fasterxml.jackson.databind.node.ObjectNode) one.path("gb")).remove("channels");
                    }
                }
                created.add(fromRequest(one, null));
            }
            for (DeviceStore.Device d : created) {
                add(d);
            }
            store.save(snapshot());
            List<String> phones = created.stream().map(d -> d.phone).toList();
            if (req.path("online").asBoolean(false)) {
                online(phones, req.path("perSecond").asInt(50));
            }
            pushDevices(phones);
            return Map.of("created", phones.size(), "first", phones.get(0), "last", phones.get(phones.size() - 1));
        }
    }

    /**
     * 改档案：终端号不能改；在线的设备按新参数重新上线
     */
    public Map<String, Object> update(JsonNode req) {
        synchronized (lock) {
            String phone = req.path("phone").asText();
            DeviceStore.Device old = require(phone);
            DeviceStore.Device d = fromRequest(req, old);
            devices.put(phone, d);
            store.save(snapshot());
            if (fleet.running(phone)) {
                online(List.of(phone), 0);
            }
            pushDevices(List.of(phone));
            return view(d);
        }
    }

    /**
     * CSV 导入：列是 终端号,车牌,协议版本,平台地址,端口（后两列可省，用默认连接），第一行是表头时跳过。
     * 已经有的终端号跳过，全部校验通过才一起加进去
     */
    public Map<String, Object> importCsv(String csv) {
        synchronized (lock) {
            List<DeviceStore.Device> add = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            String[] lines = csv.replace("﻿", "").split("\\r?\\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) {
                    continue;
                }
                String[] c = line.split("\\s*[,，\\t;]\\s*");
                for (int k = 0; k < c.length; k++) {
                    c[k] = c[k].replaceAll("^\"|\"$", "").trim();
                }
                if (i == 0 && !c[0].matches("\\d+")) {
                    continue;
                }
                if (c.length < 2) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 行至少要有终端号和车牌");
                }
                if (devices.containsKey(c[0]) || !seen.add(c[0])) {
                    skipped.add(c[0]);
                    continue;
                }
                com.fasterxml.jackson.databind.node.ObjectNode n = io.github.xiaowuiot.wusim.core.Core.JSON.createObjectNode();
                n.put("phone", c[0]);
                n.put("plate", c[1]);
                if (c.length > 2 && !c[2].isEmpty()) {
                    n.put("version", c[2]);
                }
                if (c.length > 3 && !c[3].isEmpty()) {
                    n.put("host", c[3]);
                }
                if (c.length > 4 && !c[4].isEmpty()) {
                    try {
                        n.put("port", Integer.parseInt(c[4]));
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("第 " + (i + 1) + " 行端口不是数字：" + c[4]);
                    }
                }
                try {
                    add.add(fromRequest(n, null));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 行：" + e.getMessage());
                }
            }
            checkCapacity(add.size());
            add.forEach(this::add);
            store.save(snapshot());
            pushDevices(add.stream().map(d -> d.phone).toList());
            return Map.of("imported", add.size(), "skipped", skipped);
        }
    }

    /**
     * 套用 / 取消故障场景：{phones, add: [...], remove: [...], faultScale, activeSafety}，在线的设备按新场景重新上线
     */
    public Map<String, Object> setFaults(JsonNode req) {
        synchronized (lock) {
            List<String> phones = new ArrayList<>();
            req.path("phones").forEach(p -> phones.add(p.asText()));
            List<String> list = resolve(phones);
            List<String> add = new ArrayList<>();
            List<String> remove = new ArrayList<>();
            req.path("add").forEach(x -> add.add(Fault.parse(x.asText()).cliName()));
            req.path("remove").forEach(x -> remove.add(Fault.parse(x.asText()).cliName()));
            Double sc = req.has("faultScale") ? scale(req.path("faultScale").asDouble()) : null;
            List<String> restart = new ArrayList<>();
            int changed = 0;
            for (String p : list) {
                DeviceStore.Device d = devices.get(p);
                if (!Fleet.Device.JT808.equals(d.protocol)) {
                    continue;
                }
                List<String> fs = new ArrayList<>(d.faults == null ? List.of() : d.faults);
                fs.removeAll(remove);
                for (String a : add) {
                    if (!fs.contains(a)) {
                        fs.add(a);
                    }
                }
                d.faults = fs;
                if (sc != null) {
                    d.faultScale = sc;
                }
                if (req.has("activeSafety")) {
                    d.activeSafety = req.path("activeSafety").asBoolean();
                }
                changed++;
                if (fleet.running(p)) {
                    restart.add(p);
                }
            }
            store.save(snapshot());
            if (!restart.isEmpty()) {
                online(restart, 50);
            }
            pushDevices(list);
            return Map.of("changed", changed, "restarted", restart.size());
        }
    }

    public Map<String, Object> delete(Collection<String> phones) {
        synchronized (lock) {
            List<String> list = resolve(phones);
            for (String p : list) {
                fleet.remove(p);
                devices.remove(p);
                runtime.remove(p);
            }
            store.save(snapshot());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "devicesRemoved");
            m.put("phones", list);
            push.accept(m);
            return Map.of("deleted", list.size());
        }
    }

    // ================================================================ 上线下线

    /**
     * @param phones    空表示全部
     * @param perSecond 每秒最多上线几台（0 表示不限）
     */
    public Map<String, Object> online(Collection<String> phones, int perSecond) {
        synchronized (lock) {
            List<String> list = resolve(phones);
            int i = 0;
            for (String p : list) {
                DeviceStore.Device d = devices.get(p);
                Duration delay = perSecond > 0 ? Duration.ofMillis(i * 1000L / perSecond) : Duration.ZERO;
                if (Fleet.Device.GB28181.equals(d.protocol)) {
                    fleet.onlineGb(toGb(d), delay, ffmpeg);
                } else {
                    fleet.online(toFleet(d), delay);
                }
                Runtime r = runtime.get(p);
                // 界面上先显示「连接中」，连接过程由引擎报上来的事件记录，这里不记
                r.status = "connecting";
                r.detail = null;
                r.since = System.currentTimeMillis();
                i++;
            }
            pushDevices(list);
            return Map.of("count", list.size());
        }
    }

    public Map<String, Object> offline(Collection<String> phones) {
        synchronized (lock) {
            List<String> list = resolve(phones);
            for (String p : list) {
                fleet.offline(p).thenRun(() -> {
                    synchronized (lock) {
                        Runtime r = runtime.get(p);
                        if (r != null) {
                            setStatus(r, "idle", null, System.currentTimeMillis());
                        }
                    }
                    pushDevices(List.of(p));
                });
            }
            return Map.of("count", list.size());
        }
    }

    /**
     * 从这些设备原样发一帧
     *
     * @return 每台设备发出去没有
     */
    public Map<String, Boolean> sendWire(Collection<String> phones, byte[] frame) {
        Map<String, Boolean> r = new LinkedHashMap<>();
        for (String p : phones) {
            r.put(p, fleet.sendWire(p, frame));
        }
        return r;
    }

    /** 国标设备：设备侧挂断一个点播 */
    public Map<String, Object> hangup(String phone, String callId) {
        require(phone);
        boolean ok = fleet.gb(phone).map(g -> {
            g.hangup(callId);
            return true;
        }).orElse(false);
        if (!ok) {
            throw new IllegalArgumentException("设备不在线");
        }
        return Map.of("ok", true);
    }

    /** 推本地视频文件用的 ffmpeg 路径，空用 PATH 里的 */
    public void ffmpeg(String path) {
        this.ffmpeg = path == null || path.isBlank() ? null : path.trim();
    }

    public DeviceStore.Connection connection() {
        synchronized (lock) {
            return data.connection;
        }
    }

    /**
     * 改默认连接；applyToAll 时所有设备的平台地址也一起改（在线的重新上线）
     */
    public DeviceStore.Connection setConnection(JsonNode req) {
        synchronized (lock) {
            DeviceStore.Connection c = data.connection;
            c.name = req.path("name").asText(c.name);
            c.host = text(req, "host", c.host);
            c.port = port(req.path("port").asInt(c.port));
            c.reportInterval = positive(req.path("reportInterval").asInt(c.reportInterval), "位置上报间隔");
            c.heartbeatInterval = positive(req.path("heartbeatInterval").asInt(c.heartbeatInterval), "心跳间隔");
            List<String> restart = new ArrayList<>();
            if (req.path("applyToAll").asBoolean(false)) {
                for (DeviceStore.Device d : devices.values()) {
                    if (Fleet.Device.GB28181.equals(d.protocol)) {
                        // 国标设备连的是 SIP 端口，不跟着 808 的默认连接改
                        continue;
                    }
                    d.host = c.host;
                    d.port = c.port;
                    d.reportInterval = c.reportInterval;
                    d.heartbeatInterval = c.heartbeatInterval;
                    if (fleet.running(d.phone)) {
                        restart.add(d.phone);
                    }
                }
            }
            store.save(snapshot());
            if (!restart.isEmpty()) {
                online(restart, 50);
            }
            pushDevices(new ArrayList<>(devices.keySet()));
            return c;
        }
    }

    // ================================================================ 引擎事件（每 200 毫秒一批）

    @Override
    public void onBatch(List<Traffic.Entry> frames, List<Traffic.StatusEvent> statuses) {
        Set<String> changed = new LinkedHashSet<>();
        synchronized (lock) {
            for (Traffic.Entry e : frames) {
                Runtime r = runtime.get(e.phone);
                if (r == null) {
                    continue;
                }
                if ("up".equals(e.dir)) {
                    r.up++;
                    upInWindow++;
                } else {
                    r.down++;
                    downInWindow++;
                }
                r.lastMsgId = e.msgId;
                r.lastMsgName = e.name;
                r.lastAt = e.time;
                changed.add(e.phone);
            }
            for (Traffic.StatusEvent s : statuses) {
                Runtime r = runtime.get(s.phone());
                if (r == null) {
                    continue;
                }
                String st = switch (s.status()) {
                    case CONNECTING -> "connecting";
                    case REGISTERING -> "registering";
                    case AUTHENTICATING -> "authenticating";
                    case ONLINE -> "online";
                    case OFFLINE -> "offline";
                    case STOPPED -> "idle";
                };
                // 下线时旧终端报的 STOPPED 可能晚于新终端的 CONNECTING：已经在重新上线就不改回 idle
                if (s.status() == EngineListener.Status.STOPPED && fleet.running(s.phone())) {
                    addEvent(r, s.time(), "stopped", null);
                    continue;
                }
                setStatus(r, st, s.detail(), s.time());
                changed.add(s.phone());
            }
            long now = System.currentTimeMillis();
            long span = now - rateWindowStart;
            if (span >= 1000) {
                upRate = upInWindow * 1000.0 / span;
                downRate = downInWindow * 1000.0 / span;
                upInWindow = 0;
                downInWindow = 0;
                rateWindowStart = now;
            }
        }
        if (!changed.isEmpty()) {
            pushDevices(changed);
        }
    }

    private void setStatus(Runtime r, String status, String detail, long time) {
        if (status.equals(r.status) && java.util.Objects.equals(detail, r.detail) && !r.events.isEmpty()) {
            // 同一个状态重复报（下线时引擎报 STOPPED、界面也置 idle），不重复记
            return;
        }
        if (!status.equals(r.status)) {
            r.since = time;
        }
        if ("online".equals(status) && !"online".equals(r.status)) {
            r.onlineSince = time;
        }
        r.status = status;
        r.detail = detail;
        addEvent(r, time, status, detail);
    }

    private static void addEvent(Runtime r, long time, String status, String detail) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("time", time);
        e.put("status", status);
        if (detail != null) {
            e.put("detail", detail);
        }
        r.events.addLast(e);
        while (r.events.size() > MAX_EVENTS) {
            r.events.removeFirst();
        }
    }

    private void pushDevices(Collection<String> phones) {
        List<Map<String, Object>> items = new ArrayList<>();
        synchronized (lock) {
            for (String p : phones) {
                DeviceStore.Device d = devices.get(p);
                if (d != null) {
                    items.add(view(d));
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "devices");
        m.put("items", items);
        m.put("stats", stats());
        push.accept(m);
    }

    // ================================================================ 工具

    private Map<String, Object> view(DeviceStore.Device d) {
        Runtime r = runtime.get(d.phone);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("phone", d.phone);
        m.put("plate", d.plate);
        m.put("version", d.version);
        m.put("protocol", d.protocol == null ? Fleet.Device.JT808 : d.protocol);
        m.put("faults", d.faults == null ? List.of() : d.faults);
        m.put("faultScale", d.faultScale);
        m.put("host", d.host);
        m.put("port", d.port);
        m.put("reportInterval", d.reportInterval);
        m.put("heartbeatInterval", d.heartbeatInterval);
        m.put("activeSafety", d.activeSafety);
        m.put("video", d.video);
        m.put("status", r.status);
        m.put("detail", r.detail);
        m.put("since", r.since);
        m.put("onlineSince", "online".equals(r.status) ? r.onlineSince : 0);
        m.put("up", r.up);
        m.put("down", r.down);
        m.put("lastMsgId", r.lastMsgId);
        m.put("lastMsgName", r.lastMsgName);
        m.put("lastAt", r.lastAt);
        if (d.gb != null) {
            m.put("gb", d.gb);
        }
        return m;
    }

    private DeviceStore.Device fromRequest(JsonNode req, DeviceStore.Device old) {
        DeviceStore.Connection c = data.connection;
        DeviceStore.Device d = new DeviceStore.Device();
        d.phone = old != null ? old.phone : req.path("phone").asText("").trim();
        d.plate = text(req, "plate", old != null ? old.plate : "");
        d.version = text(req, "version", old != null ? old.version : "2019");
        d.host = text(req, "host", old != null ? old.host : c.host);
        d.port = port(req.path("port").asInt(old != null ? old.port : c.port));
        d.reportInterval = positive(req.path("reportInterval").asInt(old != null ? old.reportInterval : c.reportInterval), "位置上报间隔");
        d.heartbeatInterval = positive(req.path("heartbeatInterval").asInt(old != null ? old.heartbeatInterval : c.heartbeatInterval), "心跳间隔");
        d.activeSafety = req.path("activeSafety").asBoolean(old != null && old.activeSafety);
        d.video = req.path("video").asBoolean(old == null || old.video);
        d.vehicleNo = old != null ? old.vehicleNo : 0;
        d.createdAt = old != null ? old.createdAt : System.currentTimeMillis();
        d.protocol = old != null ? old.protocol : text(req, "protocol", Fleet.Device.JT808);
        d.faults = old != null ? new ArrayList<>(old.faults == null ? List.of() : old.faults) : new ArrayList<>();
        d.faultScale = old != null ? old.faultScale : 1;
        if (req.has("faults")) {
            d.faults = new ArrayList<>();
            for (JsonNode x : req.path("faults")) {
                d.faults.add(Fault.parse(x.asText()).cliName());
            }
        }
        if (req.has("faultScale")) {
            d.faultScale = scale(req.path("faultScale").asDouble(1));
        }
        if (Fleet.Device.GB28181.equals(d.protocol)) {
            if (!d.phone.matches("\\d{20}")) {
                throw new IllegalArgumentException("设备编码要 20 位数字：" + d.phone);
            }
            if (d.plate.isBlank()) {
                d.plate = "Wusim " + d.phone.substring(14);
            }
            if (old == null && !req.has("port")) {
                d.port = 5060;
            }
            d.gb = gbFrom(req, old != null ? old.gb : null, d.phone, d.plate);
            d.version = d.gb.gbVersion;
            d.video = true;
            d.activeSafety = false;
            return d;
        }
        if (Fleet.Device.GB32960.equals(d.protocol)) {
            d.phone = d.phone.toUpperCase();
            if (!d.phone.matches("[0-9A-Z]{17}")) {
                throw new IllegalArgumentException("VIN 要 17 位大写字母或数字：" + d.phone);
            }
            d.version = "32960";
            if (d.plate.isBlank()) {
                throw new IllegalArgumentException("车牌不能为空");
            }
            return d;
        }
        if (!Fleet.Device.JT808.equals(d.protocol)) {
            throw new IllegalArgumentException("协议只能是 jt808、gb32960 或 gb28181");
        }
        if (!d.phone.matches("\\d{1,20}")) {
            throw new IllegalArgumentException("终端号只能是 20 位以内的数字");
        }
        if (!List.of("2011", "2013", "2019").contains(d.version)) {
            throw new IllegalArgumentException("协议版本只能是 2011 / 2013 / 2019");
        }
        if (!"2019".equals(d.version) && d.phone.length() > 12) {
            throw new IllegalArgumentException("2011 / 2013 版的终端号最多 12 位：" + d.phone);
        }
        if (d.plate.isBlank()) {
            throw new IllegalArgumentException("车牌不能为空");
        }
        return d;
    }

    private void add(DeviceStore.Device d) {
        if (d.vehicleNo <= 0) {
            d.vehicleNo = data.nextVehicleNo++;
        }
        devices.put(d.phone, d);
        runtime.put(d.phone, new Runtime());
    }

    private void checkCapacity(int adding) {
        if (devices.size() + adding > MAX_DEVICES) {
            throw new IllegalArgumentException("设备最多 " + MAX_DEVICES + " 台（界面模式），更多请用命令行 wusim-core sim");
        }
    }

    private DeviceStore.Data snapshot() {
        data.devices = new ArrayList<>(devices.values());
        return data;
    }

    private DeviceStore.Device require(String phone) {
        DeviceStore.Device d = devices.get(phone);
        if (d == null) {
            throw new IllegalArgumentException("没有这台设备：" + phone);
        }
        return d;
    }

    private List<String> resolve(Collection<String> phones) {
        if (phones == null || phones.isEmpty()) {
            return new ArrayList<>(devices.keySet());
        }
        List<String> list = new ArrayList<>();
        for (String p : phones) {
            require(p);
            list.add(p);
        }
        return list;
    }

    private static GbConfig toGb(DeviceStore.Device d) {
        DeviceStore.Gb g = d.gb == null ? new DeviceStore.Gb() : d.gb;
        List<GbConfig.Channel> channels = new ArrayList<>();
        for (DeviceStore.Channel c : g.channels) {
            channels.add(new GbConfig.Channel(c.id, c.name, c.ptzType, c.online));
        }
        Set<GbFault> faults = new java.util.HashSet<>();
        for (String f : g.faults) {
            faults.add(GbFault.parse(f));
        }
        return new GbConfig(d.vehicleNo, d.phone, d.plate, channels, d.host, d.port, g.platformId, g.domain, g.password,
                "TCP".equalsIgnoreCase(g.transport), Duration.ofSeconds(g.expires), Duration.ofSeconds(d.heartbeatInterval),
                g.heartbeatTimeouts, g.algorithm, g.gbVersion, g.versionHeader, g.versionValue, g.catalogPerPacket, g.charset,
                g.localIp, g.videoFile, g.positionByChannel, faults);
    }

    /** 国标设备的参数：没给的用旧值或默认值；通道没给就按设备编码生成 */
    private static DeviceStore.Gb gbFrom(JsonNode req, DeviceStore.Gb old, String deviceId, String name) {
        DeviceStore.Gb g = new DeviceStore.Gb();
        if (old != null) {
            g = Core.JSON.convertValue(old, DeviceStore.Gb.class);
        }
        JsonNode n = req.path("gb");
        if (n.isObject()) {
            try {
                g = Core.JSON.readerForUpdating(g).readValue(n);
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("国标参数格式不对：" + e.getMessage());
            }
        }
        if (g.platformId == null || !g.platformId.matches("\\d{20}")) {
            throw new IllegalArgumentException("平台编码要 20 位数字");
        }
        if (g.domain == null || !g.domain.matches("\\d{10}")) {
            throw new IllegalArgumentException("SIP 域要 10 位数字");
        }
        g.transport = "TCP".equalsIgnoreCase(g.transport) ? "TCP" : "UDP";
        g.gbVersion = "2022".equals(g.gbVersion) ? "2022" : "2016";
        if (g.expires < 60 || g.expires > 86400) {
            throw new IllegalArgumentException("注册有效期要在 60 ~ 86400 秒之间");
        }
        g.heartbeatTimeouts = Math.clamp(g.heartbeatTimeouts, 1, 100);
        g.catalogPerPacket = Math.clamp(g.catalogPerPacket, 1, 100);
        if (!List.of("auto", "MD5", "SHA-256").contains(g.algorithm)) {
            throw new IllegalArgumentException("摘要算法只能是 auto / MD5 / SHA-256");
        }
        if (!List.of("GB2312", "UTF-8", "GB2312-UTF8").contains(g.charset)) {
            throw new IllegalArgumentException("字符集只能是 GB2312 / UTF-8 / GB2312-UTF8");
        }
        for (String f : g.faults) {
            GbFault.parse(f);
        }
        int count = req.path("channelCount").asInt(0);
        if (g.channels == null || g.channels.isEmpty() || count > 0) {
            int n2 = Math.clamp(count <= 0 ? 1 : count, 1, 256);
            g.channels = new ArrayList<>();
            for (int i = 0; i < n2; i++) {
                GbConfig.Channel c = GbConfig.defaultChannel(deviceId, i, name);
                DeviceStore.Channel x = new DeviceStore.Channel();
                x.id = c.id();
                x.name = c.name();
                x.ptzType = c.ptzType();
                x.online = true;
                g.channels.add(x);
            }
        }
        for (DeviceStore.Channel c : g.channels) {
            if (c.id == null || !c.id.matches("\\d{20}")) {
                throw new IllegalArgumentException("通道编码要 20 位数字：" + c.id);
            }
            if (c.name == null || c.name.isBlank()) {
                c.name = c.id;
            }
        }
        return g;
    }

    private static Fleet.Device toFleet(DeviceStore.Device d) {
        boolean gb = Fleet.Device.GB32960.equals(d.protocol);
        Set<Fault> faults = new java.util.HashSet<>();
        if (!gb && d.faults != null) {
            for (String x : d.faults) {
                faults.add(Fault.parse(x));
            }
        }
        return new Fleet.Device(d.vehicleNo, d.phone, d.plate, gb ? null : Jt808Version.ofYear(Integer.parseInt(d.version)),
                new ServerAddress(d.host, d.port), Duration.ofSeconds(d.reportInterval), Duration.ofSeconds(d.heartbeatInterval),
                d.activeSafety, d.video, faults, d.faultScale, gb ? Fleet.Device.GB32960 : Fleet.Device.JT808);
    }

    private static double scale(double v) {
        if (v < 0.01 || v > 10) {
            throw new IllegalArgumentException("场景节奏要在 0.01 ~ 10 之间");
        }
        return v;
    }

    private static String pad(String s, int width) {
        return s.length() >= width ? s : "0".repeat(width - s.length()) + s;
    }

    private static String text(JsonNode req, String key, String def) {
        JsonNode n = req.path(key);
        return n.isMissingNode() || n.isNull() ? def : n.asText().trim();
    }

    private static int port(int p) {
        if (p <= 0 || p > 65535) {
            throw new IllegalArgumentException("端口要在 1 ~ 65535 之间");
        }
        return p;
    }

    private static int positive(int v, String what) {
        if (v <= 0 || v > 86400) {
            throw new IllegalArgumentException(what + "要在 1 ~ 86400 秒之间");
        }
        return v;
    }

    @Override
    public void close() {
        fleet.close();
    }

    /** 在线终端的实时信息 */
    private static final class TerminalInfo {
        static void put(Map<String, Object> m, Terminal t) {
            MotionSnapshot s = t.motionSnapshot();
            if (s != null) {
                Map<String, Object> pos = new LinkedHashMap<>();
                pos.put("lat", s.position().lat());
                pos.put("lng", s.position().lng());
                pos.put("speed", s.speedKmh());
                pos.put("route", s.routeName());
                m.put("position", pos);
            }
            m.put("imei", t.profile().imei());
            m.put("terminalId", t.profile().terminalId());
            m.put("locationsSent", t.locationsSent());
        }
    }
}
