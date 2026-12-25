package com.fvision.camera.adas.bean;

import com.adasplus.data.AdasConfig;
import com.adasplus.data.FcwInfo;
import com.adasplus.data.LdwInfo;

/* JADX INFO: loaded from: classes.dex */
public class DrawInfo {
    private AdasConfig config;
    private FcwInfo fcwResults;
    private LdwInfo ldwResults;
    private float speed;

    public LdwInfo getLdwResults() {
        return this.ldwResults;
    }

    public void setLdwResults(LdwInfo ldwResults) {
        this.ldwResults = ldwResults;
    }

    public FcwInfo getFcwResults() {
        return this.fcwResults;
    }

    public void setFcwResults(FcwInfo fcwResults) {
        this.fcwResults = fcwResults;
    }

    public AdasConfig getConfig() {
        return this.config;
    }

    public void setConfig(AdasConfig config) {
        this.config = config;
    }

    public float getSpeed() {
        return this.speed;
    }

    public void setSpeed(float speed) {
        this.speed = speed;
    }
}
