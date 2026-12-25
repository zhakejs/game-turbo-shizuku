package com.shizuku.gameturbo.shizuku;

interface IShellService {
    void destroy() = 16777114;
    String exec(String command) = 1;
    int getUid() = 2;
}
