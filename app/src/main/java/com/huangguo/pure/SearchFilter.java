package com.huangguo.pure;

import java.util.ArrayList;
import java.util.List;

/** 搜索结果本地筛选：最低评分 + 分区匹配（纯 Java，可单测） */
public final class SearchFilter {

    private SearchFilter() {
    }

    public static boolean matchesScore(Models.Video v, double minScore) {
        return v != null && (minScore <= 0 || v.score >= minScore);
    }

    /**
     * 全站搜索结果没有可靠的 cate_name，只有 tags，因此分区按「标签/分类名/标题匹配」判断。
     * 匹配规则：标签 token 与分区名互相包含（忽略长度 < 2 的碎片）。
     */
    public static boolean matchesCate(Models.Video v, String cateName) {
        if (v == null) return false;
        if (cateName == null || cateName.isEmpty()) return true;
        String want = cateName.trim();
        if (want.isEmpty()) return true;
        if (v.cateName != null && !v.cateName.isEmpty()) {
            if (v.cateName.equals(want) || v.cateName.contains(want) || want.contains(v.cateName)) {
                return true;
            }
        }
        if (v.tags != null && !v.tags.isEmpty()) {
            for (String raw : v.tags.split("\\s*·\\s*|[,，/、]")) {
                String t = raw.trim();
                if (t.length() >= 2 && (t.contains(want) || want.contains(t))) return true;
            }
        }
        return false;
    }

    public static boolean matchesKeywordInCategory(Models.Video v, String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) return true;
        String kw = keyword.trim().toLowerCase();
        if (v.title != null && v.title.toLowerCase().contains(kw)) return true;
        if (v.tags != null && v.tags.toLowerCase().contains(kw)) return true;
        if (v.desc != null && v.desc.toLowerCase().contains(kw)) return true;
        return false;
    }

    public static List<Models.Video> filterGlobal(List<Models.Video> in,
                                                  String cateName, double minScore) {
        List<Models.Video> out = new ArrayList<>();
        if (in == null) return out;
        for (Models.Video v : in) {
            if (matchesScore(v, minScore) && matchesCate(v, cateName)) out.add(v);
        }
        return out;
    }
}
