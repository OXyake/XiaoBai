package com.xiaobai.core;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable, data-only encyclopedia index. No loading, routing or output side effects.
 * Callers supply a bounded, parsed catalog and own wake/intent/output policy.
 * Limits count UTF-16 code units, including duplicates in the input text budget.
 */
public final class LocalQa {
    public static final int MAX_ENTRIES = 512;
    public static final int MAX_KEYWORDS_PER_ENTRY = 16;
    public static final int MAX_KEYS = 4096;
    public static final int MAX_QUESTION_CHARS = 128;
    public static final int MAX_QUERY_CHARS = 256;
    public static final int MAX_ANSWER_CHARS = 512;
    public static final int MAX_TOTAL_CHARS = 262144;

    /** Validated value object. Keywords are complete alternative questions, not tokens. */
    public static final class Entry {
        public final String question;
        public final String answer;
        /** Opaque catalog metadata; this class never executes a face command. */
        public final int face;
        private final String[] keywords;

        public Entry(String question, String[] keywords, String answer, int face) {
            requireKey(question);
            if (keywords == null || keywords.length > MAX_KEYWORDS_PER_ENTRY) {
                throw new IllegalArgumentException("keyword count limit");
            }
            String[] copy = keywords.clone();
            for (String keyword : copy) requireKey(keyword);
            if (answer == null || answer.length() > MAX_ANSWER_CHARS
                    || !validText(answer) || stripEdges(answer, false).isEmpty()) {
                throw new IllegalArgumentException("invalid answer");
            }
            this.question = question;
            this.keywords = copy;
            this.answer = answer;
            this.face = face;
        }

        public String[] keywords() { return keywords.clone(); }
    }

    private final Map<String, Entry> index;
    private final int entryCount;
    private final int totalChars;

    /**
     * All-or-nothing construction; invalid input throws IllegalArgumentException.
     * Same-row normalized duplicates collapse. Cross-row collisions are errors,
     * even for equal answers, so reordering rows never changes a selected answer.
     * Empty catalogs are valid; null catalogs/rows are not.
     */
    public LocalQa(Entry[] entries) {
        if (entries == null || entries.length > MAX_ENTRIES) {
            throw new IllegalArgumentException("entry count limit");
        }
        Entry[] snapshot = entries.clone();
        int chars = 0;
        for (Entry entry : snapshot) {
            if (entry == null) throw new IllegalArgumentException("null entry");
            // Each Entry has already enforced its per-field bounds. The running
            // total is checked per row, well before int overflow is possible.
            chars += entry.question.length() + entry.answer.length();
            for (String keyword : entry.keywords) chars += keyword.length();
            if (chars > MAX_TOTAL_CHARS) throw new IllegalArgumentException("catalog text limit");
        }
        Map<String, Entry> built = new TreeMap<String, Entry>();
        for (Entry entry : snapshot) {
            Set<String> keys = new TreeSet<String>();
            keys.add(normalizeKey(entry.question));
            for (String keyword : entry.keywords) keys.add(normalizeKey(keyword));
            for (String key : keys) {
                if (built.containsKey(key)) throw new IllegalArgumentException("ambiguous question");
                if (built.size() == MAX_KEYS) throw new IllegalArgumentException("index key limit");
                built.put(key, entry);
            }
        }
        index = Collections.unmodifiableMap(built);
        entryCount = snapshot.length;
        totalChars = chars;
    }

    public int size() { return entryCount; }
    public int keyCount() { return index.size(); }
    public int totalChars() { return totalChars; }

    /**
     * Whole-question lookup, or null for a miss/invalid/oversized query. No fuzzy
     * match, substring search, grammar rewrite, query cache or retained query.
     * Raw length is checked before normalization. Tree lookup bounds work by
     * O(MAX_QUERY_CHARS + MAX_QUESTION_CHARS * log(MAX_KEYS)).
     */
    public Entry lookup(String query) {
        if (query == null || query.length() > MAX_QUERY_CHARS || !validText(query)) return null;
        String key = normalizeKey(query);
        if (key.isEmpty() || key.length() > MAX_QUESTION_CHARS) return null;
        return index.get(key);
    }

    private static void requireKey(String text) {
        if (text == null || text.length() > MAX_QUESTION_CHARS || !validText(text)
                || normalizeKey(text).isEmpty()) {
            throw new IllegalArgumentException("invalid question");
        }
    }

    private static String normalizeKey(String text) {
        String key = stripEdges(text, true);
        // Punctuation-only or symbol-only questions never create usable keys.
        for (int i = 0; i < key.length();) {
            int cp = Character.codePointAt(key, i);
            if (Character.isLetterOrDigit(cp)) return key;
            i += Character.charCount(cp);
        }
        return "";
    }

    private static String stripEdges(String text, boolean question) {
        int start = 0;
        int end = text.length();
        while (start < end && space(text.charAt(start))) start++;
        while (end > start && (space(text.charAt(end - 1))
                || (question && sentenceEnd(text.charAt(end - 1))))) end--;
        return text.substring(start, end);
    }

    private static boolean space(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean sentenceEnd(char c) {
        // Keep ASCII dots (decimal numbers), quotes and interior punctuation.
        return c == '?' || c == '!' || c == '？' || c == '！' || c == '。';
    }

    private static boolean validText(String text) {
        for (int i = 0; i < text.length();) {
            int cp = Character.codePointAt(text, i);
            int type = Character.getType(cp);
            if (Character.isISOControl(cp) || type == Character.FORMAT
                    || type == Character.SURROGATE || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR) return false;
            i += Character.charCount(cp);
        }
        return true;
    }
}
