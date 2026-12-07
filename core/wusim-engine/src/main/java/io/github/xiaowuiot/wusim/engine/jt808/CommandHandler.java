package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.adas.ActiveSafetyExtension;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies;
import io.github.xiaowuiot.protocol.adas.SafetyAlarm;
import io.github.xiaowuiot.protocol.jt1078.Jt1078Bodies;
import io.github.xiaowuiot.protocol.jt1078.Jt1078Packet;
import io.github.xiaowuiot.protocol.jt808.Jt808Flags;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.AreaAlarmInfo;
import io.github.xiaowuiot.protocol.jt808.body.CircleArea;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.InfoBodies;
import io.github.xiaowuiot.protocol.jt808.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt808.body.LocationQueryResponse;
import io.github.xiaowuiot.protocol.jt808.body.Multimedia;
import io.github.xiaowuiot.protocol.jt808.body.PolygonArea;
import io.github.xiaowuiot.protocol.jt808.body.RectangleArea;
import io.github.xiaowuiot.protocol.jt808.body.Route;
import io.github.xiaowuiot.protocol.jt808.body.SimpleBodies;
import io.github.xiaowuiot.protocol.jt808.body.StoredMultimedia;
import io.github.xiaowuiot.protocol.jt808.body.TerminalAttributes;
import io.github.xiaowuiot.protocol.jt808.body.TerminalControl;
import io.github.xiaowuiot.protocol.jt808.body.TerminalParams;
import io.github.xiaowuiot.protocol.jt808.body.TextMessage;
import io.github.xiaowuiot.protocol.jt808.body.UpgradePackage;
import io.github.xiaowuiot.protocol.jt808.body.UpgradeResult;
import io.github.xiaowuiot.wusim.engine.media.CameraChannel;
import io.github.xiaowuiot.wusim.engine.media.RecordingCatalog;
import io.github.xiaowuiot.wusim.engine.media.Snapshots;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;
import io.github.xiaowuiot.wusim.engine.safety.AttachmentUploader;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 应答平台下发的指令。每条指令都按标准回应答，而且让指令"真的生效"：改了参数终端按新参数工作、
 * 锁了车门状态位跟着变、下发了围栏终端自己判断进出、拍照真的传一张带车牌和时间的图上去。
 * <p>
 * 只在终端线程里调用；渲染图片、上传附件这类耗时的活交给 {@code offload}，不阻塞终端的心跳和位置。
 */
@Slf4j
final class CommandHandler {

    /** 一次最多拍几张：平台要 10 张也只拍 3 张，演示够用，不白白占带宽 */
    private static final int MAX_PHOTOS = 3;
    /** 留几组最近上传的照片分包，平台用 0x8800 / 0x8003 要求重传时用 */
    private static final int KEEP_SENT_MEDIA = 8;
    private static final Duration UPGRADE_TIME = Duration.ofSeconds(3);
    private static final Duration CONTROL_DELAY = Duration.ofMillis(200);

