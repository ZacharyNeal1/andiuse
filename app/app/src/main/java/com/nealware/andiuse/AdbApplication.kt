package com.nealware.andiuse

import android.app.Application

class AdbApplication : Application() {
    internal val runtime by lazy { AdbRuntime(this) }
}
