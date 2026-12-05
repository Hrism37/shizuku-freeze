package com.example.freeze.shell;

import android.os.Bundle;

interface IShellService {
    /** Shizuku 保留事务号：解绑/进程退出时由 Shizuku 调用。 */
    void destroy() = 16777114;

    /** 以 shell 身份执行一条 /system/bin/sh -c 命令。 */
    Bundle exec(String command, int timeoutSeconds) = 1;
}
