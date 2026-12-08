# Tauri finds the plugins' commands and argument classes by reflection.
-keep class com.shenzhen.friends.FriendsPlugin { *; }
-keep @app.tauri.annotation.InvokeArg class com.shenzhen.friends.** { *; }
-keep class app.shenzhen.friends.nearby.NearbyPlugin { *; }
-keep @app.tauri.annotation.InvokeArg class app.shenzhen.friends.nearby.** { *; }
# The platform calls BluetoothGattCallback.onConnectionUpdated, hidden from the SDK, so R8 cannot see it is an override.
-keepclassmembers class app.shenzhen.friends.nearby.** extends android.bluetooth.BluetoothGattCallback {
    public void onConnectionUpdated(android.bluetooth.BluetoothGatt, int, int, int, int);
}
# Test builds only: the network-conditions tool's cellular binding (src/netsim/), found by reflection when compiled in.
-keep class app.shenzhen.friends.netsim.** { *; }
# Friends in an app without Tauri (docs/android-embedding.md), beside the plugin's own rules
# (tauri/android/consumer-rules.pro), which keep its commands and argument classes.
# The library calls the bridge by name and finds the facade's natives by their names.
-keep class app.shenzhen.friends.embed.Bridge { *; }
-keepclasseswithmembernames class app.shenzhen.friends.embed.SZFriendsNative { native <methods>; }
# Commands, activity callbacks and argument classes are found by these annotations, and arguments bind by their
# fields' generic types (List<List<String>>, Map<String, String>).
-keep @interface app.tauri.annotation.**
-keepattributes RuntimeVisibleAnnotations,Signature,InnerClasses,EnclosingMethod
# One Friends per phone (ADR 0030): HomeService finds the embedded core by this name.
-keep class app.shenzhen.friends.embed.HomeCore { public static ** INSTANCE; *; }
# The library's own classes (plugin/): the panel's page calls PanelBridge by its JavaScript interface's method names.
-keepclassmembers class app.shenzhen.friends.plugin.PanelBridge {
    @android.webkit.JavascriptInterface <methods>;
}
