package com.xiaobai.bilimusic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Title-based candidate matcher for song-request disambiguation.
 *
 * Re-ranks search candidates so the best title match for the user's request
 * is played first. Prevents a well-known failure mode where a Subsonic
 * server returns fuzzy matches in a bad order, e.g. the Japanese song
 * 「しとど晴天大迷惑」 outranking 周杰伦's 「晴天」 for a 「晴天」 request.
 *
 * Scoring tiers (per whitespace-separated keyword token):
 *   exact title match      -> 100
 *   title starts with token -> 85
 *   title contains token   -> 75
 *   title is prefix of token (min 2 chars) -> 70
 *   full char coverage (non-contiguous)    -> 55
 *   partial char coverage ratio r         -> 25 + round(r * 30)
 *
 * Script compatibility: a title prefix anchored in a script absent from the
 * query (e.g. the Hiragana prefix of 「しとど晴天大迷惑」 for a Han query)
 * penalizes the score by 15 per distinct foreign script, capped at 30.
 * Foreign-script suffixes such as 「晴天 (Live)」 are not penalized.
 *
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class TrackMatcher {

    private TrackMatcher() { }

    /** Characters stripped before matching: whitespace, punctuation, symbols. */
    private static final Pattern STRIP_PATTERN = Pattern.compile(
            "[\\s\\u3000.,!?;:'\"()\\[\\]{}<>·、。！？；：（）【】《》“”‘’\\-_/\\\\~～&+#]+");

    private static final int SCORE_EXACT = 100;
    private static final int SCORE_PREFIX = 85;
    private static final int SCORE_CONTAINS = 75;
    private static final int SCORE_QUERY_SUFFIX = 70;
    private static final int SCORE_FULL_COVERAGE = 55;
    private static final int SCORE_PARTIAL_MIN = 25;
    private static final int SCORE_PARTIAL_RANGE = 30;
    private static final int SCRIPT_PENALTY = 15;
    private static final int SCRIPT_PENALTY_CAP = 30;
    /** Accepted suffixes that do not change the song identity (e.g. live/cover). */
    private static final String[] TITLE_TAGS = {"live", "现场", "现场版", "cover", "翻唱", "纯音乐"};

    /**
     * 版本/编制后缀：库里的曲名常带这些标注（「虫儿飞（儿童合唱版）」）。
     * 只接受“请求名 + 版本后缀”这种结构，避免把另一首歌当成点播结果。
     */
    private static final Pattern VERSION_TAIL = Pattern.compile(
            "(?:live|cover|dj|remix|inst|instrumental|acoustic|remaster(?:ed)?"
            + "|伴奏|纯音乐|翻唱|现场|合唱|童声|儿童|儿歌|女声|男声|钢琴|吉他|古筝|"
            + "完整|高清|超清|无损|慢摇|加速|降调|升调|片段|铃声|版)+");

    /** Script buckets: 0=Han, 1=Kana, 2=Hangul, 3=Latin. */
    private static final int SCRIPT_HAN = 0;
    private static final int SCRIPT_KANA = 1;
    private static final int SCRIPT_HANGUL = 2;
    private static final int SCRIPT_LATIN = 3;

    /**
     * Scores how well a candidate title matches the song-request keyword.
     * Returns 0 when there is no meaningful overlap.
     */
    public static int matchScore(String keyword, String title) {
        if (keyword == null || title == null) return 0;
        String trimmed = keyword.trim();
        if (trimmed.isEmpty()) return 0;
        String[] tokens = trimmed.split("[\\s\\u3000]+");
        int best = 0;
        for (int i = 0; i < tokens.length; i++) {
            int score = scoreToken(tokens[i], title);
            if (score > best) best = score;
        }
        return best;
    }

    /**
     * Re-ranks candidates by descending match score against the keyword.
     * The sort is stable: candidates with equal scores keep the server order.
     * Never mutates the input list and never drops candidates.
     *
     * Implemented as an insertion sort (not Collections.sort + Comparator):
     * d8 8.x crashes with an internal error when dexing class files that
     * declare generic type arguments, bridge methods or EnclosingMethod
     * attributes (e.g. any Comparator&lt;T&gt; implementation, anonymous or
     * non-static inner class). A hand-rolled sort keeps this class free of
     * such constructs and stays trivially stable for small candidate lists.
     */
    public static List<BiliTrack> rankCandidates(String keyword, List<BiliTrack> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new ArrayList<BiliTrack>();
        }
        List<BiliTrack> ranked = new ArrayList<BiliTrack>(candidates);
        if (keyword == null || keyword.trim().isEmpty()) {
            return ranked;
        }
        // Stable insertion sort: move strictly-worse candidates to the right.
        for (int i = 1; i < ranked.size(); i++) {
            BiliTrack current = ranked.get(i);
            int j = i - 1;
            while (j >= 0 && matchScore(keyword, ranked.get(j).title) < matchScore(keyword, current.title)) {
                ranked.set(j + 1, ranked.get(j));
                j--;
            }
            ranked.set(j + 1, current);
        }
        return ranked;
    }

    private static int scoreToken(String token, String title) {
        String k = normalizeForMatch(token);
        if (k.isEmpty()) return 0;
        String t = normalizeForMatch(title);
        if (t.isEmpty()) return 0;

        int base;
        if (t.equals(k)) {
            base = SCORE_EXACT;
        } else if (t.startsWith(k)) {
            // Another longer title is not the requested song. It remains a
            // weaker fuzzy candidate, never a replacement for the request.
            base = SCORE_CONTAINS;
        } else if (t.indexOf(k) >= 0) {
            base = SCORE_CONTAINS;
        } else if (k.startsWith(t) && t.length() >= 2) {
            base = SCORE_QUERY_SUFFIX;
        } else {
            int matched = 0;
            for (int i = 0; i < k.length(); i++) {
                if (t.indexOf(k.charAt(i)) >= 0) matched++;
            }
            if (matched == 0) return 0;
            base = SCORE_PARTIAL_MIN
                    + (int) Math.round((double) matched / (double) k.length() * SCORE_PARTIAL_RANGE);
        }
        return Math.max(0, base - scriptMismatchPenalty(k, t));
    }

    /**
     * Whether the parsed title is the requested title rather than another
     * song that merely contains or extends the title. Punctuation and common
     * live/cover tags are ignored; other text disqualifies the candidate.
     */
    public static boolean isExactTitle(String keyword, String title) {
        String query = normalizeForMatch(keyword);
        String candidate = normalizeForMatch(title);
        if (query.isEmpty() || candidate.isEmpty()) return false;
        if (candidate.equals(query)) return true;
        String rest = candidate.startsWith(query) ? candidate.substring(query.length()) : "";
        if (rest.isEmpty() || rest.length() > 12) return false;
        for (int i = 0; i < TITLE_TAGS.length; i++) {
            if (rest.equals(TITLE_TAGS[i])) return true;
        }
        return VERSION_TAIL.matcher(rest).matches();
    }

    private static int scriptMismatchPenalty(String query, String title) {
        boolean[] allowed = new boolean[4];
        for (int i = 0; i < query.length(); i++) {
            int script = scriptIndex(query.charAt(i));
            if (script >= 0) allowed[script] = true;
        }
        // Only the title prefix preceding the first occurrence of a query char is
        // penalized: 「しとど晴天大迷惑」 is anchored in Japanese, while the Latin
        // suffix in 「晴天 (Live)」 is a harmless tag that must not be penalized.
        int first = title.length();
        for (int i = 0; i < title.length(); i++) {
            if (query.indexOf(title.charAt(i)) >= 0) {
                first = i;
                break;
            }
        }
        boolean[] penalized = new boolean[4];
        int penalty = 0;
        for (int i = 0; i < first; i++) {
            int script = scriptIndex(title.charAt(i));
            if (script >= 0 && !allowed[script] && !penalized[script]) {
                penalized[script] = true;
                penalty += SCRIPT_PENALTY;
            }
        }
        return Math.min(SCRIPT_PENALTY_CAP, penalty);
    }

    /**
     * Returns the script bucket for a character, or -1 for neutral chars
     * (digits, whitespace, punctuation, unknown code points).
     * Manual range checks keep this Android 4.4 compatible (Character.getScript
     * requires API 24+).
     */
    private static int scriptIndex(int ch) {
        if ((ch >= 0x4E00 && ch <= 0x9FFF) || (ch >= 0x3400 && ch <= 0x4DBF)) return SCRIPT_HAN;
        if ((ch >= 0x3040 && ch <= 0x309F) || (ch >= 0x30A0 && ch <= 0x30FF)) return SCRIPT_KANA;
        if (ch >= 0xAC00 && ch <= 0xD7A3) return SCRIPT_HANGUL;
        if ((ch >= 0x0041 && ch <= 0x005A) || (ch >= 0x0061 && ch <= 0x007A)
                || (ch >= 0x00C0 && ch <= 0x024F)
                || (ch >= 0xFF21 && ch <= 0xFF3A) || (ch >= 0xFF41 && ch <= 0xFF5A)) return SCRIPT_LATIN;
        return -1;
    }

    private static String normalizeForMatch(String text) {
        if (text == null) return "";
        return STRIP_PATTERN.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
    }
}
