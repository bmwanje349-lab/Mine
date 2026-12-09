#include <jni.h>
#include <cstdint>
#include <new>
#include "../../../../AcousticElevation (1).h"

using auralis::dsp::AcousticElevation;

extern "C" JNIEXPORT jlong JNICALL
Java_com_bmwanje_mineplayer_SpatialAirProcessor_nativeCreate(JNIEnv*, jclass, jint sampleRate) {
    auto* engine = new (std::nothrow) AcousticElevation();
    if (!engine) return 0;
    engine->setSampleRate(sampleRate > 0 ? sampleRate : 48000);
    engine->setPeakGuard(true);
    engine->setAutoLevel(true);
    return reinterpret_cast<jlong>(engine);
}
extern "C" JNIEXPORT void JNICALL
Java_com_bmwanje_mineplayer_SpatialAirProcessor_nativeSetAir(JNIEnv*, jclass, jlong handle, jfloat value) {
    auto* engine = reinterpret_cast<AcousticElevation*>(handle);
    if (engine) engine->setSpatialAir(value);
}
extern "C" JNIEXPORT void JNICALL
Java_com_bmwanje_mineplayer_SpatialAirProcessor_nativeProcess(JNIEnv* env, jclass, jlong handle, jobject buffer, jint offsetBytes, jint frames) {
    auto* engine = reinterpret_cast<AcousticElevation*>(handle);
    auto* data = static_cast<float*>(env->GetDirectBufferAddress(buffer));
    if (engine && data && frames > 0) engine->process(data + offsetBytes / static_cast<jint>(sizeof(float)), static_cast<std::size_t>(frames));
}
extern "C" JNIEXPORT void JNICALL
Java_com_bmwanje_mineplayer_SpatialAirProcessor_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<AcousticElevation*>(handle);
}
