package com.waitflow.common.error;

/** 예외가 난 Thread에서 불리므로 Database나 외부 호출을 기다리면 안 된다. */
public interface UnhandledExceptionListener {

    void onUnhandledException(UnhandledException exception);
}
