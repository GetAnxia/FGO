package com.fgo.auto.device;

import android.view.Surface;

interface IVdBridge {
    int getDisplayId();
    void setPreviewSurface(in Surface surface);
    void clearPreviewSurface();
    void injectTouch(int action, float x, float y);
}
