package com.example.vu.android;

import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import com.example.vu.android.empowerplant.WebStoreActivity;
import io.sentry.Hint;
import io.sentry.ISpan;
import io.sentry.SamplingContext;
import io.sentry.SentryOptions;
import io.sentry.SentryReplayEvent;
import io.sentry.android.fragment.FragmentLifecycleIntegration;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.sentry.Sentry;
import io.sentry.UserFeedback;
import io.sentry.android.core.SentryAndroid;
import io.sentry.SentryLevel;
import io.sentry.protocol.Feedback;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.SentryId;
import io.sentry.protocol.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static android.content.ContentValues.TAG;


public class MyApplication extends Application {

    private MyBaseActivity mCurrentActivity = null;

    public MyBaseActivity getCurrentActivity () {
        return mCurrentActivity ;
    }
    public void setCurrentActivity (MyBaseActivity mCurrentActivity) {
        this.mCurrentActivity = mCurrentActivity ;
    }

    private String getApplicationName() {
        Context  context = this.getApplicationContext();
        return context.getApplicationInfo().loadLabel(context.getPackageManager()).toString();
    }

    public static volatile Context appContext = null;
    public static volatile boolean isRelaunchedForSend = false;
    /** Random email of this launch's Sentry user, shared with the web store. */
    public static volatile String userEmail = null;

    @Override
    public void onCreate() {
        super.onCreate();
        appContext = getApplicationContext();
        Log.i(TAG, BuildConfig.SE);
        String SE = BuildConfig.SE;

        SentryAndroid.init(this, options -> {

            try {
                PackageInfo pInfo = this.getPackageManager().getPackageInfo(this.getPackageName(), 0);
                String version = pInfo.versionName;
                options.setTag("versionName", pInfo.versionName);
                options.setTag("applicationName", this.getApplicationName());
            } catch (PackageManager.NameNotFoundException e) {
                e.printStackTrace();
            }

            options.addIntegration(
                    new FragmentLifecycleIntegration(
                            MyApplication.this,
                            true,
                            true
                    )
            );

            options.setAttachThreads(true);
            // MyBaseActivity.addAttachment() writes a ~14 MB file for the slow-profiling demo.
            // Envelopes that size fail to upload from tda, so the SDK drops
            // attachments over 5 MB (default is 20 MB). Screenshots and view hierarchies still fit.
            options.setMaxAttachmentSize(5 * 1024 * 1024);
            options.setEnablePerformanceV2(true);
            options.getSessionReplay().setOnErrorSampleRate(1.0);
            options.getSessionReplay().setSessionSampleRate(1.0);
            options.getLogs().setEnabled(true);
            // Connect WebView traces: the Sentry Gradle plugin instruments WebView.loadUrl() to
            // write the current trace as `sentry-trace` / `baggage` <meta> tags, and the web
            // store's pageload continues it. Applies to every WebView, so only list trusted hosts.
            options.getWebViewTracing().setAllowedHosts(
                    Collections.singletonList(WebStoreActivity.HOST));

            options.setBeforeSend((event, hint) -> {

                //Remove PII
                List<SentryException> exceptions = event.getExceptions();
                if(exceptions != null && exceptions.size() > 0){
                    SentryException exception = exceptions.get(0);
                    if("NegativeArraySizeException".equals(exception.getType())) {
                        User user = event.getUser();
                        user.setIpAddress(null);
                    } else if (exception.getType().endsWith("BackendAPIException")) {
                        this.launchUserFeedback(event.getEventId());
                    }
                }


                //event.setExtra("fullStoryURL", this.mCurrentActivity.getFullStorySessionURL());

                if (SE == "tda") {
                    event.setFingerprints(Arrays.asList("{{ default }}", SE, BuildConfig.VERSION_NAME));
                } else if (SE != null || SE.length() != 0) {
                    event.setFingerprints(Arrays.asList("{{ default }}", SE));
                }

                //Drop event
                if (SentryLevel.DEBUG.equals(event.getLevel()))
                    return null;
                else
                    return event;

            });

            options.setTracesSampler(new SentryOptions.TracesSamplerCallback() {
                @Override public @Nullable Double sample(@NotNull SamplingContext samplingContext) {
                    if (isRelaunchedForSend) {
                        Log.i("MyApplication", "Relaunching for send, not sampling traces");
                        return 0.0; // Don't sample traces when relaunching for send
                    }
                    return 1.0;
                }
            });

            options.setBeforeSendReplay(new SentryOptions.BeforeSendReplayCallback() {
                @Override
                public @Nullable SentryReplayEvent execute(@NotNull SentryReplayEvent event,
                    @NotNull Hint hint) {
                    if (isRelaunchedForSend && event.getReplayId() != null &&
                        // only drop replays if it's a current replay after relaunch
                        event.getReplayId().equals(options.getReplayController().getReplayId())) {
                        Log.i("MyApplication", "Relaunching for send, not sending replay event");
                        return null; // Don't send replay events when relaunching for send
                    }
                    return event;
                }
            });
        });

        Sentry.extendAppStart();
        ISpan appStartSpan = Sentry.getExtendedAppStartSpan();
        ISpan initChild = null;
        if (appStartSpan != null) {
            initChild = appStartSpan.startChild("app.init", "Post-init setup");
        }

        String[] allCustomerTypes = {"medium-plan", "large-plan", "small-plan", "enterprise"};
        String customerType = allCustomerTypes[(int) (Math.random() * 4)];
        Sentry.setTag("customerType", customerType);
        Sentry.setTag("se", SE);

        // Set User info on Sentry event using a random email
        String AlphaNumericString = "abcdefghijklmnopqrstuvxyz0123456789";
        Integer n = 4;
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            int index = (int)(AlphaNumericString.length() * Math.random());
            sb.append(AlphaNumericString.charAt(index));
        }
        String email = sb.toString() + "@example.com";
        userEmail = email;

        User user = new User();
        user.setEmail(email);
        Sentry.setUser(user);

        Sentry.setAttribute("customer.plan", customerType);
        Sentry.setAttribute("customer.email", email);

        boolean darkMode = Math.random() > 0.5;
        Sentry.addFeatureFlag("enable-dark-mode", darkMode);
        Sentry.addFeatureFlag("new-checkout-flow", "enterprise".equals(customerType));

        if (initChild != null) {
            initChild.finish();
        }
        Sentry.finishExtendedAppStart();
    }

    private void launchUserFeedback(SentryId sentryId) {
        Sentry.feedback().show(sentryId, options -> {
            options.setFormTitle("Ooops, Checkout Failed!");
            options.setMessagePlaceholder("OMG! What happened??");
            options.setShowName(true);
            options.setShowEmail(true);
            options.setSubmitButtonLabel("Submit");
            options.setCancelButtonLabel("Cancel");
            options.setUseSentryUser(true);
        });
    }

}
