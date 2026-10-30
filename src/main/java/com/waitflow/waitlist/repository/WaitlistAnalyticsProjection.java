package com.waitflow.waitlist.repository;

public interface WaitlistAnalyticsProjection {

    long getActiveWaitlists();

    long getNotifiedWaitlists();

    long getConvertedWaitlists();

    long getCanceledWaitlists();
}
