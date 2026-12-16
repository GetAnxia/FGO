package com.fgo.auto.device;

interface IShellService {
    void destroy();
    int createHeadlessDisplay(String apkPath, int width, int height, int dpi);
    String getLastError();
    void releaseHeadlessDisplay();
    int launchOnDisplay(String packageName, int displayId);
    byte[] screencapPng();
    byte[] screencapDisplayPng(int displayId);
    int execCommand(String cmd);
    String execCommandOutput(String cmd);
}
