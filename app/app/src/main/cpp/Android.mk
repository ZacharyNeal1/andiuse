LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := andiuse_llama_jni
LOCAL_SRC_FILES := andiuse_llama_jni.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/include
LOCAL_CPPFLAGS := -std=c++17 -O3 -fexceptions
LOCAL_LDLIBS := -L$(LOCAL_PATH)/../jniLibs/$(TARGET_ARCH_ABI) -lllama -lggml -lggml-base -llog
include $(BUILD_SHARED_LIBRARY)
