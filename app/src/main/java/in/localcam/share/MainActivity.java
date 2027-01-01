package in.localcam.share;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.Camera;
import android.net.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class MainActivity extends Activity implements SurfaceHolder.Callback {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService encoder = Executors.newSingleThreadExecutor();
    private final AtomicBoolean encoding = new AtomicBoolean(false);
    private SurfaceView surface;
    private TextView status, address, hint;
    private Button previewButton, shareButton, switchButton, stopButton, copyButton;
    private CheckBox consent;
    private volatile LocalServer session;
    private WifiAddress bound;
    private Camera camera;
    private int cameraId = -1, rotation, width, height;
    private boolean surfaceReady, foreground;
    private long started, lastFrame;
    private String copiedUrl;
    private final Runnable monitor = new Runnable() {
        @Override public void run() {
            LocalServer s = session;
            if (s != null) {
                WifiAddress current = wifiAddress();
                if (!s.isActive() || current == null || bound == null || !current.equals(bound)) {
                    stopEverything("Session ended. Start again to share.");
                } else {
                    long remaining = Math.max(0, (300_000 - (SystemClock.elapsedRealtime() - started) + 999) / 1000);
                    status.setText(String.format(Locale.US,"LIVE SHARING  •  %d:%02d  •  %s",
                        remaining / 60, remaining % 60, s.viewerConnected() ? "Viewer connected" : "Waiting for viewer"));
                }
            }
            handler.postDelayed(this, 700);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        int bg = Color.rgb(17, 24, 39);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.setBackgroundColor(bg);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(22), dp(20), dp(22), dp(22));
        scroll.addView(layout, new ScrollView.LayoutParams(-1,-2));
        layout.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop(), bottom = insets.getSystemWindowInsetBottom();
            layout.setPadding(dp(22), dp(20)+top, dp(22), dp(22)+bottom);
            return insets;
        });
        TextView title = label("LocalCam", 30, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        layout.addView(title);
        layout.addView(label("Your camera. Your control.", 16, 0xffcbd5e1));
        status = label("Camera off", 16, 0xfffbbf24);
        status.setPadding(0, dp(16), 0, dp(12));
        layout.addView(status);

        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        surface.setBackgroundColor(Color.TRANSPARENT);
        layout.addView(surface, new LinearLayout.LayoutParams(-1, dp(216)));

        consent = new CheckBox(this);
        consent.setText("I have permission from everyone who may appear in the preview.");
        consent.setTextColor(Color.WHITE); consent.setTextSize(15);
        consent.setPadding(0, dp(12), 0, dp(8));
        layout.addView(consent);

        previewButton = button(layout,"Start camera preview",0xff2563eb);
        shareButton = button(layout, "Share for 5 minutes", 0xff2563eb);
        switchButton = button(layout, "Switch front / back",0xff334155);
        stopButton = button(layout,"Stop camera and sharing",0xffb91c1c);
        address = label("", 15, Color.WHITE);
        address.setTextIsSelectable(true);
        address.setPadding(0, dp(12), 0, dp(8));
        layout.addView(address);
        copyButton = button(layout,"Copy viewer link",0xff334155);
        hint = label("Connect both devices to the same trusted Wi-Fi.\nUse the preview only with consent. No recording, audio or background camera.",14,0xffcbd5e1);
        hint.setPadding(0,dp(12),0,0); layout.addView(hint);
        consent.setOnCheckedChangeListener((b,checked)-> {
            if (!checked) stopEverything("Camera off");
            refresh();
        });
        previewButton.setOnClickListener(v -> beginPreview());
        shareButton.setOnClickListener(v -> beginSharing());
        switchButton.setOnClickListener(v -> switchCamera());
        stopButton.setOnClickListener(v -> stopEverything("Camera off"));
        copyButton.setOnClickListener(v -> copyLink());
        setContentView(scroll);
        refresh();
    }
    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }
    private TextView label(String text, int size, int color) {
        TextView t = new TextView(this); t.setText(text); t.setTextSize(size); t.setTextColor(color); return t;
    }
    private Button button(LinearLayout layout, String caption, int color) {
        Button b = new Button(this); b.setText(caption); b.setAllCaps(false); b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(dp(12)); b.setBackground(shape);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(50));
        p.topMargin = dp(8); layout.addView(b,p); return b;
    }
    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        handler.removeCallbacks(monitor); handler.post(monitor);
        refresh();
    }
    @Override protected void onPause() {
        foreground = false;
        handler.removeCallbacks(monitor);
        stopEverything("Camera off — sharing stops when you leave.");
        consent.setChecked(false);
        super.onPause();
    }
    @Override protected void onDestroy() {
        stopEverything("Camera off"); handler.removeCallbacksAndMessages(null);
        encoder.shutdownNow(); super.onDestroy();
    }
    @Override public void surfaceCreated(SurfaceHolder holder) { surfaceReady = true; refresh(); }
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int w,int h) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) { surfaceReady=false; stopEverything("Camera off"); }
    private void refresh() {
        if (previewButton == null) return;
        boolean running = camera != null, live = session != null;
        previewButton.setVisibility(running ? View.GONE : View.VISIBLE);
        previewButton.setEnabled(foreground && surfaceReady && consent.isChecked());
        shareButton.setVisibility(running && !live ? View.VISIBLE : View.GONE);
        switchButton.setVisibility(running && !live && Camera.getNumberOfCameras()>1 ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(running ? View.VISIBLE : View.GONE);
        address.setVisibility(live ? View.VISIBLE : View.GONE);
        copyButton.setVisibility(live ? View.VISIBLE : View.GONE);
    }
    private void beginPreview() {
        if (!foreground || !consent.isChecked() || !surfaceReady) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 10); return;
        }
        if (cameraId < 0) {
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i=0; i<Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i,info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {cameraId=i;break;}
            }
            if (cameraId < 0) cameraId=0;
        }
        openCamera();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if (code == 10) status.setText(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED
            ? "Permission granted. Confirm consent and tap Start." : "Camera permission is required.");
        refresh();
    }
    private void openCamera() {
        if (!foreground || !surfaceReady || !consent.isChecked()) return;
        try {
            camera = Camera.open(cameraId);
            Camera.CameraInfo info = new Camera.CameraInfo(); Camera.getCameraInfo(cameraId,info);
            int displayRotation = getWindowManager().getDefaultDisplay().getRotation();
            int degrees = displayRotation==Surface.ROTATION_90?90:displayRotation==Surface.ROTATION_180?180:displayRotation==Surface.ROTATION_270?270:0;
            rotation = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT ? (info.orientation+degrees)%360 : (info.orientation-degrees+360)%360;
            camera.setDisplayOrientation(info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT?(360-rotation)%360:rotation);
            Camera.Parameters params = camera.getParameters();
            List<Camera.Size> sizes = params.getSupportedPreviewSizes();
            Camera.Size best = null;
            for (Camera.Size s : sizes) {
                if (s.width <= 640 && s.height <= 480 && (best == null || s.width*s.height>best.width*best.height)) best=s;
            }
            if (best==null) best=Collections.min(sizes,Comparator.comparingInt(s->s.width*s.height));
            params.setPreviewSize(best.width,best.height);
            if (!params.getSupportedPreviewFormats().contains(ImageFormat.NV21)) throw new IllegalStateException("NV21 unavailable");
            params.setPreviewFormat(ImageFormat.NV21);
            List<String> focuses=params.getSupportedFocusModes();
            if(focuses!=null && focuses.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO))
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
            camera.setParameters(params);
            Camera.Size actual=camera.getParameters().getPreviewSize(); width=actual.width; height=actual.height;
            camera.setPreviewDisplay(surface.getHolder());
            camera.setErrorCallback((error,c)->stopEverything("Camera unavailable."));
            camera.setPreviewCallback(this::onFrame);
            camera.startPreview();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            status.setText("CAMERA ON  •  Preview only");
        } catch(Exception e) { stopEverything("Could not open camera. Check permission and try again."); }
        refresh();
    }
    private void switchCamera() {
        if (session!=null) return;
        int n=Camera.getNumberOfCameras(); if(n<2)return;
        Camera.CameraInfo current = new Camera.CameraInfo(), candidate = new Camera.CameraInfo();
        Camera.getCameraInfo(cameraId,current);
        for(int i=1;i<=n;i++){int j=(cameraId+i)%n; Camera.getCameraInfo(j,candidate); if(candidate.facing!=current.facing){cameraId=j;break;}}
        releaseCamera(); openCamera();
    }
    private void onFrame(byte[] bytes,Camera source) {
        LocalServer s=session; long now=SystemClock.elapsedRealtime();
        if(s==null || !s.isActive() || !s.viewerConnected() || bytes==null || now-lastFrame<330 || !encoding.compareAndSet(false,true))return;
        lastFrame=now; byte[] copy=bytes.clone(); int w=width,h=height,r=rotation;
        try {
            encoder.execute(()->{
                try {
                    ByteArrayOutputStream raw=new ByteArrayOutputStream();
                    YuvImage image=new YuvImage(copy,ImageFormat.NV21,w,h,null);
                    if(!image.compressToJpeg(new Rect(0,0,w,h),60,raw))return;
                    byte[] jpeg=raw.toByteArray();
                    if(r!=0){
                        Bitmap decoded=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
                        if(decoded==null)return;
                        Bitmap rotated=null;
                        try {
                            Matrix matrix=new Matrix();matrix.postRotate(r);
                            rotated=Bitmap.createBitmap(decoded,0,0,decoded.getWidth(),decoded.getHeight(),matrix,true);
                            ByteArrayOutputStream out=new ByteArrayOutputStream();
                            if(rotated.compress(Bitmap.CompressFormat.JPEG,65,out))jpeg=out.toByteArray();
                        } finally {
                            if(rotated!=null&&rotated!=decoded)rotated.recycle();
                            decoded.recycle();
                        }
                    }
                    if(session==s&&s.isActive())s.updateFrame(jpeg);
                }catch(RuntimeException ignored){}finally{encoding.set(false);}
            });
        }catch(RejectedExecutionException e){encoding.set(false);}
    }
    private void beginSharing() {
        if(camera==null||!foreground||!consent.isChecked()||session!=null)return;
        WifiAddress wifi=wifiAddress();
        if(wifi==null){status.setText("Connect to trusted private Wi-Fi first.");return;}
        new android.app.AlertDialog.Builder(this).setTitle("Share camera for 5 minutes?")
            .setMessage("Anyone with your one-time link on this Wi-Fi can view the feed. It is not encrypted over Wi-Fi. Use a trusted network only. Stop whenever you want. Leaving the app stops sharing.")
            .setNegativeButton("Cancel",null).setPositiveButton("Start sharing",(d,i)->{
                if(camera==null||!foreground||!consent.isChecked()||session!=null)return;
                WifiAddress current=wifiAddress();
                if(current==null||!current.equals(wifi)){status.setText("Wi-Fi changed. Try again.");return;}
                try {
                    LocalServer s=new LocalServer(current.address,current.prefix,300_000);
                    bound=current; started=SystemClock.elapsedRealtime(); session=s;
                    address.setText("Open this link in the other device's browser:\n"+s.url());
                    status.setText("LIVE SHARING  •  Waiting for viewer"); refresh();
                }catch(IOException|RuntimeException e){status.setText("Unable to start local sharing.");}
            }).show();
    }
    private void copyLink(){
        LocalServer s=session;if(s==null||!s.isActive())return;
        ClipboardManager c=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        ClipData clip=ClipData.newPlainText("Temporary LocalCam viewer link",s.url());
        if(Build.VERSION.SDK_INT>=33){PersistableBundle extras=new PersistableBundle();extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);clip.getDescription().setExtras(extras);}
        copiedUrl=s.url();c.setPrimaryClip(clip);
        Toast.makeText(this,"Temporary link copied",Toast.LENGTH_SHORT).show();
    }
    private void clearLink(){
        if(copiedUrl==null)return;
        try {
            ClipboardManager c=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            ClipData clip=c.getPrimaryClip();
            if(clip!=null&&clip.getItemCount()==1&&copiedUrl.contentEquals(clip.getItemAt(0).getText())) {
                if(Build.VERSION.SDK_INT>=28)c.clearPrimaryClip();else c.setPrimaryClip(ClipData.newPlainText("",""));
            }
        }catch(RuntimeException ignored){}copiedUrl=null;
    }
    private void stopEverything(String message){
        LocalServer s=session;session=null;bound=null;if(s!=null)s.close();
        clearLink();releaseCamera();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(address!=null)address.setText("");
        if(status!=null)status.setText(message);refresh();
    }
    private void releaseCamera(){
        Camera c=camera;camera=null;if(c!=null){try{c.setPreviewCallback(null);c.stopPreview();}catch(RuntimeException ignored){}try{c.release();}catch(RuntimeException ignored){}}
    }
    private static final class WifiAddress{
        final InetAddress address;final int prefix;
        WifiAddress(InetAddress a,int p){address=a;prefix=p;}
        @Override public boolean equals(Object o){return o instanceof WifiAddress&&address.equals(((WifiAddress)o).address)&&prefix==((WifiAddress)o).prefix;}
        @Override public int hashCode(){return Objects.hash(address,prefix);}
    }
    private WifiAddress wifiAddress(){
        ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        try {
            for(Network n:cm.getAllNetworks()){
                NetworkCapabilities caps=cm.getNetworkCapabilities(n);
                if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue;
                LinkProperties lp=cm.getLinkProperties(n);if(lp==null)continue;
                for(LinkAddress la:lp.getLinkAddresses()){
                    InetAddress a=la.getAddress();int p=la.getPrefixLength();
                    if(LocalServer.isPrivate(a)&&p>=16&&p<=32)return new WifiAddress(a,p);
                }
            }
        }catch(RuntimeException ignored){}
        return null;
    }
}
