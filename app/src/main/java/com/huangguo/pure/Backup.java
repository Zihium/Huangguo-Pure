package com.huangguo.pure;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/** 本地备份导出 / 恢复（SAF 文件 JSON），不依赖云端账号 */
public final class Backup {

    private Backup() {
    }

    public static String exportJson(Context c) throws Exception {
        Store st = Store.get(c);
        JSONObject root = new JSONObject();
        root.put("app", "huangguo-pure");
        root.put("version", 1);
        root.put("exported_at", System.currentTimeMillis());
        root.put("favorites", Sync.favoritesJson(c));
        root.put("history", Sync.historyJson(c));
        root.put("likes", exportLikes(c));
        JSONObject ratings = new JSONObject();
        for (Map.Entry<Long, Integer> e : st.ratingsMap().entrySet()) {
            ratings.put(String.valueOf(e.getKey()), e.getValue());
        }
        root.put("ratings", ratings);
        JSONArray sh = new JSONArray();
        for (String w : st.searchHistory(50)) sh.put(w);
        root.put("search_history", sh);
        root.put("prefs", exportPrefs(c));
        return root.toString(2);
    }

    public static String suggestedFileName() {
        return "huangguo-backup-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
                .format(new Date()) + ".json";
    }

    private static JSONObject exportPrefs(Context c) throws Exception {
        JSONObject p = new JSONObject();
        p.put("def_speed", AppPrefs.defSpeed(c));
        p.put("long_speed", AppPrefs.longSpeed(c));
        p.put("dbl_seek_sec", AppPrefs.dblSeekSec(c));
        p.put("def_aspect", AppPrefs.defAspect(c));
        p.put("decode_mode", AppPrefs.decodeMode(c));
        p.put("auto_pip", AppPrefs.autoPip(c));
        p.put("fold_mode", AppPrefs.foldMode(c));
        p.put("wifi_only_dl", AppPrefs.wifiOnlyDl(c));
        p.put("cloud_fav", AppPrefs.cloudFav(c));
        p.put("cloud_history", AppPrefs.cloudHistory(c));
        p.put("cloud_like", AppPrefs.cloudLike(c));
        p.put("notify_follow", AppPrefs.notifyFollow(c));
        return p;
    }

    /** 本地「我的喜欢」逐集导出（结构同站点 like_video_episodes） */
    private static JSONArray exportLikes(Context c) throws Exception {
        JSONArray arr = new JSONArray();
        Store st = Store.get(c);
        for (Long vid : st.likedVideoIds()) {
            if (vid == null || vid <= 0) continue;
            java.util.List<Integer> eps = st.likedEpisodesOf(vid);
            if (eps.isEmpty()) eps = java.util.Collections.singletonList(1);
            for (Integer ep : eps) {
                JSONObject j = new JSONObject();
                j.put("video_id", vid.longValue());
                j.put("ep", Math.max(1, ep == null ? 1 : ep));
                arr.put(j);
            }
        }
        return arr;
    }

    /** 导入前自动备份的回滚文件名（固定在应用私有目录，不占用户存储） */
    private static java.io.File rollbackFile(Context c) {
        return new java.io.File(c.getFilesDir(), "backup_pre_import.json");
    }

    public static boolean hasRollback(Context c) {
        java.io.File f = rollbackFile(c);
        return f.isFile() && f.length() > 0;
    }

    /** 回滚到最近一次导入前的状态（不会覆盖回滚文件本身） */
    public static String restoreRollback(Context c) throws Exception {
        java.io.File f = rollbackFile(c);
        if (!f.isFile() || f.length() <= 0) throw new Exception("还没有导入前的自动备份");
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        String json = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        JSONObject root = new JSONObject(json);
        if (!"huangguo-pure".equals(root.optString("app", "huangguo-pure"))) {
            throw new Exception("回滚文件格式不正确");
        }
        return importInto(c, root);
    }

    /** 合并导入：不删除本地现有数据，进度取更靠后的一方；导入前先自动落一份回滚备份 */
    public static String importJson(Context c, String text) throws Exception {
        JSONObject root = new JSONObject(text);
        if (!"huangguo-pure".equals(root.optString("app", "huangguo-pure"))) {
            throw new Exception("不是本应用的备份文件");
        }
        try {
            java.io.File f = rollbackFile(c);
            byte[] data = exportJson(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                fos.write(data);
            }
        } catch (Exception ignored) {
        }
        return importInto(c, root);
    }

