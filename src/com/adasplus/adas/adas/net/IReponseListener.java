package com.adasplus.adas.adas.net;

/* JADX INFO: loaded from: classes.dex */
public interface IReponseListener<T> {
    void afterRequest();

    void beforeRequest();

    void connectNetworkFail(String str);

    void onFail(String str);

    void onSuccess(Result<T> result);
}
