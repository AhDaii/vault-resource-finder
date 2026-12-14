package com.vaulthunter.resourcefinder.data;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PinyinMatcherTest {

    @Test
    void fullPinyinInitialsAndMixedQueriesMatch() {
        // 孢子花 (bao zi hua)
        assertTrue(PinyinMatcher.matches("孢子花", "孢子花"));
        assertTrue(PinyinMatcher.matches("孢子花", "baozihua"));
        assertTrue(PinyinMatcher.matches("孢子花", "baozi"));
        assertTrue(PinyinMatcher.matches("孢子花", "baoz"));
        assertTrue(PinyinMatcher.matches("孢子花", "baozih"));
        assertTrue(PinyinMatcher.matches("孢子花", "zihua"));
        assertTrue(PinyinMatcher.matches("孢子花", "bzh"));
        assertTrue(PinyinMatcher.matches("孢子花", "bz"));
        assertTrue(PinyinMatcher.matches("孢子花", "zh"));
        assertTrue(PinyinMatcher.matches("孢子花", "baozh"));
        assertTrue(PinyinMatcher.matches("孢子花", "bzihua"));
        assertTrue(PinyinMatcher.matches("孢子花", "bz花"));
        assertTrue(PinyinMatcher.matches("孢子花", "bao zi hua"));
        assertFalse(PinyinMatcher.matches("孢子花", "zb"));
        assertFalse(PinyinMatcher.matches("孢子花", "baozix"));

        // 钻石矿石 (zuan shi kuang shi)
        assertTrue(PinyinMatcher.matches("钻石矿石", "zuanshikuangshi"));
        assertTrue(PinyinMatcher.matches("钻石矿石", "zuanshikuang"));
        assertTrue(PinyinMatcher.matches("钻石矿石", "zsks"));
        assertTrue(PinyinMatcher.matches("钻石矿石", "zsk"));
        assertTrue(PinyinMatcher.matches("钻石矿石", "zshks"));
        assertTrue(PinyinMatcher.matches("钻石矿石", "zskuang"));

        // 拉里玛宝石 / 蓝锥矿宝石 / 苔藓块 / 蜜脾块 / 蜂巢 / 远古残骸
        assertTrue(PinyinMatcher.matches("拉里玛宝石", "lalima"));
        assertTrue(PinyinMatcher.matches("拉里玛宝石", "llm"));
        assertTrue(PinyinMatcher.matches("拉里玛宝石", "llm宝石"));
        assertTrue(PinyinMatcher.matches("蓝锥矿宝石", "lzk"));
        assertTrue(PinyinMatcher.matches("苔藓块", "taixian"));
        assertTrue(PinyinMatcher.matches("苔藓块", "txk"));
        assertTrue(PinyinMatcher.matches("蜜脾块", "mpk"));
        assertTrue(PinyinMatcher.matches("蜂巢", "fc"));
        assertTrue(PinyinMatcher.matches("远古残骸", "ygch"));
        assertTrue(PinyinMatcher.matches("远古残骸", "yuangucanhai"));
    }

    @Test
    void polyphonesAndUmlautAliasesWork() {
        // 绿 -> lv and lu
        assertTrue(PinyinMatcher.matches("绿宝石", "lvbaoshi"));
        assertTrue(PinyinMatcher.matches("绿宝石", "lubaoshi"));
        assertTrue(PinyinMatcher.matches("绿宝石", "lvbs"));
        assertTrue(PinyinMatcher.matches("绿宝石", "lubs"));
        assertTrue(PinyinMatcher.matches("绿宝石", "lbs"));

        // 粘液球 (zhan/nian) & 黏液球 (nian)
        assertTrue(PinyinMatcher.matches("粘液球", "zhanyeqiu"));
        assertTrue(PinyinMatcher.matches("粘液球", "nianyeqiu"));
        assertTrue(PinyinMatcher.matches("粘液球", "zyq"));
        assertTrue(PinyinMatcher.matches("粘液球", "nyq"));
        assertTrue(PinyinMatcher.matches("黏液球", "nyq"));

        // 血肉 (xue/xie) & 藏宝库 (cang/zang)
        assertTrue(PinyinMatcher.matches("血肉", "xuerou"));
        assertTrue(PinyinMatcher.matches("血肉", "xierou"));
        assertTrue(PinyinMatcher.matches("藏宝库", "cangbaoku"));
        assertTrue(PinyinMatcher.matches("藏宝库", "zangbaoku"));
        assertTrue(PinyinMatcher.matches("藏宝库", "cbk"));
        assertTrue(PinyinMatcher.matches("藏宝库", "zbk"));
    }

    @Test
    void rankingPrioritizesExactAndPrefixMatches() {
        int exactHanzi = PinyinMatcher.matchScore("孢子花", "孢子花");
        int fullPy = PinyinMatcher.matchScore("孢子花", "baozihua");
        int initials = PinyinMatcher.matchScore("孢子花", "bzh");
        int midWord = PinyinMatcher.matchScore("孢子花", "zihua");
        assertTrue(exactHanzi > fullPy);
        assertTrue(fullPy >= initials);
        assertTrue(initials > midWord);
        assertTrue(midWord > 0);
    }
}
