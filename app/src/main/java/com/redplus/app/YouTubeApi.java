package com.redplus.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Cliente mínimo de la API interna de YouTube (la misma que usa su web) para mostrar
 * listas de videos con interfaz nativa: inicio, búsqueda, sugerencias y relacionados.
 * El análisis es "tolerante": recorre todo el JSON buscando tarjetas de video, así
 * sigue funcionando aunque YouTube cambie el orden de su estructura.
 */
final class YouTubeApi {

    static final class Video {
        String id = "", title = "", channel = "", views = "", published = "", duration = "", avatar = "";
        boolean live;

        String thumb() { return "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg"; }

        String meta() {
            StringBuilder sb = new StringBuilder(channel);
            if (!views.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(views);
            if (!published.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(published);
            return sb.toString();
        }
    }

    static final class Page {
        final List<Video> videos = new ArrayList<>();
        String continuation;
    }

    static final class WatchInfo {
        String title = "", channel = "", subscribers = "", views = "", date = "", description = "", avatar = "";
        final Page related = new Page();
    }

    private static final String BASE = "https://www.youtube.com/youtubei/v1/";
    private static final String CLIENT_VERSION = "2.20251201.01.00";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private YouTubeApi() {}

    // ---------------- Peticiones ----------------

    private static JSONObject context() throws Exception {
        Locale l = Locale.getDefault();
        JSONObject client = new JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", CLIENT_VERSION)
                .put("hl", l.getLanguage().isEmpty() ? "es" : l.getLanguage())
                .put("gl", l.getCountry().isEmpty() ? "US" : l.getCountry());
        return new JSONObject().put("client", client);
    }

    private static JSONObject post(String endpoint, JSONObject body) throws Exception {
        body.put("context", context());
        Request.Builder b = new Request.Builder()
                .url(BASE + endpoint + "?prettyPrint=false")
                .header("User-Agent", UA)
                .header("X-YouTube-Client-Name", "1")
                .header("X-YouTube-Client-Version", CLIENT_VERSION)
                .header("Origin", "https://www.youtube.com")
                .post(RequestBody.create(body.toString(), JSON));
        // Con sesión iniciada: inicio personalizado, historial y suscripciones.
        String cookies = Account.cookies();
        String sapisid = Account.sapisid(cookies);
        if (sapisid != null) {
            String auth = Account.authHeader(sapisid);
            b.header("Cookie", cookies).header("X-Origin", Account.ORIGIN).header("X-Goog-AuthUser", "0");
            if (auth != null) b.header("Authorization", auth);
        }
        Request req = b.build();
        try (Response r = App.http.newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new IOException("HTTP " + r.code());
            return new JSONObject(r.body().string());
        }
    }

    static Page search(String query) throws Exception {
        return parsePage(post("search", new JSONObject().put("query", query)));
    }

    static Page home() throws Exception {
        return parsePage(post("browse", new JSONObject().put("browseId", "FEwhat_to_watch")));
    }

    static Page browse(String browseId) throws Exception {
        return parsePage(post("browse", new JSONObject().put("browseId", browseId)));
    }

    static Page more(String endpoint, String continuation) throws Exception {
        return parsePage(post(endpoint, new JSONObject().put("continuation", continuation)));
    }

    static WatchInfo watch(String videoId) throws Exception {
        JSONObject j = post("next", new JSONObject().put("videoId", videoId));
        WatchInfo w = new WatchInfo();
        JSONObject p = find(j, "videoPrimaryInfoRenderer");
        if (p != null) {
            w.title = text(p.optJSONObject("title"));
            JSONObject vc = find(p, "videoViewCountRenderer");
            if (vc != null) {
                w.views = text(vc.optJSONObject("shortViewCount"));
                if (w.views.isEmpty()) w.views = text(vc.optJSONObject("viewCount"));
            }
            w.date = text(p.optJSONObject("relativeDateText"));
            if (w.date.isEmpty()) w.date = text(p.optJSONObject("dateText"));
        }
        JSONObject owner = find(j, "videoOwnerRenderer");
        if (owner != null) {
            w.channel = text(owner.optJSONObject("title"));
            w.subscribers = text(owner.optJSONObject("subscriberCountText"));
            w.avatar = thumbUrl(owner.optJSONObject("thumbnail"));
        }
        JSONObject sec = find(j, "videoSecondaryInfoRenderer");
        if (sec != null) {
            JSONObject ad = sec.optJSONObject("attributedDescription");
            if (ad != null) w.description = ad.optString("content");
            if (w.description.isEmpty()) w.description = text(sec.optJSONObject("description"));
        }
        JSONObject results = find(j, "secondaryResults");
        Page rel = parsePage(results != null ? results : j);
        for (Video v : rel.videos) if (!v.id.equals(videoId)) w.related.videos.add(v);
        w.related.continuation = rel.continuation;
        return w;
    }

    /** Sugerencias mientras escribes en el buscador. */
    static List<String> suggestions(String q) throws Exception {
        Locale l = Locale.getDefault();
        Request req = new Request.Builder()
                .url("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl="
                        + l.getLanguage() + "&q=" + java.net.URLEncoder.encode(q, "UTF-8"))
                .header("User-Agent", UA)
                .build();
        List<String> out = new ArrayList<>();
        try (Response r = App.http.newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) return out;
            JSONArray a = new JSONArray(r.body().string()).optJSONArray(1);
            if (a != null) for (int i = 0; i < a.length() && i < 10; i++) out.add(a.optString(i));
        }
        return out;
    }

