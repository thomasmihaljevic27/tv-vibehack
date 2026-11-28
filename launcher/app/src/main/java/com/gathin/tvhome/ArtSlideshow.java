package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Optional background art behind the top shelf: public-domain landscape paintings from the open APIs of the Art
 * Institute of Chicago, the Cleveland Museum of Art and the Smithsonian American Art Museum, cross-faded every
 * 10 minutes with a barely visible drift,
 * in the spirit of Google TV's ambient mode. Each painting is picked at random from those not yet shown this
 * round (seen.txt), so none comes back until all of them have been up. Off unless switched on (config.xml
 * background_art, or Home Screen Options in the top menu); while off the launcher never touches the network.
 * Images are cached, so it keeps cycling what it has when offline.
 */
final class ArtSlideshow {

    // Public-domain paintings (artwork_type_id 1) matching "landscape"; parseAic() keeps pure scenery. Brackets are pre-encoded.
    private static final String SEARCH = "https://api.artic.edu/api/v1/artworks/search?q=landscape"
            + "&query%5Bbool%5D%5Bmust%5D%5B%5D%5Bterm%5D%5Bis_public_domain%5D=true"
            + "&query%5Bbool%5D%5Bmust%5D%5B%5D%5Bterm%5D%5Bartwork_type_id%5D=1"
            + "&fields=id,title,artist_title,image_id,thumbnail,subject_titles,term_titles,department_title"
            + "&limit=100&page=";
    private static final String IMAGE = "https://www.artic.edu/iiif/2/%s/full/1686,/0/default.jpg";
    /** CC0 paintings with an image matching a word; the API pages with skip. parseCma() keeps the scenery. */
    private static final String CMA_SEARCH = "https://openaccess-api.clevelandart.org/api/artworks/?type=Painting"
            + "&cc0=1&has_image=1&fields=id,title,creators,images,department&limit=100&q=%s&skip=%d";
    /**
     * Museum departments left out: in 2026 100 of Cleveland's 199 wide paintings found by CMA_WORDS were
     * Chinese, Japanese, Korean or Indian scrolls and screens, too much ink-and-silk for the look wanted here.
     * Matched against Chicago's department_title and Cleveland's department.
     */
    private static final Set<String> SKIP_DEPARTMENTS = new HashSet<>(Arrays.asList("Arts of Asia",
            "Chinese Art", "Japanese Art", "Korean Art", "Indian and Southeast Asian Art"));
    /**
     * Smithsonian American Art Museum paintings matching "landscape", every one CC0; pages with start. The key
     * is config.xml smithsonian_api_key (api.data.gov's shared DEMO_KEY unless set). Freer|Sackler, the
     * Smithsonian's Asian art museum, is left out by asking for SAAM only.
     */
    private static final String SI_SEARCH = "https://api.si.edu/openaccess/api/v1.0/search"
            + "?q=landscape+AND+unit_code%%3ASAAM+AND+online_media_type%%3AImages+AND+object_type%%3APaintings"
            + "&rows=%d&start=%d&api_key=%s";
    private static final int SI_ROWS = 500;
    /** The Smithsonian's image server, scaled down to MAX_STORED_WIDTH on its side. */
    private static final String SI_IMAGE = "https://ids.si.edu/ids/deliveryService?id=%s&max=2400";
    /**
     * Smithsonian topics of works that aren't pure scenery. Its "landscape" search finds about 1,270
     * paintings, nearly all tagged "Landscapes" even with figures in front; these tags (and AVOID, applied
     * to every topic) catch the figure, history and war scenes. In 2026 about 360 works passed parseSi().
     */
    private static final String[] SI_NOT_SCENERY = {"figure", "men", "women", "children", "portraits",
            "allegory", "occupations", "recreation", "sport", "domestic", "ethnic", "indian", "history",
            "westward", "interior"};
    /**
     * Cleveland has no genre tags, only a full-text search, so it is searched for several scenery words. In
     * 2026 these found about 120 works that pass parseCma(), against about 70 at Chicago; broader words like
     * "view" mostly add figure paintings.
     */
    private static final String[] CMA_WORDS = {"landscape", "seascape", "river", "coast", "harbor", "mountains",
            "lake"};
    /** Cleveland's print images are 3400 px wide; downloads wider than this are shrunk to save memory and storage. */
    private static final int MAX_STORED_WIDTH = 2400;
    private static final String USER_AGENT = "tvhome-launcher (tv-vibehack)";
    private static final String PREF = "art_enabled";
    /**
     * Time each painting stays up on the home screen, counted while it's on screen. A painting that went up
     * longer ago than this by the clock (hours in an app, a night in standby) is replaced when it's next shown.
     */
    static final long SLIDE_MS = 10L * 60 * 1000;
    /** Retry delay when nothing could be loaded at all (first run offline). */
    private static final long RETRY_MS = 60_000L;
    /** Retries while nothing could be shown yet: soon at first (a just-enabled slideshow), then RETRY_MS. */
    private static final long[] FIRST_RETRIES_MS = {5_000L, 15_000L};
    private static final long FADE_MS = 1_600L;
    /** How long the painting's title and artist stay up after it appears. */
    private static final long CAPTION_MS = 10_000L;
    private static final long LIST_MAX_AGE_MS = 24L * 60 * 60 * 1000;
    /**
     * Result pages fetched per day and merged. Pure-scenery works sort to the top of a "landscape" search:
     * on pages 1-3 about 70 survive parseAic(), from page 6 on none do, so one random page of ten was often empty.
     */
    private static final int PAGES = 3;
    private static final int CACHE_FILES = 30;
    /** End scale of the drift over a whole slide: on the home screen about 0.06 px a second, below notice. */
    private static final float DRIFT = 1.04f;
    /** The drift is stepped, not animated per frame: a 10-minute animator would redraw the screen nonstop. */
    private static final long DRIFT_STEP_MS = 1_000L;

