RAM MONITOR BY DANGI  (Android app - source project)
====================================================

App kya dikhata hai / What the app shows
 - Total RAM, Free (available) RAM, Used RAM + % bar (har 2 second update / updates every 2 s)
 - Internal storage free / total
 - Haal mein use hue apps (pichhle 3 ghante) + aaj ka screen time
   Recently used apps (last 3 hours) + today's screen time
   -> Pehli baar "Usage Access ON karein" button dabakar app ko permission dein.
   -> First time, tap "Turn ON Usage Access" and allow the app.
 - App pe tap = uski App info (wahan Force stop) / Tap an app = its App info (Force stop there)
 - Hinglish / English button (upar daayein / top right)

Dhyan / Note
 Android 5.1 ke baad koi bhi normal app doosre apps ki asli running list aur unki RAM
 nahi dekh sakta. Asli running apps + har app ki RAM + Force stop ke liye PC tool
 "Android Debloater by Dangi" > "Running apps + RAM" button use karein.
 Since Android 5.1 no normal app can read the real running list / per-app RAM of other
 apps. For that, use the PC tool "Android Debloater by Dangi" > "Running apps + RAM".

---------------------------------------------------------------
APK KAISE BANAYEIN / HOW TO BUILD THE APK
---------------------------------------------------------------
Tareeka 1 - Android Studio (aapke PC pe)
 1. Android Studio install karein: https://developer.android.com/studio
 2. File > Open > ye "RamMonitor" folder chunein. Gradle sync khatam hone dein (pehli baar internet chahiye).
 3. Build > Build App Bundle(s) / APK(s) > Build APK(s)
 4. "locate" dabayein -> app\build\outputs\apk\debug\app-debug.apk
 5. Phone mein daalne ke liye: Android Debloater by Dangi > "PC se APK install..." (ya file phone mein copy karke kholein)

Tareeka 2 - GitHub (bina Android Studio)
 1. GitHub pe naya repository banayein aur ye poora folder upload/push karein.
 2. "Actions" tab > "Build APK" apne aap chalega (ya "Run workflow" dabayein).
 3. Khatam hone pe usi run ke neeche "Artifacts" > RamMonitor-apk download karein (andar APK hai).

Method 1 - Android Studio: File > Open > this folder > wait for Gradle sync >
           Build > Build APK(s) > app/build/outputs/apk/debug/app-debug.apk
Method 2 - GitHub: push this folder to a new repo > Actions > "Build APK" >
           download the "RamMonitor-apk" artifact.

Tech: Java, minSdk 23 (Android 6+), targetSdk 34, koi extra library nahi / no extra libraries.
