package com.afthalrhmn.ytdl;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.mapper.VideoFormat;
import com.yausername.youtubedl_android.mapper.VideoInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

public class MainActivity extends Activity {

    private static final String AUDIO_SELECTOR = "bestaudio[ext=m4a]/bestaudio/best";
    private static final String PREFS = "ytdl_prefs";

    private EditText urlInput;
    private Button pasteBtn;
    private Button fetchBtn;
    private Button downloadBtn;
    private Button updateBtn;
    private RadioGroup optionsGroup;
    private TextView statusText;
    private TextView versionText;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile boolean engineReady = false;
    private volatile boolean busy = false;

    private static class OptionItem {
        final String label;
        final String selector;
        final boolean merge;

        OptionItem(String label, String selector, boolean merge) {
            this.label = label;
            this.selector = selector;
            this.merge = merge;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        urlInput = findViewById(R.id.urlInput);
        pasteBtn = findViewById(R.id.pasteBtn);
        fetchBtn = findViewById(R.id.fetchBtn);
        downloadBtn = findViewById(R.id.downloadBtn);
        updateBtn = findViewById(R.id.updateBtn);
        optionsGroup = findViewById(R.id.optionsGroup);
        statusText = findViewById(R.id.statusText);
        versionText = findViewById(R.id.versionText);

        pasteBtn.setOnClickListener(v -> pasteFromClipboard());
        fetchBtn.setOnClickListener(v -> doFetch());
        downloadBtn.setOnClickListener(v -> doDownload());
        updateBtn.setOnClickListener(v -> doUpdate());

        setBusy(true);
        setStatus("جارٍ تجهيز المحرك لأول مرة… قد يستغرق نصف دقيقة", true);

        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 10);
        }

