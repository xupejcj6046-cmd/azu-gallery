package android.util;

/**
 * 只給單元測試用（不會打包進 App）：電腦上跑測試時沒有 Android 的 Log，
 * androidx ExifInterface 一載入就會呼叫 Log.isLoggable 而失敗。這裡放一個什麼都不做的替身，
 * 讓 AzuOverwriteTest 能用 App 真正抄 EXIF 的那段程式（ExifInterface）測拍攝日期。
 */
public final class Log {
    public static final int VERBOSE = 2;
    public static final int DEBUG = 3;
    public static final int INFO = 4;
    public static final int WARN = 5;
    public static final int ERROR = 6;
    public static final int ASSERT = 7;

    private Log() {
    }

    public static boolean isLoggable(String tag, int level) {
        return false;
    }

    public static int v(String tag, String msg) { return 0; }
    public static int v(String tag, String msg, Throwable tr) { return 0; }
    public static int d(String tag, String msg) { return 0; }
    public static int d(String tag, String msg, Throwable tr) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int i(String tag, String msg, Throwable tr) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int w(String tag, String msg, Throwable tr) { return 0; }
    public static int w(String tag, Throwable tr) { return 0; }
    public static int e(String tag, String msg) { return 0; }
    public static int e(String tag, String msg, Throwable tr) { return 0; }
    public static int wtf(String tag, String msg) { return 0; }
    public static int wtf(String tag, String msg, Throwable tr) { return 0; }
    public static int wtf(String tag, Throwable tr) { return 0; }
    public static String getStackTraceString(Throwable tr) { return tr == null ? "" : tr.toString(); }
    public static int println(int priority, String tag, String msg) { return 0; }
}
