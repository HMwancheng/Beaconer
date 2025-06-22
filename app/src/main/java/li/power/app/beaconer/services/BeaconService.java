package li.power.app.beaconer.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import li.power.app.beaconer.MainActivity;
import li.power.app.beaconer.R;

import java.nio.ByteBuffer;
import java.util.UUID;

public class BeaconService extends Service {
    private static final String TAG = "BeaconService";
    private static final String CHANNEL_ID = "BeaconServiceChannel";
    private static final int NOTIFICATION_ID = 1;
    
    public static final String ACTION_START_BROADCAST = "ACTION_START_BROADCAST";
    public static final String ACTION_STOP_BROADCAST = "ACTION_STOP_BROADCAST";
    
    public static final String EXTRA_UUID = "EXTRA_UUID";
    public static final String EXTRA_MAJOR = "EXTRA_MAJOR";
    public static final String EXTRA_MINOR = "EXTRA_MINOR";
    public static final String EXTRA_TX_POWER = "EXTRA_TX_POWER";
    public static final String EXTRA_INCLUDE_DEVICE_NAME = "EXTRA_INCLUDE_DEVICE_NAME";
    
    private BluetoothAdapter bluetoothAdapter;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advertiseCallback;
    private boolean isAdvertising = false;
    
    private String currentUuid;
    private int currentMajor;
    private int currentMinor;
    private int currentTxPower;
    private boolean currentIncludeDeviceName;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        
        BluetoothManager bluetoothManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        bluetoothAdapter = bluetoothManager.getAdapter();
        
        if (bluetoothAdapter != null) {
            advertiser = bluetoothAdapter.getBluetoothLeAdvertiser();
        }
        
        setupAdvertiseCallback();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            
            if (ACTION_START_BROADCAST.equals(action)) {
                currentUuid = intent.getStringExtra(EXTRA_UUID);
                currentMajor = intent.getIntExtra(EXTRA_MAJOR, 1);
                currentMinor = intent.getIntExtra(EXTRA_MINOR, 1);
                currentTxPower = intent.getIntExtra(EXTRA_TX_POWER, -16);
                currentIncludeDeviceName = intent.getBooleanExtra(EXTRA_INCLUDE_DEVICE_NAME, false);
                
                startAdvertising();
            } else if (ACTION_STOP_BROADCAST.equals(action)) {
                stopAdvertising();
                stopSelf();
            }
        }
        
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stopAdvertising();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel serviceChannel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            serviceChannel.setDescription(getString(R.string.notification_channel_description));
            
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(serviceChannel);
        }
    }

    private void setupAdvertiseCallback() {
        advertiseCallback = new AdvertiseCallback() {
            @Override
            public void onStartSuccess(AdvertiseSettings settingsInEffect) {
                super.onStartSuccess(settingsInEffect);
                Log.d(TAG, "BLE Advertise Started Successfully");
                isAdvertising = true;
                
                // Send broadcast to MainActivity
                Intent intent = new Intent("BEACON_STATUS_CHANGED");
                intent.putExtra("isAdvertising", true);
                intent.putExtra("uuid", currentUuid);
                intent.putExtra("major", currentMajor);
                intent.putExtra("minor", currentMinor);
                intent.putExtra("includeDeviceName", currentIncludeDeviceName);
                intent.setPackage(getPackageName()); // 限制廣播範圍到本應用
                sendBroadcast(intent);
            }

            @Override
            public void onStartFailure(int errorCode) {
                super.onStartFailure(errorCode);
                Log.e(TAG, "BLE Advertise Failed: " + errorCode);
                isAdvertising = false;
                
                // Send broadcast to MainActivity
                Intent intent = new Intent("BEACON_STATUS_CHANGED");
                intent.putExtra("isAdvertising", false);
                intent.putExtra("errorCode", errorCode);
                intent.setPackage(getPackageName()); // 限制廣播範圍到本應用
                sendBroadcast(intent);
                
                stopSelf();
            }
        };
    }

    private void startAdvertising() {
        if (advertiser == null) {
            Log.e(TAG, "Advertiser is null");
            return;
        }

        if (isAdvertising) {
            Log.d(TAG, "Already advertising");
            return;
        }

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .build();

        // Create main advertising data with iBeacon payload
        AdvertiseData.Builder dataBuilder = new AdvertiseData.Builder()
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(0x004C, createIBeaconData(currentUuid, currentMajor, currentMinor, currentTxPower));

        AdvertiseData data = dataBuilder.build();

        // Create scan response data (fallback for device name if main data is too large)
        AdvertiseData scanResponse = null;
        if (currentIncludeDeviceName) {
            scanResponse = new AdvertiseData.Builder()
                    .setIncludeDeviceName(true)
                    .build();
        }

        advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback);

        
        // Start foreground service with notification
        startForeground(NOTIFICATION_ID, createNotification());
    }

    private void stopAdvertising() {
        if (advertiser != null && isAdvertising) {
            advertiser.stopAdvertising(advertiseCallback);
            isAdvertising = false;
            
            // Send broadcast to MainActivity
            Intent intent = new Intent("BEACON_STATUS_CHANGED");
            intent.putExtra("isAdvertising", false);
            intent.putExtra("includeDeviceName", currentIncludeDeviceName);
            intent.setPackage(getPackageName()); // 限制廣播範圍到本應用
            sendBroadcast(intent);
        }
    }

    private byte[] createIBeaconData(String uuid, int major, int minor, int txPower) {
        byte[] data = new byte[23];
        
        // iBeacon prefix
        data[0] = 0x02; // Length
        data[1] = 0x15; // Type
        
        // UUID (16 bytes)
        UUID beaconUuid = UUID.fromString(uuid);
        ByteBuffer bb = ByteBuffer.wrap(data, 2, 16);
        bb.putLong(beaconUuid.getMostSignificantBits());
        bb.putLong(beaconUuid.getLeastSignificantBits());
        
        // Major (2 bytes)
        data[18] = (byte) (major >> 8);
        data[19] = (byte) (major & 0xFF);
        
        // Minor (2 bytes)
        data[20] = (byte) (minor >> 8);
        data[21] = (byte) (minor & 0xFF);
        
        // TX Power (1 byte)
        data[22] = (byte) txPower;
        
        return data;
    }

    private int getTxPowerLevel(int txPower) {
        if (txPower <= -40) return AdvertiseSettings.ADVERTISE_TX_POWER_ULTRA_LOW;
        if (txPower <= -20) return AdvertiseSettings.ADVERTISE_TX_POWER_LOW;
        if (txPower <= -16) return AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM;
        if (txPower <= -12) return AdvertiseSettings.ADVERTISE_TX_POWER_HIGH;
        return AdvertiseSettings.ADVERTISE_TX_POWER_HIGH;
    }

    private Notification createNotification() {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, 
                PendingIntent.FLAG_IMMUTABLE);

        String contentText = getString(R.string.notification_text);
        if (currentUuid != null) {
            contentText = String.format("UUID: %s\nMajor: %d, Minor: %d", 
                    currentUuid.substring(0, 8) + "...", currentMajor, currentMinor);
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(contentText)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(contentText))
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    public static boolean isServiceRunning(Context context) {
        android.app.ActivityManager manager = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        for (android.app.ActivityManager.RunningServiceInfo service : manager.getRunningServices(Integer.MAX_VALUE)) {
            if (BeaconService.class.getName().equals(service.service.getClassName())) {
                return true;
            }
        }
        return false;
    }
}
