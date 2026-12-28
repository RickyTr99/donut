package io.github.yestermester.simpsons;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.BitmapFactory;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Moves and resizes the touch controls, over a picture of the game on the TV set. The controls are drawn by the view
 * the game uses. Nothing is stored before Save, so switching schemes never loses a change. Controller: L1 and R1 choose
 * a control, A on the screen or on a setting takes it, the D-pad changes it, A keeps the change and B undoes it.
 */
public final class TouchEditorActivity extends Activity {
    private static final int GAP = 6;
    private static final double SIZE_MIN = .55, SIZE_MAX = 1.8, OPACITY_MIN = .1, OPACITY_MAX = 1, STEP = .05;

    private final String[] schemes = {"simple", "gamepad", TouchLayoutStore.OFF};
    private final int[] schemeNames = {R.string.touch_simple, R.string.touch_gamepad, R.string.pad_only};
    private final List<Runnable> repaints = new ArrayList<>();
    private JSONObject layouts = new JSONObject();  // each scheme's {control: {x, y, size, opacity, hidden}}
    private JSONArray definitions = new JSONArray();
    private String scheme, selected = "", stored;
    private float dp;
    private float[] insets = new float[4];
    private FrameLayout root, screen;
    private LinearLayout content;
    private TouchControlsView preview;
    private TextView hint;
    private View question, before;  // over everything while it waits for an answer; where the cursor was
    private Runnable finishEdit;  // while the controller holds a setting or a control
    private String beforeEdit, selectedBefore;
    private android.window.OnBackInvokedCallback back;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        hideSystemBars();
        try {
            for (String id : schemes) {
                if (id.equals(TouchLayoutStore.OFF)) continue;
                JSONObject controls = TouchLayoutStore.load(this, id).optJSONObject("controls");
                layouts.put(id, controls == null ? new JSONObject() : controls);
            }
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        scheme = TouchLayoutStore.activeScheme(this);
        stored = snapshot();
        root = new FrameLayout(this);
        root.setBackground(night() ? new LayerDrawable(new Drawable[] {new ColorDrawable(Panel.WALL), new ColorDrawable(0x520a0a2a)})
                : new ColorDrawable(Panel.WALL));
        root.setOnApplyWindowInsetsListener((view, all) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = all.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                // What the game keeps free around its controls, see TouchControlsView.
                Insets game = all.getInsets(WindowInsets.Type.displayCutout() | WindowInsets.Type.systemGestures());
                insets = new float[] {game.left, game.top, game.right, game.bottom};
                fitInsets();
            }
            return all;
        });
        content = new LinearLayout(this);
        content.setPadding(px(6), px(8), px(12), px(8));
        content.addView(stage(), new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        content.addView(settings(), new LinearLayout.LayoutParams(px(262), LayoutParams.MATCH_PARENT));
        root.addView(content, fill());
        setContentView(root);
        showScheme();
        screen.requestFocus();
        if (Build.VERSION.SDK_INT >= 33) {
            back = this::back;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        }
    }

    // ---- the TV set ----
    private View stage() {
        int width = getIntent().getIntExtra("preview_width", 0), height = getIntent().getIntExtra("preview_height", 0);
        android.util.DisplayMetrics display = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(display);
        final float ratio = width > 0 && height > 0 ? (float) width / height
                : (float) Math.max(display.widthPixels, display.heightPixels) / Math.min(display.widthPixels, display.heightPixels);
        int border = px(Panel.Television.MARGIN + Panel.Television.BORDER);
        FrameLayout television = new FrameLayout(this) {
            @Override protected void onMeasure(int w, int h) {  // the screen keeps the game's shape
                int across = MeasureSpec.getSize(w) - 2 * border, down = MeasureSpec.getSize(h) - 2 * border;
                if (across > down * ratio) across = Math.round(down * ratio); else down = Math.round(across / ratio);
                super.onMeasure(MeasureSpec.makeMeasureSpec(across + 2 * border, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(down + 2 * border, MeasureSpec.EXACTLY));
            }
        };
        television.setBackground(new Panel.Television(dp, px(Panel.Television.MARGIN)));
        if (night()) {
            View shade = new View(this);
            shade.setBackgroundColor(0x520a0a2a);
            television.addView(shade, fill());
        }
        final float corner = 16;
        screen = new FrameLayout(this);
        screen.setBackground(new Panel.Screen(dp, false, corner));
        screen.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner * dp);
            }
        });
        screen.setClipToOutline(true);
        LauncherArt art = new LauncherArt(this, null, new File(getFilesDir(), "art"));
        File picture = art.picture(art.pictures().optString(0));
        art.shutdown();
        if (picture != null) {
            ImageView scene = new ImageView(this);
            scene.setScaleType(ImageView.ScaleType.CENTER_CROP);
            scene.setImageBitmap(BitmapFactory.decodeFile(picture.getPath()));
            screen.addView(scene, fill());
        }
        preview = new TouchControlsView(this, true);
        preview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol) fitInsets(); });
        screen.addView(preview, fill());
        View glass = new View(this);
        glass.setBackground(new Panel.Screen(dp, true, corner));
        screen.addView(glass, fill());
        View ring = new View(this);
        screen.addView(ring, fill());
        screen.setFocusable(true);
        screen.setDefaultFocusHighlightEnabled(false);  // the ring is enough
        screen.setContentDescription(string(R.string.edit_layout));
        screen.setOnFocusChangeListener((v, focused) -> {
            if (!focused && finishEdit != null) finishEdit.run();
            ring.setBackground(focused ? Panel.hollow(dp, corner).focused() : null);
        });
        screen.setOnClickListener(v -> {
            if (scheme.equals(TouchLayoutStore.OFF)) return;
            if (finishEdit != null) finishEdit.run();
            else hold(() -> preview.setHeld(false));
            preview.setHeld(finishEdit != null);
        });
        screen.setOnKeyListener((v, code, event) -> {
            int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
            if (finishEdit == null || dx == 0 && dy == 0) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                float step = (event.getRepeatCount() < 6 ? 1 : 3) * dp;
                float[] at = preview.centre(selected);
                if (at != null) move(at[0] + dx * step, at[1] + dy * step);
            }
            return true;
        });
        screen.setOnTouchListener(new Drag());
        FrameLayout.LayoutParams place = fill();
        place.setMargins(border, border, border, border);
        television.addView(screen, place);

        LinearLayout stage = new LinearLayout(this);
        stage.setOrientation(LinearLayout.VERTICAL);
        stage.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout room = new FrameLayout(this);
        room.addView(television, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        stage.addView(room, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        hint = text("", 13, Panel.TEXT);
        hint.setGravity(Gravity.CENTER);
        hint.setSingleLine(false);
        hint.setMinLines(2);
        hint.setPadding(px(14), 0, px(14), px(6));
        stage.addView(hint);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.addView(button(R.string.save, Panel.lit(dp), Panel.INK, this::save), buttonPlace(0));
        buttons.addView(button(R.string.cancel, Panel.card(dp), Panel.TEXT, this::leave), buttonPlace(10));
        buttons.addView(withControls(button(R.string.reset_all, Panel.card(dp), Panel.TEXT, () -> ask(string(R.string.reset_all_question),
                R.string.reset, () -> change(() -> layouts.put(scheme, new JSONObject())), 0, null, R.string.cancel))), buttonPlace(10));
        stage.addView(buttons);
        return stage;
    }

    /** The insets are the whole display's: the preview is smaller. */
    private void fitInsets() {
        if (preview == null || root.getWidth() == 0) return;
        float scale = (float) preview.getWidth() / root.getWidth();
        preview.setInsets(insets[0] * scale, insets[1] * scale, insets[2] * scale, insets[3] * scale);
    }

    private final class Drag implements View.OnTouchListener {
        private String dragged;
        private float offsetX, offsetY;

        @Override public boolean onTouch(View view, MotionEvent event) {
            float x = event.getX(), y = event.getY();  // the screen and the preview share their corner
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (finishEdit != null) finishEdit.run();
                    dragged = null;
                    if (scheme.equals(TouchLayoutStore.OFF)) return true;
                    String control = preview.at(x, y, 22 * dp);
                    if (control == null) return true;
                    select(control);
                    float[] at = preview.centre(control);
                    if (at == null || !preview.onControl(control, x, y, 22 * dp)) return true;  // a zone is only chosen
                    dragged = control;
                    offsetX = at[0] - x;
                    offsetY = at[1] - y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (dragged != null && dragged.equals(selected)) move(x + offsetX, y + offsetY);
                    return true;
                default:
                    dragged = null;
                    return true;
            }
        }
    }

    // ---- the settings ----
    private View settings() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(string(R.string.touch_title), 22, Panel.YELLOW);
        title.setTypeface(Typeface.createFromAsset(getAssets(), "launcher/fonts/LuckiestGuy-Regular.ttf"));
        title.setShadowLayer(1, 0, 2 * dp, Panel.INK);
        title.setPadding(px(4), px(4), 0, 0);
        column.addView(title);
        BooleanSupplier on = () -> !scheme.equals(TouchLayoutStore.OFF), drawn = () -> on.getAsBoolean() && kind() != TouchControlsView.LOOK_AREA;
        column.addView(line(R.string.touch_scheme, () -> string(schemeNames[schemeIndex()]), () -> true, delta -> {
            scheme = schemes[Math.floorMod(schemeIndex() + delta, schemes.length)];
            showScheme();
        }, null, null), place());
        column.addView(line(R.string.touch_control, () -> {
            JSONObject control = definition();
            return control == null ? "" : TouchControlsView.name(this, control.optString("label"));
        }, on, this::step, null, null), place());
        SharedPreferences preferences = getSharedPreferences("settings", MODE_PRIVATE);
        double common = Math.max(.2, Math.min(.85, preferences.getFloat("touch_opacity", .5f)));
        column.addView(range(R.string.touch_size, "size", 1, SIZE_MIN, SIZE_MAX, drawn), place());
        column.addView(range(R.string.touch_opacity, "opacity", common, OPACITY_MIN, OPACITY_MAX, drawn), place());
        column.addView(line(R.string.touch_visible, () -> string(hidden() ? R.string.off : R.string.on), on,
                delta -> put("hidden", !hidden()), null, null), place());
        column.addView(withControls(button(R.string.reset_control, Panel.card(dp), Panel.TEXT, () -> change(() -> controls().remove(selected)))), new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(44)));
        return column;
    }

    private View range(int label, String key, double fallback, double min, double max, BooleanSupplier active) {
        DoubleSupplier now = () -> value().optDouble(key, fallback);
        DoubleConsumer set = value -> put(key, Math.round(Math.max(min, Math.min(max, value)) * 100) / 100.0);
        SeekBar bar = new SeekBar(this);
        bar.setMax((int) Math.round((max - min) / STEP));
        bar.setFocusable(false);  // the line holds the focus
        bar.setProgressTintList(ColorStateList.valueOf(Panel.YELLOW));
        bar.setThumbTintList(ColorStateList.valueOf(Panel.YELLOW));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Panel.INK));
        bar.setContentDescription(string(label));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                if (fromUser) set.accept(min + progress * STEP);
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        return line(label, () -> Math.round(now.getAsDouble() * 100) + "%", active,
                delta -> set.accept(now.getAsDouble() + delta * STEP), bar,
                () -> bar.setProgress((int) Math.round((now.getAsDouble() - min) / STEP)));
    }

    /** One setting: its name over its value between two arrows, or over a slider. */
    private View line(int label, Supplier<String> value, BooleanSupplier active, IntConsumer step, SeekBar bar, Runnable paintBar) {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.VERTICAL);
        line.setPadding(px(12), px(4), px(12), px(2));
        LinearLayout top = new LinearLayout(this), choice = bar == null ? new LinearLayout(this) : top;
        TextView name = text(string(label), 14, Panel.TEXT), shown = text("", 16, Panel.YELLOW);
        shown.setTypeface(Typeface.DEFAULT_BOLD);
        shown.setGravity(bar == null ? Gravity.CENTER : Gravity.END);
        top.addView(name, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        line.addView(top);
        Glyph[] arrows = new Glyph[bar == null ? 2 : 0];
        if (bar == null) {
            for (int i = 0; i < 2; i++) {
                final int delta = i == 0 ? -1 : 1;
                arrows[i] = new Glyph(this, i == 0 ? "back" : "next", Panel.TEXT);
                arrows[i].setFocusable(false);
                arrows[i].setOnClickListener(v -> { if (active.getAsBoolean()) step.accept(delta); });
            }
            choice.setGravity(Gravity.CENTER_VERTICAL);
            choice.addView(arrows[0], px(44), LayoutParams.MATCH_PARENT);
            choice.addView(shown, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            choice.addView(arrows[1], px(44), LayoutParams.MATCH_PARENT);
            line.addView(choice, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        } else {
            top.addView(shown);
            line.addView(bar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        }
        boolean[] held = {false};
        Runnable paint = () -> {
            line.setBackground(held[0] ? Panel.lit(dp).focused() : Panel.states(Panel.row(dp), true));
            name.setTextColor(held[0] ? Panel.INK : Panel.TEXT);
            shown.setTextColor(held[0] ? Panel.INK : Panel.YELLOW);
            for (Glyph arrow : arrows) { arrow.on = held[0]; arrow.invalidate(); }
            shown.setText(value.get());
            if (bar != null) {
                bar.setThumbTintList(ColorStateList.valueOf(held[0] ? Panel.INK : Panel.YELLOW));
                bar.setProgressTintList(ColorStateList.valueOf(held[0] ? Panel.KNOB : Panel.YELLOW));
                bar.setEnabled(active.getAsBoolean());
                paintBar.run();
            }
            line.setAlpha(active.getAsBoolean() ? 1f : .45f);
            line.setContentDescription(string(label) + ": " + value.get());
        };
        repaints.add(paint);
        line.setFocusable(true);
        line.setOnClickListener(v -> {
            if (!active.getAsBoolean()) return;
            if (finishEdit != null) finishEdit.run();
            else if (!v.isInTouchMode()) {
                held[0] = true;
                hold(() -> { held[0] = false; paint.run(); });
                paint.run();
            } else if (bar == null) step.accept(1);
        });
        line.setOnFocusChangeListener((v, focused) -> { if (!focused && held[0]) finishEdit.run(); });
        line.setOnKeyListener((v, code, event) -> {
            if (!held[0]) return false;
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) step.accept(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
            return true;
        });
        return line;
    }

    private LinearLayout.LayoutParams place() {
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(58));
        place.bottomMargin = px(GAP);
        return place;
    }

    // ---- what is edited ----
    private interface Change { void run() throws JSONException; }

    private void change(Change change) {
        try { change.run(); }
        catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        repaint();
    }

    private int schemeIndex() { return Math.max(0, Arrays.asList(schemes).indexOf(scheme)); }
    /** Without touch controls the preview still shows some, faded. */
    private String shownScheme() { return scheme.equals(TouchLayoutStore.OFF) ? schemes[0] : scheme; }
    private JSONObject controls() { return layouts.optJSONObject(shownScheme()); }
    private JSONObject value() {
        JSONObject value = controls().optJSONObject(selected);
        return value == null ? new JSONObject() : value;
    }
    private JSONObject definition() {
        for (int i = 0; i < definitions.length(); i++) {
            if (definitions.optJSONObject(i).optString("id").equals(selected)) return definitions.optJSONObject(i);
        }
        return null;
    }
    private int kind() { return definition() == null ? 0 : definition().optInt("kind"); }
    private boolean hidden() { return definition() != null && value().optBoolean("hidden", definition().optBoolean("hidden")); }

    private void put(Object... pairs) {
        change(() -> {
            JSONObject value = value();
            for (int i = 0; i < pairs.length; i += 2) value.put((String) pairs[i], pairs[i + 1]);
            controls().put(selected, value);
        });
    }

    private void move(float x, float y) {
        float[] place = preview.placeFor(selected, x, y);
        if (place != null) put("x", (double) place[0], "y", (double) place[1]);
    }

    private void select(String id) {
        selected = id;
        repaint();
    }

    private void step(int delta) {
        for (int i = 0; i < definitions.length(); i++) {
            if (!definitions.optJSONObject(i).optString("id").equals(selected)) continue;
            select(definitions.optJSONObject(Math.floorMod(i + delta, definitions.length())).optString("id"));
            return;
        }
    }

    private void showScheme() {
        try { definitions = TouchLayoutStore.scheme(this, shownScheme()).getJSONArray("controls"); }
        catch (Exception error) { throw new IllegalStateException(error); }  // the APK's own file
        if (definition() == null) selected = definitions.optJSONObject(0).optString("id");
        repaint();
    }

    private void repaint() {
        boolean off = scheme.equals(TouchLayoutStore.OFF);
        preview.edit(shownScheme(), definitions, controls(), off ? "" : selected);
        preview.setAlpha(off ? .25f : 1);
        for (Runnable repaint : repaints) repaint.run();
        paintHint();
    }

    private void paintHint() {
        hint.setText(finishEdit != null ? R.string.touch_hint_held : scheme.equals(TouchLayoutStore.OFF) ? R.string.touch_hint_off
                : kind() == TouchControlsView.LOOK_AREA ? R.string.touch_hint_look
                : kind() == TouchControlsView.MOVE_AREA ? R.string.touch_hint_move : R.string.touch_hint);
    }

    /** Everything that Save would store; also the way back when a change is undone. */
    private String snapshot() {
        try { return new JSONObject().put("scheme", scheme).put("layouts", layouts).toString(); }
        catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    private void hold(Runnable release) {
        beforeEdit = snapshot();
        selectedBefore = selected;
        finishEdit = () -> { finishEdit = null; release.run(); paintHint(); };
        paintHint();
    }

    private void undoEdit() {
        String before = beforeEdit;
        finishEdit.run();
        try {
            JSONObject old = new JSONObject(before);
            layouts = old.getJSONObject("layouts");
            scheme = old.getString("scheme");
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        selected = selectedBefore;
        showScheme();
    }

    // ---- leaving ----
    private void save() {
        try {
            for (String id : schemes) {
                if (layouts.has(id)) TouchLayoutStore.save(this, id, new JSONObject().put("controls", layouts.getJSONObject(id)).toString());
            }
            TouchLayoutStore.setActiveScheme(this, scheme);
            finish();
        } catch (Exception error) {
            ask(string(R.string.touch_not_saved, error.getMessage()), R.string.ok, null, 0, null, 0);
        }
    }

    private void leave() {
        if (snapshot().equals(stored)) finish();
        else ask(string(R.string.touch_unsaved), R.string.save, this::save, R.string.discard, this::finish, R.string.keep_editing);
    }

    private void back() {
        if (question != null) closeQuestion();
        else if (finishEdit != null) undoEdit();
        else leave();
    }

    private void ask(String words, int yes, Runnable run, int other, Runnable otherRun, int no) {
        before = getCurrentFocus();
        LinearLayout box = new LinearLayout(this), buttons = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Panel.window(dp));
        box.setPadding(px(26), px(22), px(26), px(22));
        TextView message = text(words, 18, Panel.TEXT);
        message.setSingleLine(false);
        message.setMaxWidth(px(500));
        box.addView(message);
        buttons.setPadding(0, px(18), 0, 0);
        box.addView(buttons);
        int[] labels = {yes, other, no};
        Runnable[] actions = {run, otherRun, null};
        for (int i = 0; i < 3; i++) {
            Runnable action = actions[i];
            if (labels[i] != 0) buttons.addView(button(labels[i], Panel.lit(dp), Panel.INK, () -> {
                closeQuestion();
                if (action != null) action.run();
            }), buttonPlace(buttons.getChildCount() == 0 ? 0 : 12));
        }
        FrameLayout cover = new FrameLayout(this);
        cover.setBackgroundColor(0xb00a0a2a);
        cover.setClickable(true);  // nothing behind it takes the finger
        cover.setFocusable(false);
        cover.addView(box, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(cover, fill());
        question = cover;
        buttons.getChildAt(0).requestFocus();
        content.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);  // the cursor stays in the window
    }

    private void closeQuestion() {
        content.setDescendantFocusability(LinearLayout.FOCUS_BEFORE_DESCENDANTS);
        View cover = question;
        question = null;
        if (before == null || !before.requestFocus()) screen.requestFocus();
        root.removeView(cover);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) back();
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && question == null && !scheme.equals(TouchLayoutStore.OFF)) {
                if (finishEdit != null) finishEdit.run();
                step(code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // ---- pieces ----
    private View button(int label, Panel plate, int color, Runnable run) {
        TextView view = text(string(label), 16, color);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(px(16), 0, px(16), 0);
        view.setMinWidth(px(110));
        view.setBackground(Panel.states(plate, true));
        view.setFocusable(true);
        view.setOnClickListener(v -> run.run());
        return view;
    }

    /** A button that can only be used while the scheme has touch controls. */
    private View withControls(View button) {
        repaints.add(() -> {
            button.setEnabled(!scheme.equals(TouchLayoutStore.OFF));
            button.setAlpha(button.isEnabled() ? 1f : .45f);
        });
        return button;
    }

    private LinearLayout.LayoutParams buttonPlace(int left) {
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(46));
        place.leftMargin = px(left);
        return place;
    }

    private TextView text(String words, int size, int color) {
        TextView view = new TextView(this);
        view.setText(words);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setSingleLine(true);
        return view;
    }

    private boolean night() {
        String theme = getSharedPreferences("settings", Context.MODE_PRIVATE).getString("ui_theme", "system");
        return theme.equals("dark") || theme.equals("system")
                && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT < 30) return;
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController controller = getWindow().getDecorView().getWindowInsetsController();
        if (controller == null) return;
        controller.hide(WindowInsets.Type.systemBars());
        controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    private String string(int id, Object... parts) { return getResources().getString(id, parts); }
    private static FrameLayout.LayoutParams fill() { return new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT); }
    private int px(int value) { return Math.round(value * dp); }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) hideSystemBars();
    }
    // Android 13 and newer use the dispatcher registered above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }
    @Override protected void onDestroy() {
        if (back != null && Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
        super.onDestroy();
    }
}
