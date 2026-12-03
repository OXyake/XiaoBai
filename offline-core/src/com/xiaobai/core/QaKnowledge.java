package com.xiaobai.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.Charset;

/** Bounded signed-asset adapter; index remains data-only, router owns admission. */
public final class QaKnowledge implements LocalRouter.Knowledge {
    public static final int MAX_BYTES = 524288;
    private final LocalQa index;

    private QaKnowledge(LocalQa value) { index = value; }
    public int size() { return index.size(); }
    public int aliasCount() { return index.keyCount(); }

    /** Owns and closes input on every path; no partially parsed index escapes. */
    public static QaKnowledge load(InputStream input) throws IOException {
        if (input == null) throw new IOException("QA input missing");
        String text;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (n == 0) throw new IOException("QA empty read");
                if (n > MAX_BYTES - bytes.size()) throw new IOException("QA byte limit");
                bytes.write(buffer, 0, n);
            }
            text = Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } finally { input.close(); }
        try {
            if (text.isEmpty() || !text.endsWith("\n")) throw new IllegalArgumentException("QA framing");
            // Bound allocations before splitting even a malformed signed asset.
            int lineCount = 0, lineStart = 0;
            for (int i = 0; i < text.length(); i++) {
                if (i - lineStart > 2330) throw new IllegalArgumentException("QA line limit");
                if (text.charAt(i) == '\n') {
                    if (++lineCount > LocalQa.MAX_ENTRIES) throw new IllegalArgumentException("QA row limit");
                    lineStart = i + 1;
                }
            }
            String[] lines = text.split("\n", -1);
            int count = lines.length - 1;
            if (count < 1 || count > LocalQa.MAX_ENTRIES) throw new IllegalArgumentException("QA row limit");
            LocalQa.Entry[] entries = new LocalQa.Entry[count];
            for (int i = 0; i < count; i++) {
                String[] fields = lines[i].split("\t", -1);
                if (fields.length < 3 || fields.length > 18) throw new IllegalArgumentException("QA alias limit");
                for (String field : fields) {
                    if (field.isEmpty() || !field.equals(field.trim())) throw new IllegalArgumentException("QA field");
                }
                if (!fields[0].matches("101|102|104|119|120|136|137|141"))
                    throw new IllegalArgumentException("QA face");
                if (fields[1].length() > 256) throw new IllegalArgumentException("QA answer limit");
                String[] aliases = new String[fields.length - 3];
                System.arraycopy(fields, 3, aliases, 0, aliases.length);
                entries[i] = new LocalQa.Entry(fields[2], aliases, fields[1], Integer.parseInt(fields[0]));
            }
            return new QaKnowledge(new LocalQa(entries));
        } catch (IllegalArgumentException e) { throw new IOException("Invalid QA asset", e); }
    }

    @Override public Decision lookup(String text, boolean woke) {
        LocalQa.Entry entry = index.lookup(text);
        return entry == null ? null : new Decision("reply", entry.answer, "", entry.face, woke);
    }
}
