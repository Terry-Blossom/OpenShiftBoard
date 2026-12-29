package com.terryblossom.openshiftboard

import android.app.Application
import com.terryblossom.openshiftboard.data.AppDatabase

class ShiftBoardApp : Application() {
    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
}
