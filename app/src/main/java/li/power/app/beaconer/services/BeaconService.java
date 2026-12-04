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
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import li.power.app.beaconer.MainActivity;
import li.power.app.beaconer.R;

import java.nio.ByteBuffer;
import java.util.UUID;

public class BeaconService extends Service {
    private static final String TAG = "BeaconService";
    private static final String CHANNEL_ID = "BeaconServiceChannel";
    private static final int NOTIFICATION_ID = 1;
    private static final int RESTART_DELAY_MS = 500;
    private static final int RETRY_DELAY_MS = 1000;
    private static final int MAX_RETRY = 1;

    public static final String ACTION_START_BROADCAST = "ACTION_START_BROADCAST";
    public static final String ACTION_STOP_BROADCAST = "ACTION_STOP_BROADCAST";
    public static final String ACTION_RESTART_BROADCAST = "ACTION_RESTART_BROADCAST";
    public static final String ACTION_QUERY_STATUS = "ACTION_QUERY_STATUS";
    public static final String ACTION_STATUS_CHANGED = "BEACON_STATUS_CHANGED";

    public static final String EXTRA_UUID = "EXTRA_UUID";
    public static final String EXTRA_MAJOR = "EXTRA_MAJOR";
    public static final String EXTRA_MINOR = "EXTRA_MINOR";
    public static final String EXTRA_TX_POWER = "EXTRA_TX_POWER";
    public static final String EXTRA_INCLUDE_DEVICE_NAME = "EXTRA_INCLUDE_DEVICE_NAME";
    public static final String EXTRA_ADVERTISE_MODE = "EXTRA_ADVERTISE_MODE";

    public static final String EXTRA_IS_ADVERTISING = "isAdvertising";
    public static final String EXTRA_ERROR_CODE = "errorCode";

    // SharedPreferences keys, also used by MainActivity
    public static final String PREFS_NAME = "BeaconPrefs";
    public static final String KEY_UUID = "uuid";
    public static final String KEY_MAJOR = "major";
    public static final String KEY_MINOR = "minor";
    public static final String KEY_RSSI = "rssi";
    public static final String KEY_INCLUDE_DEVICE_NAME = "include_device_name";
    public static final String KEY_AUTO_START = "auto_start";
    public static final String KEY_ADVERTISE_MODE = "advertise_mode";
    public static final String KEY_IS_ADVERTISING = "is_advertising";

    // Advertise interval options (indices match the spinner entries)
    public static final int ADVERTISE_MODE_LOW_POWER = 0;
    public static final int ADVERTISE_MODE_BALANCED = 1;
    public static final int ADVERTISE_MODE_LOW_LATENCY = 2;

    private BluetoothAdapter bluetoothAdapter;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advertiseCallback;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isAdvertising = false;
    private boolean shouldBeAdvertising = false;
    private boolean foregroundStarted = false;
    private int retryCount = 0;

    private String currentUuid;
    private int currentMajor;
    private int currentMinor;
    private int currentTxPower;
    private boolean currentIncludeDeviceName;
    private int currentAdvertiseMode;

    private final Runnable restartRunnable = new Runnable() {
        @Override
        public void run() {
            startAdvertising();
        }
    };

