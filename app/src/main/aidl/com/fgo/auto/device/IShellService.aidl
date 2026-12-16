package com.fgo.auto.device;

interface IShellService {
    void destroy();
    byte[] screencapPng();
    int execCommand(String cmd);
    String execCommandOutput(String cmd);
}
