package com.fvision.localrec;

/**
 * Shared ADAS configuration.
 *
 * The camera is a REAR-facing camera and the dongle feed is RAW (not
 * mirror-flipped): in a raw rear view, image-left is the vehicle's RIGHT
 * side and image-right is the vehicle's LEFT (confirmed live: traffic
 * overtaking on the vehicle's right appears on the left of the screen).
 * MIRRORED=false therefore maps image sides to vehicle sides correctly
 * for lane-departure, overtaking and cut-in warnings. Set to true only
 * if the feed is ever mirror-flipped (rear-view-mirror convention).
 * The preview itself is mirror-flipped for DISPLAY (View scaleX=-1 in
 * MainActivity) so screen-left matches vehicle-left; detector frames stay
 * raw and MIRRORED=false still maps raw image sides to vehicle sides.
 */
public final class AdasConfig {
    // compile-time constant would prevent runtime override in tests/field fixes
    public static volatile boolean MIRRORED = false;
    private AdasConfig() {}
}
