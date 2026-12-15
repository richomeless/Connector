package com.richomeless.connector;

/** Live log lines from the daemon service, shown in the terminal-style result view. */
oneway interface IConnectorCallback {
    void onLine(String line);
}