        executor.execute(() -> {
            try {
                YoutubeDL.getInstance().init(getApplicationContext());
                try {
                    FFmpeg.getInstance().init(getApplicationContext());
                } catch (Throwable ignored) {
                }
                engineReady = true;
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus("المحرك جاهز — الصق رابط يوتيوب", true);
                    refreshVersion();
                });
                maybeAutoUpdate();
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus("تعذّر تجهيز المحرك: " + shortMsg(t), true);
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private void setBusy(boolean b) {
        busy = b;
        boolean en = engineReady && !b;
        pasteBtn.setEnabled(!b);
        urlInput.setEnabled(!b);
        fetchBtn.setEnabled(en);
        downloadBtn.setEnabled(en);
        updateBtn.setEnabled(en);
    }

    private void setStatus(String msg, boolean announce) {
        statusText.setText(msg);
        if (announce) {
            try {
                statusText.announceForAccessibility(msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private void refreshVersion() {
        String v = null;
        try {
            v = YoutubeDL.getInstance().version(getApplicationContext());
        } catch (Throwable ignored) {
        }
        versionText.setText(v != null ? ("نسخة محرك التنزيل: " + v) : "نسخة محرك التنزيل: المدمجة");
    }

    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                setStatus("الحافظة فارغة", true);
                return;
            }
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                setStatus("الحافظة فارغة", true);
                return;
            }
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            String text = cs == null ? "" : cs.toString().trim();
            if (text.isEmpty()) {
                setStatus("الحافظة فارغة", true);
                return;
            }
            String url = extractUrl(text);
            urlInput.setText(url != null ? url : text);
            setStatus("تم لصق الرابط", true);
        } catch (Throwable t) {
            setStatus("تعذّر القراءة من الحافظة", true);
        }
    }

    private static String extractUrl(String text) {
        int i = text.indexOf("http");
        if (i < 0) return null;
        int j = i;
        while (j < text.length() && !Character.isWhitespace(text.charAt(j))) j++;
        String u = text.substring(i, j);
        while (u.endsWith(".") || u.endsWith(",") || u.endsWith(")")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private String currentUrl() {
        String url = urlInput.getText() == null ? "" : urlInput.getText().toString().trim();
        if (TextUtils.isEmpty(url)) {
            setStatus("الصق رابط يوتيوب أولاً", true);
            urlInput.requestFocus();
            return null;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            setStatus("الرابط غير صحيح — يجب أن يبدأ بـ https://", true);
            return null;
        }
        return url;
    }

    private void doFetch() {
        final String url = currentUrl();
        if (url == null) return;
        if (busy || !engineReady) return;
        setBusy(true);
        setStatus("جارٍ جلب الجودات…", true);
        executor.execute(() -> {
            try {
                YoutubeDLRequest req = new YoutubeDLRequest(url);
                req.addOption("--no-playlist");
                VideoInfo info = YoutubeDL.getInstance().getInfo(req);
                final List<OptionItem> options = buildOptions(info);
                final String title = info != null && info.getTitle() != null ? info.getTitle() : "";
                runOnUiThread(() -> {
                    optionsGroup.removeAllViews();
                    for (OptionItem item : options) {
                        RadioButton rb = new RadioButton(this);
                        rb.setId(View.generateViewId());
                        rb.setText(item.label);
                        rb.setTag(item);
                        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                        int pad = dp(8);
                        rb.setPadding(pad, pad, pad, pad);
                        rb.setMinHeight(dp(48));
                        optionsGroup.addView(rb);
                    }
                    if (optionsGroup.getChildCount() > 0) {
                        optionsGroup.check(optionsGroup.getChildAt(0).getId());
                    }
                    setBusy(false);
                    String msg = "اختر الجودة ثم اضغط تنزيل";
                    if (!title.isEmpty()) msg = "العنوان: " + title + "\n" + msg;
                    setStatus(msg, true);
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus("تعذّر جلب الجودات: " + shortMsg(t), true);
                });
            }
        });
    }

    private void doDownload() {
        final String url = currentUrl();
        if (url == null) return;
        if (busy || !engineReady) return;
        int checkedId = optionsGroup.getCheckedRadioButtonId();
        if (checkedId == View.NO_ID) {
            setStatus("اضغط «جلب الجودات» ثم اختر جودة أولاً", true);
            return;
        }
        View checked = optionsGroup.findViewById(checkedId);
        if (!(checked instanceof RadioButton) || !(checked.getTag() instanceof OptionItem)) {
            setStatus("اختر جودة أولاً", true);
            return;
        }
        final OptionItem item = (OptionItem) checked.getTag();

        final File dir = new File(getCacheDir(), "ytdl_tmp");
        deleteRecursively(dir);
        if (!dir.exists() && !dir.mkdirs()) {
            setStatus("تعذّر إنشاء مجلد مؤقت", true);
            return;
        }

        setBusy(true);
        setStatus("بدء التنزيل…", true);
        executor.execute(() -> {
            try {
                YoutubeDLRequest req = new YoutubeDLRequest(url);
                req.addOption("-f", item.selector);
                req.addOption("-o", new File(dir, "%(title).100s.%(ext)s").getAbsolutePath());
                req.addOption("--no-playlist");
                req.addOption("--no-mtime");
                req.addOption("--newline");
                if (item.merge) req.addOption("--merge-output-format", "mp4");

                final long[] lastUpdate = {0L};
                Function3<Float, Long, String, Unit> callback = new Function3<Float, Long, String, Unit>() {
                    @Override
                    public Unit invoke(Float progress, Long eta, String line) {
                        long now = System.currentTimeMillis();
                        if (now - lastUpdate[0] < 700) return Unit.INSTANCE;
                        lastUpdate[0] = now;
                        String statusMsg = "جارٍ التنزيل…";
                        if (progress != null && progress >= 0) {
                            statusMsg = "جارٍ التنزيل… " + Math.round(progress) + "%";
                            if (eta != null && eta > 0) statusMsg += " — بقي " + formatEta(eta);
                        } else if (line != null) {
                            String l = line.toLowerCase(Locale.US);
                            if (l.contains("extractaudio") || l.contains("extracting audio")) {
                                statusMsg = "جارٍ استخراج الصوت…";
                            } else if (l.contains("merger") || l.contains("merging")) {
                                statusMsg = "جارٍ دمج الصوت والفيديو…";
                            } else if (l.contains("fixup")) {
                                statusMsg = "جارٍ تجهيز الملف…";
                            }
                        }
                        final String shown = statusMsg;
                        runOnUiThread(() -> statusText.setText(shown));
                        return Unit.INSTANCE;
                    }
                };
                YoutubeDL.getInstance().execute(req, "ytdl_dl", callback);

                File out = largestFile(dir);
                if (out == null) throw new IOException("لم يُنشأ أي ملف");
                final String savedTo = saveToDownloads(out);
                final long size = out.length();
                deleteRecursively(dir);
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus("تم الحفظ في " + savedTo + " (" + formatSize(size) + ")", true);
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus("تعذّر التنزيل: " + shortMsg(t), true);
                });
            }
        });
    }

    private void doUpdate() {
        if (busy || !engineReady) return;
        setBusy(true);
        setStatus("جارٍ تحديث المحرك…", true);
        executor.execute(() -> {
            try {
                YoutubeDL.UpdateStatus st = YoutubeDL.getInstance().updateYoutubeDL(
                        getApplicationContext(), YoutubeDL.UpdateChannel._STABLE);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putLong("last_check", System.currentTimeMillis()).apply();
                final String msg = (st == YoutubeDL.UpdateStatus.DONE)
                        ? "تم تحديث المحرك إلى أحدث نسخة"
                        : "المحرك محدّث بالفعل";
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus(msg, true);
                    refreshVersion();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    setBusy(false);
                    setStatus("تعذّر تحديث المحرك: " + shortMsg(t), true);
                });
            }
        });
    }

    private void maybeAutoUpdate() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        long last = sp.getLong("last_check", 0L);
        if (System.currentTimeMillis() - last < 24L * 60L * 60L * 1000L) return;
        try {
            runOnUiThread(() -> {
                setBusy(true);
                setStatus("جارٍ فحص تحديث المحرك…", false);
            });
            YoutubeDL.UpdateStatus st = YoutubeDL.getInstance().updateYoutubeDL(
                    getApplicationContext(), YoutubeDL.UpdateChannel._STABLE);
            sp.edit().putLong("last_check", System.currentTimeMillis()).apply();
            runOnUiThread(() -> {
                setBusy(false);
                setStatus(st == YoutubeDL.UpdateStatus.DONE
                        ? "تم تحديث المحرك إلى أحدث نسخة — الصق رابط يوتيوب"
                        : "المحرك جاهز — الصق رابط يوتيوب", true);
                refreshVersion();
            });
        } catch (Throwable t) {
            runOnUiThread(() -> {
                setBusy(false);
                setStatus("المحرك جاهز — الصق رابط يوتيوب (تعذّر فحص التحديث)", true);
                refreshVersion();
            });
        }
    }

    private List<OptionItem> buildOptions(VideoInfo info) {
        List<OptionItem> list = new ArrayList<>();
        List<VideoFormat> formats = info != null ? info.getFormats() : null;

        long bestAudio = 0;
        if (formats != null) {
            for (VideoFormat f : formats) {
                boolean hasVideo = f.getVcodec() != null && !"none".equals(f.getVcodec());
                boolean hasAudio = f.getAcodec() != null && !"none".equals(f.getAcodec());
                if (!hasVideo && hasAudio) {
                    long s = sizeOf(f);
                    if (s > bestAudio) bestAudio = s;
                }
            }
        }
        list.add(new OptionItem("صوت فقط (M4A)" + sizeLabel(bestAudio), AUDIO_SELECTOR, false));

        TreeSet<Integer> heights = new TreeSet<>();
        if (formats != null) {
            for (VideoFormat f : formats) {
                boolean hasVideo = f.getVcodec() != null && !"none".equals(f.getVcodec());
                int h = f.getHeight();
                if (hasVideo && h > 0 && h <= 4320) heights.add(h);
            }
        }
        for (Integer h : heights) {
            long vs = 0;
            if (formats != null) {
                for (VideoFormat f : formats) {
                    if (f.getHeight() == h && f.getVcodec() != null && !"none".equals(f.getVcodec())) {
                        long s = sizeOf(f);
                        if (s > vs) vs = s;
                    }
                }
            }
            String sel = "bestvideo[height<=" + h + "]+bestaudio/best[height<=" + h + "]";
            list.add(new OptionItem("فيديو " + h + "p" + sizeLabel(vs + bestAudio), sel, true));
        }
        if (heights.isEmpty()) {
            list.add(new OptionItem("فيديو بأفضل جودة متاحة", "bestvideo+bestaudio/best", true));
        }
        return list;
    }

    private static long sizeOf(VideoFormat f) {
        if (f.getFileSizeApproximate() > 0) return f.getFileSizeApproximate();
        return Math.max(0L, f.getFileSize());
    }

    private static String sizeLabel(long bytes) {
        if (bytes <= 0) return "";
        return " — ≈ " + formatSize(bytes);
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return Math.round(bytes / (1024.0 * 1024.0)) + " MB";
        }
        if (bytes >= 1024L) {
            return Math.round(bytes / 1024.0) + " KB";
        }
        return bytes + " B";
    }

    private static String formatEta(long seconds) {
        if (seconds >= 60) return (seconds / 60) + " دقيقة";
        return seconds + " ثانية";
    }

    private String saveToDownloads(File src) throws IOException {
        String name = src.getName();
        String mime = mimeFor(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YouTube");
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("تعذّر إنشاء الملف في مجلد التنزيلات");
            try (OutputStream os = cr.openOutputStream(uri); InputStream is = new FileInputStream(src)) {
                if (os == null) throw new IOException("تعذّر الكتابة في مجلد التنزيلات");
                copy(is, os);
                os.flush();
            }
            return "التنزيلات/YouTube/" + name;
        } else {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                throw new IOException("امنح إذن التخزين ثم أعد المحاولة");
            }
            File pub = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "YouTube");
            if (!pub.exists() && !pub.mkdirs()) throw new IOException("تعذّر إنشاء مجلد YouTube");
            File dst = new File(pub, name);
            try (InputStream is = new FileInputStream(src); OutputStream os = new FileOutputStream(dst)) {
                copy(is, os);
            }
            sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(dst)));
            return "التنزيلات/YouTube/" + name;
        }
    }

    private static String mimeFor(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".opus") || n.endsWith(".ogg")) return "audio/ogg";
        if (n.endsWith(".wav")) return "audio/wav";
        return "application/octet-stream";
    }

    private static void copy(InputStream is, OutputStream os) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static File largestFile(File dir) {
        File best = null;
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File f : kids) {
            if (!f.isFile() || f.length() <= 0) continue;
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".part") || n.endsWith(".ytdl") || n.endsWith(".temp") || n.endsWith(".tmp")) continue;
            if (best == null || f.length() > best.length()) best = f;
        }
        return best;
    }

    private static String shortMsg(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.trim().isEmpty()) m = t.getClass().getSimpleName();
        String[] lines = m.split("\\r?\\n");
        String last = "";
        for (String ln : lines) {
            String s = ln.trim();
            if (!s.isEmpty()) last = s;
        }
        if (last.isEmpty()) last = m.trim();
        if (last.length() > 240) last = last.substring(last.length() - 240);
        return last;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