    private static final class Art {
        /**
         * Names the cached files and the seen.txt entry: Chicago's image id, "cma-" and Cleveland's id, or
         * "si-" and the Smithsonian's image id.
         */
        final String key, url, title, artist;

        Art(String key, String url, String title, String artist) {
            this.key = key;
            this.url = url;
            this.title = title;
            this.artist = artist;
        }

        String caption() {
            return artist.isEmpty() ? title : title + "  ·  " + artist;
        }
    }

    private final Context ctx;
    private final View layer;
    private final TextView caption;
    private final SharedPreferences prefs;
    private final File dir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Random random = new Random();
    /** A painting prefetch() already downloaded, shown next. io thread only. */
    private final List<Art> queue = new ArrayList<>();
    /** Every painting from all the museums, and when it was read; io thread only. */
    private List<Art> all;
    private long allAt;
    /** seen.txt is shared with the other slideshow (home screen and screensaver), on another io thread. */
    private static final Object SEEN_LOCK = new Object();
    private ImageView front, back;
    private boolean running, loading, hasImage;
    /** Failed attempts since the last image was shown, for FIRST_RETRIES_MS. */
    private int failures;
    /** Time left on the current painting; kept across stop()/start() so leaving the dock doesn't reset it. */
    private long remainingMs;
    private long dueAt;
    /** SystemClock.elapsedRealtime() when the painting on display appeared; it counts standby too. */
    private long shownAt;
    private float driftProgress;   // 0..1 over slideMs of on-screen time
    /** How long each painting stays up; shorter for the screensaver (ArtDream). */
    private final long slideMs;
    /** Show art whatever the home screen's Background art setting (the screensaver is its own opt-in). */
    private final boolean always;
    /**
     * Show the credit the next time the art is on screen. Set for a new painting and when the TV wakes
     * (requestCaption), not when coming back from an app, so the credit doesn't nag on every return.
     */
    private boolean captionPending;
    /** Told when the art fully covers the screen (true) and when it starts to go (false). */
    private java.util.function.Consumer<Boolean> onCover;
    /** accentOf() the painting on display. */
    private int accent;
    private final Runnable hideCaption = this::fadeCaptionOut;
    private final Runnable next = () -> {
        dueAt = 0;
        loadNext();
    };
    private final Runnable driftStep = new Runnable() {
        @Override
        public void run() {
            if (!running || driftProgress >= 1f) return;
            driftProgress = Math.min(1f, driftProgress + DRIFT_STEP_MS / (float) slideMs);
            float s = 1f + (DRIFT - 1f) * driftProgress;
            front.setScaleX(s);
            front.setScaleY(s);
            main.postDelayed(this, DRIFT_STEP_MS);
        }
    };

    ArtSlideshow(Context ctx, View layer, ImageView a, ImageView b, View scrim, TextView caption) {
        this(ctx, layer, a, b, scrim, caption, SLIDE_MS, false);
    }

