# Read before vendor/lineage/config/BoardConfigSoong.mk on the Make path.
ifeq ($(TARGET_PRODUCT),@NERON_PRODUCT@)
ifeq ($(TARGET_BUILD_VARIANT),userdebug)
TARGET_BOOTANIMATION := vendor/neron/bootanimation.zip
endif
endif
