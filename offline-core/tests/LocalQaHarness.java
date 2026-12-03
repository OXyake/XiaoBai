package com.xiaobai.core;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Host-only executable contract for the real, dependency-free LocalQa class. */
public final class LocalQaHarness {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void invalid(Runnable action) {
        boolean caught = false;
        try { action.run(); } catch (IllegalArgumentException expected) { caught = true; }
        check(caught, "expected IllegalArgumentException");
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static LocalQa.Entry entry(String question, String... keywords) {
        return new LocalQa.Entry(question, keywords, "本地百科答案", 136);
    }

    private static LocalQa index(LocalQa.Entry... entries) { return new LocalQa(entries); }

    private static void emptyAndBasic() {
        LocalQa empty = index();
        check(empty.size() == 0 && empty.keyCount() == 0 && empty.totalChars() == 0, "empty stats");
        check(empty.lookup("太阳为什么发光") == null, "empty miss");
        LocalQa.Entry e = entry("太阳为什么发光", "太阳的光从哪里来");
        LocalQa qa = index(e);
        check(qa.lookup(e.question) == e, "canonical question indexed even if absent from keywords");
        check(qa.lookup(e.keywords()[0]) == e, "explicit alias hit");
        check(qa.size() == 1 && qa.keyCount() == 2, "counts");
        check(qa.totalChars() == e.question.length() + e.answer.length()
                + e.keywords()[0].length(), "raw text accounting");
        check(qa.lookup("月亮为什么发光") == null, "unknown miss");
        check(qa.lookup(e.question).answer.equals("本地百科答案"), "answer preserved");
        check(qa.lookup(e.question).face == 136, "face is data");
        LocalQa.Entry noAliases = entry("什么是重力");
        check(index(noAliases).lookup(noAliases.question) == noAliases, "no aliases needed");
    }

    private static void normalization() {
        LocalQa.Entry e = entry("太阳为什么发光", "太阳怎么发光");
        LocalQa qa = index(e);
        for (String query : new String[] {"太阳为什么发光？", " 太阳为什么发光! ",
                "\u3000太阳为什么发光。？！ \u00a0", "太阳怎么发光??"}) {
            check(qa.lookup(query) == e, "bounded edge normalization: " + query);
        }
        LocalQa decorated = index(entry(" \u3000什么是重力？！\u00a0 "));
        check(decorated.lookup("什么是重力") != null, "same catalog/query normalization");
        LocalQa.Entry unicode = entry("\ud840\udc00是什么字");
        check(index(unicode).lookup(unicode.question + "？") == unicode, "paired supplementary text");
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            LocalQa ascii = index(entry("DNA是什么"), entry("dna是什么"));
            check(ascii.keyCount() == 2, "no case folding or locale dependence");
            check(ascii.lookup("Dna是什么") == null, "case is preserved");
        } finally { Locale.setDefault(original); }
    }

    private static void conservativeMisses() {
        LocalQa qa = index(entry("太阳为什么发光"));
        for (String query : new String[] {"太阳", "为什么发光", "太阳发光", "太阳为啥发光",
                "别回答太阳为什么发光", "不想知道太阳为什么发光", "太阳为什么发光不是我要问的",
                "播放太阳为什么发光", "讲太阳为什么发光的故事", "他说太阳为什么发光",
                "‘太阳为什么发光’", "\"太阳为什么发光\"", "太阳为什么发光？月亮呢",
                "太阳为什么发光。播放音乐", "太阳 为什么发光", "太阳，为什么发光",
                "请问太阳为什么发光", "公子小哥太阳为什么发光", "太阳为什么发光吗", "？太阳为什么发光"}) {
            check(qa.lookup(query) == null, "no embedded/rewritten question hit: " + query);
        }
        LocalQa punctuation = index(entry("1.5是什么"), entry("15是什么"), entry("x-y是什么"), entry("xy是什么"));
        check(punctuation.keyCount() == 4, "internal punctuation retained");
        check(!punctuation.lookup("1.5是什么").question.equals(punctuation.lookup("15是什么").question), "decimal distinct");
        check(index(entry("版本1.")).lookup("版本1") == null, "terminal decimal dot retained");
    }