    // ---------------- Análisis del JSON ----------------

    static Page parsePage(JSONObject root) {
        Page page = new Page();
        Set<String> seen = new LinkedHashSet<>();
        walk(root, page, seen, 0);
        return page;
    }

    private static void walk(Object node, Page page, Set<String> seen, int depth) {
        if (depth > 60 || node == null) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) walk(a.opt(i), page, seen, depth + 1);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;

        for (String key : new String[]{"videoRenderer", "compactVideoRenderer", "gridVideoRenderer", "videoWithContextRenderer"}) {
            JSONObject r = o.optJSONObject(key);
            if (r != null) {
                Video v = fromRenderer(r);
                if (v != null && seen.add(v.id)) page.videos.add(v);
                return;
            }
        }
        JSONObject lockup = o.optJSONObject("lockupViewModel");
        if (lockup != null) {
            Video v = fromLockup(lockup);
            if (v != null && seen.add(v.id)) page.videos.add(v);
            return;
        }
        // Ignora Shorts, anuncios y estanterías promocionadas.
        if (o.has("reelShelfRenderer") || o.has("adSlotRenderer") || o.has("promotedSparklesWebRenderer")
                || o.has("richShelfRenderer") && String.valueOf(o).contains("SHORTS")) return;

        JSONObject cmd = o.optJSONObject("continuationCommand");
        if (cmd != null && cmd.has("token") && page.continuation == null) page.continuation = cmd.optString("token");

