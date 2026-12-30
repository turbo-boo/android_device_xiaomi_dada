#
# Copyright (C) 2024 The LineageOS Project
#
# SPDX-License-Identifier: Apache-2.0
#

# MIUI Camera is the only camera app. This must also be set before the first
# inherit-product so that common_mobile_full.mk skips Aperture.
PRODUCT_NO_CAMERA := true

# GApps are built inline; must be set before the Lineage config is inherited.
WITH_GMS := true

# Inherit from products
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)

# Inherit some common Lineage stuff
$(call inherit-product, vendor/lineage/config/common_full_phone.mk)

# Inherit from dada device
$(call inherit-product, device/xiaomi/dada/device.mk)

## Device identifier
PRODUCT_DEVICE := dada
PRODUCT_NAME := lineage_dada
PRODUCT_BRAND := Xiaomi
PRODUCT_MODEL := 24129PN74C
PRODUCT_MANUFACTURER := Xiaomi
PRODUCT_CHARACTERISTICS := nosdcard

PRODUCT_BUILD_PROP_OVERRIDES += \
    BuildDesc="dada-user 15 AQ3A.250226.002 OS3.0.301.0.WOCMIXM release-keys"

BUILD_FINGERPRINT := Xiaomi/dada_global/dada:15/AQ3A.250226.002/OS3.0.301.0.WOCMIXM:user/release-keys

# GMS
PRODUCT_GMS_CLIENTID_BASE := android-xiaomi

# MindTheGapps
$(call inherit-product, vendor/gapps/arm64/arm64-vendor.mk)
# NikGapps packages on top of MindTheGapps (vendor/nikgapps/extract.py)
$(call inherit-product-if-exists, vendor/nikgapps/nikgapps-vendor.mk)
