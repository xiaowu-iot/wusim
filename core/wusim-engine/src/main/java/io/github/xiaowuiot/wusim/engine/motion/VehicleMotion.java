package io.github.xiaowuiot.wusim.engine.motion;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * 一台车的运动学模型：沿道路折线在两端之间往返，速度跟着道路限速、弯道、红绿灯、拥堵走，到站熄火装卸，
 * 里程、油量、连续驾驶时间跟着变。
 * <p>
 * 模型故意做得"像真车"而不是"像随机数"：
 * <ul>
 *   <li>加速度有上限且随车速降低（起步 1.2 ~ 1.8 m/s²，高速时只剩三分之一），计划内刹车 2 m/s²，最急 3.5 m/s²；</li>
 *   <li>往前看一个刹车距离：前方有弯、限速变低、红灯、终点，提前按刹车减速度减下来，不会到了才急停；</li>
 *   <li>平时开到限速的 82% ~ 92%（每台车不同），速度在目标附近慢慢波动；偶尔超速几十秒，偶尔遇到拥堵走走停停；</li>
 *   <li>红灯只在城市道路上有（高速、快速路没有），到终点先怠速再熄火装卸，开出前先热车；</li>
 *   <li>连续开了一个半小时以上，到站后休息够 0x0059 规定的时间才走，正常的车不会触发疲劳驾驶。</li>
 * </ul>
 * 位置永远在折线上（按里程插值），里程就是一步一步实际走过的距离之和。
 * <p>
 * 不是线程安全的，只在所属车辆的线程里推进；别的线程要读状态用 {@link #snapshot()}。
 */
public final class VehicleMotion {

    public enum Phase {
        /** 行驶中（含拥堵里走走停停） */
        DRIVING("行驶"),
        /** 车停着、ACC 开：等红灯、到站后熄火前、开出前热车 */
        WAITING("等待"),
        /** 熄火停车：ACC 关 */
        PARKED("停车");

        private final String label;

        Phase(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 起步加速度上限 m/s²，每台车在 1.2 ~ 这个值之间 */
    static final double MAX_ACCEL = 1.8;
    /** 计划内刹车（前方弯道、限速变低、红灯、到站）的减速度 m/s² */
    static final double BRAKE = 2.0;
    /** 刹车减速度上限 m/s²：来不及时也只是一脚重刹，不会瞬间停住 */
    static final double HARD_BRAKE = 3.5;
    /** 0x0059 最小休息时间的默认值：熄火休息满这么久，连续驾驶时间清零 */
    public static final Duration DEFAULT_MIN_REST = Duration.ofMinutes(20);
    /** 连续驾驶超过这么久，到站后休息够最小休息时间再走 */
    static final double REST_AFTER_SECONDS = 1.5 * 3600;
    /** 怠速油耗：每小时 0.8 L */
    static final double IDLE_FUEL_PER_SECOND = 0.8 / 3600;
    /** 离停车点这么近就算到了（米） */
    static final double STOP_MARGIN = 1.0;
    /** 限速达到 80 km/h 的是高速、快速路：没有红绿灯，不临时停车 */
    static final double EXPRESSWAY_LIMIT = 80 / 3.6 - 0.01;
    /** 城市道路：限速不超过 60 km/h */
    static final double URBAN_LIMIT = 60 / 3.6 + 0.01;
    /** 平均每开多少秒遇到一次拥堵、超速一次（按行驶时间的指数分布） */
    static final double CONGESTION_EVERY = 40 * 60;
    static final double SPEEDING_EVERY = 60 * 60;

    private final Polyline route;
    private final RandomGenerator random;
    private final boolean nonstop;
    private final double minRest;
    /** 平时开到限速的几成 */
    private final double pace;
    /** 起步加速度 m/s² */
    private final double launchAccel;
    private final double fuelPerMeter;
    private final double tankLiters;

    private double offset;
    private int direction;
    /** m/s */
    private double speed;
    private double heading;
    private Phase phase = Phase.DRIVING;
    private double phaseLeft;
    /** 这次等待结束后接着熄火停多少秒，0 表示等完直接开 */
    private double parkAfterWait;
    /** 下一个红灯的位置（沿路线的米数），NaN 表示到终点前没有 */
    private double lightAt = Double.NaN;
    /** 要靠边休息的位置和时长，NaN 表示没有 */
    private double pullOverAt = Double.NaN;
    private double pullOverSeconds;
    private double mileageMeters;
    private double fuelLiters;
    private double continuousDriving;
    private double resting;
    private double clock;
    /** 速度在目标附近的相对波动：一阶自回归，慢慢变，不是每秒乱跳 */
    private double wave;
    private double untilCongestion;
    private double congestionLeft;
    private double congestionKmh;
    private double untilSpeeding;
    private double speedingLeft;
    private double speedingFactor;
    private double burstLeft;
    private double burstKmh;

    public VehicleMotion(Polyline route, RandomGenerator random) {
        this(route, random, false, DEFAULT_MIN_REST);
    }

    /**
     * @param nonstop 到站不熄火、不主动休息（疲劳驾驶场景）
     * @param minRest 熄火休息满多久连续驾驶时间清零（终端参数 0x0059）
     */
    public VehicleMotion(Polyline route, RandomGenerator random, boolean nonstop, Duration minRest) {
        this.route = route;
        this.random = random;
        this.nonstop = nonstop;
        this.minRest = minRest.toMillis() / 1000.0;
        this.pace = 0.82 + random.nextDouble() * 0.1;
        this.launchAccel = 1.2 + random.nextDouble() * (MAX_ACCEL - 1.2);
        // 百公里 9 ~ 14 L：轻卡、厢式货车的水平
        this.fuelPerMeter = (9 + random.nextDouble() * 5) / 100_000;
        this.tankLiters = 60 + random.nextInt(4) * 20;
        this.mileageMeters = (10_000 + random.nextInt(190_000)) * 1000.0;
        this.fuelLiters = tankLiters * (0.4 + random.nextDouble() * 0.5);
        this.offset = random.nextDouble() * route.length();
        this.direction = random.nextBoolean() ? 1 : -1;
        this.untilCongestion = exponential(CONGESTION_EVERY);
        this.untilSpeeding = exponential(SPEEDING_EVERY);
        // 一上来就在路上跑：初速度取当前路况允许的速度
        this.speed = Math.min(target(segment()) * 0.8, allowedAhead(400, 1));
        this.heading = currentBearing();
        placeLight(offset + direction * (speed * speed / (2 * BRAKE) + 50));
    }

    /**
     * 接着上次运行的状态开：同一条路线才接，否则返回 false 保持新车状态。接上后车停在原地，热车后开出
     */
    public boolean restore(VehicleState s) {
        if (!s.route().equals(route.name()) || s.offset() < 0 || s.offset() > route.length() || Math.abs(s.direction()) != 1
                || s.mileageMeters() < 0) {
            return false;
        }
        offset = s.offset();
        direction = s.direction();
        mileageMeters = s.mileageMeters();
        fuelLiters = Math.clamp(s.energy(), 0, tankLiters);
        speed = 0;
        heading = currentBearing();
        waitThen(30 + random.nextInt(60), 0);
        placeLight(offset);
        return true;
    }

    /**
     * 要存档的状态，能量是油量
     */
    public VehicleState state() {
        return new VehicleState(route.name(), offset, direction, mileageMeters, fuelLiters);
    }

    /**
     * 往前推进 seconds 秒。按不超过 1 秒的步长积分，长时间没推进（比如断网补传）也不会一步跳过路口
     */
    public void advance(double seconds) {
        double left = seconds;
        while (left > 1e-9) {
            double dt = Math.min(1.0, left);
            step(dt);
            left -= dt;
        }
    }

    /**
     * 冲一次速：下次行驶时以 kmh 开 seconds 秒，期间不管道路限速、闯红灯，弯道和终点照样减速（超速场景）
     */
    public void burst(double kmh, double seconds) {
        this.burstKmh = kmh;
        this.burstLeft = seconds;
    }

    public boolean bursting() {
        return burstLeft > 0;
    }

    /**
     * 找地方靠边熄火休息 seconds 秒：按正常刹车距离在前方停下（疲劳驾驶场景，司机被提醒后休息）
     */
    public void pullOver(double seconds) {
        if (resting()) {
            return;
        }
        pullOverSeconds = seconds;
        double at = offset + direction * (speed * speed / (2 * BRAKE) + 30 + random.nextInt(50));
        pullOverAt = Math.clamp(at, 0.0, route.length());
    }

    /**
     * 正在熄火停车，或者已经决定靠边休息
     */
    public boolean resting() {
        return phase == Phase.PARKED || !Double.isNaN(pullOverAt);
    }

    /**
     * 熄火停车时至少再停 seconds 秒（新能源车充电没充完不走）
     */
    public void holdParked(double seconds) {
        if (phase == Phase.PARKED) {
            phaseLeft = Math.max(phaseLeft, seconds);
        }
    }

    private void step(double dt) {
        clock += dt;
        switch (phase) {
            case PARKED -> {
                speed = 0;
                resting += dt;
                if (resting >= minRest) {
                    continuousDriving = 0;
                }
                phaseLeft -= dt;
                if (phaseLeft <= 0) {
                    // 开出前热车
                    waitThen(30 + random.nextInt(60), 0);
                }
            }
            case WAITING -> {
                speed = 0;
                idle(dt);
                phaseLeft -= dt;
                if (phaseLeft <= 0) {
                    if (parkAfterWait > 0) {
                        park(parkAfterWait);
                    } else {
                        phase = Phase.DRIVING;
                    }
                }
            }
            case DRIVING -> drive(dt);
        }
        fuelLiters = Math.max(0, fuelLiters);
    }

    private void idle(double dt) {
        continuousDriving += dt;
        resting = 0;
        fuelLiters -= IDLE_FUEL_PER_SECOND * dt;
    }

    private void drive(double dt) {
        idle(dt);
        updateEpisodes(dt);
        // 想开的速度降下来时按计划刹车，不急刹；前方的弯、红灯、终点是硬约束，来不及时最多重刹
        double desired = Math.min(Math.max(target(segment()), speed - BRAKE * dt),
                allowedAhead(speed * speed / (2 * BRAKE) + 60, dt));
        speed = Math.max(0, speed + Math.clamp(desired - speed, -HARD_BRAKE * dt, accelAt(speed) * dt));
        double toStop = toStop();
        double move = Math.min(speed * dt, toStop);
        offset = Math.clamp(offset + direction * move, 0.0, route.length());
        mileageMeters += move;
        fuelLiters -= fuelPerMeter * move;
        if (move > 0.01) {
            heading = currentBearing();
        }
        if (toStop - move <= STOP_MARGIN) {
            arrive();
        }
    }

    /**
     * 速度波动、拥堵、偶尔超速、冲速计时，只在行驶时推进
     */
    private void updateEpisodes(double dt) {
        // 时间常数 45 秒、标准差 3%
        double k = Math.exp(-dt / 45);
        wave = wave * k + 0.03 * Math.sqrt(1 - k * k) * random.nextGaussian();
        if (congestionLeft > 0) {
            congestionLeft -= dt;
        } else if ((untilCongestion -= dt) <= 0) {
            untilCongestion = exponential(CONGESTION_EVERY);
            congestionLeft = 120 + random.nextInt(360);
            congestionKmh = 10 + random.nextInt(20);
        }
        if (speedingLeft > 0) {
            speedingLeft -= dt;
        } else if ((untilSpeeding -= dt) <= 0) {
            untilSpeeding = exponential(SPEEDING_EVERY);
            speedingLeft = 20 + random.nextInt(40);
            speedingFactor = 1.1 + random.nextDouble() * 0.15;
        }
        if (burstLeft > 0) {
            burstLeft -= dt;
            if (burstLeft <= 0) {
                // 冲速期间闯过去的红灯不算，下一个红灯至少留出刹车距离，否则冲速一结束就急刹
                placeLight(offset + direction * (speed * speed / (2 * BRAKE) + 50));
            }
        }
    }

    /**
     * 在这个路段上想开的速度 m/s
     */
    private double target(int segment) {
        if (burstLeft > 0) {
            return burstKmh / 3.6;
        }
        double v = route.limit(segment) * limitFactor();
        if (congestionLeft > 0) {
            // 走走停停：大约一分钟一个来回，四成时间停着
            double stopAndGo = Math.max(0, (0.3 + Math.sin(clock / 9.5)) / 1.3);
            v = Math.min(v, congestionKmh / 3.6 * stopAndGo);
        }
        return v;
    }

    /**
     * 平时开到限速的几成：超速时按超速的倍数，否则按自己的习惯加上慢波动
     */
    private double limitFactor() {
        return speedingLeft > 0 ? speedingFactor : pace * (1 + wave);
    }

    /**
     * 前方 horizon 米内的弯道、限速变低的路段、停车点，按计划刹车能来得及的最大速度
     */
    private double allowedAhead(double horizon, double dt) {
        double allowed = approach(0, toStop() - STOP_MARGIN, dt);
        int last = route.points().size() - 1;
        int seg = segment();
        double current = route.limit(seg);
        for (int v = direction > 0 ? seg + 1 : seg; v > 0 && v < last; v += direction) {
            double dist = Math.abs(route.distanceAt(v) - offset);
            if (dist > horizon) {
                break;
            }
            double cap = route.cornerSpeed(v);
            // 过了拐点 v 之后的路段限速变低（下高速、进城区），提前减下来；冲速时不管限速
            double next = route.limit(direction > 0 ? v : v - 1);
            if (next < current && burstLeft <= 0) {
                cap = Math.min(cap, next * limitFactor());
            }
            if (cap < Double.POSITIVE_INFINITY) {
                allowed = Math.min(allowed, approach(cap, dist, dt));
            }
        }
        return allowed;
    }

    /**
     * 还剩 dist 米、到那里要降到 vc 时现在最多能开多快。按步长离散地算：以 v 走一步后每步减 a = BRAKE·dt，
     * 总共还要走 (v² − vc²) / (2·BRAKE) + v·dt / 2；直接用连续公式的话，1 秒的步长下会多走半步，最后只能急刹
     */
    private static double approach(double vc, double dist, double dt) {
        double a = BRAKE * dt;
        return -a / 2 + Math.sqrt(a * a / 4 + vc * vc + 2 * BRAKE * Math.max(0, dist));
    }

    /**
     * 到下一个停车点的距离：终点、红灯（冲速时不停）、靠边休息的位置
     */
    private double toStop() {
        double d = direction > 0 ? route.length() - offset : offset;
        if (!Double.isNaN(lightAt) && burstLeft <= 0) {
            d = Math.min(d, (lightAt - offset) * direction);
        }
        if (!Double.isNaN(pullOverAt)) {
            d = Math.min(d, (pullOverAt - offset) * direction);
        }
        return Math.max(0, d);
    }

    /**
     * 到了停车点：终点掉头、熄火装卸；靠边休息；红灯等灯，城市道路上偶尔临时停车装卸
     */
    private void arrive() {
        // 车速不在这里清零：这一秒最后还在往停车线上挪，下一秒（等待阶段）才停稳，速度曲线不会一下掉到 0
        double end = direction > 0 ? route.length() : 0;
        boolean routeEnd = Math.abs(end - offset) <= STOP_MARGIN + 1e-9;
        boolean rest = !Double.isNaN(pullOverAt) && (routeEnd || Math.abs(pullOverAt - offset) <= STOP_MARGIN + 1e-9);
        if (routeEnd) {
            // 停在端点上，不留一点零头，掉头后从端点出发
            mileageMeters += Math.abs(end - offset);
            offset = end;
            direction = -direction;
        }
        if (rest) {
            pullOverAt = Double.NaN;
            waitThen(5 + random.nextInt(10), pullOverSeconds);
        } else if (routeEnd) {
            endOfTrip();
        } else if (!nonstop && route.limit(segment()) < URBAN_LIMIT && random.nextDouble() < 0.04) {
            waitThen(5 + random.nextInt(10), 180 + random.nextInt(420));
        } else {
            waitThen(15 + random.nextInt(60), 0);
        }
        placeLight(offset);
    }

    /**
     * 到终点：怠速一会儿后熄火装卸，多数 3 ~ 10 分钟，两成 10 ~ 20 分钟，一成 20 ~ 40 分钟（吃饭、排队）；
     * 连续开得久了停够最小休息时间再多停几分钟。一直不停车的车怠速一会儿就掉头
     */
    private void endOfTrip() {
        if (nonstop) {
            waitThen(15 + random.nextInt(25), 0);
            return;
        }
        double park;
        double r = random.nextDouble();
        if (continuousDriving >= REST_AFTER_SECONDS) {
            park = minRest + random.nextInt(600);
        } else if (r < 0.1) {
            park = 1200 + random.nextInt(1200);
        } else if (r < 0.3) {
            park = 600 + random.nextInt(600);
        } else {
            park = 180 + random.nextInt(420);
        }
        waitThen(20 + random.nextInt(20), park);
    }

    private void waitThen(double seconds, double park) {
        phase = Phase.WAITING;
        phaseLeft = seconds;
        parkAfterWait = park;
    }

    private void park(double seconds) {
        phase = Phase.PARKED;
        phaseLeft = seconds;
        parkAfterWait = 0;
        if (fuelLiters < tankLiters * 0.25) {
            fuelLiters = tankLiters * (0.9 + random.nextDouble() * 0.1);
        }
    }

    /**
     * 从 from 往前找下一个红灯：每隔 400 ~ 1800 米一个，落在高速、快速路上的跳过
     */
    private void placeLight(double from) {
        double d = from;
        while (true) {
            d += direction * (400 + random.nextInt(1400));
            if (d <= 0 || d >= route.length()) {
                lightAt = Double.NaN;
                return;
            }
            if (route.limit(route.segmentAt(d, direction)) < EXPRESSWAY_LIMIT) {
                lightAt = d;
                return;
            }
        }
    }

    /**
     * 当前车速下能用的加速度：车越快越小（发动机功率有限），最低剩三分之一出头
     */
    private double accelAt(double v) {
        return launchAccel * Math.max(0.35, 1 - v / 40);
    }

    private double exponential(double mean) {
        return -Math.log(1 - random.nextDouble()) * mean;
    }

    private int segment() {
        return route.segmentAt(offset, direction);
    }

    private double currentBearing() {
        double b = route.bearing(segment());
        return direction > 0 ? b : GeoMath.normalize(b + 180);
    }

    public MotionSnapshot snapshot() {
        return new MotionSnapshot(route.locate(offset).point(), Math.round(speed * 3.6 * 10) / 10.0,
                (int) Math.round(heading) % 360, mileageMeters / 1000, Math.round(fuelLiters * 10) / 10.0,
                phase != Phase.PARKED, phase, Math.round(continuousDriving), route.name());
    }

    public Phase phase() {
        return phase;
    }

    public double speedKmh() {
        return speed * 3.6;
    }

    public double offset() {
        return offset;
    }

    public int direction() {
        return direction;
    }

    public double mileageMeters() {
        return mileageMeters;
    }

    public Polyline route() {
        return route;
    }
}
