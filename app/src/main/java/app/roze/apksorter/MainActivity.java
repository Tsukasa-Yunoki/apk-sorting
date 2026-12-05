package app.roze.apksorter;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * フォルダ内の APK / APKM / XAPK / APKS を、アプリ別フォルダへ移動する。
 * 入力フォルダと出力フォルダは別々に選べる (出力未選択なら入力と同じ場所に作る)。
 * 判定順 (パッケージ名は意図的に偽装される場合があるので信用しない):
 *   1. ファイル名キーワードルール (利用者が編集できる辞書)
 *   2. APKの表示名 (ラベル) を正規化したもの。バンドルは同梱メタデータ/base.apkから取る
 *   3. パッケージ名からの推定 (最後の手段)
 * 特別条件: 表示名・パッケージ名が X / Twitter 系ならフォルダ名は必ず "Twitter"。
 */
public class MainActivity extends Activity {

    private static final int REQ_INPUT = 1001;
    private static final int REQ_OUTPUT = 1002;
    private static final String PREFS = "config";

    // パッチのブランド名 (Piko / Morphe / RVX 等) 単独では決めない。
    // Piko には Instagram 版と Twitter 版があり、Morphe / RVX には YouTube 版と YouTube Music 版があるため、
    // フォルダは元アプリ名のキーワードで決める。ブランド名しか無いファイル名は表示名の判定に落ちる。
    private static final String DEFAULT_RULES =
            "youtube music=YouTube Music\n" +
            "ytm=YouTube Music\n" +
            "instagram=Instagram\n" +
            "insta=Instagram\n" +
            "twitter=Twitter\n" +
            "youtube=YouTube\n";

    private static final String OLD_DEFAULT_RULES =
            "ytmmorphe=YouTube Music\n" +
            "youtube music=YouTube Music\n" +
            "piko=Twitter\n" +
            "twitter=Twitter\n";

    private TextView folderPathText, outputPathText, statusText, resultText;
    private EditText rulesText;
    private CheckBox scanSubCheck;
    private ProgressBar progressBar;
    private Button btnRun;

    private Uri folderUri, outputUri;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile boolean running = false;

    private static final class DocEntry {
        String id, name, mime;
        long size;
    }

    private static final class Target {
        DocEntry entry;
        String parentId;
    }

    private static final class ApkInfo {
        String label, pkg, version;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        folderPathText = findViewById(R.id.folderPathText);
        outputPathText = findViewById(R.id.outputPathText);
        statusText = findViewById(R.id.statusText);
        resultText = findViewById(R.id.resultText);
        rulesText = findViewById(R.id.rulesText);
        scanSubCheck = findViewById(R.id.scanSubCheck);
        progressBar = findViewById(R.id.progressBar);
        btnRun = findViewById(R.id.btnRun);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String savedUri = prefs.getString("folderUri", null);
        if (savedUri != null) {
            folderUri = Uri.parse(savedUri);
            folderPathText.setText(displayNameOf(folderUri));
        }
        String savedOut = prefs.getString("outputUri", null);
        if (savedOut != null) {
            outputUri = Uri.parse(savedOut);
            outputPathText.setText(displayNameOf(outputUri));
        }
        scanSubCheck.setChecked(prefs.getBoolean("scanSub", false));

        String savedRules = prefs.getString("rules", DEFAULT_RULES);
        if (OLD_DEFAULT_RULES.equals(savedRules)) {
            // v1.0.0の既定ルール (piko=Twitter が誤判定する) を使っていた場合は新しい既定へ差し替える
            savedRules = DEFAULT_RULES;
            prefs.edit().putString("rules", DEFAULT_RULES).apply();
        }
        rulesText.setText(savedRules);

        findViewById(R.id.btnPickFolder).setOnClickListener(v -> pickFolder(REQ_INPUT));
        findViewById(R.id.btnPickOutput).setOnClickListener(v -> pickFolder(REQ_OUTPUT));
        findViewById(R.id.btnClearOutput).setOnClickListener(v -> {
            outputUri = null;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("outputUri").apply();
            outputPathText.setText("未選択（仕分けるフォルダと同じ場所）");
        });
        btnRun.setOnClickListener(v -> runSort());
    }

