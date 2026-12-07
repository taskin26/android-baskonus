package io.github.taskin26.baskonus

import android.app.Application
import android.content.Context

class App : Application() {
    val repository by lazy { Repository(this) }
}

val Context.repository: Repository get() = (applicationContext as App).repository
