# R4xCast

Android TV / STB Receiver for **R4xDesk** — mirror an Android phone screen or launch **Mode DeX (`1920x1080`)** over Wi-Fi without an HDMI cable.

## Features
- Built-in ADB TCP client (`dadb`) with persistent RSA keypair (authorize once on your phone)
- Bundles custom `scrcpy-server` (`5.0.1` fork with per-UID audio filtering via `/data/local/tmp/rapscrcpy_audio_uid`)
- Hardware-accelerated H.264 decoding (`MediaCodec` → `SurfaceView`)
- Low-latency raw PCM audio (`48 kHz` stereo → `AudioTrack`)
- Mouse / keyboard / Back input forwarding
- TV/STB D-pad friendly dark UI (`LEANBACK_LAUNCHER` + standard `LAUNCHER`)

## Quick Setup
1. On your Android phone, enable `adb tcpip 5555` (Wireless Debugging or USB once).
2. Install `R4xCast` APK on your STB / Android TV.
3. Open **R4xCast**, enter your phone's IP (e.g. `192.168.8.12`), pick **Mode DeX (1080p)** or **Mirror**, and press **CONNECT KE TV**.
4. Approve the ADB authorization prompt on your phone (once).
5. Press **Back** twice on the TV remote to return to the menu.

Built for the `R4xDesk` ecosystem (`raxixi`).
