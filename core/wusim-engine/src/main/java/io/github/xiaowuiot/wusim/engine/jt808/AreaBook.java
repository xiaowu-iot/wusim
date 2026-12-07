package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.body.Area;
import io.github.xiaowuiot.protocol.jt808.body.AreaAlarmInfo;
import io.github.xiaowuiot.protocol.jt808.body.AreaQuery;
import io.github.xiaowuiot.protocol.jt808.body.CircleArea;
import io.github.xiaowuiot.protocol.jt808.body.Jt808Body;
import io.github.xiaowuiot.protocol.jt808.body.PolygonArea;
import io.github.xiaowuiot.protocol.jt808.body.RectangleArea;
import io.github.xiaowuiot.protocol.jt808.body.Route;
import io.github.xiaowuiot.wusim.engine.motion.LatLng;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 终端里存着的电子围栏（0x8600 ~ 0x8608）。
 * <p>
 * 和真实终端一样，围栏下发后由终端自己判断进出：车开进、开出区域时置报警位 bit20 并带上附加信息 0x12，
 * 平台不用自己算也能收到进出区域报警。路线（0x8606）只记录，按"在不在路段走廊里"判断进出。
 */
public final class AreaBook {

    /** 类型 + ID → 区域，同一类型里 ID 唯一，不同类型可以重号 */
    private final Map<String, Area> areas = new LinkedHashMap<>();
    private final Map<Long, Route> routes = new LinkedHashMap<>();
    private final Set<String> inside = new HashSet<>();

    /**
     * 设置区域。设置属性：0 更新（先清空这一类再添加）、1 追加、2 修改（同 ID 覆盖）
     */
    public void set(int type, int setType, Collection<? extends Area> items) {
        if (setType == CircleArea.SET_UPDATE) {
            removeType(type);
        }
        for (Area a : items) {
            areas.put(a.key(), a);
        }
    }

    /**
     * 删除区域，ID 列表为空表示删除这一类的全部
     */
    public void remove(int type, List<Long> ids) {
        if (ids.isEmpty()) {
            removeType(type);
            return;
        }
        for (Long id : ids) {
            areas.remove(type + ":" + id);
            inside.remove(type + ":" + id);
        }
    }

    private void removeType(int type) {
        String prefix = type + ":";
        areas.keySet().removeIf(k -> k.startsWith(prefix));
        inside.removeIf(k -> k.startsWith(prefix));
    }

    public void setRoute(Route r) {
        routes.put(r.getId(), r);
    }

    public void removeRoutes(List<Long> ids) {
        if (ids.isEmpty()) {
            routes.clear();
            inside.removeIf(k -> k.startsWith(AreaAlarmInfo.ROUTE + ":"));
            return;
        }
        for (Long id : ids) {
            routes.remove(id);
            inside.remove(AreaAlarmInfo.ROUTE + ":" + id);
        }
    }

    /**
     * 更新车在各区域里的状态，返回这一次进出的第一个区域（要报给平台的才算：区域属性里开了进 / 出区域报警给平台）
     */
    public Optional<AreaAlarmInfo> update(LatLng p, LocalDateTime t) {
        AreaAlarmInfo first = null;
        for (Area a : areas.values()) {
            if (!a.activeAt(t)) {
                continue;
            }
            AreaAlarmInfo e = transition(a.key(), a.type(), a.id(), a.contains(p.lat(), p.lng()), a.attr());
            if (first == null) {
                first = e;
            }
        }
        for (Route r : routes.values()) {
            if (!r.activeAt(t)) {
                continue;
            }
            AreaAlarmInfo e = transition(AreaAlarmInfo.ROUTE + ":" + r.getId(), AreaAlarmInfo.ROUTE, r.getId(),
                    r.segmentAt(p.lat(), p.lng()) >= 0, r.getAttr());
            if (first == null) {
                first = e;
            }
        }
        return Optional.ofNullable(first);
    }

    private AreaAlarmInfo transition(String key, int type, long id, boolean in, int attr) {
        boolean was = inside.contains(key);
        if (in == was) {
            return null;
        }
        if (in) {
            inside.add(key);
        } else {
            inside.remove(key);
        }
        int wanted = in ? Area.ATTR_ENTER_TO_PLATFORM : Area.ATTR_EXIT_TO_PLATFORM;
        return (attr & wanted) != 0 ? new AreaAlarmInfo(type, id, in ? AreaAlarmInfo.ENTER : AreaAlarmInfo.EXIT) : null;
    }

    /**
     * 0x8608 查询区域：按类型和 ID 列出终端里存着的区域，数据部分的格式和设置区域的消息体一样
     */
    public AreaQuery.Response query(AreaQuery.Request q, Jt808Header header) {
        List<Long> ids = q.getIds();
        return switch (q.getType()) {
            case AreaQuery.CIRCLE -> {
                List<CircleArea.Item> items = select(CircleArea.Item.class, AreaAlarmInfo.CIRCLE, ids);
                yield new AreaQuery.Response(q.getType(), items.size(), new CircleArea(CircleArea.SET_UPDATE, items));
            }
            case AreaQuery.RECTANGLE -> {
                List<RectangleArea.Item> items = select(RectangleArea.Item.class, AreaAlarmInfo.RECTANGLE, ids);
                yield new AreaQuery.Response(q.getType(), items.size(), new RectangleArea(CircleArea.SET_UPDATE, items));
            }
            case AreaQuery.POLYGON -> {
                // 多边形、路线一条消息体只装一个，多个就首尾相接
                List<PolygonArea> items = select(PolygonArea.class, AreaAlarmInfo.POLYGON, ids);
                yield new AreaQuery.Response(q.getType(), items.size(), concat(items, header));
            }
            case AreaQuery.ROUTE -> {
                List<Route> items = routes.values().stream().filter(r -> ids.isEmpty() || ids.contains(r.getId())).toList();
                yield new AreaQuery.Response(q.getType(), items.size(), concat(items, header));
            }
            default -> new AreaQuery.Response(q.getType(), 0, new byte[0]);
        };
    }

    private <T> List<T> select(Class<T> type, int areaType, List<Long> ids) {
        List<T> list = new ArrayList<>();
        for (Area a : areas.values()) {
            if (a.type() == areaType && type.isInstance(a) && (ids.isEmpty() || ids.contains(a.id()))) {
                list.add(type.cast(a));
            }
        }
        return list;
    }

    private static byte[] concat(List<? extends Jt808Body> bodies, Jt808Header header) {
        ByteBuf buf = Unpooled.buffer();
        try {
            for (Jt808Body b : bodies) {
                b.encode(buf, header);
            }
            return ByteBufUtil.getBytes(buf);
        } finally {
            buf.release();
        }
    }

    public int size() {
        return areas.size() + routes.size();
    }
}
