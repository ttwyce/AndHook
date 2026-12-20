package com.andhook.app

import android.os.Bundle
import com.andhook.app.core.CorePlugin
import com.andhook.app.service.HookCoreService
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine

class MainActivity : FlutterActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { HookCoreService.start(applicationContext) }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        CorePlugin.attach(flutterEngine, applicationContext)
    }
}