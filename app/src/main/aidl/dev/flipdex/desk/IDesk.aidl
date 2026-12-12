package dev.flipdex.desk;

import android.view.Surface;
import dev.flipdex.desk.IDeskCursor;
import dev.flipdex.desk.IDeskTaskListener;

interface IDesk {
    void destroy() = 16777114;

    int create(in Surface surface, int width, int height, int dpi) = 1;
    void release() = 2;

    boolean startMouse(int displayId, int width, int height, IDeskCursor cursor) = 3;
    void stopMouse() = 4;

    String[] tasks(int displayId) = 5;
    void showTask(int taskId, int displayId) = 6;
    void closeTask(int taskId) = 7;

    void setLocked(boolean locked) = 8;
    void focusDisplay(int displayId) = 9;

    void touchpadMove(float dx, float dy) = 10;
    void touchpadButton(int buttonBit, boolean down) = 11;
    void touchpadScroll(float dy) = 12;
    void touchpadClick(int buttonBit, boolean doubleClick) = 13;

    void sendKeyEvent(int keyCode, int metaState) = 14;
    void sendText(String text) = 15;
    String execShell(String command) = 16;
    void touchpadScrollXY(float dx, float dy) = 17;
    void launchOnDisplay(String pkg, String component, int targetDisplayId, boolean freeform) = 18;
    boolean resizeTask(int taskId, int left, int top, int right, int bottom) = 19;
    boolean minimizeTask(int taskId, int displayId) = 20;
    boolean setTaskWindowingMode(int taskId, int windowingMode) = 21;
    boolean moveFreeformTask(int taskId, int left, int top, int right, int bottom) = 22;
    boolean refreshMice() = 23;
    boolean updateDensity(int displayId, int dpi) = 24;
    int createWithOptions(in Surface surface, int width, int height, int dpi, boolean nativeShell) = 25;
    boolean launchDesktopHome(int displayId, String component) = 26;
    void setTaskListener(IDeskTaskListener listener) = 27;
    void configureKeyboard(boolean enabled, String preset) = 28;
    boolean coverHomeVisible() = 29;
    boolean setCoverPower(int displayId, boolean enabled) = 30;
    boolean setMediaAudioOutput(int deviceType, String address) = 31;
    String getPreferredMediaAudioOutput() = 32;
    boolean routePlayInput(int displayId, int width, int height) = 33;
}
