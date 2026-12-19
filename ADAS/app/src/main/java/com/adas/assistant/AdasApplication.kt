package com.adas.assistant

import android.app.Application
import com.adas.assistant.core.di.AppContainer

class AdasApplication : Application() {
    val container: AppContainer by lazy {
        AppContainer(this)
    }
}
