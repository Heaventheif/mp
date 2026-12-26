package org.robolectric.shadows;

import android.os.Environment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * Robolectric has no shadow for Environment.isExternalStorageManager(); the
 * instrumented implementation throws under the JVM. Partial-access decisions
 * only need the "not all-files manager" branch, so report false.
 */
@Implements(Environment.class)
public class ShadowFsEnvironment {

    @Implementation
    protected static boolean isExternalStorageManager() {
        return false;
    }
}
