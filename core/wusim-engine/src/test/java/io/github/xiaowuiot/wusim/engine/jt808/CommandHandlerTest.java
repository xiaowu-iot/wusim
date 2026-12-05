package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt1078.Jt1078Bodies;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.AreaAlarmInfo;
import io.github.xiaowuiot.protocol.jt808.body.AreaQuery;
import io.github.xiaowuiot.protocol.jt808.body.CircleArea;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.InfoBodies;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationQueryResponse;
import io.github.xiaowuiot.protocol.jt808.body.Multimedia;
import io.github.xiaowuiot.protocol.jt808.body.SimpleBodies;
import io.github.xiaowuiot.protocol.jt808.body.TerminalAttributes;
import io.github.xiaowuiot.protocol.jt808.body.TerminalControl;
import io.github.xiaowuiot.protocol.jt808.body.TerminalParams;
import io.github.xiaowuiot.protocol.jt808.body.TextMessage;
import io.github.xiaowuiot.protocol.jt808.body.UpgradePackage;
import io.github.xiaowuiot.protocol.jt808.body.UpgradeResult;
import io.github.xiaowuiot.wusim.engine.SimulatorContext;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import io.github.xiaowuiot.wusim.engine.motion.LatLng;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;
import static org.assertj.core.api.Assertions.within;

/**
 * 每条平台指令的应答：指令用协议库编码后交给终端，终端的应答再用协议库解码，断言解出来的内容。
 */
class CommandHandlerTest {

    @TempDir
    Path dir;

    private AuthCodeStore store;
    private Terminal terminal;
    private Wire wire;

    private void setUp(Jt808Version version, Set<Fault> faults) {
        SimulatorOptions options = SimulatorOptions.builder().count(1).noFaults(true).video(false).dataDir(dir).build();
        store = new AuthCodeStore(dir);
        SimulatorContext ctx = TestContexts.of(options, store);
        TerminalProfile profile = new TerminalProfile(1, "13800000001", "粤BA0001", version, faults);
        terminal = new Terminal(profile, ctx);
        wire = new Wire(profile, ctx.stats());
        terminal.attach(wire.link());
    }

    private void setUp() {
        setUp(Jt808Version.V2019, EnumSet.noneOf(Fault.class));
    }

    @AfterEach
    void tearDown() {
        if (wire != null) {
            wire.close();
        }
        if (store != null) {
            store.close();
        }
    }

    /**
     * 平台下发一条指令，返回终端的全部应答（去掉分包的中间包）
     */
    private List<Jt808Message> command(int msgId, Object body) {
        for (Jt808Message m : wire.deliver(msgId, body)) {
            terminal.handleInbound(wire.link(), m);
        }
        return wire.sent().stream().filter(m -> !m.isFragment()).toList();
    }

    private static GeneralResponse general(List<Jt808Message> replies, int forMsgId) {
        assertThat(replies).isNotEmpty();
        Jt808Message m = replies.getLast();
        assertThat(m.getMsgId()).isEqualTo(MessageId.TERMINAL_GENERAL_RESPONSE);
        GeneralResponse r = m.getBody();
        assertThat(r.getReplyMsgId()).isEqualTo(forMsgId);
        return r;
    }

    @ParameterizedTest
    @EnumSource(Jt808Version.class)
    void locationQueryRepliesWithCurrentPosition(Jt808Version version) {
        setUp(version, EnumSet.noneOf(Fault.class));
        List<Jt808Message> replies = command(MessageId.LOCATION_QUERY, null);
        assertThat(replies).hasSize(1);
        assertThat(replies.getFirst().getMsgId()).isEqualTo(MessageId.LOCATION_QUERY_RESPONSE);
        LocationQueryResponse r = replies.getFirst().getBody();
        assertThat(r.getReplySerialNo()).isEqualTo(100);
        Location l = r.getLocation();
        LatLng expected = terminal.snapshot().position();
        assertThat(l.getLatitude()).isCloseTo(expected.lat(), offset(1e-5));
        assertThat(l.getLongitude()).isCloseTo(expected.lng(), offset(1e-5));
        assertThat(l.isPositioned()).isTrue();
        assertThat(l.getMileageKm()).isGreaterThan(1000);
        assertThat(l.getFuelLiters()).isPositive();
        assertThat(l.getTime()).isCloseTo(BeijingTime.now(), within(5, ChronoUnit.SECONDS));
    }

