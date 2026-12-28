package io.github.ybshayu.ns.data;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 高德 Web 服务「输入提示」接口（v3/assistant/inputtips）。
 *
 * <p>与地理编码只返回唯一匹配不同，输入提示返回一组候选地点，由用户在设置页手动挑选，
 * 选中后取其经纬度（高德 location 字段为「经度,纬度」，本类统一转成 lat / lon 字段）。
 *
 * <p>避免频繁调用 API：
 * <ul>
 *     <li>不做逐字联想自动请求，只在用户点「搜索候选」时请求一次；</li>
 *     <li>每次真实请求的请求参数与原始响应都会存到内部目录 filesDir/inputtips_cache/（最多 12 份）；</li>
 *     <li>APK 内置 assets/inputtips_fixtures.json（两份真实返回），开启「离线重放」后完全不联网，
 *         直接从保存的结果里读取候选列表，供后续模拟验证使用。</li>
 * </ul>
 */
public final class AmapInputTips {

    public static final class Tip {
        public final String id;
        public final String name;
        public final String district;
        public final String address;
        public final boolean hasCoord;
        public final double lat;
        public final double lon;

        Tip(String id, String name, String district, String address,
            boolean hasCoord, double lat, double lon) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.district = district == null ? "" : district;
            this.address = address == null ? "" : address;
            this.hasCoord = hasCoord;
            this.lat = lat;
            this.lon = lon;
        }
    }

    public static final class Result {
        public final boolean ok;
        /** ok=true 时可能为空列表（无候选）。 */
        public final List<Tip> tips;
        public final String error;
        /** 原始返回 JSON（便于调试/落盘查看）。 */
        public final String rawJson;
        /** 是否来自离线保存结果。 */
        public final boolean replay;
        /** 命中的是哪组离线样本（联网或重放时填入请求关键词）。 */
        public final String queryKeywords;
        public final String queryCity;
        /** 数据来自内置样本还是本机缓存：builtin / cache / network。 */
        public final String origin;

        Result(boolean ok, List<Tip> tips, String error, String rawJson,
               boolean replay, String keywords, String city, String origin) {
            this.ok = ok;
            this.tips = tips == null ? new ArrayList<Tip>() : tips;
            this.error = error;
            this.rawJson = rawJson == null ? "" : rawJson;
            this.replay = replay;
            this.queryKeywords = keywords == null ? "" : keywords;
            this.queryCity = city == null ? "" : city;
            this.origin = origin == null ? "" : origin;
        }
    }

    /** 可离线重放的样本索引项。 */
    public static final class Sample {
        public final String keywords;
        public final String city;
        public final String origin;
        public final int count;

        Sample(String keywords, String city, String origin, int count) {
            this.keywords = keywords;
            this.city = city;
            this.origin = origin;
            this.count = count;
        }
    }

    private static final String ASSET_NAME = "inputtips_fixtures.json";
    private static final String CACHE_DIR = "inputtips_cache";
    private static final int MAX_CACHE_FILES = 12;

    private AmapInputTips() {
    }

    /** 联网搜索一次；必须在后台线程调用。 */
    public static Result searchOnline(String keywords, String city, String key) {
        String kw = keywords == null ? "" : keywords.trim();
        String ct = city == null ? "" : city.trim();
        if (kw.length() == 0) return fail("请输入搜索关键词", false, kw, ct);
        if (key == null || key.trim().length() == 0) {
            return fail("请填写高德 Web 服务 Key", false, kw, ct);
        }
        String qs;
        try {
            qs = "key=" + URLEncoder.encode(key.trim(), "UTF-8")
                    + "&keywords=" + URLEncoder.encode(kw, "UTF-8")
                    + "&datatype=all&output=JSON";
            if (ct.length() > 0) {
                qs += "&city=" + URLEncoder.encode(ct, "UTF-8");
            }
        } catch (Throwable t) {
            return fail("参数编码失败", false, kw, ct);
        }
        String[] bases = {
                "https://restapi.amap.com/v3/assistant/inputtips?",
                "http://restapi.amap.com/v3/assistant/inputtips?",
        };
        Result last = null;
        for (String base : bases) {
            last = fetch(base + qs, kw, ct);
            if (last.ok) return last;
            if (last.error != null && last.error.startsWith("KEY:")) {
                return fail(friendlyError(last.error.substring(4)), false, kw, ct);
            }
        }
        return last != null ? last : fail("网络不可用", false, kw, ct);
    }

    /**
     * 离线重放：优先精确匹配 keywords + city，其次匹配 keywords；不发起任何网络请求。
     */
    public static Result replay(Context context, String keywords, String city) {
        String kw = keywords == null ? "" : keywords.trim();
        String ct = city == null ? "" : city.trim();
        List<Sample> samples = listSamples(context);
        Sample best = null;
        for (Sample s : samples) {
            if (s.keywords.equals(kw) && (ct.length() == 0 || s.city.equals(ct))) {
                best = s;
                break;
            }
            if (best == null && s.keywords.equals(kw)) best = s;
        }
        if (best == null) {
            return fail("离线样本中没有「" + kw + "」，可换内置样例或先联网搜索一次",
                    true, kw, ct);
        }
        return loadBySample(context, best, kw, ct);
    }

    /** 统一入口：replayMode 为 true 走离线样本，否则联网并把结果存盘。 */
    public static Result query(Context context, String keywords, String city,
                               String key, boolean replayMode) {
        if (replayMode) return replay(context, keywords, city);
        Result r = searchOnline(keywords, city, key);
        if (r.ok && context != null) {
            saveCache(context.getApplicationContext(), r);
        }
        return r;
    }

    /** 列出全部离线可重放样本（内置两份在前，本机缓存去重追加）。 */
    public static List<Sample> listSamples(Context context) {
        List<Sample> out = new ArrayList<Sample>();
        if (context != null) {
            try {
                String json = readText(context.getAssets().open(ASSET_NAME));
                JSONObject root = new JSONObject(json);
                JSONArray cases = root.optJSONArray("cases");
                if (cases != null) {
                    for (int i = 0; i < cases.length(); i++) {
                        JSONObject c = cases.optJSONObject(i);
                        if (c == null) continue;
                        addSample(out, sampleFromRecord(c, "builtin"));
                    }
                }
            } catch (Throwable ignored) {
            }
            File dir = new File(context.getApplicationContext().getFilesDir(), CACHE_DIR);
            File[] files = dir.listFiles();
            if (files != null) {
                List<File> sorted = sortNewestFirst(files);
                for (File f : sorted) {
                    try {
                        JSONObject rec = new JSONObject(readText(new FileInputStream(f)));
                        addSample(out, sampleFromRecord(rec, "cache"));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return out;
    }

    private static Result loadBySample(Context context, Sample sample, String kw, String ct) {
        try {
            String raw = null;
            if ("builtin".equals(sample.origin)) {
                String json = readText(context.getAssets().open(ASSET_NAME));
                JSONArray cases = new JSONObject(json).optJSONArray("cases");
                if (cases != null) {
                    for (int i = 0; i < cases.length(); i++) {
                        JSONObject c = cases.optJSONObject(i);
                        if (c == null) continue;
                        JSONObject req = c.optJSONObject("request");
                        if (req != null && sample.keywords.equals(req.optString("keywords"))) {
                            JSONObject body = c.optJSONObject("responseBody");
                            raw = body != null ? body.toString() : null;
                            break;
                        }
                    }
                }
            } else {
                File dir = new File(context.getApplicationContext().getFilesDir(), CACHE_DIR);
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : sortNewestFirst(files)) {
                        JSONObject rec = new JSONObject(readText(new FileInputStream(f)));
                        JSONObject req = rec.optJSONObject("request");
                        if (req != null && sample.keywords.equals(req.optString("keywords"))) {
                            JSONObject body = rec.optJSONObject("responseBody");
                            raw = body != null ? body.toString() : null;
                            break;
                        }
                    }
                }
            }
            if (raw == null) return fail("离线样本内容缺失", true, kw, ct);
            Result r = parse(raw, kw, ct, true, sample.origin);
            return r.ok ? r : fail(r.error, true, kw, ct);
        } catch (Throwable t) {
            return fail("读取离线样本失败", true, kw, ct);
        }
    }

    private static void saveCache(Context app, Result r) {
        FileOutputStream fos = null;
        try {
            File dir = new File(app.getFilesDir(), CACHE_DIR);
            if (!dir.exists() && !dir.mkdirs()) return;
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            String safeKw = r.queryKeywords.replaceAll("[^0-9a-zA-Z\\u4e00-\\u9fa5_-]", "_");
            if (safeKw.length() > 24) safeKw = safeKw.substring(0, 24);
            File out = new File(dir, stamp + "_" + safeKw + ".json");
            JSONObject rec = new JSONObject();
            rec.put("recordedAt", stamp);
            JSONObject req = new JSONObject();
            req.put("keywords", r.queryKeywords);
            req.put("city", r.queryCity);
            req.put("datatype", "all");
            req.put("output", "JSON");
            rec.put("request", req);
            rec.put("responseBody", new JSONObject(r.rawJson));
            fos = new FileOutputStream(out);
            fos.write(rec.toString().getBytes("UTF-8"));
            fos.flush();

            File[] files = dir.listFiles();
            if (files != null && files.length > MAX_CACHE_FILES) {
                List<File> sorted = sortNewestFirst(files);
                for (int i = MAX_CACHE_FILES; i < sorted.size(); i++) {
                    sorted.get(i).delete();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (fos != null) fos.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static List<File> sortNewestFirst(File[] files) {
        List<File> list = new ArrayList<File>();
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".json")) list.add(f);
        }
        Collections.sort(list, new Comparator<File>() {
            public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        return list;
    }

    private static Sample sampleFromRecord(JSONObject rec, String origin) {
        JSONObject req = rec.optJSONObject("request");
        JSONObject body = rec.optJSONObject("responseBody");
        if (req == null || body == null) return null;
        JSONArray tips = body.optJSONArray("tips");
        int n = tips != null ? tips.length() : 0;
        return new Sample(req.optString("keywords"), req.optString("city"), origin, n);
    }

    private static void addSample(List<Sample> out, Sample s) {
        if (s == null || s.keywords.length() == 0) return;
        for (Sample exist : out) {
            if (exist.keywords.equals(s.keywords) && exist.city.equals(s.city)) return;
        }
        out.add(s);
    }

    private static Result fetch(String urlStr, String kw, String ct) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code != 200) return fail("HTTP " + code, false, kw, ct);
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 128 * 1024) break;
            }
            String body = bos.toString("UTF-8");
            Result r = parse(body, kw, ct, false, "network");
            if (!r.ok && r.error != null && r.error.startsWith("KEY:")) {
                return new Result(false, null, r.error, body, false, kw, ct, "network");
            }
            return r;
        } catch (Throwable t) {
            return fail("网络异常：" + t.getClass().getSimpleName(), false, kw, ct);
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            if (conn != null) conn.disconnect();
        }
    }

    /** 解析 inputtips 返回；district/address/location 在高德返回里可能是空数组 []。 */
    public static Result parse(String body, String kw, String ct, boolean replay, String origin) {
        try {
            JSONObject o = new JSONObject(body);
            if (!"1".equals(o.optString("status"))) {
                String info = o.optString("info");
                String infocode = o.optString("infocode");
                boolean keyLike = (info != null && info.toUpperCase(Locale.US).contains("KEY"))
                        || "10001".equals(infocode) || "10009".equals(infocode);
                String rawErr = keyLike ? ("KEY:" + info) : (info.length() > 0 ? info : "服务返回失败");
                return new Result(false, null, rawErr, body, replay, kw, ct, origin);
            }
            JSONArray arr = o.optJSONArray("tips");
            List<Tip> tips = new ArrayList<Tip>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t == null) continue;
                    String name = strField(t.opt("name"));
                    String district = strField(t.opt("district"));
                    String address = strField(t.opt("address"));
                    String loc = strField(t.opt("location"));
                    boolean hasCoord = false;
                    double lat = 0, lon = 0;
                    if (loc.length() > 0 && loc.indexOf(',') > 0) {
                        String[] p = loc.split(",");
                        if (p.length == 2) {
                            try {
                                lon = Double.parseDouble(p[0].trim());
                                lat = Double.parseDouble(p[1].trim());
                                hasCoord = lat > 3.0 && lat < 54.0 && lon > 72.0 && lon < 136.0;
                            } catch (Throwable ignored) {
                                hasCoord = false;
                            }
                        }
                    }
                    tips.add(new Tip(t.optString("id"), name, district, address, hasCoord, lat, lon));
                }
            }
            return new Result(true, tips, null, body, replay, kw, ct, origin);
        } catch (Throwable t) {
            return new Result(false, null, "返回解析失败", body, replay, kw, ct, origin);
        }
    }

    /** 高德部分字段会返回 []（空数组）或字符串数组，统一取字符串。 */
    private static String strField(Object v) {
        if (v == null) return "";
        if (v instanceof String) {
            String s = (String) v;
            return s.equals("[]") ? "" : s;
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            return a.length() > 0 ? String.valueOf(a.opt(0)) : "";
        }
        return "";
    }

    private static String friendlyError(String info) {
        String u = info.toUpperCase(Locale.US);
        if (u.contains("KEY") || u.contains("PLATFORM") || u.contains("INVALID_USER")) {
            return "Key 无效或平台不匹配（需「Web 服务」类型 Key）";
        }
        if (u.contains("LIMIT") || u.contains("QUOTA")) {
            return "Key 当日配额或频率已超限（" + info + "）";
        }
        return info;
    }

    private static Result fail(String msg, boolean replay, String kw, String ct) {
        return new Result(false, null, msg, "", replay, kw, ct, replay ? "builtin" : "network");
    }

    private static String readText(InputStream in) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[2048];
        int n;
        while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
        try {
            br.close();
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }
}
