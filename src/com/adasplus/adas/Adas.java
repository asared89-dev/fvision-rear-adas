package com.adasplus.adas;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.text.TextUtils;
import android.util.Log;
import com.adasplus.adas.adas.AdasClassLoader;
import com.adasplus.adas.adas.AdasConstants;
import com.adasplus.adas.adas.AdasService;
import com.adasplus.adas.adas.BuildConfig;
import com.adasplus.adas.adas.net.RequestManager;
import com.adasplus.adas.security.Crypto;
import com.adasplus.adas.util.FileUtils;
import com.adasplus.adas.util.LoadUtil;
import com.adasplus.adas.util.LogUtil;
import com.adasplus.adas.util.Util;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/* JADX INFO: loaded from: classes.dex */
public class Adas {
    private static Handler mHander;
    private String content;
    private String fileDirPath;
    private Context mContext;
    private String mImei;
    private PrepareListener mPrepareListener;
    private SharedPreferences mSharedPreference;
    private Runnable mRunnable = new Runnable() { // from class: com.adasplus.adas.Adas.1
        @Override // java.lang.Runnable
        public void run() { try {
            Adas.this.mSharedPreference = Adas.this.mContext.getSharedPreferences(AdasConstants.AdasConfig.ADASCONFIG, 0);
            boolean init = Adas.this.mSharedPreference.getBoolean(AdasConstants.AdasConfig.ADASCONFIG_FIRSTINIT, false);
            Adas.this.fileDirPath = Adas.this.mContext.getFilesDir() + File.separator + AdasConstants.FILE_ADAS + File.separator;
            if (!init) {
                Adas.this.prepareAdasDir();
                Adas.this.prepareOriginFile(AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0);
            }
            String prepareVersion = Adas.this.mSharedPreference.getString("version", null);
            if (!TextUtils.isEmpty(prepareVersion)) {
                String version = prepareVersion.split("_")[2].substring(0, 3);
                if (Integer.valueOf(version).intValue() < Integer.valueOf(AdasConstants.FILE_ORIGIN_ZIP.split("_")[2].substring(0, 3)).intValue()) {
                    Adas.this.prepareOriginFile(AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0);
                }
            }
            Adas.this.loadAdasFile();
            if (Util.isNetworkConnected(Adas.this.mContext)) {
                Adas.this.mContext.startService(new Intent(Adas.this.mContext, (Class<?>) AdasService.class));
            }
            } catch (Throwable ignored) {}
        }
    };
    private HandlerThread mHanderThread = new HandlerThread("AdasPrepareThread");

    public interface PrepareListener {
        void onPrepare(boolean z);
    }

    public void setPrepareListener(PrepareListener listener) {
        this.mPrepareListener = listener;
    }

    public Adas(Context context) {
        this.mContext = context;
        this.mHanderThread.start();
        mHander = new Handler(this.mHanderThread.getLooper());
    }

