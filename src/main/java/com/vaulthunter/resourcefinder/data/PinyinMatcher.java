package com.vaulthunter.resourcefinder.data;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Zero-dependency Mandarin Chinese Pinyin matcher covering all 20,902+ CJK Unified Ideographs
 * (U+4E00..U+9FA5) with polyphone support, ü->v/u aliasing, full Pinyin, initials (首字母),
 * syllable-prefix typing (e.g. "baozh", "zsks"), and mixed Hanzi+Pinyin queries (e.g. "bz花").
 */
public final class PinyinMatcher {

    private static final int CJK_START = 0x4E00;
    private static final int CJK_END = 0x9FA5;
    private static final int CJK_SPAN = CJK_END - CJK_START + 1;
    private static final String DICT_RESOURCE = "/assets/vaultresourcefinder/pinyin_dict.txt";

    private static volatile String[][] TABLE;

    private PinyinMatcher() {}

    private static String[][] getTable() {
        String[][] local = TABLE;
        if (local != null) return local;
        synchronized (PinyinMatcher.class) {
            if (TABLE == null) {
                TABLE = loadDictionary();
            }
            return TABLE;
        }
    }

    private static String[][] loadDictionary() {
        String[][] table = new String[CJK_SPAN][];
        try (InputStream is = PinyinMatcher.class.getResourceAsStream(DICT_RESOURCE)) {
            if (is == null) return table;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8), 32768)) {
                String header = br.readLine();
                if (header == null || header.isEmpty()) return table;
                String[] syllables = header.split(",");
                for (int i = 0; i < syllables.length; i++) {
                    syllables[i] = syllables[i].intern();
                }

                int idx = 0;
                String line;
                while ((line = br.readLine()) != null && idx < CJK_SPAN) {
                    int start = 0;
                    int len = line.length();
                    while (start <= len && idx < CJK_SPAN) {
                        int comma = line.indexOf(',', start);
                        int end = (comma < 0) ? len : comma;
                        if (end > start) {
                            table[idx] = decodeReadings(line, start, end, syllables);
                        }
                        idx++;
                        if (comma < 0) break;
                        start = comma + 1;
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return table;
    }

    private static String[] decodeReadings(String line, int start, int end, String[] syllables) {
        // Fast path: single reading (no '+')
        int plus = line.indexOf('+', start);
        if (plus < 0 || plus >= end) {
            int sid = parseBase36(line, start, end);
            if (sid >= 0 && sid < syllables.length) {
                return new String[]{syllables[sid]};
            }
            return null;
        }
        List<String> list = new ArrayList<>(3);
        int cur = start;
        while (cur < end) {
            int nextPlus = line.indexOf('+', cur);
            int tokEnd = (nextPlus < 0 || nextPlus >= end) ? end : nextPlus;
            int sid = parseBase36(line, cur, tokEnd);
            if (sid >= 0 && sid < syllables.length) {
                list.add(syllables[sid]);
            }
            cur = tokEnd + 1;
        }
        return list.isEmpty() ? null : list.toArray(String[]::new);
    }

    private static int parseBase36(String s, int start, int end) {
        int val = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            int d;
            if (c >= '0' && c <= '9') d = c - '0';
            else if (c >= 'a' && c <= 'z') d = 10 + (c - 'a');
            else return -1;
            val = val * 36 + d;
        }
        return val;
    }

    public static String[] getPinyins(char c) {
        if (c < CJK_START || c > CJK_END) return null;
        return getTable()[c - CJK_START];
    }

    public static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= CJK_START && c <= CJK_END) return true;
        }
        return false;
    }

    public static boolean matches(String text, String query) {
        return matchScore(text, query) > 0;
    }

    /**
     * Scores how well {@code query} matches {@code text} via direct substring OR Pinyin
     * (full Pinyin, initials, syllable prefixes, polyphones, and mixed Hanzi+Pinyin).
     * Returns 0 if no match, up to 100 for exact match.
     */
    public static int matchScore(String text, String query) {
        if (text == null || query == null) return 0;
        String q = stripSpaces(query.toLowerCase(Locale.ROOT));
        if (q.isEmpty()) return 1;
        String t = text.toLowerCase(Locale.ROOT);

        // 1. Direct literal match (fastest + highest priority)
        if (t.equals(q)) return 100;
        if (t.startsWith(q)) return 90;
        if (t.contains(q)) return 65;

        String tNoSpace = stripSpaces(t);
        if (tNoSpace.equals(q)) return 95;
        if (tNoSpace.startsWith(q)) return 85;
        if (tNoSpace.contains(q)) return 60;

        // 2. Pinyin matching (only needed when target text contains CJK)
        if (!containsCjk(tNoSpace)) return 0;

        String[][] table = getTable();
        int tLen = tNoSpace.length();
        int qLen = q.length();
        // Memoized DP table reused across start positions: 0 = unvisited, 1 = false, 2 = full-text match, 3 = prefix match
        byte[] memo = new byte[(tLen + 1) * (qLen + 1)];

        for (int start = 0; start < tLen; start++) {
            // Clear memo only for indices we might revisit when trying a later start position
            if (start > 0) {
                java.util.Arrays.fill(memo, (byte) 0);
            }
            int res = dfsMatch(tNoSpace, start, q, 0, table, memo, qLen + 1);
            if (res > 0) {
                if (start == 0) {
                    return (res == 2) ? 80 : 70;
                }
                return 48;
            }
        }
        return 0;
    }

    /**
     * Returns: 0 = no match, 2 = matched reaching end of text (whole-word match), 3 = matched mid-text.
     */
    private static int dfsMatch(String text, int ti, String query, int qi, String[][] table, byte[] memo, int stride) {
        int qLen = query.length();
        int tLen = text.length();
        if (qi == qLen) {
            return (ti == tLen) ? 2 : 3;
        }
        if (ti == tLen) {
            return 0;
        }

        int key = ti * stride + qi;
        byte cached = memo[key];
        if (cached != 0) {
            return cached == 1 ? 0 : cached;
        }

        char tc = text.charAt(ti);
        char qc = query.charAt(qi);
        int best = 0;

        // Option A: direct character match (Hanzi, digits, Latin letters, symbols)
        if (tc == qc) {
            best = Math.max(best, dfsMatch(text, ti + 1, query, qi + 1, table, memo, stride));
            if (best == 2) {
                memo[key] = 2;
                return 2;
            }
        }

        // Option B: CJK Pinyin readings match
        if (tc >= CJK_START && tc <= CJK_END) {
            String[] pys = table[tc - CJK_START];
            if (pys != null) {
                int remQ = qLen - qi;
                for (String py : pys) {
                    int pyLen = py.length();
                    if (pyLen == 0 || py.charAt(0) != qc) continue;

                    // B1. Full syllable match (e.g. "bao" for 孢)
                    if (remQ >= pyLen && query.regionMatches(qi, py, 0, pyLen)) {
                        int r = dfsMatch(text, ti + 1, query, qi + pyLen, table, memo, stride);
                        best = pickBetter(best, r);
                        if (best == 2) {
                            memo[key] = 2;
                            return 2;
                        }
                    }

                    // B2. Single initial-letter match (e.g. "b" for 孢 -> enables "bzh", "baozh", "bz花")
                    if (pyLen > 1) {
                        int r = dfsMatch(text, ti + 1, query, qi + 1, table, memo, stride);
                        best = pickBetter(best, r);
                        if (best == 2) {
                            memo[key] = 2;
                            return 2;
                        }
                    }

                    // B3. Two-letter Mandarin initial match (zh / ch / sh)
                    if (pyLen > 2 && remQ >= 2 && py.charAt(1) == 'h'
                            && (qc == 'z' || qc == 'c' || qc == 's')
                            && query.charAt(qi + 1) == 'h') {
                        int r = dfsMatch(text, ti + 1, query, qi + 2, table, memo, stride);
                        best = pickBetter(best, r);
                        if (best == 2) {
                            memo[key] = 2;
                            return 2;
                        }
                    }

                    // B4. Mid-typing prefix on the final query token (e.g. "baoz", "baozih", "zuans")
                    if (remQ < pyLen && py.regionMatches(0, query, qi, remQ)) {
                        int r = (ti + 1 == tLen) ? 2 : 3;
                        best = pickBetter(best, r);
                        if (best == 2) {
                            memo[key] = 2;
                            return 2;
                        }
                    }
                }
            }
        }

        memo[key] = (best == 0) ? (byte) 1 : (byte) best;
        return best;
    }

    private static int pickBetter(int a, int b) {
        if (a == 2 || b == 2) return 2;
        if (a == 3 || b == 3) return 3;
        return 0;
    }

    private static String stripSpaces(String s) {
        if (s.indexOf(' ') < 0 && s.indexOf('\t') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) sb.append(c);
        }
        return sb.toString();
    }
}
