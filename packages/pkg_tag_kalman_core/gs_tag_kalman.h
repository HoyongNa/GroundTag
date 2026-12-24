#ifndef GS_TAG_KALMAN_H
#define GS_TAG_KALMAN_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define GS_TAG_MAX_SLOTS 16

#define GS_TAG_ZONE_IMMEDIATE 0 /* < 1.5m: 바로 옆에 있어요 */
#define GS_TAG_ZONE_NEAR      1 /* < 4.5m: 가까이 있어요 */
#define GS_TAG_ZONE_ROOM      2 /* < 12m:  근처에 있어요 */
#define GS_TAG_ZONE_FAR       3 /* >= 12m: 멀어지고 있어요 */
#define GS_TAG_ZONE_LOST      4 /* 이탈:   놓고 오셨어요! */

typedef struct {
    int32_t initialized;
    float rssi_hat;
    float variance_p;
    float tx_power_dbm;
    float dist_m;
    int64_t last_seen_ms;
    int32_t seen_streak;
    int32_t zone;
    int32_t alert_latched;
} gs_tag_slot_t;

typedef struct {
    float rssi_hat;
    float dist_m;
    int32_t zone;
    int32_t fire_departure_alert; /* 1 only on rising edge of confirmed departure */
    int32_t proximity_pct;        /* 0..100 for radar visual ring */
} gs_tag_eval_t;

void gs_tag_reset_all(void);
void gs_tag_reset_slot(int32_t slot, float tx_power_dbm);

/* Called when a BLE advertisement packet arrives for slot */
void gs_tag_on_rssi(
    int32_t slot,
    float raw_rssi_dbm,
    int64_t now_ms,
    gs_tag_eval_t* __restrict out_eval
);

/* Called periodically (1Hz) to check departure timeout hysteresis */
void gs_tag_tick(
    int32_t slot,
    int64_t now_ms,
    int64_t depart_timeout_ms,
    gs_tag_eval_t* __restrict out_eval
);

#ifdef __cplusplus
}
#endif

#endif /* GS_TAG_KALMAN_H */
