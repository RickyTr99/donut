package io.github.yestermester.simpsons;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * The quick menu: a sheet that slides in from the right over the paused game, with brightness, volume, the frame limit
 * and the way out. Touch presses the rows directly; a controller moves a selection (up and down, left and right change
 * a value, A, B back), and the left stick also moves the brightness and the right stick the volume.
 */
final class QuickMenu extends FrameLayout {
    interface Host {
        /** Frame limits that can be chosen while playing; the first is the launcher's setting. */
        int[] frameLimits();
        int frameLimit();
        void setFrameLimit(int fps);
        /** The rate the game really gets from the launcher and the limit together; 0 = unlimited. */
        int effectiveFrameRate();
        void menuOpened();
        void menuClosed();
        void editLayout();
        void quitGame();
    }

    private static final int SOLO = 0xf0263a8c, CHIP = 0xff22357f, SCRIM = 0x99000000;
    private static final int TEXT = Panel.TEXT, QUIET = Panel.QUIET, YELLOW = Panel.YELLOW;
    private static final int PAGE_MAIN = 0, PAGE_CONFIRM_QUIT = 1;
    private static final int OPEN_MS = 220, CLOSE_MS = 150, SOLO_LINGER_MS = 700;
    private static final int LEVEL_STEP = 5;  // percent per D-pad press
    private static final float STICK_DEADZONE = 0.2f, STICK_PERCENT_PER_SECOND = 40f;

    /** One line of a page: an action, a quick slider or the frame limit. */
    private static final class Row {
        LinearLayout view;
        Runnable run;
        boolean limit;
        TextView value;
        Level level;
        LevelBar bar;
        Glyph button;
        float position;  // percent; a float, so a slight stick tilt still adds up
        float stick;
    }

    /** What a quick slider moves. Its button switches a state: automatic brightness, mute. */
    private interface Level {
        int min();
        int get();
        void set(int percent);
        boolean isOn();
        void toggle();
    }