    private final Terminal terminal;
    private final String tag;
    /** 多媒体 ID → 发出的各包；拍照线程写、终端线程读，用同步包装 */
    private final Map<Long, List<Jt808Message>> sentMedia = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, List<Jt808Message>> eldest) {
            return size() > KEEP_SENT_MEDIA;
        }
    });
    private long mediaSeq;

    CommandHandler(Terminal terminal) {
        this.terminal = terminal;
        this.tag = terminal.profile().tag();
        // 多媒体 ID 从启动时间派生，重启后不会和上次的重复
        this.mediaSeq = System.currentTimeMillis() / 1000 % 10_000_000L * 100;
    }

    void handle(Jt808Link l, Jt808Message msg) {
        Jt808Header h = msg.getHeader();
        if (msg.isFragment()) {
            // 平台分包下发（升级包、长文本……），每收到一包都要应答，平台才会发下一包
            l.reply(h, GeneralResponse.SUCCESS);
            if (h.getPacketNo() == 1) {
                log.info("{} 开始接收分包下发的 0x{}（共 {} 包）", tag, hex(h.getMsgId()), h.getTotalPackets());
            }
            return;
        }
        if (msg.isMalformed()) {
            l.reply(h, GeneralResponse.MESSAGE_ERROR);
            return;
        }
        switch (h.getMsgId()) {
            case MessageId.PLATFORM_GENERAL_RESPONSE -> onGeneralResponse(msg.getBody());
            case MessageId.SERVER_TIME_RESPONSE -> log.debug("{} 平台时间（UTC）{}", tag, msg.<LinkBodies.ServerTime>getBody().getUtc());
            case MessageId.REGISTER_RESPONSE -> log.debug("{} 在线时收到注册应答，忽略", tag);
            case MessageId.LOCATION_QUERY -> l.send(MessageId.LOCATION_QUERY_RESPONSE,
                    new LocationQueryResponse(h.getSerialNo(), terminal.buildLocation(false, System.currentTimeMillis())));
            case MessageId.TRACKING_CONTROL -> onTracking(l, h, msg.getBody());
            case MessageId.ALARM_CONFIRM -> onAlarmConfirm(l, h, msg.getBody());
            case MessageId.LINK_CHECK, MessageId.PLATFORM_RSA_KEY -> l.reply(h, GeneralResponse.SUCCESS);
            case MessageId.TEXT_MESSAGE -> onText(l, h, msg.getBody());
            case MessageId.SET_PARAMS -> onSetParams(l, h, msg.getBody());
            case MessageId.QUERY_PARAMS -> queryParams(l, h, terminal.settings().all());
            case MessageId.QUERY_PARAMS_BY_ID -> queryParams(l, h,
                    terminal.settings().select(msg.<SimpleBodies.QueryParamsById>getBody().getIds()));
            case MessageId.QUERY_ATTRIBUTES -> l.send(MessageId.ATTRIBUTES_RESPONSE, attributes());
            case MessageId.TERMINAL_CONTROL -> onControl(l, h, msg.getBody());
            case MessageId.UPGRADE_PACKAGE -> onUpgrade(l, h, msg.getBody());
            case MessageId.VEHICLE_CONTROL -> onVehicleControl(l, h, msg.getBody());
            case MessageId.SET_CIRCLE_AREA -> {
                CircleArea set = msg.getBody();
                terminal.areas().set(AreaAlarmInfo.CIRCLE, set.getSetType(), set.getItems());
                areaChanged(l, h, "设置圆形区域 " + set.getItems().size() + " 个");
            }
            case MessageId.SET_RECTANGLE_AREA -> {
                RectangleArea set = msg.getBody();
                terminal.areas().set(AreaAlarmInfo.RECTANGLE, set.getSetType(), set.getItems());
                areaChanged(l, h, "设置矩形区域 " + set.getItems().size() + " 个");
            }
            case MessageId.SET_POLYGON_AREA -> {
                // 多边形一条消息只有一个区域，同 ID 覆盖
                PolygonArea p = msg.getBody();
                terminal.areas().set(AreaAlarmInfo.POLYGON, CircleArea.SET_MODIFY, List.of(p));
                areaChanged(l, h, "设置多边形区域 " + p.id());
            }
            case MessageId.SET_ROUTE -> {
                Route r = msg.getBody();
                terminal.areas().setRoute(r);
                areaChanged(l, h, "设置路线 " + r.getId());
            }
            case MessageId.DELETE_CIRCLE_AREA -> deleteAreas(l, h, AreaAlarmInfo.CIRCLE, msg.getBody(), "圆形区域");
            case MessageId.DELETE_RECTANGLE_AREA -> deleteAreas(l, h, AreaAlarmInfo.RECTANGLE, msg.getBody(), "矩形区域");
            case MessageId.DELETE_POLYGON_AREA -> deleteAreas(l, h, AreaAlarmInfo.POLYGON, msg.getBody(), "多边形区域");
            case MessageId.DELETE_ROUTE -> {
                CircleArea.Delete d = msg.getBody();
                terminal.areas().removeRoutes(d.getIds());
                areaChanged(l, h, d.getIds().isEmpty() ? "删除全部路线" : "删除路线 " + d.getIds());
            }
            case MessageId.AREA_QUERY -> l.sendLarge(MessageId.AREA_QUERY_RESPONSE,
                    terminal.areas().query(msg.getBody(), Jt808Header.of(l.version(), l.phone(), MessageId.AREA_QUERY_RESPONSE, 0)));
            case MessageId.CAMERA_COMMAND -> onCamera(l, h, msg.getBody());
            case MessageId.MULTIMEDIA_RESPONSE -> onMultimediaResponse(l, msg.getBody());
            case MessageId.PLATFORM_RESEND_REQUEST -> onResendRequest(l, msg.getBody());
            case MessageId.STORED_MEDIA_QUERY -> l.send(MessageId.STORED_MEDIA_QUERY_RESPONSE,
                    new StoredMultimedia.QueryResponse(h.getSerialNo(), List.of()));
            case Jt1078Bodies.AV_ATTRIBUTES_QUERY -> l.send(Jt1078Bodies.AV_ATTRIBUTES, new Jt1078Bodies.AvAttributes(
                    Jt1078Packet.PT_G711A, 1, 0, 1, 320, true, Jt1078Packet.PT_H264, 1, CameraChannel.values().length));
            case Jt1078Bodies.REALTIME_REQUEST -> onRealtimeRequest(l, h, msg.getBody());
            case Jt1078Bodies.REALTIME_CONTROL -> {
                Jt1078Bodies.RealtimeControl c = msg.getBody();
                l.reply(h, GeneralResponse.SUCCESS);
                log.info("{} 收到 0x9102：{}", tag, c);
                terminal.media().controlLive(c);
            }
            case Jt1078Bodies.RESOURCE_QUERY -> {
                List<Jt1078Bodies.Resource> list = RecordingCatalog.query(msg.getBody(), BeijingTime.now());
                log.info("{} 查询录像资源，应答 {} 段", tag, list.size());
                // 一天的录像列表常常超过 1023 字节，要分包
                l.sendLarge(Jt1078Bodies.RESOURCE_LIST, new Jt1078Bodies.ResourceList(h.getSerialNo(), list));
            }
            case Jt1078Bodies.PLAYBACK_REQUEST -> onPlaybackRequest(l, h, msg.getBody());
            case Jt1078Bodies.PLAYBACK_CONTROL -> {
                Jt1078Bodies.PlaybackControl c = msg.getBody();
                l.reply(h, GeneralResponse.SUCCESS);
                log.info("{} 收到 0x9202：{}", tag, c);
                terminal.media().controlPlayback(c);
            }
            case ActiveSafetyExtension.UPLOAD_COMMAND -> onUploadCommand(l, h, msg.getBody());
            default -> {
                if (h.getMsgId() >= 0x8000) {
                    log.info("{} 不支持的平台指令 0x{} {}，回复不支持", tag, hex(h.getMsgId()), MessageId.name(h.getMsgId()));
                    l.reply(h, GeneralResponse.UNSUPPORTED);
                }
            }
        }
    }

    // ==================== 终端管理 ====================

    private void onGeneralResponse(GeneralResponse r) {
        if (!r.isSuccess() && r.getReplyMsgId() != MessageId.LOCATION) {
            log.debug("{} 平台对 0x{} 的应答：结果 {}", tag, hex(r.getReplyMsgId()), r.getResult());
        }
    }

    private void onText(Jt808Link l, Jt808Header h, TextMessage t) {
        boolean urgent = (t.getFlag() & TextMessage.FLAG_URGENT) != 0;
        log.info("{} 语音播报：{}{}", tag, urgent ? "【紧急】" : "", t.getText());
        l.reply(h, GeneralResponse.SUCCESS);
    }

    private void onSetParams(Jt808Link l, Jt808Header h, TerminalParams p) {
        terminal.settings().apply(p.getParams());
        l.reply(h, GeneralResponse.SUCCESS);
        log.info("{} 设置参数 {}，心跳 {} 秒、上报 {} 秒、限速 {} km/h", tag, p.getParams().keySet().stream()
                        .map(id -> "0x" + hex(id.intValue())).toList(), terminal.settings().heartbeat().toSeconds(),
                terminal.settings().reportInterval().toSeconds(), terminal.settings().maxSpeed());
        terminal.reportNow();
    }

    private void queryParams(Jt808Link l, Jt808Header h, Map<Long, Object> params) {
        // 里程参数跟着车走，查询时取最新值
        if (params.containsKey(TerminalSettings.MILEAGE)) {
            params.put(TerminalSettings.MILEAGE, Math.round(terminal.snapshot().mileageKm() * 10));
        }
        l.sendLarge(MessageId.QUERY_PARAMS_RESPONSE, new TerminalParams(h.getSerialNo(), params));
    }

    private TerminalAttributes attributes() {
        TerminalProfile p = terminal.profile();
        // 终端类型：bit6 支持硬盘录像、bit7 一体机（不声明适用的营运车辆类型）
        return new TerminalAttributes().setTerminalType(1 << 6 | 1 << 7).setMakerId(TerminalProfile.MAKER_ID)
                .setModel(TerminalProfile.MODEL).setTerminalId(p.terminalId()).setIccid(p.iccid())
                .setHardwareVersion(TerminalProfile.HARDWARE_VERSION).setFirmwareVersion(terminal.firmware())
                .setGnssAttr(0b11).setCommAttr(1 << 5);
    }

    private void onControl(Jt808Link l, Jt808Header h, TerminalControl c) {
        l.reply(h, GeneralResponse.SUCCESS);
        switch (c.getCommand()) {
            case 1 -> log.info("{} 无线升级指令（模拟器不执行）：{}", tag, c.getParams());
            case 2 -> log.info("{} 连接指定服务器指令（模拟器不切换）：{}", tag, c.getParams());
            case 3, TerminalControl.RESET, TerminalControl.CLOSE_CONNECTION, TerminalControl.CLOSE_WIRELESS -> {
                log.info("{} 终端控制（命令字 {}）：断开连接后重连", tag, c.getCommand());
                // 先让应答发出去再断
                terminal.schedule(CONTROL_DELAY, link -> terminal.disconnect("按平台指令断开连接"));
            }
            case TerminalControl.FACTORY_RESET -> log.info("{} 恢复出厂设置（模拟器只记录）", tag);
            default -> log.info("{} 终端控制，命令字 {}", tag, c.getCommand());
        }
    }

    private void onUpgrade(Jt808Link l, Jt808Header h, UpgradePackage up) {
        l.reply(h, GeneralResponse.SUCCESS);
        log.info("{} 收到升级包：类型 {}，版本 {}，{} 字节，开始升级", tag, up.getType(), up.getVersion(), up.getData().length);
        // 模拟写固件、重启的耗时，然后报升级结果
        terminal.schedule(UPGRADE_TIME, link -> {
            int result = terminal.upgradeResult();
            if (result == UpgradeResult.SUCCESS) {
                terminal.firmware(up.getVersion());
            }
            link.send(MessageId.UPGRADE_RESULT, new UpgradeResult(up.getType(), result));
            log.info("{} 升级{}，当前版本 {}", tag, result == UpgradeResult.SUCCESS ? "完成" : "失败（应答规则）", terminal.firmware());
        });
    }

    // ==================== 位置、报警 ====================

    private void onTracking(Jt808Link l, Jt808Header h, SimpleBodies.TrackingControl t) {
        l.reply(h, GeneralResponse.SUCCESS);
        if (t.getIntervalSeconds() == 0) {
            terminal.stopTracking();
            log.info("{} 停止临时位置跟踪", tag);
            return;
        }
        terminal.track(Duration.ofSeconds(t.getIntervalSeconds()), Duration.ofSeconds(t.getValidSeconds()));
        log.info("{} 临时位置跟踪：每 {} 秒上报，持续 {} 秒", tag, t.getIntervalSeconds(), t.getValidSeconds());
    }

    private void onAlarmConfirm(Jt808Link l, Jt808Header h, SimpleBodies.AlarmConfirm c) {
        long left = terminal.alarms().confirm(c.getTypes());
        l.reply(h, GeneralResponse.SUCCESS);
        log.info("{} 平台确认报警 {}，剩余锁存报警 {}", tag, Jt808Flags.alarmNames(c.getTypes()), Jt808Flags.alarmNames(left));
        // 报警状态变了，马上报一条位置
        terminal.reportNow();
    }

    private void onVehicleControl(Jt808Link l, Jt808Header h, InfoBodies.VehicleControl c) {
        terminal.doorLocked(c.isLock());
        log.info("{} 车辆控制：{}", tag, c.isLock() ? "车门加锁" : "车门解锁");
        // 应答 0x0500 带一整条位置，状态位 bit12 反映车门是否真的锁上了
        l.send(MessageId.VEHICLE_CONTROL_RESPONSE,
                new InfoBodies.VehicleControlResponse(h.getSerialNo(), terminal.buildLocation(false, System.currentTimeMillis())));
    }

    private void deleteAreas(Jt808Link l, Jt808Header h, int type, CircleArea.Delete d, String name) {
        terminal.areas().remove(type, d.getIds());
        areaChanged(l, h, d.getIds().isEmpty() ? "删除全部" + name : "删除" + name + " " + d.getIds());
    }

    private void areaChanged(Jt808Link l, Jt808Header h, String what) {
        l.reply(h, GeneralResponse.SUCCESS);
        log.info("{} {}，终端里现在有 {} 个区域 / 路线", tag, what, terminal.areas().size());
    }

    // ==================== 拍照 ====================

    /**
     * 拍照：先回 0x0805 告诉平台多媒体 ID，再逐张上传 0x0800 事件 + 0x0801 数据（分包）
     */
    private void onCamera(Jt808Link l, Jt808Header h, Multimedia.CameraCommand cmd) {
        int ch = cmd.getChannel();
        int command = cmd.getCommand();
        if (command == 0 || command == 0xFFFF) {
            // 0 停止拍摄；0xFFFF 录像，模拟器不支持
            l.send(MessageId.CAMERA_RESPONSE, new Multimedia.CameraResponse(h.getSerialNo(),
                    command == 0 ? Multimedia.CameraResponse.SUCCESS : Multimedia.CameraResponse.FAILURE, List.of()));
            return;
        }
        if (!CameraChannel.exists(ch)) {
            log.info("{} 拍照通道 {} 不存在", tag, ch);
            l.send(MessageId.CAMERA_RESPONSE, new Multimedia.CameraResponse(h.getSerialNo(),
                    Multimedia.CameraResponse.CHANNEL_UNSUPPORTED, List.of()));
            return;
        }
        int photos = Math.clamp(command, 1, MAX_PHOTOS);
        List<Long> ids = new ArrayList<>(photos);
        for (int i = 0; i < photos; i++) {
            ids.add(++mediaSeq);
        }
        l.send(MessageId.CAMERA_RESPONSE, new Multimedia.CameraResponse(h.getSerialNo(), Multimedia.CameraResponse.SUCCESS, ids));
        log.info("{} 通道 {}（{}）拍照 {} 张，多媒体 ID {}", tag, ch, CameraChannel.labelOf(ch), photos, ids);
        // 拍照时刻的位置和车速在终端线程里取好，渲染和上传交给别的线程
        var location = terminal.buildLocation(false, System.currentTimeMillis()).basic();
        MotionSnapshot s = terminal.snapshot();
        String plate = terminal.profile().plate();
        terminal.context().offload().execute(() -> {
            for (int i = 0; i < ids.size(); i++) {
                long id = ids.get(i);
                byte[] jpeg = Snapshots.jpeg(plate, ch, s.speedKmh(), BeijingTime.now(), i, "抓拍");
                l.send(MessageId.MULTIMEDIA_EVENT, new Multimedia.Event(id, Multimedia.TYPE_IMAGE, Multimedia.FORMAT_JPEG,
                        Multimedia.EVENT_PLATFORM_COMMAND, ch));
                List<Jt808Message> packets = l.sendLarge(MessageId.MULTIMEDIA_DATA, new Multimedia.Data(id, Multimedia.TYPE_IMAGE,
                        Multimedia.FORMAT_JPEG, Multimedia.EVENT_PLATFORM_COMMAND, ch, location, jpeg));
                sentMedia.put(id, packets);
                terminal.context().stats().photos.increment();
                log.info("{} 上传照片 {}：{} 字节，0x0801 分 {} 包", tag, id, jpeg.length, packets.size());
            }
        });
    }

    /**
     * 0x8800：平台收齐了就结束；缺包就按包序号重传
     */
    private void onMultimediaResponse(Jt808Link l, Multimedia.DataResponse r) {
        if (r.getRetransmit().isEmpty()) {
            log.info("{} 平台已收齐照片 {}", tag, r.getMediaId());
            return;
        }
        List<Jt808Message> packets = sentMedia.get(r.getMediaId());
        if (packets == null) {
            log.info("{} 平台要求重传照片 {}，但已经不在缓存里", tag, r.getMediaId());
            return;
        }
        log.info("{} 平台要求重传照片 {} 的第 {} 包", tag, r.getMediaId(), r.getRetransmit());
        l.resend(pick(packets, r.getRetransmit()));
    }

    /**
     * 0x8003：平台按"第一包的流水号 + 包序号"要求补传
     */
    private void onResendRequest(Jt808Link l, LinkBodies.ResendRequest r) {
        List<List<Jt808Message>> groups;
        synchronized (sentMedia) {
            groups = new ArrayList<>(sentMedia.values());
        }
        for (List<Jt808Message> packets : groups) {
            if (!packets.isEmpty() && packets.getFirst().getHeader().getSerialNo() == r.getOriginalSerialNo()) {
                log.info("{} 平台要求补传流水号 {} 的第 {} 包", tag, r.getOriginalSerialNo(), r.getPacketNos());
                l.resend(pick(packets, r.getPacketNos()));
                return;
            }
        }
        log.info("{} 平台要求补传流水号 {}，没有找到这组分包", tag, r.getOriginalSerialNo());
    }

    private static List<Jt808Message> pick(List<Jt808Message> packets, List<Integer> numbers) {
        return numbers.stream().filter(n -> n >= 1 && n <= packets.size()).map(n -> packets.get(n - 1)).toList();
    }

    // ==================== 1078 ====================

    private void onRealtimeRequest(Jt808Link l, Jt808Header h, Jt1078Bodies.RealtimeRequest r) {
        if (!terminal.context().options().video()) {
            l.reply(h, GeneralResponse.UNSUPPORTED);
            return;
        }
        log.info("{} 收到 0x9101：{}", tag, r);
        boolean ok = terminal.media().startLive(r);
        l.reply(h, ok ? GeneralResponse.SUCCESS : GeneralResponse.UNSUPPORTED);
    }

    private void onPlaybackRequest(Jt808Link l, Jt808Header h, Jt1078Bodies.PlaybackRequest r) {
        if (!terminal.context().options().video()) {
            l.reply(h, GeneralResponse.UNSUPPORTED);
            return;
        }
        l.reply(h, GeneralResponse.SUCCESS);
        log.info("{} 收到 0x9201：{}", tag, r);
        terminal.media().startPlayback(r);
    }

    // ==================== 主动安全附件 ====================

    /**
     * 0x9208：平台要报警附件。按报警标识号找回报警，画报警前、中、后三张图，另起连接传到附件服务器
     */
    private void onUploadCommand(Jt808Link l, Jt808Header h, AttachmentBodies.UploadCommand cmd) {
        l.reply(h, GeneralResponse.SUCCESS);
        if (terminal.safety() == null) {
            log.info("{} 收到 0x9208，但没有开启主动安全报警，忽略", tag);
            return;
        }
        SafetyAlarm a = terminal.safety().take(cmd.mark).orElse(null);
        if (a == null) {
            log.warn("{} 0x9208 的报警标识号对不上任何报警：{}", tag, cmd.mark);
            return;
        }
        log.info("{} 收到 0x9208：报警编号 {}，附件服务器 {}:{}", tag, cmd.alarmNo, cmd.host, cmd.tcpPort);
        TerminalProfile p = terminal.profile();
        var ctx = terminal.context();
        boolean dropOne = ThreadLocalRandom.current().nextInt(10) == 0;
        ctx.offload().execute(() -> {
            int ch = a.peripheralId() == ActiveSafetyExtension.EXTRA_DSM ? CameraChannel.DRIVER.no() : CameraChannel.FRONT.no();
            List<AttachmentUploader.LocalFile> files = new ArrayList<>();
            for (int i = 0; i < a.getMark().getAttachmentCount(); i++) {
                byte[] jpeg = Snapshots.jpeg(p.plate(), ch, a.getSpeed(), a.getTime().plusSeconds(i - 1L), i, a.typeName());
                files.add(new AttachmentUploader.LocalFile(ActiveSafetyExtension.fileName(AttachmentBodies.FILE_IMAGE, a, i,
                        cmd.alarmNo, "jpg"), AttachmentBodies.FILE_IMAGE, jpeg));
            }
            new AttachmentUploader(tag, p.phone(), l.version(), cmd, a, files, dropOne, ctx.stats()).start(ctx.bootstrap());
        });
    }

    private static String hex(int id) {
        return String.format("%04X", id);
    }
}