    private void pickFolder(int req) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, req);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {}
        if (requestCode == REQ_INPUT) {
            folderUri = uri;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("folderUri", uri.toString()).apply();
            folderPathText.setText(displayNameOf(folderUri));
            statusText.setText("仕分けるフォルダを選びました");
        } else if (requestCode == REQ_OUTPUT) {
            outputUri = uri;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("outputUri", uri.toString()).apply();
            outputPathText.setText(displayNameOf(outputUri));
            statusText.setText("移動先フォルダを選びました");
        }
    }

    private String displayNameOf(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            try (Cursor c = getContentResolver().query(docUri,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            }
        } catch (Exception ignored) {}
        return treeUri.toString();
    }

    private List<DocEntry> listChildren(Uri treeUri, String parentDocId) {
        List<DocEntry> out = new ArrayList<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        try (Cursor c = getContentResolver().query(childrenUri, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    DocEntry e = new DocEntry();
                    e.id = c.getString(0);
                    e.name = c.getString(1);
                    e.mime = c.getString(2);
                    e.size = c.isNull(3) ? -1 : c.getLong(3);
                    out.add(e);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private String findOrCreateDir(Uri treeUri, String parentDocId, String name) {
        for (DocEntry e : listChildren(treeUri, parentDocId)) {
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(e.mime) && name.equals(e.name)) return e.id;
        }
        try {
            Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
            Uri created = DocumentsContract.createDocument(getContentResolver(), parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR, name);
            if (created != null) return DocumentsContract.getDocumentId(created);
        } catch (Exception ignored) {}
        return null;
    }

    // ---------- 対象ファイル ----------

    private static String extensionOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".apk")) return ".apk";
        if (n.endsWith(".apkm")) return ".apkm";
        if (n.endsWith(".xapk")) return ".xapk";
        if (n.endsWith(".apks")) return ".apks";
        return null;
    }

    private static boolean isSortTarget(String name) {
        return name != null && extensionOf(name) != null;
    }

    private static String mimeOf(String name) {
        String ext = extensionOf(name);
        if (".apk".equals(ext)) return "application/vnd.android.package-archive";
        return "application/zip";
    }

    // ---------- 解析 ----------

    private boolean copyUriToFile(Uri srcUri, File dst) {
        try (InputStream in = getContentResolver().openInputStream(srcUri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null) return false;
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private ApkInfo parseApkFile(File f) {
        try {
            PackageManager pm = getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (pi == null) return null;
            ApkInfo info = new ApkInfo();
            info.pkg = pi.packageName;
            info.version = pi.versionName;
            ApplicationInfo ai = pi.applicationInfo;
            if (ai != null) {
                ai.sourceDir = f.getAbsolutePath();
                ai.publicSourceDir = f.getAbsolutePath();
                try {
                    CharSequence label = pm.getApplicationLabel(ai);
                    if (label != null) info.label = label.toString();
                } catch (Exception ignored) {}
                if (info.label != null && info.label.equals(info.pkg)) info.label = null;
            }
            return info;
        } catch (Exception ex) {
            return null;
        }
    }

    private static String firstKey(JSONObject obj, String... keys) {
        for (String k : keys) {
            String v = obj.optString(k, "");
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return null;
    }

    /** APKM / XAPK / APKS バンドル: 同梱JSON → base.apk の順で中身を特定する */
    private ApkInfo parseBundleFile(File zip) {
        try (ZipFile zf = new ZipFile(zip)) {
            // 1) メタデータJSON (XAPK: manifest.json / APKM: info.json)
            Enumeration<? extends ZipEntry> en = zf.entries();
            ZipEntry jsonEntry = null;
            ZipEntry baseEntry = null;
            ZipEntry anyApkEntry = null;
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                if (ze.isDirectory()) continue;
                String full = ze.getName();
                String base = full.substring(full.lastIndexOf('/') + 1);
                String lower = base.toLowerCase(Locale.ROOT);
                if (lower.equals("manifest.json") || lower.equals("info.json")) {
                    if (jsonEntry == null) jsonEntry = ze;
                } else if (lower.endsWith(".apk")) {
                    if (lower.equals("base.apk")) baseEntry = ze;
                    else if (anyApkEntry == null && !lower.startsWith("split") && !lower.startsWith("config.")) anyApkEntry = ze;
                    else if (anyApkEntry == null) anyApkEntry = ze;
                }
            }
            if (jsonEntry != null) {
                try (InputStream in = zf.getInputStream(jsonEntry)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    long total = 0;
                    while ((n = in.read(buf)) != -1 && total < 512 * 1024) {
                        bos.write(buf, 0, n);
                        total += n;
                    }
                    JSONObject obj = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                    ApkInfo info = new ApkInfo();
                    info.label = firstKey(obj, "name", "app_name", "appName", "title", "label");
                    info.pkg = firstKey(obj, "package_name", "pname", "package", "packageName", "pkg");
                    info.version = firstKey(obj, "version_name", "versionname", "versionName", "version");
                    if (info.label != null || info.pkg != null) return info;
                } catch (Exception ignored) {}
            }
            // 2) base.apk (無ければ代表APK) を取り出して解析
            ZipEntry target = baseEntry != null ? baseEntry : anyApkEntry;
            if (target != null) {
                File tmp = new File(getCacheDir(), "parse_inner.apk");
                try (InputStream in = zf.getInputStream(target);
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                ApkInfo info = parseApkFile(tmp);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                if (info != null) return info;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private ApkInfo parseTarget(Uri treeUri, DocEntry e) {
        boolean bundle = !".apk".equals(extensionOf(e.name));
        File tmp = new File(getCacheDir(), bundle ? "parse_bundle.zip" : "parse_tmp.apk");
        Uri srcUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, e.id);
        if (!copyUriToFile(srcUri, tmp)) return null;
        try {
            return bundle ? parseBundleFile(tmp) : parseApkFile(tmp);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    // ---------- 判定 ----------

    private static String normalizeForMatch(String s) {
        return s.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ')
                .replaceAll("\\s+", " ").trim();
    }

    private static String sanitizeFolder(String s) {
        String cleaned = s.replaceAll("[/\\\\:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private String folderFromFilename(String fileName, String rulesRaw) {
        String ext = extensionOf(fileName);
        String base = ext != null ? fileName.substring(0, fileName.length() - ext.length()) : fileName;
        String norm = normalizeForMatch(base);
        for (String line : rulesRaw.split("\n")) {
            String t = line.trim();
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String key = normalizeForMatch(t.substring(0, eq));
            String folder = sanitizeFolder(t.substring(eq + 1));
            if (!key.isEmpty() && folder != null && norm.contains(key)) return folder;
        }
        return null;
    }

    /** 表示名の正規化。X/Twitter は必ず "Twitter" フォルダに寄せる (特別条件) */
    private String folderFromLabel(String label) {
        if (label == null) return null;
        String t = label.replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) return null;
        String lower = t.toLowerCase(Locale.ROOT);
        if (lower.equals("x") || lower.equals("x hd") || lower.contains("twitter")) return "Twitter";
        if (lower.contains("youtube music") || lower.equals("yt music")) return "YouTube Music";
        if (lower.contains("youtube")) return "YouTube";
        String stripped = t.replaceAll("(?i)\\s+(morphe|revanced|rvx|piko|clone)$", "").trim();
        if (!stripped.isEmpty()) t = stripped;
        return sanitizeFolder(t);
    }

    /** パッケージ名からの推定。偽装があり得るので最後の手段だけに使う (部分一致) */
    private String folderFromPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        String p = pkg.toLowerCase(Locale.ROOT);
        if (p.contains("twitter")) return "Twitter";
        if (p.contains("instagram")) return "Instagram";
        if (p.contains("youtube") && p.contains("music")) return "YouTube Music";
        if (p.contains("youtube")) return "YouTube";
        if (p.contains("netease") || p.contains("cloudmusic")) return "NetEase";
        String[] parts = p.split("\\.");
        String last = parts[parts.length - 1];
        if (last.isEmpty()) return null;
        return sanitizeFolder(Character.toUpperCase(last.charAt(0)) + last.substring(1));
    }

    private String decideFolder(DocEntry e, ApkInfo info, String rulesRaw) {
        String byName = folderFromFilename(e.name, rulesRaw);
        if (byName != null) return byName;
        if (info != null) {
            String byLabel = folderFromLabel(info.label);
            if (byLabel != null) return byLabel;
            String byPkg = folderFromPackage(info.pkg);
            if (byPkg != null) return byPkg;
        }
        return null;
    }

    private static boolean isGenericName(String fileName) {
        String ext = extensionOf(fileName);
        String base = (ext != null ? fileName.substring(0, fileName.length() - ext.length()) : fileName)
                .toLowerCase(Locale.ROOT);
        return base.equals("base") || base.equals("app") || base.equals("download")
                || base.equals("apk") || base.equals("release") || base.equals("app-release")
                || base.equals("application");
    }

    // ---------- 実行 ----------

    private void runSort() {
        if (running) return;
        if (folderUri == null) {
            Toast.makeText(this, "先に仕分けるフォルダを選んでください", Toast.LENGTH_SHORT).show();
            return;
        }
        String rulesRaw = rulesText.getText().toString();
        boolean scanSub = scanSubCheck.isChecked();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("rules", rulesRaw).putBoolean("scanSub", scanSub).apply();
        running = true;
        btnRun.setEnabled(false);
        statusText.setText("仕分け中…");
        resultText.setText("");
        executor.execute(() -> {
            String result = doSort(rulesRaw, scanSub);
            runOnUiThread(() -> {
                running = false;
                btnRun.setEnabled(true);
                statusText.setText("完了");
                resultText.setText(result);
            });
        });
    }

    private String doSort(String rulesRaw, boolean scanSub) {
        Uri inTree = folderUri;
        Uri outTree = outputUri != null ? outputUri : folderUri;
        boolean sameTree = outTree.toString().equals(inTree.toString());
        String inRootId, outRootId;
        try {
            inRootId = DocumentsContract.getTreeDocumentId(inTree);
            outRootId = DocumentsContract.getTreeDocumentId(outTree);
        } catch (Exception ex) {
            return "フォルダを開けませんでした。選び直してください。";
        }

        // 対象収集: 直下 + (任意で) サブフォルダ1階層目
        List<Target> targets = new ArrayList<>();
        List<DocEntry> subFolders = new ArrayList<>();
        for (DocEntry e : listChildren(inTree, inRootId)) {
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(e.mime)) {
                if (scanSub) subFolders.add(e);
            } else if (isSortTarget(e.name)) {
                Target t = new Target();
                t.entry = e;
                t.parentId = inRootId;
                targets.add(t);
            }
        }
        List<DocEntry> scannedSubs = new ArrayList<>();
        if (scanSub) {
            for (DocEntry sub : subFolders) {
                if (!sameTree && sub.id.equals(outRootId)) continue; // 移動先フォルダ自体は対象外
                scannedSubs.add(sub);
                for (DocEntry e : listChildren(inTree, sub.id)) {
                    if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(e.mime) && isSortTarget(e.name)) {
                        Target t = new Target();
                        t.entry = e;
                        t.parentId = sub.id;
                        targets.add(t);
                    }
                }
            }
        }
        if (targets.isEmpty()) return "対象のファイル（APK / APKM / XAPK / APKS）がありませんでした。";

        int total = targets.size();
        runOnUiThread(() -> { progressBar.setMax(total); progressBar.setProgress(0); });

        Map<String, Integer> counts = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        int already = 0;
        int done = 0;

        for (Target t : targets) {
            DocEntry e = t.entry;
            try {
                ApkInfo info = parseTarget(inTree, e);
                String folder = decideFolder(e, info, rulesRaw);
                if (folder == null) {
                    skipped.add(e.name + "（判定できませんでした）");
                    continue;
                }
                String destDirId = findOrCreateDir(outTree, outRootId, folder);
                if (destDirId == null) {
                    skipped.add(e.name + "（フォルダを作れませんでした）");
                    continue;
                }
                if (sameTree && destDirId.equals(t.parentId)) {
                    already++; // 既に正しいフォルダの中にある
                    continue;
                }
                String ext = extensionOf(e.name);
                String destName = e.name;
                if (isGenericName(e.name)) {
                    String v = (info != null && info.version != null) ? "_" + info.version : "";
                    destName = folder + v + ext;
                }
                java.util.Set<String> existing = new java.util.HashSet<>();
                for (DocEntry c : listChildren(outTree, destDirId)) existing.add(c.name);
                if (existing.contains(destName)) {
                    String stem = destName.substring(0, destName.length() - ext.length());
                    String v = (info != null && info.version != null) ? "_" + info.version : "";
                    String cand = stem + v + ext;
                    int i = 2;
                    while (existing.contains(cand)) {
                        cand = stem + v + " (" + i + ")" + ext;
                        i++;
                    }
                    destName = cand;
                }
                Uri srcUri = DocumentsContract.buildDocumentUriUsingTree(inTree, e.id);
                Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(outTree, destDirId);
                Uri destUri = DocumentsContract.createDocument(getContentResolver(), parentUri,
                        mimeOf(e.name), destName);
                if (destUri == null) {
                    skipped.add(e.name + "（移動先を作れませんでした）");
                    continue;
                }
                long copied = 0;
                boolean ok = true;
                try (InputStream in = getContentResolver().openInputStream(srcUri);
                     OutputStream out = getContentResolver().openOutputStream(destUri, "w")) {
                    if (in == null || out == null) {
                        ok = false;
                    } else {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            copied += n;
                        }
                    }
                } catch (Exception ex) {
                    ok = false;
                }
                if (!ok || (e.size > 0 && copied != e.size)) {
                    try { DocumentsContract.deleteDocument(getContentResolver(), destUri); } catch (Exception ignored) {}
                    skipped.add(e.name + "（コピーに失敗しました）");
                    continue;
                }
                boolean deleted = false;
                try {
                    deleted = DocumentsContract.deleteDocument(getContentResolver(), srcUri);
                } catch (Exception ignored) {}
                if (!deleted) notes.add(e.name + " はコピーできましたが元を消せませんでした");
                counts.merge(folder, 1, Integer::sum);
            } catch (Exception ex) {
                skipped.add(e.name + "（エラー）");
            } finally {
                done++;
                int d = done;
                runOnUiThread(() -> progressBar.setProgress(d));
            }
        }

        // 空になったサブフォルダの後片付け (回収モード時)
        int cleaned = 0;
        if (scanSub) {
            for (DocEntry sub : scannedSubs) {
                try {
                    if (listChildren(inTree, sub.id).isEmpty()) {
                        Uri subUri = DocumentsContract.buildDocumentUriUsingTree(inTree, sub.id);
                        if (DocumentsContract.deleteDocument(getContentResolver(), subUri)) cleaned++;
                    }
                } catch (Exception ignored) {}
            }
        }

        StringBuilder sb = new StringBuilder();
        int moved = 0;
        for (Map.Entry<String, Integer> en : counts.entrySet()) {
            sb.append(en.getKey()).append("： ").append(en.getValue()).append("件\n");
            moved += en.getValue();
        }
        sb.append("合計 ").append(moved).append(" 件を移動しました。");
        if (already > 0) sb.append("\n既に正しいフォルダにあったもの： ").append(already).append("件（そのまま）");
        if (cleaned > 0) sb.append("\n空になったサブフォルダを ").append(cleaned).append(" 件片付けました。");
        if (!skipped.isEmpty()) {
            sb.append("\n\n残したもの ").append(skipped.size()).append("件：\n");
            for (String s : skipped) sb.append("・").append(s).append("\n");
        }
        if (!notes.isEmpty()) {
            sb.append("\n\nメモ：\n");
            for (String s : notes) sb.append("・").append(s).append("\n");
        }
        return sb.toString().trim();
    }
}
