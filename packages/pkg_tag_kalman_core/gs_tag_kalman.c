/*
 * GroundTag (찾아줘) v1.0.0 — 0-GC C11 1D Kalman BLE RSSI Filter & Departure Hysteresis Engine
 * Transpiled from Julia SSOT: packages/pkg_tag_kalman_core/step_tag_rssi_kalman.jl
 */
#include "gs_tag_kalman.h"

#include <math.h>
#include <stddef.h>

static gs_tag_slot_t g_slots[GS_TAG_MAX_SLOTS];

static inline float clampf(float x, float lo, float hi) {
    return x < lo ? lo : (x > hi ? hi : x);
}

static float rssi_to_dist_m(float rssi_hat, float tx_power_dbm) {
    float exponent = (tx_power_dbm - rssi_hat) / 24.0f; /* path-loss n = 2.4 indoor */
    float d = powf(10.0f, exponent);
    return clampf(d, 0.2f, 35.0f);
}

static int32_t dist_to_zone(float dist_m) {
    if (dist_m < 1.5f) return GS_TAG_ZONE_IMMEDIATE;
    if (dist_m < 4.5f) return GS_TAG_ZONE_NEAR;
    if (dist_m < 12.0f) return GS_TAG_ZONE_ROOM;
    return GS_TAG_ZONE_FAR;
}

static int32_t rssi_to_prox_pct(float rssi_hat) {
    /* -95 dBm -> 0%, -45 dBm -> 100% */
    float p = (rssi_hat + 95.0f) * 2.0f;
    return (int32_t)clampf(p + 0.5f, 0.0f, 100.0f);
}

void gs_tag_reset_all(void) {
    for (int32_t i = 0; i < GS_TAG_MAX_SLOTS; i++) {
        gs_tag_reset_slot(i, -59.0f);
    }
}

void gs_tag_reset_slot(int32_t slot, float tx_power_dbm) {
    if (slot < 0 || slot >= GS_TAG_MAX_SLOTS) return;
    gs_tag_slot_t* s = &g_slots[slot];
    s->initialized = 0;
    s->rssi_hat = -70.0f;
    s->variance_p = 10.0f;
    s->tx_power_dbm = (tx_power_dbm >= -85.0f && tx_power_dbm <= -35.0f) ? tx_power_dbm : -59.0f;
    s->dist_m = 5.0f;
    s->last_seen_ms = 0;
    s->seen_streak = 0;
    s->zone = GS_TAG_ZONE_LOST;
    s->alert_latched = 0;
}

void gs_tag_on_rssi(
    int32_t slot,
    float raw_rssi_dbm,
    int64_t now_ms,
    gs_tag_eval_t* __restrict out_eval
) {
    if (slot < 0 || slot >= GS_TAG_MAX_SLOTS) return;
    gs_tag_slot_t* s = &g_slots[slot];
    float meas = clampf(raw_rssi_dbm, -105.0f, -25.0f);

    if (!s->initialized) {
        s->initialized = 1;
        s->rssi_hat = meas;
        s->variance_p = 6.0f;
    } else {
        /* 1D Kalman Predict + Outlier-Damped Measurement Update */
        float q_proc = 0.45f;
        float innov = meas - s->rssi_hat;
        /* Downweight sudden single-packet body-blocking spikes (>14 dB jump) */
        float r_meas = (fabsf(innov) > 14.0f) ? 24.0f : 7.5f;
        float p_pred = s->variance_p + q_proc;
        float k_gain = p_pred / (p_pred + r_meas);
        s->rssi_hat = s->rssi_hat + k_gain * innov;
        s->variance_p = (1.0f - k_gain) * p_pred;
    }

    s->last_seen_ms = now_ms;
    if (s->seen_streak < 1000) s->seen_streak++;
    s->dist_m = rssi_to_dist_m(s->rssi_hat, s->tx_power_dbm);
    s->zone = dist_to_zone(s->dist_m);
    /* Tag returned safely nearby -> clear departure latch */
    if (s->rssi_hat > -88.0f) {
        s->alert_latched = 0;
    }

    if (out_eval) {
        out_eval->rssi_hat = s->rssi_hat;
        out_eval->dist_m = s->dist_m;
        out_eval->zone = s->zone;
        out_eval->fire_departure_alert = 0;
        out_eval->proximity_pct = rssi_to_prox_pct(s->rssi_hat);
    }
}

void gs_tag_tick(
    int32_t slot,
    int64_t now_ms,
    int64_t depart_timeout_ms,
    gs_tag_eval_t* __restrict out_eval
) {
    if (slot < 0 || slot >= GS_TAG_MAX_SLOTS) return;
    gs_tag_slot_t* s = &g_slots[slot];
    int32_t fire = 0;
    int64_t timeout = (depart_timeout_ms >= 4000) ? depart_timeout_ms : 12000;

    if (s->initialized && s->last_seen_ms > 0) {
        int64_t age = now_ms - s->last_seen_ms;
        if (age >= timeout) {
            s->zone = GS_TAG_ZONE_LOST;
            /* Fire departure alert ONCE only if tag was previously confirmed near the senior! */
            if (!s->alert_latched && s->seen_streak >= 2) {
                s->alert_latched = 1;
                fire = 1;
            }
        }
    }

    if (out_eval) {
        out_eval->rssi_hat = s->rssi_hat;
        out_eval->dist_m = s->dist_m;
        out_eval->zone = s->zone;
        out_eval->fire_departure_alert = fire;
        out_eval->proximity_pct = (s->zone == GS_TAG_ZONE_LOST) ? 0 : rssi_to_prox_pct(s->rssi_hat);
    }
}
