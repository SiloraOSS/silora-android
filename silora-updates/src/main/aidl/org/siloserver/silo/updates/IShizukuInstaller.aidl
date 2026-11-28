package org.siloserver.silo.updates;

import android.os.ParcelFileDescriptor;
import android.content.IntentSender;
import org.siloserver.silo.updates.IUpdateCommitCheck;

interface IShizukuInstaller {
    const int INSTALL_BLOCKED = 0;
    const int INSTALL_RESULT_REPORTED = 1;
    const int INSTALL_RETRYABLE_WRITE_TIMEOUT = 2;
    const int INSTALL_COMMIT_OUTCOME_UNKNOWN = 3;

    int install(String packageName, in ParcelFileDescriptor[] apks, in String[] names, in long[] sizes,
                    in IntentSender result, IUpdateCommitCheck commitCheck) = 1;
    int getUid() = 2;
    void destroy() = 16777114;
}
