# Features are found by name from manifest meta-data and created by reflection.
-keep class * implements com.intuition.szfiles.core.feature.Feature {
    public <init>();
    public static ** INSTANCE;
}