    private static void invalidQueries() {
        LocalQa qa = index(entry("太阳为什么发光"));
        for (String query : new String[] {null, "", " ", "\u3000", "？！。", "+++", "\ud83d\ude00",
                "太阳为什么发光\n", "\t太阳为什么发光", "太阳为什么发光\u0000",
                "太阳为什么发光\u007f", "太阳为什么发光\u0085", "太阳为什么发光\u200b",
                "太阳为什么发光\u202e", "太阳为什么发光\u2028", "太阳为什么发光\u2029",
                "太阳为什么发光\ud800", "太阳为什么发光\udc00", "太阳为什么发光\ud800x",
                repeat('x', 1000000)}) {
            check(qa.lookup(query) == null, "invalid query yields null");
        }
        String q = "太阳为什么发光";
        check(qa.lookup(q + repeat('?', LocalQa.MAX_QUERY_CHARS - q.length())) != null, "raw query exactly at cap");
        check(qa.lookup(q + repeat('?', LocalQa.MAX_QUERY_CHARS + 1 - q.length())) == null, "raw cap before stripping");
        check(qa.lookup(q) != null && qa.size() == 1 && qa.keyCount() == 1, "invalid input has no state effect");
    }

    private static void invalidEntries() {
        invalid(() -> new LocalQa(null));
        invalid(() -> index((LocalQa.Entry) null));
        invalid(() -> new LocalQa.Entry("问题", null, "答案", 136));
        for (String key : new String[] {null, "", " ", "？！。", "+++", "\ud83d\ude00", "问\n题", "问\u0000题",
                "问\u200b题", "问\u202e题", "问\u2028题", "问\u2029题", "问\ud800题", "问\udc00题"}) {
            invalid(() -> entry(key));
            invalid(() -> entry("有效问题", key));
        }
        for (String answer : new String[] {null, "", "\u00a0\u3000 ", "答\t案", "答\n案", "答\u0085案",
                "答\u200b案", "答\u2028案", "答\ud800案"}) {
            invalid(() -> new LocalQa.Entry("有效问题", new String[0], answer, 136));
        }
        // Face is an opaque field, not an instruction or validated hardware enum.
        LocalQa.Entry e = new LocalQa.Entry("有效问题", new String[0], "  答案。  ", Integer.MIN_VALUE);
        check(index(e).lookup("有效问题").answer.equals("  答案。  "), "answer never rewritten");
        check(e.face == Integer.MIN_VALUE, "metadata preserved without hardware policy");
    }

    private static void fieldAndEntryLimits() {
        check(LocalQa.MAX_ENTRIES == 512 && LocalQa.MAX_KEYWORDS_PER_ENTRY == 16
                && LocalQa.MAX_KEYS == 4096 && LocalQa.MAX_QUESTION_CHARS == 128
                && LocalQa.MAX_QUERY_CHARS == 256 && LocalQa.MAX_ANSWER_CHARS == 512
                && LocalQa.MAX_TOTAL_CHARS == 262144, "published limit contract");
        String key = repeat('问', LocalQa.MAX_QUESTION_CHARS);
        String answer = repeat('答', LocalQa.MAX_ANSWER_CHARS);
        LocalQa.Entry e = new LocalQa.Entry(key, new String[]{key}, answer, 136);
        check(index(e).lookup(key) == e, "exact field maxima");
        check(index(e).lookup(key + "？") == e, "query decoration above question cap");
        check(index(e).lookup(key + "问") == null, "normalized question length cap");
        invalid(() -> entry(key + "问"));
        invalid(() -> entry("问题", key + "问"));
        invalid(() -> entry(repeat(' ', 128) + "问"));
        invalid(() -> new LocalQa.Entry("问题", new String[0], answer + "答", 136));
        String[] aliases = new String[LocalQa.MAX_KEYWORDS_PER_ENTRY];
        Arrays.fill(aliases, "相同别名");
        check(index(entry("问题", aliases)).keyCount() == 2, "alias maximum before dedupe");
        String[] tooMany = Arrays.copyOf(aliases, aliases.length + 1);
        tooMany[aliases.length] = aliases[0];
        invalid(() -> entry("问题", tooMany));
        LocalQa.Entry[] rows = new LocalQa.Entry[LocalQa.MAX_ENTRIES];
        for (int i = 0; i < rows.length; i++) rows[i] = entry("问题" + i);
        check(index(rows).size() == rows.length, "entry count maximum");
        LocalQa.Entry[] over = Arrays.copyOf(rows, rows.length + 1);
        over[rows.length] = entry("额外问题");
        invalid(() -> index(over));
        check(index(rows).lookup("问题511") != null, "last entry remains indexed");
    }

