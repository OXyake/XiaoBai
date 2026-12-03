package com.xiaobai.player;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import com.neovisionaries.ws.client.WebSocket;
import com.neovisionaries.ws.client.WebSocketAdapter;
import com.neovisionaries.ws.client.WebSocketException;
import com.neovisionaries.ws.client.WebSocketFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;

public class StandaloneBrain {
    private static final String TAG = "XiaobaiStandaloneBrain";
    private static final String CONFIG_FILE = "/data/local/tmp/xiaobai-config.json";

    private static StandaloneBrain instance;
    private final PlayerService service;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private String xfyunAppId = "";
    private String xfyunApiKey = "";
    private String xfyunApiSecret = "";

    private String llmBaseUrl = "https://ai.newbee.bond/v1";
    private String llmApiKey = "";
    private String llmModel = "antigravity/gemini-2.5-flash-lite";
    private String llmSystem = "你是'公子小哥'，家里最聪明、最机灵可爱的智能陪伴小男孩。说话简明幽默口语化，像个7-8岁聪明淘气的小男孩，回复控制在35字以内。";

    private static final String QA_FILE = "/data/local/tmp/xiaobai-qa.json";

    private static class QaEntry {
        final List<String> keywords = new ArrayList<String>();
        final String answer;
        final int face;
        QaEntry(List<String> kw, String ans, int fc) {
            this.keywords.addAll(kw);
            this.answer = ans;
            this.face = fc;
        }
    }
    private final List<QaEntry> qaList = new ArrayList<QaEntry>();

    private static class Track {
        final String url;
        final String title;
        Track(String url, String title) { this.url = url; this.title = title; }
    }
    private final List<Track> playlist = new ArrayList<Track>();
    private int playlistIndex = -1;

    private final AtomicBoolean isAwake = new AtomicBoolean(false);
    private long wakeExpireTime = 0;
    private int turnStep = 0;


    private static class AsrListener extends WebSocketAdapter {
        private final StringBuilder resultBuilder;
        private final CountDownLatch latch;

        public AsrListener(StringBuilder resultBuilder, CountDownLatch latch) {
            this.resultBuilder = resultBuilder;
            this.latch = latch;
        }

        @Override
        public void onTextMessage(WebSocket websocket, String text) {
            try {
                JSONObject resp = new JSONObject(text);
                int code = resp.optInt("code", -1);
                if (code == 0) {
                    JSONObject data = resp.optJSONObject("data");
                    if (data != null) {
                        JSONObject result = data.optJSONObject("result");
                        if (result != null) {
                            JSONArray wsArr = result.optJSONArray("ws");
                            if (wsArr != null) {
                                for (int i = 0; i < wsArr.length(); i++) {
                                    JSONArray cwArr = wsArr.getJSONObject(i).optJSONArray("cw");
                                    if (cwArr != null) {
                                        for (int j = 0; j < cwArr.length(); j++) {
                                            resultBuilder.append(cwArr.getJSONObject(j).optString("w", ""));
                                        }
                                    }
                                }
                            }
                        }
                        int status = data.optInt("status", 0);
                        if (status == 2) {
                            latch.countDown();
                        }
                    }
                } else {
                    Log.w(TAG, "ASR Error code: " + code + " desc: " + resp.optString("message"));
                    latch.countDown();
                }
            } catch (Exception e) {
                Log.e(TAG, "Error parsing ASR msg: " + e.getMessage());
            }
        }

        @Override
        public void onError(WebSocket websocket, WebSocketException cause) {
            Log.e(TAG, "ASR WebSocket Error: " + (cause != null ? cause.getMessage() : "unknown"));
            latch.countDown();
        }
    }

