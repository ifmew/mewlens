#include <jni.h>
#include <string.h>
#include "_cgo_export.h"

#define JNI(name) JNIEXPORT JNICALL Java_cn_fieldlens_mobile_TailLink_##name
jlong JNI(start)(JNIEnv *e, jclass cls, jstring host, jbyteArray state) {
    jbyte buf[16384];
    jint size=state?(*e)->GetArrayLength(e,state):0;
    if (state && (size<=0 || size>sizeof buf)) return 0;
    if (state) (*e)->GetByteArrayRegion(e,state,0,size,buf);
    if ((*e)->ExceptionCheck(e)) return 0;
    const char *s = (*e)->GetStringUTFChars(e,host,NULL);
    if (!s) return 0;
    jlong id = StartLink((char*)s,state?buf:NULL,size);
    memset(buf,0,sizeof buf);
    (*e)->ReleaseStringUTFChars(e,host,s);
    return id;
}
jbyteArray JNI(snapshot)(JNIEnv *e, jclass cls, jlong id) {
    jbyte buf[16384];
    jint n=SaveLink(id,buf,sizeof buf);
    if (n<=0) return NULL;
    jbyteArray state=(*e)->NewByteArray(e,n);
    if (state) (*e)->SetByteArrayRegion(e,state,0,n,buf);
    memset(buf,0,sizeof buf);
    return state;
}
void JNI(stop)(JNIEnv *e, jclass cls, jlong id) { StopLink(id); }
jlong JNI(next)(JNIEnv *e, jclass cls, jlong id) { return AcceptLink(id); }
void JNI(drop)(JNIEnv *e, jclass cls, jlong id) { CloseStream(id); }
jboolean JNI(approve)(JNIEnv *e, jclass cls, jlong id, jstring code) {
    const char *s = (*e)->GetStringUTFChars(e,code,NULL);
    if (!s) return JNI_FALSE;
    int ok = ConfirmLink(id,(char*)s);
    (*e)->ReleaseStringUTFChars(e,code,s);
    return ok ? JNI_TRUE : JNI_FALSE;
}
jstring JNI(info)(JNIEnv *e, jclass cls, jlong id, jint what) {
    char *s = LinkInfo(id,what);
    jstring result = (*e)->NewStringUTF(e,s);
    free(s);
    return result;
}
// Do not pin the Java heap across blocking network reads or writes.
jint JNI(transfer)(JNIEnv *e, jclass cls, jlong id, jbyteArray data, jint off, jint len, jboolean send) {
    jbyte buf[32768];
    if (len < 0 || off < 0 || off > (*e)->GetArrayLength(e,data) - len) return -1;
    if (len > (jint)sizeof buf) len = sizeof buf;
    if (send) (*e)->GetByteArrayRegion(e,data,off,len,buf);
    if ((*e)->ExceptionCheck(e)) return -1;
    jint n = StreamIO(id,buf,len,send);
    if (!send && n>0) (*e)->SetByteArrayRegion(e,data,off,n,buf);
    return n;
}
