package android.os;

/** Stand-in for the framework's system API (frameworks/base/core/java/android/os/UpdateEngine.java). */
public class UpdateEngine {
    public static final class ErrorCodeConstants {
        public static final int SUCCESS = 0;
        public static final int UPDATED_BUT_NOT_ACTIVE = 52;
    }
    public static final class UpdateStatusConstants {
        public static final int IDLE = 0;
        public static final int UPDATED_NEED_REBOOT = 6;
    }
    public UpdateEngine() { throw new RuntimeException("stub"); }
    public boolean bind(UpdateEngineCallback callback) { throw new RuntimeException("stub"); }
    public boolean unbind() { throw new RuntimeException("stub"); }
    public void applyPayload(String url, long offset, long size, String[] headerKeyValuePairs) { throw new RuntimeException("stub"); }
}
