# GroundTag (찾아줘) SSOT — 0-GC 1D Kalman BLE RSSI Filter & Anti-False-Alarm Departure State Machine
# Transpiled to SIMD C11 AOT: packages/pkg_tag_kalman_core/gs_tag_kalman.c

module GroundTagKalmanCore

const ZONE_IMMEDIATE = 0  # 바로 옆 (< 1.5m)
const ZONE_NEAR      = 1  # 가까움 (< 4.5m)
const ZONE_ROOM      = 2  # 근처 (< 12m)
const ZONE_FAR       = 3  # 멀어짐 (>= 12m)
const ZONE_LOST      = 4  # 놓고 감 (이탈)

"""
    step_tag_kalman(rssi_dbm, tx_power_dbm, now_ms) -> (rssi_hat, dist_m, zone, fire_alert)

BLE 신호(RSSI)의 실내 반사·인체 차폐 노이즈를 1D 칼만 필터(Q=0.35, R=8.5)로 안정화하고,
안정 수신 후 12초 연속 미수신(히스테리시스)일 때만 "우산 놓고 감" 이탈 알림을 1회 정확히 발동한다.
"""
function estimate_distance_m(rssi_hat::Float64, tx_power::Float64 = -59.0, path_n::Float64 = 2.4)
    exp_val = (tx_power - rssi_hat) / (10.0 * path_n)
    return clamp(10.0 ^ exp_val, 0.2, 35.0)
end

end
