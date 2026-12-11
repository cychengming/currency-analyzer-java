package com.currencyanalyzer.marketdata;

/**
 * Delivers one saved user alert to that user's open live-rate sockets.
 * Legacy alerts have no user and are not pushed.
 */
public interface UserAlertPush {

    void pushToUsername(String username, UserAlertNotice notice);
}
