#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
NiSA桌面 广播模拟器(纯标准库,无手机 / 无 adb 也能跑)。

它不伪造数据:直接 import 同目录的 demo_broadcast.py,把脚本里原本发给
`adb shell am broadcast` 的那一条条命令**截下来**,按
  - recv/ANaviReceiver.java  (字段解析 / 容错)
  - data/DataHub.java        (TTL、灯态防抖、trimTmc、导航门控)
  - ui/home/NavCard.java     (卡片文案)
的规则在 Python 里算一遍,把"此刻手机上会显示成什么样"打到终端。
时间用虚拟时钟推进,所以全流程几秒就跑完。

用法:
  python3 tools/sim_launcher.py list          场景列表
  python3 tools/sim_launcher.py all           全流程
  python3 tools/sim_launcher.py 全要素         单场景
  python3 tools/sim_launcher.py 红灯 --no-card 只打事件流,不画卡片
  python3 tools/sim_launcher.py 红灯 --realtime 真的按秒睡(用于录屏)
"""
import argparse
import importlib.util
import json
import os
import shlex
import sys
import unicodedata

HERE = os.path.dirname(os.path.abspath(__file__))
DEMO_PATH = os.path.join(HERE, "demo_broadcast.py")

# ------------------------------------------------------------------ 与 App 对齐的常量

GUIDE_TTL = 30.0          # DataHub.Guide.fresh()
CRUISE_TTL = 30.0         # Guide.cruiseRoadFresh()
TL_TTL = 10.0             # TrafficLight.fresh()
TL_COOLDOWN = 1.0         # DataHub.TL_COOLDOWN_MS (v2.1.7 起 8s -> 1s)
TL_LEAD = 3               # v3.5.7 倒计时提前 3 秒
TMC_TTL = 60.0            # Tmc.fresh()
LANE_TTL_NAV = 300.0      # laneLive(navigating=true)
LANE_TTL_CRUISE = 120.0   # laneLive(navigating=false)

NAV_IDLE, NAV_ROUTE, NAV_CRUISE = 0, 1, 2

TURN_TEXT = {
    2: "左转", 3: "右转", 4: "左前方", 5: "右前方",
    8: "直行", 9: "直行", 10: "途经点",
    11: "环岛", 12: "环岛", 17: "环岛", 18: "环岛",
    13: "服务区", 14: "收费站", 15: "到达终点", 16: "进入隧道",
    19: "反向掉头", 20: "沿当前道路",
    21: "环岛左出", 25: "环岛左出", 22: "环岛右出", 26: "环岛右出",
    23: "环岛直行", 27: "环岛直行", 24: "环岛掉头", 28: "环岛掉头",
}

TMC_TEXT = {0: "未知", 1: "畅通", 2: "缓行", 3: "拥堵", 4: "严重", 10: "哨兵灰"}
TMC_ANSI = {1: "\033[32m", 2: "\033[33m", 3: "\033[31m", 4: "\033[1;31m"}

IS_TTY = sys.stdout.isatty()
USE_COLOR = IS_TTY


def color(s, code):
    return ("%s%s\033[0m" % (code, s)) if (USE_COLOR and code) else s


def dwidth(s):
    """终端显示宽度(CJK 记 2 列)。"""
    n = 0
    for ch in s:
        n += 2 if unicodedata.east_asian_width(ch) in ("W", "F") else 1
    return n


def pad(s, w):
    return s + " " * max(0, w - dwidth(s))


def fmt_dist(m):
    if m is None or m < 0:
        return ""
    if m >= 1000:
        return "%.1f 公里" % (m / 1000.0)
    return "%d 米" % m


def mmss(sec):
    sec = int(sec)
    return "%d:%02d" % (sec // 60, sec % 60)


# ------------------------------------------------------------------ 状态机(复刻 DataHub)

class Guide:
    def __init__(self):
        self.cur_road = ""
        self.next_road = ""
        self.next_next_road = ""
        self.icon = -1
        self.new_icon = -1
        self.seg_dis = -1
        self.seg_time = -1
        self.route_dis = -1
        self.route_time = -1
        self.limit = 0
        self.cam_dist = -1
        self.cam_type = -1
        self.cam_speed = -1
        self.speed = -1
        self.dir = -1
        self.roundabout = 0
        self.updated = -1e9

        self.cruise_road = ""
        self.cruise_at = -1e9


class TrafficLight:
    def __init__(self):
        self.reset()

    def reset(self):
        self.status = -99
        self.prev_status = -99
        self.red_left = 0
        self.green_last = 0
        self.dir = 0
        self.wait_round = 0
        self.updated = -1e9
        self.cleared_at = -1e9
        self.changed_at = -1e9


class Lane:
    def __init__(self, number, back_icon, advised, typ):
        self.number = number
        self.back_icon = back_icon
        self.advised = advised
        self.type = typ


class Tmc:
    def __init__(self):
        self.reset()

    def reset(self):
        self.enabled = False
        self.finish = -1
        self.residual = -1
        self.total = -1
        self.segs = []
        self.updated = -1e9


class Music:
    def __init__(self):
        self.lyric = ""
        self.title = ""
        self.artist = ""
        self.album = ""
        self.duration = 0
        self.playing = False
        self.started_at = -1e9


def trim_tmc(segs, total, residual):
    """逐行对照 DataHub.trimTmc():按 total-residual 裁掉已走过的段,再重算百分比。"""
    if not segs:
        return []
    if total <= 0 or residual < 0 or residual >= total:
        return segs
    passed = total - residual
    out = []
    cumulative = 0
    for s in segs:
        d = max(0, s["distance"])
        start = cumulative
        end = cumulative + d
        cumulative = end
        if end <= passed:
            continue
        kept = end - max(start, passed)
        if kept <= 0:
            continue
        out.append({
            "number": s["number"], "status": s["status"], "distance": kept,
            "percent": max(1, int(round(kept * 100.0 / residual))),
        })
    if not out:
        return []
    total_pct = sum(x["percent"] for x in out)
    if total_pct > 0 and total_pct != 100:
        last = out[-1]
        last["percent"] = max(1, last["percent"] + (100 - total_pct))
    return out


class Sim:
    def __init__(self, show_card=True, realtime=False):
        self.t = 0.0
        self.show_card = show_card
        self.realtime = realtime
        self.real_sleep = None      # 由 main 注入真实 time.sleep
        self.frame_seq = 0
        self._last_tick = None
        self._scene = 0
        self.hard_reset()

    # ---------------- 生命周期 ----------------

    def hard_reset(self):
        """进程被杀 = 内存里所有状态归零(车道不过期,所以重启桌面能清车道)。"""
        self.guide = Guide()
        self.tl = TrafficLight()
        self.lanes = []
        self.lanes_at = -1e9
        self.lane_next_road = None
        self.tmc = Tmc()
        self.music = Music()
        self.running = True

    def stop(self):
        self.running = False
        self.hard_reset()
        self.running = False
        self.event("⟳ 桌面进程被杀(内存状态清空,含车道)")

    def start(self):
        self.hard_reset()
        self.running = True
        self.event("⟳ 桌面启动 → 空闲态")

    # ---------------- 日志 ----------------

    def stamp(self):
        return "t+%s" % mmss(self.t)

    def event(self, s):
        print("  %s  %s" % (color(self.stamp().ljust(7), "\033[2m"), s))

    def scene_banner(self, title):
        self._scene += 1
        print("\n" + color("══ %s " % title + "═" * max(4, 56 - dwidth(title)), "\033[1;36m"))

    # ---------------- 解析广播 extras ----------------

    @staticmethod
    def _parse_extras(tokens):
        vals = {}
        # am broadcast 的 extra 是三段式: --ei KEY VALUE / --es KEY VALUE
        i = 0
        while i + 2 < len(tokens):
            t = tokens[i]
            if t in ("--ei", "--es", "--ez", "--el", "--ef", "--ed"):
                key = tokens[i + 1]
                raw = tokens[i + 2]
                if len(raw) >= 2 and raw[0] == "'" and raw[-1] == "'":
                    raw = raw[1:-1]
                vals[key] = raw
                i += 3
            else:
                i += 1
        return vals

    @staticmethod
    def _int(vals, key, default=-1):
        """intExtra / numExtra:整数 extra 取不到时再按字符串 float 解析。"""
        v = vals.get(key)
        if v is None:
            return default
        try:
            return int(v)
        except ValueError:
            try:
                return int(float(v))
            except ValueError:
                return default

    # ---------------- adb 入口 ----------------

    def adb(self, cmd):
        cmd = list(cmd)
        if cmd and cmd[0] == "adb":
            cmd = cmd[1:]
        while cmd and cmd[0] == "-s":
            cmd = cmd[2:]
        if not cmd or cmd[0] != "shell":
            return
        rest = cmd[1:]
        if len(rest) == 1 and isinstance(rest[0], str):
            args = shlex.split(rest[0])
        else:
            args = rest
        if not args or args[0] != "am":
            return
        op = args[1] if len(args) > 1 else ""
        if op == "force-stop":
            self.stop()
        elif op == "start":
            self.start()
        elif op == "broadcast":
            self.on_broadcast(args[2:])

    def on_broadcast(self, args):
        action = None
        i = 0
        start = 0
        while i < len(args):
            if args[i] == "-a" and i + 1 < len(args):
                action = args[i + 1]
                start = i + 2
                break
            i += 1
        # 跳过 -p <pkg>
        tokens = []
        i = start
        while i < len(args):
            if args[i] == "-p" and i + 1 < len(args):
                i += 2
                continue
            tokens.append(args[i])
            i += 1
        vals = self._parse_extras(tokens)

        if action == "android.bluetooth.anw.action.A2DP_METADATA":
            self._music_meta(self._int(vals, "Attribute_id", -1), vals.get("MetaData", ""))
        elif action == "android.bluetooth.anw.action.A2DP_PLAYSTATUS":
            playing = self._int(vals, "PlayStatus", 0) == 1
            self.music.playing = playing
            self.event("A2DP_PLAYSTATUS  %s" % ("播放" if playing else "暂停"))
        elif action == "AUTONAVI_STANDARD_BROADCAST_SEND":
            self._anavi(vals)

    # ---------------- 各 KEY_TYPE ----------------

    def _anavi(self, vals):
        kt = self._int(vals, "KEY_TYPE", -1)
        if kt == 10001:
            self._on_guide(vals)
        elif kt == 60073:
            self._on_tl(vals)
        elif kt == 13012:
            self._on_lane(vals.get("EXTRA_DRIVE_WAY", ""))
        elif kt == 13011:
            self._on_tmc(vals.get("EXTRA_TMC_SEGMENT", ""))
        elif kt == 60021:
            road = vals.get("curRoadName", "")
            self.guide.cruise_road = road
            self.guide.cruise_at = self.t
            self.event("60021 巡航路名  「%s」" % road)
        elif kt == 10019:
            self.event("10019 高德状态 EXTRA_STATE=%s" % vals.get("EXTRA_STATE"))

    def _on_guide(self, vals):
        g = self.guide
        # NEXT_SEG_REMAIN_DIS 为 0 时回落 SEG_REMAIN_DIS (v3.3.3)
        seg = self._int(vals, "NEXT_SEG_REMAIN_DIS", -1)
        seg_alt = self._int(vals, "SEG_REMAIN_DIS", -1)
        if seg <= 0 and seg_alt > 0:
            seg = seg_alt

        # 65/66 -> 左前/右前 (v1.9.11)
        icon = self._int(vals, "ICON", -1)
        new_icon = self._int(vals, "NEW_ICON", -1)
        icon = {65: 4, 66: 5}.get(icon, icon)
        new_icon = {65: 4, 66: 5}.get(new_icon, new_icon)

        cam_speed = self._int(vals, "CAMERA_SPEED", -1)
        if cam_speed < 20:
            cam_speed = -1

        cur_road = vals.get("CUR_ROAD_NAME", "")
        next_road = vals.get("NEXT_ROAD_NAME", "")

        # 采集旧值(必须在赋值前,和 updateGuide 一致)
        prev_seg = g.seg_dis
        road_changed = (cur_road != "" and cur_road != g.cur_road and g.cur_road != "")

        g.cur_road = cur_road
        g.next_road = next_road
        g.next_next_road = vals.get("NEXT_NEXT_ROAD_NAME", "")
        g.icon = icon
        g.new_icon = new_icon
        g.seg_dis = seg
        g.seg_time = self._int(vals, "NEXT_SEG_REMAIN_TIME", -1)
        g.route_dis = self._int(vals, "ROUTE_REMAIN_DIS", -1)
        g.route_time = self._int(vals, "ROUTE_REMAIN_TIME", -1)
        g.limit = self._int(vals, "LIMITED_SPEED", 0)
        g.cam_dist = self._int(vals, "CAMERA_DIST", -1)
        g.cam_type = self._int(vals, "CAMERA_TYPE", -1)
        g.cam_speed = cam_speed
        g.speed = self._int(vals, "CUR_SPEED", -1)
        g.dir = self._int(vals, "CAR_DIRECTION", -1)
        g.roundabout = self._int(vals, "ROUNG_ABOUT_NUM", 0)
        g.updated = self.t

        parts = []
        if road_changed:
            self.clear_tl()
            parts.append("进新路段→清红绿灯")
        if seg > prev_seg + 50 and prev_seg >= 0:
            self.clear_tl()
            parts.append("距离跳增 %d→%d→清红绿灯" % (prev_seg, seg))
        act_icon = new_icon if new_icon >= 0 else icon
        self.event("10001 引导  %s %s → 进入「%s」 剩余%s 车速%s %s" % (
            TURN_TEXT.get(act_icon, "直行"), fmt_dist(seg) or "-", next_road,
            fmt_dist(g.route_dis) or "-",
            ("%d km/h" % g.speed) if g.speed >= 0 else "-",
            ("(" + ", ".join(parts) + ")") if parts else ""))

    def clear_tl(self):
        t = self.tl
        now = self.t
        changed = t.status != -99
        if changed:
            t.prev_status = t.status
            t.status = -99
            t.changed_at = now
        t.cleared_at = now
        if changed:
            self.event("红绿灯 清除(灯灭,进入 %.0fs 冷却)" % TL_COOLDOWN)

    def _on_tl(self, vals):
        t = self.tl
        now = self.t
        status = self._int(vals, "trafficLightStatus", -1)
        red_left = self._int(vals, "redLightCountDownSeconds", 0)
        green_last = self._int(vals, "greenLightLastSecond", 0)
        direction = self._int(vals, "dir", 0)
        wait_round = self._int(vals, "waitRound", 0)
        count = self._int(vals, "lightsCount", -1)
        if count >= 0:                       # 巡航补丁包:相机灯态编码
            status = {0: 1, 1: 4, 2: 4}.get(status, status)
        if status < 0:
            status = -99

        changed = status != t.status
        if changed:
            if (status == t.prev_status and t.prev_status != -99 and t.status != -99
                    and now - t.changed_at < 1.2):
                # 1.2s 内翻回上一状态 = 高德毛刺帧,只收下倒计时
                changed = False
                status = t.status
            else:
                t.prev_status = t.status
                t.status = status
                t.changed_at = now
                if status == -99:
                    t.cleared_at = now
        t.red_left = red_left
        t.green_last = green_last
        t.dir = direction
        t.wait_round = wait_round
        t.updated = now

        name = {1: "红灯", 4: "绿灯"}.get(t.status, "无灯")
        self.event("60073 红绿灯  %s 倒数=%ds greenLast=%ds dir=%d%s" % (
            name, red_left, green_last, direction,
            "" if changed else "  (同态帧,只续命)"))

    def _on_lane(self, payload):
        if not payload:
            return
        try:
            root = json.loads(payload)
        except Exception as e:
            self.event("13012 车道  JSON 解析失败: %s" % e)
            return
        if not root.get("drive_way_enabled", True):
            # v3.5.4: disabled 帧清空车道
            self.lanes = []
            self.lanes_at = self.t
            self.event("13012 车道  drive_way_enabled=false → 清空")
            return
        arr = root.get("drive_way_info") or []
        lanes = []
        for i, o in enumerate(arr):
            try:
                back = int(str(o.get("drive_way_lane_Back_icon", "-1")).strip())
            except ValueError:
                back = -1
            lanes.append(Lane(
                number=o.get("drive_way_number", i),
                back_icon=back,
                advised=bool(o.get("trafficLaneAdvised", False)),
                typ=o.get("trafficLaneType", -1),
            ))
        lanes.sort(key=lambda l: l.number)
        self.lanes = lanes
        self.lanes_at = self.t
        self.lane_next_road = self.guide.next_road
        adv = [str(i + 1) for i, l in enumerate(lanes) if l.advised]
        self.event("13012 车道  %d 格 %s  推荐=%s" % (
            len(lanes), "[" + "][".join(str(l.back_icon) for l in lanes) + "]",
            ",".join(adv) if adv else "无"))

    def _on_tmc(self, payload):
        if not payload:
            return
        try:
            root = json.loads(payload)
        except Exception as e:
            self.event("13011 路况  JSON 解析失败: %s" % e)
            return
        enabled = root.get("tmc_segment_enabled", root.get("tmcSegmentEnabled", True))
        finish = root.get("finish_distance", root.get("finishDistance", -1))
        residual = root.get("residual_distance", root.get("residualDistance", -1))
        total = root.get("total_distance", root.get("totalDistance", -1))
        segs = []
        if enabled:
            for o in (root.get("tmc_info") or root.get("tmcInfo") or []):
                segs.append({
                    "number": o.get("tmc_segment_number", o.get("tmcSegmentNumber", 0)),
                    "distance": o.get("tmc_segment_distance", o.get("tmcSegmentDistance", 0)),
                    "percent": o.get("tmc_segment_percent", o.get("tmcSegmentPercent", 0)),
                    "status": o.get("tmc_status", o.get("tmcStatus", o.get("tmc_segment_status", 0))),
                })
        remain = trim_tmc(segs, total, residual) if enabled else []
        t = self.tmc
        t.enabled = bool(enabled)
        t.finish = finish
        t.residual = residual
        t.total = total
        t.segs = remain
        t.updated = self.t
        self.event("13011 路况  总=%s 剩余=%s 原始 %d 段 → 裁剪后 %d 段 %s" % (
            total, residual, len(segs), len(remain),
            " ".join("[#%s %sm %s%% s%s]" % (s["number"], s["distance"], s["percent"], s["status"])
                     for s in remain)))

    def _music_meta(self, attr, val):
        m = self.music
        if attr == 1:
            if val:
                m.lyric = val
                self.event("A2DP 歌词  「%s」" % val)
        elif attr == 2:
            if val:
                m.title = val
                self.event("A2DP 曲名  「%s」" % val)
        elif attr == 3:
            if val:
                m.album = val
                self.event("A2DP 专辑  「%s」" % val)
        elif attr == 7:
            try:
                if val:
                    m.duration = int(val)
                    self.event("A2DP 时长  %s" % mmss(m.duration / 1000.0))
            except ValueError:
                pass

    # ---------------- 可见性门控(DataHub) ----------------

    def nav_state(self):
        g = self.guide
        if self.t - g.updated < GUIDE_TTL and (g.icon > 0 or g.route_dis > 0):
            return NAV_ROUTE
        if self.t - g.cruise_at < CRUISE_TTL and g.cruise_road:
            return NAV_CRUISE
        return NAV_IDLE

    def tl_left_now(self):
        t = self.tl
        if t.status == 1:
            base = t.red_left
        elif t.status == 4:
            base = t.red_left if t.red_left > 0 else t.green_last
        else:
            base = 0
        if base <= 0:
            return 0
        elapsed = int(self.t - t.updated)
        return max(0, base - elapsed - TL_LEAD)

    def tl_visible(self):
        t = self.tl
        cooling = self.t - t.cleared_at < TL_COOLDOWN
        return (self.t - t.updated < TL_TTL) and self.tl_left_now() > 0 and not cooling \
            and t.status in (1, 4)

    def lane_visible(self):
        st = self.nav_state()
        if st == NAV_IDLE or not self.lanes:
            return False
        age = self.t - self.lanes_at
        if st == NAV_ROUTE:
            if age > LANE_TTL_NAV:
                return False
            if self.lane_next_road and self.guide.next_road \
                    and self.lane_next_road != self.guide.next_road:
                return False
            return True
        return age < LANE_TTL_CRUISE

    def camera_visible(self):
        g = self.guide
        return self.nav_state() != NAV_IDLE and g.cam_dist >= 0 and (self.t - g.updated < GUIDE_TTL)

    def tmc_visible(self):
        t = self.tmc
        return self.nav_state() == NAV_ROUTE and (self.t - t.updated < TMC_TTL) \
            and t.enabled and len(t.segs) > 0

    # ---------------- 虚拟时钟 ----------------

    def advance(self, sec):
        """按 1 秒步进推进虚拟时间;每秒检查一次可见性变化,每 4 秒打一行灯的倒数。"""
        target = self.t + sec
        if self.realtime and self.real_sleep:
            self.real_sleep(sec)
        while self.t < target - 1e-9:
            self.t = min(target, self.t + 1.0)
            self.tick()

    def tick(self):
        snap = (self.nav_state(), self.tl_visible(), self.lane_visible(),
                self.tmc_visible(), self.camera_visible())
        key = (snap, int(self.t) // 4, self.tl_left_now() if self.tl_visible() else -1)
        if snap != self._last_tick:
            self._last_tick = snap
            self.event("可见性: " + " ".join("%s=%s" % (n, "●" if v else "○") for n, v in zip(
                ("导航", "红绿灯", "车道", "路况", "电子眼"), snap)))
        elif self.tl_visible() and int(self.t) % 4 == 0:
            # 灯的倒计时由本地按 elapsed 推算,每秒在走
            if getattr(self, "_last_sec", None) != int(self.t):
                self._last_sec = int(self.t)
                t = self.tl
                self.event("红绿灯 本地倒数 %s %d 秒  (最近一帧 %ds 前)" % (
                    "红灯" if t.status == 1 else "绿灯", self.tl_left_now(),
                    int(self.t - t.updated)))

    # ---------------- 卡片渲染 ----------------

    def card(self):
        g = self.guide
        st = self.nav_state()
        lines = []
        if st == NAV_ROUTE:
            act_icon = g.new_icon if g.new_icon >= 0 else g.icon
            act = TURN_TEXT.get(act_icon, "直行")
            if act_icon in (11, 12, 17, 18) and 1 <= g.roundabout <= 10:
                act += " · 第%d出口" % g.roundabout
            dis = fmt_dist(g.seg_dis)
            l1 = act + ((" · " + dis) if dis else "") + (" · 进入 " + g.next_road if g.next_road else "")
            lines.append(l1)
            rt = ""
            if g.route_dis > 0:
                rt = "剩余 " + fmt_dist(g.route_dis)
                if g.route_time > 0:
                    rt += " · 预计 %d 分钟" % max(1, g.route_time // 60)
            if rt:
                lines.append(rt)
            cn = ""
            if g.cur_road:
                cn += "当前 " + g.cur_road
            if g.next_next_road:
                cn += (" · " if cn else "") + "随后 " + g.next_next_road
            if cn:
                lines.append(cn)
            sp = []
            if g.speed >= 0:
                sp.append("车速 %d km/h" % g.speed)
            if g.limit > 0:
                sp.append("限速 %d" % g.limit)
                if g.speed > g.limit:
                    sp.append(color("超速 +%d" % (g.speed - g.limit), "\033[1;31m"))
            if sp:
                lines.append("  ".join(sp))
        elif st == NAV_CRUISE:
            lines.append((g.cruise_road or "巡航中"))
            sp = "巡航中"
            if g.speed >= 0 and g.updated >= 0 and self.t - g.updated < GUIDE_TTL:
                sp += " · %d km/h" % g.speed
            lines.append(sp)
        else:
            lines.append("未在导航")
            lines.append("点击进入导航")

        # 车道
        if self.lane_visible():
            cells = []
            for i, l in enumerate(self.lanes[:8]):
                mark = "*" if l.advised else ""
                cells.append("[%s%s]" % (l.back_icon, mark))
            adv = [str(i + 1) for i, l in enumerate(self.lanes[:8]) if l.advised]
            tip = ("请走第 " + "、".join(adv) + " 车道") if adv else "按高德路线方向行驶"
            lines.append("车道 " + "".join(cells) + "  " + tip)

        # 红绿灯
        if self.tl_visible():
            t = self.tl
            red = t.status == 1
            lines.append("红绿灯 %s %s %d 秒" % (
                color("●", "\033[31m" if red else "\033[32m"),
                "红灯" if red else "绿灯", self.tl_left_now()))

        # 电子眼
        if self.camera_visible():
            s = "电子眼 " + fmt_dist(g.cam_dist)
            if g.cam_speed > 0:
                s += " · 限速 %d" % g.cam_speed
            lines.append(s)

        # 路况条
        if self.tmc_visible():
            segs = self.tmc.segs
            parts = []
            for s in segs:
                txt = "%s %d%%" % (TMC_TEXT.get(s["status"], "s%d" % s["status"]), s["percent"])
                parts.append(color(txt, TMC_ANSI.get(s["status"], "\033[90m")))
            lines.append("路况 " + " │ ".join(parts))

        # 音乐
        m = self.music
        if m.title or m.playing:
            mu = "♪ " + (m.title or "(未知曲目)")
            if m.album:
                mu += " — " + m.album
            if m.duration:
                mu += "  %s" % mmss(m.duration / 1000.0)
            mu += "  [%s]" % ("播放中" if m.playing else "已暂停")
            lines.append(mu)
            if m.lyric:
                lines.append("  " + m.lyric)

        if not lines:
            lines = ["(空)"]
        w = max(dwidth(x) for x in lines) + 2
        head = "─ 导航卡 @ %s " % self.stamp()
        out = ["┌" + head + "─" * max(2, w + 2 - dwidth(head))]
        for x in lines:
            out.append("│ " + pad(x, w))
        out.append("└" + "─" * (w + 2))
        return "\n".join(out)

    def print_card(self):
        if self.show_card:
            print(self.card())


# ------------------------------------------------------------------ 接管 demo_broadcast

class _FakeTime:
    def __init__(self, sim):
        self.sim = sim

    def sleep(self, sec):
        self.sim.advance(float(sec))

    def time(self):
        return self.sim.t


def load_demo():
    spec = importlib.util.spec_from_file_location("demo_broadcast", DEMO_PATH)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def main():
    ap = argparse.ArgumentParser(description="NiSA 桌面广播模拟器(无需 adb/真机)")
    ap.add_argument("scene", nargs="?", default="all", help="场景名(见 list)")
    ap.add_argument("-s", "--serial", default="", help="忽略,仅为兼容 demo_broadcast 参数")
    ap.add_argument("--no-card", action="store_true", help="不打印完整卡片,只打事件流")
    ap.add_argument("--realtime", action="store_true", help="按真实秒数等待(录屏用)")
    args = ap.parse_args()

    db = load_demo()
    sim = Sim(show_card=not args.no_card, realtime=args.realtime)

    import time as _time
    sim.real_sleep = _time.sleep

    # 1. 截走所有 adb 调用
    db.run = sim.adb
    # 2. 虚拟时钟
    db.time = _FakeTime(sim)
    # 3. 场景标题 / "看导航卡" 时打卡片
    orig_head = db.head
    orig_say = db.say

    def head(s):
        sim.scene_banner(s)

    def say(s):
        print("  · " + s)
        sim.print_card()

    db.head = head
    db.say = say
    db.SERIAL = []

    if args.scene in ("list", "列表"):
        print(" / ".join(db.SCENES))
        return
    if args.scene == "all":
        orig_head("全流程(虚拟时钟,每场景后自动重启清车道)")
        order = ["空闲", "巡航", "直行", "左转", "右转", "掉头", "环岛出口",
                 "途经点", "服务区", "收费站", "隧道", "沿当前道路",
                 "车道3", "车道5", "车道8", "车道多推荐",
                 "红灯", "绿灯", "电子眼", "路况", "音乐", "全要素"]
        for n in order:
            fn = db.SCENES.get(n)
            if not fn:
                continue
            fn()
            if n not in ("红灯", "绿灯", "全要素", "空闲"):
                db.restart()
        print("\n模拟结束(虚拟时间 %s)。" % mmss(sim.t))
        return

    fn = db.SCENES.get(args.scene)
    if not fn:
        print("未知场景:", args.scene)
        print("可用:", " / ".join(db.SCENES))
        sys.exit(2)
    fn()
    print("\n模拟结束(虚拟时间 %s)。" % mmss(sim.t))


if __name__ == "__main__":
    main()
