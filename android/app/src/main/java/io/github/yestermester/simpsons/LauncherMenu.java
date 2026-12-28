package io.github.yestermester.simpsons;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleFunction;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The launcher, dressed like the game's own menus: the sections are the knobs of the purple TV set, the open one is on
 * its screen. Plain focusable views, so touch, the D-pad and the left stick work the Android way. A opens a setting,
 * then left and right change it; L1 and R1 change the section, B goes back and Start plays. Everything it does goes
 * through {@link LauncherActivity#request}.
 */
final class LauncherMenu extends FrameLayout {
    private static final int[] TAB_NAMES = {R.string.play, R.string.graphics, R.string.game, R.string.controls,
        R.string.mods, R.string.info};
    private static final String[] TAB_ICONS = {"play", "screen", "disc", "pad", "mods", "info"};
    static final int HOME = 0, GRAPHICS = 1, GAME = 2, CONTROLS = 3, MODS = 4;
    private static final int RAIL = 92, TOP = 50;  // the top is where the console draws its own performance bar
    private static final int POLL_MS = 1500, POLL_BUSY_MS = 400, PICTURE_MS = 15000;
    /** Name, resolution; all at 60 frames. */
    private static final int[] PROFILES = {R.string.profile_saver, R.string.profile_balanced, R.string.profile_best};
    private static final String[] COLOR_KEYS = {"color_vibrance", "color_saturation", "color_contrast", "color_brightness"};
    private static final double[][] LOOKS = {{0, 1, 1, 0}, {.35, 1.1, 1.05, 0}, {.5, 1.15, 1.1, 0}, {-.1, .95, .95, .02}};

    /** A setting with a few values. */
    private class Choice {
        final String key;
        final int label;
        final Object[] values;
        private final Object[] names;  // texts, or string resources
        BooleanSupplier active = () -> true;

        Choice(String key, int label, Object[] values, Object... names) {
            this.key = key;
            this.label = label;
            this.values = values;
            this.names = names;
        }

        int now() {
            Object value = settings.opt(key);
            int nearest = 0;
            for (int i = 0; i < values.length; i++) {
                if (!(value instanceof Number) || !(values[i] instanceof Number)) {
                    if (values[i].equals(value)) return i;
                } else if (distance(values[i], value) < distance(values[nearest], value)) nearest = i;
            }
            return nearest;
        }

        void pick(int index) { set(key, values[index]); }
        String name(int i) { return names[i] instanceof Integer ? string((Integer) names[i]) : (String) names[i]; }
        Choice when(BooleanSupplier condition) { active = condition; return this; }
    }

    private static double distance(Object a, Object b) { return Math.abs(((Number) a).doubleValue() - ((Number) b).doubleValue()); }

    /** One of the game's reversible patches. The state comes with the status, not with the settings. */
    private final class Patch extends Choice {
        private final JSONObject patch;
        private final boolean toggle;

        Patch(JSONObject patch, int label, boolean toggle, Object[] values, Object... names) {
            super(patch.optString("id"), label, values, names);
            this.patch = patch;
            this.toggle = toggle;
        }

        @Override int now() { return Math.max(0, Arrays.asList(values).indexOf(patch.optString("state"))); }

        @Override void pick(int index) {
            try {
                patch.put("state", values[index]);
                JSONObject body = new JSONObject().put("id", key);
                post("/api/patch", toggle ? body.put("enable", index == 1) : body.put("value", values[index]), null);
            } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        }
    }

    private Choice toggle(String key, int label) {
        return new Choice(key, label, new Object[] {false, true}, R.string.off, R.string.on);
    }

    private Choice range(String key, int label, double from, double to, double step, DoubleFunction<String> name) {
        int count = (int) Math.round((to - from) / step) + 1;
        Object[] values = new Object[count], names = new Object[count];
        for (int i = 0; i < count; i++) {
            double value = Math.round((from + i * step) * 1000) / 1000.0;
            values[i] = value;
            names[i] = name.apply(value);
        }
        return new Choice(key, label, values, names);
    }

    private static String percent(double value) { return Math.round(value * 100) + "%"; }
    private static String signed(double value) { return String.format(Locale.ROOT, "%+d", Math.round(value * 100)); }

    private Choice resolution() {
        return new Choice("resolution_scale", R.string.resolution, new Object[] {1, 2, 2, 3}, "720p", "1080p", "1440p", "4K") {
            @Override int now() {
                int scale = settings.optInt(key, 1);
                return scale <= 1 ? 0 : scale >= 3 ? 3 : settings.optBoolean("scene_1080p", true) ? 1 : 2;
            }
            @Override void pick(int index) { set(key, values[index], "scene_1080p", index != 2); }
        };
    }

    private Choice look() {
        return new Choice("", R.string.look, new Object[] {0, 1, 2, 3, 4}, R.string.original, R.string.look_vivid,
                R.string.look_punchy, R.string.look_soft, R.string.custom) {
            @Override int now() {
                for (int i = 0; i < LOOKS.length; i++) {
                    boolean same = true;
                    for (int k = 0; k < COLOR_KEYS.length; k++) same &= Math.abs(settings.optDouble(COLOR_KEYS[k]) - LOOKS[i][k]) < .001;
                    if (same) return i;
                }
                return LOOKS.length;
            }
            @Override void pick(int index) {
                if (index == LOOKS.length) return;  // only shown when the sliders match no look
                Object[] pairs = new Object[2 * COLOR_KEYS.length];
                for (int k = 0; k < COLOR_KEYS.length; k++) {
                    pairs[2 * k] = COLOR_KEYS[k];
                    pairs[2 * k + 1] = LOOKS[index][k];
                }
                set(pairs);
            }
        };
    }

    private final LauncherActivity activity;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final float dp;
    private final Typeface cartoon;
    private final List<View> tabs = new ArrayList<>();
    private final List<Runnable> repaints = new ArrayList<>();
    private final FrameLayout screen, page;
    private final ImageView[] pictures = new ImageView[2];
    private final View shade, night, nightScreen;
    private JSONObject settings = new JSONObject(), status = new JSONObject();
    private Bitmap logo;
    private String signature = "";
    private int tab = -1, front, pictureIndex = -1;
    private boolean started, resumed, importing;
    private Runnable cancelEdit;  // while a setting is open: puts its old value back
    private Sheet sheet;  // on top of everything while a question or a copy is on
    private final Runnable poll = this::refresh, nextPicture = this::showPicture;

    LauncherMenu(LauncherActivity activity) {
        super(activity);
        this.activity = activity;
        dp = getResources().getDisplayMetrics().density;
        cartoon = Typeface.createFromAsset(activity.getAssets(), "launcher/fonts/LuckiestGuy-Regular.ttf");
        setBackground(new Panel.Television(dp, px(RAIL)));
        night = new View(activity);
        night.setBackgroundColor(0x520a0a2a);
        addView(night, fill());

        screen = new FrameLayout(activity);
        screen.setBackground(new Panel.Screen(dp, false));
        screen.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Panel.Television.CORNER * dp);
            }
        });
        screen.setClipToOutline(true);
        for (int i = 0; i < pictures.length; i++) {
            pictures[i] = new ImageView(activity);
            pictures[i].setScaleType(ImageView.ScaleType.CENTER_CROP);
            pictures[i].setAlpha(0f);
            screen.addView(pictures[i], fill());
        }
        shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[] {0xb0101848, 0x30101848, 0}));
        screen.addView(shade, fill());
        nightScreen = new View(activity);
        nightScreen.setBackgroundColor(0x2e0a0a2a);
        screen.addView(nightScreen, fill());
        page = new FrameLayout(activity);
        page.setClipChildren(false);
        screen.addView(page, fill());
        View glass = new View(activity);
        glass.setBackground(new Panel.Screen(dp, true));
        screen.addView(glass, fill());
        int border = px(Panel.Television.MARGIN + Panel.Television.BORDER);
        LayoutParams place = fill();
        place.setMargins(px(RAIL + Panel.Television.BORDER), border, border, border);
        addView(screen, place);
        addView(rail(), new LayoutParams(px(RAIL), LayoutParams.MATCH_PARENT));
        paintTheme();
    }

    // ---- life ----
    /** The activity has the settings: the menu can be used. */
    void start(int firstTab) {
        started = true;
        reload(() -> {
            show(firstTab, false);
            enter();
            refresh();
        });
    }

    void resume() {
        resumed = true;
        if (!started) return;
        reload(() -> show(tab, false));  // the game's own menu may have changed them
        refresh();
        schedulePicture(PICTURE_MS);
    }

    void pause() {
        resumed = false;
        removeCallbacks(poll);
        removeCallbacks(nextPicture);
    }

    void destroy() { worker.shutdownNow(); }
    int tab() { return Math.max(0, tab); }
    void open(int index) {
        if (sheet != null) return;
        if (index != tab) show(index, true);
        enter();
    }

    /** The logo of the player's disc; called again after an import. Not on the main thread. */
    void loadLogo(java.io.File game) {
        Bitmap picture = DiscLogo.load(game);
        post(() -> {
            logo = picture;
            if (tab == HOME) show(HOME, false);
        });
    }

    private void reload(Runnable then) {
        ask("GET", "/api/settings", null, answer -> {
            JSONObject values = answer.optJSONObject("values");
            if (values != null) settings = values;
            then.run();
        });
    }

    private void ask(String method, String path, JSONObject body, Consumer<JSONObject> then) {
        if (worker.isShutdown()) return;
        String text = body == null ? "{}" : body.toString();
        worker.execute(() -> {
            JSONObject answer = activity.request(method, path, text);
            post(() -> { if (!activity.isDestroyed()) then.accept(answer); });
        });
    }

    /** Failures are shown; {@code then} runs only when it worked. */
    private void post(String path, JSONObject body, Runnable then) {
        ask("POST", path, body, answer -> {
            if (!answer.optBoolean("ok")) tell(answer.optString("msg"));
            else if (then != null) then.run();
            refresh();
        });
    }

    private void set(Object... pairs) {
        try {
            JSONObject changed = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) {
                settings.put((String) pairs[i], pairs[i + 1]);
                changed.put((String) pairs[i], pairs[i + 1]);
            }
            ask("POST", "/api/settings", new JSONObject().put("values", changed),
                    answer -> { if (!answer.optBoolean("ok")) tell(answer.optString("msg")); });
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        for (Runnable repaint : repaints) repaint.run();
    }

    private void refresh() {
        removeCallbacks(poll);
        if (!resumed || !started) return;
        ask("GET", "/api/status", null, answer -> {
            removeCallbacks(poll);
            if (answer.has("install")) apply(answer);
            if (resumed) postDelayed(poll, importing ? POLL_BUSY_MS : POLL_MS);
        });
    }

    private void apply(JSONObject now) {
        status = now;
        JSONObject install = now.optJSONObject("install");
        boolean running = install.optBoolean("running") && !install.optString("phase").equals("preparing");
        if (running) showImport(install);
        else if (importing) importEnded(install);
        if (pictureIndex < 0 && list("art").length() > 0) showPicture();
        String seen = now.optBoolean("gamedata_ready") + "|" + now.optBoolean("engine_ready") + "|" + now.optBoolean("running")
                + now.opt("patches") + now.opt("mods") + now.opt("backups") + now.opt("update") + now.opt("art_running");
        if (seen.equals(signature) || cancelEdit != null) return;
        signature = seen;
        show(tab, false);
    }

    private JSONArray list(String key) {
        JSONArray array = status.optJSONArray(key);
        return array == null ? new JSONArray() : array;
    }

    private boolean installed() { return status.optBoolean("gamedata_ready"); }

    // ---- the pictures of the first section: frames of the disc's own cutscenes ----
    private void schedulePicture(int delay) {
        removeCallbacks(nextPicture);
        if (resumed) postDelayed(nextPicture, delay);
    }

    private void showPicture() {
        JSONArray names = list("art");
        schedulePicture(PICTURE_MS);
        if (names.length() == 0 || tab > HOME) return;
        pictureIndex = (pictureIndex + 1) % names.length();
        java.io.File file = activity.picture(names.optString(pictureIndex));
        if (file == null || worker.isShutdown()) return;
        worker.execute(() -> {
            Bitmap picture = BitmapFactory.decodeFile(file.getPath());
            if (picture != null) post(() -> {
                ImageView before = pictures[front];
                front = 1 - front;
                pictures[front].setImageBitmap(picture);
                before.animate().alpha(0f).setDuration(700);
                if (tab == HOME) pictures[front].animate().alpha(1f).setDuration(700);
            });
        });
    }

    // ---- sections ----
    private View rail() {
        LinearLayout rail = new LinearLayout(activity);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(px(7), px(14), px(7), px(12));
        rail.setClipChildren(false);
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int index = i;
            LinearLayout view = new LinearLayout(activity);
            view.setId(View.generateViewId());
            view.setOrientation(LinearLayout.VERTICAL);
            view.setGravity(Gravity.CENTER);
            Glyph glyph = new Glyph(activity, TAB_ICONS[i], Panel.TEXT);
            view.addView(glyph, px(36), px(36));
            TextView name = text(string(TAB_NAMES[i]), 13, Panel.TEXT);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setPadding(0, px(2), 0, 0);
            name.setGravity(Gravity.CENTER);
            view.addView(name);
            pressable(view, () -> open(index));
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1);
            if (i > 0) place.topMargin = px(5);
            rail.addView(view, place);
            tabs.add(view);
            // Right always goes in, never to whatever is nearest.
            view.setOnKeyListener((v, code, event) -> {
                if (code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) open(index);
                return true;
            });
        }
        tabs.get(0).setNextFocusUpId(tabs.get(0).getId());
        tabs.get(tabs.size() - 1).setNextFocusDownId(tabs.get(tabs.size() - 1).getId());
        return rail;
    }

    private void paintTheme() {
        String theme = activity.theme();
        boolean dark = theme.equals("dark") || theme.equals("system")
                && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        night.setVisibility(dark ? VISIBLE : GONE);
        nightScreen.setVisibility(dark ? VISIBLE : GONE);
    }

    /** Builds the section again; the cursor and the scroll stay where they were when it is the same one. */
    private void show(int index, boolean animate) {
        if (index < 0) return;
        boolean same = index == tab, focused = page.hasFocus();
        View cursor = page.findFocus(), old = page.findViewWithTag("scroll");
        Object tag = cursor == null ? null : cursor.getTag();
        int scrolled = old == null ? 0 : old.getScrollY();
        tab = index;
        cancelEdit = null;
        repaints.clear();
        for (int i = 0; i < tabs.size(); i++) {
            ViewGroup view = (ViewGroup) tabs.get(i);
            view.setBackground(Panel.states(Panel.tab(dp), i == index));
            Glyph glyph = (Glyph) view.getChildAt(0);
            glyph.setBackground(i == index ? Panel.litKnob(dp) : Panel.knob(dp));
            glyph.getBackground().mutate();
            glyph.on = i == index;
            glyph.invalidate();
        }
        View content = index == HOME ? home() : section(index);
        if (same && focused) tabs.get(index).requestFocus();  // or removing the view would throw the cursor elsewhere
        page.removeAllViews();
        page.addView(content, fill());
        pictures[front].animate().alpha(index == HOME ? 1f : 0f).setDuration(animate ? 250 : 0);
        shade.animate().alpha(index == HOME ? 1f : 0f).setDuration(animate ? 250 : 0);
        if (same) {
            View scroll = content.findViewWithTag("scroll");
            if (scroll != null) scroll.post(() -> scroll.scrollTo(0, scrolled));
            if (focused) {
                View again = tag == null ? null : content.findViewWithTag(tag);
                if (again == null || !again.requestFocus()) enter();
            }
            if (sheet != null) behind(FOCUS_BLOCK_DESCENDANTS);
        }
        if (!animate) return;
        content.setAlpha(0f);
        content.setTranslationX(px(28));
        content.animate().alpha(1f).translationX(0f).setDuration(380).setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
    }

    /** Where left and right go from a view of the open section; itself means nowhere. */
    private static void sideways(View view, int left, int right) {
        view.setNextFocusLeftId(left);
        view.setNextFocusRightId(right);
    }

    private View home() {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        column.setPadding(px(26), px(TOP - Panel.Television.MARGIN - Panel.Television.BORDER), px(26), px(20));

        if (logo != null) {
            ImageView picture = new ImageView(activity);
            picture.setImageBitmap(logo);
            picture.setScaleType(ImageView.ScaleType.FIT_START);
            picture.setContentDescription(string(R.string.game_title));
            column.addView(picture, new LinearLayout.LayoutParams(px(400), 0, 1));
        } else {
            TextView title = text(string(R.string.game_title), 44, Panel.YELLOW);
            title.setTypeface(cartoon);
            title.setSingleLine(false);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setShadowLayer(3 * dp, 0, 2 * dp, Panel.INK);
            column.addView(title, new LinearLayout.LayoutParams(px(400), 0, 1));
        }

        LinearLayout play = new LinearLayout(activity);
        play.setGravity(Gravity.CENTER);
        Glyph glyph = new Glyph(activity, installed() ? "play" : "disc", Panel.INK);
        play.addView(glyph, px(34), px(34));
        TextView name = text(string(!status.has("install") || status.optBoolean("preparing") ? R.string.preparing
                : installed() ? R.string.play : R.string.install), 24, Panel.INK);
        name.setTypeface(cartoon);
        name.setAllCaps(true);
        name.setPadding(px(8), px(5), px(14), 0);  // the font sits high on its line
        play.addView(name);
        pressable(play, this::play);
        play.setBackground(Panel.states(Panel.lit(dp), true));
        play.setId(View.generateViewId());
        play.setTag("play");
        play.setFocusedByDefault(true);
        play.setNextFocusUpId(play.getId());
        sideways(play, tabs.get(HOME).getId(), play.getId());
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(px(290), px(58));
        place.topMargin = px(8);
        place.bottomMargin = px(18);
        column.addView(play, place);

        LinearLayout cards = new LinearLayout(activity);
        cards.setClipChildren(false);
        Choice resolution = resolution();
        List<View> all = new ArrayList<>();
        for (int i = 0; i < PROFILES.length; i++) {
            final int index = i;
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(px(16), 0, px(10), 0);
            TextView title = text(string(PROFILES[i]), 18, Panel.TEXT);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(title);
            card.addView(text(resolution.name(i) + ", 60 fps", 15, Panel.TEXT));
            pressable(card, () -> {
                resolution.pick(index);
                set("frame_rate", 60);
            });
            LinearLayout.LayoutParams share = new LinearLayout.LayoutParams(0, px(70), 1);
            if (i > 0) share.leftMargin = px(12);
            cards.addView(card, share);
            card.setId(View.generateViewId());
            card.setTag("profile" + i);
            card.setNextFocusUpId(play.getId());
            card.setNextFocusDownId(card.getId());
            all.add(card);
        }
        for (int i = 0; i < all.size(); i++) {
            sideways(all.get(i), (i == 0 ? tabs.get(HOME) : all.get(i - 1)).getId(), all.get(Math.min(i + 1, all.size() - 1)).getId());
        }
        play.setNextFocusDownId(all.get(0).getId());
        Runnable paint = () -> {
            for (int i = 0; i < all.size(); i++) {
                boolean chosen = resolution.now() == i && settings.optInt("frame_rate") == 60;
                ViewGroup card = (ViewGroup) all.get(i);
                card.setSelected(chosen);
                card.setBackground(Panel.states(chosen ? Panel.lit(dp) : Panel.card(dp), true));
                for (int k = 0; k < 2; k++) ((TextView) card.getChildAt(k)).setTextColor(chosen ? Panel.INK : Panel.TEXT);
            }
        };
        paint.run();
        repaints.add(paint);
        column.addView(cards);
        return column;
    }

    private View section(int index) {
        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setClipChildren(false);
        rows.setClipToPadding(false);
        rows.setPadding(px(4), px(4), px(4), px(16));
        switch (index) {
            case GRAPHICS: graphics(rows); break;
            case GAME: game(rows); break;
            case CONTROLS: controls(rows); break;
            case MODS: mods(rows); break;
            default: info(rows);
        }
        View first = null, last = null;
        for (int i = 0; i < rows.getChildCount(); i++) {
            if (!rows.getChildAt(i).isFocusable()) continue;
            last = rows.getChildAt(i);
            if (first == null) first = last;
        }
        if (first != null) {
            first.setFocusedByDefault(true);
            first.setNextFocusUpId(first.getId());
            last.setNextFocusDownId(last.getId());
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.setTag("scroll");
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(px(24));
        scroll.setFocusable(false);
        scroll.addView(rows);
        FrameLayout frame = new FrameLayout(activity);
        frame.setPadding(px(22), px(TOP - Panel.Television.MARGIN - Panel.Television.BORDER), px(22), 0);
        frame.addView(scroll, fill());
        return frame;
    }

    private void graphics(LinearLayout rows) {
        heading(rows, R.string.picture);
        rows.addView(row(resolution()));
        rows.addView(row(new Choice("frame_rate", R.string.frame_rate, new Object[] {30, 60, 90, 120, 144, 165, 240, 0},
                "30", "60", "90", "120", "144", "165", "240", R.string.unlimited)));
        rows.addView(row(new Choice("menu_frame_rate", R.string.menu_frame_rate, new Object[] {30, 0}, "30", R.string.same_as_levels)));
        rows.addView(row(new Choice("swap_post_effect", R.string.antialiasing, new Object[] {"none", "fxaa", "fxaa_extreme"},
                R.string.off, "FXAA", "FXAA+")));
        rows.addView(row(new Choice("native_rt_original_resolution_targets", R.string.shadows, new Object[] {"832:13", ""},
                R.string.shadows_original, R.string.shadows_full).when(() -> settings.optInt("resolution_scale") > 1)));
        rows.addView(row(new Choice("anisotropic_override", R.string.anisotropic, new Object[] {0, 2, 3, 4, 5},
                R.string.off, "2x", "4x", "8x", "16x")));
        rows.addView(row(new Choice("character_tessellation", R.string.tessellation, new Object[] {"off", "low", "medium", "high"},
                R.string.off, R.string.low, R.string.medium, R.string.high)));
        rows.addView(row(new Choice("eye_shading", R.string.eyes, new Object[] {"clean", "original"}, R.string.clean, R.string.original)));
        rows.addView(row(new Choice("present_effect", R.string.upscaling, new Object[] {"bilinear", "fsr", "cas"},
                R.string.bilinear, "FSR 1", "CAS")));
        rows.addView(row(new Choice("present_fsr_sharpness_reduction", R.string.fsr_sharpness, new Object[] {1.0, .5, .2, 0.0},
                R.string.very_soft, R.string.soft, R.string.normal, R.string.strong)
                .when(() -> settings.optString("present_effect").equals("fsr"))));

        heading(rows, R.string.lines_and_colors);
        BooleanSupplier soft = () -> settings.optString("ink_outlines").equals("soft");
        rows.addView(row(new Choice("ink_outlines", R.string.outlines, new Object[] {"off", "soft", "original"},
                R.string.off, R.string.outlines_soft, R.string.original)));
        rows.addView(row(range("ink_outline_strength", R.string.outline_strength, .1, 1, .05, LauncherMenu::percent).when(soft)));
        String[] colors = {"000000", "3C3C3C", "46281A", "0F1E50", "5A0F0F"};
        String color = settings.optString("ink_outline_color", colors[0]).toUpperCase(Locale.ROOT);
        boolean custom = !Arrays.asList(colors).contains(color);
        Object[] values = custom ? new Object[] {colors[0], colors[1], colors[2], colors[3], colors[4], color} : colors;
        Object[] names = {R.string.black, R.string.dark_grey, R.string.dark_brown, R.string.dark_blue, R.string.dark_red, "#" + color};
        BooleanSupplier drawn = () -> !settings.optString("ink_outlines").equals("off");
        rows.addView(row(new Choice("ink_outline_color", R.string.outline_color, values, Arrays.copyOf(names, values.length)).when(drawn)));
        rows.addView(action("color", R.string.outline_custom, "#" + color, () -> write(R.string.outline_custom_ask, color,
                InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_CLASS_TEXT, written -> {
                    String hex = written.replace("#", "").trim().toUpperCase(Locale.ROOT);
                    if (!hex.matches("[0-9A-F]{6}")) { tell(string(R.string.outline_custom_wrong)); return; }
                    set("ink_outline_color", hex);
                    show(tab, false);
                })));
        rows.addView(row(look()));
        rows.addView(row(range("color_vibrance", R.string.vibrance, -.5, 1, .05, LauncherMenu::signed)));
        rows.addView(row(range("color_saturation", R.string.saturation, 0, 2, .05, LauncherMenu::percent)));
        rows.addView(row(range("color_contrast", R.string.contrast, .8, 1.2, .01, LauncherMenu::percent)));
        rows.addView(row(range("color_brightness", R.string.brightness, -.1, .1, .01, LauncherMenu::signed)));

        heading(rows, R.string.advanced);
        rows.addView(row(toggle("vsync", R.string.vsync)));
        rows.addView(row(toggle("present_letterbox", R.string.letterbox)));
        rows.addView(row(toggle("native_gpu_calls", R.string.gpu_calls)));
        rows.addView(row(new Choice("render_target_path_vulkan", R.string.renderer, new Object[] {"native", "fsi"},
                R.string.renderer_native, R.string.renderer_legacy)));
    }

    private void game(LinearLayout rows) {
        heading(rows, R.string.game);
        rows.addView(row(new Choice("user_language", R.string.language, new Object[] {6, 1, 4, 3, 5, 2},
                "Italiano", "English", "Fran\u00e7ais", "Deutsch", "Espa\u00f1ol", "\u65e5\u672c\u8a9e")));
        rows.addView(row(toggle("subtitles", R.string.subtitles)));
        rows.addView(row(toggle("cutscene_skip", R.string.skip_cutscenes)));
        JSONArray patches = list("patches");
        for (int i = 0; i < patches.length(); i++) {
            JSONObject patch = patches.optJSONObject(i);
            if (!patch.optBoolean("available")) continue;
            if (patch.optString("id").equals("skip_intro")) {
                rows.addView(row(new Patch(patch, R.string.skip_intro, true, new Object[] {"off", "on"}, R.string.off, R.string.on)));
            } else if (patch.optString("id").equals("start_episode")) {
                JSONArray options = patch.optJSONArray("options");
                Object[] ids = new Object[options.length()], names = new Object[options.length()];
                for (int k = 0; k < ids.length; k++) {
                    ids[k] = options.optJSONObject(k).optString("id");
                    names[k] = options.optJSONObject(k).optString("name");
                }
                if (ids.length > 0) rows.addView(row(new Patch(patch, R.string.start_episode, false, ids, names)));
            }
        }
        rows.addView(row(toggle("freeroam_coop", R.string.coop)));

        heading(rows, R.string.audio);
        rows.addView(row(toggle("audio_mute", R.string.mute_all)));
        rows.addView(row(new Choice("audio_dialogue_level", R.string.voices, new Object[] {1.0, 1.4, 2.0},
                R.string.original, R.string.voices_clear, R.string.voices_loud)));
        rows.addView(row(new Choice("audio_maxqframes", R.string.audio_buffer, new Object[] {16, 32, 64},
                R.string.small, R.string.normal, R.string.large)));

        heading(rows, R.string.files);
        rows.addView(action("files", R.string.game_files, string(installed() ? R.string.installed : R.string.to_install), this::askGame));
        rows.addView(action("backup", R.string.backup_saves, "", () ->
                post("/api/backup-saves", null, () -> tell(string(R.string.backup_done)))));
        JSONArray backups = list("backups");
        for (int i = backups.length() - 1; i >= 0; i--) {
            JSONObject backup = backups.optJSONObject(i);
            String name = backup.optString("name");
            String[] part = name.split("-");
            String date = part.length < 5 ? name : part[2] + "/" + part[1] + "/" + part[0] + "  " + part[3] + ":" + part[4];
            rows.addView(action(name, string(R.string.restore_saves, date), backup.optLong("size_kb") + " KB", () ->
                    new Sheet(string(R.string.restore_question, date)).button(R.string.restore, () -> {
                        try {
                            post("/api/restore-saves", new JSONObject().put("name", name), () -> tell(string(R.string.restored)));
                        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
                    }).button(R.string.cancel, null).show()));
        }
    }

    private void controls(LinearLayout rows) {
        heading(rows, R.string.touch_controls);
        BooleanSupplier touch = () -> !settings.optString("touch_scheme").equals(TouchLayoutStore.OFF);
        rows.addView(row(new Choice("touch_scheme", R.string.touch_scheme, new Object[] {"simple", "gamepad", TouchLayoutStore.OFF},
                R.string.touch_simple, R.string.touch_gamepad, R.string.pad_only)));
        rows.addView(action("layout", R.string.edit_layout, "", () -> post("/api/edit-touch-layout", null, null)));
        rows.addView(row(range("touch_size", R.string.touch_size, .8, 1.3, .05, LauncherMenu::percent).when(touch)));
        rows.addView(row(range("touch_opacity", R.string.touch_opacity, .2, .85, .05, LauncherMenu::percent).when(touch)));
        rows.addView(row(toggle("hide_with_controller", R.string.hide_with_controller).when(touch)));
        rows.addView(row(toggle("touch_haptics", R.string.haptics).when(touch)));
        rows.addView(row(toggle("floating_stick", R.string.floating_stick).when(() -> settings.optString("touch_scheme").equals("gamepad"))));
        rows.addView(row(toggle("touch_show_editor", R.string.show_editor).when(touch)));
        heading(rows, R.string.touch_camera);
        rows.addView(row(range("touch_deadzone", R.string.deadzone, 0, .35, .01, LauncherMenu::percent).when(touch)));
        rows.addView(row(range("touch_camera_sensitivity", R.string.camera_sensitivity, .5, 2, .05, LauncherMenu::percent).when(touch)));
        rows.addView(row(toggle("touch_camera_invert_y", R.string.invert_y).when(touch)));
    }

    private void mods(LinearLayout rows) {
        heading(rows, R.string.mods);
        rows.addView(action("install", R.string.install_mod, "ZIP", () -> changeMods("install", null, null)));
        String language = settings.optString("mods_language");
        rows.addView(action("language", R.string.mods_language, language.isEmpty() ? string(R.string.mods_language_game) : language,
                () -> write(R.string.mods_language_ask, language, InputType.TYPE_CLASS_TEXT, written -> {
                    try {
                        settings.put("mods_language", written);
                        post("/api/settings", new JSONObject().put("values", new JSONObject().put("mods_language", written)), null);
                    } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
                    show(tab, false);
                })));
        List<JSONObject> mods = new ArrayList<>();
        JSONArray all = list("mods");
        for (int i = 0; i < all.length(); i++) mods.add(all.optJSONObject(i));
        mods.sort((a, b) -> {
            int order = Integer.compare(a.optBoolean("requested") ? a.optInt("priority") : Integer.MAX_VALUE,
                    b.optBoolean("requested") ? b.optInt("priority") : Integer.MAX_VALUE);
            return order != 0 ? order : a.optString("name").compareToIgnoreCase(b.optString("name"));
        });
        List<String> order = new ArrayList<>();
        for (JSONObject mod : mods) if (mod.optBoolean("requested")) order.add(mod.optString("id"));
        for (JSONObject mod : mods) {
            boolean on = mod.optBoolean("enabled"), required = on && !mod.optBoolean("requested");
            rows.addView(action(mod.optString("id"), mod.optString("name"), string(required ? R.string.required : on ? R.string.on : R.string.off),
                    () -> askMod(mod, order)));
        }
        if (mods.isEmpty()) rows.addView(note(string(R.string.no_mods)));
    }

    private void askMod(JSONObject mod, List<String> order) {
        String id = mod.optString("id"), author = mod.optString("author"), about = mod.optString("description");
        boolean on = mod.optBoolean("enabled"), requested = mod.optBoolean("requested");
        Sheet question = new Sheet(mod.optString("name") + "  " + mod.optString("version")
                + (author.isEmpty() ? "" : "\n" + author) + (about.isEmpty() ? "" : "\n\n" + about));
        if (requested || !on) question.button(on ? R.string.turn_off : R.string.turn_on, () -> changeMods("enable", id, !on));
        int at = order.indexOf(id);
        for (int step = -1; step <= 1; step += 2) {
            int to = at + step;
            if (at < 0 || to < 0 || to >= order.size()) continue;
            question.button(step < 0 ? R.string.move_up : R.string.move_down, () -> {
                List<String> moved = new ArrayList<>(order);
                java.util.Collections.swap(moved, at, to);
                changeMods("order", null, new JSONArray(moved));
            });
        }
        question.button(R.string.close, null).show();
    }

    private void changeMods(String action, String id, Object enabled) {
        try {
            JSONObject body = new JSONObject().put("action", action);
            if (id != null) body.put("id", id);
            if (enabled != null) body.put("enabled", enabled);
            post("/api/mods", body, null);
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    private void info(LinearLayout rows) {
        heading(rows, R.string.app);
        JSONObject update = status.optJSONObject("update");
        boolean available = update != null && update.optBoolean("update_available");
        rows.addView(action("version", R.string.version, available ? update.optString("latest_tag") : status.optString("version"), () -> {
            if (!available) {
                post("/api/check-updates", null, null);
                tell(activity.official() ? string(R.string.checking) : string(R.string.personal_build));
            } else new Sheet(update.optString("msg")).button(R.string.update, () -> post("/api/apply-update", null, null))
                    .button(R.string.cancel, null).show();
        }));
        if (update != null && !update.optString("apply_msg").isEmpty()) rows.addView(note(update.optString("apply_msg")));
        rows.addView(row(new Choice("ui_theme", R.string.theme, new Object[] {"system", "light", "dark"},
                R.string.theme_system, R.string.theme_day, R.string.theme_night) {
            @Override int now() { return Math.max(0, Arrays.asList(values).indexOf(activity.theme())); }
            @Override void pick(int index) {
                activity.setTheme((String) values[index]);
                paintTheme();
            }
        }));
        rows.addView(action("art", R.string.new_pictures, status.optBoolean("art_running") ? string(R.string.working) : "", () ->
                post("/api/regen-art", null, () -> pictureIndex = -1)));

        heading(rows, R.string.help);
        rows.addView(action("log", R.string.game_log, "", this::showLog));
        rows.addView(action("support", R.string.support_bundle, "ZIP", () -> post("/api/support-bundle", null, null)));
        rows.addView(action("issues", R.string.project_page, "GitHub", () ->
                activity.openExternal(Uri.parse("https://github.com/" + AppUpdater.REPO))));
        rows.addView(note(string(R.string.legal)));
    }

    private void showLog() {
        ask("GET", "/api/log", null, answer -> {
            JSONArray lines = answer.optJSONArray("lines");
            StringBuilder text = new StringBuilder();
            for (int i = 0; lines != null && i < lines.length(); i++) text.append(lines.optString(i)).append('\n');
            String log = text.length() == 0 ? string(R.string.no_log) : text.toString();
            new Sheet(log).asLog().button(R.string.copy, () -> ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("log", log))).button(R.string.close, null).show();
        });
    }

    // ---- rows ----
    private void heading(LinearLayout rows, int label) {
        TextView title = text(string(label), 19, Panel.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setShadowLayer(2 * dp, dp, dp, Panel.INK);
        title.setPadding(px(6), px(rows.getChildCount() == 0 ? 0 : 12), 0, px(1));
        rows.addView(title);
        View line = new View(activity);  // the yellow stroke under the game's own titles
        GradientDrawable stroke = new GradientDrawable();
        stroke.setColor(Panel.YELLOW);
        stroke.setCornerRadius(2 * dp);
        line.setBackground(stroke);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(Math.round(title.getPaint().measureText(title.getText().toString())), px(3));
        place.leftMargin = px(6);
        place.bottomMargin = px(8);
        rows.addView(line, place);
    }

    private TextView note(String words) {
        TextView view = text(words, 13, Panel.QUIET);
        view.setSingleLine(false);
        view.setPadding(px(6), px(8), px(6), px(8));
        return view;
    }

    /** A row of the open section: takes the cursor, left goes back to the knobs. */
    private LinearLayout plate(String tag, String label) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(16), 0, px(6), 0);
        row.setBackground(Panel.states(Panel.row(dp), true));
        row.setId(View.generateViewId());
        row.setTag(tag);
        row.setFocusable(true);
        sideways(row, tabs.get(tab).getId(), row.getId());
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(48));
        place.bottomMargin = px(6);
        row.setLayoutParams(place);
        TextView name = text(label, 17, Panel.TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    private View action(String tag, int label, String state, Runnable run) { return action(tag, string(label), state, run); }

    private View action(String tag, String label, String state, Runnable run) {
        LinearLayout row = plate("do " + tag, label);
        if (!state.isEmpty()) {
            TextView value = text(state, 16, Panel.YELLOW);
            value.setTypeface(Typeface.DEFAULT_BOLD);
            value.setPadding(px(8), 0, px(2), 0);
            row.addView(value);
        }
        row.addView(new Glyph(activity, "next", Panel.TEXT), px(30), px(30));
        row.setOnClickListener(v -> run.run());
        return row;
    }

    private View row(Choice choice) {
        LinearLayout row = plate(choice.key + choice.label, string(choice.label));
        int letters = 0;
        for (int i = 0; i < choice.values.length; i++) letters += choice.name(i).length() + 3;
        // Side by side when they fit, else one at a time between two arrows.
        TextView[] options = new TextView[choice.values.length > 5 || letters > 44 ? 1 : choice.values.length];
        boolean single = options.length == 1;
        boolean[] editing = {false};
        Runnable paint = () -> {
            int now = choice.now();
            for (int i = 0; i < options.length; i++) {
                boolean on = single || i == now;
                options[i].setBackground(!on ? null : editing[0] ? Panel.lit(dp).focused() : single ? null : Panel.lit(dp));
                options[i].setTextColor(!on ? Panel.QUIET : single && !editing[0] ? Panel.YELLOW : Panel.INK);
            }
            if (single) options[0].setText(choice.name(now));
            row.setAlpha(choice.active.getAsBoolean() ? 1f : 0.45f);
            row.setContentDescription(string(choice.label) + ": " + choice.name(now));
        };
        IntConsumer choose = index -> {
            choice.pick(Math.max(0, Math.min(choice.values.length - 1, index)));
            for (Runnable repaint : repaints) repaint.run();
        };
        if (single) row.addView(arrow("back", () -> choose.accept(choice.now() - 1)), px(40), px(38));
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            TextView option = options[i] = text(single ? "" : choice.name(i), 16, Panel.QUIET);
            option.setTypeface(Typeface.DEFAULT_BOLD);
            option.setGravity(Gravity.CENTER);
            option.setMinWidth(px(single ? 150 : 54));
            option.setPadding(px(12), 0, px(12), 0);
            if (!single) option.setOnClickListener(v -> choose.accept(index));
            option.setFocusable(false);  // the row holds the focus
            row.addView(option, LayoutParams.WRAP_CONTENT, px(38));
        }
        if (single) row.addView(arrow("next", () -> choose.accept(choice.now() + 1)), px(40), px(38));
        Consumer<Boolean> edit = on -> {
            int before = choice.now();
            editing[0] = on;
            cancelEdit = on ? () -> choose.accept(before) : null;
            row.setBackground(on ? Panel.row(dp) : Panel.states(Panel.row(dp), true));  // the ring moves from the row to its value
            paint.run();
        };
        row.setOnClickListener(v -> {
            if (editing[0]) edit.accept(false);
            else if (choice.values.length > 2 && !v.isInTouchMode()) edit.accept(true);
            else choose.accept((choice.now() + 1) % choice.values.length);  // two values: nothing to choose from
        });
        row.setOnFocusChangeListener((v, focused) -> { if (!focused && editing[0]) edit.accept(false); });
        row.setOnKeyListener((v, code, event) -> {
            if (!editing[0]) return false;
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                if (down) return true;
                cancelEdit.run();
                edit.accept(false);
                return true;
            }
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (down) choose.accept(choice.now() + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1));
            return true;
        });
        paint.run();
        repaints.add(paint);
        return row;
    }

    private View arrow(String icon, Runnable run) {
        Glyph arrow = new Glyph(activity, icon, Panel.TEXT);
        arrow.setOnClickListener(v -> run.run());
        arrow.setFocusable(false);
        return arrow;
    }

    // ---- playing and installing ----
    private void play() {
        if (!status.has("install") || status.optBoolean("preparing")) return;
        if (installed()) post("/api/launch", null, null);
        else askGame();
    }

    private void askGame() {
        new Sheet(string(installed() ? R.string.reinstall_question : R.string.install_question))
                .button(R.string.choose_iso, () -> post("/api/install", null, null))
                .button(R.string.choose_folder, () -> post("/api/import-folder", null, null))
                .button(R.string.cancel, null).show();
    }

    private void showImport(JSONObject install) {
        boolean mod = install.optString("target").equals("mod");
        if (!importing || sheet == null || sheet.bar == null) {
            importing = true;
            new Sheet("").withBar().keepOpen().button(R.string.stop, () -> post("/api/cancel-install", null, null)).show();
        }
        int percent = install.optInt("percent", -1);
        String phase = install.optString("phase");
        int title = phase.equals("scanning") ? R.string.phase_scanning : phase.equals("verifying") ? R.string.phase_verifying
                : phase.equals("finishing") ? R.string.phase_finishing : phase.equals("building") ? R.string.phase_building : mod ? R.string.phase_mod : R.string.phase_copying;
        double done = install.optLong("bytes") / 1e9, total = install.optLong("total_bytes") / 1e9;
        String counts = total > 0.01 ? String.format(Locale.getDefault(), "\n%.2f / %.2f GB", done, total) : "";
        long left = install.optLong("remaining_seconds");
        if (left > 0) counts += "   " + string(R.string.time_left, Math.max(1, Math.round(left / 60f)));
        sheet.message.setText(string(title) + (percent >= 0 ? "  " + percent + "%" : "") + counts
                + (mod ? "" : "\n\n" + string(phase.equals("building") ? R.string.build_background : R.string.import_background)));
        sheet.bar.setIndeterminate(percent < 0);
        sheet.bar.setProgress(Math.max(0, percent));
    }

    private void importEnded(JSONObject install) {
        importing = false;
        if (sheet != null) sheet.close();
        boolean mod = install.optString("target").equals("mod") || tab == MODS;
        String phase = install.optString("phase");
        if (install.optBoolean("ok")) tell(string(mod ? R.string.mod_installed : R.string.game_installed));
        else tell(phase.equals("cancelled") ? string(R.string.import_cancelled) : install.optString("message"));
        if (install.optBoolean("ok") && !mod) activity.gameImported();
    }

    // ---- the window on top ----
    void tell(String message) { new Sheet(message).button(R.string.ok, null).show(); }

    private void write(int question, String before, int type, Consumer<String> then) {
        Sheet window = new Sheet(string(question)).withField(before, type);
        window.button(R.string.ok, () -> then.accept(window.field.getText().toString())).button(R.string.cancel, null).show();
    }

    private void behind(int focus) {
        page.setDescendantFocusability(focus);
        ((ViewGroup) tabs.get(0).getParent()).setDescendantFocusability(focus);
    }

    /** A question, an answer or a running copy over the whole screen. */
    private final class Sheet extends FrameLayout {
        final TextView message;
        private final LinearLayout box, buttons;
        private final ScrollView scroll;
        private ProgressBar bar;
        private EditText field;
        private boolean closable = true, closed, log;
        private Object before;  // where the cursor goes back to

        Sheet(String title) {
            super(activity);
            setBackgroundColor(0xb00a0a2a);
            setClickable(true);  // nothing behind it takes the finger
            setFocusable(false);  // a clickable view takes the cursor by itself
            box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(Panel.window(dp));
            box.setPadding(px(26), px(22), px(26), px(22));
            message = text(title, 18, Panel.TEXT);
            message.setSingleLine(false);
            scroll = new ScrollView(activity);
            scroll.setFocusable(false);
            scroll.addView(message);
            box.addView(scroll, new LinearLayout.LayoutParams(px(500), LayoutParams.WRAP_CONTENT, 1));
            buttons = new LinearLayout(activity);
            buttons.setPadding(0, px(18), 0, 0);
            box.addView(buttons);
            LayoutParams place = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            place.setMargins(0, px(TOP), 0, px(16));
            addView(box, place);
        }

        Sheet asLog() {
            log = true;
            message.setTypeface(Typeface.MONOSPACE);
            message.setTextSize(11);
            scroll.getLayoutParams().width = px(700);
            scroll.post(() -> scroll.fullScroll(FOCUS_DOWN));
            return this;
        }

        Sheet withBar() {
            bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Panel.YELLOW));
            bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Panel.YELLOW));
            box.addView(bar, 1, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(26)));
            return this;
        }

        Sheet withField(String value, int type) {
            field = new EditText(activity);
            field.setInputType(type);
            field.setText(value);
            field.setSelection(field.length());
            field.setTextColor(Panel.TEXT);
            field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            field.setId(View.generateViewId());
            box.addView(field, 1, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(52)));
            return this;
        }

        Sheet keepOpen() {
            closable = false;
            return this;
        }

        Sheet button(int label, Runnable run) {
            TextView view = text(string(label), 16, Panel.INK);
            view.setTypeface(Typeface.DEFAULT_BOLD);
            view.setGravity(Gravity.CENTER);
            view.setPadding(px(16), 0, px(16), 0);
            view.setMinWidth(px(120));
            view.setId(View.generateViewId());
            view.setBackground(Panel.states(Panel.lit(dp), true));
            pressable(view, () -> {
                if (closable) close();
                if (run != null) run.run();
            });
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(48));
            if (buttons.getChildCount() > 0) place.leftMargin = px(12);
            buttons.addView(view, place);
            return this;
        }

        void show() {
            if (sheet != null) sheet.close();
            View cursor = page.findFocus();
            before = cursor == null ? null : cursor.getTag();
            sheet = this;
            int count = buttons.getChildCount(), up = field == null ? 0 : field.getId();
            for (int i = 0; i < count; i++) {
                View view = buttons.getChildAt(i);
                sideways(view, buttons.getChildAt(Math.max(0, i - 1)).getId(), buttons.getChildAt(Math.min(count - 1, i + 1)).getId());
                view.setNextFocusUpId(up == 0 ? view.getId() : up);
                view.setNextFocusDownId(view.getId());
            }
            if (field != null) field.setNextFocusDownId(buttons.getChildAt(0).getId());
            LauncherMenu.this.addView(this, fill());
            buttons.getChildAt(0).requestFocus();
            behind(FOCUS_BLOCK_DESCENDANTS);  // the cursor stays in the window
        }

        void close() {
            if (closed) return;
            closed = true;
            behind(FOCUS_BEFORE_DESCENDANTS);
            sheet = null;
            View again = before == null ? null : page.findViewWithTag(before);
            if (again == null || !again.requestFocus()) enter();
            LauncherMenu.this.removeView(this);
        }
    }

    // ---- controller ----
    boolean handleKey(KeyEvent event) {
        if (!started) return false;
        int code = event.getKeyCode();
        boolean press = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B;
        if (sheet != null) {
            if (back) {
                if (event.getAction() == KeyEvent.ACTION_UP && sheet.closable) sheet.close();
                else if (event.getAction() == KeyEvent.ACTION_UP) activity.moveTaskToBack(true);  // the copy goes on without the app
                return true;
            }
            if (sheet.log && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) sheet.scroll.smoothScrollBy(0, px(code == KeyEvent.KEYCODE_DPAD_UP ? -90 : 90));
                return true;
            }
            return code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_START) {
            if (event.getAction() == KeyEvent.ACTION_UP) play();
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {
            if (press) open(Math.floorMod(tab + (code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1), tabs.size()));
            return true;
        }
        if (!back || cancelEdit != null || tab == HOME) return false;  // an open setting closes first
        if (press) open(HOME);
        return true;
    }

    /** The cursor goes to Play or to the first setting. */
    private void enter() { page.restoreDefaultFocus(); }

    // ---- pieces ----
    private void pressable(View view, Runnable run) {
        view.setFocusable(true);
        view.setOnClickListener(v -> run.run());
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80);
            else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(250);
            }
            return false;
        });
    }

    private TextView text(String words, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(words);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setSingleLine(true);
        return view;
    }

    private String string(int id, Object... parts) { return getResources().getString(id, parts); }
    private static LayoutParams fill() { return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT); }
    private int px(int value) { return Math.round(value * dp); }
}
