package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;
import java.util.Arrays;

/* JADX INFO: loaded from: classes.dex */
public class FcwInfo implements Parcelable {
    public static final Parcelable.Creator<FcwInfo> CREATOR = new Parcelable.Creator<FcwInfo>() { // from class: com.adasplus.data.FcwInfo.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public FcwInfo createFromParcel(Parcel in) {
            return new FcwInfo(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public FcwInfo[] newArray(int size) {
            return new FcwInfo[size];
        }
    };
    private CarInfo[] car;
    private int carNum;
    private int state;

    public FcwInfo() {
        this.car = new CarInfo[5];
    }

    protected FcwInfo(Parcel in) {
        this.car = new CarInfo[5];
        this.state = in.readInt();
        this.carNum = in.readInt();
        this.car = (CarInfo[]) in.createTypedArray(CarInfo.CREATOR);
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.state);
        dest.writeInt(this.carNum);
        dest.writeTypedArray(this.car, flags);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

    public int getState() {
        return this.state;
    }

    public void setState(int state) {
        this.state = state;
    }

    public int getCarNum() {
        return this.carNum;
    }

    public void setCarNum(int carNum) {
        this.carNum = carNum;
    }

    public CarInfo[] getCar() {
        return this.car;
    }

    public void setCar(CarInfo[] car) {
        this.car = car;
    }

    public String toString() {
        return "FcwInfo{state=" + this.state + ", carNum=" + this.carNum + ", car=" + Arrays.toString(this.car) + '}';
    }
}