    private final Host host;
    private final float dp;
    private final Typeface medium, bold;
    private final long startedAt = SystemClock.elapsedRealtime();
    private final View scrim;
    private final LinearLayout sheet, levels, rowsBox, footer;
    private final Panel sheetBackground;
    private final ScrollView scroll;
    private final ImageView cover;
    private final TextView title, subtitle, hint;
    private final List<Row> rows = new ArrayList<>();
    private int page = PAGE_MAIN, selected = -1, mainSelected, stickStep;
    private boolean open, ticking;
    private long lastTick;
    private Row solo;  // the slider left alone on screen while it moves
    private final Runnable soloEnd = () -> setSolo(null);
    private final AudioManager audio;
    private int volumeBeforeMute;
    private float chosenBrightness = -1f;  // 0.01-1 until the game closes, negative while the system decides
    /** Android's own slider wins: a window's brightness would silently override it. */
    private final ContentObserver systemBrightness = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { applyBrightness(-1f); }
    };

    QuickMenu(Context context, Host host) {
        super(context);
        this.host = host;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);  // the menu moves its own selection
        dp = getResources().getDisplayMetrics().density;
        medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        bold = Typeface.create("sans-serif", Typeface.BOLD);
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        context.deleteSharedPreferences("quick_menu");  // older versions kept the brightness there
        setVisibility(GONE);

        scrim = new View(context);
        scrim.setBackgroundColor(SCRIM);
        scrim.setOnClickListener(v -> close());
        addView(scrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheetBackground = Panel.window(dp);
        sheet.setBackground(sheetBackground);
        sheet.setElevation(16 * dp);
        sheet.setPadding(px(12), px(12), px(12), px(10));
        sheet.setClickable(true);  // touches between the rows must not reach the scrim
        addView(sheet, new LayoutParams(px(330), LayoutParams.MATCH_PARENT, Gravity.END));

        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(px(4), 0, px(4), px(10));
        cover = new ImageView(context);
        cover.setImageDrawable(context.getApplicationInfo().loadIcon(context.getPackageManager()));
        head.addView(cover, new LinearLayout.LayoutParams(px(44), px(44)));
        LinearLayout names = new LinearLayout(context);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(px(12), 0, 0, 0);
        title = label("", 22, bold, TEXT);
        subtitle = label("", 14, medium, QUIET);
        names.addView(title);
        names.addView(subtitle);
        head.addView(names, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        sheet.addView(head);

        levels = new LinearLayout(context);
        levels.setOrientation(LinearLayout.VERTICAL);
        levels.setPadding(0, 0, 0, px(4));
        sheet.addView(levels);

        rowsBox = new LinearLayout(context);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(context);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(px(20));
        scroll.addView(rowsBox);
        sheet.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.VERTICAL);
        sheet.addView(footer);
        hint = label("", 13, medium, QUIET);
        hint.setPadding(px(8), px(4), px(8), 0);
        hint.setMaxLines(3);
        sheet.addView(hint);
    }

    private String string(int id) { return getResources().getString(id); }

    private int px(float value) {
        return Math.round(value * dp);
    }

    private TextView label(String text, float size, Typeface face, int color) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        view.setTypeface(face);
        view.setTextColor(color);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setSingleLine(true);
        return view;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        // Posted: a layout request made during layout is dropped.
        post(() -> {
            sheet.getLayoutParams().width = Math.min(px(330) + sheet.getPaddingRight(), Math.round(w * 0.6f));
            sheet.requestLayout();
        });
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        int right = Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null
                ? insets.getDisplayCutout().getSafeInsetRight() : 0;
        sheet.setPadding(px(12), px(12), px(12) + right, px(10));
        return super.onApplyWindowInsets(insets);
    }

    // ---- pages ----
    private void show(int newPage) {
        page = newPage;
        setSolo(null);
        rows.clear();
        levels.removeAllViews();
        rowsBox.removeAllViews();
        footer.removeAllViews();
        boolean main = page == PAGE_MAIN;
        title.setText(R.string.game_title);
        subtitle.setText(session());
        level("sun", string(R.string.brightness), "L", brightness);
        level("volume", string(R.string.volume), "R", volume);
        action(rowsBox, "play", string(R.string.resume), false, this::close);
        frameLimit();
        action(rowsBox, "layout", string(R.string.edit_touch), false, () -> { close(); host.editLayout(); });
        // The question takes the place of the button that asked it; the rest of the sheet must not move.
        if (main) {
            action(footer, "home", string(R.string.quit_game), false, () -> show(PAGE_CONFIRM_QUIT));
        } else {
            action(footer, "play", string(R.string.keep_playing), false, this::close);
            action(footer, "power", string(R.string.quit), false, () -> { close(); host.quitGame(); });
        }
        if (selected >= 0) select(main ? Math.min(mainSelected, rows.size() - 1) : rows.size() - 2);
        else updateHint();
    }

    private String session() {
        long minutes = (SystemClock.elapsedRealtime() - startedAt) / 60000;
        String played = minutes < 60 ? minutes + " min" : minutes / 60 + " h " + minutes % 60 + " min";
        String line = DateFormat.getTimeFormat(getContext()).format(new Date()) + "  \u00b7  " + played;
        Intent battery = getContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int full = battery == null ? 0 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
        return level < 0 || full <= 0 ? line : line + "  \u00b7  " + level * 100 / full + "%";
    }

    private Row row(LinearLayout parent, String text) {
        Row row = new Row();
        LinearLayout view = new LinearLayout(getContext());
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(px(10), 0, px(10), 0);
        row.view = view;
        TextView name = label(text, 18, medium, TEXT);
        name.setPadding(px(4), 0, px(6), 0);
        view.addView(name, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(44));
        params.bottomMargin = px(5);
        parent.addView(view, params);
        rows.add(row);
        paint(row, false, false);
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                select(-1);
                paint(row, true, false);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                paint(row, false, false);
            }
            return false;
        });
        return row;
    }

    private void action(LinearLayout parent, String icon, String text, boolean chevron, Runnable run) {
        Row row = row(parent, text);
        boolean leave = icon.equals("power") || icon.equals("home");
        Glyph glyph = new Glyph(getContext(), icon, leave ? Panel.LEAVE : TEXT);
        glyph.setBackground(rounded(CHIP, 9, 0));
        row.view.addView(glyph, 0, new LinearLayout.LayoutParams(px(32), px(32)));
        ((LinearLayout.LayoutParams) row.view.getChildAt(1).getLayoutParams()).leftMargin = px(8);
        if (chevron) {
            row.view.addView(new Glyph(getContext(), "next", QUIET), new LinearLayout.LayoutParams(px(22), px(22)));
        }
        row.run = run;
        row.view.setOnClickListener(v -> run.run());
    }

    private void frameLimit() {
        Row row = row(rowsBox, string(R.string.frame_rate));
        row.limit = true;
        for (int step = -1; step <= 1; step++) {
            if (step == 0) {
                row.value = label("", 16, bold, TEXT);
                row.value.setGravity(Gravity.CENTER);
                row.view.addView(row.value, new LinearLayout.LayoutParams(px(64), LayoutParams.WRAP_CONTENT));
                continue;
            }
            final int delta = step;
            Glyph arrow = new Glyph(getContext(), step < 0 ? "back" : "next", YELLOW);
            arrow.setContentDescription(string(R.string.frame_rate) + ": " + string(step < 0 ? R.string.previous : R.string.next));
            arrow.setOnClickListener(v -> { select(-1); change(row, delta); });
            row.view.addView(arrow, new LinearLayout.LayoutParams(px(40), LayoutParams.MATCH_PARENT));
        }
        refresh(row);
    }

    // ---- quick sliders ----
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getContext().getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, systemBrightness);
    }

    @Override protected void onDetachedFromWindow() {
        getContext().getContentResolver().unregisterContentObserver(systemBrightness);
        super.onDetachedFromWindow();
    }

    /** Only this window's brightness changes; the system's comes back on leaving the game. */
    private void applyBrightness(float value) {
        chosenBrightness = value;
        WindowManager.LayoutParams params = ((Activity) getContext()).getWindow().getAttributes();
        params.screenBrightness = value < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : value;
        ((Activity) getContext()).getWindow().setAttributes(params);
    }

    private final Level brightness = new Level() {
        @Override public int min() { return 1; }

        @Override public int get() {
            float shown = chosenBrightness;
            if (shown < 0) {
                shown = Settings.System.getInt(getContext().getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
            }
            return Math.max(1, Math.min(100, Math.round(shown * 100)));
        }

        @Override public void set(int percent) {
            applyBrightness(percent / 100f);
        }

        @Override public boolean isOn() { return chosenBrightness < 0; }

        @Override public void toggle() {
            if (isOn()) {
                set(get());
            } else {
                applyBrightness(-1f);
            }
        }
    };

    private final Level volume = new Level() {
        private int max() { return Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)); }

        private int current() { return audio.getStreamVolume(AudioManager.STREAM_MUSIC); }

        private void setIndex(int index) {
            if (index == current()) return;
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0);
            } catch (SecurityException ignored) {
                // Do Not Disturb may refuse the change
            }
        }

        @Override public int min() { return 0; }

        @Override public int get() { return Math.round(current() * 100f / max()); }

        @Override public void set(int percent) { setIndex(Math.round(percent * max() / 100f)); }

        @Override public boolean isOn() { return current() == 0; }

        @Override public void toggle() {
            if (isOn()) {
                setIndex(volumeBeforeMute > 0 ? volumeBeforeMute : Math.max(1, max() / 2));
            } else {
                volumeBeforeMute = current();
                setIndex(0);
            }
        }
    };

    private void level(String icon, String text, String stick, Level level) {
        Row row = new Row();
        LinearLayout view = new LinearLayout(getContext());
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(px(4), 0, px(10), 0);
        row.view = view;
        row.level = level;
        row.button = new Glyph(getContext(), icon, TEXT);
        row.button.setContentDescription(text + ": " + string(level == brightness ? R.string.automatic : R.string.mute));
        row.button.setOnClickListener(v -> { select(-1); level.toggle(); refreshLevel(row); });
        view.addView(row.button, new LinearLayout.LayoutParams(px(36), px(36)));
        row.bar = new LevelBar(getContext(), stick, bold);
        row.bar.setContentDescription(text);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
        bar.leftMargin = px(10);
        view.addView(row.bar, bar);
        row.bar.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) select(-1);
            float along = Math.max(0f, Math.min(1f, event.getX() / Math.max(1, v.getWidth())));
            if (action != MotionEvent.ACTION_CANCEL) setLevel(row, level.min() + along * (100 - level.min()));
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) postDelayed(soloEnd, SOLO_LINGER_MS);
            return true;
        });
        row.value = label("", 16, bold, TEXT);
        row.value.setGravity(Gravity.END);
        view.addView(row.value, new LinearLayout.LayoutParams(px(46), LayoutParams.WRAP_CONTENT));
        levels.addView(view, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(42)));
        rows.add(row);
        paint(row, false, false);
        refreshLevel(row);
    }

    private void setLevel(Row row, float percent) {
        row.position = Math.max(row.level.min(), Math.min(100, percent));
        row.level.set(Math.round(row.position));
        showLevel(row);
        removeCallbacks(soloEnd);
        // The brightness is judged on the game, so everything but its slider steps aside.
        if (row.level == brightness) setSolo(row);
    }

    private void refreshLevel(Row row) {
        row.position = row.level.get();
        showLevel(row);
    }

    private void showLevel(Row row) {
        boolean on = row.level.isOn();
        int percent = Math.round(row.position);
        row.bar.set((row.position - row.level.min()) / (100 - row.level.min()));
        row.value.setText(on && row.level == brightness ? string(R.string.auto) : percent + "%");
        row.button.on = on;
        row.button.setBackground(rounded(on ? YELLOW : CHIP, 18, 0));
        row.button.invalidate();
    }

    private void setSolo(Row row) {
        removeCallbacks(soloEnd);
        if (solo == row) return;
        solo = row;
        boolean alone = row != null;
        long duration = android.animation.ValueAnimator.areAnimatorsEnabled() ? 180 : 0;
        for (int i = 0; i < sheet.getChildCount(); i++) {
            View child = sheet.getChildAt(i);
            if (child != levels) child.animate().alpha(alone ? 0f : 1f).setDuration(duration).start();
        }
        for (Row each : rows) {
            if (each.level == null) continue;
            if (each != row) each.view.animate().alpha(alone ? 0f : 1f).setDuration(duration).start();
            paint(each, false, rows.indexOf(each) == selected);
        }
        sheetBackground.setAlpha(alone ? 0 : 255);
        if (open) scrim.animate().alpha(alone ? 0f : 1f).setDuration(duration).start();
    }

    private void moveLevelsWithSticks() {
        ticking = false;
        if (!open || page != PAGE_MAIN) return;
        long now = SystemClock.uptimeMillis();
        float seconds = Math.min(now - lastTick, 100) / 1000f;
        lastTick = now;
        for (Row row : rows) {
            float tilt = (Math.abs(row.stick) - STICK_DEADZONE) / (1 - STICK_DEADZONE);
            if (row.level == null || tilt <= 0) continue;
            ticking = true;
            // Squared, so a slight tilt is slow enough for single steps.
            setLevel(row, row.position + Math.signum(row.stick) * tilt * tilt * STICK_PERCENT_PER_SECOND * seconds);
        }
        if (ticking) postOnAnimation(this::moveLevelsWithSticks);
        else postDelayed(soloEnd, SOLO_LINGER_MS);
    }

    private void sticks(float left, float right) {
        boolean tilted = false;
        for (Row row : rows) {
            if (row.level == null) continue;
            row.stick = row.level == brightness ? left : right;
            tilted |= Math.abs(row.stick) > STICK_DEADZONE;
        }
        if (!tilted || ticking) return;
        if (selected < 0) select(mainSelected);
        ticking = true;
        lastTick = SystemClock.uptimeMillis();
        postOnAnimation(this::moveLevelsWithSticks);
    }

    private void change(Row row, int delta) {
        int[] limits = host.frameLimits();
        int index = 0;
        for (int i = 0; i < limits.length; i++) if (limits[i] == host.frameLimit()) index = i;
        host.setFrameLimit(limits[Math.floorMod(index + delta, limits.length)]);
        refresh(row);
    }

    private void refresh(Row row) {
        int fps = host.effectiveFrameRate();
        row.value.setText(fps == 0 ? string(R.string.unlimited) : String.valueOf(fps));
    }

    // ---- selection ----
    private GradientDrawable rounded(int color, float radius, int ring) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius * dp);
        if (ring != 0) shape.setStroke(px(2), ring);
        return shape;
    }

    private void paint(Row row, boolean pressed, boolean focused) {
        if (row.level != null) {
            row.view.setBackground(row == solo ? rounded(SOLO, 11, 0) : focused ? Panel.row(dp).focused() : null);
            row.bar.setPad(selected >= 0);
            return;
        }
        row.view.setBackground(pressed || focused ? Panel.row(dp).focused() : Panel.row(dp));
    }

    private void select(int index) {
        if (selected >= 0 && selected < rows.size()) paint(rows.get(selected), false, false);
        selected = index;
        if (page == PAGE_MAIN && index >= 0) mainSelected = index;
        if (index >= 0) {
            Row row = rows.get(index);
            paint(row, false, true);
            if (row.view.getParent() == rowsBox) {
                scroll.post(() -> {
                    int top = row.view.getTop() - px(12), bottom = row.view.getBottom() + px(12);
                    if (top < scroll.getScrollY()) scroll.smoothScrollTo(0, Math.max(0, top));
                    else if (bottom > scroll.getScrollY() + scroll.getHeight()) {
                        scroll.smoothScrollTo(0, bottom - scroll.getHeight());
                    }
                });
            }
        }
        for (Row row : rows) if (row.level != null) row.bar.setPad(index >= 0);
        updateHint();
    }

    private void updateHint() {
        if (page == PAGE_CONFIRM_QUIT) hint.setText(R.string.progress_lost);
        else hint.setText(selected >= 0 ? R.string.pad_hint : R.string.game_paused);
    }

    // ---- opening and closing ----
    boolean isOpen() {
        return open;
    }

    void open(boolean pad) {
        if (open) return;
        open = true;
        mainSelected = 2;  // Resume, below the two sliders
        stickStep = 0;
        selected = pad ? mainSelected : -1;
        show(PAGE_MAIN);
        setVisibility(VISIBLE);
        host.menuOpened();
        sheet.animate().cancel();
        scrim.animate().cancel();
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            sheet.setTranslationX(px(330));
            scrim.setAlpha(0f);
            sheet.animate().translationX(0f).setDuration(OPEN_MS)
                    .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).withEndAction(null).start();
            scrim.animate().alpha(1f).setDuration(OPEN_MS).start();
        } else {
            sheet.setTranslationX(0f);
            scrim.setAlpha(1f);
        }
    }

    void close() {
        if (!open) return;
        open = false;
        setSolo(null);
        host.menuClosed();
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            setVisibility(GONE);
            return;
        }
        scrim.animate().alpha(0f).setDuration(CLOSE_MS).start();
        sheet.animate().translationX(sheet.getWidth()).setDuration(CLOSE_MS)
                .withEndAction(() -> { if (!open) setVisibility(GONE); }).start();
    }

    void back() {
        if (page == PAGE_MAIN) close();
        else show(PAGE_MAIN);
    }

    // The closing sheet must not take touches meant for the game.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return open && super.dispatchTouchEvent(event);
    }

    // ---- controller ----
    /** The menu has the controller while it is open. Back is handled by the caller, which also opens the menu with it. */
    boolean handleKey(KeyEvent event) {
        // Releases always reach the game, so a button held while the menu opened cannot stay pressed.
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        boolean first = event.getRepeatCount() == 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP: move(0, -1); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: move(0, 1); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: move(-1, 0); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: move(1, 0); break;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (!first) break;
                if (selected < 0) select(page == PAGE_MAIN ? mainSelected : rows.size() - 2);
                else if (rows.get(selected).level != null) {
                    rows.get(selected).level.toggle();
                    refreshLevel(rows.get(selected));
                } else if (rows.get(selected).limit) change(rows.get(selected), 1);
                else rows.get(selected).run.run();
                break;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_ESCAPE:
                if (first) back();
                break;
            case KeyEvent.KEYCODE_BUTTON_START:
                if (first) close();
                break;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                // The system changes the volume; the slider follows it.
                postDelayed(() -> { for (Row row : rows) if (row.level == volume) refreshLevel(row); }, 120);
                return false;
            default: break;
        }
        return true;
    }

    /** One step per push of the left stick or hat; holding the D-pad key repeats instead. */
    boolean handleMotion(MotionEvent event) {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK)
                || event.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
        float x = event.getAxisValue(MotionEvent.AXIS_X), y = event.getAxisValue(MotionEvent.AXIS_Y);
        if (page == PAGE_MAIN) {
            // The right stick is Z on most controllers and RX on the others.
            InputDevice device = event.getDevice();
            boolean z = device == null || device.getMotionRange(MotionEvent.AXIS_Z) != null
                    && device.getMotionRange(MotionEvent.AXIS_RZ) != null;
            sticks(Math.abs(x) > Math.abs(y) ? x : 0f, event.getAxisValue(z ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RX));
            x = 0f;
        }
        x += event.getAxisValue(MotionEvent.AXIS_HAT_X);
        y += event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        float reach = Math.max(Math.abs(x), Math.abs(y));
        if (reach < 0.35f) {
            stickStep = 0;
        } else if (reach > 0.6f) {
            boolean sideways = Math.abs(x) > Math.abs(y);
            int step = sideways ? (x < 0 ? 1 : 2) : (y < 0 ? 3 : 4);
            if (step != stickStep) {
                stickStep = step;
                move(sideways ? (x < 0 ? -1 : 1) : 0, sideways ? 0 : (y < 0 ? -1 : 1));
            }
        }
        return true;
    }

    private void move(int dx, int dy) {
        if (rows.isEmpty()) return;
        Row row = selected < 0 ? null : rows.get(selected);
        if (row == null) select(page == PAGE_MAIN ? mainSelected : rows.size() - 2);
        else if (dy != 0) select(Math.floorMod(selected + dy, rows.size()));
        else if (row.level != null) {
            setLevel(row, row.position + dx * LEVEL_STEP);
            postDelayed(soloEnd, SOLO_LINGER_MS);
        } else if (row.limit && dx != 0) change(row, dx);
    }

    /** The track of a quick slider. With a controller its handle is the stick that moves it. */
    private static final class LevelBar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final String stick;
        private final float dp;
        private float fraction;
        private boolean pad;

        LevelBar(Context context, String stick, Typeface face) {
            super(context);
            this.stick = stick;
            dp = getResources().getDisplayMetrics().density;
            paint.setTypeface(face);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(12 * dp);
        }

        void set(float value) {
            fraction = Math.max(0f, Math.min(1f, value));
            invalidate();
        }

        void setPad(boolean value) {
            if (pad != value) invalidate();
            pad = value;
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), cy = getHeight() / 2f, half = 5 * dp;
            float handle = (pad ? 11 : 2) * dp, gap = handle + 4 * dp;
            float x = handle + fraction * (w - 2 * handle);
            paint.setColor(CHIP);
            box.set(Math.min(x + gap, w), cy - half, w, cy + half);
            if (box.width() > 0) c.drawRoundRect(box, half, half, paint);
            paint.setColor(YELLOW);
            box.set(0, cy - half, Math.max(x - gap, 0), cy + half);
            if (box.width() > 0) c.drawRoundRect(box, half, half, paint);
            if (!pad) {
                box.set(x - handle, cy - 13 * dp, x + handle, cy + 13 * dp);
                c.drawRoundRect(box, handle, handle, paint);
                return;
            }
            c.drawCircle(x, cy, handle, paint);
            paint.setColor(Panel.INK);
            c.drawText(stick, x, cy - (paint.ascent() + paint.descent()) / 2f, paint);
        }
    }
}
