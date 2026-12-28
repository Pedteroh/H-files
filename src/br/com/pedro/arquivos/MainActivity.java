package br.com.pedro.arquivos;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.pdf.PdfRenderer;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import com.github.junrar.Archive;
import com.github.junrar.rarfile.FileHeader;

public class MainActivity extends Activity {
    private WebView web;
    private AlertDialog accessDialog;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private WebChromeClient chromeClient;
    private final AtomicBoolean analyzing = new AtomicBoolean(false);
    private volatile long lastAnalysisAt = 0;
    private final LruCache<String, String> iconCache = new LruCache<>(240);
    // Cache de miniaturas (data URIs) por caminho+tamanho+data: reabrir pasta
    // nao regenera tudo, e arquivo alterado ganha miniatura nova.
    private final LruCache<String, String> thumbCache = new LruCache<String, String>(16 * 1024) {
        @Override protected int sizeOf(String key, String value) { return value.length() / 1024 + 1; }
    };
    private final Set<String> thumbInFlight = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final ExecutorService bg = Executors.newFixedThreadPool(3);
    private final ExecutorService listExec = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(2);
    private static final long TRASH_MAX_AGE = 30L * 24 * 3600 * 1000;
    private static final String[] COMMON = {"Download", "DCIM", "Pictures", "Movies", "Music", "Documents", "Android/media"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // Visualizador interno: a interface pede https://hfile.local/<caminho>
        // e o nativo entrega o arquivo local (com Range, para o vídeo buscar).
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && "hfile.local".equals(uri.getHost())) {
                    return serveMedia(uri, request.getRequestHeaders().get("Range"));
                }
                return super.shouldInterceptRequest(view, request);
            }
        });
        // Tela cheia do vídeo dentro do visualizador.
        chromeClient = new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) { callback.onCustomViewHidden(); return; }
                customView = view;
                customViewCallback = callback;
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                decor.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                web.setVisibility(View.GONE);
            }
            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                decor.removeView(customView);
                customView = null;
                web.setVisibility(View.VISIBLE);
                if (customViewCallback != null) customViewCallback.onCustomViewHidden();
                customViewCallback = null;
            }
        };
        web.setWebChromeClient(chromeClient);
        Bridge bridge = new Bridge();
        web.addJavascriptInterface(bridge, "Android");
        // A interface procura a ponte de tema como AndroidFiles; mesmo objeto, dois nomes.
        web.addJavascriptInterface(bridge, "AndroidFiles");
        setContentView(web);
        web.setBackgroundColor(isSystemLight() ? 0xFFF4F6F8 : 0xFF0F1012);
        web.loadUrl("file:///android_asset/index.html");
        // Na abertura pede SÓ o acesso a todos os arquivos: com ele o app já
        // tem fotos, vídeos e áudios, sem diálogo de mídia separado.
        showFullAccessPrompt();
        bg.execute(() -> purgeOldTrash());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) js("App.refresh&&App.refresh()");
        // Voltou das Configurações (ou reabriu o app): se o acesso total ainda
        // não foi concedido, o aviso volta; se foi, os dados já recarregaram acima.
        showFullAccessPrompt();
    }

    /** Tema atual do celular: true = claro. */
    boolean isSystemLight() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode != Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean light = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                != Configuration.UI_MODE_NIGHT_YES;
        if (web != null) {
            web.setBackgroundColor(light ? 0xFFF4F6F8 : 0xFF0F1012);
            js("window.onSystemTheme&&window.onSystemTheme(" + light + ")");
        }
    }

    @Override
    public void onBackPressed() {
        if (customView != null) { chromeClient.onHideCustomView(); return; }
        web.evaluateJavascript("window.App?App.back():false", value -> {
            if (!"true".equals(value)) super.onBackPressed();
        });
    }

    /** Entrega foto/vídeo local para o visualizador, com suporte a Range. */
    private WebResourceResponse serveMedia(Uri uri, String range) {
        try {
            String decoded = Uri.decode(uri.getEncodedPath());
            // Página de PDF: /pdf/<pagina>/<caminho do arquivo>
            if (decoded.startsWith("/pdf/")) {
                String rest = decoded.substring(5);
                int slash = rest.indexOf('/');
                int page = Integer.parseInt(rest.substring(0, slash));
                File pdf = new File(rest.substring(slash));
                try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
                     PdfRenderer renderer = new PdfRenderer(fd)) {
                    if (page < 0 || page >= renderer.getPageCount())
                        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                                new HashMap<>(), new java.io.ByteArrayInputStream(new byte[0]));
                    try (PdfRenderer.Page p = renderer.openPage(page)) {
                        int w = Math.min(1440, Math.max(p.getWidth() * 2, 720));
                        int h = (int) ((long) p.getHeight() * w / Math.max(1, p.getWidth()));
                        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(Color.WHITE);
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
                        bmp.recycle();
                        Map<String, String> headers = new HashMap<>();
                        headers.put("Cache-Control", "no-store");
                        return new WebResourceResponse("image/jpeg", null, 200, "OK", headers,
                                new java.io.ByteArrayInputStream(out.toByteArray()));
                    }
                }
            }
            File f = new File(decoded);
            if (!f.isFile()) return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    new HashMap<>(), new java.io.ByteArrayInputStream(new byte[0]));
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extOf(f.getName()));
            if (mime == null) mime = "application/octet-stream";
            long total = f.length(), start = 0, end = total - 1;
            boolean partial = false;
            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring(6).split(",")[0].trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String a = spec.substring(0, dash), b = spec.substring(dash + 1);
                    if (!a.isEmpty()) start = Long.parseLong(a);
                    if (!b.isEmpty()) end = Long.parseLong(b);
                    else if (a.isEmpty()) { start = Math.max(0, total - Long.parseLong(b)); end = total - 1; }
                    if (start < 0) start = 0;
                    if (end >= total) end = total - 1;
                    partial = start <= end;
                }
            }
            final long len = partial ? (end - start + 1) : total;
            FileInputStream fis = new FileInputStream(f);
            long skipped = 0;
            while (partial && skipped < start) {
                long n = fis.skip(start - skipped);
                if (n <= 0) break;
                skipped += n;
            }
            InputStream in = new InputStream() {
                private long left = len;
                @Override public int read() throws java.io.IOException {
                    if (left <= 0) return -1;
                    int r = fis.read();
                    if (r >= 0) left--;
                    return r;
                }
                @Override public int read(byte[] buf, int off, int count) throws java.io.IOException {
                    if (left <= 0) return -1;
                    int r = fis.read(buf, off, (int) Math.min(count, left));
                    if (r > 0) left -= r;
                    return r;
                }
                @Override public void close() throws java.io.IOException { fis.close(); }
            };
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", String.valueOf(len));
            headers.put("Cache-Control", "no-store");
            if (partial) headers.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
            return new WebResourceResponse(mime, null, partial ? 206 : 200,
                    partial ? "Partial Content" : "OK", headers, in);
        } catch (Exception e) {
            return new WebResourceResponse("text/plain", "utf-8", 500, "Error",
                    new HashMap<>(), new java.io.ByteArrayInputStream(new byte[0]));
        }
    }

    private boolean hasFullAccess() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    private void openFullAccessSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception ignored) { }
        }
    }

    /** Aviso impossível de ignorar enquanto o acesso a todos os arquivos não for concedido. */
    private void showFullAccessPrompt() {
        if (hasFullAccess() || isFinishing()) return;
        if (accessDialog != null && accessDialog.isShowing()) return;
        accessDialog = new AlertDialog.Builder(this)
                .setTitle("Permitir acesso aos arquivos")
                .setMessage("Para mostrar e gerenciar os arquivos do celular, o H Files precisa do acesso a todos os arquivos.\n\n"
                        + "Toque em \"Permitir\" e, na tela que abrir, ative a opção \"Permitir acesso para gerenciar todos os arquivos\".")
                .setCancelable(false)
                .setPositiveButton("Permitir", (d, w) -> openFullAccessSettings())
                .setNegativeButton("Agora não", (d, w) -> d.dismiss())
                .show();
    }

    private void js(final String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }
    private void toast(String msg) { js("App.toast(" + JSONObject.quote(msg) + ")"); }
    private void refresh() { js("App.refresh()"); }

    // ---------- utilidades ----------
    private static String extOf(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(i + 1).toLowerCase() : "";
    }
    private static String kindOf(String name) {
        String e = extOf(name);
        if ((" jpg jpeg png gif webp heic heif avif bmp jfif tif tiff dng svg ").contains(" " + e + " ")) return "image";
        if ((" mp4 mkv mov avi webm 3gp 3gpp m4v ts mts wmv flv mpg mpeg ").contains(" " + e + " ")) return "video";
        if ((" mp3 wav m4a ogg flac aac opus amr mid midi wma aif aiff ").contains(" " + e + " ")) return "audio";
        if ((" pdf doc docx xls xlsx ppt pptx txt md csv log rtf odt ods odp epub ").contains(" " + e + " ")) return "doc";
        if ((" apk apks xapk ").contains(" " + e + " ")) return "apk";
        if ((" zip rar 7z tar gz tgz bz2 xz ").contains(" " + e + " ")) return "zip";
        return "other";
    }
    private static long dirSize(File f) {
        if (!f.isDirectory()) return f.length();
        long sum = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) sum += dirSize(k);
        return sum;
    }
    private static File unique(File dest) {
        if (!dest.exists()) return dest;
        String name = dest.getName();
        int i = name.lastIndexOf('.');
        String base = i > 0 ? name.substring(0, i) : name;
        String ext = i > 0 ? name.substring(i) : "";
        for (int n = 1; ; n++) {
            File c = new File(dest.getParentFile(), base + " (" + n + ")" + ext);
            if (!c.exists()) return c;
        }
    }
    /** Copia verificando tamanho; só retorna true se a cópia conferiu. */
    private static boolean copyVerified(File src, File dest) throws Exception {
        if (src.isDirectory()) {
            if (!dest.mkdirs() && !dest.isDirectory()) return false;
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids)
                if (!copyVerified(k, new File(dest, k.getName()))) return false;
            return dirSize(src) == dirSize(dest);
        }
        long total = 0;
        try (InputStream in = new BufferedInputStream(new FileInputStream(src));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) { out.write(buf, 0, r); total += r; }
        }
        if (total != src.length() || dest.length() != src.length()) {
            dest.delete();
            return false;
        }
        dest.setLastModified(src.lastModified());
        return true;
    }
    private static boolean deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        return f.delete();
    }
    /** Move: tenta renomear; se não der, copia verificando e só então apaga a origem. */
    private static boolean moveVerified(File src, File dest) throws Exception {
        if (src.renameTo(dest)) return true;
        if (!copyVerified(src, dest)) return false;
        return deleteRec(src);
    }
    private static List<File> parsePaths(String json) {
        List<File> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) out.add(new File(a.getString(i)));
        } catch (Exception ignored) {}
        return out;
    }
    private static java.util.Set<String> parseIds(String json) {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {}
        return out;
    }
    private static String entryId(JSONObject o) {
        String id = o.optString("id", "");
        return id.isEmpty() ? new File(o.optString("_dir")).getName() : id;
    }
    private void collect(File dir, List<File> out, int depth, int cap) {
        if (depth < 0 || out.size() >= cap || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) collect(f, out, depth - 1, cap);
            else out.add(f);
            if (out.size() >= cap) return;
        }
    }
    private List<File> scanCommon(int cap) {
        List<File> all = new ArrayList<>();
        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
        for (String d : COMMON) collect(new File(root, d), all, 5, cap);
        return all;
    }
    private JSONObject itemJson(File f, boolean thumb) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", f.getName());
            o.put("path", f.getAbsolutePath());
            o.put("isDir", f.isDirectory());
            o.put("size", f.isDirectory() ? 0 : f.length()); // sem dirSize: listagem instantanea
            o.put("modified", f.lastModified());
            if (thumb && !f.isDirectory()) {
                String t = thumbOf(f);
                if (t != null) o.put("thumb", t);
            }
        } catch (Exception ignored) {}
        return o;
    }
    private JSONArray itemsJson(List<File> files, boolean thumbs) {
        JSONArray a = new JSONArray();
        for (File f : files) a.put(itemJson(f, thumbs));
        return a;
    }
    /** Lista primeiro; miniaturas depois, em lotes via App.setThumbs.
        A interface tambem pede (Bridge.thumbs) exatamente o que esta na tela,
        incluindo favoritos, fixados, grandes e duplicados. */
    private void sendThumbsAsync(List<File> files) {
        // Pre-busca so do comeco da lista, para nao entupir a fila com
        // pastas anteriores quando Pedro navega rapido.
        requestThumbs(new ArrayList<>(files.subList(0, Math.min(90, files.size()))));
    }
    private void requestThumbs(List<File> files) {
        final List<File> todo = new ArrayList<>();
        for (File f : files) {
            if (f == null || f.isDirectory()) continue;
            if (thumbInFlight.add(f.getAbsolutePath())) todo.add(f);
        }
        if (todo.isEmpty()) return;
        thumbExec.execute(() -> {
            JSONObject batch = new JSONObject();
            int sent = 0;
            try {
                for (File f : todo) {
                    String t = null;
                    try { t = thumbOf(f); } catch (Exception ignored) {}
                    try { batch.put(f.getAbsolutePath(), t != null ? t : ""); } catch (Exception ignored) {}
                    thumbInFlight.remove(f.getAbsolutePath());
                    if (++sent % 10 == 0) { js("App.setThumbs(" + batch.toString() + ")"); batch = new JSONObject(); }
                }
                if (batch.length() > 0) js("App.setThumbs(" + batch.toString() + ")");
            } catch (Exception ignored) {
            } finally {
                for (File f : todo) thumbInFlight.remove(f.getAbsolutePath());
            }
        });
    }
    private String thumbOf(File f) { return thumbOf(f, f.getName()); }
    private String thumbOf(File f, String nameForKind) {
        if (!f.isFile()) return null;
        String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified() + "|" + extOf(nameForKind);
        String cached = thumbCache.get(key);
        if (cached != null) return cached.isEmpty() ? null : cached;
        String result = null;
        try { result = makeThumb(f, nameForKind); } catch (Exception ignored) {}
        thumbCache.put(key, result != null ? result : "");
        return result;
    }
    private String makeThumb(File f, String nameForKind) throws Exception {
        String k = kindOf(nameForKind), e = extOf(nameForKind);
        Bitmap bmp = null;
        if (k.equals("apk")) return apkIcon(f, e);
        else if (k.equals("image")) bmp = imageThumb(f);
        else if (k.equals("video")) bmp = videoThumb(f);
        else if (k.equals("audio")) bmp = audioThumb(f);
        else if (k.equals("doc")) bmp = docThumb(f, e);
        else if (k.equals("zip")) bmp = zipThumb(f, e);
        else {
            // Extensao desconhecida: tenta pelo conteudo (foto/PDF sem extensao certa).
            bmp = imageThumb(f);
            if (bmp == null) bmp = pdfThumb(f);
        }
        if (bmp == null) return null;
        return encodeThumb(bmp);
    }
    private String encodeThumb(Bitmap bmp) {
        bmp = scaleMax(bmp, 192);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (bmp.hasAlpha()) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            return "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        }
        bmp.compress(Bitmap.CompressFormat.JPEG, 75, bos);
        return "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
    }
    private static Bitmap scaleMax(Bitmap bmp, int max) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= max && h <= max) return bmp;
        float r = Math.min((float) max / w, (float) max / h);
        return Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * r)), Math.max(1, Math.round(h * r)), true);
    }
    private static Bitmap transform(Bitmap bmp, float degrees, boolean flipH) {
        if (degrees == 0 && !flipH) return bmp;
        Matrix m = new Matrix();
        if (flipH) m.postScale(-1, 1);
        if (degrees != 0) m.postRotate(degrees);
        return Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
    }
    /** Foto com orientacao EXIF aplicada (foto em pe nao aparece deitada). */
    private Bitmap imageThumb(File f) {
        Bitmap bmp = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth > 0) {
                int sample = 1;
                while (o.outWidth / sample > 384 || o.outHeight / sample > 384) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
            }
        } catch (Exception ignored) {}
        if (bmp != null) {
            try {
                int ori = new ExifInterface(f.getAbsolutePath())
                        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                switch (ori) {
                    case ExifInterface.ORIENTATION_ROTATE_90: return transform(bmp, 90, false);
                    case ExifInterface.ORIENTATION_ROTATE_180: return transform(bmp, 180, false);
                    case ExifInterface.ORIENTATION_ROTATE_270: return transform(bmp, 270, false);
                    case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: return transform(bmp, 0, true);
                    case ExifInterface.ORIENTATION_FLIP_VERTICAL: return transform(bmp, 180, true);
                    case ExifInterface.ORIENTATION_TRANSPOSE: return transform(bmp, 270, true);
                    case ExifInterface.ORIENTATION_TRANSVERSE: return transform(bmp, 90, true);
                    default: return bmp;
                }
            } catch (Exception ignored) { return bmp; }
        }
        // HEIC/HEIF/AVIF/DNG que o BitmapFactory nao abriu: ImageDecoder
        // (ja aplica a orientacao EXIF ao decodificar).
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(f);
                return ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    int sample = 1;
                    while (w / sample > 384 || h / sample > 384) sample *= 2;
                    if (sample > 1) decoder.setTargetSampleSize(sample);
                });
            } catch (Exception ignored) {}
        }
        return null;
    }
    private Bitmap videoThumb(File f) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            long durMs = 0;
            try { durMs = Long.parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)); }
            catch (Exception ignored) {}
            long[] times = {1000000, 0, durMs * 500};
            Bitmap bmp = null;
            for (long t : times) {
                if (t < 0) continue;
                bmp = mmr.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (bmp != null) break;
            }
            if (bmp == null) return null;
            int rot = 0;
            try { rot = Integer.parseInt(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)); }
            catch (Exception ignored) {}
            if (rot == 90 || rot == 180 || rot == 270) bmp = transform(bmp, rot, false);
            return bmp;
        } catch (Exception e) {
            return null;
        } finally { try { mmr.release(); } catch (Exception ignored) {} }
    }
    private Bitmap audioThumb(File f) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            byte[] art = mmr.getEmbeddedPicture();
            if (art == null) return null;
            return BitmapFactory.decodeByteArray(art, 0, art.length);
        } catch (Exception e) {
            return null;
        } finally { try { mmr.release(); } catch (Exception ignored) {} }
    }
    private Bitmap docThumb(File f, String e) throws Exception {
        if (e.equals("pdf")) return pdfThumb(f);
        if ((" docx xlsx pptx odt ods odp epub ").contains(" " + e + " ")) return zipImageThumb(f, true);
        if ((" txt md csv log ").contains(" " + e + " ")) return textThumb(f);
        return null;
    }
    private Bitmap pdfThumb(File f) {
        ParcelFileDescriptor fd = null;
        PdfRenderer renderer = null;
        try {
            fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(fd);
            if (renderer.getPageCount() < 1) return null;
            PdfRenderer.Page page = renderer.openPage(0);
            int w = 192, h = Math.max(1, Math.min(256, page.getHeight() * w / Math.max(1, page.getWidth())));
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            page.close();
            return bmp;
        } catch (Exception e) {
            return null;
        } finally {
            try { if (renderer != null) renderer.close(); } catch (Exception ignored) {}
            try { if (fd != null) fd.close(); } catch (Exception ignored) {}
        }
    }
    private Bitmap textThumb(File f) {
        try {
            byte[] buf = new byte[4096];
            int n;
            try (InputStream in = new FileInputStream(f)) { n = in.read(buf); }
            if (n <= 0) return null;
            String text = new String(buf, 0, n, "UTF-8");
            Bitmap bmp = Bitmap.createBitmap(192, 256, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            Canvas canvas = new Canvas(bmp);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0xFF333333);
            paint.setTextSize(11f);
            int y = 22, lines = 0;
            for (String raw : text.split("\n")) {
                String line = raw.replace("\t", "  ").trim();
                while (line.length() > 30 && lines < 18) {
                    canvas.drawText(line.substring(0, 30), 10, y, paint);
                    line = line.substring(30); y += 14; lines++;
                }
                if (lines >= 18) break;
                canvas.drawText(line, 10, y, paint);
                y += 14; lines++;
            }
            return bmp;
        } catch (Exception e) { return null; }
    }
    private Bitmap zipThumb(File f, String e) throws Exception {
        if (!e.equals("zip")) return null;
        return zipImageThumb(f, false);
    }
    /** Capa/miniatura dentro de docx/xlsx/pptx/odt/epub/zip. */
    private Bitmap zipImageThumb(File f, boolean docOnly) {
        java.util.zip.ZipFile zip = null;
        try {
            zip = new java.util.zip.ZipFile(f);
            ZipEntry best = null;
            int bestScore = -1;
            Enumeration<? extends ZipEntry> en = zip.entries();
            int seen = 0;
            while (en.hasMoreElements() && seen++ < 2000) {
                ZipEntry entry = en.nextElement();
                String name = entry.getName().toLowerCase();
                String ext = extOf(name);
                if (!(" jpg jpeg png webp gif bmp ").contains(" " + ext + " ")) continue;
                if (entry.getSize() > 12 * 1024 * 1024) continue;
                int score = 0;
                if (name.contains("thumbnail")) score = 4;
                else if (name.contains("cover")) score = 3;
                else if (name.startsWith("docprops/") || name.startsWith("thumbnails/")) score = 2;
                else if (!docOnly) score = 1;
                else continue;
                if (score > bestScore) { bestScore = score; best = entry; }
            }
            if (best == null) return null;
            try (InputStream in = zip.getInputStream(best)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                    if (bos.size() > 12 * 1024 * 1024) return null;
                }
                byte[] bytes = bos.toByteArray();
                Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bmp == null) return null;
                // Capa de epub/documento pode ter EXIF tambem.
                try {
                    int ori = new ExifInterface(new java.io.ByteArrayInputStream(bytes))
                            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    if (ori == ExifInterface.ORIENTATION_ROTATE_90) bmp = transform(bmp, 90, false);
                    else if (ori == ExifInterface.ORIENTATION_ROTATE_180) bmp = transform(bmp, 180, false);
                    else if (ori == ExifInterface.ORIENTATION_ROTATE_270) bmp = transform(bmp, 270, false);
                } catch (Exception ignored) {}
                return bmp;
            }
        } catch (Exception e) {
            return null;
        } finally { try { if (zip != null) zip.close(); } catch (Exception ignored) {} }
    }

    /** Ícone verdadeiro do aplicativo dentro do .apk/.apks/.xapk, com cache. */
    private String apkIcon(File f, String e) {
        if (e.equals("apks") || e.equals("xapk")) {
            File tmp = null;
            java.util.zip.ZipFile zip = null;
            try {
                zip = new java.util.zip.ZipFile(f);
                ZipEntry best = null;
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    ZipEntry entry = en.nextElement();
                    String name = entry.getName().toLowerCase();
                    if (!name.endsWith(".apk")) continue;
                    if (name.equals("base.apk") || best == null || entry.getSize() > best.getSize()) best = entry;
                    if (name.equals("base.apk")) break;
                }
                if (best == null) return null;
                tmp = File.createTempFile("hfile-apk", ".apk", getCacheDir());
                try (InputStream in = zip.getInputStream(best);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                }
                return apkIconFile(tmp);
            } catch (Exception ignored) {
                return null;
            } finally {
                try { if (zip != null) zip.close(); } catch (Exception ignored) {}
                if (tmp != null) tmp.delete();
            }
        }
        return apkIconFile(f);
    }
    private String apkIconFile(File f) {
        String key = f.getAbsolutePath() + ":" + f.length() + ":" + f.lastModified();
        String cached = iconCache.get(key);
        if (cached != null) return cached.isEmpty() ? null : cached;
        String result = null;
        try {
            PackageManager pm = getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (pi != null && pi.applicationInfo != null) {
                ApplicationInfo ai = pi.applicationInfo;
                ai.sourceDir = f.getAbsolutePath();
                ai.publicSourceDir = f.getAbsolutePath();
                Drawable icon = ai.loadIcon(pm);
                if (icon != null) {
                    int size = 96;
                    Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(bmp);
                    icon.setBounds(0, 0, size, size);
                    icon.draw(canvas);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
                    result = "data:image/png;base64,"
                            + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                }
            }
        } catch (Exception ignored) {}
        iconCache.put(key, result != null ? result : "");
        return result;
    }

    // ---------- lixeira ----------
    private File trashDir() {
        File d = new File(getFilesDir(), "lixeira");
        d.mkdirs();
        return d;
    }
    private List<JSONObject> trashEntries() {
        List<JSONObject> out = new ArrayList<>();
        File[] dirs = trashDir().listFiles();
        if (dirs != null) for (File d : dirs) {
            try {
                File meta = new File(d, "meta.json");
                if (!meta.exists()) continue;
                byte[] buf = new byte[(int) meta.length()];
                try (InputStream in = new FileInputStream(meta)) { int r = in.read(buf); }
                JSONObject o = new JSONObject(new String(buf, "UTF-8"));
                o.put("_dir", d.getAbsolutePath());
                out.add(o);
            } catch (Exception ignored) {}
        }
        Collections.sort(out, (a, b) -> Long.compare(b.optLong("deletedAt"), a.optLong("deletedAt")));
        return out;
    }
    private void purgeOldTrash() {
        long now = System.currentTimeMillis();
        for (JSONObject o : trashEntries())
            if (now - o.optLong("deletedAt") > TRASH_MAX_AGE)
                deleteRec(new File(o.optString("_dir")));
    }
    private void sendTrash() {
        purgeOldTrash();
        JSONArray a = new JSONArray();
        for (JSONObject o : trashEntries()) {
            JSONObject i = new JSONObject();
            try {
                i.put("id", o.optString("id", new File(o.optString("_dir")).getName()));
                i.put("name", o.optString("name"));
                i.put("path", o.optString("originalPath"));
                i.put("isDir", o.optBoolean("isDir"));
                i.put("size", o.optLong("size"));
                i.put("modified", o.optLong("modified"));
                i.put("deletedAt", o.optLong("deletedAt"));
                File payload = new File(o.optString("_dir"), "payload");
                if (!o.optBoolean("isDir") && payload.exists()) {
                    String t = thumbOf(payload, o.optString("name"));
                    if (t != null) i.put("thumb", t);
                }
            } catch (Exception ignored) {}
            a.put(i);
        }
        js("App.setTrash(" + a.toString() + ")");
    }

    public class Bridge {
        @JavascriptInterface
        public void ready() {
            sendCachedAnalysis(); // analise pronta na hora, sem espera
            bg.execute(() -> {
                sendVolumesAndCounts();
                sendFoldersAndRecents();
                sendTrash(); // contagem/tamanho da lixeira no cartão da Início
            });
            analyzeAsync(true);
        }
        private void sendVolumesAndCounts() {
            try {
                List<File> all = scanCommon(Integer.MAX_VALUE);
                Map<String, Long> typeBytes = new LinkedHashMap<>();
                Map<String, Integer> counts = new HashMap<>();
                for (File f : all) {
                    String k = kindOf(f.getName());
                    typeBytes.put(k, (typeBytes.containsKey(k) ? typeBytes.get(k) : 0L) + f.length());
                    counts.put(k, (counts.containsKey(k) ? counts.get(k) : 0) + 1);
                }
                JSONArray vols = new JSONArray();
                File primary = Environment.getExternalStorageDirectory();
                vols.put(volumeJson("Armazenamento interno", primary, typeBytes));
                File[] ext = getExternalFilesDirs(null);
                if (ext != null) for (int i = 1; i < ext.length; i++) {
                    if (ext[i] == null) continue;
                    String p = ext[i].getAbsolutePath();
                    int idx = p.indexOf("/Android/data");
                    if (idx <= 0) continue;
                    File root = new File(p.substring(0, idx));
                    if (root.getAbsolutePath().equals(primary.getAbsolutePath())) continue;
                    vols.put(volumeJson("Cartão SD", root, null));
                }
                js("App.setVolumes(" + vols.toString() + ")");
                JSONObject c = new JSONObject();
                for (Map.Entry<String, Integer> e : counts.entrySet()) c.put(e.getKey(), e.getValue());
                js("App.setCounts(" + c.toString() + ")");
            } catch (Exception ignored) {}
        }
        private JSONObject volumeJson(String name, File root, Map<String, Long> types) throws Exception {
            StatFs st = new StatFs(root.getAbsolutePath());
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("path", root.getAbsolutePath());
            o.put("total", st.getTotalBytes());
            o.put("free", st.getAvailableBytes());
            if (types != null) {
                JSONObject t = new JSONObject();
                for (Map.Entry<String, Long> e : types.entrySet()) t.put(e.getKey(), e.getValue());
                o.put("types", t);
            }
            return o;
        }
        private void sendFoldersAndRecents() {
            String root = Environment.getExternalStorageDirectory().getAbsolutePath();
            List<File> folders = new ArrayList<>();
            for (String d : new String[]{"Download", "DCIM", "Pictures", "Movies", "Music", "Documents"}) {
                File f = new File(root, d);
                if (f.isDirectory()) folders.add(f);
            }
            js("App.setFolders(" + itemsJson(folders, false).toString() + ")");
            List<File> all = scanCommon(Integer.MAX_VALUE);
            Collections.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            List<File> rec = all.subList(0, Math.min(30, all.size()));
            js("App.setRecents(" + itemsJson(rec, false).toString() + ")");
            sendThumbsAsync(rec);
        }

        /** Interface pede miniatura do que esta na tela (lista, grade,
            recentes, busca, tipos, favoritos, fixados, grandes, duplicados). */
        @JavascriptInterface
        public void thumbs(final String jsonPaths) {
            List<File> files = parsePaths(jsonPaths);
            requestThumbs(files);
        }

        @JavascriptInterface
        public void requestPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                } else {
                    toast("Acesso aos arquivos já permitido.");
                }
            });
        }

        @JavascriptInterface
        public boolean isSystemLight() {
            return MainActivity.this.isSystemLight();
        }

        @JavascriptInterface
        public void theme(final boolean dark) {
            runOnUiThread(() -> {
                View decor = getWindow().getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (dark) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                decor.setSystemUiVisibility(flags);
            });
        }

        @JavascriptInterface
        public void list(final String path) {
            listExec.execute(() -> {
                List<File> items = new ArrayList<>();
                if (path.startsWith("type:")) {
                    String type = path.substring(5);
                    for (File f : scanCommon(Integer.MAX_VALUE))
                        if (kindOf(f.getName()).equals(type)) items.add(f);
                    Collections.sort(items, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                } else {
                    File dir = new File(path);
                    File[] files = dir.listFiles();
                    if (files != null) items.addAll(Arrays.asList(files));
                    Collections.sort(items, (a, b) -> {
                        if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    });
                }
                js("App.setListing(" + JSONObject.quote(path) + "," + itemsJson(items, false).toString() + ")");
                sendThumbsAsync(items);
            });
        }

        @JavascriptInterface
        public void search(final String text, final String type) {
            bg.execute(() -> {
                String q = text.toLowerCase();
                List<File> found = new ArrayList<>();
                List<File> roots = new ArrayList<>();
                roots.add(Environment.getExternalStorageDirectory());
                File[] ext = getExternalFilesDirs(null);
                if (ext != null) for (int i = 1; i < ext.length; i++) {
                    if (ext[i] == null) continue;
                    String p = ext[i].getAbsolutePath();
                    int idx = p.indexOf("/Android/data");
                    if (idx > 0) roots.add(new File(p.substring(0, idx)));
                }
                for (File root : roots) searchRec(root, q, type, found, new int[]{0});
                Collections.sort(found, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                js("App.setResults(" + JSONObject.quote(text) + "," + JSONObject.quote(type) + ","
                        + itemsJson(found, false).toString() + ")");
                sendThumbsAsync(found);
            });
        }
        private void searchRec(File dir, String q, String type, List<File> out, int[] visited) {
            
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                visited[0]++;
                String name = f.getName();
                if (name.startsWith(".")) continue;
                boolean matchName = q.isEmpty() || name.toLowerCase().contains(q);
                boolean matchType = type.isEmpty() || (!f.isDirectory() && kindOf(name).equals(type));
                if (matchName && matchType && (type.isEmpty() || !f.isDirectory())) out.add(f);
                if (f.isDirectory()) {
                    String p = f.getAbsolutePath();
                    if (p.contains("/Android/data") || p.contains("/Android/obb")) continue;
                    searchRec(f, q, type, out, visited);
                }
                
            }
        }

        @JavascriptInterface
        public void analyze() {
            // Chamado ao entrar na aba Analisar: usa o cache se estiver
            // fresco; senão atualiza em segundo plano com progresso discreto.
            sendCachedAnalysis();
            if (System.currentTimeMillis() - lastAnalysisAt > 60000) analyzeAsync(false);
        }
        private File analysisCacheFile() { return new File(getFilesDir(), "analise-v24.json"); }
        private void sendCachedAnalysis() {
            {
                try {
                    File c = analysisCacheFile();
                    if (!c.exists()) return;
                    byte[] buf = new byte[(int) c.length()];
                    try (InputStream in = new FileInputStream(c)) {
                        int off = 0, r;
                        while (off < buf.length && (r = in.read(buf, off, buf.length - off)) > 0) off += r;
                    }
                    String json = new String(buf, "UTF-8");
                    new JSONObject(json); // valida antes de mandar
                    if (lastAnalysisAt == 0) lastAnalysisAt = c.lastModified();
                    js("App.setAnalysis(" + json + ")");
                } catch (Exception ignored) {}
            }
        }
        private void analyzeAsync(boolean force) {
            if (!force && System.currentTimeMillis() - lastAnalysisAt < 30000) return;
            if (!analyzing.compareAndSet(false, true)) return;
            js("App.setAnalyzing&&App.setAnalyzing(true)");
            bg.execute(() -> {
                try {
                    List<File> all = scanCommon(Integer.MAX_VALUE);
                    Map<String, Long> types = new LinkedHashMap<>();
                    for (File f : all) {
                        String k = kindOf(f.getName());
                        types.put(k, (types.containsKey(k) ? types.get(k) : 0L) + f.length());
                    }
                    List<File> large = new ArrayList<>(all);
                    Collections.sort(large, (a, b) -> Long.compare(b.length(), a.length()));
                    Map<Long, List<File>> bySize = new HashMap<>();
                    for (File f : all) if (f.length() > 0) {
                        List<File> g = bySize.get(f.length());
                        if (g == null) { g = new ArrayList<>(); bySize.put(f.length(), g); }
                        g.add(f);
                    }
                    JSONArray dups = new JSONArray();
                    int groups = 0;
                    for (List<File> g : bySize.values()) {
                        if (g.size() < 2 || groups >= 30) continue;
                        Map<String, List<File>> byHash = new HashMap<>();
                        for (File f : g) {
                            String h = hashOf(f);
                            if (h == null) continue;
                            List<File> hg = byHash.get(h);
                            if (hg == null) { hg = new ArrayList<>(); byHash.put(h, hg); }
                            hg.add(f);
                        }
                        for (List<File> hg : byHash.values())
                            if (hg.size() > 1 && groups < 30) { dups.put(itemsJson(hg, false)); groups++; }
                    }
                    JSONObject out = new JSONObject();
                    JSONObject t = new JSONObject();
                    for (Map.Entry<String, Long> e : types.entrySet()) t.put(e.getKey(), e.getValue());
                    out.put("types", t);
                    out.put("large", itemsJson(large.subList(0, Math.min(20, large.size())), false));
                    out.put("duplicates", dups);
                    out.put("at", System.currentTimeMillis());
                    lastAnalysisAt = System.currentTimeMillis();
                    try (OutputStream os = new FileOutputStream(analysisCacheFile())) {
                        os.write(out.toString().getBytes("UTF-8"));
                    } catch (Exception ignored) {}
                    js("App.setAnalysis(" + out.toString() + ")");
                } catch (Exception ignored) {
                } finally {
                    analyzing.set(false);
                    js("App.setAnalyzing&&App.setAnalyzing(false)");
                }
            });
        }
        private String hashOf(File f) {
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    byte[] buf = new byte[65536];
                    int r, total = 0;
                    while ((r = in.read(buf)) > 0 && total < 4 * 1024 * 1024) { md.update(buf, 0, r); total += r; }
                }
                StringBuilder sb = new StringBuilder();
                for (byte b : md.digest()) sb.append(String.format("%02x", b));
                return sb.toString() + ":" + f.length();
            } catch (Exception e) { return null; }
        }

        @JavascriptInterface
        public void open(final String path) {
            runOnUiThread(() -> {
                try {
                    File f = new File(path);
                    // APK vai direto para a tela de instalar do Android.
                    if (extOf(f.getName()).equals("apk")) { installApk(f); return; }
                    String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extOf(f.getName()));
                    if (mime == null) mime = "*/*";
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(uriFor(f), mime);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(intent, "Abrir com"));
                } catch (Exception e) {
                    toast("Nenhum aplicativo encontrado para abrir este arquivo.");
                }
            });
        }
        private void installApk(File f) {
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Permitir instalar aplicativos")
                        .setMessage("Para instalar este aplicativo, o Android pede uma liberação: "
                                + "na tela que abrir, ative \"Permitir desta fonte\" para o H Files. "
                                + "Depois volte e toque no APK de novo.")
                        .setPositiveButton("Liberar", (d, w) -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) { toast("Não foi possível abrir as Configurações."); }
                        })
                        .setNegativeButton("Agora não", (d, w) -> d.dismiss())
                        .show();
                return;
            }
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uriFor(f), "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) {
                toast("Não foi possível abrir a tela de instalação.");
            }
        }

        // ----- ponte nova do visualizador (sincrono, como o HTML pede) -----
        @JavascriptInterface
        public String fileUrl(final String path) {
            return "https://hfile.local" + Uri.encode(path, "/");
        }
        @JavascriptInterface
        public int pdfPages(final String path) {
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(
                    new File(path), ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(fd)) {
                return renderer.getPageCount();
            } catch (Exception e) { return 0; }
        }
        @JavascriptInterface
        public String pdfPageUrl(final String path, final int page) {
            return "https://hfile.local/pdf/" + page + Uri.encode(path, "/");
        }
        @JavascriptInterface
        public String readText(final String path) {
            try {
                File f = new File(path);
                int cap = 512 * 1024;
                byte[] buf = new byte[(int) Math.min(f.length(), cap)];
                int n = 0;
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    int r;
                    while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
                }
                String text = new String(buf, 0, n, "UTF-8");
                if (f.length() > cap) text += "\n\n[Texto cortado: arquivo muito grande para mostrar inteiro.]";
                return text;
            } catch (Exception e) {
                return "Não foi possível ler este arquivo.";
            }
        }
        @JavascriptInterface
        public void folderInfo(final String path) {
            bg.execute(() -> {
                long size = 0, files = 0, folders = 0;
                java.util.ArrayDeque<File> stack = new java.util.ArrayDeque<>();
                File root = new File(path);
                File[] kids = root.listFiles();
                if (kids != null) for (File k : kids) stack.push(k);
                while (!stack.isEmpty()) {
                    File f = stack.pop();
                    if (f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
                        folders++;
                        File[] ks = f.listFiles();
                        if (ks != null) for (File k : ks) stack.push(k);
                    } else if (f.isFile()) { files++; size += f.length(); }
                }
                try {
                    JSONObject o = new JSONObject();
                    o.put("size", size); o.put("files", files); o.put("folders", folders);
                    js("App.setFolderInfo(" + JSONObject.quote(path) + "," + o.toString() + ")");
                } catch (Exception ignored) {}
            });
        }
        @JavascriptInterface
        public void install(final String path) {
            runOnUiThread(() -> installApk(new File(path)));
        }
        @JavascriptInterface
        public void openWith(final String path) { open(path); }
        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("caminho", text));
                } catch (Exception ignored) {}
            });
        }
        private Uri uriFor(File f) {
            return Uri.parse("content://br.com.pedro.arquivos.fileprovider" + Uri.encode(f.getAbsolutePath(), "/"));
        }

        @JavascriptInterface
        public void share(final String jsonPaths) {
            runOnUiThread(() -> {
                try {
                    List<File> files = parsePaths(jsonPaths);
                    ArrayList<Uri> uris = new ArrayList<>();
                    for (File f : files) if (!f.isDirectory()) uris.add(uriFor(f));
                    if (uris.isEmpty()) { toast("Pastas não podem ser compartilhadas diretamente."); return; }
                    Intent intent;
                    if (uris.size() == 1) {
                        intent = new Intent(Intent.ACTION_SEND);
                        intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extOf(files.get(0).getName()));
                        intent.setType(mime != null ? mime : "*/*");
                    } else {
                        intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                        intent.setType("*/*");
                    }
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(intent, "Compartilhar"));
                } catch (Exception e) {
                    toast("Não foi possível compartilhar.");
                }
            });
        }

        @JavascriptInterface
        public void mkdir(final String folder, final String name) {
            bg.execute(() -> {
                File d = new File(folder, name);
                if (d.exists()) toast("Já existe um item com esse nome.");
                else if (d.mkdirs()) { toast("Pasta criada."); refresh(); }
                else toast("Não foi possível criar a pasta. Verifique o acesso aos arquivos.");
            });
        }

        @JavascriptInterface
        public void rename(final String path, final String newName) {
            bg.execute(() -> {
                File src = new File(path);
                File dest = new File(src.getParentFile(), newName);
                if (!src.exists()) { toast("Item não encontrado."); return; }
                if (dest.exists() && !dest.getAbsolutePath().equals(src.getAbsolutePath())) {
                    toast("Já existe um item com esse nome."); return;
                }
                try {
                    if (moveVerified(src, dest)) refresh();
                    else toast("Não foi possível renomear.");
                } catch (Exception e) { toast("Não foi possível renomear: " + e.getMessage()); }
            });
        }

        @JavascriptInterface
        public void copy(final String jsonPaths, final String destFolder) { copyMove(jsonPaths, destFolder, false); }
        @JavascriptInterface
        public void move(final String jsonPaths, final String destFolder) { copyMove(jsonPaths, destFolder, true); }
        private void copyMove(final String jsonPaths, final String destFolder, final boolean move) {
            bg.execute(() -> {
                File destDir = new File(destFolder);
                int ok = 0, fail = 0;
                JSONArray pairs = new JSONArray();
                for (File src : parsePaths(jsonPaths)) {
                    try {
                        if (!src.exists()) { fail++; continue; }
                        if (src.isDirectory() && (destDir.getAbsolutePath() + "/")
                                .startsWith(src.getAbsolutePath() + "/")) { fail++; continue; }
                        if (src.getParentFile() != null
                                && src.getParentFile().getAbsolutePath().equals(destDir.getAbsolutePath())
                                && move) { ok++; continue; }
                        File dest = unique(new File(destDir, src.getName()));
                        boolean done = move ? moveVerified(src, dest) : copyVerified(src, dest);
                        if (done) {
                            ok++;
                            if (move) {
                                JSONObject p = new JSONObject();
                                p.put("from", src.getAbsolutePath());
                                p.put("to", dest.getAbsolutePath());
                                pairs.put(p);
                            }
                        } else fail++;
                    } catch (Exception e) { fail++; }
                }
                String msg = (move ? "Movidos: " : "Copiados: ") + ok + (fail > 0 ? " · Falharam: " + fail : "");
                if (move && pairs.length() > 0) {
                    try {
                        JSONObject u = new JSONObject();
                        u.put("type", "move");
                        u.put("moves", pairs);
                        js("App.canUndo(" + u.toString() + ")");
                    } catch (Exception e) { toast(msg); }
                } else toast(msg);
                refresh();
            });
        }

        /** Desfazer mover: volta cada item ao lugar original, com cópia verificada. */
        @JavascriptInterface
        public void undoMove(final String jsonPairs) {
            bg.execute(() -> {
                int ok = 0, fail = 0;
                try {
                    JSONArray pairs = new JSONArray(jsonPairs);
                    for (int i = 0; i < pairs.length(); i++) {
                        JSONObject p = pairs.getJSONObject(i);
                        File to = new File(p.optString("from"));   // lugar original
                        File from = new File(p.optString("to"));   // onde esta agora
                        try {
                            if (!from.exists()) { fail++; continue; }
                            if (to.getParentFile() != null) to.getParentFile().mkdirs();
                            if (to.exists()) to = unique(to);
                            if (moveVerified(from, to)) ok++; else fail++;
                        } catch (Exception e) { fail++; }
                    }
                } catch (Exception ignored) {}
                toast("Desfeito: " + ok + (fail > 0 ? " · Falharam: " + fail : ""));
                refresh();
            });
        }

        /** Tamanho real de pasta(s)/arquivo(s), calculado em segundo plano. */
        @JavascriptInterface
        public void details(final String jsonPaths) {
            bg.execute(() -> {
                long size = 0, files = 0, dirs = 0;
                java.util.ArrayDeque<File> stack = new java.util.ArrayDeque<>();
                for (File f : parsePaths(jsonPaths)) stack.push(f);
                while (!stack.isEmpty()) {
                    File f = stack.pop();
                    if (f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
                        dirs++;
                        File[] kids = f.listFiles();
                        if (kids != null) for (File k : kids) stack.push(k);
                    } else if (f.isFile()) {
                        files++;
                        size += f.length();
                    }
                }
                try {
                    JSONObject o = new JSONObject();
                    o.put("size", size);
                    o.put("files", files);
                    o.put("dirs", dirs);
                    js("App.setDetails(" + o.toString() + ")");
                } catch (Exception ignored) {}
            });
        }

        // ----- lixeira -----
        @JavascriptInterface
        public void trash(final String jsonPaths) {
            bg.execute(() -> {
                int ok = 0, fail = 0;
                JSONArray ids = new JSONArray();
                for (File src : parsePaths(jsonPaths)) {
                    try {
                        if (!src.exists()) { fail++; continue; }
                        String id = UUID.randomUUID().toString(); // id unico, nunca pelo nome/caminho
                        File entry = new File(trashDir(), id);
                        entry.mkdirs();
                        File payload = new File(entry, "payload");
                        long size = dirSize(src);
                        long modified = src.lastModified();
                        boolean isDir = src.isDirectory();
                        String name = src.getName();
                        String original = src.getAbsolutePath();
                        if (!moveVerified(src, payload)) { deleteRec(entry); fail++; continue; }
                        JSONObject meta = new JSONObject();
                        meta.put("id", id);
                        meta.put("name", name);
                        meta.put("originalPath", original);
                        meta.put("isDir", isDir);
                        meta.put("size", size);
                        meta.put("modified", modified);
                        meta.put("deletedAt", System.currentTimeMillis());
                        try (OutputStream out = new FileOutputStream(new File(entry, "meta.json"))) {
                            out.write(meta.toString().getBytes("UTF-8"));
                        }
                        ids.put(id);
                        ok++;
                    } catch (Exception e) { fail++; }
                }
                String msg = "Movidos para a lixeira: " + ok + (fail > 0 ? " · Falharam: " + fail : "");
                if (ids.length() > 0) {
                    try {
                        JSONObject u = new JSONObject();
                        u.put("type", "trash");
                        u.put("ids", ids); // so os ids DESTA acao: desfazer traz so a ultima
                        js("App.canUndo(" + u.toString() + ")");
                    } catch (Exception e) { toast(msg); }
                } else toast(msg);
                sendTrash();
                refresh();
            });
        }
        @JavascriptInterface
        public void listTrash() { bg.execute(() -> sendTrash()); }
        @JavascriptInterface
        public void restore(final String jsonPaths) {
            bg.execute(() -> {
                java.util.Set<String> wanted = parseIds(jsonPaths);
                int ok = 0;
                for (JSONObject o : trashEntries()) {
                    if (!wanted.contains(entryId(o))) continue;
                    try {
                        File payload = new File(o.optString("_dir"), "payload");
                        File dest = new File(o.optString("originalPath"));
                        if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                        dest = unique(dest);
                        if (moveVerified(payload, dest)) { deleteRec(new File(o.optString("_dir"))); ok++; }
                    } catch (Exception ignored) {}
                }
                toast("Restaurados: " + ok);
                sendTrash();
                refresh();
            });
        }
        @JavascriptInterface
        public void purge(final String jsonPaths) {
            bg.execute(() -> {
                java.util.Set<String> wanted = parseIds(jsonPaths);
                int ok = 0;
                for (JSONObject o : trashEntries()) {
                    if (wanted.contains(entryId(o))) {
                        deleteRec(new File(o.optString("_dir")));
                        ok++;
                    }
                }
                toast("Excluídos de vez: " + ok);
                sendTrash();
            });
        }
        @JavascriptInterface
        public void emptyTrash() {
            bg.execute(() -> {
                File[] dirs = trashDir().listFiles();
                if (dirs != null) for (File d : dirs) deleteRec(d);
                toast("Lixeira esvaziada.");
                sendTrash();
                refresh();
            });
        }

        // ----- compactar / extrair -----
        @JavascriptInterface
        public void compress(final String jsonPaths, final String destFile, final String password) {
            bg.execute(() -> {
                try {
                    List<File> files = parsePaths(jsonPaths);
                    File dest = unique(new File(destFile));
                    if (dest.getName().toLowerCase().endsWith(".7z")) compress7z(files, dest, password);
                    else compressZip(files, dest, password);
                    toast("Arquivo criado: " + dest.getName());
                    refresh();
                } catch (Exception e) {
                    toast("Não foi possível compactar: " + e.getMessage());
                }
            });
        }
        private void compressZip(List<File> files, File dest, String password) throws Exception {
            ZipParameters p = new ZipParameters();
            p.setCompressionMethod(CompressionMethod.DEFLATE);
            p.setCompressionLevel(CompressionLevel.NORMAL);
            boolean hasPw = password != null && !password.isEmpty();
            if (hasPw) {
                p.setEncryptFiles(true);
                p.setEncryptionMethod(EncryptionMethod.AES);
                p.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
            }
            try (ZipFile zip = hasPw ? new ZipFile(dest, password.toCharArray()) : new ZipFile(dest)) {
                for (File f : files) {
                    if (f.isDirectory()) zip.addFolder(f, p);
                    else zip.addFile(f, p);
                }
            }
        }
        private void compress7z(List<File> files, File dest, String password) throws Exception {
            boolean hasPw = password != null && !password.isEmpty();
            SevenZOutputFile out = hasPw
                    ? new SevenZOutputFile(dest, password.toCharArray())
                    : new SevenZOutputFile(dest);
            try {
                // Com senha: métodos padrão do SevenZOutputFile (AES-256 + LZMA2).
                // Configurar AES na mão sem AES256Options quebrava (NPE) — achado
                // no teste de ida e volta da v2.5.
                if (!hasPw) out.setContentCompression(SevenZMethod.LZMA2);
                for (File f : files) add7z(out, f, f.getName());
                out.finish();
            } finally { out.close(); }
        }
        private void add7z(SevenZOutputFile out, File f, String entryName) throws Exception {
            if (f.isDirectory()) {
                SevenZArchiveEntry e = out.createArchiveEntry(f, entryName);
                e.setDirectory(true);
                out.putArchiveEntry(e);
                out.closeArchiveEntry();
                File[] kids = f.listFiles();
                if (kids != null) for (File k : kids) add7z(out, k, entryName + "/" + k.getName());
            } else {
                SevenZArchiveEntry e = out.createArchiveEntry(f, entryName);
                out.putArchiveEntry(e);
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                }
                out.closeArchiveEntry();
            }
        }

        @JavascriptInterface
        public void extract(final String archive, final String destFolder, final String password) {
            bg.execute(() -> {
                try {
                    File src = new File(archive);
                    File destDir = new File(destFolder);
                    destDir.mkdirs();
                    String name = src.getName().toLowerCase();
                    int count;
                    if (name.endsWith(".zip")) count = extractZip(src, destDir, password);
                    else if (name.endsWith(".7z")) count = extract7z(src, destDir, password);
                    else if (name.endsWith(".rar")) count = extractRar(src, destDir, password);
                    else if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) count = extractTar(src, destDir, true);
                    else if (name.endsWith(".tar")) count = extractTar(src, destDir, false);
                    else if (name.endsWith(".gz")) count = extractGz(src, destDir);
                    else { toast("Formato não suportado."); return; }
                    toast("Extraídos " + count + " item(ns) para " + destDir.getName() + ".");
                    refresh();
                } catch (Exception e) {
                    String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                    if (msg.toLowerCase().contains("password") || msg.toLowerCase().contains("senha"))
                        toast("Senha incorreta ou arquivo protegido por senha.");
                    else toast("Não foi possível extrair: " + msg);
                }
            });
        }
        private File safeDest(File destDir, String entryName) throws Exception {
            File dest = new File(destDir, entryName);
            String canonDest = destDir.getCanonicalPath();
            if (!dest.getCanonicalPath().startsWith(canonDest + File.separator)
                    && !dest.getCanonicalPath().equals(canonDest))
                throw new Exception("Entrada insegura no arquivo: " + entryName);
            return dest;
        }
        private int extractZip(File src, File destDir, String password) throws Exception {
            boolean hasPw = password != null && !password.isEmpty();
            int count = 0;
            try (ZipFile zip = hasPw ? new ZipFile(src, password.toCharArray()) : new ZipFile(src)) {
                for (net.lingala.zip4j.model.FileHeader h : zip.getFileHeaders()) {
                    safeDest(destDir, h.getFileName());
                    count++;
                }
                zip.extractAll(destDir.getAbsolutePath());
            }
            return count;
        }
        private int extract7z(File src, File destDir, String password) throws Exception {
            boolean hasPw = password != null && !password.isEmpty();
            int count = 0;
            SevenZFile seven = hasPw
                    ? new SevenZFile(src, password.toCharArray())
                    : new SevenZFile(src);
            try {
                SevenZArchiveEntry e;
                while ((e = seven.getNextEntry()) != null) {
                    File dest = safeDest(destDir, e.getName());
                    if (e.isDirectory()) { dest.mkdirs(); continue; }
                    if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = seven.read(buf)) > 0) out.write(buf, 0, r);
                    }
                    count++;
                }
            } finally { seven.close(); }
            return count;
        }
        private int extractRar(File src, File destDir, String password) throws Exception {
            int count = 0;
            Archive archive = (password != null && !password.isEmpty())
                    ? new Archive(src, password) : new Archive(src);
            try {
                FileHeader h;
                while ((h = archive.nextFileHeader()) != null) {
                    File dest = safeDest(destDir, h.getFileName());
                    if (h.isDirectory()) { dest.mkdirs(); continue; }
                    if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                        archive.extractFile(h, out);
                    }
                    count++;
                }
            } finally { archive.close(); }
            return count;
        }
        private int extractTar(File src, File destDir, boolean gz) throws Exception {
            int count = 0;
            InputStream raw = new BufferedInputStream(new FileInputStream(src));
            if (gz) raw = new GzipCompressorInputStream(raw);
            try (TarArchiveInputStream tar = new TarArchiveInputStream(raw)) {
                TarArchiveEntry e;
                while ((e = tar.getNextEntry()) != null) {
                    File dest = safeDest(destDir, e.getName());
                    if (e.isDirectory()) { dest.mkdirs(); continue; }
                    if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = tar.read(buf)) > 0) out.write(buf, 0, r);
                    }
                    count++;
                }
            }
            return count;
        }
        private int extractGz(File src, File destDir) throws Exception {
            String name = src.getName();
            String outName = name.substring(0, name.length() - 3);
            if (outName.isEmpty()) outName = "arquivo";
            File dest = unique(new File(destDir, outName));
            try (InputStream in = new GzipCompressorInputStream(
                    new BufferedInputStream(new FileInputStream(src)));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            }
            return 1;
        }
    }
}
