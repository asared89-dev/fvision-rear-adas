package com.fvision.camera.bean;

/* JADX INFO: loaded from: classes.dex */
public class DevFileName {
    private String cmd;
    private String packageName;
    private String preView;

    public DevFileName(String pre, String cmmd, String pkg) {
        this.preView = pre;
        this.cmd = cmmd;
        this.packageName = pkg;
    }

    public String getPreView() {
        return this.preView;
    }

    public String getCmd() {
        return this.cmd;
    }

    public void setPreView(String preView) {
        this.preView = preView;
    }

    public void setCmd(String cmd) {
        this.cmd = cmd;
    }

    public String getPackageName() {
        return this.packageName;
    }

    public void setPackageName(String packageName) {
        this.packageName = packageName;
    }
}
