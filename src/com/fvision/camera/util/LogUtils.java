package com.fvision.camera.util;

import android.util.Log;

/** Minimal stub replacing the original app's LogUtils (logcat only). */
public class LogUtils {
    public static void v(String msg) { Log.v("fvision", String.valueOf(msg)); }
    public static void v(String tag, String msg) { Log.v(tag, String.valueOf(msg)); }
    public static void d(String msg) { Log.d("fvision", String.valueOf(msg)); }
    public static void d(String tag, String msg) { Log.d(tag, String.valueOf(msg)); }
    public static void i(String msg) { Log.i("fvision", String.valueOf(msg)); }
    public static void i(String tag, String msg) { Log.i(tag, String.valueOf(msg)); }
    public static void w(String msg) { Log.w("fvision", String.valueOf(msg)); }
    public static void w(String tag, String msg) { Log.w(tag, String.valueOf(msg)); }
    public static void e(String msg) { Log.e("fvision", String.valueOf(msg)); }
    public static void e(String tag, String msg) { Log.e(tag, String.valueOf(msg)); }
}
