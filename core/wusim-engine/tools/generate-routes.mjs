#!/usr/bin/env node
/*
 * 生成模拟器的内置路线：按行程文件里的起终点向 OSRM 请求驾车路线，得到沿真实道路的轨迹和每段路的通行速度，
 * 换算成道路限速、抽稀后写成模拟器读的路线文件。只在换城市、加路线时跑一次，模拟器运行时完全离线。
 *
 * 用法（在 core/wusim-engine 目录下，Node 18 以上，不需要装依赖）：
 *   node tools/generate-routes.mjs [行程文件] [输出文件]
 *   默认：tools/shenzhen.trips → src/main/resources/routes/shenzhen.routes
 * 环境变量 OSRM_URL 可以换成自己部署的 OSRM（默认公共演示服务，请求之间留间隔，别拿它跑大批量）。
 *
 * 路线文件格式（每条路线三行，坐标 WGS-84，和 OpenStreetMap、终端 GNSS 模块一致）：
 *   route 路线名
 *   limits 0:60 57:100 230:60       从第几个点开始、限速多少 km/h
 *   polyline <polyline6 编码的点串>
 */
import { readFile, writeFile } from 'node:fs/promises';

const OSRM = (process.env.OSRM_URL ?? 'https://router.project-osrm.org').replace(/\/$/, '');
/** 抽稀容差（米）：路面宽度以内，轨迹画出来和道路重合 */
const TOLERANCE_M = 2.5;
/** 同一限速至少连续这么长（米），更短的是路口、匝道上的速度波动，并入相邻路段 */
const MIN_RUN_M = 300;
/** 两次请求之间的间隔：公共演示服务要客气点 */
const DELAY_MS = 1500;

const [tripsFile = 'tools/shenzhen.trips', outFile = 'src/main/resources/routes/shenzhen.routes'] = process.argv.slice(2);

/**
 * OSRM 估算的通行速度（km/h）→ 道路限速。OSRM 的驾车配置按道路等级给速度：高速 90、快速路 85、主干道 65、
 * 次干道 55、支路 40、小区道路 25，按这个分档对应到国内常见的限速
 */
function limitOf(kmh) {
    if (kmh >= 82) return 100;
    if (kmh >= 72) return 80;
    if (kmh >= 52) return 60;
    if (kmh >= 33) return 50;
    return 30;
}

function parseTrips(text) {
    return text.split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith('#')).map((line, i) => {
        const [name, ...points] = line.split('|').map(s => s.trim());
        if (!name || points.length < 2) throw new Error(`第 ${i + 1} 条行程至少要有名称、起点、终点：${line}`);
        return {
            name, points: points.map(p => {
                const [lat, lng] = p.split(',').map(Number);
                if (!Number.isFinite(lat) || !Number.isFinite(lng)) throw new Error(`坐标格式不对，应为 纬度,经度：${p}`);
                return [lat, lng];
            })
        };
    });
}

async function fetchRoute(points) {
    const coords = points.map(([lat, lng]) => `${lng},${lat}`).join(';');
    const url = `${OSRM}/route/v1/driving/${coords}?overview=full&geometries=polyline6&annotations=speed,distance`;
    const res = await fetch(url, { headers: { 'User-Agent': 'wusim route generator' } });
    if (!res.ok) throw new Error(`OSRM 返回 HTTP ${res.status}`);
    const body = await res.json();
    if (body.code !== 'Ok') throw new Error(`OSRM 返回 ${body.code}：${body.message ?? ''}`);
    const r = body.routes[0];
    const coordinates = decode(r.geometry);
    const speeds = r.legs.flatMap(l => l.annotation.speed);
    if (coordinates.length !== speeds.length + 1) {
        throw new Error(`轨迹点数 ${coordinates.length} 和路段数 ${speeds.length} 对不上`);
    }
    return { coordinates, speeds, distance: r.distance };
}

function decode(str, precision = 1e6) {
    const out = [];
    let i = 0, lat = 0, lng = 0;
    while (i < str.length) {
        const delta = () => {
            let shift = 0, result = 0, b;
            do {
                b = str.charCodeAt(i++) - 63;
                result |= (b & 0x1f) << shift;
                shift += 5;
            } while (b >= 0x20);
            return result & 1 ? ~(result >> 1) : result >> 1;
        };
        lat += delta();
        lng += delta();
        out.push([lat / precision, lng / precision]);
    }
    return out;
}

function encode(points, precision = 1e6) {
    let out = '', pLat = 0, pLng = 0;
    const put = v => {
        let n = v < 0 ? ~(v << 1) : v << 1;
        while (n >= 0x20) {
            out += String.fromCharCode((0x20 | (n & 0x1f)) + 63);
            n >>= 5;
        }
        out += String.fromCharCode(n + 63);
    };
    for (const [lat, lng] of points) {
        const iLat = Math.round(lat * precision), iLng = Math.round(lng * precision);
        put(iLat - pLat);
        put(iLng - pLng);
        pLat = iLat;
        pLng = iLng;
    }
    return out;
}

