package com.adasplus.data;

import android.os.Parcel;
import android.os.Parcelable;

/* JADX INFO: loaded from: classes.dex */
public class DataHead implements Parcelable {
    public static final Parcelable.Creator<DataHead> CREATOR = new Parcelable.Creator<DataHead>() { // from class: com.adasplus.data.DataHead.1
        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public DataHead createFromParcel(Parcel in) {
            return new DataHead(in);
        }

        /* JADX WARN: Can't rename method to resolve collision */
        @Override // android.os.Parcelable.Creator
        public DataHead[] newArray(int size) {
            return new DataHead[size];
        }
    };
    private long boottime;
    private String carid;
    private String imei;
    private String insureid;
    private String prodid;
    private String userid;
    private String usernum;
    private String version;

    public DataHead() {
    }

    protected DataHead(Parcel in) {
        this.version = in.readString();
        this.imei = in.readString();
        this.prodid = in.readString();
        this.carid = in.readString();
        this.userid = in.readString();
        this.usernum = in.readString();
        this.insureid = in.readString();
        this.boottime = in.readLong();
    }

    @Override // android.os.Parcelable
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeString(this.version);
        dest.writeString(this.imei);
        dest.writeString(this.prodid);
        dest.writeString(this.carid);
        dest.writeString(this.userid);
        dest.writeString(this.usernum);
        dest.writeString(this.insureid);
        dest.writeLong(this.boottime);
    }

    @Override // android.os.Parcelable
    public int describeContents() {
        return 0;
    }

    public String getVersion() {
        return this.version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getImei() {
        return this.imei;
    }

    public void setImei(String imei) {
        this.imei = imei;
    }

    public String getProdid() {
        return this.prodid;
    }

    public void setProdid(String prodid) {
        this.prodid = prodid;
    }

    public String getCarid() {
        return this.carid;
    }

    public void setCarid(String carid) {
        this.carid = carid;
    }

    public String getUserid() {
        return this.userid;
    }

    public void setUserid(String userid) {
        this.userid = userid;
    }

    public String getUsernum() {
        return this.usernum;
    }

    public void setUsernum(String usernum) {
        this.usernum = usernum;
    }

    public String getInsureid() {
        return this.insureid;
    }

    public void setInsureid(String insureid) {
        this.insureid = insureid;
    }

    public long getBoottime() {
        return this.boottime;
    }

    public void setBoottime(long boottime) {
        this.boottime = boottime;
    }

    public String toString() {
        return "DataHead{version='" + this.version + "', imei='" + this.imei + "', prodid='" + this.prodid + "', carid='" + this.carid + "', userid='" + this.userid + "', usernum='" + this.usernum + "', insureid='" + this.insureid + "', boottime=" + this.boottime + '}';
    }
}