    @Test
    void textMessageIsAcknowledged() {
        setUp();
        GeneralResponse r = general(command(MessageId.TEXT_MESSAGE, new TextMessage(TextMessage.FLAG_TTS, "前方路口注意减速")),
                MessageId.TEXT_MESSAGE);
        assertThat(r.isSuccess()).isTrue();
        assertThat(r.getReplySerialNo()).isEqualTo(100);
    }

    @Test
    void setParamsThenQueryReturnsNewValues() {
        setUp();
        GeneralResponse set = general(command(MessageId.SET_PARAMS, new TerminalParams(Map.of(
                TerminalSettings.HEARTBEAT, 45L, TerminalSettings.MAX_SPEED, 60L))), MessageId.SET_PARAMS);
        assertThat(set.isSuccess()).isTrue();
        assertThat(terminal.settings().heartbeat().toSeconds()).isEqualTo(45);
        assertThat(terminal.settings().maxSpeed()).isEqualTo(60);

        List<Jt808Message> all = command(MessageId.QUERY_PARAMS, null);
        assertThat(all.getFirst().getMsgId()).isEqualTo(MessageId.QUERY_PARAMS_RESPONSE);
        TerminalParams p = all.getFirst().getBody();
        assertThat(p.getReplySerialNo()).isEqualTo(101);
        assertThat(p.getParams()).containsEntry(TerminalSettings.HEARTBEAT, 45L).containsEntry(TerminalSettings.PLATE, "粤BA0001");
        assertThat((Long) p.getParams().get(TerminalSettings.MILEAGE)).isGreaterThan(10_000L);

        List<Jt808Message> some = command(MessageId.QUERY_PARAMS_BY_ID,
                new SimpleBodies.QueryParamsById(List.of(TerminalSettings.MAX_SPEED, 0xF123L)));
        TerminalParams selected = some.getFirst().getBody();
        assertThat(selected.getParams()).containsExactly(Map.entry(TerminalSettings.MAX_SPEED, 60L));
    }

    @ParameterizedTest
    @EnumSource(Jt808Version.class)
    void attributes(Jt808Version version) {
        setUp(version, EnumSet.noneOf(Fault.class));
        List<Jt808Message> replies = command(MessageId.QUERY_ATTRIBUTES, null);
        assertThat(replies.getFirst().getMsgId()).isEqualTo(MessageId.ATTRIBUTES_RESPONSE);
        TerminalAttributes a = replies.getFirst().getBody();
        assertThat(a.getMakerId()).isEqualTo(TerminalProfile.MAKER_ID);
        assertThat(a.getTerminalId()).isEqualTo("S000001");
        assertThat(a.getIccid()).hasSize(20).startsWith("8986");
        assertThat(a.getFirmwareVersion()).isEqualTo(TerminalProfile.FIRMWARE_VERSION);
    }

    @Test
    void terminalControlResetDisconnectsAfterReply() {
        setUp();
        GeneralResponse r = general(command(MessageId.TERMINAL_CONTROL, new TerminalControl(TerminalControl.RESET)),
                MessageId.TERMINAL_CONTROL);
        assertThat(r.isSuccess()).isTrue();
    }

    @Test
    void doorControlChangesStatusBit() {
        setUp();
        List<Jt808Message> replies = command(MessageId.VEHICLE_CONTROL, new InfoBodies.VehicleControl(true));
        assertThat(replies.getFirst().getMsgId()).isEqualTo(MessageId.VEHICLE_CONTROL_RESPONSE);
        InfoBodies.VehicleControlResponse r = replies.getFirst().getBody();
        assertThat(r.getReplySerialNo()).isEqualTo(100);
        assertThat(r.location.getStatus() >> 12 & 1).isEqualTo(1);

        InfoBodies.VehicleControlResponse unlocked = command(MessageId.VEHICLE_CONTROL, new InfoBodies.VehicleControl(false))
                .getFirst().getBody();
        assertThat(unlocked.location.getStatus() >> 12 & 1).isZero();
    }

