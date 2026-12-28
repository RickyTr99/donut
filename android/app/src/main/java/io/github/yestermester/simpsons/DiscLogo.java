package io.github.yestermester.simpsons;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The game's title, put together from the pieces in the player's copy of the disc, as its first screen does. */
final class DiscLogo {
    private static final String TITLE = "10_languages_start", OTHERS = "4_languages_start", ARTICLES = "13_languages_start";

    private DiscLogo() {}

    /** Null when the game is not installed or the file is not the one we know. */
    static Bitmap load(File game) {
        File archive = new File(game, "frontend/frontend.str");
        if (!archive.isFile()) return null;
        boolean italian = Locale.getDefault().getLanguage().equals("it");
        Map<String, Bitmap> pieces = new HashMap<>();
        try {
            DiscPictures.read(archive, name -> name.equals(TITLE) || italian && (name.equals(OTHERS) || name.equals(ARTICLES)),
                    (name, width, height, pixels) -> pieces.put(name, Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)));
        } catch (java.io.IOException error) {
            android.util.Log.w("DiscLogo", "Cannot read the logo", error);
        }
        Bitmap title = pieces.get(TITLE);
        if (title == null || !italian) return title;
        if (!pieces.containsKey(OTHERS) || !pieces.containsKey(ARTICLES)) return null;
        Bitmap logo = Bitmap.createBitmap(1240, 760, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(logo);
        draw(canvas, pieces.get(ARTICLES), 704, 108, 988, 468, 560, 0, 165);        // I
        draw(canvas, title, 8, 100, 540, 840, 90, 60, 319);                         // S
        draw(canvas, title, 510, 336, 1770, 736, 392, 202, 756);                    // IMPSON, without the last S
        draw(canvas, pieces.get(OTHERS), 1168, 288, 1440, 528, 0, 555, 165);        // IL
        draw(canvas, pieces.get(OTHERS), 40, 752, 2032, 996, 180, 555, 1055);       // VIDEOGIOCO
        return logo;
    }

    /** Copies a rectangle of the sheet to x, y, scaled to the given width. */
    private static void draw(Canvas canvas, Bitmap sheet, int left, int top, int right, int bottom, int x, int y, int width) {
        int height = width * (bottom - top) / (right - left);
        canvas.drawBitmap(sheet, new Rect(left, top, right, bottom), new Rect(x, y, x + width, y + height), new Paint(Paint.FILTER_BITMAP_FLAG));
    }
}
