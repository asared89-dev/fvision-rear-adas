package com.adasplus.adas.util;

import android.os.Build;
import android.text.TextUtils;
import com.adasplus.adas.adas.AdasConstants;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.zip.ZipInputStream;

/** Clean rewrite of the jadx-decompiled FileUtils (same public API/semantics). */
public class FileUtils {

    public static void copyFile(File src, File dest) throws Throwable {
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dest)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = fis.read(buffer)) != -1) {
                fos.write(buffer, 0, len);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void copyFile(InputStream is, File dest) throws Throwable {
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = is.read(buffer)) != -1) {
                fos.write(buffer, 0, len);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void copyFile(byte[] data, File dest) throws Throwable {
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            fos.write(data);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void copyFile(ZipInputStream zis, File dest) throws Throwable {
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            byte[] buffer = new byte[4096];
            int len;
            while ((len = zis.read(buffer)) != -1) {
                fos.write(buffer, 0, len);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void copyFile(String srcPath, String destPath) throws Throwable {
        copyFile(new File(srcPath), new File(destPath));
    }

    public static void deleteFile(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }

    public static void clearDir(File dir) {
        if (dir == null) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                clearDir(file);
            } else {
                file.delete();
            }
        }
    }

    public static String getFileString(File file) throws Throwable {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buffer = new byte[fis.available()];
            fis.read(buffer);
            return new String(buffer, "UTF-8");
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    public static void clearBackupDir(File file) {
        if (file == null) return;
        File[] files = file.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.getName().equals("adas_0.0.5_001.zip")) {
                f.delete();
            }
        }
    }

    public static boolean verifyTotalFile(File file, HashMap<String, String> array) throws IOException {
        StringBuffer sb = new StringBuffer();
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String key;
            while ((key = br.readLine()) != null) {
                String value = br.readLine();
                if (value == null) break;
                array.put(key.split(":")[1], value.split(":")[1]);
                if (!key.split(":")[1].equals(AdasConstants.STR_TOTAL)) {
                    sb.append(key + "\n");
                    sb.append(value + "\n");
                }
            }
        }
        String md5 = Util.getByteMd5(sb.toString().getBytes()).toLowerCase();
        return !TextUtils.isEmpty(array.get(AdasConstants.STR_TOTAL))
                && array.get(AdasConstants.STR_TOTAL).equals(md5);
    }

    public static boolean verifyItemFile(HashMap<String, String> array, String filePath) {
        try {
            File file = new File(filePath);
            String md5 = Util.getMd5ByFile(file);
            String name;
            String name2 = null;
            if (file.getName().equals(AdasConstants.LIB_ADAS)
                    || file.getName().equals(AdasConstants.LIB_SENSOR)) {
                name2 = Build.CPU_ABI + File.separator;
            }
            if (TextUtils.isEmpty(name2)) {
                name = file.getName();
            } else {
                name = name2 + file.getName();
            }
            return !TextUtils.isEmpty(array.get(name)) && array.get(name).equals(md5);
        } catch (FileNotFoundException e) {
            e.printStackTrace();
            return false;
        }
    }
}