    private final BroadcastReceiver bluetoothStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                return;
            }
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                Log.d(TAG, "Bluetooth turned off, advertising lost");
                handler.removeCallbacks(restartRunnable);
                isAdvertising = false;
                persistAdvertisingState(false);
                sendStatusBroadcast(false, 0);
            } else if (state == BluetoothAdapter.STATE_ON) {
                Log.d(TAG, "Bluetooth turned on");
                acquireBluetooth();
                if (shouldBeAdvertising) {
                    ensureForeground();
                    startAdvertising();
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        createNotificationChannel();
        acquireBluetooth();
        setupAdvertiseCallback();
        ContextCompat.registerReceiver(this, bluetoothStateReceiver,
                new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            // System restarted the service (START_STICKY): resume only if it was advertising
            loadSettingsFromPrefs();
            if (prefs.getBoolean(KEY_IS_ADVERTISING, false)) {
                Log.d(TAG, "Sticky restart, resuming advertising");
                shouldBeAdvertising = true;
                ensureForeground();
                startAdvertising();
            } else {
                stopSelf();
            }
            return START_STICKY;
        }

        String action = intent.getAction();
        if (ACTION_START_BROADCAST.equals(action)) {
            boolean wasAdvertising = isAdvertising;
            readExtras(intent);
            saveSettingsToPrefs();
            ensureForeground();
            if (wasAdvertising) {
                // Parameters changed while advertising: restart with the new values
                restartAdvertising();
            } else {
                startAdvertising();
            }
        } else if (ACTION_RESTART_BROADCAST.equals(action)) {
            loadSettingsFromPrefs();
            ensureForeground();
            restartAdvertising();
        } else if (ACTION_STOP_BROADCAST.equals(action)) {
            stopAdvertising();
            stopSelf();
        } else if (ACTION_QUERY_STATUS.equals(action)) {
            sendStatusBroadcast(isAdvertising, 0);
            if (!isAdvertising && !foregroundStarted) {
                stopSelf(startId);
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
        handler.removeCallbacksAndMessages(null);
        stopAdvertising();
        try {
            unregisterReceiver(bluetoothStateReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        super.onDestroy();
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
            if (manager != null) {
                manager.createNotificationChannel(serviceChannel);
            }
        }
    }

    private void acquireBluetooth() {
        try {
            BluetoothManager bluetoothManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            if (bluetoothManager == null) {
                return;
            }
            bluetoothAdapter = bluetoothManager.getAdapter();
            if (bluetoothAdapter != null && bluetoothAdapter.isEnabled()) {
                advertiser = bluetoothAdapter.getBluetoothLeAdvertiser();
            } else {
                advertiser = null;
            }
        } catch (SecurityException e) {
            Log.e(TAG, "Missing Bluetooth permission", e);
            advertiser = null;
        }
    }

    private void setupAdvertiseCallback() {
        advertiseCallback = new AdvertiseCallback() {
            @Override
            public void onStartSuccess(AdvertiseSettings settingsInEffect) {
                super.onStartSuccess(settingsInEffect);
                Log.d(TAG, "BLE Advertise Started Successfully");
                isAdvertising = true;
                shouldBeAdvertising = true;
                retryCount = 0;
                persistAdvertisingState(true);
                updateNotification();
                sendStatusBroadcast(true, 0);
            }

            @Override
            public void onStartFailure(int errorCode) {
                super.onStartFailure(errorCode);
                Log.e(TAG, "BLE Advertise Failed: " + errorCode);
                isAdvertising = false;
                persistAdvertisingState(false);

                if (shouldBeAdvertising && retryCount < MAX_RETRY && isRetryableError(errorCode)) {
                    retryCount++;
                    Log.d(TAG, "Retrying advertising, attempt " + retryCount);
                    handler.postDelayed(restartRunnable, RETRY_DELAY_MS);
                    return;
                }

                sendStatusBroadcast(false, errorCode);
                shouldBeAdvertising = false;
                stopSelf();
            }
        };
    }

    private boolean isRetryableError(int errorCode) {
        return errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED
                || errorCode == AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR;
    }

    private void readExtras(Intent intent) {
        currentUuid = intent.getStringExtra(EXTRA_UUID);
        currentMajor = intent.getIntExtra(EXTRA_MAJOR, 1);
        currentMinor = intent.getIntExtra(EXTRA_MINOR, 1);
        currentTxPower = intent.getIntExtra(EXTRA_TX_POWER, -60);
        currentIncludeDeviceName = intent.getBooleanExtra(EXTRA_INCLUDE_DEVICE_NAME, false);
        currentAdvertiseMode = intent.getIntExtra(EXTRA_ADVERTISE_MODE, ADVERTISE_MODE_BALANCED);
        if (currentUuid == null) {
            loadSettingsFromPrefs();
        }
    }

    private void loadSettingsFromPrefs() {
        currentUuid = prefs.getString(KEY_UUID, null);
        currentMajor = prefs.getInt(KEY_MAJOR, 1);
        currentMinor = prefs.getInt(KEY_MINOR, 1);
        currentTxPower = prefs.getInt(KEY_RSSI, -60);
        currentIncludeDeviceName = prefs.getBoolean(KEY_INCLUDE_DEVICE_NAME, false);
        currentAdvertiseMode = prefs.getInt(KEY_ADVERTISE_MODE, ADVERTISE_MODE_BALANCED);
    }

    private void saveSettingsToPrefs() {
        prefs.edit()
                .putString(KEY_UUID, currentUuid)
                .putInt(KEY_MAJOR, currentMajor)
                .putInt(KEY_MINOR, currentMinor)
                .putInt(KEY_RSSI, currentTxPower)
                .putBoolean(KEY_INCLUDE_DEVICE_NAME, currentIncludeDeviceName)
                .putInt(KEY_ADVERTISE_MODE, currentAdvertiseMode)
                .apply();
    }

    private void startAdvertising() {
        handler.removeCallbacks(restartRunnable);

        if (currentUuid == null) {
            Log.e(TAG, "No UUID configured, cannot advertise");
            sendStatusBroadcast(false, AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE);
            stopSelf();
            return;
        }

        if (advertiser == null) {
            acquireBluetooth();
        }
        if (advertiser == null) {
            Log.e(TAG, "Advertiser is null");
            sendStatusBroadcast(false, AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR);
            shouldBeAdvertising = false;
            stopSelf();
            return;
        }

        if (isAdvertising) {
            restartAdvertising();
            return;
        }

        shouldBeAdvertising = true;

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(toAdvertiseMode(currentAdvertiseMode))
                .setTxPowerLevel(getTxPowerLevel(currentTxPower))
                .setConnectable(false)
                .build();

        AdvertiseData data;
        try {
            data = new AdvertiseData.Builder()
                    .setIncludeTxPowerLevel(false)
                    .addManufacturerData(0x004C, createIBeaconData(currentUuid, currentMajor, currentMinor, currentTxPower))
                    .build();
        } catch (IllegalArgumentException e) {
            Log.e(TAG, "Invalid beacon data", e);
            sendStatusBroadcast(false, AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE);
            shouldBeAdvertising = false;
            stopSelf();
            return;
        }

        AdvertiseData scanResponse = null;
        if (currentIncludeDeviceName) {
            scanResponse = new AdvertiseData.Builder()
                    .setIncludeDeviceName(true)
                    .build();
        }

        try {
            advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback);
        } catch (SecurityException e) {
            Log.e(TAG, "Advertising permission denied", e);
            sendStatusBroadcast(false, AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR);
            shouldBeAdvertising = false;
            stopSelf();
        }
    }

    private void restartAdvertising() {
        shouldBeAdvertising = true;
        handler.removeCallbacks(restartRunnable);
        if (advertiser != null && isAdvertising) {
            try {
                advertiser.stopAdvertising(advertiseCallback);
            } catch (Exception e) {
                Log.e(TAG, "stopAdvertising failed", e);
            }
        }
        isAdvertising = false;
        // Give the Bluetooth stack some time before starting again
        handler.postDelayed(restartRunnable, RESTART_DELAY_MS);
    }

    private void stopAdvertising() {
        shouldBeAdvertising = false;
        handler.removeCallbacks(restartRunnable);
        if (advertiser != null && isAdvertising) {
            try {
                advertiser.stopAdvertising(advertiseCallback);
            } catch (Exception e) {
                Log.e(TAG, "stopAdvertising failed", e);
            }
        }
        isAdvertising = false;
        retryCount = 0;
        persistAdvertisingState(false);
        sendStatusBroadcast(false, 0);
    }

    private int toAdvertiseMode(int mode) {
        switch (mode) {
            case ADVERTISE_MODE_LOW_POWER:
                return AdvertiseSettings.ADVERTISE_MODE_LOW_POWER;
            case ADVERTISE_MODE_LOW_LATENCY:
                return AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY;
            default:
                return AdvertiseSettings.ADVERTISE_MODE_BALANCED;
        }
    }

    /**
     * Maps the calibrated RSSI at 1m (-100..0) to a hardware TX power level.
     * The slider is split into four ranges so adjusting it always changes the real signal strength.
     */
    private int getTxPowerLevel(int rssiAtOneMeter) {
        if (rssiAtOneMeter <= -76) return AdvertiseSettings.ADVERTISE_TX_POWER_ULTRA_LOW;
        if (rssiAtOneMeter <= -51) return AdvertiseSettings.ADVERTISE_TX_POWER_LOW;
        if (rssiAtOneMeter <= -26) return AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM;
        return AdvertiseSettings.ADVERTISE_TX_POWER_HIGH;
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

        // Calibrated RSSI at 1 meter (1 byte)
        data[22] = (byte) txPower;

        return data;
    }

    private void ensureForeground() {
        Notification notification = createNotification();
        if (!foregroundStarted) {
            try {
                startForeground(NOTIFICATION_ID, notification);
                foregroundStarted = true;
            } catch (Exception e) {
                Log.e(TAG, "startForeground failed", e);
            }
        } else {
            updateNotification();
        }
    }

    private void updateNotification() {
        if (!foregroundStarted) {
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, createNotification());
        }
    }

    private void persistAdvertisingState(boolean advertising) {
        prefs.edit().putBoolean(KEY_IS_ADVERTISING, advertising).apply();
    }

    private void sendStatusBroadcast(boolean advertising, int errorCode) {
        Intent intent = new Intent(ACTION_STATUS_CHANGED);
        intent.putExtra(EXTRA_IS_ADVERTISING, advertising);
        if (advertising) {
            intent.putExtra("uuid", currentUuid);
            intent.putExtra("major", currentMajor);
            intent.putExtra("minor", currentMinor);
            intent.putExtra("includeDeviceName", currentIncludeDeviceName);
        }
        if (errorCode > 0) {
            intent.putExtra(EXTRA_ERROR_CODE, errorCode);
        }
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }

    private Notification createNotification() {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String contentText;
        if (currentUuid != null) {
            String shortUuid = currentUuid.length() > 8 ? currentUuid.substring(0, 8) + "..." : currentUuid;
            contentText = getString(R.string.notification_content, shortUuid, currentMajor, currentMinor);
        } else {
            contentText = getString(R.string.notification_text);
        }

        Intent restartIntent = new Intent(this, BeaconService.class)
                .setAction(ACTION_RESTART_BROADCAST);
        PendingIntent restartPendingIntent = PendingIntent.getService(this, 1, restartIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stopIntent = new Intent(this, BeaconService.class)
                .setAction(ACTION_STOP_BROADCAST);
        PendingIntent stopPendingIntent = PendingIntent.getService(this, 2, stopIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(contentText)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(contentText))
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(pendingIntent)
                .addAction(R.drawable.ic_restart, getString(R.string.notification_action_restart), restartPendingIntent)
                .addAction(R.drawable.ic_stop, getString(R.string.notification_action_stop), stopPendingIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    public static boolean isServiceRunning(Context context) {
        android.app.ActivityManager manager = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) {
            return false;
        }
        for (android.app.ActivityManager.RunningServiceInfo service : manager.getRunningServices(Integer.MAX_VALUE)) {
            if (BeaconService.class.getName().equals(service.service.getClassName())) {
                return true;
            }
        }
        return false;
    }
}