    ArtSlideshow(Context ctx, View layer, ImageView a, ImageView b, View scrim, TextView caption, long slideMs,
                 boolean always) {
        this.ctx = ctx;
        this.slideMs = slideMs;
        this.always = always;
        this.remainingMs = slideMs;
        this.layer = layer;
        this.front = a;
        this.back = b;
        this.caption = caption;
        this.prefs = ctx.getSharedPreferences("layout", Context.MODE_PRIVATE);
        this.dir = new File(ctx.getCacheDir(), "art-v4");
        // One cached texture for the paintings, scrim and title: the screen draws a single full-screen layer
        // per frame instead of four, and the fades only change that layer's alpha. It is re-rendered when a
        // painting changes or drifts (once a second), not on every focus move in front of it.
        layer.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        scrim.setBackground(scrim());
        scrim.setOutlineProvider(null);   // it sits above the images in Z; no shadow
        scrim.setTranslationZ(2f);
        caption.setTranslationZ(2f);
    }

    boolean isEnabled() {
        return always || prefs.getBoolean(PREF, ctx.getResources().getBoolean(R.bool.background_art));
    }

    void setEnabled(boolean on) {
        prefs.edit().putBoolean(PREF, on).apply();
        if (!on) stop();
    }

    /** Fetch the first painting now, so it can show the moment start() is called (art just switched on). */
    void prefetch() {
        if (!isEnabled() || hasImage || loading) return;
        io.execute(() -> {
            try {
                Art art = nextArt();
                if (art == null) return;
                image(art);
                queue.add(art);   // next for loadNext(), now from the cache
            } catch (Exception ignored) {
                // offline: loadNext() tries again when the art is shown
            }
        });
    }

    private long retryDelay() {
        long ms = failures < FIRST_RETRIES_MS.length ? FIRST_RETRIES_MS[failures] : RETRY_MS;
        failures++;
        return ms;
    }

    /** Show the art (the dock is focused). Does nothing while disabled. */
    void start() {
        if (running || !isEnabled()) return;
        running = true;
        if (hasImage) {
            reveal();
            // Back after a long time away: the old painting shows while the next one loads, then fades out.
            if (SystemClock.elapsedRealtime() - shownAt >= slideMs) {
                loadNext();
            } else {
                schedule(remainingMs);
                main.postDelayed(driftStep, DRIFT_STEP_MS);
            }
        } else {
            loadNext();
        }
    }

    /** Hide the art (focus left the dock, or the launcher was paused). The current image and its time left are kept. */
    void stop() {
        running = false;
        if (onCover != null) onCover.accept(false);
        if (dueAt > 0) remainingMs = Math.max(0, dueAt - SystemClock.uptimeMillis());
        dueAt = 0;
        main.removeCallbacks(next);
        main.removeCallbacks(driftStep);
        // A credit still showing goes with the art; it isn't shown again when the art comes back.
        main.removeCallbacks(hideCaption);
        caption.animate().cancel();
        caption.setAlpha(0f);
        layer.animate().alpha(0f).setDuration(300).withEndAction(() -> {
            if (!running) layer.setVisibility(View.GONE);
        }).start();
    }

    void shutdown() {
        stop();
        io.shutdownNow();
    }

    private void schedule(long ms) {
        main.removeCallbacks(next);
        dueAt = SystemClock.uptimeMillis() + ms;
        main.postDelayed(next, ms);
    }

    private void fadeCaptionOut() {
        caption.animate().alpha(0f).setDuration(800).start();
    }

    /** Lets the screen skip drawing what the opaque art hides (MainActivity's glow). */
    void setOnCover(java.util.function.Consumer<Boolean> listener) {
        onCover = listener;
    }

    /** The TV woke from standby: credit the painting once more, the next time it's shown. */
    void requestCaption() {
        captionPending = true;
    }

    private void reveal() {
        layer.setVisibility(View.VISIBLE);
        layer.animate().alpha(1f).setDuration(700).withEndAction(() -> {
            if (running && onCover != null) onCover.accept(true);
        }).start();
        if (captionPending && caption.length() > 0) {
            captionPending = false;
            main.removeCallbacks(hideCaption);
            caption.animate().alpha(1f).setDuration(600).start();
            main.postDelayed(hideCaption, CAPTION_MS);
        }
    }

    private void loadNext() {
        if (!running || loading) return;
        loading = true;
        final int width = layer.getWidth() > 0 ? layer.getWidth() : 1920;
        io.execute(() -> {
            Art art = null;
            Bitmap bmp = null;
            try {
                art = nextArt();
                if (art != null) bmp = decode(image(art), width);
            } catch (Exception ignored) {
                // offline or the API changed: fall back to the cache below
            }
            if (bmp == null) {
                File f = randomCached();
                if (f != null) {
                    bmp = decode(f, width);
                    art = cachedCaption(f);
                }
            }
            final Art shown = art;
            final Bitmap result = bmp;
            final int color = bmp != null ? accentOf(bmp) : 0;
            main.post(() -> {
                loading = false;
                if (result != null) {
                    accent = color;
                    failures = 0;
                    show(result, shown);
                }
                else if (running) schedule(hasImage ? slideMs : retryDelay());
            });
        });
    }