        JSONArray names = o.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) walk(o.opt(names.optString(i)), page, seen, depth + 1);
    }

    private static Video fromRenderer(JSONObject r) {
        Video v = new Video();
        v.id = r.optString("videoId");
        if (v.id.length() != 11) return null;
        v.title = text(r.optJSONObject("title"));
        if (v.title.isEmpty()) v.title = text(r.optJSONObject("headline"));
        v.channel = text(r.optJSONObject("ownerText"));
        if (v.channel.isEmpty()) v.channel = text(r.optJSONObject("longBylineText"));
        if (v.channel.isEmpty()) v.channel = text(r.optJSONObject("shortBylineText"));
        v.views = text(r.optJSONObject("shortViewCountText"));
        if (v.views.isEmpty()) v.views = text(r.optJSONObject("viewCountText"));
        v.published = text(r.optJSONObject("publishedTimeText"));
        v.duration = text(r.optJSONObject("lengthText"));
        String all = r.toString();
        v.live = v.duration.isEmpty() && (all.contains("BADGE_STYLE_TYPE_LIVE_NOW") || all.contains("\"LIVE\""));
        JSONObject ct = r.optJSONObject("channelThumbnailSupportedRenderers");
        if (ct != null) v.avatar = thumbUrl(find(ct, "thumbnail"));
        if (v.avatar.isEmpty()) v.avatar = thumbUrl(r.optJSONObject("channelThumbnail"));
        return v.title.isEmpty() ? null : v;
    }

    /** Formato nuevo de YouTube (2024+): lockupViewModel. */
    private static Video fromLockup(JSONObject l) {
        String type = l.optString("contentType");
        if (!type.isEmpty() && !type.contains("VIDEO")) return null;
        Video v = new Video();
        v.id = l.optString("contentId");
        if (v.id.length() != 11) return null;
        JSONObject md = find(l, "lockupMetadataViewModel");
        if (md == null) return null;
        JSONObject t = md.optJSONObject("title");
        v.title = t != null ? t.optString("content") : "";
        JSONObject cm = find(md, "contentMetadataViewModel");
        if (cm != null) {
            JSONArray rows = cm.optJSONArray("metadataRows");
            List<String> parts = new ArrayList<>();
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONArray ps = rows.optJSONObject(i) != null ? rows.optJSONObject(i).optJSONArray("metadataParts") : null;
                    if (ps == null) continue;
                    for (int k = 0; k < ps.length(); k++) {
                        JSONObject tx = ps.optJSONObject(k) != null ? ps.optJSONObject(k).optJSONObject("text") : null;
                        if (tx != null && !tx.optString("content").isEmpty()) parts.add(tx.optString("content"));
                    }
                }
            }
            if (parts.size() > 0) v.channel = parts.get(0);
            if (parts.size() > 1) v.views = parts.get(1);
            if (parts.size() > 2) v.published = parts.get(2);
        }
        JSONObject av = find(md, "avatarViewModel");
        if (av != null) v.avatar = sourceUrl(av.optJSONObject("image"));
        JSONObject img = l.optJSONObject("contentImage");
        if (img != null) {
            JSONObject badge = find(img, "thumbnailBadgeViewModel");
            if (badge != null) {
                v.duration = badge.optString("text");
                v.live = badge.toString().contains("LIVE");
                if (v.live) v.duration = "";
            }
        }
        return v.title.isEmpty() ? null : v;
    }

    // ---------------- Utilidades JSON ----------------

    /** Busca (en profundidad) el primer objeto con esa clave. */
    static JSONObject find(Object node, String key) {
        return find(node, key, 0);
    }

    private static JSONObject find(Object node, String key, int depth) {
        if (node == null || depth > 60) return null;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) return hit;
            JSONArray names = o.names();
            if (names == null) return null;
            for (int i = 0; i < names.length(); i++) {
                JSONObject r = find(o.opt(names.optString(i)), key, depth + 1);
                if (r != null) return r;
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = find(a.opt(i), key, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    static String text(JSONObject t) {
        if (t == null) return "";
        if (t.has("simpleText")) return t.optString("simpleText");
        if (t.has("content")) return t.optString("content");
        JSONArray runs = t.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text"));
        }
        return sb.toString();
    }

    private static String thumbUrl(JSONObject t) {
        if (t == null) return "";
        JSONArray a = t.optJSONArray("thumbnails");
        if (a == null || a.length() == 0) return "";
        return fixUrl(a.optJSONObject(a.length() - 1).optString("url"));
    }

    private static String sourceUrl(JSONObject img) {
        if (img == null) return "";
        JSONArray a = img.optJSONArray("sources");
        if (a == null || a.length() == 0) return "";
        return fixUrl(a.optJSONObject(a.length() - 1).optString("url"));
    }

    private static String fixUrl(String u) {
        if (u == null) return "";
        return u.startsWith("//") ? "https:" + u : u;
    }
}
