package com.brq.tiquan;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 把 assets 里内置的管理器安装包以 content:// 形式交给系统安装器。
 *
 * 不用 androidx FileProvider，避免为此多拉一个依赖；也不用 file:// Uri，
 * 否则 Android 7+ 会抛 FileUriExposedException。
 * 系统安装器通过 openFile() 读这个 ParcelFileDescriptor 完成安装。
 */
public final class ApkProvider extends ContentProvider {

    public static final String APK_NAME = "magisk_manager.apk";
    private static final String ASSET = "magisk_manager.apk";
    private static final String AUTHORITY_SUFFIX = ".apkprovider";

    public static String authority(android.content.Context c) {
        return c.getPackageName() + AUTHORITY_SUFFIX;
    }

    public static Uri apkUri(android.content.Context c) {
        return Uri.parse("content://" + authority(c) + "/" + APK_NAME);
    }

    /** 落地文件：优先外部私有目录（空间足），不可用时退回 cacheDir */
    public static File apkFile(android.content.Context c) {
        File dir = c.getExternalFilesDir(null);
        if (dir == null) dir = c.getCacheDir();
        return new File(dir, APK_NAME);
    }

    /** 首次或文件被截断时从 assets 复制；返回可安装的真实路径（供 pm install 兜底） */
    public static synchronized File ensureApk(android.content.Context c) throws java.io.IOException {
        File f = apkFile(c);
        long assetSize = assetSize(c);
        if (f.exists() && (assetSize <= 0 || f.length() == assetSize)) return f;
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        InputStream in = c.getAssets().open(ASSET);
        OutputStream out = new FileOutputStream(f);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
            try { out.close(); } catch (Throwable ignored) { }
        }
        return f;
    }

    private static long assetSize(android.content.Context c) {
        try {
            android.content.res.AssetFileDescriptor afd = c.getAssets().openFd(ASSET);
            try { return afd.getLength(); } finally { afd.close(); }
        } catch (Throwable t) {
            // asset 被 aapt 压缩时 openFd 会失败，此时按 -1 处理，复制一次即可
            return -1;
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
        try {
            File f = ensureApk(getContext());
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (Throwable t) {
            throw new java.io.FileNotFoundException("无法读取内置安装包: " + t.getMessage());
        }
    }

    @Override public boolean onCreate() { return true; }

    /** 部分 ROM 的安装器会 query() 取文件名/大小，返回 null Cursor 会 NPE */
    @Override public Cursor query(Uri u, String[] projection, String sel, String[] args, String order) {
        String[] cols = {"_display_name", "_size"};
        MatrixCursor c = new MatrixCursor(cols);
        try {
            File f = ensureApk(getContext());
            c.addRow(new Object[]{APK_NAME, f.length()});
        } catch (Throwable ignored) {
            c.addRow(new Object[]{APK_NAME, 0L});
        }
        return c;
    }
    @Override public String getType(Uri u) { return "application/vnd.android.package-archive"; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
