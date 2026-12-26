# BandPulse Android

Android companion for BandPulse Geode. It scans for BLE peripherals advertising Heart Rate Service (0x180D), subscribes to Heart Rate Measurement (0x2A37), stores the last BPM, and exposes it through an Android abstract local socket named `bandpulse`.

**Hardware caveat:** Xiaomi Smart Band 11 Share HR compatibility is not verified yet. This build requires the band to advertise the standard BLE Heart Rate Service while Share HR is active. If Xiaomi uses a proprietary service, the GATT layer must be adapted after inspecting the band's services.

Build with Android Studio, JDK 17, Android Gradle Plugin 8.7.3. Protocol: one line per update, `BPM=<integer>\n`. The last value is retained on disconnect. No account, server, or internet connection is used.
