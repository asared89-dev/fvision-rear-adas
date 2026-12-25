package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;

/* JADX INFO: loaded from: classes.dex */
public class GpsInfo implements Parcelable {
    public static final Parcelable.Creator<GpsInfo> CREATOR = new Parcelable.Creator<GpsInfo>() { // from class: com.adasplus.data.GpsInfo.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public GpsInfo createFromParcel(Parcel in) {
            return new GpsInfo(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public GpsInfo[] newArray(int size) {
            return new GpsInfo[size];
        }
    };
    private int flag;
    private float heading;
    private float lat;
    private float lon;
    private float speed;
    private long time;

    public GpsInfo() {
        this.flag = 0;
    }

    protected GpsInfo(Parcel in) {
        this.flag = 0;
        this.flag = in.readInt();
        this.time = in.readLong();
        this.lat = in.readFloat();
        this.lon = in.readFloat();
        this.speed = in.readFloat();
        this.heading = in.readFloat();
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.flag);
        dest.writeLong(this.time);
        dest.writeFloat(this.lat);
        dest.writeFloat(this.lon);
        dest.writeFloat(this.speed);
        dest.writeFloat(this.heading);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

    public int getFlag() {
        return this.flag;
    }

    public void setFlag(int flag) {
        this.flag = flag;
    }

    public long getTime() {
        return this.time;
    }

    public void setTime(long time) {
        this.time = time;
    }

    public float getLat() {
        return this.lat;
    }

    public void setLat(float lat) {
        this.lat = lat;
    }

    public float getLon() {
        return this.lon;
    }

    public void setLon(float lon) {
        this.lon = lon;
    }

    public float getSpeed() {
        return this.speed;
    }

    public void setSpeed(float speed) {
        this.speed = speed;
    }

    public float getHeading() {
        return this.heading;
    }

    public void setHeading(float heading) {
        this.heading = heading;
    }

    public String toString() {
        return "GpsInfo{flag=" + this.flag + ", time=" + this.time + ", lat=" + this.lat + ", lon=" + this.lon + ", speed=" + this.speed + ", heading=" + this.heading + '}';
    }
}