    private static String importInto(Context c, JSONObject root) throws Exception {
        Store st = Store.get(c);
        int fav = 0, his = 0;

        JSONArray favs = root.optJSONArray("favorites");
        if (favs != null) {
            for (int i = 0; i < favs.length(); i++) {
                JSONObject j = favs.optJSONObject(i);
                if (j == null || j.optInt("type", 0) != Store.T_VIDEO) continue;
                Models.Video v = new Models.Video();
                v.id = j.optLong("id", 0);
                if (v.id <= 0) continue;
                v.title = j.optString("title", "");
                v.cover = j.optString("cover", "");
                v.score = j.optDouble("score", 0);
                v.epCount = j.optInt("ep_count", 0);
                v.finished = j.optBoolean("finished", false);
                st.addFavoriteLocal(v, j.optInt("seen_ep", v.epCount));
                fav++;
            }
        }

        JSONArray hisArr = root.optJSONArray("history");
        if (hisArr != null) {
            for (int i = 0; i < hisArr.length(); i++) {
                JSONObject j = hisArr.optJSONObject(i);
                if (j == null || j.optInt("type", 0) != Store.T_VIDEO) continue;
                if (st.mergeHistoryItem(j.optLong("id", 0), j.optString("title", ""),
                        j.optString("cover", ""), j.optInt("ep", 1),
                        j.optLong("position", 0L), j.optLong("duration", 0L),
                        j.optInt("ep_count", 0))) {
                    his++;
                }
            }
        }

        int ratingCnt = 0;
        JSONObject ratings = root.optJSONObject("ratings");
        if (ratings != null) {
            JSONArray names = ratings.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    long vid = Long.parseLong(names.optString(i, "0"));
                    int stars = ratings.optInt(names.optString(i, "0"), 0);
                    if (vid > 0 && stars > 0 && st.ratingOf(vid) <= 0) {
                        st.setRating(vid, stars);
                        ratingCnt++;
                    }
                }
            }
        }

        JSONArray sh = root.optJSONArray("search_history");
        if (sh != null) {
            for (int i = sh.length() - 1; i >= 0; i--) {
                String w = sh.optString(i, "");
                if (!w.isEmpty()) st.addSearchHistory(w);
            }
        }

        JSONObject p = root.optJSONObject("prefs");
        if (p != null) {
            if (p.has("def_speed")) AppPrefs.setDefSpeed(c, (float) p.optDouble("def_speed", 1.0));
            if (p.has("long_speed")) AppPrefs.setLongSpeed(c, (float) p.optDouble("long_speed", 2.0));
            if (p.has("dbl_seek_sec")) AppPrefs.setDblSeekSec(c, p.optInt("dbl_seek_sec", 5));
            if (p.has("def_aspect")) AppPrefs.setDefAspect(c, p.optInt("def_aspect", 0));
            if (p.has("decode_mode")) AppPrefs.setDecodeMode(c, p.optInt("decode_mode", 0));
            if (p.has("auto_pip")) AppPrefs.setAutoPip(c, p.optBoolean("auto_pip", false));
            if (p.has("fold_mode")) AppPrefs.setFoldMode(c, p.optInt("fold_mode", 0));
            if (p.has("wifi_only_dl")) AppPrefs.setWifiOnlyDl(c, p.optBoolean("wifi_only_dl", false));
            if (p.has("cloud_fav")) AppPrefs.setCloudFav(c, p.optBoolean("cloud_fav", false));
            if (p.has("cloud_history")) AppPrefs.setCloudHistory(c, p.optBoolean("cloud_history", false));
            if (p.has("cloud_like")) AppPrefs.setCloudLike(c, p.optBoolean("cloud_like", false));
            if (p.has("notify_follow")) AppPrefs.setNotifyFollow(c, p.optBoolean("notify_follow", false));
        }

        int likeCnt = 0;
        JSONArray likes = root.optJSONArray("likes");
        if (likes != null) {
            for (int i = 0; i < likes.length(); i++) {
                JSONObject j = likes.optJSONObject(i);
                if (j == null) continue;
                long vid = j.optLong("video_id", 0);
                int ep = Math.max(1, j.optInt("ep", 1));
                if (vid > 0) {
                    st.setVideoLiked(vid, ep, true);
                    likeCnt++;
                }
            }
        }

        return "已恢复：收藏 " + fav + " 部、更新历史 " + his + " 条、喜欢 " + likeCnt
                + " 集、补入评分 " + ratingCnt + " 项";
    }
}
