package com.huangguo.pure;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 拼音匹配纯规则：不依赖 Android ICU，JVM 直接跑 */
public class PinyinRulesTest {

    private static final String TITLE = "高三爱情故事";
    private static final String FULL = "gaosanaiqinggushi";
    private static final String INI = "gsaqgs";

    @Test
    public void matchesInitials() {
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "gsaqgs"));
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "gs"));
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "aqgs"));
        assertFalse(Pinyin.matchesForms(TITLE, FULL, INI, "gsxx"));
    }

    @Test
    public void matchesFullPinyin() {
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "gaosan"));
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "aiqing"));
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "GaoSan"));
        assertFalse(Pinyin.matchesForms(TITLE, FULL, INI, "gaosi"));
    }

    @Test
    public void matchesMultiSegmentQuery() {
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "gao san"));
        assertTrue(Pinyin.matchesForms(TITLE, FULL, INI, "gs aq"));
        assertFalse(Pinyin.matchesForms(TITLE, FULL, INI, "gs xx"));
    }

    @Test
    public void matchesOriginalTitleWhenNoPinyin() {
        assertTrue(Pinyin.matchesForms(TITLE, "", "", "高三"));
        assertTrue(Pinyin.matchesForms(TITLE, "", "", "爱情"));
        assertFalse(Pinyin.matchesForms(TITLE, "", "", "gaosan"));
        assertTrue(Pinyin.matchesForms("hello 2024", "", "", "2024"));
    }

    @Test
    public void handlesEmptyAndNull() {
        assertFalse(Pinyin.matchesForms(TITLE, FULL, INI, null));
        assertFalse(Pinyin.matchesForms(TITLE, FULL, INI, "   "));
        assertTrue(Pinyin.matchesForms(null, "", "", "   ") == false);
        assertFalse(Pinyin.matchesForms("", "", "", "gs"));
    }

    @Test
    public void latinQueryDetection() {
        assertTrue(Pinyin.isLatinQuery("gsaqgs"));
        assertTrue(Pinyin.isLatinQuery("Gao San"));
        assertTrue(Pinyin.isLatinQuery("gs123"));
        assertFalse(Pinyin.isLatinQuery("高三"));
        assertFalse(Pinyin.isLatinQuery("123"));
        assertFalse(Pinyin.isLatinQuery(""));
        assertFalse(Pinyin.isLatinQuery(null));
        assertFalse(Pinyin.isLatinQuery("gs-爱情"));
    }
}
