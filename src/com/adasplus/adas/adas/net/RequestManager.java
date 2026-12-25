package com.adasplus.adas.adas.net;

import android.content.Context;
import android.util.Log;
import com.adasplus.adas.util.Util;
import com.alibaba.sdk.android.oss.common.OSSConstants;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.FileNameMap;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.Cache;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.FormBody;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/* JADX INFO: loaded from: classes.dex */
public class RequestManager {
    private static RequestManager sRequestManager;
    private Context mContext;
    private OkHttpClient mOkHttpClient;

    public interface ImageListener {
        void onError();

        void onSuccess(byte[] bArr);
    }

    private RequestManager(Context context) {
        this.mContext = context;
        Cache cache = new Cache(new File(context.getCacheDir(), "HttpCache"), 16777216L);
        this.mOkHttpClient = new OkHttpClient.Builder().connectTimeout(30L, TimeUnit.SECONDS).writeTimeout(30L, TimeUnit.SECONDS).readTimeout(30L, TimeUnit.SECONDS).retryOnConnectionFailure(true).cache(cache).cookieJar(new CookieJar() { // from class: com.adasplus.adas.adas.net.RequestManager.1
            private final HashMap<HttpUrl, List<Cookie>> cookieStore = new HashMap<>();

            @Override // okhttp3.CookieJar
            public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
                this.cookieStore.put(url, cookies);
            }

            @Override // okhttp3.CookieJar
            public List<Cookie> loadForRequest(HttpUrl url) {
                List<Cookie> cookies = this.cookieStore.get(url);
                return cookies != null ? cookies : new ArrayList<>();
            }
        }).build();
    }

    public static RequestManager getInstance(Context context) {
        if (sRequestManager == null) {
            synchronized (RequestManager.class) {
                if (sRequestManager == null) {
                    sRequestManager = new RequestManager(context);
                }
            }
        }
        return sRequestManager;
    }

    public void loadImage(String url, final ImageListener listener) {
        Request request = new Request.Builder().url(url).build();
        Call call = this.mOkHttpClient.newCall(request);
        call.enqueue(new Callback() { // from class: com.adasplus.adas.adas.net.RequestManager.2
            @Override // okhttp3.Callback
            public void onFailure(Call call2, IOException e) {
                listener.onError();
            }

            @Override // okhttp3.Callback
            public void onResponse(Call call2, Response response) throws IOException {
                InputStream inputStream = response.body().byteStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                while (true) {
                    int ret = inputStream.read(buffer);
                    if (ret != -1) {
                        baos.write(buffer, 0, ret);
                    } else {
                        baos.flush();
                        byte[] data = baos.toByteArray();
                        listener.onSuccess(data);
                        baos.close();
                        return;
                    }
                }
            }
        });
    }

    public void getResponseByGetMethod(String url, final IReponseListener<String> listener, Map<String, String> params) {
        if (!Util.isNetworkConnected(this.mContext)) {
            listener.connectNetworkFail("");
            return;
        }
        listener.beforeRequest();
        Call call = getCallByGetParams(url, params);
        call.enqueue(new Callback() { // from class: com.adasplus.adas.adas.net.RequestManager.3
            @Override // okhttp3.Callback
            public void onFailure(Call call2, IOException e) {
                listener.onFail(e.getMessage());
                listener.afterRequest();
            }

            @Override // okhttp3.Callback
            public void onResponse(Call call2, Response response) throws IOException {
                String result = response.body().string();
                Result r = new Result();
                r.setData(result);
                listener.onSuccess(r);
                listener.afterRequest();
            }
        });
    }

    public void getReponseByPostMethod(String url, final IReponseListener<String> listener, Map<String, String> params) {
        if (!Util.isNetworkConnected(this.mContext)) {
            listener.connectNetworkFail("");
            return;
        }
        listener.beforeRequest();
        Call call = getCallByPostParams(url, params);
        call.enqueue(new Callback() { // from class: com.adasplus.adas.adas.net.RequestManager.4
            @Override // okhttp3.Callback
            public void onFailure(Call call2, IOException e) {
                listener.onFail(e.getMessage());
                listener.afterRequest();
            }

            @Override // okhttp3.Callback
            public void onResponse(Call call2, Response response) throws IOException {
                listener.afterRequest();
                String result = response.body().string();
                Result r = new Result();
                r.setData(result);
                listener.onSuccess(r);
            }
        });
    }

    public String getReponseByPostMethod(String url, Map<String, String> params) {
        Log.i("Debug", params.toString());
        Call call = getCallByPostParams(url, params);
        try {
            Response response = call.execute();
            return response.body().string();
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    public InputStream getInputStream(String url, Map<String, String> params) throws IOException {
        Call call = getCallByPostParams(url, params);
        Log.i("Debug", params.toString());
        Response response = call.execute();
        return response.body().byteStream();
    }

    private Request buildMutlipartFormRequest(String url, Map<String, File> fileParams, Map<String, String> stringParams) {
        MultipartBody.Builder builder = new MultipartBody.Builder().setType(MultipartBody.FORM);
        if (stringParams != null && stringParams.size() > 0) {
            for (Map.Entry<String, String> entry : stringParams.entrySet()) {
                builder.addPart(Headers.of("Content-Disposition", "form-data; name=\"" + entry.getKey() + "\""), RequestBody.create((MediaType) null, entry.getValue()));
            }
        }
        if (fileParams != null && fileParams.size() > 0) {
            for (Map.Entry<String, File> entry2 : fileParams.entrySet()) {
                File file = entry2.getValue();
                RequestBody fileBody = RequestBody.create(MediaType.parse(getMimeType(file.getName())), file);
                builder.addPart(Headers.of("Content-Disposition", "form-data; name=\"" + entry2.getKey() + "\"; filename=\"" + file.getName() + "\""), fileBody);
            }
        }
        RequestBody requestBody = builder.build();
        return new Request.Builder().url(url).post(requestBody).build();
    }

    private String getMimeType(String path) {
        FileNameMap fileNameMap = URLConnection.getFileNameMap();
        String contentTypeFor = fileNameMap.getContentTypeFor(path);
        return contentTypeFor == null ? OSSConstants.DEFAULT_OBJECT_CONTENT_TYPE : contentTypeFor;
    }

    private Call getCallByPostParams(String url, Map<String, String> params) {
        FormBody.Builder formBodyBuilder = new FormBody.Builder();
        if (params != null && params.size() > 0) {
            Set<Map.Entry<String, String>> set = params.entrySet();
            for (Map.Entry<String, String> entry : set) {
                formBodyBuilder.add(entry.getKey(), entry.getValue());
            }
        }
        FormBody formBody = formBodyBuilder.build();
        Request request = new Request.Builder().url(url).post(formBody).build();
        return this.mOkHttpClient.newCall(request);
    }

    private Call getCallByGetParams(String url, Map<String, String> params) {
        StringBuffer sb = new StringBuffer();
        sb.append(url);
        if (params != null && params.size() > 0) {
            Set<Map.Entry<String, String>> set = params.entrySet();
            sb.append("?");
            for (Map.Entry<String, String> entry : set) {
                sb.append(entry.getKey()).append("=").append(entry.getValue()).append("&");
            }
        }
        Request request = new Request.Builder().url(sb.toString()).build();
        return this.mOkHttpClient.newCall(request);
    }
}
