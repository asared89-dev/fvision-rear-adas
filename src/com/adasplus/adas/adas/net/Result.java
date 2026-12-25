package com.adasplus.adas.adas.net;

/* JADX INFO: loaded from: classes.dex */
public class Result<T> {
    private String code;
    private T data;
    private String msg;

    public String getCode() {
        return this.code;
    }

    public String getMsg() {
        return this.msg;
    }

    public T getData() {
        return this.data;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public void setData(T data) {
        this.data = data;
    }

    public String toString() {
        return "Result{code='" + this.code + "', msg='" + this.msg + "', data=" + this.data + '}';
    }
}