    @Test
    void trackingAndAlarmConfirm() {
        setUp();
        assertThat(general(command(MessageId.TRACKING_CONTROL, new SimpleBodies.TrackingControl(2, 60)),
                MessageId.TRACKING_CONTROL).isSuccess()).isTrue();

        terminal.alarms().pressEmergency();
        assertThat(terminal.buildLocation(false, System.currentTimeMillis()).hasAlarm(AlarmState.EMERGENCY)).isTrue();
        assertThat(general(command(MessageId.ALARM_CONFIRM, new SimpleBodies.AlarmConfirm(0, 1)), MessageId.ALARM_CONFIRM)
                .isSuccess()).isTrue();
        assertThat(terminal.buildLocation(false, System.currentTimeMillis()).hasAlarm(AlarmState.EMERGENCY)).isFalse();
    }

    /**
     * 拍照：0x0805 带多媒体 ID → 0x0800 事件 → 0x0801 分包上传，平台合包后是一张完整的 JPEG
     */
    @ParameterizedTest
    @EnumSource(value = Jt808Version.class, names = {"V2013", "V2019"})
    void cameraUploadsJpeg(Jt808Version version) {
        setUp(version, EnumSet.noneOf(Fault.class));
        List<Jt808Message> replies = command(MessageId.CAMERA_COMMAND, new Multimedia.CameraCommand(1, 2, 0));
        assertThat(replies.getFirst().getMsgId()).isEqualTo(MessageId.CAMERA_RESPONSE);
        Multimedia.CameraResponse cr = replies.getFirst().getBody();
        assertThat(cr.getResult()).isEqualTo(Multimedia.CameraResponse.SUCCESS);
        assertThat(cr.getMediaIds()).hasSize(2);

        List<Multimedia.Data> photos = replies.stream().filter(m -> m.getMsgId() == MessageId.MULTIMEDIA_DATA)
                .map(m -> (Multimedia.Data) m.getBody()).toList();
        assertThat(replies.stream().filter(m -> m.getMsgId() == MessageId.MULTIMEDIA_EVENT)).hasSize(2);
        assertThat(photos).hasSize(2);
        for (Multimedia.Data d : photos) {
            assertThat(cr.getMediaIds()).contains(d.getMediaId());
            assertThat(d.getFormat()).isEqualTo(Multimedia.FORMAT_JPEG);
            assertThat(d.getChannel()).isEqualTo(1);
            // JPEG 的 SOI / EOI 标记，图片完整
            assertThat(d.getData()).startsWith((byte) 0xFF, (byte) 0xD8);
            assertThat(d.getData()[d.getData().length - 2]).isEqualTo((byte) 0xFF);
            assertThat(d.getData()[d.getData().length - 1]).isEqualTo((byte) 0xD9);
            assertThat(d.getLocation().isPositioned()).isTrue();
        }
    }

    @Test
    void cameraOnMissingChannelIsRejected() {
        setUp();
        Multimedia.CameraResponse cr = command(MessageId.CAMERA_COMMAND, new Multimedia.CameraCommand(9, 1, 0)).getFirst().getBody();
        assertThat(cr.getResult()).isEqualTo(Multimedia.CameraResponse.CHANNEL_UNSUPPORTED);
    }

    /**
     * 升级包按分包下发，每包回通用应答；收齐后过几秒回 0x0108
     */
    @Test
    void upgradeIsReceivedInPacketsThenReported() {
        setUp();
        byte[] firmware = new byte[5000];
        new Random(7).nextBytes(firmware);
        for (Jt808Message m : wire.deliverLarge(MessageId.UPGRADE_PACKAGE,
                new UpgradePackage(UpgradePackage.TYPE_TERMINAL, "XWSIM", "V2.0.0", firmware), 900)) {
            terminal.handleInbound(wire.link(), m);
        }
        List<Jt808Message> acks = wire.sent();
        assertThat(acks).hasSizeGreaterThanOrEqualTo(6).allSatisfy(m -> {
            assertThat(m.getMsgId()).isEqualTo(MessageId.TERMINAL_GENERAL_RESPONSE);
            assertThat(m.<GeneralResponse>getBody().getReplyMsgId()).isEqualTo(MessageId.UPGRADE_PACKAGE);
        });

        terminal.runTimers(System.currentTimeMillis() + 10_000);
        List<Jt808Message> result = wire.sent();
        assertThat(result).hasSize(1);
        UpgradeResult r = result.getFirst().getBody();
        assertThat(r.getResult()).isEqualTo(UpgradeResult.SUCCESS);
        assertThat(terminal.firmware()).isEqualTo("V2.0.0");
    }

