#include <jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <stdint.h>
typedef EGLBoolean (*next_fn)(EGLDisplay,EGLSurface,uint64_t*);
typedef EGLBoolean (*time_fn)(EGLDisplay,EGLSurface,uint64_t,EGLint,const EGLint*,int64_t*);
typedef EGLBoolean (*support_fn)(EGLDisplay,EGLSurface,EGLint);
JNIEXPORT jboolean JNICALL Java_com_example_liteplayer_ReferenceScalerView_enableTiming(JNIEnv* e,jobject o) {
  EGLDisplay d=eglGetCurrentDisplay(); EGLSurface s=eglGetCurrentSurface(EGL_DRAW);
  support_fn supported=(support_fn)eglGetProcAddress("eglGetFrameTimestampSupportedANDROID");
  if(!supported || !supported(d,s,EGL_DISPLAY_PRESENT_TIME_ANDROID)) return JNI_FALSE;
  return eglSurfaceAttrib(d,s,EGL_TIMESTAMPS_ANDROID,EGL_TRUE)?JNI_TRUE:JNI_FALSE;
}
JNIEXPORT jlong JNICALL Java_com_example_liteplayer_ReferenceScalerView_nextFrame(JNIEnv* e,jobject o) {
  next_fn f=(next_fn)eglGetProcAddress("eglGetNextFrameIdANDROID"); uint64_t id=0;
  return f && f(eglGetCurrentDisplay(),eglGetCurrentSurface(EGL_DRAW),&id)?(jlong)id:-1;
}
JNIEXPORT jlong JNICALL Java_com_example_liteplayer_ReferenceScalerView_actualTime(JNIEnv* e,jobject o,jlong id) {
  time_fn f=(time_fn)eglGetProcAddress("eglGetFrameTimestampsANDROID"); EGLint name=EGL_DISPLAY_PRESENT_TIME_ANDROID; int64_t t=-1;
  return f && f(eglGetCurrentDisplay(),eglGetCurrentSurface(EGL_DRAW),(uint64_t)id,1,&name,&t)?t:-1;
}
