package com.pink.cap;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.*;
import android.widget.Toast;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import android.media.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.json.*;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.StorageService;

public class MainActivity extends Activity {
  WebView w; ValueCallback<Uri[]> cb; Uri picked; boolean busy;
  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    w = new WebView(this);
    WebSettings s = w.getSettings();
    s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
    s.setMediaPlaybackRequiresUserGesture(false); s.setTextZoom(100);
    w.addJavascriptInterface(new Object() {
      @JavascriptInterface public void transcribe(final String lang) {
        if (picked == null || busy) return;
        busy = true;
        final String dir = lang.equals("en") ? "model-en" : "model-ar";
        js("onProg('بجهّز النموذج (أول مرة بياخد وقت)...')");
        StorageService.unpack(MainActivity.this, dir, dir + "-x",
          new StorageService.Callback<Model>() { public void onComplete(final Model m) {
            new Thread(new Runnable() { public void run() { run1(m); } }).start(); } },
          new StorageService.Callback<java.io.IOException>() { public void onComplete(java.io.IOException e) {
            busy = false; js("onProg('خطأ في تجهيز النموذج: " + e.getMessage().replace("'", " ") + "')"); } });
      }
      @JavascriptInterface public void save(String name, String text) {
        try {
          ContentValues v = new ContentValues();
          v.put(MediaStore.Downloads.DISPLAY_NAME, name);
          v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
          v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
          Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
          OutputStream o = getContentResolver().openOutputStream(u);
          o.write(text.getBytes("UTF-8")); o.close();
          toast("تم الحفظ في Downloads: " + name);
        } catch (Exception e) { toast("فشل الحفظ"); }
      }
    }, "Android");
    w.setWebViewClient(new WebViewClient() {
      @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
        Uri u = r.getUrl();
        if (!"appassets.local".equals(u.getHost())) return null;
        String p = u.getPath(); if (p == null || p.equals("/")) p = "/index.html";
        try {
          InputStream in = getAssets().open("web" + p);
          String m = p.endsWith(".html") ? "text/html" : p.endsWith(".js") || p.endsWith(".mjs") ? "text/javascript"
              : p.endsWith(".wasm") ? "application/wasm" : p.endsWith(".json") ? "application/json" : "application/octet-stream";
          WebResourceResponse res = new WebResourceResponse(m, "UTF-8", in);
          Map<String, String> h = new HashMap<>(); h.put("Access-Control-Allow-Origin", "*");
          res.setResponseHeaders(h);
          return res;
        } catch (Exception e) {
          return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", new HashMap<String, String>(), null);
        }
      }
    });
    w.setWebChromeClient(new WebChromeClient() {
      @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> c, FileChooserParams p) {
        if (cb != null) cb.onReceiveValue(null);
        cb = c;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("video/*");
        startActivityForResult(i, 1);
        return true;
      }
    });
    setContentView(w);
    w.loadUrl("https://appassets.local/index.html");
  }
  void js(final String code) { runOnUiThread(new Runnable() { public void run() { w.evaluateJavascript("window." + code, null); } }); }
  void run1(Model m) {
    try {
      MediaExtractor ex = new MediaExtractor(); ex.setDataSource(this, picked, null);
      int ti = -1; MediaFormat f = null;
      for (int i = 0; i < ex.getTrackCount() && ti < 0; i++) { f = ex.getTrackFormat(i); if (f.getString(MediaFormat.KEY_MIME).startsWith("audio/")) ti = i; }
      if (ti < 0) { js("onProg('الفيديو مفيهوش صوت')"); busy = false; return; }
      ex.selectTrack(ti);
      long dur = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 1;
      MediaCodec c = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
      c.configure(f, null, null, 0); c.start();
      Recognizer rec = new Recognizer(m, 16000.0f); rec.setWords(true);
      JSONArray words = new JSONArray();
      MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
      int sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
      boolean inDone = false, outDone = false; double pos = 0, step; byte[] chunk = new byte[8000]; int cn = 0; long lastPct = -1;
      while (!outDone) {
        if (!inDone) {
          int ii = c.dequeueInputBuffer(10000);
          if (ii >= 0) {
            int n = ex.readSampleData(c.getInputBuffer(ii), 0);
            if (n < 0) { c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true; }
            else { c.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
          }
        }
        int oi = c.dequeueOutputBuffer(bi, 10000);
        if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          MediaFormat of = c.getOutputFormat(); sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        } else if (oi >= 0) {
          java.nio.ShortBuffer sb = c.getOutputBuffer(oi).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
          step = sr / 16000.0; int frames = sb.remaining() / ch; short[] fr = new short[frames];
          for (int i = 0; i < frames; i++) { int a = 0; for (int k = 0; k < ch; k++) a += sb.get(i * ch + k); fr[i] = (short) (a / ch); }
          for (; pos < frames; pos += step) {
            short v = fr[(int) pos]; chunk[cn++] = (byte) v; chunk[cn++] = (byte) (v >> 8);
            if (cn == chunk.length) { if (rec.acceptWaveForm(chunk, cn)) collect(rec.getResult(), words); cn = 0; }
          }
          pos -= frames;
          long pct = bi.presentationTimeUs * 100 / dur; if (pct != lastPct) { lastPct = pct; js("onProg('بكتب الكلام... " + Math.min(pct, 100) + "%')"); }
          c.releaseOutputBuffer(oi, false);
          if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
        }
      }
      if (cn > 0) rec.acceptWaveForm(chunk, cn);
      collect(rec.getFinalResult(), words);
      c.stop(); c.release(); ex.release(); rec.close();
      js("onDone(" + words.toString() + ")");
    } catch (Exception e) { js("onProg('حصل خطأ: " + String.valueOf(e.getMessage()).replace("'", " ") + "')"); }
    busy = false;
  }
  void collect(String json, JSONArray out) throws JSONException {
    JSONArray r = new JSONObject(json).optJSONArray("result"); if (r == null) return;
    for (int i = 0; i < r.length(); i++) { JSONObject o = r.getJSONObject(i);
      out.put(new JSONObject().put("t", o.getString("word")).put("s", o.getDouble("start")).put("e", o.getDouble("end"))); }
  }
  void toast(final String t) { runOnUiThread(new Runnable() { public void run() { Toast.makeText(MainActivity.this, t, Toast.LENGTH_LONG).show(); } }); }
  @Override protected void onActivityResult(int rc, int res, Intent d) {
    if (rc == 1 && cb != null) {
      picked = res == RESULT_OK && d != null ? d.getData() : null;
      cb.onReceiveValue(picked != null ? new Uri[]{picked} : null);
      cb = null;
    }
  }
}
