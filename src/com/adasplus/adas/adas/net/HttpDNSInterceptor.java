package com.adasplus.adas.adas.net;

import java.io.IOException;
import java.util.Random;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

/* JADX INFO: loaded from: classes.dex */
public class HttpDNSInterceptor implements Interceptor {
    @Override // okhttp3.Interceptor
    public Response intercept(Interceptor.Chain chain) throws IOException {
        String hostIP;
        Request originRequest = chain.request();
        HttpUrl httpUrl = originRequest.url();
        String url = httpUrl.toString();
        String host = httpUrl.host();
        if (host.equals("androidsdk.adasplus.com")) {
            Random random = new Random();
            int roll = random.nextInt(2);
            if (roll == 0) {
                hostIP = "101.201.38.70";
            } else {
                hostIP = "101.201.31.10";
            }
            Request.Builder builder = originRequest.newBuilder();
            builder.url(url.replaceFirst(host, hostIP));
            builder.header("host", hostIP);
            Request newRequest = builder.build();
            Response newResponse = chain.proceed(newRequest);
            return newResponse;
        }
        Response newResponse2 = chain.proceed(originRequest);
        return newResponse2;
    }
}
