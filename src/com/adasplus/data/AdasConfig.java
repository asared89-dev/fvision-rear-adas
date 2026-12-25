package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;

/* JADX INFO: loaded from: classes.dex */
public class AdasConfig implements Parcelable {
    public static final Parcelable.Creator<AdasConfig> CREATOR = new Parcelable.Creator<AdasConfig>() { // from class: com.adasplus.data.AdasConfig.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public AdasConfig createFromParcel(Parcel in) {
            return new AdasConfig(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public AdasConfig[] newArray(int size) {
            return new AdasConfig[size];
        }
    };
    private int dfwMinVelocity;
    private int dfwSensitivity;
    private int fcwMinVelocity;
    private int fcwSensitivity;
    private int isCalibCredible;
    private int isDfwEnable;
    private int isFcwEnable;
    private int isLdwEnable;
    private int isPedEnable;
    private int isStopgoEnable;
    private int ldwMinVelocity;
    private int ldwSensitivity;
    private int pedMinVelocity;
    private int pedSensitivity;
    private float vehicleHeight;
    private float vehicleWidth;
    private float x;
    private float y;

    public AdasConfig() {
    }

    protected AdasConfig(Parcel in) {
        this.isCalibCredible = in.readInt();
        this.x = in.readFloat();
        this.y = in.readFloat();
        this.vehicleHeight = in.readFloat();
        this.vehicleWidth = in.readFloat();
        this.ldwSensitivity = in.readInt();
        this.fcwSensitivity = in.readInt();
        this.pedSensitivity = in.readInt();
        this.dfwSensitivity = in.readInt();
        this.ldwMinVelocity = in.readInt();
        this.fcwMinVelocity = in.readInt();
        this.pedMinVelocity = in.readInt();
        this.dfwMinVelocity = in.readInt();
        this.isLdwEnable = in.readInt();
        this.isFcwEnable = in.readInt();
        this.isStopgoEnable = in.readInt();
        this.isPedEnable = in.readInt();
        this.isDfwEnable = in.readInt();
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.isCalibCredible);
        dest.writeFloat(this.x);
        dest.writeFloat(this.y);
        dest.writeFloat(this.vehicleHeight);
        dest.writeFloat(this.vehicleWidth);
        dest.writeInt(this.ldwSensitivity);
        dest.writeInt(this.fcwSensitivity);
        dest.writeInt(this.pedSensitivity);
        dest.writeInt(this.dfwSensitivity);
        dest.writeInt(this.ldwMinVelocity);
        dest.writeInt(this.fcwMinVelocity);
        dest.writeInt(this.pedMinVelocity);
        dest.writeInt(this.dfwMinVelocity);
        dest.writeInt(this.isLdwEnable);
        dest.writeInt(this.isFcwEnable);
        dest.writeInt(this.isStopgoEnable);
        dest.writeInt(this.isPedEnable);
        dest.writeInt(this.isDfwEnable);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

    public int getIsCalibCredible() {
        return this.isCalibCredible;
    }

    public void setIsCalibCredible(int isCalibCredible) {
        this.isCalibCredible = isCalibCredible;
    }

    public float getX() {
        return this.x;
    }

    public void setX(float x) {
        this.x = x;
    }

    public float getY() {
        return this.y;
    }

    public void setY(float y) {
        this.y = y;
    }

    public float getVehicleHeight() {
        return this.vehicleHeight;
    }

    public void setVehicleHeight(float vehicleHeight) {
        this.vehicleHeight = vehicleHeight;
    }

    public float getVehicleWidth() {
        return this.vehicleWidth;
    }

    public void setVehicleWidth(float vehicleWidth) {
        this.vehicleWidth = vehicleWidth;
    }

    public int getLdwSensitivity() {
        return this.ldwSensitivity;
    }

    public void setLdwSensitivity(int ldwSensitivity) {
        this.ldwSensitivity = ldwSensitivity;
    }

    public int getFcwSensitivity() {
        return this.fcwSensitivity;
    }

    public void setFcwSensitivity(int fcwSensitivity) {
        this.fcwSensitivity = fcwSensitivity;
    }

    public int getPedSensitivity() {
        return this.pedSensitivity;
    }

    public void setPedSensitivity(int pedSensitivity) {
        this.pedSensitivity = pedSensitivity;
    }

    public int getDfwSensitivity() {
        return this.dfwSensitivity;
    }

    public void setDfwSensitivity(int dfwSensitivity) {
        this.dfwSensitivity = dfwSensitivity;
    }

    public int getLdwMinVelocity() {
        return this.ldwMinVelocity;
    }

    public void setLdwMinVelocity(int ldwMinVelocity) {
        this.ldwMinVelocity = ldwMinVelocity;
    }

    public int getFcwMinVelocity() {
        return this.fcwMinVelocity;
    }

    public void setFcwMinVelocity(int fcwMinVelocity) {
        this.fcwMinVelocity = fcwMinVelocity;
    }

    public int getPedMinVelocity() {
        return this.pedMinVelocity;
    }

    public void setPedMinVelocity(int pedMinVelocity) {
        this.pedMinVelocity = pedMinVelocity;
    }

    public int getDfwMinVelocity() {
        return this.dfwMinVelocity;
    }

    public void setDfwMinVelocity(int dfwMinVelocity) {
        this.dfwMinVelocity = dfwMinVelocity;
    }

    public int getIsLdwEnable() {
        return this.isLdwEnable;
    }

    public void setIsLdwEnable(int isLdwEnable) {
        this.isLdwEnable = isLdwEnable;
    }

    public int getIsFcwEnable() {
        return this.isFcwEnable;
    }

    public void setIsFcwEnable(int isFcwEnable) {
        this.isFcwEnable = isFcwEnable;
    }

    public int getIsStopgoEnable() {
        return this.isStopgoEnable;
    }

    public void setIsStopgoEnable(int isStopgoEnable) {
        this.isStopgoEnable = isStopgoEnable;
    }

    public int getIsPedEnable() {
        return this.isPedEnable;
    }

    public void setIsPedEnable(int isPedEnable) {
        this.isPedEnable = isPedEnable;
    }

    public int getIsDfwEnable() {
        return this.isDfwEnable;
    }

    public void setIsDfwEnable(int isDfwEnable) {
        this.isDfwEnable = isDfwEnable;
    }

    public String toString() {
        return "AdasConfig{isCalibCredible=" + this.isCalibCredible + ", x=" + this.x + ", y=" + this.y + ", vehicleHeight=" + this.vehicleHeight + ", vehicleWidth=" + this.vehicleWidth + ", ldwSensitivity=" + this.ldwSensitivity + ", fcwSensitivity=" + this.fcwSensitivity + ", pedSensitivity=" + this.pedSensitivity + ", dfwSensitivity=" + this.dfwSensitivity + ", ldwMinVelocity=" + this.ldwMinVelocity + ", fcwMinVelocity=" + this.fcwMinVelocity + ", pedMinVelocity=" + this.pedMinVelocity + ", dfwMinVelocity=" + this.dfwMinVelocity + ", isLdwEnable=" + this.isLdwEnable + ", isFcwEnable=" + this.isFcwEnable + ", isStopgoEnable=" + this.isStopgoEnable + ", isPedEnable=" + this.isPedEnable + ", isDfwEnable=" + this.isDfwEnable + '}';
    }
}
