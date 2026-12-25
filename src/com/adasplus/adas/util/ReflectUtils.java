package com.adasplus.adas.util;

import android.hardware.Camera;
import java.io.FileDescriptor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/* JADX INFO: loaded from: classes.dex */
public class ReflectUtils {
    private static final String METHOD_SETSHAREFD = "setShareFD";

    public static boolean isExistsetShareFD() {
        try {
            Method setShareFDMethod = Class.forName("android.hardware.Camera").getDeclaredMethod(METHOD_SETSHAREFD, FileDescriptor.class);
            if (setShareFDMethod == null) {
                return false;
            }
            return true;
        } catch (ClassNotFoundException e) {
            e.printStackTrace();
            return false;
        } catch (NoSuchMethodException e2) {
            e2.printStackTrace();
            return false;
        }
    }

    public static int setShareFD(Camera camera, FileDescriptor fileDescriptor) {
        boolean isExist = isExistsetShareFD();
        if (!isExist) {
            return -1;
        }
        try {
            Method setShareMethod = camera.getClass().getDeclaredMethod(METHOD_SETSHAREFD, FileDescriptor.class);
            return ((Integer) setShareMethod.invoke(camera, fileDescriptor)).intValue();
        } catch (IllegalAccessException e) {
            e.printStackTrace();
            return -1;
        } catch (NoSuchMethodException e2) {
            e2.printStackTrace();
            return -1;
        } catch (InvocationTargetException e3) {
            e3.printStackTrace();
            return -1;
        }
    }
}
