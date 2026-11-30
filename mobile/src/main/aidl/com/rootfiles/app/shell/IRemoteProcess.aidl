package com.rootfiles.app.shell;

/** A command running inside the Shizuku user service. */
interface IRemoteProcess {
    ParcelFileDescriptor getInput();
    ParcelFileDescriptor getOutput();
    ParcelFileDescriptor getError();
    int waitFor();
    boolean isAlive();
    int exitValue();
    void destroy();
}