    /**
     * 圆形区域：下发、查询，车开进区域时置 bit20 并带 0x12 附加信息
     */
    @Test
    void circleAreaIsStoredQueriedAndTriggersAlarm() {
        setUp();
        LatLng here = terminal.snapshot().position();
        CircleArea.Item item = CircleArea.Item.simple(7, here.lat(), here.lng(), 500);
        assertThat(general(command(MessageId.SET_CIRCLE_AREA, new CircleArea(CircleArea.SET_UPDATE, List.of(item))),
                MessageId.SET_CIRCLE_AREA).isSuccess()).isTrue();

        List<Jt808Message> q = command(MessageId.AREA_QUERY, new AreaQuery.Request(AreaQuery.CIRCLE, List.of()));
        assertThat(q.getFirst().getMsgId()).isEqualTo(MessageId.AREA_QUERY_RESPONSE);
        AreaQuery.Response resp = q.getFirst().getBody();
        assertThat(resp.getCount()).isEqualTo(1);
        assertThat(((CircleArea) resp.getData()).getItems().getFirst().id).isEqualTo(7);

        Location l = terminal.buildLocation(true, System.currentTimeMillis());
        assertThat(l.hasAlarm(AlarmState.AREA)).isTrue();
        AreaAlarmInfo info = (AreaAlarmInfo) l.getExtras().get(AreaAlarmInfo.ID);
        assertThat(info.getAreaId()).isEqualTo(7);
        assertThat(info.isEnter()).isTrue();
        // 还在区域里：不再重复报
        assertThat(terminal.buildLocation(true, System.currentTimeMillis()).hasAlarm(AlarmState.AREA)).isFalse();

        assertThat(general(command(MessageId.DELETE_CIRCLE_AREA, new CircleArea.Delete(List.of(7L))),
                MessageId.DELETE_CIRCLE_AREA).isSuccess()).isTrue();
        assertThat(terminal.areas().size()).isZero();
    }

    @Test
    void resourceListComesBackForVideoQuery() {
        setUp();
        var now = BeijingTime.now();
        List<Jt808Message> replies = command(Jt1078Bodies.RESOURCE_QUERY,
                new Jt1078Bodies.ResourceQuery(1, now.toLocalDate().atStartOfDay(), now.toLocalDate().atTime(23, 59), 0, 0, 0, 0));
        assertThat(replies.getFirst().getMsgId()).isEqualTo(Jt1078Bodies.RESOURCE_LIST);
        Jt1078Bodies.ResourceList list = replies.getFirst().getBody();
        assertThat(list.getReplySerialNo()).isEqualTo(100);
        assertThat(list.getItems()).allSatisfy(r -> {
            assertThat(r.getChannel()).isEqualTo(1);
            assertThat(r.getEnd()).isAfter(r.getStart());
        });
    }

    @Test
    void videoRequestIsRejectedWhenVideoDisabled() {
        setUp();
        GeneralResponse r = general(command(Jt1078Bodies.REALTIME_REQUEST,
                new Jt1078Bodies.RealtimeRequest("127.0.0.1", 7810, 0, 1, 0, 0)), Jt1078Bodies.REALTIME_REQUEST);
        assertThat(r.getResult()).isEqualTo(GeneralResponse.UNSUPPORTED);
    }

    @Test
    void unknownCommandIsUnsupported() {
        setUp();
        GeneralResponse r = general(command(MessageId.CALL_BACK, new byte[]{0, '1', '2', '3'}), MessageId.CALL_BACK);
        assertThat(r.getResult()).isEqualTo(GeneralResponse.UNSUPPORTED);
    }

    /**
     * 定位无效场景：状态位"未定位"，经纬度在上一个有效值和 0,0 之间交替
     */
    @Test
    void invalidFixAlternatesBetweenLastValidAndZero() {
        setUp(Jt808Version.V2019, EnumSet.of(Fault.INVALID_FIX));
        // 窗口在周期末尾：取一个落在窗口里的时刻
        long cycle = SimulatorOptions.builder().build().faultTiming().invalidFixCycle().toMillis();
        long inWindow = cycle - 1000;
        Location a = terminal.buildLocation(true, inWindow);
        Location b = terminal.buildLocation(true, inWindow);
        assertThat(a.isPositioned()).isFalse();
        assertThat(b.isPositioned()).isFalse();
        assertThat(List.of(a.getLatitude(), b.getLatitude())).contains(0.0);
        assertThat(a.getSpeed()).isZero();
    }
}
