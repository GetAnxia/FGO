package com.fgo.auto.device;

interface IShellService {
    void destroy();
    byte[] screencapPng();
    byte[] screencapDisplayPng(int displayId);
    int execCommand(String cmd);
    String execCommandOutput(String cmd);
}
