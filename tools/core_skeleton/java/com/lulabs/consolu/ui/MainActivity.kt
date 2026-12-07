// PLACEHOLDER by lane app-core so the 0.1 skeleton builds and launches. Lane ui owns this file and replaces it
// (keep the class name com.lulabs.consolu.ui.MainActivity: the manifest + build gates reference it).
package com.lulabs.consolu.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = "Consolu"
            textSize = 28f
            gravity = Gravity.CENTER
        })
    }
}
