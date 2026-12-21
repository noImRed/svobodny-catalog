# The app uses only the Android SDK and org.json (platform classes); no reflection-based libraries.
# Keep the broadcast receiver referenced from the manifest explicitly.
-keep class ru.svobodny.catalog.InstallStatusReceiver { *; }