    private static LocalQa.Entry[] rowsForKeys(int count) {
        int width = LocalQa.MAX_KEYWORDS_PER_ENTRY + 1;
        LocalQa.Entry[] rows = new LocalQa.Entry[(count + width - 1) / width];
        int cursor = 0;
        for (int i = 0; i < rows.length; i++) {
            String question = "问题" + cursor++;
            String[] aliases = new String[Math.min(width - 1, count - cursor)];
            for (int j = 0; j < aliases.length; j++) aliases[j] = "问题" + cursor++;
            rows[i] = entry(question, aliases);
        }
        return rows;
    }

    private static void indexKeyLimit() {
        LocalQa qa = index(rowsForKeys(LocalQa.MAX_KEYS));
        check(qa.keyCount() == LocalQa.MAX_KEYS, "exact key cap accepted");
        for (int i = 0; i < LocalQa.MAX_KEYS; i++) check(qa.lookup("问题" + i) != null, "every bounded key present");
        invalid(() -> index(rowsForKeys(LocalQa.MAX_KEYS + 1)));
        check(qa.lookup("问题4095") != null && qa.lookup("问题4096") == null, "overflow construction isolated");
    }

    private static void totalTextLimit() {
        LocalQa.Entry[] rows = new LocalQa.Entry[100];
        for (int i = 0; i < rows.length; i++) {
            String prefix = "问题" + i;
            String question = prefix + repeat('问', 128 - prefix.length());
            String[] aliases = new String[16];
            Arrays.fill(aliases, question);
            rows[i] = new LocalQa.Entry(question, aliases, repeat('答', i == 99 ? 489 : 445), 136);
        }
        LocalQa qa = index(rows);
        check(qa.totalChars() == LocalQa.MAX_TOTAL_CHARS, "exact total budget accepted");
        check(qa.keyCount() == 100, "duplicate raw chars still charged");
        LocalQa.Entry last = rows[99];
        rows[99] = new LocalQa.Entry(last.question, last.keywords(), last.answer + "答", 136);
        invalid(() -> index(rows));
        check(qa.lookup(last.question).answer.length() == 489, "previous index intact after failed construction");
    }

    private static void collisions() {
        LocalQa.Entry a = entry("太阳为什么发光", "太阳为什么发光？", " 太阳为什么发光! ", "太阳为什么发光");
        check(index(a).keyCount() == 1, "same row normalized duplicate collapse");
        LocalQa.Entry b = entry("另一个问题", "太阳为什么发光？！");
        invalid(() -> index(a, b));
        invalid(() -> index(b, a));
        invalid(() -> index(a, a));
        invalid(() -> index(a, entry("太阳为什么发光!")));
        LocalQa.Entry c = entry("甲问题", "共同问法");
        LocalQa.Entry d = entry("乙问题", "共同问法");
        invalid(() -> index(c, d));
        LocalQa forward = index(entry("什么是日食"), entry("什么是月食"));
        LocalQa reverse = index(entry("什么是月食"), entry("什么是日食"));
        check(forward.lookup("什么是日食").question.equals(reverse.lookup("什么是日食").question), "input order independence");
    }

    @SuppressWarnings("unchecked")
    private static void immutability() throws Exception {
        String[] aliases = {"太阳怎么发光"};
        LocalQa.Entry e = entry("太阳为什么发光", aliases);
        aliases[0] = "污染问题";
        LocalQa.Entry[] rows = {e};
        LocalQa qa = index(rows);
        rows[0] = entry("替换问题");
        e.keywords()[0] = "第二次污染";
        check(qa.lookup("太阳怎么发光") == e, "constructor and accessor defensive copies");
        check(qa.lookup("污染问题") == null && qa.lookup("替换问题") == null, "caller mutations isolated");
        check(qa.lookup(e.question).keywords()[0].equals("太阳怎么发光"), "result array isolated");
        for (Class<?> cls : new Class<?>[]{LocalQa.class, LocalQa.Entry.class}) {
            check(Modifier.isFinal(cls.getModifiers()), "value classes final");
            for (Field f : cls.getDeclaredFields()) {
                check(Modifier.isFinal(f.getModifiers()), "all state final: " + f.getName());
                if (!Modifier.isStatic(f.getModifiers()) && (f.getType().isArray() || Map.class.isAssignableFrom(f.getType()))) {
                    check(Modifier.isPrivate(f.getModifiers()), "mutable container private");
                }
            }
        }
        Field field = LocalQa.class.getDeclaredField("index");
        field.setAccessible(true);
        boolean caught = false;
        try { ((Map<String, LocalQa.Entry>) field.get(qa)).clear(); }
        catch (UnsupportedOperationException expected) { caught = true; }
        check(caught, "backing map itself read-only");
        int chars = qa.totalChars();
        for (int i = 0; i < 10000; i++) {
            check(qa.lookup(e.question) == e, "same immutable result");
            check(qa.lookup("未收录" + i) == null, "miss");
        }
        check(qa.size() == 1 && qa.keyCount() == 2 && qa.totalChars() == chars, "queries never grow index");
    }

