package com.gabriel.autoclicker;

/** Compatibility entry point kept so existing Accessibility settings remain valid after updating. */
public class AutoClickAccessibilityServiceV13 extends AutoClickAccessibilityServiceV14 {
    public static AutoClickAccessibilityServiceV13 getInstance() {
        AutoClickAccessibilityServiceV14 service = AutoClickAccessibilityServiceV14.getInstance();
        return service instanceof AutoClickAccessibilityServiceV13
                ? (AutoClickAccessibilityServiceV13) service
                : null;
    }
}