function distance(a, b) {
    const rad = Math.PI / 180;
    const dLat = (b[0] - a[0]) * rad, dLng = (b[1] - a[1]) * rad;
    const h = Math.sin(dLat / 2) ** 2 + Math.cos(a[0] * rad) * Math.cos(b[0] * rad) * Math.sin(dLng / 2) ** 2;
    return 2 * 6371008.8 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/**
 * 按限速分段，太短的段并入限速最接近的相邻段，最后合并相邻的同限速段
 */
function speedRuns(coordinates, speeds) {
    let runs = [];
    speeds.forEach((s, i) => {
        const limit = limitOf(s * 3.6);
        const len = distance(coordinates[i], coordinates[i + 1]);
        const last = runs.at(-1);
        if (last && last.limit === limit) {
            last.end = i + 1;
            last.len += len;
        } else {
            runs.push({ limit, start: i, end: i + 1, len });
        }
    });
    while (runs.length > 1) {
        let k = -1;
        runs.forEach((r, i) => {
            if (r.len < MIN_RUN_M && (k < 0 || r.len < runs[k].len)) k = i;
        });
        if (k < 0) break;
        const prev = runs[k - 1], next = runs[k + 1];
        const into = !next || (prev && Math.abs(prev.limit - runs[k].limit) <= Math.abs(next.limit - runs[k].limit)) ? prev : next;
        runs[k].limit = into.limit;
        const merged = [];
        for (const r of runs) {
            const last = merged.at(-1);
            if (last && last.limit === r.limit) {
                last.end = r.end;
                last.len += r.len;
            } else {
                merged.push({ ...r });
            }
        }
        runs = merged;
    }
    return runs;
}

/**
 * Douglas-Peucker 抽稀，在局部平面（米）上算点到线段的距离，保留首尾点
 */
function simplify(points) {
    if (points.length <= 2) return points;
    const lat0 = points[0][0] * Math.PI / 180;
    const xy = points.map(([lat, lng]) => [lng * 111320 * Math.cos(lat0), lat * 110540]);
    const keep = new Uint8Array(points.length);
    keep[0] = keep[points.length - 1] = 1;
    const stack = [[0, points.length - 1]];
    while (stack.length) {
        const [a, b] = stack.pop();
        let max = 0, idx = -1;
        for (let i = a + 1; i < b; i++) {
            const d = segmentDistance(xy[i], xy[a], xy[b]);
            if (d > max) {
                max = d;
                idx = i;
            }
        }
        if (max > TOLERANCE_M) {
            keep[idx] = 1;
            stack.push([a, idx], [idx, b]);
        }
    }
    return points.filter((_, i) => keep[i]);
}

function segmentDistance(p, a, b) {
    const dx = b[0] - a[0], dy = b[1] - a[1];
    const len2 = dx * dx + dy * dy;
    const t = len2 === 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2));
    return Math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy);
}

/**
 * 去掉重合的点，每个限速段单独抽稀（段的分界点保留），拼成一条折线和限速表
 */
function build(coordinates, speeds) {
    const points = [];
    const limits = [];
    for (const run of speedRuns(coordinates, speeds)) {
        const part = simplify(coordinates.slice(run.start, run.end + 1));
        limits.push(`${Math.max(0, points.length - 1)}:${run.limit}`);
        for (const p of points.length ? part.slice(1) : part) {
            if (!points.length || distance(points.at(-1), p) >= 0.5) points.push(p);
        }
    }
    return { points, limits };
}

const sleep = ms => new Promise(r => setTimeout(r, ms));

const trips = parseTrips(await readFile(tripsFile, 'utf8'));
const blocks = [];
let totalKm = 0;
const byLimit = {};
for (const [i, trip] of trips.entries()) {
    if (i > 0) await sleep(DELAY_MS);
    const { coordinates, speeds, distance: meters } = await fetchRoute(trip.points);
    const { points, limits } = build(coordinates, speeds);
    let len = 0;
    for (let k = 1; k < points.length; k++) len += distance(points[k - 1], points[k]);
    const bounds = limits.map(l => l.split(':').map(Number));
    bounds.forEach(([from, limit], k) => {
        const to = k + 1 < bounds.length ? bounds[k + 1][0] : points.length - 1;
        let d = 0;
        for (let j = from + 1; j <= to; j++) d += distance(points[j - 1], points[j]);
        byLimit[limit] = (byLimit[limit] ?? 0) + d;
    });
    totalKm += len / 1000;
    blocks.push(`route ${trip.name}\nlimits ${limits.join(' ')}\npolyline ${encode(points)}\n`);
    console.log(`${String(i + 1).padStart(2)} ${trip.name}：${(len / 1000).toFixed(1)} 公里（OSRM ${(meters / 1000).toFixed(1)}），`
        + `${coordinates.length} → ${points.length} 个点，限速 ${limits.join(' ')}`);
}

const header = `# 内置路线：深圳的 ${trips.length} 条行车路线（港口、物流园、口岸、机场、火车站、产业园、各区中心之间），共 ${totalKm.toFixed(0)} 公里。
# 由 tools/generate-routes.mjs 按 tools/${tripsFile.split(/[\\/]/).pop()} 生成，不要手改，改行程后重新生成。
# 道路几何来自 OpenStreetMap（© OpenStreetMap contributors，ODbL 许可），由 OSRM 计算驾车路线。
# 坐标 WGS-84（终端 GNSS 模块输出的坐标系）。limits 是每段的限速：从第几个点开始、限速多少 km/h，按道路等级估算。
`;
await writeFile(outFile, header + '\n' + blocks.join('\n'), 'utf8');
const share = Object.entries(byLimit).sort((a, b) => b[0] - a[0])
    .map(([limit, m]) => `${limit} km/h ${(m / 1000).toFixed(0)} 公里（${(m / 10 / totalKm).toFixed(0)}%）`).join('，');
console.log(`共 ${trips.length} 条，${totalKm.toFixed(1)} 公里；${share}；已写入 ${outFile}`);
