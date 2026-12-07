#include <jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <stdint.h>
typedef void (*gen_fn)(GLsizei,GLuint*);
typedef void (*begin_fn)(GLenum,GLuint);
typedef void (*end_fn)(GLenum);
typedef void (*get32_fn)(GLuint,GLenum,GLuint*);
typedef void (*get64_fn)(GLuint,GLenum,uint64_t*);
JNIEXPORT jint JNICALL Java_com_example_liteplayer_ReferenceScalerView_gpuTimerCreate(JNIEnv* e,jobject o) {
  gen_fn gen=(gen_fn)eglGetProcAddress("glGenQueriesEXT");
  if(!gen || !eglGetProcAddress("glBeginQueryEXT") || !eglGetProcAddress("glEndQueryEXT") ||
     !eglGetProcAddress("glGetQueryObjectuivEXT") || !eglGetProcAddress("glGetQueryObjectui64vEXT")) return 0;
  GLuint q=0;gen(1,&q);return (jint)q;
}
JNIEXPORT void JNICALL Java_com_example_liteplayer_ReferenceScalerView_gpuTimerBegin(JNIEnv* e,jobject o,jint q) {
  begin_fn f=(begin_fn)eglGetProcAddress("glBeginQueryEXT"); if(f)f(0x88BF,(GLuint)q);
}
JNIEXPORT void JNICALL Java_com_example_liteplayer_ReferenceScalerView_gpuTimerEnd(JNIEnv* e,jobject o) {
  end_fn f=(end_fn)eglGetProcAddress("glEndQueryEXT"); if(f)f(0x88BF);
}
JNIEXPORT jlong JNICALL Java_com_example_liteplayer_ReferenceScalerView_gpuTimerPoll(JNIEnv* e,jobject o,jint q) {
  get32_fn available=(get32_fn)eglGetProcAddress("glGetQueryObjectuivEXT");
  get64_fn result=(get64_fn)eglGetProcAddress("glGetQueryObjectui64vEXT");
  if(!available || !result)return -3;
  GLuint ready=0; available((GLuint)q,0x8867,&ready);
  if(!ready)return -1;
  uint64_t ns=0; result((GLuint)q,0x8866,&ns);
  GLint disjoint=0;glGetIntegerv(0x8FBB,&disjoint);
  return disjoint?-2:(jlong)ns;
}
