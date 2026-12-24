package com.huangguo.pure;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SearchFilterTest {

    private static Models.Video v(String title, String tags, double score) {
        Models.Video x = new Models.Video();
        x.title = title;
        x.tags = tags;
        x.score = score;
        return x;
    }

    @Test
    public void scoreFilterHonoursMinimum() {
        assertTrue(SearchFilter.matchesScore(v("a", "", 8.8), 8.5));
        assertFalse(SearchFilter.matchesScore(v("a", "", 8.2), 8.5));
        assertTrue(SearchFilter.matchesScore(v("a", "", 0.0), 0));
    }

    @Test
    public void categoryMatchesTagTokensAndCateName() {
        assertTrue(SearchFilter.matchesCate(v("高三爱情故事", "短剧 · 校园", 8.5), "短剧"));
        assertFalse(SearchFilter.matchesCate(v("漫剧合集", "漫剧,甜宠", 9.0), "短剧"));
        Models.Video named = v("标题", "", 8.0);
        named.cateName = "AI魔改";
        assertTrue(SearchFilter.matchesCate(named, "AI魔改"));
    }

    @Test
    public void filterGlobalCombinesScoreAndCategory() {
        List<Models.Video> in = Arrays.asList(
                v("校园短剧", "短剧", 9.1),
                v("低分短剧", "短剧", 7.2),
                v("高分别类", "漫剧", 9.5));
        List<Models.Video> out = SearchFilter.filterGlobal(in, "短剧", 8.5);
        assertEquals(1, out.size());
        assertEquals("校园短剧", out.get(0).title);
    }

    @Test
    public void keywordInCategorySearchesTitleTagsAndDesc() {
        Models.Video v = v("夏日恋曲", "甜宠", 8.0);
        v.desc = "发生在高三的青春故事";
        assertTrue(SearchFilter.matchesKeywordInCategory(v, "高三"));
        assertTrue(SearchFilter.matchesKeywordInCategory(v, "甜宠"));
        assertTrue(SearchFilter.matchesKeywordInCategory(v, "夏日"));
        assertFalse(SearchFilter.matchesKeywordInCategory(v, "悬疑"));
    }
}
