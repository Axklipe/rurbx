package com.rbxlauncher.ru;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.*;
import java.util.concurrent.*;

public class Translator {
    public static final int GOOGLE = 0, DEEPL = 1, CLAUDE = 2;
    private final SharedPreferences p;
    private final String glossary;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Map<String, String> cache = Collections.synchronizedMap(
        new LinkedHashMap<String, String>(256, 0.75f, true) {
            protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 800; }
        });

    Translator(Context c) {
        p = c.getSharedPreferences("cfg", 0);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("glossary.txt"), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) {
                l = l.trim();
                if (!l.isEmpty() && !l.startsWith("#") && l.contains("=")) sb.append(l).append('\n');
            }
        } catch (Exception ignored) {}
        glossary = sb.toString();
    }

    private String key(String k) { return p.getString(k, "").trim(); }

    /** Блокирующий вызов. Элемент результата null, если перевести не удалось. */
    List<String> translate(List<String> src) {
        List<String> need = new ArrayList<>();
        for (String s : src) if (!cache.containsKey(s) && !need.contains(s)) need.add(s);
        if (!need.isEmpty()) {
            int eng = p.getInt("engine", GOOGLE);
            Map<String, String> got = new HashMap<>();
            try {
                if (eng == CLAUDE && !key("claude_key").isEmpty()) got = claude(need);
                else if (eng == DEEPL && !key("deepl_key").isEmpty()) got = deepl(need);
            } catch (Exception ignored) {}
            List<String> missing = new ArrayList<>();
            for (String s : need) if (!got.containsKey(s)) missing.add(s);
            if (!missing.isEmpty()) got.putAll(google(missing)); // запасной вариант
            cache.putAll(got);
        }
        List<String> res = new ArrayList<>();
        for (String s : src) res.add(cache.get(s));
        return res;
    }

    private Map<String, String> google(List<String> list) {
        Map<String, String> out = new HashMap<>();
        Map<String, Future<String>> fs = new LinkedHashMap<>();
        for (final String s : list) fs.put(s, pool.submit(() -> {
            String url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=ru&dt=t&q="
                + URLEncoder.encode(s, "UTF-8");
            JSONArray a = new JSONArray(http(url, "GET", null, null)).getJSONArray(0);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) sb.append(a.getJSONArray(i).optString(0, ""));
            return sb.toString();
        }));
        for (Map.Entry<String, Future<String>> e : fs.entrySet()) {
            try {
                String t = e.getValue().get(20, TimeUnit.SECONDS);
                if (t != null && !t.isEmpty()) out.put(e.getKey(), t);
            } catch (Exception ignored) {}
        }
        return out;
    }

    private Map<String, String> deepl(List<String> list) throws Exception {
        String k = key("deepl_key");
        String url = k.endsWith(":fx") ? "https://api-free.deepl.com/v2/translate" : "https://api.deepl.com/v2/translate";
        StringBuilder body = new StringBuilder("target_lang=RU");
        for (String s : list) body.append("&text=").append(URLEncoder.encode(s, "UTF-8"));
        Map<String, String> h = new HashMap<>();
        h.put("Authorization", "DeepL-Auth-Key " + k);
        h.put("Content-Type", "application/x-www-form-urlencoded");
        JSONArray tr = new JSONObject(http(url, "POST", h, body.toString())).getJSONArray("translations");
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i < tr.length() && i < list.size(); i++) out.put(list.get(i), tr.getJSONObject(i).getString("text"));
        return out;
    }

    private Map<String, String> claude(List<String> list) throws Exception {
        String system = "Ты профессиональный переводчик игрового текста Roblox (интерфейс, диалоги NPC, чат, названия режимов) на русский язык.\n"
            + "Правила: переводи естественно и по смыслу, как это сказал бы русскоговорящий игрок; не переводи дословно. "
            + "Игровой сленг и сокращения (gg, afk, lol, op, nerf) передавай русскими эквивалентами или оставляй, если так принято. "
            + "Ники игроков, числа, символы и форматирование сохраняй как есть. Текст может содержать ошибки OCR — аккуратно исправляй их по контексту. "
            + "Если строка уже на русском или это просто ник/число, верни её без изменений.\n"
            + (glossary.isEmpty() ? "" : "Глоссарий (используй именно эти переводы):\n" + glossary)
            + "Верни ТОЛЬКО JSON-массив строк: столько же элементов и в том же порядке, без пояснений и без markdown.";
        JSONArray in = new JSONArray();
        for (String s : list) in.put(s);
        JSONObject req = new JSONObject()
            .put("model", "claude-haiku-5-5")
            .put("max_tokens", 2000)
            .put("system", system)
            .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", in.toString())));
        Map<String, String> h = new HashMap<>();
        h.put("x-api-key", key("claude_key"));
        h.put("anthropic-version", "2023-06-01");
        h.put("content-type", "application/json");
        String resp = http("https://api.anthropic.com/v1/messages", "POST", h, req.toString());
        String t = new JSONObject(resp).getJSONArray("content").getJSONObject(0).getString("text");
        JSONArray arr = new JSONArray(t.substring(t.indexOf('['), t.lastIndexOf(']') + 1));
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i < arr.length() && i < list.size(); i++) out.put(list.get(i), arr.getString(i));
        return out;
    }

    private static String http(String url, String method, Map<String, String> h, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(20000);
        c.setRequestMethod(method);
        if (h != null) for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        if (body != null) {
            c.setDoOutput(true);
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
        }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
        if (code >= 400) throw new IOException("HTTP " + code);
        return bo.toString("UTF-8");
    }
}
