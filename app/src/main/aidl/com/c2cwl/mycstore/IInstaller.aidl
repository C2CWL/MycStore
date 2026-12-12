package com.c2cwl.mycstore;
import android.os.ParcelFileDescriptor;
interface IInstaller {
    void destroy() = 16777114;
    boolean install(in ParcelFileDescriptor apk, long length, int profile) = 1;
}
