# What R8 can't work out by itself. The libraries bring their own rules; these are only the app's.

# Compose asks about folding screens through classes that come with the device, if it has them.
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**

# Compose's resources look for these only while an app is being tested.
-dontwarn androidx.test.platform.app.**

# When something can't be reached, the message names the reason.
-keepnames class * extends java.lang.Throwable
