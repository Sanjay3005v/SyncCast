# SyncCast 🎵

**SyncCast** is a native Android application designed for ultra-low latency, multi-device synchronized audio playback over local Wi-Fi. One phone acts as a **Host** (capturing audio playback or playing test tones) and streams it to multiple **Client** phones within a tight 5–10 ms synchronization budget.

---

## 📥 Download APK

You can download and install the latest pre-built APK directly onto your Android device:
- **Download:** [SyncCast.apk](release/SyncCast.apk)

### Installation Note:
1. Download the APK file on your Android phone.
2. If prompted, allow "Install from Unknown Sources".
3. Open the app and grant the requested notification and audio permissions.

---

## 📱 How to Use SyncCast

### 1. Host Mode (Streaming Source)
- Select **Host Mode**.
- Tap **Start Capture & Stream**.
- Grant the Android screen/audio capture dialog (*"Start Now"*).
- SyncCast starts its low-latency Wi-Fi and audio background service.

### 2. Join Mode (Synchronized Speaker)
- Ensure your phone is on the **same Wi-Fi network** (or connected to the Host's Wi-Fi hotspot).
- Select **Join Mode**.
- Tap **Connect & Sync**.

---

## 🛠️ Tech Stack & Architecture
- **Language**: Kotlin, Jetpack Compose, Material 3
- **Android Target**: minSdk 29 (Android 10), targetSdk 35 (Android 15)
- **Audio Engine**: 48 kHz stereo 16-bit PCM, 5 ms audio chunking (977-byte packets to prevent IP fragmentation)
- **Network Protocol**:
  - **TCP**: Control channel, handshake, latency negotiation
  - **UDP**: Unicast audio transmission & NTP-style clock synchronization
- **Power & Wi-Fi Management**: Full low-latency Wi-Fi Lock (`WIFI_MODE_FULL_LOW_LATENCY`), MulticastLock, and CPU partial wake locks.
