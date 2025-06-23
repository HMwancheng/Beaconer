# Beaconer

**Android BLE Beacon transmitter app.**  
Supports custom UUID, Major, Minor, Tx Power (RSSI), auto start, and including device name. Simple, open source, and easy to use.

---

## Features

- Customizable UUID, Major, and Minor values
- Adjustable Tx Power (RSSI, from -100dBm to 0dBm)
- Option to include device name in the BLE advertisement
- Auto start broadcasting when the app launches
- Real-time status display and error feedback
- Persistent settings (auto-saved)
- Android 12+ permission management (Bluetooth, Location, Notifications)

## Getting Started

1. Download from [Google Play](https://play.google.com/store/apps/details?id=li.power.app.beaconer) or build from source.
2. Enable Bluetooth and grant required permissions.
3. Set your desired UUID, Major, Minor, and Tx Power.
4. Tap "Start Broadcast" to begin beaconing.

## Permissions

- `BLUETOOTH_ADVERTISE` (Android 12+)
- `ACCESS_FINE_LOCATION`
- `POST_NOTIFICATIONS` (Android 13+)

## Build Instructions

1. Clone this repository.
2. Open in Android Studio.
3. Build and run on your Android device.

## Parameters

| Parameter           | Description                                              |
|---------------------|---------------------------------------------------------|
| UUID                | Unique identifier for the beacon (auto-generated or custom) |
| Major / Minor       | 0–65535, for grouping and identification                |
| Tx Power (RSSI)     | Transmission power, adjustable from -100dBm to 0dBm     |
| Include Device Name | Option to include device name in the BLE advertisement  |
| Auto Start          | Automatically start broadcasting when app launches       |

## Notes

- Not all devices support BLE advertising.
- Ensure Bluetooth and Location permissions are granted.
- Android 12+ requires additional Bluetooth advertising permission.

## Contribution

Feel free to open issues or submit pull requests!

### Support me
[!["Buy Me A Coffee"](https://www.buymeacoffee.com/assets/img/custom_images/orange_img.png)](https://www.buymeacoffee.com/pwrli)
