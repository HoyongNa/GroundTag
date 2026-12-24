#define _POSIX_C_SOURCE 200809L
#include "gs_tag_kalman.h"

#include <math.h>
#include <stdio.h>

int main(void) {
    gs_tag_reset_all();
    gs_tag_eval_t ev = {0};

    /* 1. Simulate senior holding umbrella nearby (-58 dBm) with one wild body-block spike (-90 dBm) */
    gs_tag_on_rssi(0, -58.0f, 1000, &ev);
    gs_tag_on_rssi(0, -60.0f, 2000, &ev);
    gs_tag_on_rssi(0, -90.0f, 3000, &ev); /* outlier spike must be damped! */
    int ok_spike_damped = (ev.rssi_hat > -70.0f && ev.zone <= GS_TAG_ZONE_NEAR);

    /* 2. Walk away: after 5s no false alert yet */
    gs_tag_tick(0, 8000, 12000, &ev);
    int ok_no_early_alarm = (ev.fire_departure_alert == 0 && ev.zone != GS_TAG_ZONE_LOST);

    /* 3. After 13s unseen: fires departure alert ONCE */
    gs_tag_tick(0, 16000, 12000, &ev);
    int ok_depart_fire = (ev.fire_departure_alert == 1 && ev.zone == GS_TAG_ZONE_LOST);

    /* 4. Tick again at 20s: latched -> zero spam */
    gs_tag_tick(0, 20000, 12000, &ev);
    int ok_no_spam = (ev.fire_departure_alert == 0);

    /* 5. Senior returns to umbrella (-52 dBm): immediate proximity & latch cleared */
    gs_tag_on_rssi(0, -52.0f, 22000, &ev);
    gs_tag_on_rssi(0, -51.0f, 23000, &ev);
    int ok_return = (ev.zone <= GS_TAG_ZONE_NEAR && ev.proximity_pct >= 65);

    if (ok_spike_damped && ok_no_early_alarm && ok_depart_fire && ok_no_spam && ok_return) {
        printf("GROUNDTAG_C11_PASS | 5/5 gates | rssi_hat=%.1fdBm dist=%.2fm prox=%d%% | 0-GC\n",
               ev.rssi_hat, ev.dist_m, ev.proximity_pct);
        return 0;
    }
    printf("GROUNDTAG_C11_FAIL | spike=%d early=%d fire=%d spam=%d ret=%d\n",
           ok_spike_damped, ok_no_early_alarm, ok_depart_fire, ok_no_spam, ok_return);
    return 1;
}
