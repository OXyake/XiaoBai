package com.xiaobai.core;

import android.os.Handler;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 云端对话桥：单线程、单飞（新问题覆盖旧问题），结果回到主线程。
 * 两种模式，全部在机器人本机完成，不经过任何局域网主机：
 *   direct —— 设备直连智谱（key 存在应用私有目录），流式读到第一句完整话就播；
 *   proxy  —— 旧模式，配置里给了 url 才启用。
 * 任何异常都当失败，由调用方降级到本地话术。
 */
public final class LlmBridge {
    public interface Callback { void onChat(long token, Reply reply, int latencyMs); }

    /** 一次云端结果：要么是文字回答，要么是一个待执行的工具调用。 */
    public static final class Reply {
        public final String text, tool, args;
        private Reply(String text, String tool, String args) { this.text = text; this.tool = tool; this.args = args; }
        static Reply ofText(String t) { return new Reply(t, null, null); }
        static Reply ofTool(String n, String a) { return new Reply(null, n, a); }
        public boolean hasTool() { return tool != null; }
    }

    private static final String TAG = "XiaobaiCore";
    private static final String DEFAULT_PERSONA =
            "你是机器人公子小哥，像个五六岁的小男孩，说话憨声憨气、活泼，爱用短句。"
            + "回答只讲一句到两句，总长不超过四十个字，不要列点、不要解释自己在做什么。";
    /** 工具清单：执行不在这里——工具会被编译成规范话术交给本地路由。 */
    static final String[] TOOL_NAMES = { "play_music", "tell_story", "get_weather", "set_alarm",
            "remind_in", "list_alarms", "set_volume", "turn_head", "stop_media" };
    private static final java.util.Set<String> TOOLS = new java.util.HashSet<String>(java.util.Arrays.asList(TOOL_NAMES));
    private static final String TOOL_GUIDE =
            "当用户想听歌或儿歌、听故事、查天气、设闹钟或定时提醒、查闹钟、调音量、让转头、停止播放时，"
            + "必须调用对应工具来完成动作，不要只用文字回答；其他内容正常简短回答。"
            + "相对时间（如十分钟后、一会儿）用 remind_in；只有明确的钟点（如明早七点半）才用 set_alarm。"
            + "转头只填 left/right/center，听不出方向就不要调用转头工具。";
    private static final long HISTORY_TTL_MS = 90000L;
    private static final int HISTORY_TURNS = 4;

    private static final class Turn {
        final long at; final String user, assistant;
        Turn(long at, String user, String assistant) { this.at = at; this.user = user; this.assistant = assistant; }
    }
    private final java.util.ArrayDeque<Turn> history = new java.util.ArrayDeque<Turn>();

    private final VoiceConfig config;
    private final Handler main;
    private final Callback callback;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    public LlmBridge(VoiceConfig config, Handler main, Callback callback) {
        this.config = config;
        this.main = main;
        this.callback = callback;
    }

    public boolean enabled() {
        if (config == null || !config.chatEnabled()) return false;
        if (config.direct()) return key().length() > 0;
        return config.chatUrl().length() > 0;
    }