    private static void concurrentReads() throws Exception {
        final LocalQa qa = index(rowsForKeys(LocalQa.MAX_KEYS));
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                try {
                    for (int n = 0; n < 10000; n++) {
                        LocalQa.Entry e = qa.lookup("问题" + (n % LocalQa.MAX_KEYS));
                        if (e == null || qa.lookup("不问问题" + n) != null || qa.keyCount() != LocalQa.MAX_KEYS) {
                            throw new AssertionError("concurrent read mismatch");
                        }
                    }
                } catch (Throwable t) { failure.compareAndSet(null, t); }
            });
            threads[i].start();
        }
        for (Thread thread : threads) thread.join();
        check(failure.get() == null, "parallel readers: " + failure.get());
    }

    private static String readString(DataInputStream input) throws Exception {
        int size = input.readInt();
        if (size < 0 || size > 8192) throw new AssertionError("host fixture string size");
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return new String(bytes, "UTF-8");
    }

    private static void realCatalog(String fixture) throws Exception {
        LocalQa.Entry[] entries;
        int keywordCount = 0;
        try (DataInputStream input = new DataInputStream(new FileInputStream(fixture))) {
            int count = input.readInt();
            check(count == 345, "real catalog entries");
            entries = new LocalQa.Entry[count];
            for (int i = 0; i < count; i++) {
                String question = readString(input);
                String answer = readString(input);
                int face = input.readInt();
                int size = input.readInt();
                check(size >= 0 && size <= LocalQa.MAX_KEYWORDS_PER_ENTRY, "fixture keyword bound");
                String[] keywords = new String[size];
                for (int j = 0; j < size; j++) keywords[j] = readString(input);
                keywordCount += size;
                entries[i] = new LocalQa.Entry(question, keywords, answer, face);
            }
            check(input.read() == -1, "fixture exhausted");
        }
        check(keywordCount == 761, "all real aliases collected");
        LocalQa qa = index(entries);
        check(qa.size() == 345 && qa.keyCount() == 761 && qa.totalChars() == 25153, "real catalog complete");
        int canonicalHits = 0;
        int aliasHits = 0;
        for (LocalQa.Entry e : entries) {
            check(qa.lookup(e.question) == e, "canonical answer/face exact");
            canonicalHits++;
            for (String key : e.keywords()) {
                check(qa.lookup(key) == e, "alias answer/face exact: " + key);
                check(qa.lookup("\u3000" + key + "？ ") == e, "decorated alias: " + key);
                for (String other : new String[]{"别回答" + key, "他说" + key, "播放" + key,
                        "\"" + key + "\"", key + "不是我要问的", key + "？播放音乐"}) {
                    check(qa.lookup(other) == null, "no catalog-wide embedding match");
                }
                aliasHits++;
            }
        }
        check(canonicalHits == 345 && aliasHits == 761, "verified complete traversal");
        System.out.println("catalog entries=" + qa.size() + " keys=" + qa.keyCount()
                + " canonical_hits=" + canonicalHits + " alias_hits=" + aliasHits + " total_chars=" + qa.totalChars());
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "basic": emptyAndBasic(); break;
            case "normalization": normalization(); break;
            case "conservative": conservativeMisses(); break;
            case "invalid-query": invalidQueries(); break;
            case "invalid-entry": invalidEntries(); break;
            case "field-limits": fieldAndEntryLimits(); break;
            case "key-limit": indexKeyLimit(); break;
            case "text-limit": totalTextLimit(); break;
            case "collisions": collisions(); break;
            case "immutable": immutability(); break;
            case "concurrent": concurrentReads(); break;
            case "catalog": realCatalog(args[1]); break;
            default: throw new AssertionError("unknown case");
        }
        System.out.println(args[0] + " OK checks=" + checks);
    }
}
