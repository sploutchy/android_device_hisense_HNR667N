/*
 * Copyright (C) 2022-2025 The LineageOS Project
 * Copyright (C) 2026 Hisense A10 (HNR667N) port
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * LineageOS's vendor.lineage.health IChargingControl for the Hisense A10, as a system_ext
 * service: the stock vendor stays untouched, so LineageOS's vendor-only HAL cannot be used.
 * Based on hardware/lineage/interfaces/health/aidl/default (TOGGLE + BYPASS only, no fast
 * charge).
 *
 * Node: /sys/debug_control/charging_stopped (Hisense's qti_battery_charger, firmware property
 * BATT_CHARGING_STOPPED). Stock's 80 % "Battery protection" writes 1 to hold the level with the
 * charger plugged in; 0 = normal charging. Stock vendor policy and init.target.rc already give
 * it to the system user.
 */

#include <aidl/vendor/lineage/health/BnChargingControl.h>
#include <aidl/vendor/lineage/health/ChargingControlSupportedMode.h>
#include <aidl/vendor/lineage/health/ChargingLimitInfo.h>
#include <android-base/file.h>
#include <android-base/logging.h>
#include <android-base/strings.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>

#include <cctype>
#include <cerrno>
#include <cstring>
#include <string>

namespace aidl::vendor::lineage::health {

static constexpr const char* kStoppedPath = "/sys/debug_control/charging_stopped";

struct ChargingControl : public BnChargingControl {
    ndk::ScopedAStatus getChargingEnabled(bool* _aidl_return) override {
        std::string content;
        if (!android::base::ReadFileToString(kStoppedPath, &content, true)) {
            PLOG(ERROR) << "cannot read " << kStoppedPath;
            return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
        }
        // The node prints a number; take the last digit run, so extra text does not matter.
        content = android::base::Trim(content);
        size_t end = content.size();
        while (end > 0 && !isdigit(static_cast<unsigned char>(content[end - 1]))) end--;
        if (end == 0) {
            LOG(ERROR) << "unexpected value '" << content << "' in " << kStoppedPath;
            return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
        }
        size_t start = end;
        while (start > 0 && isdigit(static_cast<unsigned char>(content[start - 1]))) start--;
        *_aidl_return = std::stol(content.substr(start, end - start)) == 0;
        return ndk::ScopedAStatus::ok();
    }

    ndk::ScopedAStatus setChargingEnabled(bool enabled) override {
        if (!android::base::WriteStringToFile(enabled ? "0" : "1", kStoppedPath, true)) {
            LOG(ERROR) << "cannot write " << kStoppedPath << ": " << strerror(errno);
            return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
        }
        LOG(INFO) << "charging " << (enabled ? "enabled" : "stopped");
        return ndk::ScopedAStatus::ok();
    }

    ndk::ScopedAStatus setChargingDeadline(int64_t /* deadline */) override {
        return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ndk::ScopedAStatus getChargingDeadline(int64_t* /* _aidl_return */) override {
        return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ndk::ScopedAStatus getChargingLimit(ChargingLimitInfo* /* _aidl_return */) override {
        return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ndk::ScopedAStatus setChargingLimit(const ChargingLimitInfo& /* limit */) override {
        return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ndk::ScopedAStatus getSupportedMode(int* _aidl_return) override {
        *_aidl_return = static_cast<int>(ChargingControlSupportedMode::TOGGLE) |
                        static_cast<int>(ChargingControlSupportedMode::BYPASS);
        return ndk::ScopedAStatus::ok();
    }

    binder_status_t dump(int fd, const char** /* args */, uint32_t /* numArgs */) override {
        bool enabled = false;
        bool ok = getChargingEnabled(&enabled).isOk();
        dprintf(fd, "Charging control node: %s\n", kStoppedPath);
        dprintf(fd, "Charging enabled: %s\n", ok ? (enabled ? "true" : "false") : "unknown");
        return STATUS_OK;
    }
};

// LineageOS connects to this service once and never again. If we crashed while charging was
// stopped, nobody could switch it back on before a reboot: start with normal charging. A failure
// is only logged, because the boot waits for this service (the driver waits 1 s at most).
static void resetToNormalCharging() {
    if (android::base::WriteStringToFile("0", kStoppedPath, true)) {
        LOG(INFO) << "started, charging enabled";
    } else {
        PLOG(WARNING) << "started, cannot reset " << kStoppedPath;
    }
}

}  // namespace aidl::vendor::lineage::health

int main() {
    using ::aidl::vendor::lineage::health::ChargingControl;
    ::aidl::vendor::lineage::health::resetToNormalCharging();
    ABinderProcess_setThreadPoolMaxThreadCount(0);
    std::shared_ptr<ChargingControl> cc = ndk::SharedRefBase::make<ChargingControl>();
    const std::string instance = std::string() + ChargingControl::descriptor + "/default";
    binder_status_t status = AServiceManager_addService(cc->asBinder().get(), instance.c_str());
    CHECK_EQ(status, STATUS_OK) << "cannot register " << instance;
    ABinderProcess_joinThreadPool();
    return EXIT_FAILURE;  // not reached
}
