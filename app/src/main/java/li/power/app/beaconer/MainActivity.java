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
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;

import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
    private static final String PREFS_NAME = "BeaconPrefs";
    private static final String KEY_UUID = "uuid";
    private static final String KEY_MAJOR = "major";
    private static final String KEY_MINOR = "minor";
    private static final String KEY_RSSI = "rssi";
    private static final String KEY_INCLUDE_DEVICE_NAME = "include_device_name";
    private static final String KEY_AUTO_START = "auto_start";
    
    private static final int REQUEST_ENABLE_BT = 1;
    private static final Pattern UUID_PATTERN = Pattern.compile(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    );
    
    // UI Components
    private EditText uuidEditText;
    private Button generateUuidButton;
    private EditText majorEditText;
    private EditText minorEditText;
    private SeekBar rssiSeekBar;
    private TextView rssiValueText;
    private CheckBox includeDeviceNameCheckBox;
    private Button modifyDeviceNameButton;
    private CheckBox autoStartCheckBox;
    private TextView statusText;
    private Button startStopButton;
    
    // Data
    private SharedPreferences sharedPrefs;
    private BluetoothAdapter bluetoothAdapter;
    private boolean isAdvertising = false;
    private boolean parametersChanged = false;
    
    // RSSI range: -100dBm to 0dBm
    private static final int RSSI_MIN = -100;
    private static final int RSSI_MAX = 0;
    
    // Broadcast receiver for service status updates
    private BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Log.d(TAG, "Broadcast received: " + intent.getAction());
            if ("BEACON_STATUS_CHANGED".equals(intent.getAction())) {
                boolean advertising = intent.getBooleanExtra("isAdvertising", false);
                Log.d(TAG, "Advertising status: " + advertising);
                updateAdvertisingStatus(advertising);
                
                if (advertising) {
                    String uuid = intent.getStringExtra("uuid");
                    int major = intent.getIntExtra("major", 0);
                    int minor = intent.getIntExtra("minor", 0);
                    Log.d(TAG, "Broadcasting: UUID=" + uuid + ", Major=" + major + ", Minor=" + minor);
                    updateStatusText(true, uuid, major, minor);
                } else {
                    updateStatusText(false, null, 0, 0);
                    
                    // Check if there was an error
                    if (intent.hasExtra("errorCode")) {
                        int errorCode = intent.getIntExtra("errorCode", 0);
                        Log.e(TAG, "Broadcast error: " + errorCode);
                        showError("廣播啟動失敗，錯誤代碼: " + errorCode);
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
        checkPermissions();
        
        // Check if service is already running
        boolean serviceRunning = BeaconService.isServiceRunning(this);
        Log.d(TAG, "Service running check: " + serviceRunning);
        if (serviceRunning) {
            updateAdvertisingStatus(true);
            // 手動更新狀態文字
            String savedUuid = sharedPrefs.getString(KEY_UUID, "");
            int savedMajor = sharedPrefs.getInt(KEY_MAJOR, 1);
            int savedMinor = sharedPrefs.getInt(KEY_MINOR, 1);
            if (!savedUuid.isEmpty()) {
                updateStatusText(true, savedUuid, savedMajor, savedMinor);
            }
        }
        
        // Auto start if enabled
        if (autoStartCheckBox.isChecked() && !isAdvertising) {
            Log.d(TAG, "Auto starting broadcast");
            startBroadcast();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter("BEACON_STATUS_CHANGED");
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterReceiver(statusReceiver);
    }

    private void initializeViews() {
        uuidEditText = findViewById(R.id.uuidEditText);
        generateUuidButton = findViewById(R.id.generateUuidButton);
        majorEditText = findViewById(R.id.majorEditText);
        minorEditText = findViewById(R.id.minorEditText);
        rssiSeekBar = findViewById(R.id.rssiSeekBar);
        rssiValueText = findViewById(R.id.rssiValueText);
        includeDeviceNameCheckBox = findViewById(R.id.includeDeviceNameCheckBox);
        modifyDeviceNameButton = findViewById(R.id.modifyDeviceNameButton);
        autoStartCheckBox = findViewById(R.id.autoStartCheckBox);
        statusText = findViewById(R.id.statusText);
        startStopButton = findViewById(R.id.startStopButton);
        
        sharedPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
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
        // Generate UUID button
        generateUuidButton.setOnClickListener(v -> {
            String newUuid = UUID.randomUUID().toString().toUpperCase();
            uuidEditText.setText(newUuid);
        });
        
        // Modify Device Name button
        modifyDeviceNameButton.setOnClickListener(v -> {
            showDeviceNameDialog();
        });
        
        // Text change listeners for auto-save
        TextWatcher textWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                parametersChanged = true;
                updateButtonState();
            }
            
            @Override
            public void afterTextChanged(Editable s) {}
        };
        
        uuidEditText.addTextChangedListener(textWatcher);
        majorEditText.addTextChangedListener(textWatcher);
        minorEditText.addTextChangedListener(textWatcher);
        
        // SeekBar listener
        rssiSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    updateRssiValueText(progress);
                    parametersChanged = true;
                    updateButtonState();
                }
            }
            
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}
            
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        
        // Include device name checkbox
        includeDeviceNameCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            parametersChanged = true;
            updateButtonState();
        });
        
        // Auto start checkbox
        autoStartCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            saveSettings();
        });
        
        // Start/Stop button
        startStopButton.setOnClickListener(v -> {
            if (isAdvertising) {
                stopBroadcast();
            } else {
                startBroadcast();
            }
        });
    }

    private void loadSettings() {
        String savedUuid = sharedPrefs.getString(KEY_UUID, "");
        int savedMajor = sharedPrefs.getInt(KEY_MAJOR, 1);
        int savedMinor = sharedPrefs.getInt(KEY_MINOR, 1);
        int savedRssi = sharedPrefs.getInt(KEY_RSSI, -60);
        boolean savedIncludeDeviceName = sharedPrefs.getBoolean(KEY_INCLUDE_DEVICE_NAME, false);
        boolean savedAutoStart = sharedPrefs.getBoolean(KEY_AUTO_START, false);
        
        if (!savedUuid.isEmpty()) {
            uuidEditText.setText(savedUuid);
        } else {
            // Generate a default UUID
            String defaultUuid = UUID.randomUUID().toString().toUpperCase();
            uuidEditText.setText(defaultUuid);
        }
        
        majorEditText.setText(String.valueOf(savedMajor));
        minorEditText.setText(String.valueOf(savedMinor));
        includeDeviceNameCheckBox.setChecked(savedIncludeDeviceName);
        autoStartCheckBox.setChecked(savedAutoStart);
        
        // Set RSSI SeekBar: convert -100~0 dBm to 0~100 progress
        int progress = savedRssi - RSSI_MIN; // -60 - (-100) = 40
        rssiSeekBar.setProgress(progress);
        updateRssiValueText(progress);
        
        parametersChanged = false;
        updateButtonState();
    }

    private void saveSettings() {
        if (!validateInputs()) {
            return;
        }
        
        String uuid = uuidEditText.getText().toString().trim();
        int major = Integer.parseInt(majorEditText.getText().toString().trim());
        int minor = Integer.parseInt(minorEditText.getText().toString().trim());
        int rssi = progressToRssi(rssiSeekBar.getProgress());
        boolean includeDeviceName = includeDeviceNameCheckBox.isChecked();
        boolean autoStart = autoStartCheckBox.isChecked();
        
        SharedPreferences.Editor editor = sharedPrefs.edit();
        editor.putString(KEY_UUID, uuid);
        editor.putInt(KEY_MAJOR, major);
        editor.putInt(KEY_MINOR, minor);
        editor.putInt(KEY_RSSI, rssi);
        editor.putBoolean(KEY_INCLUDE_DEVICE_NAME, includeDeviceName);
        editor.putBoolean(KEY_AUTO_START, autoStart);
        editor.apply();
        
        parametersChanged = false;
        updateButtonState();
        
        Toast.makeText(this, getString(R.string.success_settings_saved), Toast.LENGTH_SHORT).show();
    }

    private boolean validateInputs() {
        String uuid = uuidEditText.getText().toString().trim();
        String majorStr = majorEditText.getText().toString().trim();
        String minorStr = minorEditText.getText().toString().trim();
        
        // Validate UUID
        if (uuid.isEmpty() || !UUID_PATTERN.matcher(uuid).matches()) {
            showError(getString(R.string.error_invalid_uuid));
            uuidEditText.requestFocus();
            return false;
        }
        
        // Validate Major
        try {
            int major = Integer.parseInt(majorStr);
            if (major < 0 || major > 65535) {
                showError(getString(R.string.error_invalid_major));
                majorEditText.requestFocus();
                return false;
            }
        } catch (NumberFormatException e) {
            showError(getString(R.string.error_invalid_major));
            majorEditText.requestFocus();
            return false;
        }
        
        // Validate Minor
        try {
            int minor = Integer.parseInt(minorStr);
            if (minor < 0 || minor > 65535) {
                showError(getString(R.string.error_invalid_minor));
                minorEditText.requestFocus();
                return false;
            }
        } catch (NumberFormatException e) {
            showError(getString(R.string.error_invalid_minor));
            minorEditText.requestFocus();
            return false;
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
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        
        if (!permissions.isEmpty()) {
            ActivityCompat.requestPermissions(this, permissions.toArray(new String[0]), 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        
        boolean allGranted = true;
        for (int result : grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) {
                allGranted = false;
                break;
            }
        }
        
        if (!allGranted) {
            showError(getString(R.string.error_permission_denied));
        }
    }

    private void startBroadcast() {
        Log.d(TAG, "startBroadcast called");
        if (!validateInputs()) {
            Log.e(TAG, "Input validation failed");
            return;
        }
        
        // Check Bluetooth
        if (bluetoothAdapter == null) {
            Log.e(TAG, "Bluetooth adapter is null");
            showError(getString(R.string.error_bluetooth_not_supported));
            return;
        }
        
        if (!bluetoothAdapter.isEnabled()) {
            Log.d(TAG, "Bluetooth not enabled, requesting enable");
            Intent enableBtIntent = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            startActivityForResult(enableBtIntent, REQUEST_ENABLE_BT);
            return;
        }
        
        if (bluetoothAdapter.getBluetoothLeAdvertiser() == null) {
            Log.e(TAG, "Bluetooth LE advertiser is null");
            showError(getString(R.string.error_advertising_not_supported));
            return;
        }
        
        // Save settings before starting
        saveSettings();
        
        // Start service
        String uuid = uuidEditText.getText().toString().trim();
        int major = Integer.parseInt(majorEditText.getText().toString().trim());
        int minor = Integer.parseInt(minorEditText.getText().toString().trim());
        int rssi = progressToRssi(rssiSeekBar.getProgress());
        boolean includeDeviceName = includeDeviceNameCheckBox.isChecked();
        
        Log.d(TAG, "Starting service with UUID: " + uuid + ", Major: " + major + ", Minor: " + minor);
        
        Intent serviceIntent = new Intent(this, BeaconService.class);
        serviceIntent.setAction(BeaconService.ACTION_START_BROADCAST);
        serviceIntent.putExtra(BeaconService.EXTRA_UUID, uuid);
        serviceIntent.putExtra(BeaconService.EXTRA_MAJOR, major);
        serviceIntent.putExtra(BeaconService.EXTRA_MINOR, minor);
        serviceIntent.putExtra(BeaconService.EXTRA_TX_POWER, rssi);
        serviceIntent.putExtra(BeaconService.EXTRA_INCLUDE_DEVICE_NAME, includeDeviceName);
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
            Log.d(TAG, "Started foreground service");
        } else {
            startService(serviceIntent);
            Log.d(TAG, "Started service");
        }
    }

    private void stopBroadcast() {
        Intent serviceIntent = new Intent(this, BeaconService.class);
        serviceIntent.setAction(BeaconService.ACTION_STOP_BROADCAST);
        startService(serviceIntent);
    }

    @Override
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
        if (isAdvertising) {
            startStopButton.setText(getString(R.string.stop_broadcast));
            startStopButton.setEnabled(true);
        } else {
            if (parametersChanged) {
                startStopButton.setText(getString(R.string.start_broadcast));
            } else {
                startStopButton.setText(getString(R.string.start_broadcast));
            }
            startStopButton.setEnabled(true);
        }
    }

    private void updateStatusText(boolean advertising, String uuid, int major, int minor) {
        if (advertising && uuid != null) {
            String shortUuid = uuid.length() > 8 ? uuid.substring(0, 8) + "..." : uuid;
            String status = getString(R.string.status_running, shortUuid, major, minor);
            statusText.setText(status);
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
        return RSSI_MIN + progress;
    }

    private void showDeviceNameDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.device_name_dialog_title))
               .setMessage(getString(R.string.device_name_dialog_message))
               .setPositiveButton(getString(R.string.custom_name_option), (dialog, which) -> {
                   showCustomNameDialog();
               })
               .setNegativeButton(getString(R.string.phone_name_option), (dialog, which) -> {
                   usePhoneName();
               })
               .setNeutralButton(android.R.string.cancel, null)
               .show();
    }

    private void showCustomNameDialog() {
        EditText editText = new EditText(this);
        editText.setHint(getString(R.string.custom_name_hint));
        
        // Get current device name if available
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
        } catch (SecurityException e) {
            // Ignore if permission not granted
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
            
            String phoneName = android.os.Build.MODEL;
            setBluetoothName(phoneName);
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
                    parametersChanged = true;
                    updateButtonState();
                } else {
                    showError("Failed to set device name");
                }
            }
        } catch (SecurityException e) {
            showError(getString(R.string.error_bluetooth_name_permission));
        }
    }
}
