package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;

/* JADX INFO: loaded from: classes.dex */
public class Person implements Parcelable {
    public static final Parcelable.Creator<Person> CREATOR = new Parcelable.Creator<Person>() { // from class: com.adasplus.data.Person.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public Person createFromParcel(Parcel in) {
            return new Person(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public Person[] newArray(int size) {
            return new Person[size];
        }
    };
    private RectInt carRect;
    private float dis;
    private float s;
    private int state;
    private float t;

    public Person() {
    }

    protected Person(Parcel in) {
        this.dis = in.readFloat();
        this.t = in.readFloat();
        this.s = in.readFloat();
        this.state = in.readInt();
        this.carRect = (RectInt) in.readParcelable(RectInt.class.getClassLoader());
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeFloat(this.dis);
        dest.writeFloat(this.t);
        dest.writeFloat(this.s);
        dest.writeInt(this.state);
        dest.writeParcelable(this.carRect, flags);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

    public float getDis() {
        return this.dis;
    }

    public void setDis(float dis) {
        this.dis = dis;
    }

    public float getT() {
        return this.t;
    }

    public void setT(float t) {
        this.t = t;
    }

    public float getS() {
        return this.s;
    }

    public void setS(float s) {
        this.s = s;
    }

    public int getState() {
        return this.state;
    }

    public void setState(int state) {
        this.state = state;
    }

    public RectInt getCarRect() {
        return this.carRect;
    }

    public void setCarRect(RectInt carRect) {
        this.carRect = carRect;
    }

    public String toString() {
        return "Person{dis=" + this.dis + ", t=" + this.t + ", s=" + this.s + ", state=" + this.state + ", carRect=" + this.carRect + '}';
    }
}