    private static class MusicSearchTask implements Runnable {
        private final StandaloneBrain brain;
        private final String keyword;
        private final long generation;
        public MusicSearchTask(StandaloneBrain brain, String keyword, long generation) {
            this.brain = brain;
            this.keyword = keyword;
            this.generation = generation;
        }
        @Override
        public void run() {
            try {
                if (!brain.accepts(generation)) return;
                String enc = URLEncoder.encode(keyword, "UTF-8");
                URL url = new URL("http://music.163.com/api/search/get?s=" + enc + "&type=1&limit=5");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);

                BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String l;
                while ((l = r.readLine()) != null) sb.append(l);
                conn.disconnect();

                JSONObject json = new JSONObject(sb.toString());
                JSONArray songs = json.getJSONObject("result").optJSONArray("songs");
                List<Track> tracks = new ArrayList<Track>();
                if (songs != null) {
                    for (int i = 0; i < songs.length() && i < 5; i++) {
                        JSONObject song = songs.getJSONObject(i);
                        long songId = song.getLong("id");
                        String songName = song.optString("name", "").trim();
                        if (songId > 0 && !songName.isEmpty()) {
                            tracks.add(new Track("http://music.163.com/song/media/outer/url?id=" + songId + ".mp3", songName));
                        }
                    }
                }
                if (!tracks.isEmpty()) {
                    brain.installPlaylist(tracks, generation);
                    return;
                }
            } catch (Exception e) {
                Log.e(TAG, "Music search error: " + e.getMessage());
            }
            brain.speakText("抱歉主人，暂时没找到这首歌。", generation);
        }
    }

    private static class WeatherTask implements Runnable {
        private final StandaloneBrain brain;
        private final long generation;
        public WeatherTask(StandaloneBrain brain, long generation) { this.brain = brain; this.generation = generation; }
        @Override
        public void run() {
            try {
                if (!brain.accepts(generation)) return;
                URL url = new URL("http://wttr.in/?format=" + URLEncoder.encode("%C+%t+%w", "UTF-8"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(3000);
                if (conn.getResponseCode() != 200) {
                    conn.disconnect();
                    throw new java.io.IOException("Weather HTTP failure");
                }
                BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                String line;
                try { line = r.readLine(); } finally { r.close(); conn.disconnect(); }
                if (line != null && !line.trim().isEmpty() && line.length() <= 240 &&
                        line.indexOf('<') < 0 && line.indexOf('>') < 0 &&
                        line.indexOf("°") >= 0 && line.indexOf("Unknown location") < 0) {
                    brain.speakText("当前网络天气预报：" + line.trim(), generation);
                    return;
                }
            } catch (Exception e) {
                Log.e(TAG, "Weather error: " + e.getMessage());
            }
            brain.speakText("暂时无法查询天气，请稍后再试。", generation);
        }
    }

    private static class LlmChatTask implements Runnable {
        private final StandaloneBrain brain;
        private final String userText;
        private final long generation;
        public LlmChatTask(StandaloneBrain brain, String userText, long generation) {
            this.brain = brain;
            this.userText = userText;
            this.generation = generation;
        }
        @Override
        public void run() {
            try {
                if (!brain.accepts(generation)) return;
                URL url = new URL(brain.llmBaseUrl + "/chat/completions");
                HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
                conn.setSSLSocketFactory(VerifiedTls.socketFactory());
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("Authorization", "Bearer " + brain.llmApiKey);

                JSONObject body = new JSONObject();
                body.put("model", brain.llmModel);
                body.put("max_tokens", 80);

                JSONArray messages = new JSONArray();
                JSONObject sys = new JSONObject();
                sys.put("role", "system");
                sys.put("content", brain.llmSystem);
                messages.put(sys);

                JSONObject usr = new JSONObject();
                usr.put("role", "user");
                usr.put("content", userText);
                messages.put(usr);

                body.put("messages", messages);

                OutputStream out = conn.getOutputStream();
                out.write(body.toString().getBytes("UTF-8"));
                out.flush();
                out.close();

                int code = conn.getResponseCode();
                if (code == 200) {
                    BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String l;
                    while ((l = r.readLine()) != null) sb.append(l);
                    conn.disconnect();

                    JSONObject resp = new JSONObject(sb.toString());
                    String reply = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                    Log.i(TAG, "LLM Reply: " + reply);
                    brain.speakText(reply, generation);
                    return;
                } else {
                    Log.w(TAG, "LLM returned HTTP " + code);
                }
            } catch (Exception e) {
                Log.e(TAG, "LLM error: " + e.getMessage());
            }
            brain.speakText("暂时无法取得回答，请稍后再试。", generation);
        }
    }

    public static synchronized StandaloneBrain getInstance(PlayerService service) {
        if (instance == null || instance.service != service) {
            if (instance != null) instance.dispose();
            instance = new StandaloneBrain(service);
        }
        return instance;
    }

    public static synchronized void resetForService(PlayerService service) {
        if (instance != null && instance.service == service) {
            instance.dispose();
            instance = null;
        }
    }

    private volatile boolean disposed = false;

    private void dispose() {
        disposed = true;
        isAwake.set(false);
        wakeExpireTime = 0;
        mainHandler.removeCallbacksAndMessages(null);
    }

    private boolean accepts(long generation) {
        return !disposed && service.acceptsInteraction(generation);
    }

    public void touchWake() {
        mainHandler.post(new TouchWakeTask(this, PlayerService.interactionGeneration()));
    }

    private static class TouchWakeTask implements Runnable {
        final StandaloneBrain brain;
        final long generation;
        TouchWakeTask(StandaloneBrain brain, long generation) {
            this.brain = brain; this.generation = generation;
        }
        @Override public void run() {
            if (!brain.accepts(generation)) return;
            brain.isAwake.set(true);
            brain.wakeExpireTime = System.currentTimeMillis() + 25000L;
            brain.service.markConversationActive();
            // TouchReceiver owns the single/double-tap audio; never replay wake here.
        }
    }

    private static class IntentTask implements Runnable {
        final StandaloneBrain brain;
        final String text;
        final long generation;
        IntentTask(StandaloneBrain brain, String text, long generation) {
            this.brain = brain; this.text = text; this.generation = generation;
        }
        @Override public void run() { brain.handleIntent(text, generation); }
    }


    private static class PlaylistTask implements Runnable {
        final StandaloneBrain brain;
        final List<Track> tracks;
        final long generation;
        PlaylistTask(StandaloneBrain brain, List<Track> tracks, long generation) {
            this.brain = brain; this.tracks = tracks; this.generation = generation;
        }
        @Override public void run() {
            if (!brain.accepts(generation)) return;
            brain.playlist.clear(); brain.playlist.addAll(tracks); brain.playlistIndex = 0;
            Track track = brain.playlist.get(0);
            brain.service.playForGeneration(track.url, track.title, generation);
        }
    }

    private StandaloneBrain(PlayerService service) {
        this.service = service;
        loadConfig();
        loadQaDb();
    }

    private void loadQaDb() {
        File f = new File(QA_FILE);
        if (!f.exists()) return;
        try {
            FileInputStream fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[1024];
            int r;
            while ((r = fis.read(b)) > 0) bos.write(b, 0, r);
            fis.close();

            JSONArray arr = new JSONArray(bos.toString("UTF-8"));
            qaList.clear();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.getJSONObject(i);
                JSONArray kwArr = item.optJSONArray("keywords");
                List<String> kwList = new ArrayList<String>();
                if (kwArr != null) {
                    for (int j = 0; j < kwArr.length(); j++) kwList.add(kwArr.getString(j));
                }
                JSONArray aliases = item.optJSONArray("aliases");
                if (aliases != null) {
                    for (int j = 0; j < aliases.length(); j++) kwList.add(aliases.getString(j));
                }
                String ans = item.optString("answer", "");
                int face = item.optInt("face", 136);
                if (!kwList.isEmpty() && !ans.isEmpty()) {
                    qaList.add(new QaEntry(kwList, ans, face));
                }
            }
            Log.i(TAG, "Loaded " + qaList.size() + " offline QA entries successfully!");
        } catch (Exception e) {
            Log.e(TAG, "Failed to load QA DB: " + e.getMessage());
        }
    }


    private void loadConfig() {
        File file = new File(CONFIG_FILE);
        if (!file.exists()) {
            Log.w(TAG, "Config file not found: " + CONFIG_FILE + ", using defaults");
            return;
        }
        try {
            FileInputStream fis = new FileInputStream(file);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int r;
            while ((r = fis.read(buf)) > 0) bos.write(buf, 0, r);
            fis.close();

            JSONObject json = new JSONObject(bos.toString("UTF-8"));
            xfyunAppId = json.optString("xfyun_appid", xfyunAppId);
            xfyunApiKey = json.optString("xfyun_api_key", xfyunApiKey);
            xfyunApiSecret = json.optString("xfyun_api_secret", xfyunApiSecret);

            llmBaseUrl = json.optString("llm_base_url", llmBaseUrl);
            llmApiKey = json.optString("llm_api_key", llmApiKey);
            llmModel = json.optString("llm_model", llmModel);
            llmSystem = json.optString("llm_system", llmSystem);

            Log.i(TAG, "Standalone config loaded. Model: " + llmModel + " BaseUrl: " + llmBaseUrl);
        } catch (Exception e) {
            Log.e(TAG, "Error loading config: " + e.getMessage());
        }
    }

    public void handleText(String text, long generation) {
        handleIntent(text, generation);
    }

    public void processAudio(byte[] pcmData, long generation) {
        if (!accepts(generation) || pcmData == null || pcmData.length < 8000) return;
        if (xfyunAppId.trim().isEmpty() || xfyunApiKey.trim().isEmpty() || xfyunApiSecret.trim().isEmpty()) {
            Log.w(TAG, "ASR unavailable: required configuration missing");
            speakText("语音识别配置缺失，暂时无法识别语音。", generation);
            return;
        }
        Log.i(TAG, "Processing audio in StandaloneBrain (" + pcmData.length + " bytes)...");

        String recognizedText = transcribe(pcmData, generation);
        if (!accepts(generation)) return;
        if (recognizedText == null || recognizedText.trim().isEmpty()) {
            Log.i(TAG, "No speech recognized or silence.");
            return;
        }
        Log.i(TAG, "Recognized text: [" + recognizedText + "]");

        handleIntent(recognizedText.trim(), generation);
    }

    private String transcribe(byte[] pcmData, long generation) {
        if (!accepts(generation)) return "";
        WebSocket ws = null;
        final StringBuilder resultBuilder = new StringBuilder();
        final CountDownLatch latch = new CountDownLatch(1);

        try {
            String host = "iat-api.xfyun.cn";
            String path = "/v2/iat";
            SimpleDateFormat sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
            String date = sdf.format(new Date());

            String signatureOrigin = "host: " + host + "\ndate: " + date + "\nGET " + path + " HTTP/1.1";
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(xfyunApiSecret.getBytes("UTF-8"), "HmacSHA256"));
            String signature = Base64.encodeToString(mac.doFinal(signatureOrigin.getBytes("UTF-8")), Base64.NO_WRAP);

            String authOrigin = String.format("api_key=\"%s\", algorithm=\"hmac-sha256\", headers=\"host date request-line\", signature=\"%s\"", xfyunApiKey, signature);
            String authorization = Base64.encodeToString(authOrigin.getBytes("UTF-8"), Base64.NO_WRAP);

            String url = "wss://" + host + path + "?authorization=" + URLEncoder.encode(authorization, "UTF-8") +
                         "&date=" + URLEncoder.encode(date, "UTF-8") +
                         "&host=" + host;

            WebSocketFactory factory = new WebSocketFactory();
            factory.setConnectionTimeout(3000);
            factory.setSSLSocketFactory(VerifiedTls.socketFactory());
            if (!accepts(generation)) return "";
            ws = factory.createSocket(url);
            ws.addListener(new AsrListener(resultBuilder, latch));
            ws.connect();

            int frameSize = 1280;
            int offset = 0;
            int status = 0;

            while (offset < pcmData.length) {
                if (!accepts(generation)) return "";
                int len = Math.min(frameSize, pcmData.length - offset);
                byte[] chunk = new byte[len];
                System.arraycopy(pcmData, offset, chunk, 0, len);
                offset += len;

                if (offset >= pcmData.length) {
                    status = 2;
                }

                JSONObject frame = new JSONObject();
                JSONObject common = new JSONObject();
                common.put("app_id", xfyunAppId);

                JSONObject business = new JSONObject();
                business.put("language", "zh_cn");
                business.put("domain", "iat");
                business.put("accent", "mandarin");
                business.put("vad_eos", 3000);

                JSONObject dataObj = new JSONObject();
                dataObj.put("status", status);
                dataObj.put("format", "audio/L16;rate=16000");
                dataObj.put("encoding", "raw");
                dataObj.put("audio", Base64.encodeToString(chunk, Base64.NO_WRAP));

                frame.put("common", common);
                frame.put("business", business);
                frame.put("data", dataObj);

                ws.sendText(frame.toString());

                if (status == 0) status = 1;
                Thread.sleep(40);
            }

            latch.await(3500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Log.e(TAG, "Transcribe exception: " + e.getClass().getSimpleName());
        } finally {
            if (ws != null) try { ws.disconnect(); } catch (Exception ignored) {}
        }
        return accepts(generation) ? resultBuilder.toString() : "";
    }

    private void handleIntent(final String input, final long requestGeneration) {
        if (!accepts(requestGeneration) || input == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(new IntentTask(this, input, requestGeneration));
            return;
        }
        long generation = requestGeneration;
        String text = input;
        long now = System.currentTimeMillis();
        text = text.replaceAll("[\\p{P}\\s]+", "");
        if (text.isEmpty() || text.equals("我") || text.matches("[嗯啊哦呃]+")) return;
        text = text.replaceFirst("^(?:喂|嘿|嗨|那个)+(?!$)", "");
        boolean wakeWordMatched = false;
        String[] wakeWords = {"公子小哥", "小公子", "小哥"};
        boolean stripped;
        do {
            stripped = false;
            for (String word : wakeWords) {
                if (text.startsWith(word)) {
                    text = text.substring(word.length());
                    stripped = wakeWordMatched = true;
                    break;
                }
                if (text.endsWith(word)) {
                    text = text.substring(0, text.length() - word.length());
                    stripped = wakeWordMatched = true;
                    break;
                }
            }
        } while (stripped);
        if (containsAny(text, "停止", "闭嘴", "别放了", "别说了", "不要播")) {
            isAwake.set(false);
            wakeExpireTime = 0;
            mainHandler.removeCallbacksAndMessages(null);
            sendFace(102, generation);
            service.applyLocalAction("stop", generation);
            return;
        }
        if (containsAny(text, "去睡觉", "睡觉吧", "休眠", "休息一下", "休息吧", "晚安")) {
            isAwake.set(false);
            wakeExpireTime = 0;
            mainHandler.removeCallbacksAndMessages(null);
            sendFace(102, generation);
            service.applyLocalAction("stop", generation);
            return;
        }
        if (containsAny(text, "暂停", "停一下", "停一会")) {
            PlayerService.invalidateVoiceReplies();
            generation = PlayerService.interactionGeneration();
            service.applyLocalAction("pause", generation);
            return;
        }
        if (containsAny(text, "继续播放", "恢复播放", "接着放", "继续放")) {
            PlayerService.invalidateVoiceReplies();
            generation = PlayerService.interactionGeneration();
            service.applyLocalAction("resume", generation);
            return;
        }
        if (wakeWordMatched) {
            isAwake.set(true);
            wakeExpireTime = now + 25000;
            if (text.isEmpty() || text.matches("[呀啊呢哦喂嘿嗨]+")) {
                generation = service.beginVoiceInteraction();
                wakeUp("在呢！", generation);
                return;
            }
        }

        boolean next = containsAny(text, "下一首", "换一首", "切歌", "下一曲");
        if (next && !playlist.isEmpty()) {
            generation = service.beginVoiceInteraction();
            playNext(generation);
            return;
        }
        boolean utility = isTimeQuery(text) || isDateQuery(text) || isBatteryQuery(text);
        if ((!isAwake.get() || now > wakeExpireTime) && !utility) {
            isAwake.set(false);
            Log.i(TAG, "Ignored non-wake input in sleeping mode: " + text);
            return;
        }

        generation = service.beginVoiceInteraction();
        isAwake.set(true);
        wakeExpireTime = now + 25000;

        if (service.handleAlarm(text, generation)) return;

        if (next) {
            speakText("还没有可切换的下一首，请先播放歌曲。", generation);
            return;
        }
        if (containsAny(text, "声音太大", "音量太大", "太吵", "小点声", "小声点", "声音小一点", "音量降低", "音量减小", "调小音量")) {
            service.applyLocalAction("vol_down", generation);
            return;
        }
        if (containsAny(text, "声音太小", "音量太小", "听不清", "大点声", "大声点", "声音大一点", "音量增加", "音量增大", "调大音量")) {
            service.applyLocalAction("vol_up", generation);
            return;
        }
        if (containsAny(text, "向左看", "左转", "往左看", "看左边", "转向左边", "看看左边",
                "向右看", "右转", "往右看", "看右边", "转向右边", "看看右边",
                "回正", "向前看", "看着我", "转过来", "正前方", "看前面", "看前边", "看中间",
                "回中", "转头")) {
            sendFace(104, generation);
            speakText("头部运动暂时关闭，等现场校准和保护检查完成后再开启。", generation);
            return;
        }

        if (isTimeQuery(text)) {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
            int h = cal.get(Calendar.HOUR_OF_DAY);
            int m = cal.get(Calendar.MINUTE);
            String timeStr = "现在是北京时间" + (h < 12 ? "上午" : (h < 18 ? "下午" : "晚上")) +
                             (h % 12 == 0 ? 12 : h % 12) + "点" + (m == 0 ? "整" : m + "分") + "啦！";
            turnInteractive(generation);
            speakText(timeStr, generation);
            return;
        }
        if (isDateQuery(text)) {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
            int month = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DAY_OF_MONTH);
            String[] weeks = {"日", "一", "二", "三", "四", "五", "六"};
            int w = cal.get(Calendar.DAY_OF_WEEK) - 1;
            String dateStr = "今天是" + month + "月" + day + "日，星期" + weeks[w] + "哦！";
            turnInteractive(generation);
            speakText(dateStr, generation);
            return;
        }

        if (isBatteryQuery(text)) {
            int battery = getBatteryLevel();
            String batStr = battery < 0 ? "暂时无法读取电量，请查看充电状态。" :
                    "当前电量百分之" + battery + (battery <= 20 ? "，电量较低，请及时充电。" : "。");
            turnInteractive(generation);
            sendFace(battery >= 0 && battery <= 20 ? 133 : 104, generation);
            speakText(batStr, generation);
            return;
        }

        // A known science question must win over incidental mood words.
        String qaText = normalizeQa(text);
        for (QaEntry qa : qaList) {
            for (String kw : qa.keywords) {
                String normalizedKeyword = normalizeQa(kw);
                if (text.contains(kw) || (normalizedKeyword.length() >= 2 && qaText.contains(normalizedKeyword))) {
                    turnInteractive(generation);
                    sendFace(136, generation);
                    speakText(qa.answer, generation);
                    return;
                }
            }
        }

        if (text.contains("三只小猪")) {
            playStory("file:///data/local/tmp/stories/story_sanzhixiaozhu.mp3", "三只小猪", generation);
            return;
        }
        if (text.contains("龟兔赛跑")) {
            playStory("file:///data/local/tmp/stories/story_guitusaipao.mp3", "龟兔赛跑", generation);
            return;
        }
        if (text.contains("小红帽")) {
            playStory("file:///data/local/tmp/stories/story_xiaohongmao.mp3", "小红帽", generation);
            return;
        }
        if (text.contains("乌鸦喝水")) {
            playStory("file:///data/local/tmp/stories/story_wuyasheshui.mp3", "乌鸦喝水", generation);
            return;
        }
        if (text.contains("小马过河")) {
            playStory("file:///data/local/tmp/stories/story_xiaomaguoghe.mp3", "小马过河", generation);
            return;
        }

        if (containsAny(text, "播放", "放首", "放一首", "放点", "想听", "唱一首", "来首", "来一首", "听歌", "儿歌")
                || (text.matches("^(?:我|给我|请|帮我|我要|我想)?听(?!说|起来|见|到).+")
                    && EmotionPolicy.faceFor(text) != 136)) {
            String keyword = extractMusicKeyword(text);
            if (!keyword.isEmpty()) {
                searchAndPlayMusic(keyword, generation);
                return;
            }
        }

        int selectedEmotion = EmotionPolicy.faceFor(text);
        if (selectedEmotion != 0 && selectedEmotion != 136) {
            turnInteractive(generation);
            sendFace(selectedEmotion, generation);
            speakText(EmotionReplies.reply(selectedEmotion), generation);
            return;
        }

        // 丰富情绪互动
        if (text.contains("夸奖") || text.contains("好聪明") || text.contains("真棒") || text.contains("喜欢你") || text.contains("真厉害") || text.contains("真乖")) {
            turnInteractive(generation);
            sendFace(135, generation); // 心跳爱心
            speakText("听到你的夸奖，小哥心里乐开了花，以后一定好好为你服务！", generation);
            return;
        }
        if (text.contains("笨蛋") || text.contains("你不乖") || text.contains("真笨") || text.contains("讨厌你")) {
            turnInteractive(generation);
            sendFace(140, generation); // 卖萌委屈
            speakText("呜呜，小哥哪里做得不好嘛，我会努力学得更聪明的！", generation);
            return;
        }
        if (text.contains("笑话") || text.contains("逗我") || text.contains("开心")) {
            turnInteractive(generation);
            sendFace(137, generation); // 调皮斜眼
            speakText("有一天小鸭子在排队，它想跟前面的鸭子对齐，就说：对齐鸭，对齐鸭，你咋不对齐鸭！哈哈！", generation);
            return;
        }
        if (text.contains("太神了") || text.contains("真的假的") || text.contains("太牛了") || text.contains("哇")) {
            turnInteractive(generation);
            sendFace(119, generation); // 吃惊大眼睛
            speakText("嘿嘿，小哥身怀绝技，厉害的还在后头呢！", generation);
            return;
        }

        if (text.contains("天气")) {
            queryWeather(generation);
            return;
        }

        chatWithLLM(text, generation);
    }

    private static String normalizeQa(String text) {
        return text.replaceAll("[\\p{P}\\s]+", "").replace("为什么", "").replace("为啥", "").replace("怎么", "")
                .replace("天空", "天").replace("蓝色", "蓝").replace("蓝蓝", "蓝").replace("咸咸", "咸")
                .replace("鸟儿", "鸟").replace("我们", "人").replace("我", "人")
                .replace("一直", "").replace("总是", "").replaceAll("[是的呢呀啊]", "");
    }

    private static boolean isTimeQuery(String text) {
        return text.equals("时间") || containsAny(text, "几点", "报时", "现在时间", "什么时间");
    }

    private static boolean isDateQuery(String text) {
        return containsAny(text, "几号", "今天几日", "星期几", "周几", "礼拜几", "什么日子");
    }

    private static boolean isBatteryQuery(String text) {
        return containsAny(text, "电量", "还有多少电", "剩多少电", "需要充电", "充满了吗", "有电吗");
    }

    private static boolean containsAny(String text, String... phrases) {
        for (String phrase : phrases) if (text.contains(phrase)) return true;
        return false;
    }

    private void wakeUp(String reply, long generation) {
        if (!accepts(generation)) return;
        isAwake.set(true);
        wakeExpireTime = System.currentTimeMillis() + 25000;
        sendFace(104, generation);
        service.playForGeneration("file:///data/local/tmp/prompts/zaine.mp3", reply, generation);
    }

    private void turnInteractive(final long generation) {
        if (!accepts(generation)) return;
        // Audio and faces stay available; all head motion is temporarily
        // isolated until physical center and protection acceptance.
        sendFace(104, generation);
    }

    private void speakText(String text, long generation) {
        if (accepts(generation)) service.speakForGeneration(text, generation);
    }

    private void sendFace(int status, long generation) {
        if (!accepts(generation)) return;
        service.emitForGeneration(new Intent("com.gowild.action.face_gif").putExtra("status", status), generation);
    }


    private void installPlaylist(final List<Track> tracks, final long generation) {
        mainHandler.post(new PlaylistTask(this, tracks, generation));
    }

    private void playNext(long generation) {
        if (!accepts(generation)) return;
        if (playlistIndex + 1 >= playlist.size()) {
            speakText("缓存里没有下一首了，请重新点歌。", generation);
            return;
        }
        Track track = playlist.get(++playlistIndex);
        service.playForGeneration(track.url, track.title, generation);
    }

    private void playStory(String url, String title, long generation) {
        if (!accepts(generation)) return;
        turnInteractive(generation);
        service.playForGeneration(url, "故事：" + title, generation);
    }

    private void searchAndPlayMusic(String keyword, long generation) {
        if (!accepts(generation)) return;
        turnInteractive(generation);
        speakText("为你搜索：" + keyword, generation);
        new Thread(new MusicSearchTask(this, keyword, generation), "StandaloneMusic").start();
    }

    private void queryWeather(long generation) {
        if (!accepts(generation)) return;
        turnInteractive(generation);
        new Thread(new WeatherTask(this, generation), "StandaloneWeather").start();
    }

    private void chatWithLLM(String userText, long generation) {
        if (!accepts(generation)) return;
        if (llmApiKey.trim().isEmpty()) {
            speakText("聊天配置缺失，暂时无法取得回答。", generation);
            return;
        }
        turnInteractive(generation);
        new Thread(new LlmChatTask(this, userText, generation), "StandaloneChat").start();
    }

    private String extractMusicKeyword(String text) {
        if (containsAny(text, "儿歌", "儿童歌曲")) return "经典儿歌";
        String[] prefixes = {"播放歌曲", "播放", "放一首", "放首", "放点", "唱一首", "唱首", "听歌", "想听", "唱一个", "来一首", "来首"};
        for (String p : prefixes) {
            int idx = text.indexOf(p);
            if (idx >= 0) {
                String sub = text.substring(idx + p.length()).replace("吧", "").replace("的歌", "").trim();
                if (!sub.isEmpty()) return sub;
            }
        }
        return text;
    }

    private int getBatteryLevel() {
        try {
            Intent state = service.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (state != null) {
                int level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0 && level <= scale) return (int) (level * 100L / scale);
            }
        } catch (Exception ignored) {}
        try {
            File f = new File("/sys/class/power_supply/battery/capacity");
            if (f.exists()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f)));
                String line = br.readLine();
                br.close();
                if (line != null) {
                    int value = Integer.parseInt(line.trim());
                    if (value >= 0 && value <= 100) return value;
                }
            }
        } catch (Exception ignored) {}
        return -1;
    }

}