    /**
     * A colour from the painting on display, for the glow behind the app grid; 0 while art is off or nothing
     * has loaded yet.
     */
    int accentColor() {
        return hasImage && isEnabled() ? accent : 0;
    }

    /**
     * The painting's most telling colour: the average of its most saturated, mid-bright pixels (single pixels
     * are noise in a canvas texture), then lifted so it still reads as a colour once spread thin as a glow.
     */
    private static int accentOf(Bitmap bmp) {
        Bitmap small = Bitmap.createScaledBitmap(bmp, 48, 27, true);
        int n = small.getWidth() * small.getHeight();
        float[] hsv = new float[3];
        float[] scores = new float[n];
        int[] pixels = new int[n];
        small.getPixels(pixels, 0, small.getWidth(), 0, 0, small.getWidth(), small.getHeight());
        if (small != bmp) small.recycle();
        for (int i = 0; i < n; i++) {
            Color.colorToHSV(pixels[i], hsv);
            float v = hsv[2];
            // Saturated, and neither near-black shadow nor blown-out sky.
            scores[i] = hsv[1] * (v < 0.2f ? 0f : v > 0.92f ? 0.4f : 1f) * (0.5f + v);
        }
        float[] sorted = scores.clone();
        java.util.Arrays.sort(sorted);
        float cutoff = sorted[(int) (n * 0.9f)];   // top 10%
        long r = 0, g = 0, b = 0;
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (scores[i] < cutoff) continue;
            r += Color.red(pixels[i]);
            g += Color.green(pixels[i]);
            b += Color.blue(pixels[i]);
            count++;
        }
        if (count == 0) return 0;
        Color.colorToHSV(Color.rgb((int) (r / count), (int) (g / count), (int) (b / count)), hsv);
        hsv[1] = Math.max(0.35f, Math.min(0.85f, hsv[1] * 1.2f));
        hsv[2] = Math.max(0.6f, Math.min(0.9f, hsv[2] * 1.15f));
        return Color.HSVToColor(hsv);
    }

    /** Cross-fade the new image in on top of the old one, with a slow zoom from a random point. */
    private void show(Bitmap bmp, Art art) {
        final ImageView incoming = back;
        final ImageView outgoing = front;
        front = incoming;
        back = outgoing;

        incoming.setImageBitmap(bmp);
        incoming.setTranslationZ(1f);
        outgoing.setTranslationZ(0f);
        incoming.setAlpha(0f);
        incoming.setScaleX(1f);
        incoming.setScaleY(1f);
        int w = layer.getWidth() > 0 ? layer.getWidth() : 1920;
        int h = layer.getHeight() > 0 ? layer.getHeight() : 1080;
        incoming.setPivotX(w * (0.25f + random.nextFloat() * 0.5f));
        incoming.setPivotY(h * (0.25f + random.nextFloat() * 0.5f));
        incoming.animate().alpha(1f).setDuration(FADE_MS)
                .withEndAction(() -> outgoing.setImageDrawable(null))   // free the old bitmap
                .start();
        driftProgress = 0f;
        main.removeCallbacks(driftStep);
        if (running) main.postDelayed(driftStep, DRIFT_STEP_MS);

        main.removeCallbacks(hideCaption);
        caption.animate().cancel();
        caption.setAlpha(0f);
        caption.setText(art == null ? "" : art.caption());
        captionPending = true;   // reveal() fades it in for CAPTION_MS

        hasImage = true;
        remainingMs = slideMs;
        shownAt = SystemClock.elapsedRealtime();
        if (running) {
            reveal();
            schedule(slideMs);
        }
    }

    // ---- io thread -------------------------------------------------------------------------------

    /**
     * The prefetched painting, else a random one not yet shown this round. A painting counts as shown once its
     * image is downloaded (image()), so one that fails offline stays in the round. When every painting has been
     * shown a new round begins.
     */
    private Art nextArt() throws Exception {
        if (!queue.isEmpty()) return queue.remove(queue.size() - 1);
        List<Art> list = list();
        if (list.isEmpty()) return null;
        List<Art> unseen = new ArrayList<>();
        synchronized (SEEN_LOCK) {
            Set<String> seen = readSeen();
            Set<String> keys = new HashSet<>();
            for (Art a : list) {
                keys.add(a.key);
                if (!seen.contains(a.key)) unseen.add(a);
            }
            // Forget works that left the lists, so seen.txt doesn't grow forever.
            if (seen.retainAll(keys)) writeSeen(seen);
            if (unseen.isEmpty()) {
                writeSeen(new HashSet<>());
                unseen = list;
            }
        }
        return unseen.get(random.nextInt(unseen.size()));
    }

    private Set<String> readSeen() {
        Set<String> seen = new HashSet<>();
        try {
            for (String key : new String(read(new File(dir, "seen.txt")), StandardCharsets.UTF_8).split("\n")) {
                if (!key.isEmpty()) seen.add(key);
            }
        } catch (Exception ignored) {
            // none yet
        }
        return seen;
    }

    private void writeSeen(Set<String> seen) {
        try {
            write(new File(dir, "seen.txt"), String.join("\n", seen).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // worst case a painting comes round again early
        }
    }

    private void markSeen(Art art) {
        synchronized (SEEN_LOCK) {
            Set<String> seen = readSeen();
            if (seen.add(art.key)) writeSeen(seen);
        }
    }

    /** Every painting from all the museums: each list refreshed once a day, else its cached copy. */
    private List<Art> list() throws Exception {
        long now = System.currentTimeMillis();
        if (all != null && now - allAt < LIST_MAX_AGE_MS) return all;
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        dropOldCache();
        List<Art> out = new ArrayList<>();
        Exception error = null;
        try {
            out.addAll(list("list.json", this::fetchAic, ArtSlideshow::parseAic));
        } catch (Exception e) {
            error = e;
        }
        try {
            out.addAll(list("cma.json", this::fetchCma, ArtSlideshow::parseCma));
        } catch (Exception e) {
            error = e;
        }
        try {
            out.addAll(list("si.json", this::fetchSi, ArtSlideshow::parseSi));
        } catch (Exception e) {
            error = e;
        }
        if (out.isEmpty() && error != null) throw error;
        // Read again tomorrow, or on the next painting while a museum has no list yet (offline on first run).
        if (error == null) {
            all = out;
            allAt = now;
        }
        return out;
    }

    private interface Fetch {
        JSONArray works() throws Exception;
    }

    private interface Parse {
        List<Art> works(String json) throws Exception;
    }

    /**
     * One museum's paintings, kept in one cache file in the APIs' own {"data": [...]} shape so a change to the
     * filters applies to the cached copy too. Fetched again once it is a day old; the old copy serves offline.
     */
    private List<Art> list(String name, Fetch fetch, Parse parse) throws Exception {
        File cached = new File(dir, name);
        boolean fresh = cached.exists() && System.currentTimeMillis() - cached.lastModified() < LIST_MAX_AGE_MS;
        if (!fresh) {
            try {
                String merged = new JSONObject().put("data", fetch.works()).toString();
                List<Art> parsed = parse.works(merged);
                if (!parsed.isEmpty()) {
                    write(cached, merged.getBytes(StandardCharsets.UTF_8));
                    return parsed;
                }
            } catch (Exception e) {
                if (!cached.exists()) throw e;
            }
        }
        return cached.exists() ? parse.works(new String(read(cached), StandardCharsets.UTF_8)) : new ArrayList<>();
    }

    private JSONArray fetchAic() throws Exception {
        JSONArray works = new JSONArray();
        for (int page = 1; page <= PAGES; page++) {
            JSONArray data = new JSONObject(new String(get(SEARCH + page), StandardCharsets.UTF_8))
                    .getJSONArray("data");
            for (int i = 0; i < data.length(); i++) works.put(data.get(i));
        }
        return works;
    }

    /** Every result for every word in CMA_WORDS, about 14 requests. A work found by two words is listed once. */
    private JSONArray fetchCma() throws Exception {
        JSONArray works = new JSONArray();
        Set<Long> ids = new HashSet<>();
        for (String word : CMA_WORDS) {
            for (int skip = 0; ; skip += 100) {
                JSONObject page = new JSONObject(new String(get(String.format(Locale.ROOT, CMA_SEARCH, word, skip)),
                        StandardCharsets.UTF_8));
                JSONArray data = page.getJSONArray("data");
                for (int i = 0; i < data.length(); i++) {
                    JSONObject o = data.getJSONObject(i);
                    if (ids.add(o.optLong("id"))) works.put(o);
                }
                if (data.length() == 0 || skip + 100 >= page.getJSONObject("info").optInt("total")) break;
            }
        }
        return works;
    }

    /**
     * Every Smithsonian result, about three requests, cut down to the fields parseSi() reads: the full
     * records are about 4.5 MB, the cut-down list a few hundred KB.
     */
    private JSONArray fetchSi() throws Exception {
        String key = ctx.getString(R.string.smithsonian_api_key);
        if (key.isEmpty()) key = "DEMO_KEY";
        JSONArray works = new JSONArray();
        for (int start = 0; ; start += SI_ROWS) {
            JSONObject response = new JSONObject(new String(get(String.format(Locale.ROOT, SI_SEARCH, SI_ROWS,
                    start, key)), StandardCharsets.UTF_8)).getJSONObject("response");
            JSONArray rows = response.getJSONArray("rows");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject content = rows.getJSONObject(i).optJSONObject("content");
                if (content == null) continue;
                JSONObject indexed = content.optJSONObject("indexedStructured");
                JSONObject media = content.optJSONObject("descriptiveNonRepeating");
                media = media == null ? null : media.optJSONObject("online_media");
                JSONArray list = media == null ? null : media.optJSONArray("media");
                JSONObject m = list == null || list.length() == 0 ? null : list.optJSONObject(0);
                if (indexed == null || m == null) continue;
                JSONObject usage = m.optJSONObject("usage");
                JSONArray names = indexed.optJSONArray("name");
                works.put(new JSONObject()
                        .put("title", rows.getJSONObject(i).optString("title", ""))
                        .put("artist", names == null ? "" : names.optString(0, ""))
                        .put("topics", indexed.optJSONArray("topic") == null ? new JSONArray()
                                : indexed.getJSONArray("topic"))
                        .put("image", m.optString("idsId", ""))
                        .put("width", m.optDouble("width", 0))
                        .put("height", m.optDouble("height", 0))
                        .put("access", usage == null ? "" : usage.optString("access", "")));
            }
            if (rows.length() == 0 || start + SI_ROWS >= response.optInt("rowCount")) break;
        }
        return works;
    }

    /**
     * Earlier versions cached paintings that are now filtered out: figures with a landscape behind them
     * (cache/art), and the Asian departments (cache/art-v3). They must not come back when offline.
     */
    private void dropOldCache() {
        for (String name : new String[]{"art", "art-v3"}) {
            File old = new File(dir.getParentFile(), name);
            File[] files = old.listFiles();
            if (files == null) continue;
            for (File f : files) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            old.delete();
        }
    }

    /** Genre tags of pure scenery. A figure painting with scenery behind it is tagged "landscape" instead. */
    private static final String[] GENRES = {"landscapes", "seascapes", "marine", "cityscapes"};

    /**
     * Subjects that don't belong on a living-room screen at idle, matched against each word of the title and
     * the museum's tags (some works carry only "landscapes"): whole words, and words beginning with an entry of five letters or more ("war" is not "warm",
     * "saint" is "saints").
     */
    private static final String[] AVOID = {"nude", "nudes", "bather", "battle", "war", "wars", "military",
            "soldier", "death", "dead", "crucifixion", "martyr", "massacre", "violence", "execution", "hunting",
            "religio", "biblical", "christ", "jesus", "virgin", "madonna", "saint", "angel", "mytholog", "god",
            "gods", "goddess", "portrait", "famil", "child", "infant", "baby", "babies", "cupid", "putto", "putti",
            "women", "everyday", "capture", "siege", "attack", "wreck", "shipwreck", "burning", "buddha",
            "bodhisattva", "krishna", "sutra", "nymph", "nymphs", "hunter", "hunt", "calligraph", "stigmata"};

    /**
     * Cleveland titles that aren't scenery: with no genre tags to go by, a search for "landscape" also finds
     * flower and bird screens, animals, myths and court scenes that mention a landscape somewhere.
     */
    private static final String[] NOT_SCENERY = {"flower", "flowers", "bird", "birds", "sparrows", "gibbons",
            "duck", "tigers", "tiger", "leopard", "peacocks", "phoenixes", "elephant", "horse", "mare", "diagram",
            "genji", "dancing", "brothers", "still", "venus", "adonis", "mercury", "argus", "noah", "pan", "syrinx",
            "kiss", "triumph", "court", "lady", "courtesan", "suitor", "princess", "king", "revolt", "screen",
            "attributes", "tales", "elders", "parable", "sleeping", "writing", "drawing", "construction"};

    private static boolean avoided(String tag) {
        return hasWord(tag, AVOID);
    }

    /** Whole words, and words beginning with an entry of five letters or more. */
    private static boolean hasWord(String text, String[] words) {
        for (String word : text.split("[^a-z]+")) {
            for (String w : words) {
                if (word.equals(w) || (w.length() >= 5 && word.startsWith(w))) return true;
            }
        }
        return false;
    }

    /**
     * Keeps wide works (portraits look poor cropped to 16:9) whose genre the museum tags as landscape,
     * seascape or cityscape, like Google TV's ambient art, minus any work with a subject in AVOID. Only as
     * good as the museum's tags.
     */
    private static List<Art> parseAic(String json) throws Exception {
        List<Art> out = new ArrayList<>();
        JSONArray data = new JSONObject(json).getJSONArray("data");
        for (int i = 0; i < data.length(); i++) {
            JSONObject o = data.getJSONObject(i);
            String id = o.optString("image_id", "");
            JSONObject t = o.optJSONObject("thumbnail");
            if (id.isEmpty() || "null".equals(id) || t == null) continue;
            double w = t.optDouble("width", 0), h = t.optDouble("height", 0);
            if (h <= 0 || w / h < 1.3) continue;
            if (SKIP_DEPARTMENTS.contains(o.optString("department_title", ""))) continue;
            List<String> tags = new ArrayList<>();
            for (String field : new String[]{"subject_titles", "term_titles"}) {
                JSONArray a = o.optJSONArray(field);
                for (int k = 0; a != null && k < a.length(); k++) tags.add(a.optString(k).toLowerCase(Locale.ROOT));
            }
            boolean scenery = false, avoid = false;
            for (String tag : tags) {
                for (String g : GENRES) scenery |= tag.equals(g);
                avoid |= avoided(tag);
            }
            String title = o.optString("title", "");
            if (!scenery || avoid || avoided(title.toLowerCase(Locale.ROOT))) continue;
            String artist = o.optString("artist_title", "");
            out.add(new Art(id, String.format(Locale.ROOT, IMAGE, id), title, "null".equals(artist) ? "" : artist));
        }
        return out;
    }

    /**
     * Keeps works that are wide but not scrolls (a handscroll cropped to 16:9 is a sliver of it), minus titles
     * with a subject in AVOID or NOT_SCENERY. Only as good as the titles.
     */
    private static List<Art> parseCma(String json) throws Exception {
        List<Art> out = new ArrayList<>();
        JSONArray data = new JSONObject(json).getJSONArray("data");
        for (int i = 0; i < data.length(); i++) {
            JSONObject o = data.getJSONObject(i);
            JSONObject images = o.optJSONObject("images");
            JSONObject print = images == null ? null : images.optJSONObject("print");
            if (print == null || print.optString("url", "").isEmpty()) continue;
            // The API gives sizes as strings.
            double w = print.optDouble("width", 0), h = print.optDouble("height", 0);
            if (h <= 0 || w / h < 1.3 || w / h > 2.2) continue;
            if (SKIP_DEPARTMENTS.contains(o.optString("department", ""))) continue;
            String title = o.optString("title", "").trim();
            String lower = title.toLowerCase(Locale.ROOT);
            if (title.isEmpty() || avoided(lower) || hasWord(lower, NOT_SCENERY)) continue;
            // "Claude Monet (French, 1840–1926)": the name only.
            JSONArray creators = o.optJSONArray("creators");
            String artist = creators == null || creators.length() == 0 ? ""
                    : creators.optJSONObject(0).optString("description", "");
            int paren = artist.indexOf(" (");
            if (paren >= 0) artist = artist.substring(0, paren);
            out.add(new Art("cma-" + o.optLong("id"), print.getString("url"), title, artist.trim()));
        }
        return out;
    }

    /**
     * Keeps CC0 works that are wide but not panoramas, tagged as scenery, minus any with a topic in
     * SI_NOT_SCENERY or a topic or title in AVOID. The Smithsonian files artists surname first ("Moran,
     * Thomas"); they are turned round for the credit.
     */
    private static List<Art> parseSi(String json) throws Exception {
        List<Art> out = new ArrayList<>();
        JSONArray data = new JSONObject(json).getJSONArray("data");
        for (int i = 0; i < data.length(); i++) {
            JSONObject o = data.getJSONObject(i);
            String image = o.optString("image", "");
            if (image.isEmpty() || !"CC0".equals(o.optString("access"))) continue;
            double w = o.optDouble("width", 0), h = o.optDouble("height", 0);
            if (h <= 0 || w / h < 1.3 || w / h > 2.2) continue;
            JSONArray topics = o.optJSONArray("topics");
            boolean scenery = false, avoid = false;
            for (int k = 0; topics != null && k < topics.length(); k++) {
                String t = topics.optString(k).toLowerCase(Locale.ROOT);
                scenery |= hasWord(t, new String[]{"landscapes", "seascapes", "waterscapes", "cityscapes"});
                avoid |= avoided(t) || hasWord(t, SI_NOT_SCENERY);
            }
            String title = o.optString("title", "").trim();
            if (!scenery || avoid || title.isEmpty() || avoided(title.toLowerCase(Locale.ROOT))) continue;
            String artist = o.optString("artist", "").trim();
            int comma = artist.indexOf(", ");
            if (comma > 0 && artist.indexOf(", ", comma + 2) < 0) {
                artist = artist.substring(comma + 2) + " " + artist.substring(0, comma);
            }
            out.add(new Art("si-" + image, String.format(Locale.ROOT, SI_IMAGE, image), title, artist));
        }
        return out;
    }

    /** The painting's image, downloaded unless cached. Marks it seen: it is about to be shown. */
    private File image(Art art) throws Exception {
        File jpg = new File(dir, art.key + ".jpg");
        if (!jpg.exists()) {
            File tmp = new File(dir, art.key + ".part");
            write(tmp, get(art.url));
            shrink(tmp);
            if (!tmp.renameTo(jpg)) throw new IllegalStateException("rename failed");
            write(new File(dir, art.key + ".txt"), (art.title + "\n" + art.artist).getBytes(StandardCharsets.UTF_8));
            trimCache();
        }
        //noinspection ResultOfMethodCallIgnored
        jpg.setLastModified(System.currentTimeMillis());
        markSeen(art);
        return jpg;
    }

    /**
     * Halves an image wider than MAX_STORED_WIDTH until it fits, in place: a 3400 px painting would take
     * 27 MB of memory each time it is shown, and 2-3 MB of storage in the cache.
     */
    private static void shrink(File f) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= MAX_STORED_WIDTH) return;
        int sample = 2;
        while (o.outWidth / sample > MAX_STORED_WIDTH) sample *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeFile(f.getPath(), o);
        if (bmp == null) throw new IllegalStateException("undecodable image");
        try (OutputStream out = new FileOutputStream(f)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out);
        } finally {
            bmp.recycle();
        }
    }

    private void trimCache() {
        File[] jpgs = dir.listFiles((d, n) -> n.endsWith(".jpg"));
        if (jpgs == null || jpgs.length <= CACHE_FILES) return;
        Arrays.sort(jpgs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < jpgs.length - CACHE_FILES; i++) {
            String id = jpgs[i].getName().replace(".jpg", "");
            //noinspection ResultOfMethodCallIgnored
            jpgs[i].delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, id + ".txt").delete();
        }
    }

    private File randomCached() {
        File[] jpgs = dir.listFiles((d, n) -> n.endsWith(".jpg"));
        return jpgs == null || jpgs.length == 0 ? null : jpgs[random.nextInt(jpgs.length)];
    }

    private Art cachedCaption(File jpg) {
        String id = jpg.getName().replace(".jpg", "");
        try {
            String[] lines = new String(read(new File(dir, id + ".txt")), StandardCharsets.UTF_8).split("\n", 2);
            return new Art(id, null, lines[0], lines.length > 1 ? lines[1] : "");
        } catch (Exception e) {
            return null;
        }
    }

    /** Decodes at roughly screen width; a broken file is deleted so it isn't picked again. */
    private static Bitmap decode(File f, int targetWidth) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int sample = 1;
        while (o.outWidth / (sample * 2) >= targetWidth) sample *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeFile(f.getPath(), o);
        //noinspection ResultOfMethodCallIgnored
        if (bmp == null) f.delete();
        return bmp;
    }

    private static byte[] get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("AIC-User-Agent", USER_AGENT);   // the API asks callers to identify themselves
        c.setRequestProperty("User-Agent", USER_AGENT);
        try {
            if (c.getResponseCode() != 200) throw new IllegalStateException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                return readAll(in);
            }
        } finally {
            c.disconnect();
        }
    }

    private static byte[] read(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void write(File f, byte[] data) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    /** Darkens the top (clock), the left (app name) and the bottom (dock) so text stays legible on any painting. */
    private static Drawable scrim() {
        GradientDrawable vertical = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xA6000000, 0x1F000000, 0x33000000, 0xA6000000, 0xF2000000});
        GradientDrawable left = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x99000000, 0x33000000, 0x00000000});
        return new LayerDrawable(new Drawable[]{vertical, left});
    }
}
