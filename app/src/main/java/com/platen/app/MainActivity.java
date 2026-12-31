package com.platen.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity implements TypewriterView.Host {

    private Store store;
    private Sounds sounds;
    private SharedPreferences prefs;
    private Typeface[] faces;
    private TypewriterView editor;
    private Store.Note current;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable saver = this::saveNow;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new Store(this);
        prefs = getSharedPreferences("platen", MODE_PRIVATE);
        sounds = new Sounds(this);
        faces = loadFaces();
        showHome();
    }

    /**
     * Courier 10 Pitch for Latin letters, with an Arabic face as the fallback for Arabic:
     * Amiri, Aref Ruqaa or Amiri Typewriter (all SIL Open Font License).
     */
    private Typeface[] loadFaces() {
        String[] files = TypewriterView.ARABIC_FONT_FILES;
        Typeface[] out = new Typeface[files.length];
        File custom = customFontFile();
        boolean useCustom = prefs.getInt("latin", 0) == 1 && custom.exists()
                && prefs.getString("customFontName", null) != null;
        Typeface plain;
        try {
            plain = useCustom ? Typeface.createFromFile(custom)
                    : Typeface.createFromAsset(getAssets(), "fonts/courier10.otf");
        } catch (Exception e) {
            plain = Typeface.MONOSPACE;
        }
        for (int k = 0; k < files.length; k++) {
            out[k] = plain;
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    Font latin = useCustom ? new Font.Builder(custom).build()
                            : new Font.Builder(getAssets(), "fonts/courier10.otf").build();
                    Font arabic = new Font.Builder(getAssets(), "fonts/" + files[k]).build();
                    out[k] = new Typeface.CustomFallbackBuilder(new FontFamily.Builder(latin).build())
                            .addCustomFallback(new FontFamily.Builder(arabic).build())
                            .setSystemFallback("monospace")
                            .build();
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    private File customFontFile() {
        File d = new File(getFilesDir(), "fonts");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return new File(d, "custom-font");
    }

    // ---------------------------------------------------------------- importing a font

    private static final int PICK_FONT = 42;

    @Override
    public void onFontsChanged() {
        faces = loadFaces();
        if (editor != null) editor.setFaces(faces);
    }

    @Override
    public void onImportFont() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, PICK_FONT);
        } catch (Exception e) {
            Toast.makeText(this, "No file picker found", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == PICK_FONT) importFont(data.getData());
        else if (req == PICK_PHOTO) {
            pendGif = loadGif(data.getData());
            Bitmap photo = pendGif != null ? firstFrame(pendGif) : loadPhoto(data.getData());
            if (photo == null) Toast.makeText(this, "Couldn't open that picture", Toast.LENGTH_SHORT).show();
            else if (photoPages != null) photoPicked(photo, pendGif);
            else placePhoto(photo);
        } else if (photoPages != null && photoPages.isEmpty()) {
            photoPages = null; // gave up on picking the first photo
        }
    }

    /** Copies a .ttf / .otf (or the first one inside a .zip, as font sites hand them out) into the app. */
    private void importFont(Uri uri) {
        String name = "Imported font";
        try (android.database.Cursor cur = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && cur.getString(0) != null) name = cur.getString(0);
        } catch (Exception ignored) {
        }
        File tmp = new File(getCacheDir(), "font-import");
        try {
            byte[] head = new byte[4];
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException();
                int got = in.read(head);
                if (got < 4) throw new IllegalStateException();
            }
            boolean zip = head[0] == 'P' && head[1] == 'K';
            try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream os = new FileOutputStream(tmp)) {
                if (in == null) throw new IllegalStateException();
                if (zip) {
                    java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(in);
                    java.util.zip.ZipEntry e;
                    boolean found = false;
                    while ((e = z.getNextEntry()) != null) {
                        String n = e.getName().toLowerCase(Locale.ROOT);
                        if (e.isDirectory() || n.contains("__macosx")) continue;
                        if (n.endsWith(".otf") || n.endsWith(".ttf")) {
                            copy(z, os);
                            String base = e.getName();
                            int slash = base.lastIndexOf('/');
                            name = slash >= 0 ? base.substring(slash + 1) : base;
                            found = true;
                            break;
                        }
                    }
                    if (!found) throw new IllegalStateException("no font in zip");
                } else {
                    copy(in, os);
                }
            }
            // make sure it really is a font before using it
            if (Build.VERSION.SDK_INT >= 29) new Font.Builder(tmp).build();
            else if (Typeface.createFromFile(tmp) == null) throw new IllegalStateException();

            File dst = customFontFile();
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            if (!tmp.renameTo(dst)) throw new IllegalStateException();
            int dot = name.lastIndexOf('.');
            if (dot > 0) name = name.substring(0, dot);
            prefs.edit().putString("customFontName", name).putInt("latin", 1).apply();
            onFontsChanged();
            Toast.makeText(this, "English text now uses " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            Toast.makeText(this, "That file isn't a font Platen can use (.ttf, .otf or a .zip with one)", Toast.LENGTH_LONG).show();
        }
    }

    private static void copy(java.io.InputStream in, java.io.OutputStream os) throws java.io.IOException {
        byte[] buf = new byte[16384];
        int r;
        while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
    }

    private Typeface currentFace() {
        int k = Math.max(0, Math.min(faces.length - 1, prefs.getInt("arFont", 0)));
        return faces[k];
    }

    // ---------------------------------------------------------------- screens

    private void showHome() {
        current = null;
        editor = null;
        int paper = TypewriterView.TONES[Math.max(0, Math.min(TypewriterView.TONES.length - 1, prefs.getInt("tone", 0)))];
        setContentView(new HomeView(this, store.all(), paper, currentFace(), new HomeView.Host() {
            @Override
            public void open(Store.Note n) {
                openNote(n);
            }

            @Override
            public void create() {
                openNote(store.create());
            }

            @Override
            public void clearAll() {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Clear all pages?")
                        .setMessage("Every page will be deleted. This can't be undone.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Clear all", (d, w) -> {
                            for (Store.Note n : store.all()) store.delete(n);
                            showHome();
                        })
                        .show();
            }

            @Override
            public void delete(Store.Note n) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Delete this page?")
                        .setMessage("It can't be brought back.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete", (d, w) -> {
                            store.delete(n);
                            showHome();
                        })
                        .show();
            }
        }));
    }

    private void openNote(Store.Note n) {
        current = n;
        editor = new TypewriterView(this, sounds, prefs, faces, this);
        editor.setText(n.text);
        setContentView(editor);
        editor.postDelayed(editor::showKeyboard, 150);
    }

    private void leaveEditor() {
        if (editor != null) editor.hideKeyboard();
        handler.removeCallbacks(saver);
        saveNow();
        showHome();
    }

    private void saveNow() {
        if (current == null) return;
        if (current.text.trim().isEmpty()) store.delete(current);
        else store.save(current);
    }

    // ---------------------------------------------------------------- editor callbacks

    @Override
    public void onTextChanged(String text) {
        if (current == null) return;
        current.text = text;
        current.updated = System.currentTimeMillis();
        handler.removeCallbacks(saver);
        handler.postDelayed(saver, 600);
    }

    @Override
    public void onBack() {
        leaveEditor();
    }

    @Override
    public void onEnvelope() {
        if (editor == null || current == null) return;
        pickEnvelope(); // with no writing, the letter can still be photos only
    }

    @Override
    public void onShare() {
        if (editor == null || current == null || current.text.trim().isEmpty()) {
            Toast.makeText(this, "Type something first", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Share page")
                .setItems(new String[]{"As text", "As an image of the page", "Save image to gallery",
                        "As a letter in an envelope (GIF or video)", "Copy text"}, (d, which) -> {
                    if (which == 0) shareText();
                    else if (which == 1) pickSize(this::shareImage);
                    else if (which == 2) pickSize(this::saveToGallery);
                    else if (which == 3) pickEnvelope();
                    else copyText();
                })
                .show();
    }

    // ---------------------------------------------------------------- envelope animation

    private void pickEnvelope() {
        new AlertDialog.Builder(this)
                .setTitle("Letter in an envelope")
                .setItems(new String[]{"Video (MP4) · share", "GIF · share",
                        "Video (MP4) · save to gallery", "GIF · save to gallery"}, (d, which) ->
                        pickAlign(which == 0 || which == 2, which >= 2))
                .show();
    }

    /**
     * How each line of writing sits on the A4 page (right, centre or left), and whether to skip
     * the opening (start with the envelope already turned over and closed). Both remembered.
     */
    private void pickAlign(boolean video, boolean save) {
        float dp = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (22 * dp);
        box.setPadding(pad, (int) (6 * dp), pad, 0);
        boolean hasText = current != null && !current.text.trim().isEmpty();
        android.widget.RadioGroup kind = new android.widget.RadioGroup(this);
        kind.setOrientation(android.widget.RadioGroup.HORIZONTAL);
        android.widget.RadioButton kWriting = new android.widget.RadioButton(this);
        kWriting.setText("My writing");
        kWriting.setId(android.view.View.generateViewId());
        kWriting.setEnabled(hasText);
        android.widget.RadioButton kPhotos = new android.widget.RadioButton(this);
        kPhotos.setText("Photos only (pages)");
        kPhotos.setId(android.view.View.generateViewId());
        kind.addView(kWriting);
        kind.addView(kPhotos);
        if (hasText) kWriting.setChecked(true); // a page with writing always starts on "My writing"
        else kPhotos.setChecked(true);
        box.addView(kind);
        android.widget.RadioGroup g = new android.widget.RadioGroup(this);
        String[] names = {"Right", "Centre", "Left"};
        int[] map = {2, 1, 0};
        int saved = prefs.getInt("envSide", 1);
        for (int i = 0; i < names.length; i++) {
            android.widget.RadioButton r = new android.widget.RadioButton(this);
            r.setText(names[i]);
            r.setId(android.view.View.generateViewId());
            r.setTag(map[i]);
            g.addView(r);
            if (map[i] == saved) r.setChecked(true);
        }
        box.addView(g);
        android.widget.CheckBox skip = new android.widget.CheckBox(this);
        skip.setText("Start with the envelope already closed (skip the intro)");
        skip.setChecked(prefs.getBoolean("envShort", false));
        skip.setPadding(0, (int) (10 * dp), 0, 0);
        box.addView(skip);
        new AlertDialog.Builder(this)
                .setTitle("Line up the writing")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Add picture / GIF…", (d, w) -> {
                    android.view.View v = g.findViewById(g.getCheckedRadioButtonId());
                    int side = v != null && v.getTag() instanceof Integer ? (Integer) v.getTag() : 1;
                    boolean photos = kPhotos.isChecked();
                    prefs.edit().putInt("envSide", side).putBoolean("envShort", skip.isChecked())
                            .putBoolean("envPhotos", photos).apply();
                    pendVideo = video;
                    pendSave = save;
                    pendSide = side;
                    pendShort = skip.isChecked();
                    if (photos) startPhotoPages();
                    else {
                        photoPages = null;
                        pickPhoto();
                    }
                })
                .setPositiveButton("Seal it", (d, w) -> {
                    android.view.View v = g.findViewById(g.getCheckedRadioButtonId());
                    int side = v != null && v.getTag() instanceof Integer ? (Integer) v.getTag() : 1;
                    boolean shortIntro = skip.isChecked();
                    boolean photos = kPhotos.isChecked();
                    prefs.edit().putInt("envSide", side).putBoolean("envShort", shortIntro)
                            .putBoolean("envPhotos", photos).apply();
                    pendVideo = video;
                    pendSave = save;
                    pendSide = side;
                    pendShort = shortIntro;
                    if (photos) startPhotoPages();
                    else {
                        photoPages = null;
                        makeEnvelope(video, save, side, shortIntro, null, null, null);
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- photos-only letters (pages)

    private java.util.List<EnvelopeAnim.Page> photoPages; // non-null while building one
    private int pageIdx, replaceIdx = -1;
    private AlertDialog pageDialog;
    private android.widget.FrameLayout pageHolder;
    private android.widget.TextView pageLabel;
    private LetterLayoutView pageView;

    private void startPhotoPages() {
        photoPages = new java.util.ArrayList<>();
        pageIdx = 0;
        replaceIdx = -1;
        pickPhoto();
    }

    /** A picked photo becomes a new page (or replaces the current one), centred and large. */
    @SuppressWarnings("deprecation")
    private void photoPicked(Bitmap photo, android.graphics.Movie gif) {
        if (replaceIdx >= 0 && replaceIdx < photoPages.size()) {
            float[] pos = fitPos(photo, photoPages.get(replaceIdx).pos[2]);
            photoPages.set(replaceIdx, new EnvelopeAnim.Page(photo, pos, gif));
            pageIdx = replaceIdx;
        } else {
            photoPages.add(new EnvelopeAnim.Page(photo, fitPos(photo, 0.84f), gif));
            pageIdx = photoPages.size() - 1;
        }
        replaceIdx = -1;
        showPages();
    }

    /** Centred on the A4 page at the given width (narrower if the photo is too tall to fit). */
    private static float[] fitPos(Bitmap photo, float width) {
        float a4 = 1.4142f;
        float w = width;
        float h = w * photo.getHeight() / (float) photo.getWidth() / a4;
        if (h > 0.86f) {
            w *= 0.86f / h;
            h = 0.86f;
        }
        return new float[]{(1 - w) / 2f, (1 - h) / 2f, w};
    }

    private void keepCurrentPosition() {
        if (pageView != null && pageIdx < photoPages.size()) {
            EnvelopeAnim.Page p = photoPages.get(pageIdx);
            photoPages.set(pageIdx, new EnvelopeAnim.Page(p.photo, pageView.position(), p.gif));
        }
    }

    /** The page builder: one page at a time, arrows between pages, add / change / remove. */
    private void showPages() {
        if (photoPages == null || photoPages.isEmpty() || editor == null) return;
        float dp = getResources().getDisplayMetrics().density;
        if (pageDialog == null || !pageDialog.isShowing()) {
            android.widget.LinearLayout box = new android.widget.LinearLayout(this);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setPadding((int) (12 * dp), (int) (4 * dp), (int) (12 * dp), 0);

            android.widget.LinearLayout nav = new android.widget.LinearLayout(this);
            nav.setGravity(android.view.Gravity.CENTER);
            android.widget.Button prev = smallButton("◀");
            android.widget.Button next = smallButton("▶");
            pageLabel = new android.widget.TextView(this);
            pageLabel.setTextSize(15);
            pageLabel.setGravity(android.view.Gravity.CENTER);
            pageLabel.setPadding((int) (16 * dp), 0, (int) (16 * dp), 0);
            nav.addView(prev);
            nav.addView(pageLabel);
            nav.addView(next);
            box.addView(nav);

            android.widget.LinearLayout acts = new android.widget.LinearLayout(this);
            acts.setGravity(android.view.Gravity.CENTER);
            android.widget.Button change = smallButton("Change photo");
            android.widget.Button remove = smallButton("Remove page");
            acts.addView(change);
            acts.addView(remove);
            box.addView(acts);

            pageHolder = new android.widget.FrameLayout(this);
            box.addView(pageHolder, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

            prev.setOnClickListener(v -> {
                if (pageIdx > 0) {
                    keepCurrentPosition();
                    pageIdx--;
                    refreshPage();
                }
            });
            next.setOnClickListener(v -> {
                if (pageIdx < photoPages.size() - 1) {
                    keepCurrentPosition();
                    pageIdx++;
                    refreshPage();
                }
            });
            change.setOnClickListener(v -> {
                keepCurrentPosition();
                replaceIdx = pageIdx;
                pickPhoto();
            });
            remove.setOnClickListener(v -> {
                if (photoPages.size() <= 1) {
                    Toast.makeText(this, "A letter needs at least one page", Toast.LENGTH_SHORT).show();
                    return;
                }
                photoPages.remove(pageIdx);
                pageIdx = Math.min(pageIdx, photoPages.size() - 1);
                refreshPage();
            });

            pageDialog = new AlertDialog.Builder(this)
                    .setTitle("Photo letter")
                    .setView(box)
                    .setNegativeButton("Cancel", (d, w) -> photoPages = null)
                    .setNeutralButton("+ Add page", null)
                    .setPositiveButton("Seal it", null)
                    .setCancelable(false)
                    .create();
            pageDialog.show();
            // these two keep the builder open (adding a page) or check before sealing
            pageDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                keepCurrentPosition();
                replaceIdx = -1;
                pickPhoto();
            });
            pageDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                keepCurrentPosition();
                java.util.List<EnvelopeAnim.Page> pages = photoPages;
                photoPages = null;
                pageDialog.dismiss();
                pageView = null;
                makePhotoEnvelope(pages);
            });
        }
        refreshPage();
    }

    private void refreshPage() {
        if (photoPages == null || photoPages.isEmpty()) return;
        EnvelopeAnim.Page p = photoPages.get(pageIdx);
        Bitmap preview = EnvelopeAnim.blankPreview(editor.paperColor());
        pageView = new LetterLayoutView(this, preview, p.photo, p.pos);
        pageHolder.removeAllViews();
        pageHolder.addView(pageView);
        pageLabel.setText("Page " + (pageIdx + 1) + " of " + photoPages.size());
    }

    private android.widget.Button smallButton(String label) {
        android.widget.Button b = new android.widget.Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setAllCaps(false);
        return b;
    }

    // ---------------------------------------------------------------- a picture on the letter

    private static final int PICK_PHOTO = 43;
    @SuppressWarnings("deprecation")
    private android.graphics.Movie pendGif;

    /** An animated GIF (more than one frame), or null for anything else. */
    @SuppressWarnings("deprecation")
    private android.graphics.Movie loadGif(Uri u) {
        try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) return null;
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int r;
            while ((r = in.read(b)) > 0) {
                buf.write(b, 0, r);
                if (buf.size() > 25_000_000) return null; // too big to play smoothly
            }
            byte[] all = buf.toByteArray();
            if (all.length < 6 || all[0] != 'G' || all[1] != 'I' || all[2] != 'F') return null;
            android.graphics.Movie m = android.graphics.Movie.decodeByteArray(all, 0, all.length);
            return m != null && m.duration() > 0 && m.width() > 0 && m.height() > 0 ? m : null;
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static Bitmap firstFrame(android.graphics.Movie m) {
        Bitmap b = Bitmap.createBitmap(m.width(), m.height(), Bitmap.Config.ARGB_8888);
        m.setTime(0);
        m.draw(new Canvas(b), 0, 0);
        return b;
    }
    private boolean pendVideo, pendSave, pendShort;
    private int pendSide = 1;

    private void pickPhoto() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "Choose a picture"), PICK_PHOTO);
        } catch (Exception e) {
            Toast.makeText(this, "No gallery app found", Toast.LENGTH_SHORT).show();
        }
    }

    /** Loads the picture upright (camera rotation applied), no bigger than 1400 px on its long side. */
    private Bitmap loadPhoto(Uri u) {
        try {
            Bitmap b;
            if (Build.VERSION.SDK_INT >= 28) {
                android.graphics.ImageDecoder.Source src = android.graphics.ImageDecoder.createSource(getContentResolver(), u);
                b = android.graphics.ImageDecoder.decodeBitmap(src, (dec, info, s2) -> {
                    dec.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    float k = Math.min(1f, 1400f / Math.max(w, h));
                    dec.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
                });
            } else {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                    android.graphics.BitmapFactory.decodeStream(in, null, o);
                }
                int sample = 1;
                while (Math.max(o.outWidth, o.outHeight) / sample > 2800) sample *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = sample;
                try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                    b = android.graphics.BitmapFactory.decodeStream(in, null, o);
                }
            }
            if (b != null && b.getConfig() != Bitmap.Config.ARGB_8888) {
                Bitmap c = b.copy(Bitmap.Config.ARGB_8888, false);
                b.recycle();
                b = c;
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    /** A preview of the letter: drag the picture where it should go, pinch to size it. */
    private void placePhoto(Bitmap photo) {
        if (editor == null) return;
        int pageW = Math.round(EnvelopeAnim.W * 0.9f);
        Bitmap page = editor.renderPage(pageW, false);
        Bitmap preview = EnvelopeAnim.sheetPreview(page, editor.lineBoxes(pageW), pendSide);
        page.recycle();
        final LetterLayoutView v = new LetterLayoutView(this, preview, photo, null);
        new AlertDialog.Builder(this)
                .setTitle("Place the picture")
                .setView(v)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Other picture", (d, w) -> pickPhoto())
                .setPositiveButton("Seal it", (d, w) ->
                        makeEnvelope(pendVideo, pendSave, pendSide, pendShort, photo, v.position(), pendGif))
                .show();
    }

    /** Builds the envelope animation off the main thread, then shares or saves it. */
    private void makePhotoEnvelope(java.util.List<EnvelopeAnim.Page> pages) {
        photoLetter = pages;
        makeEnvelope(pendVideo, pendSave, pendSide, pendShort, null, null, null);
    }

    private java.util.List<EnvelopeAnim.Page> photoLetter; // the pages for the letter being sealed

    @SuppressWarnings("deprecation")
    private void makeEnvelope(boolean video, boolean save, int side, boolean shortIntro, Bitmap photo, float[] photoPos,
                              android.graphics.Movie gif) {
        final java.util.List<EnvelopeAnim.Page> letterPages = photoLetter;
        photoLetter = null;
        if (editor == null) return;
        // the page at the width it fills on screen in the video, so it stays sharp
        final int pageW = Math.round(EnvelopeAnim.W * 0.9f);
        final Bitmap page = editor.renderPage(pageW, false); // just the writing
        final java.util.List<android.graphics.Rect> lines = editor.lineBoxes(pageW); // where each line is
        final boolean lamp = editor.isLamp();
        final AlertDialog wait = new AlertDialog.Builder(this)
                .setMessage(video ? "Sealing your letter… (about 20 seconds)" : "Sealing your letter…")
                .setCancelable(false)
                .show();
        File dir = ShareProvider.dir(this);
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
            f.delete();
        final File out = new File(dir, "letter-" + System.currentTimeMillis() + (video ? ".mp4" : ".gif"));
        new Thread(() -> {
            boolean ok;
            try {
                EnvelopeAnim anim = new EnvelopeAnim(page, lines, lamp, side, shortIntro, photo, photoPos, gif, letterPages);
                if (video) AnimWriter.writeVideo(anim, out);
                else AnimWriter.writeGif(anim, out);
                ok = out.length() > 0;
            } catch (Throwable e) {
                ok = false;
            }
            page.recycle();
            final boolean done = ok;
            runOnUiThread(() -> {
                try {
                    wait.dismiss();
                } catch (Exception ignored) {
                }
                if (!done) {
                    Toast.makeText(this, "Couldn't make the animation", Toast.LENGTH_SHORT).show();
                } else if (save) {
                    saveMedia(out, video);
                } else {
                    Uri u = ShareProvider.uriFor(out);
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(video ? "video/mp4" : "image/gif");
                    i.putExtra(Intent.EXTRA_STREAM, u);
                    i.setClipData(ClipData.newRawUri("letter", u));
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Send the letter"));
                }
            });
        }).start();
    }

    /** Saves a GIF to Pictures/Platen or a video to Movies/Platen. */
    private void saveMedia(File f, boolean video) {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "Saving needs Android 10 or newer; use Share instead", Toast.LENGTH_LONG).show();
            return;
        }
        ContentResolver cr = getContentResolver();
        Uri item = null;
        try {
            String name = "Platen letter " + new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date())
                    + (video ? ".mp4" : ".gif");
            ContentValues v = new ContentValues();
            Uri coll;
            if (video) {
                v.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Platen");
                v.put(MediaStore.Video.Media.IS_PENDING, 1);
                coll = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            } else {
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Platen");
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
                coll = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            }
            item = cr.insert(coll, v);
            if (item == null) throw new IllegalStateException();
            try (OutputStream os = cr.openOutputStream(item);
                 java.io.InputStream in = new java.io.FileInputStream(f)) {
                if (os == null) throw new IllegalStateException();
                copy(in, os);
            }
            v.clear();
            v.put(video ? MediaStore.Video.Media.IS_PENDING : MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(item, v, null, null);
            Toast.makeText(this, video ? "Saved to gallery · Movies/Platen" : "Saved to gallery · Pictures/Platen",
                    Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            if (item != null) {
                try {
                    cr.delete(item, null, null);
                } catch (Exception ignored) {
                }
            }
            Toast.makeText(this, "Couldn't save it", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- image sizes

    private static final String[] SIZE_LABELS = {
            "Full page (as typed)",
            "This phone · wallpaper",
            "Tablet · MatePad Mini (1600×2560)",
            "Instagram post · 4:5",
            "Square · 1:1",
            "Story / Status · 9:16",
            "X post · 16:9",
    };

    private void pickSize(java.util.function.IntConsumer then) {
        new AlertDialog.Builder(this)
                .setTitle("Picture size")
                .setItems(SIZE_LABELS, (d, which) -> then.accept(which))
                .show();
    }

    /** The page as a picture at the chosen size: the page is centred and the rest is the same paper. */
    private Bitmap render(int size) {
        switch (size) {
            case 1: { // this phone's own screen, leaving room for the lock-screen clock
                android.util.DisplayMetrics m = new android.util.DisplayMetrics();
                getWindowManager().getDefaultDisplay().getRealMetrics(m);
                int w = Math.min(m.widthPixels, m.heightPixels), h = Math.max(m.widthPixels, m.heightPixels);
                return editor.renderFramed(w, h, 0.27f, 0.12f);
            }
            case 2:
                return editor.renderFramed(1600, 2560, 0.20f, 0.10f);
            case 3:
                return editor.renderFramed(1080, 1350, 0.07f, 0.07f);
            case 4:
                return editor.renderFramed(1080, 1080, 0.07f, 0.07f);
            case 5: // stories keep clear of the name bar at the top and the reply box at the bottom
                return editor.renderFramed(1080, 1920, 0.14f, 0.18f);
            case 6:
                return editor.renderFramed(1600, 900, 0.07f, 0.07f);
            default:
                return editor.renderPage(1080);
        }
    }

    private void shareText() {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, current.text);
        startActivity(Intent.createChooser(i, "Share page"));
    }

    private void shareImage(int size) {
        try {
            Bitmap b = render(size);
            File dir = ShareProvider.dir(this);
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            File f = new File(dir, "page-" + System.currentTimeMillis() + ".png");
            try (FileOutputStream os = new FileOutputStream(f)) {
                b.compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            b.recycle();
            Uri u = ShareProvider.uriFor(f);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("image/png");
            i.putExtra(Intent.EXTRA_STREAM, u);
            i.setClipData(ClipData.newRawUri("page", u));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "Share page"));
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't make the image", Toast.LENGTH_SHORT).show();
        }
    }

    /** Saves the page image into Pictures/Platen, where the gallery shows it as an album. */
    private void saveToGallery(int size) {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "Saving needs Android 10 or newer; use Share instead", Toast.LENGTH_LONG).show();
            return;
        }
        Bitmap b = null;
        Uri item = null;
        ContentResolver cr = getContentResolver();
        try {
            b = render(size);
            String name = "Platen " + new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date()) + ".png";
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Platen");
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            item = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (item == null) throw new IllegalStateException("no gallery entry");
            try (OutputStream os = cr.openOutputStream(item)) {
                if (os == null || !b.compress(Bitmap.CompressFormat.PNG, 100, os)) throw new IllegalStateException("write failed");
            }
            v.clear();
            v.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(item, v, null, null);
            Toast.makeText(this, "Saved to gallery · Pictures/Platen", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            if (item != null) {
                try {
                    cr.delete(item, null, null);
                } catch (Exception ignored) {
                }
            }
            Toast.makeText(this, "Couldn't save the image", Toast.LENGTH_SHORT).show();
        } finally {
            if (b != null) b.recycle();
        }
    }

    private void copyText() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Platen page", current.text));
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- lifecycle

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (editor != null) leaveEditor();
        else super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(saver);
        saveNow();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        sounds.release();
    }
}