    private String key() {
        String path = config.apiKeyFile();
        if (path.length() == 0) return "";
        File f = new File(path);
        if (!f.isFile() || !f.canRead()) return "";
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(4096L, f.length() + 1L)];
            int n = in.read(buf);
            return new String(buf, 0, Math.max(0, n), "UTF-8").trim();
        } catch (Exception e) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    public void ask(final String question, final long token) {
        if (!enabled()) return;
        final boolean direct = config.direct();
        worker.execute(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                Reply reply = null;
                String err = "";
                try {
                    reply = direct ? askDirect(question, t0) : askProxy(question, t0);
                } catch (Exception e) {
                    err = e.getClass().getSimpleName();
                    if (e.getMessage() != null && e.getMessage().length() > 0) err += ":" + e.getMessage();
                }
                if (reply != null && !reply.hasTool()
                        && (reply.text == null || reply.text.length() == 0)) {
                    reply = null;
                    err = err.length() == 0 ? "empty" : err;
                }
                final int ms = (int) (System.currentTimeMillis() - t0);
                final Reply out = reply;
                if (reply != null) rememberTurn(question, reply, t0);
                Log.i(TAG, "CHAT_DONE mode=" + (direct ? "direct" : "proxy")
                        + " ok=" + (out != null) + " tool=" + (out == null ? "-" : String.valueOf(out.tool))
                        + " ms=" + ms
                        + " len=" + (out == null || out.text == null ? 0 : out.text.length()) + " err=" + err);
                main.post(new Runnable() {
                    @Override public void run() { callback.onChat(token, out, ms); }
                });
            }
        });
    }

    /** 短期上下文：TTL 内最多 4 轮，超时自动过期，不做持久化。 */
    void rememberTurn(String question, Reply reply, long now) {
        pruneHistory(now);
        String answer = reply.tool != null ? "（已为用户执行：" + reply.tool + "）" : reply.text;
        if (answer == null || answer.length() == 0) return;
        if (history.size() >= HISTORY_TURNS) history.pollFirst();
        history.addLast(new Turn(now, question, answer));
    }

    void pruneHistory(long now) {
        while (!history.isEmpty() && now - history.peekFirst().at > HISTORY_TTL_MS) history.pollFirst();
    }

    // ---------------------------------------------------------------- direct

    /** 非流式 + 工具表：persona 限 40 字，整段响应本来就短，换工具能力更稳。 */
    private Reply askDirect(String question, long t0) throws Exception {
        JSONObject body = buildBody(question, t0);
        HttpsURLConnection conn = (HttpsURLConnection) new URL(config.endpoint()).openConnection();
        conn.setSSLSocketFactory(Tls12.factory());
        conn.setConnectTimeout(config.connectTimeoutMs());
        conn.setReadTimeout(config.readTimeoutMs());
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Authorization", "Bearer " + key());
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Connection", "close");
        try {
            OutputStream os = conn.getOutputStream();
            os.write(body.toString().getBytes("UTF-8"));
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            if (code != 200) throw new IllegalStateException("http_" + code);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 131072) break;
            }
            in.close();
            Reply reply = parseReply(bo.toString("UTF-8"));
            if (reply != null && !reply.hasTool()) {
                String text = cap(clean(reply.text), config.maxChars());
                reply = text.length() >= 2 ? Reply.ofText(text) : null;
            }
            return reply;
        } finally {
            conn.disconnect();
        }
    }

    /** 组装请求体：system + TTL 内的历史 + 本轮问题 + 工具表。包级可见便于主机测试。 */
    JSONObject buildBody(String question, long now) throws org.json.JSONException {
        pruneHistory(now);
        JSONObject body = new JSONObject();
        body.put("model", config.model());
        body.put("stream", false);
        body.put("temperature", 0.75);
        body.put("max_tokens", 220);
        JSONArray messages = new JSONArray();
        String persona = config.persona();
        messages.put(new JSONObject().put("role", "system")
                .put("content", (persona.length() == 0 ? DEFAULT_PERSONA : persona) + TOOL_GUIDE));
        for (Turn t : history) {
            messages.put(new JSONObject().put("role", "user").put("content", t.user));
            messages.put(new JSONObject().put("role", "assistant").put("content", t.assistant));
        }
        messages.put(new JSONObject().put("role", "user").put("content", question));
        body.put("messages", messages);
        body.put("tools", toolsJson());
        return body;
    }

    private static JSONObject param(String name, String type, String desc) throws org.json.JSONException {
        return new JSONObject().put("name", name).put("type", type).put("description", desc);
    }

    private static JSONArray params(JSONObject... items) {
        JSONArray array = new JSONArray();
        for (JSONObject item : items) array.put(item);
        return array;
    }

    private static JSONObject tool(String name, String desc, JSONArray params) throws org.json.JSONException {
        JSONObject function = new JSONObject().put("name", name).put("description", desc)
                .put("parameters", new JSONObject().put("type", "object")
                        .put("properties", new JSONObject()));
        JSONObject properties = function.getJSONObject("parameters").getJSONObject("properties");
        for (int i = 0; i < params.length(); i++) {
            JSONObject p = params.getJSONObject(i);
            properties.put(p.getString("name"), new JSONObject()
                    .put("type", p.getString("type")).put("description", p.getString("description")));
        }
        return new JSONObject().put("type", "function").put("function", function);
    }

    private static JSONArray toolsJson() throws org.json.JSONException {
        JSONArray tools = new JSONArray();
        tools.put(tool("play_music", "按歌名、歌手或类型播放音乐；children=true 时播放儿歌。query 可为空表示随机播放。",
                params(param("query", "string", "歌曲名、歌手或类型，如 晴天/周杰伦/轻音乐；可为空"),
                        param("children", "boolean", "是否播放儿歌"))));
        tools.put(tool("tell_story", "讲故事。name 为具体故事名；用户没点名时传空字符串由机器人自选。",
                params(param("name", "string", "故事名，如 三只小猪/白雪公主；可为空"))));
        tools.put(tool("get_weather", "查询天气。when 只能取：今天/明天/后天/大后天/未来七天。",
                params(param("city", "string", "只有用户明确说出城市时才填城市名；没说城市必须留空，不要猜"),
                        param("when", "string", "今天/明天/后天/大后天/未来七天，默认今天"))));
        tools.put(tool("set_alarm", "设置指定时间的闹钟。",
                params(param("date", "string", "今天/明天/后天/每天，默认明天"),
                        param("hour", "integer", "0-23 的整数小时"),
                        param("minute", "integer", "0-59 的整数分钟，默认 0"))));
        tools.put(tool("remind_in", "N 分钟后提醒用户做事。",
                params(param("minutes", "integer", "1-120 的整数分钟数"))));
        tools.put(tool("list_alarms", "播报当前已设置的闹钟列表。", params()));
        tools.put(tool("set_volume", "调节音量。level 和 direction 二选一。",
                params(param("level", "integer", "1-15 的目标音量档位，绝对设置时用"),
                        param("direction", "string", "up 调大 / down 调小，相对调节时用"))));
        tools.put(tool("turn_head", "让机器人转头。direction 取 left/center/right。",
                params(param("direction", "string", "left 向左 / right 向右 / center 回正"))));
        tools.put(tool("stop_media", "停止当前音乐或故事播放。", params()));
        return tools;
    }

    /** 解析非流式响应：tool_calls 优先，其次正文。包级可见便于主机测试。 */
    static Reply parseReply(String raw) {
        try {
            JSONObject d = new JSONObject(raw);
            if (d.optJSONObject("error") != null) return null;
            JSONArray choices = d.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg == null) return null;
            JSONArray calls = msg.optJSONArray("tool_calls");
            if (calls != null && calls.length() > 0) {
                JSONObject fn = calls.getJSONObject(0).optJSONObject("function");
                if (fn != null) {
                    String name = fn.optString("name", "").trim();
                    if (TOOLS.contains(name)) return Reply.ofTool(name, fn.optString("arguments", "{}"));
                }
            }
            String text = msg.optString("content", "").trim();
            return text.length() > 0 ? Reply.ofText(text) : null;
        } catch (Exception e) {
            return null;
        }
    }



    /** 去掉 markdown 标记和断在半截的连词尾巴。 */
    private static String clean(String raw) {
        String s = raw.replace("*", "").replace("#", "").replace("`", "").trim();
        String[] tails = { "不过", "但是", "因为", "反正", "然后", "所以", "如果", "可能",
                "而且", "并且", "可是", "就", "还", "要", "会", "有", "是", "的", "了", "和", "在" };
        for (int round = 0; round < 3; round++) {
            int br = Math.max(s.lastIndexOf('，'), s.lastIndexOf(','));
            if (br < 0 || s.length() < 12) break;
            String tail = s.substring(br + 1).replaceAll("[。！？!?…~～]", "").trim();
            boolean cut = tail.length() < 4;
            if (!cut) for (String t : tails) if (tail.endsWith(t)) { cut = true; break; }
            if (!cut) break;
            s = s.substring(0, br) + "。";
        }
        if (s.length() > 0 && "。！？!?…~～".indexOf(s.charAt(s.length() - 1)) < 0) s += "。";
        return s;
    }

    private static String cap(String s, int limit) {
        if (s.length() <= limit) return s;
        String head = s.substring(0, limit);
        int br = Math.max(head.lastIndexOf('，'), head.lastIndexOf(','));
        if (br >= 12) head = head.substring(0, br);
        return clean(head);
    }

    // ----------------------------------------------------------------- proxy

    private Reply askProxy(String question, long t0) throws Exception {
        final String url = config.chatUrl();
        final int maxChars = config.maxChars();
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("q", question);
            body.put("max_chars", maxChars);
            byte[] data = body.toString().getBytes("UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(config.connectTimeoutMs());
            conn.setReadTimeout(config.readTimeoutMs());
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Connection", "close");
            OutputStream os = conn.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            if (code != 200) throw new IllegalStateException("http_" + code);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[512];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            JSONObject d = new JSONObject(bo.toString("UTF-8"));
            String t = d.optBoolean("ok", false) ? d.optString("text", "").trim() : "";
            if (t.length() > maxChars) t = t.substring(0, maxChars);
            return Reply.ofText(t);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
