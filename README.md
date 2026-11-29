# Home Panel

Android dashboard for the TM4C123GH6PM home-appliance project. It connects to a paired HC-05 over Bluetooth Classic serial (SPP). Android 6 or newer and Bluetooth Classic hardware are required.

## Run on a phone

1. Install the debug APK or open this project in Android Studio and run the app on your phone. To build from the command line, use JDK 17, Android SDK Platform 35, and `./gradlew :app:assembleDebug`.
2. Power the board and pair the HC-05 in the phone's Bluetooth settings. The firmware and HC-05 UART must both use 9600 baud.
3. Open **Home Panel**, tap **Connect**, grant Nearby devices permission if prompted, and select the paired HC-05. The app sends `STATUS?` when the socket opens.
4. Select **On** or **Off** for either appliance. The selected state updates when the board confirms it. Set a whole-number temperature limit to enable the board's threshold alert.
5. Open **Door history** for events recorded during app connections. Each standalone door message is saved to the phone database with its local receipt time. History remains available after disconnecting and reopening the app. Closing the activity ends the connection.

## Firmware integration

Commands and replies are newline-terminated ASCII. Send `TEMP:27.5` every second, `DOOR:OPEN` or `DOOR:CLOSED` on changes, and `ALARM:1` or `ALARM:0` on threshold crossings. Confirm commands by echoing them with an `ACK:` prefix, for example `ACK:LAMP:1` or `ACK:LIMIT:30`.

The brief leaves the status reply format open. An interoperable single-line reply is `STATUS:LAMP:0,PLUG:1,DOOR:CLOSED,TEMP:27.5,ALARM:0`. A door field in that snapshot updates the display without adding a door event.

## Emulator checks

With an Android emulator running, use `./gradlew :app:connectedDebugAndroidTest`. The instrumentation tests launch the actual dashboard and attach a simulated serial board at the byte-stream boundary. They check the commands sent by the controls, board confirmations, temperature alerts, command timeout, disconnect behavior, and door history after reopening the activity. The tests add sample door events to the emulator, so run them on a test device.
