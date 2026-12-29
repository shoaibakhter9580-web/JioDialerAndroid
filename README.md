# Phone — Native Android +91 JioFiber SIP Dialer

A complete, modular **Native Android Application** (Kotlin + Jetpack Compose Material 3 + Linphone SDK) built directly for your phone — **no PC bridge required**.

## Key Features
- **Default `+91` Everywhere:** Every click on Favorites, Recents, Contacts, Keypad, or Contact Import passes through `PhoneFormat.kt` so 10-digit Indian numbers automatically normalize to `+91`.
- **Material You UI Matching Your Screenshots:**
  - **Home:** Floating search bar + voice search, `All / Missed / Contacts / Non-spam / Spam` chips, 1-tap **Favorites** strip with dedicated **`+ Add`** button, and grouped `Today / Yesterday` call logs.
  - **Contacts:** Lavender **`Create new contact`** pill, **`Import .vcf/.csv`** button, **`Phone`** direct Android phonebook sync, **`Export .vcf`** backup, favorite star toggles, and A–Z grouped white cards.
  - **Keypad:** Live T9/digit **`Suggested`** matches, rounded keypad sheet, `+91` indicator, native DTMF key tones, long-press `0` for `+`, long-press backspace to clear, and green **`Call`** button.
- **Custom App Logo:** Uses your circular blue-gradient phone icon across all Android mipmap densities (`mdpi`–`xxxhdpi`) and inside the app menu drawer.
- **Native Wi-Fi Auto-Detection & SIP Auto-Fill:** `JioWifiDetector.kt` listens to Android `ConnectivityManager`, directly probes `jiofiber.local.html:5068` on Wi-Fi, and auto-fills your JioFiber SIP server (`ue.win.ims.jio.com`), outbound proxy (`jiofiber.local.html:5068`), and `TLS` transport.
- **Real SIP-over-TLS + Automatic SIM Fallback:** `SipEngine.kt` uses the native **Linphone Android SDK** for live SIP-TLS voice calls on port `5068` (with Mute, Speaker, Hold, and DTMF keypad). When away from home Wi-Fi or when SIP isn't registered, `CallManager.kt` automatically dials via your phone's SIM (`+91`).
- **One-Click Cloud APK Build (No Android Studio Required):** Push to GitHub and `.github/workflows/build-apk.yml` automatically compiles an installable `app-debug.apk` you can download straight to your phone!

---

## Folder & File Diagram (What Works in Which File)

```text
JioDialerAndroid/
├── .github/workflows/build-apk.yml          # Auto-compiles downloadable app-debug.apk on GitHub
├── settings.gradle.kts                      # Google, MavenCentral & Linphone Maven repositories
├── build.gradle.kts                         # Root Android Gradle Plugin & Kotlin config
├── gradle.properties                        # AndroidX & Kotlin build properties
├── sample-contacts/                         # Test .vcf and .csv files for Contact Import
│   ├── sample-contacts.vcf
│   └── sample-contacts.csv
│
└── app/
    ├── build.gradle.kts                     # Jetpack Compose Material 3 + Linphone SDK dependencies
    └── src/main/
        ├── AndroidManifest.xml              # Wi-Fi, Mic, Contacts & Phone Call permissions
        ├── res/
        │   ├── mipmap-*/ic_launcher.png     # Your circular blue phone icon (all screen sizes)
        │   ├── drawable/ic_app_logo.png     # High-res 512x512 logo for side drawer
        │   └── values/                      # App name ("Phone") & Material light status bar theme
        │
        └── java/com/jiodialer/app/
            ├── MainActivity.kt              # App entry point, permissions, file picker, nav bar
            ├── model/
            │   └── Models.kt                # Data classes (Contact, CallLogItem, SipConfig, CallState)
            ├── utils/
            │   ├── PhoneFormat.kt           # Enforces +91 default country code & T9 search matching
            │   └── AvatarColors.kt          # Material You pastel avatar palette & initials
            ├── storage/
            │   └── DialerStorage.kt         # On-device persistence for Contacts, Favorites, Logs, SIP
            ├── contacts/
            │   ├── ContactImporter.kt       # Parses .vcf & .csv files + syncs Android phonebook
            │   └── ContactExporter.kt       # Exports contacts backup to .vcf
            ├── sip/
            │   ├── JioWifiDetector.kt       # Detects Wi-Fi & probes jiofiber.local.html:5068 natively
            │   └── SipEngine.kt             # Real Linphone SDK SIP-over-TLS + RTP audio & DTMF
            ├── calling/
            │   └── CallManager.kt           # Central call function: +91 -> JioFiber SIP or Phone SIM
            ├── viewmodel/
            │   └── DialerViewModel.kt       # Connects UI, Storage, Wi-Fi Detector & CallManager
            └── ui/
                ├── theme/Theme.kt           # Exact Material You light palette
                ├── components/SharedComponents.kt # Avatars, grouped cards, Add Contact & Favorite modals
                ├── home/HomeScreen.kt       # Home UI: Filter chips, 1-tap Favorites (+ Add), Today logs
                ├── contacts/ContactsScreen.kt # Contacts UI: Create, Import .vcf/.csv, Sync Phone, A-Z
                ├── keypad/KeypadScreen.kt   # Keypad UI: Suggested contacts, +91 pill dialpad, Call
                ├── call/CallOverlayScreen.kt # Full-screen live SIP call UI (Mute, Speaker, Hold, End)
                └── settings/SipSettingsDrawer.kt # Side drawer: Wi-Fi status, auto-filled SIP fields
```

---

## How to Get the Installable `.apk` (Without Installing Android Studio!)

1. **Unzip** `JioDialerAndroid.zip`.
2. Create a new repository on GitHub (e.g., `JioDialerAndroid`) and push this folder:
   ```bash
   git init
   git add .
   git commit -m "Initial commit: Native Android +91 JioFiber SIP Dialer"
   git branch -M main
   git remote add origin https://github.com/<YOUR_USERNAME>/JioDialerAndroid.git
   git push -u origin main
   ```
3. Open your repository on GitHub → click the **Actions** tab → open the running **Build Installable Android APK** workflow.
4. Once it finishes (green checkmark, ~3–4 minutes), scroll down to **Artifacts** and download **`Phone-Dialer-APK`**.
5. Unzip it on your Android phone and tap **`app-debug.apk`** to install!

*(If you already have **Android Studio**, you can also just open the unzipped `JioDialerAndroid` folder and click **Run ▶** directly onto your phone.)*

---

## First-Time JioFiber SIP Setup on Your Phone

1. Connect your phone to your **JioFiber Wi-Fi**.
2. Open the **Phone** app → tap **☰** (top-left menu).
3. `JioWifiDetector.kt` automatically detects `jiofiber.local.html:5068` and fills **SIP Server** (`ue.win.ims.jio.com`), **Outbound Proxy** (`jiofiber.local.html:5068`), and **Transport** (`TLS`).
4. Enter your JioFiber SIP **Username** and **Password** once and tap **Save & Connect**. *(Saved strictly on your phone — never uploaded to GitHub.)*
5. When on JioFiber Wi-Fi and registered, calls go through **JioFiber SIP-TLS** automatically. When away from home Wi-Fi, calls seamlessly use your phone's **SIM (+91)**.
