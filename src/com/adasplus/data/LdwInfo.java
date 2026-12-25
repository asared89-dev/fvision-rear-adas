package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;

/* JADX INFO: loaded from: classes.dex */
public class LdwInfo implements Parcelable {
    public static final Parcelable.Creator<LdwInfo> CREATOR = new Parcelable.Creator<LdwInfo>() { // from class: com.adasplus.data.LdwInfo.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public LdwInfo createFromParcel(Parcel in) {
            return new LdwInfo(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public LdwInfo[] newArray(int size) {
            return new LdwInfo[size];
        }
    };
    private LaneInfo left;
    private LaneInfo right;
    private int state;

    public LdwInfo() {
    }

    protected LdwInfo(Parcel in) {
        this.state = in.readInt();
        this.left = (LaneInfo) in.readParcelable(LaneInfo.class.getClassLoader());
        this.right = (LaneInfo) in.readParcelable(LaneInfo.class.getClassLoader());
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.state);
        dest.writeParcelable(this.left, flags);
        dest.writeParcelable(this.right, flags);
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

    public LaneInfo getLeft() {
        return this.left;
    }

    public void setLeft(LaneInfo left) {
        this.left = left;
    }

    public LaneInfo getRight() {
        return this.right;
    }

    public String toString() {
        return "LdwInfo{state=" + this.state + ", left=" + this.left + ", right=" + this.right + '}';
    }

    public void setRight(LaneInfo right) {
        this.right = right;
    }
}
