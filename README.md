# Rogers Door Control

> **iPhone users:** see [`web/`](web/README.md) for the web-app version, hosted on a shop PC.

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
```

A password is optional. When **Controller requires a password** is turned on in Settings,
the app adds HTTP Basic authentication (`admin:<password>`).

## Features
- Four large door buttons with **press-and-hold** to operate, so a door can't be opened
  by a pocket press. You can switch this to **tap and confirm** instead.
- Each button stays locked while its relay is pulsing, so a double-tap can't reverse a door.
- Live status from `state.xml`. Optionally, if door-position switches are wired to the
  controller's inputs, each door shows **Open / Closed**.
- **Finds the controller automatically.** On first launch the app checks every address on the
  phone's Wi-Fi network, saves the controller it finds, and connects. No setup is needed.
  You can also start a search with the **Find controller** button in Settings.
- **Debug mode** (in Settings) shows the activity log and the controller's address on the main screen.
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
1. Connect the phone to the shop Wi-Fi and open the app. It searches for the controller and
   connects by itself.
2. If it can't find the controller, tap **Settings**, then either tap **Find controller** or type in the IP address.
3. Rename the doors if you like, then tap **SAVE**.

## Using a logo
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
- The app connects to the controller directly on the shop network. Remote access and the
  ControlByWeb cloud aren't used.
- If the controller's IP address ever changes, open Settings, tap **Find controller**, pick the new address, and tap **SAVE**.
- The PIN and password are stored in the app's private storage on the phone.
