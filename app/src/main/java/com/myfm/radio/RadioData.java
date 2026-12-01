package com.myfm.radio;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** 电台数据：内置音乐台 + radio-browser 全球搜索/热门 + 收藏/历史持久化。 */
public class RadioData {

    public static class Station {
        public String name;
        public String url;
        public String tag;
        public String codec;
        public String country;
    }

    private static final String[] RB_HOSTS = {
            "de1.api.radio-browser.info",
            "all.api.radio-browser.info",
            "fr1.api.radio-browser.info"
    };

    /** 内置音乐台：从 assets/stations.json 读取（可直接编辑该文件增删台）。 */
    public static List<Station> builtin(Context ctx) {
        List<Station> out = new ArrayList<>();
        try (java.io.InputStream in = ctx.getAssets().open("stations.json");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Station s = new Station();
                s.name = o.getString("name");
                s.url = o.getString("url");
                s.tag = o.optString("tag", "音乐");
                s.codec = o.optString("codec", "");
                out.add(s);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** radio-browser 搜索；多镜像轮询。 */
    public static List<Station> search(String q) throws Exception {
        String enc = URLEncoder.encode(q, "UTF-8");
        String path = "/json/stations/search?name=" + enc
                + "&limit=40&hidebroken=true&order=clickcount&reverse=true";
        return fetch(path);
    }

    /** 编码是否确定可播（AAC 由 ExoPlayer 解码，兼容性没问题）。 */
    private static boolean codecOk(String codec) {
        String c = codec == null ? "" : codec.trim().toUpperCase();
        return c.startsWith("MP3") || c.startsWith("AAC") || c.isEmpty();
    }

    /**
     * 热门推荐：**中文音乐台优先**。
     * ①主查询 language=chinese&tag=music（country=CN 实测返回 0 条不可用；tag=chinese 只有 25 条太窄）；
     * ②codec 为 UNKNOWN 的**不剔除而是排后面**——radio-browser 没探测到就等于没标，里面有不少真音乐台
     *   （CNR-3 音乐之声、AsiaFM亚洲音乐台、891线上音乐台都属此类），ExoPlayer 编解码支持面很宽；
     * ③数量不够才放宽到「中文任意台」，再不够才用全球音乐台补齐。
     */
    public static List<Station> hot() throws Exception {
        final int WANT = 40;
        final int ENOUGH = 20;
        List<Station> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();

        // ---- 第一轮：中文 + music 标签 ----
        try {
            List<Station> list = fetch("/json/stations/search?language=chinese&tag=music"
                    + "&limit=100&hidebroken=true&order=clickcount&reverse=true");
            List<Station> sure = new ArrayList<>();      // 编码确定可播
            List<Station> maybe = new ArrayList<>();     // codec=UNKNOWN
            for (Station s : list) {
                if (s.url == null || !seen.add(s.url)) continue;
                s.tag = "中文";
                if (codecOk(s.codec)) {
                    if (s.codec == null || s.codec.trim().isEmpty()) s.codec = "";
                    sure.add(s);
                } else if ("UNKNOWN".equalsIgnoreCase(s.codec == null ? "" : s.codec.trim())) {
                    s.codec = "";                        // 不显示 UNKNOWN 字样
                    maybe.add(s);
                }
            }
            out.addAll(sure);
            for (Station s : maybe) {
                if (out.size() >= WANT) break;
                out.add(s);
            }
        } catch (Exception ignored) { }

        // ---- 第二轮：放宽到中文任意台 ----
        if (out.size() < ENOUGH) {
            try {
                List<Station> list = fetch("/json/stations/search?language=chinese&limit=100"
                        + "&hidebroken=true&order=clickcount&reverse=true");
                for (Station s : list) {
                    if (s.url == null || !seen.add(s.url)) continue;
                    s.tag = "中文";
                    if (s.codec != null && "UNKNOWN".equalsIgnoreCase(s.codec.trim())) s.codec = "";
                    out.add(s);
                    if (out.size() >= WANT) break;
                }
            } catch (Exception ignored) { }
        }

        // ---- 第三轮：全球音乐台补齐 ----
        if (out.size() < ENOUGH) {
            try {
                List<Station> list = fetch("/json/stations/search?tag=music&limit=60"
                        + "&hidebroken=true&order=clickcount&reverse=true");
                for (Station s : list) {
                    if (s.url == null || !seen.add(s.url)) continue;
                    if (!codecOk(s.codec)) continue;
                    out.add(s);
                    if (out.size() >= WANT) break;
                }
            } catch (Exception ignored) { }
        }

        if (out.isEmpty()) throw new Exception("热门加载失败");
        return out;
    }

    private static List<Station> fetch(String path) throws Exception {
        Exception last = null;
        for (String host : RB_HOSTS) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://" + host + path).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestProperty("User-Agent", "myfm-radio/1.0");
                int code = c.getResponseCode();
                if (code != 200) throw new RuntimeException("HTTP " + code);
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                }
                List<Station> out = new ArrayList<>();
                JSONArray arr = new JSONArray(sb.toString());
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    Station s = new Station();
                    s.name = o.optString("name", "").trim();
                    String u = o.optString("url_resolved", "");
                    if (u.isEmpty()) u = o.optString("url", "");
                    s.url = u;
                    s.codec = o.optString("codec", "");
                    s.country = o.optString("country", "");
                    s.tag = s.country;
                    if (!s.url.isEmpty()) out.add(s);
                }
                return out;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last == null ? new Exception("请求失败") : last;
    }

    public static List<Station> favorites(Context ctx) { return load(ctx, "favs"); }

    public static boolean isFavorite(Context ctx, String url) {
        for (Station s : favorites(ctx)) if (s.url.equals(url)) return true;
        return false;
    }

    public static void toggleFavorite(Context ctx, Station s) {
        List<Station> list = favorites(ctx);
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(s.url)) { list.remove(i); found = true; break; }
        }
        if (!found) list.add(s);
        save(ctx, "favs", list);
    }

    public static List<Station> history(Context ctx) { return load(ctx, "history"); }

    public static void addHistory(Context ctx, Station s) {
        List<Station> list = history(ctx);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(s.url)) { list.remove(i); break; }
        }
        list.add(0, s);
        while (list.size() > 30) list.remove(list.size() - 1);
        save(ctx, "history", list);
    }

    public static void clearHistory(Context ctx) { sp(ctx).edit().remove("history").apply(); }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences("myfm", Context.MODE_PRIVATE);
    }

    private static List<Station> load(Context ctx, String key) {
        List<Station> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(ctx).getString(key, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Station s = new Station();
                s.name = o.optString("name", "");
                s.url = o.optString("url", "");
                s.tag = o.optString("tag", "");
                s.codec = o.optString("codec", "");
                out.add(s);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void save(Context ctx, String key, List<Station> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Station x : list) {
                JSONObject o = new JSONObject();
                o.put("name", x.name);
                o.put("url", x.url);
                o.put("tag", x.tag);
                o.put("codec", x.codec);
                arr.put(o);
            }
            sp(ctx).edit().putString(key, arr.toString()).apply();
        } catch (Exception ignored) { }
    }
}
