package android.os;

/** Stand-in for the framework's system API (frameworks/base/core/java/android/os/UpdateEngineCallback.java). */
public abstract class UpdateEngineCallback {
    public abstract void onStatusUpdate(int status, float percent);
    public abstract void onPayloadApplicationComplete(int errorCode);
}
