# LineageOS config/common.mk imports this file. Keep Trebuchet as a fallback Home.
ifeq ($(TARGET_PRODUCT),@NERON_PRODUCT@)
ifeq ($(TARGET_BUILD_VARIANT),userdebug)
PRODUCT_PACKAGES += NeronClient NeronSystem
PRODUCT_COPY_FILES += \
    vendor/neron/privapp-permissions-neron.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/privapp-permissions-neron.xml
PRODUCT_COPY_FILES += vendor/neron/default-permissions-neron.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/default-permissions/default-permissions-neron.xml
PRODUCT_PACKAGE_OVERLAYS += vendor/neron/overlay
endif
endif
