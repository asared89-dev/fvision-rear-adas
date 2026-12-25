package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;

/* JADX INFO: loaded from: classes.dex */
public class DrawInfo implements Parcelable {
    public static final Parcelable.Creator<DrawInfo> CREATOR = new Parcelable.Creator<DrawInfo>() { // from class: com.adasplus.data.DrawInfo.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public DrawInfo createFromParcel(Parcel in) {
            return new DrawInfo(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public DrawInfo[] newArray(int size) {
            return new DrawInfo[size];
        }
    };
    private AdasConfig config;
    private FcwInfo fcwResults;
    private LdwInfo ldwResults;

    public DrawInfo() {
    }

    protected DrawInfo(Parcel in) {
        this.ldwResults = (LdwInfo) in.readParcelable(LdwInfo.class.getClassLoader());
        this.fcwResults = (FcwInfo) in.readParcelable(FcwInfo.class.getClassLoader());
        this.config = (AdasConfig) in.readParcelable(AdasConfig.class.getClassLoader());
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeParcelable(this.ldwResults, flags);
        dest.writeParcelable(this.fcwResults, flags);
        dest.writeParcelable(this.config, flags);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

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

    public String toString() {
        return "DrawInfo{ldwResults=" + this.ldwResults + ", fcwResults=" + this.fcwResults + ", config=" + this.config + '}';
    }
}