    public void setAdasInfo(String imei, String content) {
        this.mImei = imei;
        this.content = content;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void prepareOriginFile(String path) throws Throwable {
        AssetManager manager = this.mContext.getAssets();
        try {
            ZipInputStream zis = new ZipInputStream(manager.open(AdasConstants.FILE_ORIGIN_ZIP));
            while (true) {
                ZipEntry entry = zis.getNextEntry();
                if (entry != null) {
                    if (!entry.isDirectory()) {
                        FileUtils.copyFile(zis, new File(this.fileDirPath + path + File.separator + entry.getName()));
                    } else {
                        new File(this.fileDirPath + path + File.separator + entry.getName()).mkdirs();
                    }
                } else {
                    zis.close();
                    SharedPreferences.Editor editor = this.mSharedPreference.edit();
                    editor.putBoolean(AdasConstants.AdasConfig.ADASCONFIG_FIRSTINIT, true);
                    editor.putString(AdasConstants.AdasConfig.ADASCONFIG_LOAD, path);
                    editor.putString("version", "adas_30.0.5_004");
                    editor.commit();
                    return;
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            LogUtil.logE(e.getLocalizedMessage());
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void prepareAdasDir() {
        File file = new File(this.fileDirPath);
        if (!file.exists()) {
            file.mkdirs();
        }
        File file2 = new File(this.fileDirPath + AdasConstants.FILE_BACKUP);
        if (!file2.exists()) {
            file2.mkdirs();
        }
        File file3 = new File(this.fileDirPath + AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0);
        if (!file3.exists()) {
            file3.mkdirs();
        }
        File file4 = new File(this.fileDirPath + AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH1);
        if (!file4.exists()) {
            file4.mkdirs();
        }
        File file5 = new File(this.fileDirPath + AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0 + File.separator + AdasConstants.FILE_DEX);
        if (!file5.exists()) {
            file5.mkdirs();
        }
        File file6 = new File(this.fileDirPath + AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH1 + File.separator + AdasConstants.FILE_DEX);
        if (!file6.exists()) {
            file6.mkdirs();
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void loadAdasFile() throws Throwable {
        prepareImei();
        String loadPath = this.mSharedPreference.getString(AdasConstants.AdasConfig.ADASCONFIG_LOAD, AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0);
        HashMap<String, String> array = new HashMap<>();
        String loadPathDst = loadPath.equals(AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0) ? AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH0 : AdasConstants.AdasConfig.ADASCONFIG_LOAD_PATH1;
        try {
            if (!FileUtils.verifyTotalFile(new File(this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_MANIFEST), array) || !FileUtils.verifyItemFile(array, this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_JAR) || !FileUtils.verifyItemFile(array, this.fileDirPath + loadPathDst + File.separator + Build.CPU_ABI + File.separator + AdasConstants.LIB_SENSOR) || !FileUtils.verifyItemFile(array, this.fileDirPath + loadPathDst + File.separator + Build.CPU_ABI + File.separator + AdasConstants.LIB_ADAS) || !FileUtils.verifyItemFile(array, this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_DAT1) || !FileUtils.verifyItemFile(array, this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_DAT2)) {
                LogUtil.logE("Verify file fail!");
                FileUtils.clearDir(new File(this.fileDirPath + loadPathDst));
                prepareOriginFile(loadPathDst);
                if (Util.isNetworkConnected(this.mContext)) {
                    uploadErrorVersion(false);
                }
            }
            AdasClassLoader classLoader = new AdasClassLoader(this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_JAR, this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_DEX, null, this.mContext.getClassLoader());
            LogUtil.logE("cpu:" + Build.CPU_ABI);
            String libadas_libPath = this.fileDirPath + loadPathDst + File.separator + Build.CPU_ABI + File.separator + AdasConstants.LIB_SENSOR;
            String libAdasLibPath = this.fileDirPath + loadPathDst + File.separator + Build.CPU_ABI + File.separator + AdasConstants.LIB_ADAS;
            FileUtils.copyFile(this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_DAT1, this.fileDirPath + AdasConstants.FILE_DAT1);
            FileUtils.copyFile(this.fileDirPath + loadPathDst + File.separator + AdasConstants.FILE_DAT2, this.fileDirPath + AdasConstants.FILE_DAT2);
            LoadUtil.inject(classLoader, this.mContext);
            System.load(libadas_libPath);
            System.load(libAdasLibPath);
            LogUtil.logE(loadPath + " " + this.mSharedPreference.getString("version", "adas_30.0.5_004"));
            this.mPrepareListener.onPrepare(true);
        } catch (Exception e) {
            e.printStackTrace();
            if (Util.isNetworkConnected(this.mContext)) {
                uploadErrorVersion(false);
            }
        }
    }

    private void uploadErrorVersion(boolean success) throws Throwable {
        String version = this.mSharedPreference.getString("version", "adas_30.0.5_004");
        String uuid = FileUtils.getFileString(new File(this.mContext.getFilesDir(), "/adas/Uuid"));
        if (TextUtils.isEmpty(uuid) || !uuid.contains(",")) {
            LogUtil.logE("Cannot find uuid!");
            return;
        }
        String uuid2 = uuid.split(",")[0];
        Map<String, String> params = new HashMap<>();
        params.put("current_verison", version);
        params.put(AdasConstants.STR_UUID, uuid2);
        params.put(AdasConstants.STR_MERCHAINT_ID, BuildConfig.ADAS_VERSION_MERCHANTID);
        String time = String.valueOf(System.currentTimeMillis());
        params.put(AdasConstants.STR_TIMESTAMP, time);
        params.put(AdasConstants.STR_SIGN, Util.getStrMd5(time + Util.getStrMd5(BuildConfig.ADAS_VERSION_MERCHANTID).toLowerCase()).toLowerCase());
        params.put("updata_flag", success ? String.valueOf(0) : String.valueOf(1));
        RequestManager.getInstance(this.mContext).getReponseByPostMethod(AdasConstants.UPDATE_APP_VERSION_URL, params);
    }

    public void install() {
        if (this.mPrepareListener == null) {
            throw new NullPointerException("Preparelistener must be not empty!");
        }
        if (mHander != null) {
            mHander.post(this.mRunnable);
        }
    }

    public void release() {
        if (mHander != null) {
            mHander.removeCallbacks(this.mRunnable);
            mHander = null;
        }
        if (this.mHanderThread != null) {
            if (Build.VERSION.SDK_INT >= 18) {
                this.mHanderThread.quitSafely();
            }
            this.mHanderThread = null;
        }
    }

    private void prepareImei() throws Throwable {
        try {
            File file = new File(this.mContext.getFilesDir(), "adas/imei");
            FileWriter fos = new FileWriter(file);
            fos.write(this.mImei);
            fos.close();
            if (!TextUtils.isEmpty(this.content)) {
                Log.e("Adas", "Cipher:" + this.content);
                String plain = Crypto.decode(this.content.getBytes());
                if (TextUtils.isEmpty(plain) || !plain.contains("_")) {
                    Log.e("Adas", "Cannot get adas info from DVR1!!!!");
                } else {
                    String[] param = plain.split("_");
                    saveUuid(param[0]);
                    saveSecretKey(param[1]);
                }
            } else {
                Log.e("Adas", "Cannot get adas info from DVR2!!!!");
            }
        } catch (Exception e) {
            Log.e("Adas", "Cannot get adas info from DVR3!!!!");
            e.printStackTrace();
        }
    }

    private void saveUuid(String uuidStr) throws Throwable {
        try (java.io.FileWriter fw = new java.io.FileWriter(new File(this.mContext.getFilesDir(), "adas/Uuid"))) {
            fw.write(uuidStr);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void saveSecretKey(String secretKeyStr) throws Throwable {
        try (java.io.FileWriter fw = new java.io.FileWriter(new File(this.mContext.getFilesDir(), "adas/SecretKey"))) {
            fw.write(secretKeyStr);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public String getAdasInfo() throws Throwable {
        StringBuffer sb = new StringBuffer();
        String uuid = readUuid();
        String secretkey = readSecretKey();
        try {
            if (!TextUtils.isEmpty(uuid) && !TextUtils.isEmpty(secretkey)) {
                sb.append(uuid).append("_").append(secretkey);
                return Crypto.encode(sb.toString().getBytes());
            }
            Log.e("Adas", "File error!");
            return null;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    /* JADX WARN: Code duplicated, block: B:10:0x0026 A[Catch: Exception -> 0x002c, TRY_LEAVE, TryCatch #1 {Exception -> 0x002c, blocks: (B:8:0x0021, B:10:0x0026), top: B:50:0x0021 }] */
    /* JADX WARN: Code duplicated, block: B:28:0x0051 A[Catch: Exception -> 0x0055, TRY_LEAVE, TryCatch #5 {Exception -> 0x0055, blocks: (B:26:0x004c, B:28:0x0051), top: B:58:0x004c }] */
    /* JADX WARN: Code duplicated, block: B:36:0x0062 A[Catch: Exception -> 0x0066, TRY_LEAVE, TryCatch #2 {Exception -> 0x0066, blocks: (B:34:0x005d, B:36:0x0062), top: B:52:0x005d }] */
    private String readUuid() throws Throwable {
        try (BufferedReader br = new BufferedReader(new java.io.FileReader(new File(this.mContext.getFilesDir(), "adas/Uuid")))) {
            return br.readLine();
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    private String readSecretKey() throws Throwable {
        try (BufferedReader br = new BufferedReader(new java.io.FileReader(new File(this.mContext.getFilesDir(), "adas/SecretKey")))) {
            return br.readLine();
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }
}
