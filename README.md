# Rogers Door Control

A dedicated garage-door app for **Rogers Two Way Radio (Bemidji, MN)**, replacing the
general-purpose *CBW Mobile* app. It talks to the same ControlByWeb relay board, using the
same commands the old app sent, so nothing on the controller needs to change.

| Relay | Door (default name, can be renamed in Settings) |
|-------|-------------------------------------------------|
| 1     | Door 1                                          |
| 2     | Door 2                                          |
| 3     | Door 3                                          |
| 4     | Outback Door                                    |

Each door press sends a **1-second pulse** (adjustable from 0.5 to 3 s):

```
GET http://<controller>/state.xml?relay{N}State=2&pulseTime{N}=1
Authorization: Basic admin:<password>
```

## Features
- Four large door buttons with **press-and-hold** to operate, so a door can't be opened
  by a pocket press. You can switch this to **tap and confirm** instead.
- Each button stays locked while its relay is pulsing, so a double-tap can't reverse a door.
- Live status from `state.xml`. Optionally, if door-position switches are wired to the
  controller's inputs, each door shows **Open / Closed**.
- A LAN address, plus an optional remote address that is tried automatically when you're
  off-site. A door command is retried on the other address only when the first address
  couldn't be reached at all, so it is never sent twice.
- Activity log of every door operation, with time and success or failure.
- Optional app PIN (4–8 digits) that locks again after 5 minutes in the background.
- Dark, high-contrast interface with Rogers Two Way Radio branding. Runs on Android 8.0 and
  later and targets Android 15.

## Building the APK

### Option A: GitHub (no software to install)
1. Create a private GitHub repository and upload this whole folder to it.
2. Open the **Actions** tab. The **Build APK** workflow runs on every push, or you can start it
   with *Run workflow*.
3. When it finishes, download **RogersDoorControl-apk** from the run page, unzip it, and copy
   `app-debug.apk` to the phone.
4. On the phone, open the APK and allow "Install unknown apps" for your file manager when Android asks.

### Option B: Android Studio
1. Install Android Studio (Ladybug or newer) and choose **File > Open** on this folder.
2. Let Gradle sync, then pick **Build > Build App Bundle(s) / APK(s) > Build APK(s)**.
3. Or plug in the phone with USB debugging on and press **Run**.

## First-time setup on the phone
1. Open the app and tap **Settings** (the gear icon).
2. Enter the controller's IP address, for example `192.168.1.50`. You can copy it from the old CBW app.
3. The username is usually `admin`. Enter the controller's control password.
4. Tap **Test connection**. It should report 4 relays.
5. Rename the doors if you like, then tap **SAVE**.

## Using the real Rogers logo
The red radio-tower badge is a placeholder. To swap in the real logo:
1. Save the logo as a square PNG, about 512×512, named `brand_logo.png`.
2. Delete `app/src/main/res/drawable/brand_logo.xml`.
3. Put `brand_logo.png` in `app/src/main/res/drawable/` and rebuild.

The logo is shown in a circle in the header and on the PIN screen. If your logo has a wide
shape, tell whoever maintains the app to remove `.clip(CircleShape)` from `BrandMark` in
`ui/Components.kt`.

The brand colors are set at the top of `ui/theme/Theme.kt` (`BrandRed`, `BrandNavy`). The launcher
icon is in `res/drawable/ic_launcher_foreground.xml`, and its background color is in `res/values/colors.xml`.

## Notes
- The ControlByWeb **cloud** login from the old app isn't included. This app connects to the
  controller directly, on the LAN or through a forwarded port or DDNS name.
- If you open the controller to the internet, enable HTTPS on it and turn on **Use HTTPS**.
  Plain HTTP sends the password unencrypted.
- The PIN and password are stored in the app's private storage on the phone.
