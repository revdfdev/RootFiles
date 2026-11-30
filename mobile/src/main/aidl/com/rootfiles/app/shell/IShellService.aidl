package com.rootfiles.app.shell;

import com.rootfiles.app.shell.IRemoteProcess;

/** The Shizuku user service: starts commands with Shizuku's identity (shell, or root). */
interface IShellService {
    void destroy() = 16777114; // the number the Shizuku server calls to end the service
    IRemoteProcess start(in String[] command) = 1;
}
