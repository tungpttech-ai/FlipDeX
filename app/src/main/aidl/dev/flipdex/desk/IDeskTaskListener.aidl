package dev.flipdex.desk;

oneway interface IDeskTaskListener {
    void onTasksChanged();
    void shortcut(int displayId, int code, boolean down, int metaState, boolean cycling);
    void pointerIcon(int displayId, int iconType);
}
