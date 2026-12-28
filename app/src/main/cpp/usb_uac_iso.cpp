#include <jni.h>
#include <android/log.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <poll.h>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <atomic>
#include <vector>

#define LOG_TAG "AudioCamUAC"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
constexpr int kNumUrbs = 8;
constexpr int kPacketsPerUrb = 8;
std::atomic<bool> g_running{false};

inline float decodeSample(const uint8_t* ptr, int bytesPerSample) {
    if (bytesPerSample == 3) {
        int32_t v = (static_cast<int32_t>(ptr[0])) |
                    (static_cast<int32_t>(ptr[1]) << 8) |
                    (static_cast<int32_t>(static_cast<int8_t>(ptr[2])) << 16);
        return static_cast<float>(v) / 8388608.0f;
    } else {
        int16_t v = static_cast<int16_t>(
            (static_cast<uint16_t>(ptr[0])) |
            (static_cast<uint16_t>(ptr[1]) << 8)
        );
        return static_cast<float>(v) / 32768.0f;
    }
}
} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_audiocam_audio_UsbUacNative_nativeStopIsoLoop(JNIEnv*, jobject) {
    g_running.store(false);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_audiocam_audio_UsbUacNative_nativeRunIsoLoop(
    JNIEnv* env,
    jobject,
    jint fd,
    jint endpointAddress,
    jint maxPacketSize,
    jint bytesPerSample,
    jobject callback
) {
    if (fd < 0 || maxPacketSize <= 0 || (bytesPerSample != 2 && bytesPerSample != 3)) {
        LOGE("Invalid params fd=%d maxPkt=%d bps=%d", fd, maxPacketSize, bytesPerSample);
        return -1;
    }

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onSamplesMethod = env->GetMethodID(cbClass, "onSamples", "([FI)V");
    if (!onSamplesMethod) {
        LOGE("Cannot find onSamples([FI)V method");
        return -2;
    }

    const size_t urbSize = sizeof(usbdevfs_urb) + kPacketsPerUrb * sizeof(usbdevfs_iso_packet_desc);
    const size_t bufSize = static_cast<size_t>(kPacketsPerUrb) * static_cast<size_t>(maxPacketSize);

    std::vector<usbdevfs_urb*> urbs(kNumUrbs, nullptr);
    std::vector<uint8_t*> buffers(kNumUrbs, nullptr);

    for (int i = 0; i < kNumUrbs; ++i) {
        urbs[i] = static_cast<usbdevfs_urb*>(std::calloc(1, urbSize));
        buffers[i] = static_cast<uint8_t*>(std::calloc(1, bufSize));
        if (!urbs[i] || !buffers[i]) {
            LOGE("Out of memory allocating URB %d", i);
            for (int j = 0; j <= i; ++j) {
                std::free(urbs[j]);
                std::free(buffers[j]);
            }
            return -3;
        }
        urbs[i]->type = USBDEVFS_URB_TYPE_ISO;
        urbs[i]->endpoint = static_cast<unsigned char>(endpointAddress);
        urbs[i]->flags = USBDEVFS_URB_ISO_ASAP;
        urbs[i]->buffer = buffers[i];
        urbs[i]->buffer_length = static_cast<int>(bufSize);
        urbs[i]->number_of_packets = kPacketsPerUrb;
        for (int p = 0; p < kPacketsPerUrb; ++p) {
            urbs[i]->iso_frame_desc[p].length = static_cast<unsigned int>(maxPacketSize);
        }
    }

    g_running.store(true);
    int submittedCount = 0;
    for (int i = 0; i < kNumUrbs; ++i) {
        if (ioctl(fd, USBDEVFS_SUBMITURB, urbs[i]) < 0) {
            LOGE("USBDEVFS_SUBMITURB failed idx=%d errno=%d (%s)", i, errno, std::strerror(errno));
            break;
        }
        submittedCount++;
    }

    if (submittedCount == 0) {
        g_running.store(false);
        for (int i = 0; i < kNumUrbs; ++i) {
            std::free(urbs[i]);
            std::free(buffers[i]);
        }
        return -4;
    }

    LOGI("USB UAC ISO loop started fd=%d ep=0x%02x maxPkt=%d bps=%d urbs=%d",
         fd, endpointAddress, maxPacketSize, bytesPerSample, submittedCount);

    const int maxFloatSamples = static_cast<int>(bufSize / bytesPerSample);
    std::vector<float> floatTmp(maxFloatSamples);
    jfloatArray jFloatArr = env->NewFloatArray(maxFloatSamples);

    pollfd pfd{};
    pfd.fd = fd;
    pfd.events = POLLOUT;

    while (g_running.load()) {
        int pr = poll(&pfd, 1, 100);
        if (pr < 0) {
            if (errno == EINTR) continue;
            LOGW("poll error errno=%d", errno);
            break;
        }
        if (pr == 0) continue;

        while (g_running.load()) {
            usbdevfs_urb* reaped = nullptr;
            int rc = ioctl(fd, USBDEVFS_REAPURBNDELAY, &reaped);
            if (rc < 0) {
                if (errno == EAGAIN) break;
                if (errno == EINTR) continue;
                LOGW("REAPURBNDELAY failed errno=%d (%s)", errno, std::strerror(errno));
                g_running.store(false);
                break;
            }
            if (!reaped) break;

            int outIdx = 0;
            const uint8_t* base = static_cast<const uint8_t*>(reaped->buffer);
            for (int p = 0; p < reaped->number_of_packets; ++p) {
                const auto& desc = reaped->iso_frame_desc[p];
                if (desc.status == 0 && desc.actual_length >= static_cast<unsigned int>(bytesPerSample)) {
                    const uint8_t* pkt = base + p * maxPacketSize;
                    const int sampleCount = static_cast<int>(desc.actual_length) / bytesPerSample;
                    for (int s = 0; s < sampleCount && outIdx < maxFloatSamples; ++s) {
                        floatTmp[outIdx++] = decodeSample(pkt + s * bytesPerSample, bytesPerSample);
                    }
                }
            }

            if (outIdx > 0) {
                env->SetFloatArrayRegion(jFloatArr, 0, outIdx, floatTmp.data());
                env->CallVoidMethod(callback, onSamplesMethod, jFloatArr, outIdx);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                }
            }

            if (g_running.load()) {
                for (int p = 0; p < reaped->number_of_packets; ++p) {
                    reaped->iso_frame_desc[p].length = static_cast<unsigned int>(maxPacketSize);
                    reaped->iso_frame_desc[p].actual_length = 0;
                    reaped->iso_frame_desc[p].status = 0;
                }
                if (ioctl(fd, USBDEVFS_SUBMITURB, reaped) < 0) {
                    LOGW("Re-submit URB failed errno=%d (%s)", errno, std::strerror(errno));
                    g_running.store(false);
                    break;
                }
            }
        }
    }

    for (int i = 0; i < submittedCount; ++i) {
        ioctl(fd, USBDEVFS_DISCARDURB, urbs[i]);
    }
    // Drena eventuali URB residui prima di liberare la memoria
    for (int i = 0; i < submittedCount; ++i) {
        usbdevfs_urb* reaped = nullptr;
        if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &reaped) < 0) break;
    }

    if (jFloatArr) {
        env->DeleteLocalRef(jFloatArr);
    }
    for (int i = 0; i < kNumUrbs; ++i) {
        std::free(urbs[i]);
        std::free(buffers[i]);
    }

    LOGI("USB UAC ISO loop stopped");
    return 0;
}
