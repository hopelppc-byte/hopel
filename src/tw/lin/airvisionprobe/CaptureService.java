package tw.lin.airvisionprobe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service (type mediaProjection) that must be running before
 * MediaProjection.createVirtualDisplay() on Android 14+. The projection
 * itself is owned by MainActivity; this service only satisfies the
 * foreground-service requirement and keeps the process alive while the
 * user is in another app. It notifies MainActivity via {@link #onStarted}
 * once startForeground() has completed, so the activity never races
 * createVirtualDisplay() ahead of the service.
 */
public class CaptureService extends Service {

    private static final String CHANNEL_ID = "airvision_capture";
    private static final int NOTIFICATION_ID = 1001;

    static volatile boolean running = false;
    static volatile Runnable onStarted;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null
                && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "AirVision 螢幕擷取",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("AirVision 懸浮螢幕擷取中")
                .setContentText("手機畫面正投到眼鏡。點此回到 App 停止擷取。")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        running = true;
        Runnable r = onStarted;
        if (r != null) {
            r.run();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
