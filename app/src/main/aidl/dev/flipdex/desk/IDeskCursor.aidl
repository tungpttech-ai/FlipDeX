package dev.flipdex.desk;

oneway interface IDeskCursor {
    void moved(float x, float y, boolean down);
}
