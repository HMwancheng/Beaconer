package li.power.app.beaconer;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import li.power.app.beaconer.services.BeaconService;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    private static final int REQUEST_ENABLE_BT = 1;
    private static final int REQUEST_PERMISSIONS = 2;
    private static final long AUTO_APPLY_DELAY_MS = 800;
    private static final long AUTO_START_DELAY_MS = 800;
    private static final Pattern UUID_PATTERN = Pattern.compile(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    );

    // RSSI range: -100dBm to 0dBm
    private static final int RSSI_MIN = -100;
    private static final int RSSI_MAX = 0;

    // UI Components
    private EditText uuidEditText;
    private Button generateUuidButton;
    private EditText majorEditText;
    private EditText minorEditText;
    private SeekBar rssiSeekBar;
    private TextView rssiValueText;
    private Spinner advertiseModeSpinner;
    private CheckBox includeDeviceNameCheckBox;
    private Button modifyDeviceNameButton;
    private CheckBox autoStartCheckBox;
    private TextView statusText;
    private Button startStopButton;

    // Data
    private SharedPreferences sharedPrefs;
    private BluetoothAdapter bluetoothAdapter;
    private boolean isAdvertising = false;
    private boolean pendingStartBroadcast = false;
    private boolean isLoadingSettings = false;

    private final Handler handler = new Handler(Looper.getMainLooper());

    // Debounced auto apply of parameter changes while advertising
    private final Runnable autoApplyRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isAdvertising) {
                return;
            }
            if (!validateInputs(false) || !isBluetoothEnabled()) {
                return;
            }
            saveSettings(false);
            startServiceWithCurrentSettings();
            Toast.makeText(MainActivity.this, R.string.settings_applied, Toast.LENGTH_SHORT).show();
        }
    };

    private final Runnable autoStartRunnable = new Runnable() {
        @Override
        public void run() {
            maybeAutoStart();
        }
    };

    // Broadcast receiver for service status updates
    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!BeaconService.ACTION_STATUS_CHANGED.equals(intent.getAction())) {
                return;
            }
            boolean advertising = intent.getBooleanExtra(BeaconService.EXTRA_IS_ADVERTISING, false);
            Log.d(TAG, "Advertising status: " + advertising);
            updateAdvertisingStatus(advertising);

            if (advertising) {
                String uuid = intent.getStringExtra("uuid");
                int major = intent.getIntExtra("major", 0);
                int minor = intent.getIntExtra("minor", 0);
                if (uuid == null) {
                    uuid = sharedPrefs.getString(BeaconService.KEY_UUID, "");
                    major = sharedPrefs.getInt(BeaconService.KEY_MAJOR, 1);
                    minor = sharedPrefs.getInt(BeaconService.KEY_MINOR, 1);
                }
                updateStatusText(true, uuid, major, minor);
            } else {
                updateStatusText(false, null, 0, 0);
                if (intent.hasExtra(BeaconService.EXTRA_ERROR_CODE)) {
                    int errorCode = intent.getIntExtra(BeaconService.EXTRA_ERROR_CODE, 0);
                    if (errorCode > 0) {
                        Log.e(TAG, "Broadcast error: " + errorCode);
                        showError(getString(R.string.error_broadcast_failed, errorCode));
                    }
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        initializeViews();
        initializeBluetooth();
        initializeRssiSeekBar();
        setupEventListeners();
        loadSettings();

        // Restore last known state; onResume queries the service for the authoritative state
        if (sharedPrefs.getBoolean(BeaconService.KEY_IS_ADVERTISING, false)) {
            String savedUuid = sharedPrefs.getString(BeaconService.KEY_UUID, "");
            int savedMajor = sharedPrefs.getInt(BeaconService.KEY_MAJOR, 1);
            int savedMinor = sharedPrefs.getInt(BeaconService.KEY_MINOR, 1);
            if (!savedUuid.isEmpty()) {
                updateAdvertisingStatus(true);
                updateStatusText(true, savedUuid, savedMajor, savedMinor);
            }
        }

        checkPermissions();

        // Auto start only on a fresh launch, not on configuration changes.
        // The final decision is made after the service status query in onResume.
        if (savedInstanceState == null && autoStartCheckBox.isChecked()) {
            Log.d(TAG, "Auto start scheduled");
            pendingStartBroadcast = true;
            handler.postDelayed(autoStartRunnable, AUTO_START_DELAY_MS);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(BeaconService.ACTION_STATUS_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
        refreshServiceStatus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterReceiver(statusReceiver);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void initializeViews() {
        uuidEditText = findViewById(R.id.uuidEditText);
        generateUuidButton = findViewById(R.id.generateUuidButton);
        majorEditText = findViewById(R.id.majorEditText);
        minorEditText = findViewById(R.id.minorEditText);
        rssiSeekBar = findViewById(R.id.rssiSeekBar);
        rssiValueText = findViewById(R.id.rssiValueText);
        advertiseModeSpinner = findViewById(R.id.advertiseModeSpinner);
        includeDeviceNameCheckBox = findViewById(R.id.includeDeviceNameCheckBox);
        modifyDeviceNameButton = findViewById(R.id.modifyDeviceNameButton);
        autoStartCheckBox = findViewById(R.id.autoStartCheckBox);
        statusText = findViewById(R.id.statusText);
        startStopButton = findViewById(R.id.startStopButton);

        sharedPrefs = getSharedPreferences(BeaconService.PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void initializeBluetooth() {
        BluetoothManager bluetoothManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        bluetoothAdapter = bluetoothManager.getAdapter();
    }

    private void initializeRssiSeekBar() {
        // SeekBar range 0-100, maps to -100dBm to 0dBm
        rssiSeekBar.setMax(100);
        rssiSeekBar.setProgress(40); // Default to -60dBm
        updateRssiValueText(40);
    }

    private void setupEventListeners() {
        generateUuidButton.setOnClickListener(v -> {
            String newUuid = UUID.randomUUID().toString().toUpperCase();
            uuidEditText.setText(newUuid);
        });

        modifyDeviceNameButton.setOnClickListener(v -> showDeviceNameDialog());

        TextWatcher textWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                onParameterChanged();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        };

        uuidEditText.addTextChangedListener(textWatcher);
        majorEditText.addTextChangedListener(textWatcher);
        minorEditText.addTextChangedListener(textWatcher);

        rssiSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    updateRssiValueText(progress);
                    onParameterChanged();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        advertiseModeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                onParameterChanged();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        includeDeviceNameCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> onParameterChanged());

        autoStartCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!isLoadingSettings) {
                saveSettings(false);
            }
        });

        startStopButton.setOnClickListener(v -> {
            if (isAdvertising) {
                stopBroadcast();
            } else {
                startBroadcast();
            }
        });
    }

    private void onParameterChanged() {
        if (isLoadingSettings) {
            return;
        }
        handler.removeCallbacks(autoApplyRunnable);
        if (isAdvertising) {
            handler.postDelayed(autoApplyRunnable, AUTO_APPLY_DELAY_MS);
        }
    }

    private void loadSettings() {
        isLoadingSettings = true;
        try {
            String savedUuid = sharedPrefs.getString(BeaconService.KEY_UUID, "");
            int savedMajor = sharedPrefs.getInt(BeaconService.KEY_MAJOR, 1);
            int savedMinor = sharedPrefs.getInt(BeaconService.KEY_MINOR, 1);
            int savedRssi = sharedPrefs.getInt(BeaconService.KEY_RSSI, -60);
            boolean savedIncludeDeviceName = sharedPrefs.getBoolean(BeaconService.KEY_INCLUDE_DEVICE_NAME, false);
            boolean savedAutoStart = sharedPrefs.getBoolean(BeaconService.KEY_AUTO_START, false);
            int savedMode = sharedPrefs.getInt(BeaconService.KEY_ADVERTISE_MODE, BeaconService.ADVERTISE_MODE_BALANCED);

            if (!savedUuid.isEmpty()) {
                uuidEditText.setText(savedUuid);
            } else {
                String defaultUuid = UUID.randomUUID().toString().toUpperCase();
                uuidEditText.setText(defaultUuid);
            }

            majorEditText.setText(String.valueOf(savedMajor));
            minorEditText.setText(String.valueOf(savedMinor));
            includeDeviceNameCheckBox.setChecked(savedIncludeDeviceName);
            autoStartCheckBox.setChecked(savedAutoStart);

            if (savedMode < BeaconService.ADVERTISE_MODE_LOW_POWER || savedMode > BeaconService.ADVERTISE_MODE_LOW_LATENCY) {
                savedMode = BeaconService.ADVERTISE_MODE_BALANCED;
            }
            advertiseModeSpinner.setSelection(savedMode);

            // Set RSSI SeekBar: convert -100~0 dBm to 0~100 progress
            int progress = savedRssi - RSSI_MIN;
            rssiSeekBar.setProgress(progress);
            updateRssiValueText(progress);
        } finally {
            isLoadingSettings = false;
        }
        updateButtonState();
    }

    private void saveSettings(boolean showToast) {
        if (!validateInputs()) {
            return;
        }

        String uuid = uuidEditText.getText().toString().trim();
        int major = Integer.parseInt(majorEditText.getText().toString().trim());
        int minor = Integer.parseInt(minorEditText.getText().toString().trim());
        int rssi = progressToRssi(rssiSeekBar.getProgress());
        boolean includeDeviceName = includeDeviceNameCheckBox.isChecked();
        boolean autoStart = autoStartCheckBox.isChecked();
        int advertiseMode = advertiseModeSpinner.getSelectedItemPosition();
        if (advertiseMode < 0) {
            advertiseMode = BeaconService.ADVERTISE_MODE_BALANCED;
        }

        sharedPrefs.edit()
                .putString(BeaconService.KEY_UUID, uuid)
                .putInt(BeaconService.KEY_MAJOR, major)
                .putInt(BeaconService.KEY_MINOR, minor)
                .putInt(BeaconService.KEY_RSSI, rssi)
                .putBoolean(BeaconService.KEY_INCLUDE_DEVICE_NAME, includeDeviceName)
                .putBoolean(BeaconService.KEY_AUTO_START, autoStart)
                .putInt(BeaconService.KEY_ADVERTISE_MODE, advertiseMode)
                .apply();

        if (showToast) {
            Toast.makeText(this, getString(R.string.success_settings_saved), Toast.LENGTH_SHORT).show();
        }
    }

    private boolean validateInputs() {
        return validateInputs(true);
    }

    private boolean validateInputs(boolean showErrors) {
        String uuid = uuidEditText.getText().toString().trim();
        String majorStr = majorEditText.getText().toString().trim();
        String minorStr = minorEditText.getText().toString().trim();

        // Validate UUID
        if (uuid.isEmpty() || !UUID_PATTERN.matcher(uuid).matches()) {
            if (showErrors) {
                showError(getString(R.string.error_invalid_uuid));
                uuidEditText.requestFocus();
            }
            return false;
        }

        // Validate Major
        try {
            int major = Integer.parseInt(majorStr);
            if (major < 0 || major > 65535) {
                if (showErrors) {
                    showError(getString(R.string.error_invalid_major));
                    majorEditText.requestFocus();
                }
                return false;
            }
        } catch (NumberFormatException e) {
            if (showErrors) {
                showError(getString(R.string.error_invalid_major));
                majorEditText.requestFocus();
            }
            return false;
        }

        // Validate Minor
        try {
            int minor = Integer.parseInt(minorStr);
            if (minor < 0 || minor > 65535) {
                if (showErrors) {
                    showError(getString(R.string.error_invalid_minor));
                    minorEditText.requestFocus();
                }
                return false;
            }
        } catch (NumberFormatException e) {
            if (showErrors) {
                showError(getString(R.string.error_invalid_minor));
                minorEditText.requestFocus();
            }
            return false;
        }

        return true;
    }

    private boolean hasCorePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void checkPermissions() {
        List<String> permissions = new ArrayList<>();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }

        if (!permissions.isEmpty()) {
            ActivityCompat.requestPermissions(this, permissions.toArray(new String[0]), REQUEST_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_PERMISSIONS) {
            return;
        }

        if (!hasCorePermissions()) {
            showError(getString(R.string.error_permission_denied));
        }
        if (pendingStartBroadcast) {
            maybeAutoStart();
        }
    }

    private void maybeAutoStart() {
        if (!pendingStartBroadcast) {
            return;
        }
        if (!autoStartCheckBox.isChecked() || isAdvertising) {
            pendingStartBroadcast = false;
            return;
        }
        if (!hasCorePermissions()) {
            // Wait for the permission result
            return;
        }
        pendingStartBroadcast = false;
        startBroadcast();
    }

    private boolean isBluetoothEnabled() {
        try {
            return bluetoothAdapter != null && bluetoothAdapter.isEnabled();
        } catch (SecurityException e) {
            return false;
        }
    }

    private void startBroadcast() {
        pendingStartBroadcast = false;
        handler.removeCallbacks(autoStartRunnable);

        if (!validateInputs()) {
            return;
        }

        if (!hasCorePermissions()) {
            pendingStartBroadcast = true;
            checkPermissions();
            return;
        }

        if (bluetoothAdapter == null) {
            showError(getString(R.string.error_bluetooth_not_supported));
            return;
        }

        if (!bluetoothAdapter.isEnabled()) {
            Intent enableBtIntent = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            startActivityForResult(enableBtIntent, REQUEST_ENABLE_BT);
            return;
        }

        if (bluetoothAdapter.getBluetoothLeAdvertiser() == null) {
            showError(getString(R.string.error_advertising_not_supported));
            return;
        }

        saveSettings(false);
        startServiceWithCurrentSettings();
    }

    private void startServiceWithCurrentSettings() {
        String uuid = uuidEditText.getText().toString().trim();
        int major = Integer.parseInt(majorEditText.getText().toString().trim());
        int minor = Integer.parseInt(minorEditText.getText().toString().trim());
        int rssi = progressToRssi(rssiSeekBar.getProgress());
        boolean includeDeviceName = includeDeviceNameCheckBox.isChecked();
        int advertiseMode = advertiseModeSpinner.getSelectedItemPosition();
        if (advertiseMode < 0) {
            advertiseMode = BeaconService.ADVERTISE_MODE_BALANCED;
        }

        Intent serviceIntent = new Intent(this, BeaconService.class);
        serviceIntent.setAction(BeaconService.ACTION_START_BROADCAST);
        serviceIntent.putExtra(BeaconService.EXTRA_UUID, uuid);
        serviceIntent.putExtra(BeaconService.EXTRA_MAJOR, major);
        serviceIntent.putExtra(BeaconService.EXTRA_MINOR, minor);
        serviceIntent.putExtra(BeaconService.EXTRA_TX_POWER, rssi);
        serviceIntent.putExtra(BeaconService.EXTRA_INCLUDE_DEVICE_NAME, includeDeviceName);
        serviceIntent.putExtra(BeaconService.EXTRA_ADVERTISE_MODE, advertiseMode);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }

    private void stopBroadcast() {
        handler.removeCallbacks(autoApplyRunnable);
        if (BeaconService.isServiceRunning(this)) {
            Intent serviceIntent = new Intent(this, BeaconService.class);
            serviceIntent.setAction(BeaconService.ACTION_STOP_BROADCAST);
            startService(serviceIntent);
        } else {
            sharedPrefs.edit().putBoolean(BeaconService.KEY_IS_ADVERTISING, false).apply();
            updateAdvertisingStatus(false);
            updateStatusText(false, null, 0, 0);
        }
    }

    private void refreshServiceStatus() {
        if (BeaconService.isServiceRunning(this)) {
            Intent serviceIntent = new Intent(this, BeaconService.class);
            serviceIntent.setAction(BeaconService.ACTION_QUERY_STATUS);
            startService(serviceIntent);
        } else {
            if (sharedPrefs.getBoolean(BeaconService.KEY_IS_ADVERTISING, false)) {
                sharedPrefs.edit().putBoolean(BeaconService.KEY_IS_ADVERTISING, false).apply();
            }
            updateAdvertisingStatus(false);
            updateStatusText(false, null, 0, 0);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_ENABLE_BT) {
            if (resultCode == RESULT_OK) {
                startBroadcast();
            } else {
                showError(getString(R.string.error_bluetooth_not_enabled));
            }
        }
    }

    private void updateAdvertisingStatus(boolean advertising) {
        isAdvertising = advertising;
        updateButtonState();
    }

    private void updateButtonState() {
        startStopButton.setText(getString(isAdvertising ? R.string.stop_broadcast : R.string.start_broadcast));
        startStopButton.setEnabled(true);
    }

    private void updateStatusText(boolean advertising, String uuid, int major, int minor) {
        if (advertising && uuid != null) {
            String shortUuid = uuid.length() > 8 ? uuid.substring(0, 8) + "..." : uuid;
            statusText.setText(getString(R.string.status_running, shortUuid, major, minor));
        } else {
            statusText.setText(getString(R.string.status_stopped));
        }
    }

    private void showError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void updateRssiValueText(int progress) {
        int rssi = progressToRssi(progress);
        rssiValueText.setText(getString(R.string.rssi_value, rssi));
    }

    private int progressToRssi(int progress) {
        // Convert SeekBar progress (0-100) to RSSI (-100 to 0 dBm)
        return Math.min(RSSI_MAX, RSSI_MIN + progress);
    }

    private void showDeviceNameDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.device_name_dialog_title))
               .setMessage(getString(R.string.device_name_dialog_message))
               .setPositiveButton(getString(R.string.custom_name_option), (dialog, which) -> showCustomNameDialog())
               .setNegativeButton(getString(R.string.phone_name_option), (dialog, which) -> usePhoneName())
               .setNeutralButton(android.R.string.cancel, null)
               .show();
    }

    private void showCustomNameDialog() {
        EditText editText = new EditText(this);
        editText.setHint(getString(R.string.custom_name_hint));

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    String currentName = bluetoothAdapter.getName();
                    if (currentName != null) {
                        editText.setText(currentName);
                    }
                }
            } else {
                String currentName = bluetoothAdapter.getName();
                if (currentName != null) {
                    editText.setText(currentName);
                }
            }
        } catch (SecurityException ignored) {
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.device_name_dialog_title))
               .setView(editText)
               .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                   String newName = editText.getText().toString().trim();
                   if (!newName.isEmpty()) {
                       setBluetoothName(newName);
                   }
               })
               .setNegativeButton(android.R.string.cancel, null)
               .show();
    }

    private void usePhoneName() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    showError(getString(R.string.error_bluetooth_name_permission));
                    return;
                }
            }
            setBluetoothName(android.os.Build.MODEL);
        } catch (SecurityException e) {
            showError(getString(R.string.error_bluetooth_name_permission));
        }
    }

    private void setBluetoothName(String name) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    showError(getString(R.string.error_bluetooth_name_permission));
                    return;
                }
            }

            if (bluetoothAdapter != null) {
                boolean success = bluetoothAdapter.setName(name);
                if (success) {
                    Toast.makeText(this, getString(R.string.device_name_updated, name), Toast.LENGTH_SHORT).show();
                    onParameterChanged();
                } else {
                    showError(getString(R.string.error_set_device_name_failed));
                }
            }
        } catch (SecurityException e) {
            showError(getString(R.string.error_bluetooth_name_permission));
        }
    }
}
