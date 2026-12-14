package ru.dimradio;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Скачивание, разбор и кэш плейлиста. */
final class Playlist {
    static final String URL_CONFIG =
            "https://github.com/iamfromkirov/radio3038/raw/refs/heads/main/dimradio.json";
    private static final String CACHE_NAME = "dimradio.json";
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_BYTES = 1024 * 1024;

    final Map<String, List<String>> stations;
    final boolean fromCache;

    private Playlist(Map<String, List<String>> stations, boolean fromCache) {
        this.stations = stations;
        this.fromCache = fromCache;
    }

    /** Свежий плейлист, а если он недоступен или испорчен — сохранённый. Вызывать не из UI-потока. */
    static Playlist load(File dir) throws IOException, JSONException {
        File cache = new File(dir, CACHE_NAME);
        try {
            String json = download(URL_CONFIG);
            Map<String, List<String>> stations = parse(json); // сначала проверяем, потом сохраняем
            try {
                save(dir, cache, json);
            } catch (IOException ignored) {
                // не удалось сохранить — всё равно играем свежий
            }
            return new Playlist(stations, false);
        } catch (IOException | JSONException e) {
            if (!cache.exists()) throw e;
            String json = new String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8);
            return new Playlist(parse(json), true);
        }
    }

    /** Формат как у настольной версии: {"stations": {...}} или сразу {...}. */
    static Map<String, List<String>> parse(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        JSONObject list = root.has("stations") ? root.getJSONObject("stations") : root;
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Iterator<String> it = list.keys(); it.hasNext(); ) {
            String name = it.next();
            JSONArray array = list.optJSONArray(name);
            if (array == null) continue;
            List<String> urls = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                String url = array.optString(i, "").trim();
                if (url.startsWith("http://") || url.startsWith("https://")) urls.add(url);
            }
            if (!urls.isEmpty()) result.put(name, urls);
        }
        if (result.isEmpty()) throw new JSONException("Список станций пуст");
        return result;
    }

    private static String download(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setUseCaches(false);
        try {
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    if (out.size() > MAX_BYTES) throw new IOException("Слишком большой файл");
                }
                return out.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void save(File dir, File cache, String json) throws IOException {
        File tmp = new File(dir, CACHE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(cache)) throw new IOException("Не удалось сохранить плейлист");
    }
}
