package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;
import java.util.Arrays;

/* JADX INFO: loaded from: classes.dex */
public class PedInfo implements Parcelable {
    public static final Parcelable.Creator<PedInfo> CREATOR = new Parcelable.Creator<PedInfo>() { // from class: com.adasplus.data.PedInfo.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public PedInfo createFromParcel(Parcel in) {
            return new PedInfo(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public PedInfo[] newArray(int size) {
            return new PedInfo[size];
        }
    };
    private int perNum;
    private Person[] persons;
    private int state;

    public PedInfo() {
        this.persons = new Person[5];
    }

    protected PedInfo(Parcel in) {
        this.persons = new Person[5];
        this.state = in.readInt();
        this.perNum = in.readInt();
        this.persons = (Person[]) in.createTypedArray(Person.CREATOR);
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.state);
        dest.writeInt(this.perNum);
        dest.writeTypedArray(this.persons, flags);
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

    public int getPerNum() {
        return this.perNum;
    }

    public void setPerNum(int perNum) {
        this.perNum = perNum;
    }

    public Person[] getCar() {
        return this.persons;
    }

    public void setPersons(Person[] persons) {
        this.persons = persons;
    }

    public String toString() {
        return "PedInfo{state=" + this.state + ", perNum=" + this.perNum + ", persons=" + Arrays.toString(this.persons) + '}';
    }
}
