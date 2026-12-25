package com.adasplus.data;

import android.graphics.Point;
import android.os.Parcel;
import android.os.Parcelable;
import java.util.Arrays;

/* JADX INFO: loaded from: classes.dex */
public class LaneInfo implements Parcelable {
    public static final Parcelable.Creator<LaneInfo> CREATOR = new Parcelable.Creator<LaneInfo>() { // from class: com.adasplus.data.LaneInfo.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public LaneInfo createFromParcel(Parcel in) {
            return new LaneInfo(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public LaneInfo[] newArray(int size) {
            return new LaneInfo[size];
        }
    };
    private int isCredible;
    private Point[] points;

    public LaneInfo() {
        this.points = new Point[2];
    }

    protected LaneInfo(Parcel in) {
        this.points = new Point[2];
        this.isCredible = in.readInt();
        this.points = (Point[]) in.createTypedArray(Point.CREATOR);
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.isCredible);
        dest.writeTypedArray(this.points, flags);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

    public int getIsCredible() {
        return this.isCredible;
    }

    public void setIsCredible(int isCredible) {
        this.isCredible = isCredible;
    }

    public Point[] getPoints() {
        return this.points;
    }

    public void setPoints(Point[] points) {
        this.points = points;
    }

    public String toString() {
        return "LaneInfo{isCredible=" + this.isCredible + ", points=" + Arrays.toString(this.points) + '}';
    }
}
