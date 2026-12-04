#include <jni.h>
#include <cstdio>
extern "C" int foo2xqx_main(int argc, char *argv[]);
extern "C" JNIEXPORT jint JNICALL Java_com_hp_m1132print_M1132PrintService_convertPbmToXqx(JNIEnv* env, jobject, jstring pbmPath, jstring xqxPath) {
    const char *inPath = env->GetStringUTFChars(pbmPath, nullptr);
    const char *outPath = env->GetStringUTFChars(xqxPath, nullptr);
    FILE *inFile = freopen(inPath, "rb", stdin);
    FILE *outFile = freopen(outPath, "wb", stdout);
    int result = -1;
    if (inFile && outFile) {
        char arg0[] = "foo2xqx", arg1[] = "-r600x600", arg2[] = "-p9", arg3[] = "-m1";
        char *argv[] = {arg0, arg1, arg2, arg3, nullptr};
        result = foo2xqx_main(4, argv);
        fflush(stdout);
    }
    if (inFile) fclose(inFile);
    if (outFile) fclose(outFile);
    env->ReleaseStringUTFChars(pbmPath, inPath);
    env->ReleaseStringUTFChars(xqxPath, outPath);
    return result;
}
